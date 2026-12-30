package com.pockide.environment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text-level reading of build.gradle(.kts) for a debug build. Not a Gradle interpreter. */
final class PcGradle {
    private PcGradle() {}

    /** Why this project needs real Gradle, or null if the on-device build can try it. */
    static String needsGradle(java.io.File dir) {
        if (hasKotlin(dir, 0)) return "Kotlin files";
        if (new java.io.File(dir, "gradle/libs.versions.toml").isFile()) return "a version catalog";
        String g = forDebug(read(new java.io.File(dir, "app/build.gradle")) + "\n" + read(new java.io.File(dir, "app/build.gradle.kts")));
        if (Pattern.compile("\\b(annotationProcessor|kapt|ksp)\\b").matcher(g).find()) return "annotation processors";
        if (Pattern.compile("\\bproject\\s*\\(").matcher(g).find()) return "more than one module";
        if (g.contains("externalNativeBuild")) return "native (NDK) code";
        if (g.contains("productFlavors")) return "product flavors";
        return null;
    }

    private static boolean hasKotlin(java.io.File f, int depth) {
        if (f.isFile()) return f.getName().endsWith(".kt");
        String n = f.getName();
        if (depth > 12 || (depth > 0 && (n.equals("build") || n.startsWith(".")))) return false;
        java.io.File[] all = f.listFiles();
        if (all != null) for (java.io.File c : all) if (hasKotlin(c, depth + 1)) return true;
        return false;
    }

    private static String read(java.io.File f) {
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8");
        } catch (java.io.IOException e) {
            return "";
        }
    }

    /** Removes comments (keeping "https://..." inside strings) and release blocks. */
    static String forDebug(String s) {
        Matcher m = Pattern.compile("\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|//[^\\n]*|(?s:/\\*.*?\\*/)").matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String t = m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(t.startsWith("/") ? " " : t));
        }
        m.appendTail(out);
        String r = out.toString();
        Pattern release = Pattern.compile("(?:\\brelease|getByName\\(\\s*[\"']release[\"']\\s*\\))\\s*\\{");
        for (Matcher x = release.matcher(r); x.find(); x = release.matcher(r)) {
            int depth = 1, i = x.end();
            for (; i < r.length() && depth > 0; i++) {
                if (r.charAt(i) == '{') depth++;
                else if (r.charAt(i) == '}') depth--;
            }
            r = r.substring(0, x.start()) + r.substring(i);
        }
        return r;
    }

    /** Quoted value of `key = "x"`, `key "x"` or `key("x")`, else null. */
    static String text(String gradle, String key) {
        Matcher m = Pattern.compile("\\b" + key + "\\b\\s*[=(]?\\s*[\"']([^\"'$]+)[\"']").matcher(gradle);
        return m.find() ? m.group(1) : null;
    }

    /** name -> {type, Java literal}. Only literal strings are understood. */
    static Map<String, String[]> buildConfigFields(String gradle) {
        Map<String, String[]> out = new LinkedHashMap<>();
        String q = "[\"']([^\"']+)[\"']\\s*,\\s*";
        Matcher m = Pattern.compile("\\bbuildConfigField\\b\\s*\\(?\\s*" + q + q
                + "(?:\"((?:\\\\.|[^\"\\\\])*)\"|'([^']*)')").matcher(gradle);
        while (m.find()) {
            String v = m.group(3) != null ? m.group(3).replaceAll("\\\\(.)", "$1") : m.group(4);
            out.put(m.group(2), new String[]{m.group(1), v});
        }
        return out;
    }
}
