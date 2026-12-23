package com.pockide.environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A local AAR-style library folder: classes.jar, optional res/ and AndroidManifest.xml. */
final class PcLib {
    private static final Pattern PACKAGE = Pattern.compile("package\\s*=\\s*\"([^\"]+)\"");

    public final File dir;
    public final String name;

    public PcLib(File dir) { this.dir = dir; this.name = dir.getName(); }

    public File classesJar() { return new File(dir, "classes.jar"); }
    public File resDir()     { return new File(dir, "res"); }
    public File manifest()   { return new File(dir, "AndroidManifest.xml"); }
    public File assetsDir()  { return new File(dir, "assets"); }
    public File jniDir()     { return new File(dir, "jni"); }

    public boolean hasAssets() {
        String[] c = assetsDir().list();
        return c != null && c.length > 0;
    }

    /** Extra jars of an AAR (libs/*.jar), sorted by name. */
    public List<File> extraJars() {
        List<File> out = new ArrayList<>();
        File[] fs = new File(dir, "libs").listFiles();
        if (fs != null) {
            java.util.Arrays.sort(fs);
            for (File f : fs) if (f.isFile() && f.getName().endsWith(".jar")) out.add(f);
        }
        return out;
    }

    /** classes.jar first, then the extra jars. */
    public List<File> allJars() {
        List<File> out = new ArrayList<>();
        if (classesJar().isFile()) out.add(classesJar());
        out.addAll(extraJars());
        return out;
    }

    public boolean hasRes() {
        String[] c = resDir().list();
        return c != null && c.length > 0;
    }

    /** Package name from the library manifest, or null. */
    public String packageName() {
        File m = manifest();
        if (!m.isFile()) return null;
        try (BufferedReader r = new BufferedReader(new FileReader(m))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < 20000) sb.append(line).append('\n');
            Matcher mt = PACKAGE.matcher(sb);
            return mt.find() ? mt.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Every sub-folder of {@code root} that has a classes.jar. */
    public static List<PcLib> scan(File root) {
        List<PcLib> out = new ArrayList<>();
        File[] kids = root == null ? null : root.listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory() && new File(k, "classes.jar").isFile()) out.add(new PcLib(k));
        }
        return out;
    }
}
