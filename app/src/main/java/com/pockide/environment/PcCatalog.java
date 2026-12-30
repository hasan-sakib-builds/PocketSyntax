package com.pockide.environment;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replaces libs.* references from gradle/libs.versions.toml with literals. Bundles and plugins are left alone. */
final class PcCatalog {
    private PcCatalog() {}

    static String expand(File projectDir, String script) {
        File f = new File(projectDir, "gradle/libs.versions.toml");
        if (!f.isFile()) return script;
        try {
            return apply(new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8"), script);
        } catch (java.io.IOException e) {
            return script;       // unresolved libs.* lines are still reported by the resolver
        }
    }

    static String apply(String toml, String script) {
        Map<String, String> versions = new HashMap<>(), libs = new HashMap<>();
        String section = "";
        for (String raw : toml.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("[")) { section = line.replaceAll("[\\[\\]\\s]|#.*", ""); continue; }
            int eq = line.indexOf('=');
            if (line.startsWith("#") || eq < 0) continue;
            String key = line.substring(0, eq).trim().replaceAll("[-_]", "."), val = line.substring(eq + 1).trim();
            if (section.equals("versions")) {
                String v = first(val, "^[\"']([^\"']+)[\"']");
                if (v != null) versions.put(key, v);
            } else if (section.equals("libraries")) {
                String gav = first(val, "^[\"']([^\"']+)[\"']");
                if (gav == null) {
                    String module = attr(val, "module");
                    if (module == null && attr(val, "group") != null) module = attr(val, "group") + ":" + attr(val, "name");
                    if (module == null) continue;
                    String version = attr(val, "version");
                    String ref = attr(val, "version.ref");
                    if (ref != null) version = versions.get(ref.replaceAll("[-_]", "."));
                    gav = version == null ? module : module + ":" + version;
                }
                libs.put(key, gav);
            }
        }
        Matcher m = Pattern.compile("\\blibs\\.([A-Za-z0-9_.]+?)(\\.get\\(\\)(\\.toInt\\(\\))?)?(?![A-Za-z0-9_.(])").matcher(script);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String name = m.group(1), with = null;
            if (name.startsWith("versions.")) {
                String v = versions.get(name.substring(9));
                if (v != null) with = v.matches("\\d+") ? v : "\"" + v + "\"";
            } else if (libs.containsKey(name)) {
                with = "\"" + libs.get(name) + "\"";
            }
            m.appendReplacement(out, Matcher.quoteReplacement(with != null ? with : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String attr(String table, String name) {
        return first(table, "(?<![\\w.])" + name.replace(".", "\\.") + "\\s*=\\s*[\"']([^\"']+)[\"']");
    }

    private static String first(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : null;
    }
}
