package com.pockide.environment;

import android.content.Context;


import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * OPTION 1 - PLAY STORE FRIENDLY.
 *
 * Nothing is downloaded. Everything ships inside the APK:
 *   jniLibs/<abi>/libaapt2.so              -> executed from nativeLibraryDir (allowed on API 29+)
 *   assets/toolchain/android.jar.zip
 *   assets/toolchain/core-lambda-stubs.jar (optional, needed for lambdas)
 *   assets/toolchain/androidx-core.zip     (optional)
 *   assets/toolchain/signing.zip           (testkey.pk8 + testkey.x509.pem)
 *
 * The manifest must have android:extractNativeLibs="true" on <application>,
 * otherwise nativeLibraryDir is empty and aapt2 cannot be found.
 */
final class PcBundledTools implements PcToolchain {
    private static final String ASSET_DIR = "toolchain/";
    // Bump when you replace an asset, so old extracted copies are refreshed.
    private static final String ASSET_VERSION = "2";

    private final Context ctx;
    private final File root;

    public PcBundledTools(Context context) {
        this.ctx = context.getApplicationContext();
        this.root = new File(ctx.getFilesDir(), "toolchain-bundled");
    }

    @Override public String name() { return "Bundled (Play Store)"; }

    @Override
    public void prepare(PcLog log) throws PcException {
        File marker = new File(root, ".v" + ASSET_VERSION);
        if (!marker.exists()) {
            log.progress("Preparing tools (first run)...");
            PcFs.deleteRecursive(root);
            root.mkdirs();
            extractZip("android.jar.zip", root, true);
            extractZip("signing.zip", root, true);
            extractZip("androidx-core.zip", new File(root, "androidx"), false);
            extractZip("androidx-dex.zip", new File(root, "androidx_dex"), false);
            copyAsset("core-lambda-stubs.jar", new File(root, "core-lambda-stubs.jar"), false);
            try { marker.createNewFile(); } catch (Exception ignored) {}
        }
        aapt2Command();   // fail early with a clear message
    }

    @Override
    public List<String> aapt2Command() throws PcException {
        File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libaapt2.so");
        if (!so.isFile()) {
            throw new PcException("libaapt2.so not found in " + so.getParent()
                    + "\nPut it in jniLibs/<abi>/ and set android:extractNativeLibs=\"true\".");
        }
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
        if (!f.isFile()) throw new PcException("Missing tool file: " + f.getName() + " (check assets/toolchain/)");
        return f;
    }

    private void extractZip(String asset, File dest, boolean required) throws PcException {
        try (InputStream in = ctx.getAssets().open(ASSET_DIR + asset)) {
            PcFs.unzip(in, dest);
        } catch (Exception e) {
            if (required) throw new PcException("Cannot extract assets/" + ASSET_DIR + asset + ": " + e.getMessage(), e);
        }
    }

    private void copyAsset(String asset, File dest, boolean required) throws PcException {
        try (InputStream in = ctx.getAssets().open(ASSET_DIR + asset)) {
            PcFs.copy(in, dest);
        } catch (Exception e) {
            if (required) throw new PcException("Cannot copy assets/" + ASSET_DIR + asset + ": " + e.getMessage(), e);
        }
    }
}
