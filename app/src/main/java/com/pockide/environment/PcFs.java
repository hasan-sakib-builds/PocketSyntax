package com.pockide.environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class PcFs {
    private PcFs() {}

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    public static void reset(File dir) throws PcException {
        deleteRecursive(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new PcException("Cannot create folder: " + dir);
    }

    public static void collect(File dir, String suffix, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collect(k, suffix, out);
            else if (k.getName().endsWith(suffix)) out.add(k);
        }
    }

    public static List<File> collect(File dir, String suffix) {
        List<File> out = new ArrayList<>();
        collect(dir, suffix, out);
        return out;
    }

    public static void copy(InputStream in, File dest) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Unzip with zip-slip protection (entries may not escape {@code dest}). */
    public static void unzip(InputStream raw, File dest) throws IOException {
        dest.mkdirs();
        String root = dest.getCanonicalPath() + File.separator;
        try (ZipInputStream zin = new ZipInputStream(raw)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                File out = new File(dest, e.getName());
                if (!out.getCanonicalPath().startsWith(root)) {
                    throw new IOException("Blocked zip entry outside target: " + e.getName());
                }
                if (e.isDirectory()) { out.mkdirs(); continue; }
                copy(zin, out);
            }
        }
    }
}
