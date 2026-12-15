#!/usr/bin/env python3
"""Tests for Cove's client-side deb patcher (cove-patch-deb.sh) using fixture debs."""
import hashlib
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "app/src/main/assets/cove/cove-patch-deb.sh"
OLD = "/data/data/com.termux"
NEW = "/data/data/com.cove"
FIXTURE_MTIME = 1700000000


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, **kw)


def build_deb(tree, dest, gzip=False):
    (tree / "DEBIAN").chmod(0o755)
    args = ["dpkg-deb", "-Zgzip" if gzip else "-Zxz", "--build", str(tree), str(dest)]
    r = run(args)
    assert r.returncode == 0, (r.stdout, r.stderr)
    return dest


def build_deb_handbuilt(tree, dest):
    """Assemble a deb preserving DEBIAN file modes as-is on disk.

    Real Termux debs ship maintainer scripts mode 0644, which
    dpkg-deb --build refuses to (re)build; hand-assembling via tar+ar
    reproduces that shape.
    """
    import tarfile

    staging = tree.parent / "handbuilt"
    staging.mkdir(parents=True, exist_ok=True)
    ctrl_tar = staging / "control.tar.xz"
    with tarfile.open(ctrl_tar, "w:xz") as tf:
        for f in sorted((tree / "DEBIAN").iterdir()):
            if f.is_file():
                tf.add(f, arcname=f.name)
    data_tar = staging / "data.tar.xz"
    with tarfile.open(data_tar, "w:xz") as tf:
        data_root = tree / "data"
        if data_root.exists():
            tf.add(data_root, arcname="data")
    (staging / "debian-binary").write_text("2.0\n")
    r = run([
        "ar", "qcs", str(dest),
        str(staging / "debian-binary"),
        str(ctrl_tar), str(data_tar),
    ])
    assert r.returncode == 0, (r.stdout, r.stderr)
    return dest


def control_text(name="fixture"):
    return (
        f"Package: {name}\n"
        "Version: 1.0\n"
        "Architecture: aarch64\n"
        "Maintainer: Cove Tests\n"
        "Description: fixture package\n"
    )


def write(path, data, mode=None, mtime=FIXTURE_MTIME):
    path.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(data, str):
        data = data.encode()
    path.write_bytes(data)
    if mode is not None:
        path.chmod(mode)
    if mtime is not None:
        os.utime(path, (mtime, mtime))


def make_main_fixture(tree, with_md5sums=False):
    """Payload under data/data/com.termux/files/usr with all edge-case shapes."""
    usr = tree / "data/data/com.termux/files/usr"
    debian = tree / "DEBIAN"
    debian.mkdir(parents=True, exist_ok=True)
    write(debian / "control", control_text())

    binary = (
        b"\x7fELF\x00\x01" + (OLD + "/files/usr/lib/libx.so").encode() + b"\x00"
        + OLD.encode() + b"\x00trailer-no-newline"
    )
    write(usr / "bin/tool", binary, 0o755)
    # Android forbids link() in app sandboxes; fall back to a copy there
    # (CI on Linux exercises the real hardlink path).
    hardlinked = subprocess.run(
        ["ln", str(usr / "bin/tool"), str(usr / "bin/tool-copy")],
        capture_output=True,
    ).returncode == 0
    if not hardlinked:
        shutil.copy2(usr / "bin/tool", usr / "bin/tool-copy")
    os.symlink(OLD + "/files/usr/bin/tool", usr / "bin/tool-link")
    write(usr / "etc/tool.conf", f"prefix={OLD}/files/usr\nbare={OLD}\n")
    write(usr / "etc/ro.conf", f"x={OLD}/files/usr/x\n", 0o444)
    write(usr / "etc/my file.conf", f"y={OLD}/files/usr/y\n")
    write(
        debian / "postinst",
        f"#!{OLD}/files/usr/bin/sh\n"
        f"if [ -x {OLD}/files/usr/bin/tool ]; then echo ok; fi\n",
        0o755,
    )
    write(debian / "conffiles", OLD + "/files/usr/etc/tool.conf\n")
    if with_md5sums:
        lines = []
        for f in sorted((tree / "data").rglob("*")):
            if f.is_file() and not f.is_symlink():
                rel = f.relative_to(tree).as_posix()
                lines.append(f"{hashlib.md5(f.read_bytes()).hexdigest()}  {rel}")
        write(debian / "md5sums", "\n".join(lines) + "\n")
    return usr, hardlinked


