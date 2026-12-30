package com.pockide.environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Map;

/** Writes BuildConfig.java into gen/ (after aapt2, before ECJ). */
final class PcBuildConfig implements PcStep {
    @Override public String name() { return "Generate BuildConfig"; }

    @Override
    public void run(PcCtx c) throws PcException {
        PcProject p = c.project;
        String path = p.packageName.replace('.', '/') + "/BuildConfig.java";
        for (File dir : p.javaDirs) if (new File(dir, path).isFile()) return;   // the project has its own
        File out = new File(c.genDir, path);
        out.getParentFile().mkdirs();
        try (OutputStream o = new FileOutputStream(out)) {
            o.write(source(p).getBytes("UTF-8"));
        } catch (java.io.IOException e) {
            throw new PcException("Could not write BuildConfig: " + e.getMessage(), e);
        }
    }

    static String source(PcProject p) {
        StringBuilder s = new StringBuilder("package " + p.packageName + ";\n\npublic final class BuildConfig {\n");
        field(s, "boolean", "DEBUG", "true");
        field(s, "String", "APPLICATION_ID", quote(p.appId()));
        field(s, "String", "BUILD_TYPE", quote("debug"));
        field(s, "int", "VERSION_CODE", String.valueOf(p.versionCode));
        field(s, "String", "VERSION_NAME", quote(p.versionName));
        for (Map.Entry<String, String[]> e : p.buildConfigFields.entrySet())
            field(s, e.getValue()[0], e.getKey(), e.getValue()[1]);
        return s.append("}\n").toString();
    }

    private static void field(StringBuilder s, String type, String name, String value) {
        s.append("    public static final ").append(type).append(' ').append(name).append(" = ").append(value).append(";\n");
    }

    private static String quote(String v) {
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
