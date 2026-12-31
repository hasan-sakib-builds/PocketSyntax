package com.pockide.environment;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/** Java -> .class with the Eclipse compiler (pure Java, runs inside the app process). */
class PcEcj implements PcStep {
    @Override public String name() { return "Compile Java"; }

    @Override
    public void run(PcCtx c) throws PcException {
        PcProject p = c.project;
        PcFs.reset(c.classesDir);

        List<File> sources = new ArrayList<>();
        StringBuilder sourcePath = new StringBuilder();
        for (File dir : p.javaDirs) {
            if (dir != null && dir.isDirectory()) {
                PcFs.collect(dir, ".java", sources);
                if (sourcePath.length() > 0) sourcePath.append(':');
                sourcePath.append(dir.getAbsolutePath());
            } else {
                c.log.w("ECJ", "Java folder missing, skipped: " + dir);
            }
        }
        if (c.genDir.isDirectory()) {
            PcFs.collect(c.genDir, ".java", sources);
            if (sourcePath.length() > 0) sourcePath.append(':');
            sourcePath.append(c.genDir.getAbsolutePath());
        }
        if (sources.isEmpty()) throw new PcException("No .java files found, nothing to compile");

        StringBuilder cp = new StringBuilder(c.toolchain.androidJar().getAbsolutePath());
        for (PcLib lib : p.libraries) {
            for (File jar : lib.allJars()) cp.append(':').append(jar.getAbsolutePath());
        }
        if (PcKotlinc.classes(c).isDirectory()) cp.append(':').append(PcKotlinc.classes(c).getAbsolutePath());
        File kotlinStdlib = PcKotlinc.stdlib(c);
        if (kotlinStdlib != null) cp.append(':').append(kotlinStdlib.getAbsolutePath());
        File stubs = c.toolchain.lambdaStubs();
        if (stubs != null) cp.append(':').append(stubs.getAbsolutePath());

        List<String> args = new ArrayList<>();
        args.add("-source"); args.add(p.javaVersion);
        args.add("-target"); args.add(p.javaVersion);
        args.add("-proc:none");
        args.add("-nowarn");
        args.add("-d");  args.add(c.classesDir.getAbsolutePath());
        args.add("-cp"); args.add(cp.toString());
        args.add("-sourcepath"); args.add(sourcePath.toString());
        for (File f : sources) args.add(f.getAbsolutePath());

        Class<?> mainCls = PcRef.cls("org.eclipse.jdt.internal.compiler.batch.Main", "ECJ jar");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        PrintWriter outW = new PrintWriter(out);
        PrintWriter errW = new PrintWriter(err);

        boolean ok;
        int errors;
        try {
            Constructor<?> ctor = null;
            for (Constructor<?> k : mainCls.getConstructors()) {
                if (k.getParameterTypes().length == 5) { ctor = k; break; }
            }
            if (ctor == null) throw new PcException("This ECJ version has no 5-argument Main constructor");
            Object main = ctor.newInstance(outW, errW, Boolean.FALSE, null, null);
            ok = (Boolean) PcRef.call(main, "compile", new Class<?>[]{String[].class}, (Object) args.toArray(new String[0]));
            errors = mainCls.getField("globalErrorsCount").getInt(main);
        } catch (PcException e) {
            outW.flush(); errW.flush();
            throw new PcException(e.getMessage() + "\n" + err + out, e);
        } catch (Throwable t) {
            outW.flush(); errW.flush();
            throw new PcException("ECJ crashed: " + PcRef.describe(PcRef.root(t)) + "\n" + err + out, t);
        }
        outW.flush(); errW.flush();

        if (!ok || errors > 0) {
            String text = (err.toString() + "\n" + out.toString()).trim();
            if (text.contains("no longer supported")) {
                text += "\n\nHint: this ECJ does not support -source " + p.javaVersion + ". Use 1.8 or higher.";
            }
            throw new PcException("Java compilation failed (" + errors + " error(s))\n" + text);
        }
        if (PcFs.collect(c.classesDir, ".class").isEmpty()) {
            throw new PcException("ECJ finished but produced no .class files");
        }
    }
}
