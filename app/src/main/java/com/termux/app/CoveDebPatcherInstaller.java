package com.termux.app;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;

import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Installs the client-side deb patcher (an APK asset) into the Cove
 * prefix so apt can repack stock Termux debs before dpkg unpacks them.
 * Files are re-asserted at app startup, so APK updates and existing
 * installs gain or refresh the patcher without a bootstrap reinstall.
 */
public class CoveDebPatcherInstaller {

    private static final String LOG_TAG = "CoveDebPatcherInstaller";

    /** Must match the marker line in the cove-patch-deb.sh asset. */
    public static final int PATCHER_VERSION = 1;

    private static final String ASSET_PATH = "cove/cove-patch-deb.sh";
    private static final String SCRIPT_REL_PATH = "libexec/cove/cove-patch-deb.sh";
    private static final String HOOK_REL_PATH = "etc/apt/apt.conf.d/99-cove-prefix-patch";
    private static final String BIN_LINK_REL_PATH = "bin/cove-patch-deb";
    private static final String BIN_LINK_TARGET = "../libexec/cove/cove-patch-deb.sh";
    private static final String MARKER_PREFIX = "# COVE_PATCHER_VERSION=";

    /** The apt.conf.d fragment routing Pre-Install-Pkgs to the patcher. */
    public static String hookConfigContent(String prefixPath) {
        return "DPkg::Pre-Install-Pkgs { \"" + prefixPath + "/bin/bash "
            + prefixPath + "/" + SCRIPT_REL_PATH + " --apt-hook\"; };\n";
    }

    /** Whether the installed script carries the expected version marker. */
    public static boolean isPatcherCurrent(File scriptFile, int expectedVersion) {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(
                new java.io.FileInputStream(scriptFile), StandardCharsets.UTF_8));
            String line;
            int scanned = 0;
            while ((line = reader.readLine()) != null && scanned < 5) {
                scanned++;
                if (line.startsWith(MARKER_PREFIX)) {
                    try {
                        return Integer.parseInt(line.substring(MARKER_PREFIX.length()).trim())
                            == expectedVersion;
                    } catch (NumberFormatException e) {
                        return false;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Write the patcher script, the apt hook config, and the bin symlink
     * into {@code prefixDir}.
     */
    public static void install(byte[] scriptBytes, int version, File prefixDir) throws IOException {
        File scriptFile = new File(prefixDir, SCRIPT_REL_PATH);
        File hookFile = new File(prefixDir, HOOK_REL_PATH);
        File binLink = new File(prefixDir, BIN_LINK_REL_PATH);

        mkdirs(scriptFile.getParentFile());
        mkdirs(hookFile.getParentFile());
        mkdirs(binLink.getParentFile());

        writeBytes(scriptFile, scriptBytes);
        // Owner-executable via java.io first (works under Robolectric's
        // real-filesystem java.io), then tighten to 0700 via Os on device.
        scriptFile.setExecutable(true, true);
        try {
            //noinspection OctalInteger
            Os.chmod(scriptFile.getAbsolutePath(), 0700);
        } catch (ErrnoException e) {
            throw new IOException(e);
        }

        writeBytes(hookFile,
            hookConfigContent(prefixDir.getAbsolutePath()).getBytes(StandardCharsets.UTF_8));

        if (lexists(binLink)) {
            binLink.delete();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.createSymbolicLink(binLink.toPath(), Paths.get(BIN_LINK_TARGET));
        } else {
            try {
                Os.symlink(BIN_LINK_TARGET, binLink.getAbsolutePath());
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }
    }

    /**
     * Install the asset patcher into the Cove prefix if anything is
     * missing or stale. Never throws: failures degrade to today's
     * behaviour (packages broken) and are logged.
     */
    public static void installIfNeeded(Context context) {
        try {
            File prefixDir = TermuxConstants.TERMUX_PREFIX_DIR;
            File scriptFile = new File(prefixDir, SCRIPT_REL_PATH);
            File hookFile = new File(prefixDir, HOOK_REL_PATH);
            File binLink = new File(prefixDir, BIN_LINK_REL_PATH);
            String expectedHook = hookConfigContent(prefixDir.getAbsolutePath());

            if (isPatcherCurrent(scriptFile, PATCHER_VERSION)
                && expectedHook.equals(readTextFile(hookFile))
                && BIN_LINK_TARGET.equals(readSymlink(binLink))) {
                return;
            }

            byte[] scriptBytes = readAsset(context);
            if (scriptBytes == null) {
                Logger.logErrorExtended(LOG_TAG,
                    "Failed to read deb patcher asset \"" + ASSET_PATH + "\"");
                return;
            }
            install(scriptBytes, PATCHER_VERSION, prefixDir);
            Logger.logVerbose(LOG_TAG, "Installed Cove deb patcher into " + prefixDir);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG,
                "Failed to install Cove deb patcher", e);
        }
    }

    private static void mkdirs(File dir) throws IOException {
        if (dir != null && !dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw new IOException("Failed to create directory " + dir);
        }
    }

    private static void writeBytes(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static String readTextFile(File file) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            new java.io.FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder content = new StringBuilder();
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                content.append(buffer, 0, read);
            }
            return content.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAsset(Context context) {
        try (InputStream in = context.getAssets().open(ASSET_PATH);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether any file (including a dangling symlink) exists at the path. */
    private static boolean lexists(File file) {
        try {
            Os.lstat(file.getAbsolutePath());
            return true;
        } catch (Exception e) {
            return file.exists();
        }
    }

    private static String readSymlink(File file) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return Files.readSymbolicLink(file.toPath()).toString();
            }
            return Os.readlink(file.getAbsolutePath());
        } catch (Exception e) {
            return null;
        }
    }

}
