package com.pockide.environment;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** .class + library jars -> classes.dex (R8's D8, pure Java). minSdk below 21 can fail with "too many methods". */
class PcD8 implements PcStep {
    @Override public String name() { return "Convert to DEX"; }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void run(PcCtx c) throws PcException {
        PcFs.reset(c.dexDir);

        List<Path> programs = new ArrayList<>();
        for (File f : PcFs.collect(c.classesDir, ".class")) programs.add(f.toPath());
        if (PcKotlinc.classes(c).isDirectory()) {
            for (File f : PcFs.collect(PcKotlinc.classes(c), ".class")) programs.add(f.toPath());
            File kotlinStdlib = PcKotlinc.stdlib(c);
            if (kotlinStdlib != null) programs.add(kotlinStdlib.toPath());
        }
        // AndroidX libs: merge the prebuilt .dex (fast, little memory). Anything else is dexed from its jar.
        File dexRoot = c.toolchain.androidxDexDir();
        int prebuilt = 0;
        for (PcLib lib : c.project.libraries) {
            if (!lib.classesJar().isFile()) continue;
            File pre = dexRoot == null ? null : new File(dexRoot, lib.name + ".dex");
            if (pre != null && pre.isFile() && pre.length() > 50) {
                programs.add(pre.toPath());
                prebuilt++;
            } else {
                for (File jar : lib.allJars()) programs.add(jar.toPath());
            }
        }
        c.log.d("D8", "prebuilt dex used for " + prebuilt + " of " + c.project.libraries.size() + " libraries");
        if (programs.isEmpty()) throw new PcException("No classes to convert");
        List<Path> libs = new ArrayList<>();
        libs.add(c.toolchain.androidJar().toPath());

        Class<?> cmdC = PcRef.cls("com.android.tools.r8.D8Command", "R8/D8 jar");
        Class<?> d8C = PcRef.cls("com.android.tools.r8.D8", "R8/D8 jar");
        Class<?> modeC = PcRef.cls("com.android.tools.r8.CompilationMode", "R8/D8 jar");
        Class<?> outC = PcRef.cls("com.android.tools.r8.OutputMode", "R8/D8 jar");

        final StringBuilder diag = new StringBuilder();
        try {
            Object b = PcRef.callStatic(cmdC, "builder", new Class<?>[0]);
            PcRef.call(b, "setMode", new Class<?>[]{modeC}, Enum.valueOf((Class) modeC, "RELEASE"));
            PcRef.call(b, "setMinApiLevel", new Class<?>[]{int.class}, c.project.minSdk);
            PcRef.call(b, "setOutput", new Class<?>[]{Path.class, outC}, c.dexDir.toPath(), Enum.valueOf((Class) outC, "DexIndexed"));
            addPaths(b, "addLibraryFiles", libs);
            addPaths(b, "addProgramFiles", programs);
            attachDiagnostics(b, diag);
            Object cmd = PcRef.call(b, "build", new Class<?>[0]);
            PcRef.callStatic(d8C, "run", new Class<?>[]{cmdC}, cmd);
        } catch (PcException e) {
            String extra = diag.length() > 0 ? "\n" + diag : "";
            throw new PcException("D8 failed: " + e.getMessage() + extra, e);
        } catch (OutOfMemoryError e) {
            throw new PcException("D8 ran out of memory. Remove unused libraries or enable android:largeHeap in the manifest.");
        }

        if (!new File(c.dexDir, "classes.dex").isFile()) throw new PcException("D8 produced no classes.dex");
    }

    /** D8 has both a Collection and a Path... overload; use whichever this version offers. */
    private static void addPaths(Object b, String method, List<Path> paths) throws PcException {
        try {
            b.getClass().getMethod(method, Collection.class);
            PcRef.call(b, method, new Class<?>[]{Collection.class}, paths);
            return;
        } catch (NoSuchMethodException ignored) {
            // fall through to the varargs overload
        }
        PcRef.call(b, method, new Class<?>[]{Path[].class}, (Object) paths.toArray(new Path[0]));
    }

    /** Collects D8 error messages so they show in the build sheet instead of only in Logcat. Best effort. */
    private static void attachDiagnostics(Object builder, final StringBuilder sink) {
        try {
            final Class<?> hC = Class.forName("com.android.tools.r8.DiagnosticsHandler");
            Object handler = Proxy.newProxyInstance(hC.getClassLoader(), new Class<?>[]{hC}, (proxy, method, args) -> {
                String n = method.getName();
                if (n.equals("modifyDiagnosticsLevel")) return args[0];
                if ((n.equals("error") || n.equals("warning")) && args != null && args.length == 1) {
                    try {
                        Method m = args[0].getClass().getMethod("getDiagnosticMessage");
                        sink.append(n).append(": ").append(m.invoke(args[0])).append('\n');
                    } catch (Throwable ignored) {}
                }
                return null;
            });
            PcRef.call(builder, "setDiagnosticsHandler", new Class<?>[]{hC}, handler);
        } catch (Throwable ignored) {
            // older/newer D8 without this hook: keep going without it
        }
    }
}
