package com.pockide.environment;

import java.io.*;
import java.net.URL;
import java.util.*;

/** .kt -> .class with the Kotlin compiler, called by reflection so the app also builds without it. */
final class PcKotlinc implements PcStep {
    static final String VERSION = "2.4.0";
    private static final String COMPILER = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler";

    private static final String PACK = "kotlin-compiler-" + VERSION + ".apk";
    private static final String PACK_URL = "https://github.com/hasan-sakib-builds/PocketSyntax/releases/download/kotlin-pack-" + VERSION + "-r2/" + PACK;
    private static final String PACK_SHA256 = "9742b194fb38ae7cc31dfaf2409fb43f261016de1eb95db8be324a5e68d68939";
    private static ClassLoader loader;

    /** The compiler is downloaded on first use; its dex needs Android 8. */
    static boolean available() { return android.os.Build.VERSION.SDK_INT >= 26; }

    private static synchronized ClassLoader compiler(PcCtx c) throws PcException {
        if (loader != null) return loader;
        File pack = new File(c.project.workDir.getParentFile(), PACK);
        if (!PACK_SHA256.equals(sha256(pack))) {
            pack.delete();
            download(PACK_URL, pack, "Kotlin compiler (23 MB, once)");
            if (!PACK_SHA256.equals(sha256(pack))) {
                pack.delete();
                throw new PcException("The downloaded Kotlin compiler is damaged. Try again.");
            }
        }
        pack.setReadOnly();     // Android 14 refuses to load writable code
        // Parent = boot classes only, so the app's own older kotlin-stdlib cannot shadow the compiler's.
        loader = new dalvik.system.DexClassLoader(pack.getAbsolutePath(), null, null, android.content.Context.class.getClassLoader());
        return loader;
    }

    private static String sha256(File f) {
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            return String.format("%064x", new java.math.BigInteger(1, d.digest()));
        } catch (Exception e) {
            return null;
        }
    }

    static File classes(PcCtx c) { return new File(c.binDir, "kotlin"); }

    /** kotlin-stdlib to add to the app, or null if unused or already among the project's libraries. */
    static File stdlib(PcCtx c) {
        if (!classes(c).isDirectory()) return null;
        for (PcLib lib : c.project.libraries) if (lib.name.startsWith("kotlin-stdlib-" )) return null;
        File f = cached(c);
        return f.isFile() ? f : null;
    }

    private static File cached(PcCtx c) {
        return new File(c.project.workDir.getParentFile(), "kotlin-stdlib-" + VERSION + ".jar");
    }

    @Override public String name() { return "Compile Kotlin"; }

    @Override
    public void run(PcCtx c) throws PcException {
        PcFs.reset(classes(c));
        List<File> kotlin = new ArrayList<>();
        Set<File> dirs = new LinkedHashSet<>();
        for (File dir : c.project.javaDirs) {
            dirs.add(dir);
            dirs.add(new File(dir.getParentFile(), "kotlin"));
        }
        for (File dir : dirs) if (dir.isDirectory()) PcFs.collect(dir, ".kt", kotlin);
        if (kotlin.isEmpty()) {
            PcFs.reset(classes(c));
            classes(c).delete();
            return;
        }
        if (!available()) throw new PcException("Kotlin on the phone needs Android 8 or newer. Use the GitHub build.");

        StringBuilder cp = new StringBuilder(c.toolchain.androidJar().getAbsolutePath());
        boolean hasStdlib = false;
        for (PcLib lib : c.project.libraries) {
            hasStdlib |= lib.name.startsWith("kotlin-stdlib-");
            for (File jar : lib.allJars()) cp.append(':').append(jar.getAbsolutePath());
        }
        if (!hasStdlib) cp.append(':').append(downloadStdlib(c).getAbsolutePath());

        List<String> args = new ArrayList<>(Arrays.asList(
                "-no-jdk", "-no-stdlib", "-no-reflect", "-jvm-target", "1.8", "-module-name", "app",
                "-classpath", cp.toString(), "-d", classes(c).getAbsolutePath()));
        for (File f : kotlin) args.add(f.getAbsolutePath());
        dirs.add(c.genDir);     // Java sources are read so Kotlin can see R, BuildConfig and Java classes
        for (File dir : dirs) if (dir.isDirectory()) args.add(dir.getAbsolutePath());

        ClassLoader kotlinc = compiler(c);
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(kotlinc);
            Class<?> cls = kotlinc.loadClass(COMPILER);
            Object exit = cls.getMethod("exec", PrintStream.class, String[].class)
                    .invoke(cls.getConstructor().newInstance(), new PrintStream(log), args.toArray(new String[0]));
            if (!"OK".equals(String.valueOf(exit))) throw new PcException("Kotlin compilation failed\n" + log);
        } catch (PcException e) {
            throw e;
        } catch (OutOfMemoryError e) {
            throw new PcException("The Kotlin compiler ran out of memory on this phone. Use the GitHub build.");
        } catch (Throwable t) {
            throw new PcException("Kotlin compiler crashed: " + PcRef.describe(PcRef.root(t)) + "\n" + log, t);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static File downloadStdlib(PcCtx c) throws PcException {
        File out = cached(c);
        if (!out.isFile())
            download("https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/" + VERSION + "/" + out.getName(), out, "Kotlin standard library");
        return out;
    }

    private static void download(String url, File out, String what) throws PcException {
        File tmp = new File(out.getPath() + ".part");
        try (InputStream in = new URL(url).openStream(); OutputStream o = new FileOutputStream(tmp)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        } catch (IOException e) {
            tmp.delete();
            throw new PcException("Could not download the " + what + " (internet needed): " + e.getMessage(), e);
        }
        if (!tmp.renameTo(out)) throw new PcException("Could not save the " + what);
    }
}
