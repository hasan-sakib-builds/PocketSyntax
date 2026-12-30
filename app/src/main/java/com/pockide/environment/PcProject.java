package com.pockide.environment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Plain description of what to build. No Android classes, so it is easy to test. */
final class PcProject {
    public File workDir;                         // all build output goes under here
    public File manifest;                        // AndroidManifest.xml
    public File assetsDir;                       // optional
    public final List<File> javaDirs = new ArrayList<>();
    public final List<File> resDirs  = new ArrayList<>();
    public final List<PcLib> libraries = new ArrayList<>();

    public String packageName = "com.example.app";
    public String applicationId;                  // installed package id; packageName is the namespace
    public final java.util.Map<String, String[]> buildConfigFields = new java.util.LinkedHashMap<>();
    String appId() { return applicationId != null ? applicationId : packageName; }
    public int minSdk = 21;
    public int targetSdk = 33;
    public int versionCode = 1;
    public String versionName = "1.0";
    public String javaVersion = "1.8";
    public boolean useAndroidx = false;          // adds every lib from PcToolchain.androidxDir()

    /** Messages the user must see in the build sheet (substitutions, overrides, skipped or unsupported items). */
    public final List<String> notices = new ArrayList<>();
    /** Built-in AndroidX libraries (folder names) that a newer downloaded version replaces. */
    public final java.util.Set<String> excludedBuiltIns = new java.util.HashSet<>();

    public void note(String text) {
        if (text != null && text.length() > 0 && !notices.contains(text)) notices.add(text);
    }

    public String notes() {
        StringBuilder sb = new StringBuilder();
        for (String n : notices) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(n);
        }
        return sb.toString();
    }
}
