package com.pockide.environment;

import java.io.File;
import java.util.List;

/**
 * Where the tools come from. The pipeline only talks to this interface, so the
 * Play (bundled) and GitHub (download) options stay in separate classes.
 */
interface PcToolchain {
    String name();

    /** Make sure every file below exists. May extract assets or download. Blocking. */
    void prepare(PcLog log) throws PcException;

    /** Command prefix that starts aapt2, e.g. ["/data/app/.../libaapt2.so"]. */
    List<String> aapt2Command() throws PcException;

    File androidJar() throws PcException;

    /** core-lambda-stubs.jar for ECJ, or null if not needed. */
    File lambdaStubs();

    /** Folder of AndroidX libs (each sub-folder has classes.jar), or null. */
    File androidxDir();

    /** Folder of prebuilt <libname>.dex files for the AndroidX libs, or null. D8 merges these instead of re-dexing jars. */
    File androidxDexDir();

    /** PKCS#8 private key (.pk8) and X.509 certificate (.pem) used to sign the APK. */
    File signKey() throws PcException;
    File signCert() throws PcException;
}