def extract_data(deb, dest):
    dest.mkdir(parents=True, exist_ok=True)
    fsys = subprocess.run(
        ["dpkg-deb", "--fsys-tarfile", str(deb)], capture_output=True, check=True
    )
    subprocess.run(
        ["tar", "-xpf", "-", "-C", str(dest)],
        input=fsys.stdout, capture_output=True, check=True,
    )
    return dest


def extract_control(deb, dest):
    dest.mkdir(parents=True, exist_ok=True)
    r = run(["dpkg-deb", "-e", str(deb), str(dest)])
    assert r.returncode == 0, (r.stdout, r.stderr)
    return dest


def deb_members(deb):
    r = run(["dpkg-deb", "-c", str(deb)])
    assert r.returncode == 0, (r.stdout, r.stderr)
    return r.stdout


class CovePatchDebTest(unittest.TestCase):
    def run_patcher(self, *args, stdin_text=None):
        env = dict(os.environ)
        return subprocess.run(
            ["bash", str(SCRIPT), *args],
            capture_output=True, text=True, env=env,
            input=stdin_text,
        )

    def test_patches_payload_and_control(self):
        # Cross-pin with the Java installer constant (Task 2).
        self.assertEqual(
            SCRIPT.read_text().splitlines()[1], "# COVE_PATCHER_VERSION=1"
        )
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            _, hardlinked = make_main_fixture(tree)
            binary_before = (tree / "data/data/com.termux/files/usr/bin/tool").read_bytes()
            deb = build_deb(tree, tmp / "fixture.deb")

            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)

            members = deb_members(deb)
            self.assertNotIn("com.termux", members)
            self.assertIn("com.cove", members)

            out = extract_data(deb, tmp / "out")
            usr = out / "data/data/com.cove/files/usr"
            patched = (usr / "bin/tool").read_bytes()
            self.assertEqual(len(patched), len(binary_before))
            self.assertNotIn(b"com.termux", patched)
            self.assertIn(b"/data/data/com.cove/./files/usr/lib/libx.so", patched)
            self.assertIn(b"/data/data/com.cove/.\x00", patched)

            if hardlinked:
                self.assertEqual(
                    os.stat(usr / "bin/tool").st_ino,
                    os.stat(usr / "bin/tool-copy").st_ino,
                )
            self.assertEqual(
                (usr / "bin/tool-copy").read_bytes(), patched
            )
            self.assertEqual((usr / "etc/ro.conf").stat().st_mode & 0o777, 0o444)
            for rel in ["bin/tool", "etc/tool.conf", "etc/ro.conf", "etc/my file.conf"]:
                self.assertEqual(
                    int((usr / rel).stat().st_mtime), FIXTURE_MTIME, rel
                )
            self.assertEqual(
                os.readlink(usr / "bin/tool-link").replace("/./", "/"),
                NEW + "/files/usr/bin/tool",
            )
            conf = (usr / "etc/tool.conf").read_text()
            self.assertIn(f"prefix={NEW}/files/usr", conf.replace("/./", "/"))
            self.assertNotIn("com.termux", conf)
            self.assertIn(
                f"y={NEW}/./files/usr/y",
                (usr / "etc/my file.conf").read_text(),
            )

            ctrl = extract_control(deb, tmp / "ctrl")
            postinst = (ctrl / "postinst").read_text()
            self.assertTrue(
                postinst.replace("/./", "/").startswith(
                    "#!" + NEW + "/files/usr/bin/sh\n"
                ),
                postinst,
            )
            self.assertNotIn("com.termux", postinst)
            self.assertTrue(os.access(ctrl / "postinst", os.X_OK))
            self.assertIn(
                NEW + "/files/usr/etc/tool.conf",
                (ctrl / "conffiles").read_text().replace("/./", "/"),
            )

    def test_meta_package_postinst_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text("metafixture"))
            write(
                debian / "postinst",
                f"#!{OLD}/files/usr/bin/sh\necho {OLD}/files/usr/bin/tool\n",
                0o755,
            )
            deb = build_deb(tree, tmp / "meta.deb")
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            ctrl = extract_control(deb, tmp / "ctrl")
            self.assertTrue(
                (ctrl / "postinst")
                .read_text()
                .replace("/./", "/")
                .startswith("#!" + NEW + "/files/usr/bin/sh\n")
            )

    def test_shipped_md5sums_regenerated(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree, with_md5sums=True)
            deb = build_deb(tree, tmp / "fixture.deb")
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)

            ctrl = extract_control(deb, tmp / "ctrl")
            out = extract_data(deb, tmp / "out")
            md5file = ctrl / "md5sums"
            self.assertTrue(md5file.exists(), "debs with shipped md5sums keep one")
            for line in md5file.read_text().splitlines():
                if not line.strip():
                    continue
                digest, rel = line.split(None, 1)
                self.assertNotIn("com.termux", rel)
                data = (out / rel.strip()).read_bytes()
                self.assertEqual(hashlib.md5(data).hexdigest(), digest, rel)

    def test_already_patched_deb_skipped_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            usr = tree / "data/data/com.cove/files/usr"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text())
            write(usr / "bin/tool", f"#!{NEW}/files/usr/bin/sh\n", 0o755)
            deb = build_deb(tree, tmp / "cove.deb")
            before = hashlib.sha256(deb.read_bytes()).hexdigest()
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(hashlib.sha256(deb.read_bytes()).hexdigest(), before)

    def test_foreign_deb_skipped_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text("foreign"))
            write(tree / "usr/bin/x", "#!/bin/sh\necho hi\n", 0o755)
            write(debian / "postinst", "#!/bin/sh\necho ok\n", 0o755)
            deb = build_deb(tree, tmp / "foreign.deb")
            before = hashlib.sha256(deb.read_bytes()).hexdigest()
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(hashlib.sha256(deb.read_bytes()).hexdigest(), before)

    def test_corrupt_deb_fails_and_preserves_original(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree)
            deb = build_deb(tree, tmp / "fixture.deb")
            data = deb.read_bytes()
            deb.write_bytes(data[: len(data) // 2])
            before = deb.read_bytes()
            result = self.run_patcher(str(deb))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("cove-patch-deb:", result.stderr)
            self.assertEqual(deb.read_bytes(), before)

    def test_gz_data_tar_variant(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree)
            deb = build_deb(tree, tmp / "fixture.deb", gzip=True)
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn("com.termux", deb_members(deb))
            self.assertIn("com.cove", deb_members(deb))

    def test_maintainer_script_0644_rebuilds(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree)
            # Real Termux debs ship maintainer scripts mode 0644.
            (tree / "DEBIAN/postinst").chmod(0o644)
            (tree / "DEBIAN/prerm").write_text(
                f"#!/bin/sh\necho {OLD}/files/usr/bin/tool\n"
            )
            (tree / "DEBIAN/prerm").chmod(0o644)
            deb = build_deb_handbuilt(tree, tmp / "fixture.deb")
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            ctrl = extract_control(deb, tmp / "ctrl")
            self.assertTrue(
                (ctrl / "postinst")
                .read_text()
                .replace("/./", "/")
                .startswith("#!" + NEW + "/files/usr/bin/sh\n")
            )
            self.assertTrue(os.access(ctrl / "postinst", os.X_OK))

    def test_hybrid_trees_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text())
            write(tree / f"data/data/com.termux/files/usr/bin/x", b"old\n", 0o755)
            write(tree / f"data/data/com.cove/files/usr/bin/y", b"new\n", 0o755)
            deb = build_deb(tree, tmp / "hybrid.deb")
            before = hashlib.sha256(deb.read_bytes()).hexdigest()
            result = self.run_patcher(str(deb))
            self.assertNotEqual(result.returncode, 0, result.stderr)
            self.assertEqual(hashlib.sha256(deb.read_bytes()).hexdigest(), before)

    def test_mixed_layout_content_patched(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text())
            usr = tree / "data/data/com.cove/files/usr"
            write(usr / "bin/tool", f"home={OLD}/files/usr/bin/tool\n", 0o755)
            os.symlink(OLD + "/files/usr/bin/tool", usr / "bin/tool-link")
            deb = build_deb(tree, tmp / "mixed.deb")
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            out = extract_data(deb, tmp / "out")
            patched = out / "data/data/com.cove/files/usr/bin/tool"
            self.assertNotIn("com.termux", patched.read_text())
            link = out / "data/data/com.cove/files/usr/bin/tool-link"
            self.assertEqual(
                os.readlink(link).replace("/./", "/"), NEW + "/files/usr/bin/tool"
            )

    def test_foreign_layout_content_patched(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text("foreign"))
            write(tree / "usr/bin/x", f"ref={OLD}/files/usr/lib/libx.so\n", 0o755)
            deb = build_deb(tree, tmp / "foreign-content.deb")
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            out = extract_data(deb, tmp / "out")
            self.assertNotIn(
                b"com.termux", (out / "usr/bin/x").read_bytes()
            )

    def test_readonly_dir_symlink(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            usr = tree / "data/data/com.termux/files/usr"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text())
            rodir = usr / "etc/rodir"
            write(rodir / "tool.conf", f"x={OLD}/files/usr/etc/rodir/tool.conf\n")
            os.symlink(OLD + "/files/usr/bin/tool", rodir / "tool-link")
            write(usr / "bin/tool", b"bin\n", 0o755)
            rodir.chmod(0o555)
            deb = build_deb(tree, tmp / "rodir.deb")
            rodir.chmod(0o755)
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            out = extract_data(deb, tmp / "out")
            out_rodir = out / "data/data/com.cove/files/usr/etc/rodir"
            self.assertEqual(out_rodir.stat().st_mode & 0o777, 0o555)
            self.assertNotIn("com.termux", (out_rodir / "tool.conf").read_text())
            self.assertEqual(
                os.readlink(out_rodir / "tool-link").replace("/./", "/"),
                NEW + "/files/usr/bin/tool",
            )

    def test_tmpdir_fallback_layout(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree)
            deb = build_deb(tree, tmp / "fixture.deb")
            # Simulate installed layout: $PREFIX/libexec/cove/<script>.
            installed = tmp / "fakeprefix/libexec/cove/cove-patch-deb.sh"
            installed.parent.mkdir(parents=True)
            installed.write_bytes(SCRIPT.read_bytes())
            env = dict(os.environ)
            env.pop("TMPDIR", None)
            # No COVE_TOOL_PATH: script derives $PREFIX from its installed
            # libexec/cove location and must fall back to $PREFIX/tmp.
            env.pop("COVE_TOOL_PATH", None)
            result = subprocess.run(
                ["bash", str(installed), str(deb)],
                capture_output=True, text=True, env=env,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn("com.termux", deb_members(deb))

    def test_long_line_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            usr = tree / "data/data/com.termux/files/usr"
            debian = tree / "DEBIAN"
            debian.mkdir(parents=True)
            write(debian / "control", control_text())
            long_line = "x" * (2 * 1024 * 1024) + f" {OLD}/files/usr/share/blob "
            long_line += "y" * 100 + "\n"
            write(usr / "share/blob", long_line)
            deb = build_deb(tree, tmp / "long.deb")
            before_len = len(long_line.encode())
            result = self.run_patcher(str(deb))
            self.assertEqual(result.returncode, 0, result.stderr)
            out = extract_data(deb, tmp / "out")
            patched = (out / "data/data/com.cove/files/usr/share/blob").read_bytes()
            self.assertEqual(len(patched), before_len)
            self.assertNotIn(b"com.termux", patched)

    def test_apt_hook_stdin_mode(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            tree = tmp / "tree"
            make_main_fixture(tree)
            deb = build_deb(tree, tmp / "fixture.deb")
            result = self.run_patcher("--apt-hook", stdin_text=f"{deb}\n")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn("com.termux", deb_members(deb))


if __name__ == "__main__":
    unittest.main()
