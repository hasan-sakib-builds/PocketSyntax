package com.pockide.environment;

import java.io.File;
import java.util.Arrays;
import java.util.List;

/** Runs the on-device build steps in order and reports each one to the build sheet. */
final class PcPipeline {
    private PcPipeline() {}

    /** The build sheet implements this (see GitHubBuild.startLocal). */
    interface Events {
        void onStepStart(String name);
        void onStepEnd(boolean ok, String detail);
        void onNote(String note);
        boolean isCancelled();
    }

    static PcResult run(PcProject project, PcToolchain tools, PcLog log, Events ev) {
        long start = System.currentTimeMillis();
        boolean inStep = false;
        try {
            if (project.workDir == null) throw new PcException("Work folder not set");

            ev.onStepStart("Prepare tools");
            inStep = true;
            tools.prepare(log);
            if (project.useAndroidx) {
                File dir = tools.androidxDir();
                if (dir == null) {
                    throw new PcException("This project uses AndroidX but assets/toolchain/androidx-core.zip is missing.");
                }
                for (PcLib lib : PcLib.scan(dir)) {
                    if (project.excludedBuiltIns.contains(lib.name)) continue;   // a newer downloaded version replaces it
                    if (!has(project, lib)) project.libraries.add(lib);
                }
            }
            ev.onStepEnd(true, null);
            inStep = false;

            PcCtx ctx = new PcCtx(project, tools, log);
            PcFs.reset(ctx.binDir);

            List<PcStep> steps = Arrays.<PcStep>asList(new PcManifestMerge(), new PcAapt2(), new PcBuildConfig(), new PcKotlinc(), new PcEcj(), new PcD8(), new PcPackage(), new PcSign());
            for (PcStep s : steps) {
                if (ev.isCancelled()) throw new PcException("Stopped.");
                ev.onStepStart(s.name());
                inStep = true;
                s.run(ctx);
                ev.onStepEnd(true, null);
                inStep = false;
            }
            return PcResult.ok(ctx.signedApk, System.currentTimeMillis() - start).withNotes(project.notes());
        } catch (PcException e) {
            if (inStep) ev.onStepEnd(false, firstLine(e.getMessage()));
            return PcResult.fail(String.valueOf(e.getMessage()), System.currentTimeMillis() - start).withNotes(project.notes());
        } catch (Throwable t) {
            if (inStep) ev.onStepEnd(false, firstLine(String.valueOf(t)));
            return PcResult.fail("Unexpected error: " + t, System.currentTimeMillis() - start).withNotes(project.notes());
        }
    }

    private static boolean has(PcProject p, PcLib l) {
        for (PcLib x : p.libraries) if (x.name.equals(l.name)) return true;
        return false;
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        String f = i < 0 ? s : s.substring(0, i);
        return f.length() > 140 ? f.substring(0, 140) + "…" : f;
    }
}
