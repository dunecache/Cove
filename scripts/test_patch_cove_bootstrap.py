#!/usr/bin/env python3
"""Tests for patch-cove-bootstrap.py using a synthetic bootstrap zip."""
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).with_name("patch-cove-bootstrap.py")
OLD = "/data/data/com.termux/files"
NEW = "/data/data/com.cove/files"


def make_zip(path):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("bin/bash", b"\x7fELF\xff\xfe\x80 fake binary prefix=" +
                    OLD.encode() + b"/usr/lib\x00trailer")
        zf.writestr("etc/profile.sh",
                    "#!" + OLD + "/usr/bin/sh\n"
                    "export LIB=" + OLD + "/usr/lib:$OTHER\n"
                    "export CACHE=" + OLD + "/cache/apt/archives\n")
        zf.writestr("SYMLINKS.txt",
                    "bin/sh\u2190" + OLD + "/usr/bin/bash\n")


class PatchCoveBootstrapTest(unittest.TestCase):
    def run_script(self, *args):
        return subprocess.run(
            [sys.executable, str(SCRIPT), *args],
            capture_output=True, text=True)

    def test_patches_text_and_binary_entries(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "stock.zip"
            dst = Path(tmp) / "cove.zip"
            make_zip(src)
            result = self.run_script(str(src), str(dst))
            self.assertEqual(result.returncode, 0, result.stderr)

            with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst) as zout:
                # Text entry: replacement without padding, rest of line intact.
                profile = zout.read("etc/profile.sh").decode()
                self.assertIn("export LIB=" + NEW + "/usr/lib:$OTHER", profile)
                self.assertIn("export CACHE=" + NEW + "/cache/apt/archives", profile)
                self.assertNotIn("\x00", profile)

                # Binary entry: same length, old path gone, padded with NULs.
                before = zin.read("bin/bash")
                after = zout.read("bin/bash")
                self.assertEqual(len(before), len(after))
                self.assertNotIn(OLD.encode(), after)
                self.assertIn(b"/data/data/com.cove/./files/usr/lib\x00", after)

                # Nothing anywhere still references the old prefix.
                for name in zout.namelist():
                    self.assertNotIn(OLD.encode(), zout.read(name), name)

            # Script prints the output SHA-256.
            self.assertRegex(result.stdout, r"\b[0-9a-f]{64}\b")

    def test_sha256_mismatch_aborts(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "stock.zip"
            dst = Path(tmp) / "cove.zip"
            make_zip(src)
            result = self.run_script(str(src), str(dst), "--sha256", "0" * 64)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(dst.exists())


if __name__ == "__main__":
    unittest.main()
