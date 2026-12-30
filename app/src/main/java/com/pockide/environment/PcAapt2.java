package com.pockide.environment;


import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Resources: aapt2 compile (per res folder) then aapt2 link -> generated.apk.res + gen/R.java */
final class PcAapt2 implements PcStep {
    @Override public String name() { return "Compile resources"; }

    @Override
    public void run(PcCtx c) throws PcException {
        PcProject p = c.project;
        if (p.manifest == null || !p.manifest.isFile()) throw new PcException("AndroidManifest.xml not found");

        PcFs.reset(c.compiledResDir);
        PcFs.reset(c.genDir);

        // Libraries first, project last: with --auto-add-overlay the later one wins.
        List<File> zips = new ArrayList<>();
        int i = 0;
        for (PcLib lib : p.libraries) {
            if (lib.hasRes()) zips.add(compile(c, lib.resDir(), i++));
        }
        for (File res : p.resDirs) {
            if (res.isDirectory()) zips.add(compile(c, res, i++));
        }

        c.log.progress("AAPT2 > Linking resources");
        List<String> cmd = new ArrayList<>(c.toolchain.aapt2Command());
        cmd.add("link");
        cmd.add("--allow-reserved-package-id");
        cmd.add("--no-version-vectors");
        cmd.add("--no-version-transitions");
        cmd.add("--auto-add-overlay");
        cmd.add("--min-sdk-version");    cmd.add(String.valueOf(p.minSdk));
        cmd.add("--target-sdk-version"); cmd.add(String.valueOf(p.targetSdk));
        cmd.add("--version-code");       cmd.add(String.valueOf(p.versionCode));
        cmd.add("--version-name");       cmd.add(p.versionName);
        if (!p.appId().equals(p.packageName)) { cmd.add("--rename-manifest-package"); cmd.add(p.appId()); }
        cmd.add("-I"); cmd.add(c.toolchain.androidJar().getAbsolutePath());
        if (p.assetsDir != null && p.assetsDir.isDirectory()) { cmd.add("-A"); cmd.add(p.assetsDir.getAbsolutePath()); }
        for (PcLib lib : p.libraries) {            // assets that come inside AARs (project assets win on a name clash)
            if (lib.hasAssets()) { cmd.add("-A"); cmd.add(lib.assetsDir().getAbsolutePath()); }
        }
        for (File z : zips) { cmd.add("-R"); cmd.add(z.getAbsolutePath()); }
        cmd.add("--java");     cmd.add(c.genDir.getAbsolutePath());
        cmd.add("--manifest"); cmd.add(p.manifest.getAbsolutePath());

        Set<String> extra = new LinkedHashSet<>();
        for (PcLib lib : p.libraries) {
            String pkg = lib.packageName();
            if (pkg != null && !pkg.equals(p.packageName)) extra.add(pkg);
        }
        if (!extra.isEmpty()) {
            cmd.add("--extra-packages");
            cmd.add(join(extra, ":"));
        }
        cmd.add("-o"); cmd.add(c.resApk.getAbsolutePath());

        PcProc.Result r = PcProc.run(cmd, null);
        if (!r.ok() || !c.resApk.isFile()) {
            throw new PcException("AAPT2 link failed (exit " + r.exitCode + ")\n" + r.output);
        }
        if (!r.output.trim().isEmpty()) c.log.w("AAPT2", r.output.trim());
    }

    private File compile(PcCtx c, File resDir, int index) throws PcException {
        c.log.progress("AAPT2 > Compiling resources (" + resDir.getParentFile().getName() + ")");
        File out = new File(c.compiledResDir, "res" + index + ".zip");
        List<String> cmd = new ArrayList<>(c.toolchain.aapt2Command());
        cmd.add("compile");
        cmd.add("--dir"); cmd.add(resDir.getAbsolutePath());
        cmd.add("-o");    cmd.add(out.getAbsolutePath());
        PcProc.Result r = PcProc.run(cmd, null);
        if (!r.ok() || !out.isFile()) {
            throw new PcException("AAPT2 compile failed for " + resDir + " (exit " + r.exitCode + ")\n" + r.output);
        }
        return out;
    }

    private static String join(Set<String> s, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String x : s) { if (sb.length() > 0) sb.append(sep); sb.append(x); }
        return sb.toString();
    }
}
