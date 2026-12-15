package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
public class CoveDebPatcherInstallerTest {

    private static byte[] scriptBytes(int version) {
        String script = "#!/data/data/com.cove/files/usr/bin/bash\n"
            + "# COVE_PATCHER_VERSION=" + version + "\n"
            + "echo patched\n";
        return script.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void hookConfigContentIsExact() {
        assertEquals(
            "DPkg::Pre-Install-Pkgs { \"/data/data/com.cove/files/usr/bin/bash"
                + " /data/data/com.cove/files/usr/libexec/cove/cove-patch-deb.sh --apt-hook\"; };\n",
            CoveDebPatcherInstaller.hookConfigContent("/data/data/com.cove/files/usr"));
    }

    @Test
    public void isPatcherCurrentAcceptsMatchingMarker() throws Exception {
        File script = File.createTempFile("cove-patch-deb", ".sh");
        Files.write(script.toPath(), scriptBytes(1));
        assertTrue(CoveDebPatcherInstaller.isPatcherCurrent(script, 1));
    }

    @Test
    public void isPatcherCurrentRejectsStaleOrMissing() throws Exception {
        File script = File.createTempFile("cove-patch-deb", ".sh");
        Files.write(script.toPath(), scriptBytes(0));
        assertFalse(CoveDebPatcherInstaller.isPatcherCurrent(script, 1));

        File missing = new File(script.getAbsolutePath() + "-missing");
        assertFalse(CoveDebPatcherInstaller.isPatcherCurrent(missing, 1));
    }

    @Test
    public void installWritesPatcherHookAndSymlink() throws Exception {
        File prefix = Files.createTempDirectory("cove-prefix").toFile();
        CoveDebPatcherInstaller.install(scriptBytes(1), 1, prefix);

        File script = new File(prefix, "libexec/cove/cove-patch-deb.sh");
        assertTrue(script.isFile());
        assertTrue(script.canExecute());
        assertEquals(new String(scriptBytes(1), StandardCharsets.UTF_8),
            new String(Files.readAllBytes(script.toPath()), StandardCharsets.UTF_8));
        assertTrue(CoveDebPatcherInstaller.isPatcherCurrent(script, 1));

        File hook = new File(prefix, "etc/apt/apt.conf.d/99-cove-prefix-patch");
        assertTrue(hook.isFile());
        assertEquals(CoveDebPatcherInstaller.hookConfigContent(prefix.getAbsolutePath()),
            new String(Files.readAllBytes(hook.toPath()), StandardCharsets.UTF_8));

        File link = new File(prefix, "bin/cove-patch-deb");
        assertTrue(link.exists());
        assertEquals("../libexec/cove/cove-patch-deb.sh",
            new File(link.getParentFile(), "../libexec/cove/cove-patch-deb.sh").getCanonicalPath(),
            link.getCanonicalPath());
    }

    @Test
    public void installIsIdempotent() throws Exception {
        File prefix = Files.createTempDirectory("cove-prefix").toFile();
        CoveDebPatcherInstaller.install(scriptBytes(1), 1, prefix);
        File hook = new File(prefix, "etc/apt/apt.conf.d/99-cove-prefix-patch");
        String first = new String(Files.readAllBytes(hook.toPath()), StandardCharsets.UTF_8);

        CoveDebPatcherInstaller.install(scriptBytes(1), 1, prefix);

        assertEquals(first,
            new String(Files.readAllBytes(hook.toPath()), StandardCharsets.UTF_8));
        assertTrue(new File(prefix, "libexec/cove/cove-patch-deb.sh").isFile());
        assertTrue(new File(prefix, "bin/cove-patch-deb").exists());
    }
}
