package com.pockide.environment;


import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Builds unsigned.apk without any extra library:
 *   resources/manifest from aapt2  +  classes*.dex  +  non-class files of library jars.
 * resources.arsc is stored uncompressed and 4-byte aligned, which Android 11+ requires
 * for apps with targetSdk 30+.
 */
final class PcPackage implements PcStep {
    @Override public String name() { return "Package APK"; }

    @Override
    public void run(PcCtx c) throws PcException {
        c.log.progress("Packaging APK");
        Set<String> seen = new HashSet<>();
        try (Counting counting = new Counting(new BufferedOutputStream(new FileOutputStream(c.unsignedApk)));
             ZipOutputStream zos = new ZipOutputStream(counting)) {

            // 1. everything aapt2 made (AndroidManifest.xml, resources.arsc, res/, assets/)
            try (ZipFile zf = new ZipFile(c.resApk)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory() || !seen.add(e.getName())) continue;
                    byte[] data = readAll(zf.getInputStream(e));
                    if (e.getName().equals("resources.arsc")) putStoredAligned(zos, counting, e.getName(), data);
                    else putDeflated(zos, e.getName(), data);
                }
            }

            // 2. dex files, classes.dex first
            File[] dexes = c.dexDir.listFiles();
            if (dexes == null || dexes.length == 0) throw new PcException("No dex files to package");
            Arrays.sort(dexes, (a, b) -> {
                if (a.getName().equals("classes.dex")) return -1;
                if (b.getName().equals("classes.dex")) return 1;
                return a.getName().compareTo(b.getName());
            });
            for (File d : dexes) {
                if (!d.getName().endsWith(".dex")) continue;
                putDeflated(zos, d.getName(), readAll(new java.io.FileInputStream(d)));
            }

            // 3. non-class resources from library jars (skip signatures and manifests)
            for (PcLib lib : c.project.libraries) {
                for (File jar : lib.allJars()) {
                    try (ZipFile zf = new ZipFile(jar)) {
                        Enumeration<? extends ZipEntry> en = zf.entries();
                        while (en.hasMoreElements()) {
                            ZipEntry e = en.nextElement();
                            String n = e.getName();
                            if (e.isDirectory() || n.endsWith(".class") || skip(n)) continue;
                            if (!seen.add(n)) { c.log.d("Package", "Duplicate skipped: " + n + " (" + lib.name + ")"); continue; }
                            putDeflated(zos, n, readAll(zf.getInputStream(e)));
                        }
                    }
                }
            }

            // 4. native libraries that come inside AARs: jni/<abi>/*.so -> lib/<abi>/*.so
            //    Stored (not compressed) and aligned to 16 KB, so they also work with extractNativeLibs=false.
            for (PcLib lib : c.project.libraries) {
                File[] abis = lib.jniDir().listFiles();
                if (abis == null) continue;
                Arrays.sort(abis);
                for (File abi : abis) {
                    File[] sos = abi.isDirectory() ? abi.listFiles() : null;
                    if (sos == null) continue;
                    Arrays.sort(sos);
                    for (File so : sos) {
                        if (!so.isFile() || !so.getName().endsWith(".so")) continue;
                        String entry = "lib/" + abi.getName() + "/" + so.getName();
                        if (!seen.add(entry)) { c.log.d("Package", "Duplicate native library skipped: " + entry + " (" + lib.name + ")"); continue; }
                        byte[] data = readAll(new java.io.FileInputStream(so));
                        putStoredAligned(zos, counting, entry, data, 16384);
                        if (!is16kAligned(data)) {
                            c.project.note("Native library " + entry + " (from an AAR) is not 16 KB aligned. "
                                    + "Google Play requires 16 KB alignment for 64-bit libraries when an app targets Android 15 or newer.");
                        }
                    }
                }
            }
        } catch (PcException e) {
            throw e;
        } catch (IOException e) {
            throw new PcException("Packaging failed: " + e.getMessage(), e);
        }
    }

    private static boolean skip(String n) {
        String u = n.toUpperCase();
        if (u.equals("AndroidManifest.xml".toUpperCase())) return true;
        if (!u.startsWith("META-INF/")) return false;
        return u.equals("META-INF/MANIFEST.MF") || u.endsWith(".SF") || u.endsWith(".RSA")
                || u.endsWith(".DSA") || u.endsWith(".EC");
    }

    private static void putDeflated(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.DEFLATED);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static void putStoredAligned(ZipOutputStream zos, Counting out, String name, byte[] data) throws IOException {
        putStoredAligned(zos, out, name, data, 4);
    }

    /** True unless this is a 64-bit ELF with a LOAD segment that is not aligned to 16 KB. Other files pass. */
    static boolean is16kAligned(byte[] d) {
        if (d.length < 64 || d[0] != 0x7f || d[1] != 'E' || d[2] != 'L' || d[3] != 'F' || d[4] != 2 || d[5] != 1) return true;
        long phoff = le(d, 0x20, 8);
        int phentsize = (int) le(d, 0x36, 2), phnum = (int) le(d, 0x38, 2);
        for (int i = 0; i < phnum; i++) {
            int o = (int) (phoff + (long) i * phentsize);
            if (o < 0 || o + 56 > d.length) return false;
            if (le(d, o, 4) != 1) continue;                       // PT_LOAD only
            long offset = le(d, o + 8, 8), vaddr = le(d, o + 16, 8), align = le(d, o + 48, 8);
            if (align < 0x4000 || ((offset - vaddr) % 0x4000) != 0) return false;
        }
        return true;
    }

    private static long le(byte[] d, int off, int n) {
        long v = 0;
        for (int i = n - 1; i >= 0; i--) v = (v << 8) | (d[off + i] & 0xffL);
        return v;
    }

    private static void putStoredAligned(ZipOutputStream zos, Counting out, String name, byte[] data, int align) throws IOException {
        zos.flush();
        int nameLen = name.getBytes("UTF-8").length;
        int pad = (int) ((align - ((out.count + 30 + nameLen) % align)) % align);
        byte[] extra = null;
        if (align <= 4) {
            if (pad > 0) extra = new byte[pad];                 // up to 3 zero bytes, as before
        } else if (pad > 0) {
            if (pad < 4) pad += align;                          // a valid extra field needs at least 4 bytes
            extra = new byte[pad];
            extra[0] = 0x35; extra[1] = (byte) 0xD9;            // 0xD935: the id zipalign uses for padding
            int len = pad - 4;
            extra[2] = (byte) (len & 0xff); extra[3] = (byte) ((len >> 8) & 0xff);
        }
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.STORED);
        e.setSize(data.length);
        e.setCompressedSize(data.length);
        CRC32 crc = new CRC32();
        crc.update(data);
        e.setCrc(crc.getValue());
        if (extra != null) e.setExtra(extra);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = i.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    /** Counts bytes written so far, so we know the offset of the next zip entry. */
    private static final class Counting extends FilterOutputStream {
        long count;
        Counting(OutputStream o) { super(o); }
        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
    }
}
