package com.termux.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
public class TermuxInstallerTest {

    private static byte[] zipWithEntries(String... names) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(new byte[]{1, 2, 3});
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private File writeTempZip(byte[] bytes) throws Exception {
        File file = File.createTempFile("bootstrap-test", ".zip");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        return file;
    }

    @Test
    public void isBootstrapArchiveAcceptsBootstrapZip() throws Exception {
        File zip = writeTempZip(zipWithEntries("SYMLINKS.txt", "bin/bash"));
        assertTrue(TermuxInstaller.isBootstrapArchive(zip));
    }

    @Test
    public void isBootstrapArchiveRejectsZipWithoutBash() throws Exception {
        File zip = writeTempZip(zipWithEntries("SYMLINKS.txt", "bin/sh"));
        assertFalse(TermuxInstaller.isBootstrapArchive(zip));
    }

    @Test
    public void loadZipBytesPrefersLocalBootstrapFile() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File local = TermuxInstaller.getLocalBootstrapZipFile(context);
        local.getParentFile().mkdirs();
        byte[] expected = zipWithEntries("SYMLINKS.txt", "bin/bash");
        try (FileOutputStream out = new FileOutputStream(local)) {
            out.write(expected);
        }
        assertArrayEquals(expected, TermuxInstaller.loadZipBytes(context));
    }
}
