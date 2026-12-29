package com.pockide.environment;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The tools when the data part (android.jar, AndroidX, signing key) comes from the downloaded ToolchainPack
 * instead of the APK. aapt2 still runs from the app's library folder, which is the only place Android 10+ allows.
 */
final class PcDownloadedTools implements PcToolchain {
    private final Context ctx;
    private final File root;

    PcDownloadedTools(Context context) {
        this.ctx = context.getApplicationContext();
        this.root = ToolchainPack.dir(ctx);
    }

    @Override public String name() { return "Downloaded toolchain"; }

    @Override
    public void prepare(PcLog log) throws PcException {
        if (!ToolchainPack.installed(ctx)) throw new PcException("The toolchain is not downloaded yet. Open Build > On this phone and tap Download.");
        aapt2Command();
    }

    @Override
    public List<String> aapt2Command() throws PcException {
        File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libaapt2.so");
        if (!so.isFile()) throw new PcException("libaapt2.so not found in " + so.getParent() + "\nThis phone's CPU is not supported by the on-device build.");
        List<String> cmd = new ArrayList<>();
        cmd.add(so.getAbsolutePath());
        return cmd;
    }

    @Override public File androidJar() throws PcException { return need(new File(root, "android.jar")); }
    @Override public File signKey()    throws PcException { return need(new File(root, "testkey.pk8")); }
    @Override public File signCert()   throws PcException { return need(new File(root, "testkey.x509.pem")); }

    @Override public File lambdaStubs() {
        File f = new File(root, "core-lambda-stubs.jar");
        return f.isFile() ? f : null;
    }

    @Override public File androidxDir() {
        File d = new File(root, "androidx");
        return d.isDirectory() ? d : null;
    }

    @Override public File androidxDexDir() {
        File d = new File(root, "androidx_dex");
        return d.isDirectory() ? d : null;
    }

    private File need(File f) throws PcException {
        if (!f.isFile()) throw new PcException("Missing tool file: " + f.getName() + " (download the toolchain again)");
        return f;
    }
}
