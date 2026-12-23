package com.pockide.environment;

import java.io.File;

final class PcCtx {
    public final PcProject project;
    public final PcToolchain toolchain;
    public final PcLog log;

    public final File binDir;
    public final File genDir;
    public final File classesDir;
    public final File dexDir;
    public final File compiledResDir;
    public final File resApk;        // aapt2 link output
    public final File unsignedApk;
    public final File signedApk;

    public PcCtx(PcProject p, PcToolchain t, PcLog log) {
        this.project = p; this.toolchain = t; this.log = log;
        binDir = new File(p.workDir, "bin");
        genDir = new File(p.workDir, "gen");
        classesDir = new File(binDir, "classes");
        dexDir = new File(binDir, "dex");
        compiledResDir = new File(binDir, "compiled");
        resApk = new File(binDir, "generated.apk.res");
        unsignedApk = new File(binDir, "unsigned.apk");
        signedApk = new File(binDir, "app-signed.apk");
    }
}
