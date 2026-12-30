package com.pockide.environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Small on-device Maven resolver for fixed coordinates (group:artifact:version).
 *
 * Rules, all of them visible to the user through PcProject.notices:
 *  - Versions are chosen first (highest wins, like Gradle), artifacts are downloaded afterwards,
 *    so a version that loses is never downloaded.
 *  - AndroidX and Kotlin libraries that ship inside the app are used when they are the same, newer, or
 *    differ only in the patch number ("SUBSTITUTED"). A newer minor or major version replaces the
 *    built-in one ("OVERRIDE") and is downloaded.
 *  - Downloads go to a temporary file first and are checked against the server's SHA-256 or SHA-1
 *    when it has one. A mismatch is an error. Cached files are validated before use.
 *  - Declarations that cannot be resolved are reported, never dropped silently.
 */
final class PcMavenResolver {
    private static final String[] REPOS = new String[] {
        "https://repo.maven.apache.org/maven2/",
        "https://maven.google.com/",
        "https://jitpack.io/"
    };
    /** Libraries that ship inside the app (assets/toolchain/androidx-core.zip). */
    private static final String[] BUILTIN = {
        "activity-1.9.3", "annotation-1.9.1", "annotations-23.0.0", "appcompat-1.7.0", "appcompat-resources-1.6.1",
        "asynclayoutinflater-1.0.0", "atomicfu-0.23.2", "cardview-1.0.0", "collection-1.4.2", "constraintlayout-2.2.0",
        "constraintlayout-core-1.1.2", "coordinatorlayout-1.2.0", "core-1.16.0", "core-common-2.2.0", "core-ktx-1.16.0",
        "core-runtime-2.2.0", "cursoradapter-1.0.0", "customview-1.2.0", "customview-poolingcontainer-1.1.0",
        "drawerlayout-1.2.0", "dynamicanimation-1.1.0", "emoji2-1.3.0", "emoji2-views-helper-1.3.0", "fragment-1.8.5",
        "interpolator-1.0.0", "kotlin-stdlib-2.0.21", "kotlinx-coroutines-android-1.8.1", "kotlinx-coroutines-core-1.8.1",
        "lifecycle-common-2.8.7", "lifecycle-livedata-2.8.7", "lifecycle-livedata-core-2.8.7", "lifecycle-process-2.8.7",
        "lifecycle-runtime-2.8.7", "lifecycle-service-2.8.7", "lifecycle-viewmodel-2.8.7", "lifecycle-viewmodel-savedstate-2.8.7",
        "loader-1.1.0", "localbroadcastmanager-1.0.0", "material-1.14.0", "print-1.0.0", "profileinstaller-1.3.1",
        "recyclerview-1.3.2", "savedstate-1.2.1", "slidingpanelayout-1.2.0", "startup-runtime-1.2.0",
        "swiperefreshlayout-1.1.0", "tracing-1.2.0", "transition-1.5.1", "vectordrawable-1.2.0",
        "vectordrawable-animated-1.2.0", "versionedparcelable-1.2.1", "viewpager-1.0.0"
    };
    /** Old Kotlin stdlib split artifacts: empty or duplicate shells next to the built-in kotlin-stdlib 2.x. */
    private static final String[] SKIPPED = { "kotlin-stdlib-common", "kotlin-stdlib-jdk7", "kotlin-stdlib-jdk8" };
    private static final Pattern CONFIG = Pattern.compile("^\\s*(implementation|api|runtimeOnly|compile|runtime|debugImplementation)\\b(.*)$");
    private static final Pattern UNSUPPORTED_CONFIG = Pattern.compile("^\\s*(kapt|ksp|annotationProcessor|compileOnly)\\b(.*)$");
    private static final Pattern QUOTED = Pattern.compile("['\"]([^'\"]+)['\"]");
    private static final Pattern GAV = Pattern.compile("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+");

    private PcMavenResolver() {}

    // ------------------------------------------------------------------ declarations

    /** The coordinates found in app/build.gradle(.kts) plus a notice for every line that was not understood. */
    static final class Roots {
        final List<String> gavs = new ArrayList<String>();
        final List<String> notices = new ArrayList<String>();
    }

    static boolean hasDependencies(File projectDir) {
        return !findRoots(projectDir).gavs.isEmpty();
    }

    static List<String> declarationNotices(File projectDir) {
        return findRoots(projectDir).notices;
    }

    static Roots findRoots(File projectDir) {
        Roots r = new Roots();
        File gradle = new File(projectDir, "app/build.gradle");
        if (!gradle.isFile()) gradle = new File(projectDir, "app/build.gradle.kts");
        if (!gradle.isFile()) return r;
        String script;
        try { script = PcCatalog.expand(projectDir, readText(gradle)); } catch (Exception e) { return r; }
        script = script.replaceAll("(?s)/\\*.*?\\*/", "");
        for (String raw : script.split("\n")) {
            String line = raw.replaceAll("//.*$", "");
            Matcher um = UNSUPPORTED_CONFIG.matcher(line);
            if (um.find() && !um.group(2).trim().isEmpty()) {
                r.notices.add("NOT SUPPORTED on the phone (" + um.group(1) + " is not run or not on the class path): " + line.trim());
                continue;
            }
            Matcher m = CONFIG.matcher(line);
            if (!m.find()) continue;
            String rest = m.group(2);
            String shown = line.trim();
            if (rest.contains("project(") || rest.contains("platform(") || rest.contains("enforcedPlatform(")
                    || rest.contains("files(") || rest.contains("fileTree(") || rest.contains("libs.")) {
                r.notices.add("NOT RESOLVED (unsupported declaration): " + shown);
                continue;
            }
            Matcher q = QUOTED.matcher(rest);
            if (!q.find()) {
                r.notices.add("NOT RESOLVED (not a plain coordinate): " + shown);
                continue;
            }
            String lit = q.group(1).trim();
            int at = lit.indexOf('@');
            if (at > 0) lit = lit.substring(0, at);
            if (!GAV.matcher(lit).matches()) {
                r.notices.add("NOT RESOLVED (variable, range or dynamic version is not supported): " + shown);
                continue;
            }
            if (isPlaceholderCoordinate(lit)) {
                r.notices.add("Ignored placeholder dependency: " + lit);
                continue;
            }
            if (!r.gavs.contains(lit)) r.gavs.add(lit);
        }
        return r;
    }

    // ------------------------------------------------------------------ resolution

    private static final class Pom {
        String packaging = "jar";
        final List<String> deps = new ArrayList<String>();
        final List<String> problems = new ArrayList<String>();
    }

    private static final class Ctx {
        File cache;
        PcLog log;
        final Map<String, Pom> poms = new HashMap<String, Pom>();
        int verified, unverified;
        String lastError = "";
    }

    private static final int NEW = 0, BUILTIN_USED = 1, OVERRIDE = 2;

    private static final class Decision {
        int kind;
        String builtIn;
        String notice;
    }

    /** Returns the number of libraries that are now part of the project. */
    static int resolve(File projectDir, File workDir, PcProject project, PcLog log) throws Exception {
        Roots roots = findRoots(projectDir);
        for (String n : roots.notices) project.note(n);
        if (roots.gavs.isEmpty()) return 0;

        Ctx x = new Ctx();
        x.log = log;
        x.cache = new File(workDir, "maven-cache");
        x.cache.mkdirs();

        // Phase 1: read POMs only and settle on the highest version of every artifact.
        Map<String, String> want = new LinkedHashMap<String, String>();
        ArrayDeque<String> queue = new ArrayDeque<String>();
        for (String r : roots.gavs) consider(r, want, queue);
        while (!queue.isEmpty()) {
            String gav = queue.remove();
            for (String dep : pom(x, gav).deps) consider(dep, want, queue);
        }

        // Phase 2: walk the final graph. Only what is really reachable is kept, and every decision is reported.
        Map<String, String> finalSet = new LinkedHashMap<String, String>();
        Set<String> noticed = new HashSet<String>();
        for (String r : roots.gavs) visit(r, "app/build.gradle", want, finalSet, x, project, noticed);

        // Phase 3: download and unpack only what survived.
        int count = 0;
        for (Map.Entry<String, String> e : finalSet.entrySet()) {
            String[] ga = e.getKey().split(":");
            String version = e.getValue();
            Decision d = decide(ga[0], ga[1], version);
            if (d.kind == OVERRIDE) {
                project.excludedBuiltIns.add(d.builtIn);
                project.note("OVERRIDE " + d.builtIn + " -> " + e.getKey() + ":" + version
                        + " (the requested version is newer than the built-in one, so it is downloaded)");
            }
            PcLib lib = materialize(x, project, ga[0], ga[1], version);
            if (lib != null) {
                boolean duplicate = false;
                for (PcLib old : project.libraries) {
                    if (old.classesJar().getAbsolutePath().equals(lib.classesJar().getAbsolutePath())) duplicate = true;
                }
                if (!duplicate) project.libraries.add(lib);
            }
            count++;
            if (log != null) log.progress("Resolved " + e.getKey() + ":" + version);
        }
        if (x.unverified > 0) {
            project.note(x.unverified + " downloaded file(s) had no checksum on the server, so they could not be verified"
                    + (x.verified > 0 ? " (" + x.verified + " were verified)." : "."));
        }
        return count;
    }

    /** Phase 1: remember the highest version of every artifact that is not covered by a built-in library. */
    private static void consider(String gav, Map<String, String> want, ArrayDeque<String> queue) {
        String[] c = gav.split(":");
        if (c.length != 3) return;
        if (decide(c[0], c[1], c[2]).kind == BUILTIN_USED) return;
        String ga = c[0] + ":" + c[1];
        String cur = want.get(ga);
        if (cur == null || compareVersions(c[2], cur) > 0) {
            want.put(ga, c[2]);
            queue.add(gav);
        }
    }

    /** Phase 2. */
    private static void visit(String gav, String from, Map<String, String> want, Map<String, String> finalSet,
                              Ctx x, PcProject p, Set<String> noticed) throws Exception {
        String[] c = gav.split(":");
        if (c.length != 3) return;
        String ga = c[0] + ":" + c[1];
        String finalV = want.get(ga);
        Decision d = decide(c[0], c[1], c[2]);
        if (d.kind == BUILTIN_USED && finalV == null) {
            if (d.notice != null && noticed.add(ga)) p.note(d.notice + "  [requested by " + from + "]");
            return;
        }
        if (finalV == null) finalV = c[2];
        if (finalSet.containsKey(ga)) return;
        finalSet.put(ga, finalV);
        if (compareVersions(c[2], finalV) < 0 && noticed.add(ga + ":lower")) {
            p.note("VERSION " + ga + ":" + c[2] + " requested by " + from + ", using the higher " + finalV);
        }
        Pom pom = pom(x, ga + ":" + finalV);
        for (String problem : pom.problems) p.note("NOT RESOLVED in " + ga + ":" + finalV + ": " + problem);
        for (String dep : pom.deps) visit(dep, ga + ":" + finalV, want, finalSet, x, p, noticed);
    }

    static Decision decide(String g, String a, String v) {
        Decision d = new Decision();
        String bi = builtInFor(g, a);
        if (bi == null) { d.kind = NEW; return d; }
        d.builtIn = bi;
        String ga = g + ":" + a;
        for (String s : SKIPPED) {
            if (s.equals(a)) {
                d.kind = BUILTIN_USED;
                d.notice = "SUBSTITUTED " + ga + ":" + v + " -> built-in " + bi + " (merged into the Kotlin standard library)";
                return d;
            }
        }
        String biVersion = versionOf(bi);
        int cmp = compareVersions(v, biVersion);
        if (cmp == 0) { d.kind = BUILTIN_USED; return d; }
        if (cmp < 0) {
            d.kind = BUILTIN_USED;
            d.notice = "SUBSTITUTED " + ga + ":" + v + " -> built-in " + bi + " (newer than requested)";
            return d;
        }
        if (sameMinor(v, biVersion)) {
            d.kind = BUILTIN_USED;
            d.notice = "SUBSTITUTED " + ga + ":" + v + " -> built-in " + bi + " (only the patch number differs)";
            return d;
        }
        d.kind = OVERRIDE;
        return d;
    }

    static String versionOf(String builtIn) {
        Matcher m = Pattern.compile("^(.*)-(\\d[\\w.]*)$").matcher(builtIn);
        return m.find() ? m.group(2) : "0";
    }

    static boolean sameMinor(String a, String b) {
        String[] x = a.split("[.\\-+]"), y = b.split("[.\\-+]");
        for (int i = 0; i < 2; i++) {
            String p = i < x.length ? x[i] : "0", q = i < y.length ? y[i] : "0";
            if (!p.equals(q)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ POMs

    private static Pom pom(Ctx x, String gav) throws Exception {
        Pom cached = x.poms.get(gav);
        if (cached != null) return cached;
        String[] c = gav.split(":");
        File dir = new File(x.cache, safe(c[0]) + "/" + safe(c[1]) + "/" + safe(c[2]));
        dir.mkdirs();
        File file = new File(dir, c[1] + "-" + c[2] + ".pom");
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!isValid(file, "pom")) {
                file.delete();
                String path = c[0].replace('.', '/') + "/" + c[1] + "/" + c[2] + "/" + c[1] + "-" + c[2] + ".pom";
                boolean ok = false;
                for (String repo : REPOS) {
                    if (fetchVerified(x, repo, path, file)) { ok = true; break; }
                }
                if (!ok) throw new Exception("Cannot resolve " + gav + ": no POM found in Maven Central, Google or JitPack"
                        + (x.lastError.length() > 0 ? " (" + x.lastError + ")" : ""));
            }
            Pom pom = parsePom(file);
            if (pom != null) { x.poms.put(gav, pom); return pom; }
            file.delete();                                     // unreadable: download it once more
        }
        throw new Exception("The POM of " + gav + " is not valid XML");
    }

    private static Pom parsePom(File file) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            trySetFeature(f, "http://apache.org/xml/features/disallow-doctype-decl", true);
            trySetFeature(f, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(f, "http://xml.org/sax/features/external-parameter-entities", false);
            Document d = f.newDocumentBuilder().parse(file);
            Element root = d.getDocumentElement();
            Pom out = new Pom();
            String packaging = child(root, "packaging");
            if (packaging.length() > 0) out.packaging = packaging;
            Properties props = new Properties();
            for (Element e : childElements(root, "properties")) {
                NodeList children = e.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    if (children.item(i) instanceof Element) {
                        Element p = (Element) children.item(i);
                        props.setProperty(local(p), p.getTextContent().trim());
                    }
                }
            }
            String pomVersion = child(root, "version");
            String pomGroup = child(root, "groupId");
            boolean hasParent = !childElements(root, "parent").isEmpty();
            if (hasParent) {
                Element parent = childElements(root, "parent").get(0);
                if (pomVersion.length() == 0) pomVersion = child(parent, "version");
                if (pomGroup.length() == 0) pomGroup = child(parent, "groupId");
            }
            props.setProperty("project.version", pomVersion);
            props.setProperty("pom.version", pomVersion);
            props.setProperty("project.groupId", pomGroup);
            // versions declared in this POM's own dependencyManagement
            Map<String, String> managed = new HashMap<String, String>();
            for (Element dm : childElements(root, "dependencyManagement")) {
                for (Element deps : childElements(dm, "dependencies")) {
                    for (Element e : childElements(deps, "dependency")) {
                        String v = expand(child(e, "version"), props);
                        if (v.length() > 0) managed.put(expand(child(e, "groupId"), props) + ":" + expand(child(e, "artifactId"), props), v);
                    }
                }
            }
            for (Element deps : childElements(root, "dependencies")) {
                for (Element e : childElements(deps, "dependency")) {
                    String scope = child(e, "scope"), optional = child(e, "optional"), type = child(e, "type");
                    if ("test".equals(scope) || "provided".equals(scope) || "system".equals(scope) || "true".equals(optional)) continue;
                    String g = expand(child(e, "groupId"), props), a = expand(child(e, "artifactId"), props);
                    String v = expand(child(e, "version"), props);
                    if (v.length() == 0) v = managed.containsKey(g + ":" + a) ? managed.get(g + ":" + a) : "";
                    if (g.length() == 0 || a.length() == 0) continue;
                    if ("pom".equals(type)) { out.problems.add("dependency " + g + ":" + a + " has type pom (BOM or aggregator), not expanded"); continue; }
                    if (v.length() == 0) {
                        out.problems.add("dependency " + g + ":" + a + " has no version here (parent POM or BOM is not supported), skipped");
                        continue;
                    }
                    if (g.contains("${") || a.contains("${") || v.contains("${") || v.contains("[") || v.contains("(")) {
                        out.problems.add("dependency " + g + ":" + a + ":" + v + " uses a property or version range that is not supported, skipped");
                        continue;
                    }
                    out.deps.add(g + ":" + a + ":" + v);
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ artifacts

    private static PcLib materialize(Ctx x, PcProject project, String g, String a, String v) throws Exception {
        Pom pom = x.poms.get(g + ":" + a + ":" + v);
        if (pom != null && "pom".equals(pom.packaging)) return null;          // aggregator: only its dependencies matter
        String key = g + ":" + a + ":" + v;
        File target = new File(x.cache, safe(g) + "/" + safe(a) + "/" + safe(v));
        target.mkdirs();
        File aar = new File(target, a + "-" + v + ".aar");
        File jar = new File(target, a + "-" + v + ".jar");
        if (aar.exists() && !isValid(aar, "aar")) aar.delete();
        if (jar.exists() && !isValid(jar, "jar")) jar.delete();
        if (!aar.isFile() && !jar.isFile()) {
            if (!downloadArtifact(x, g, a, v, aar, jar)) {
                throw new Exception("Cannot download " + key + ": neither an .aar nor a .jar was found"
                        + (x.lastError.length() > 0 ? " (" + x.lastError + ")" : ""));
            }
        }
        File libDir = new File(target, "library");
        if (!new File(libDir, ".complete").isFile() || !new File(libDir, "classes.jar").isFile()) {
            File tmp = new File(target, "library.tmp");
            deleteRecursive(tmp);
            tmp.mkdirs();
            if (aar.isFile()) unzipAar(aar, tmp, key);
            else copy(jar, new File(tmp, "classes.jar"));
            if (!new File(tmp, "classes.jar").isFile()) throw new Exception("AAR has no classes.jar: " + key);
            new File(tmp, ".complete").createNewFile();
            deleteRecursive(libDir);
            if (!tmp.renameTo(libDir)) throw new Exception("Cannot finish unpacking " + key);
        }
        reportContents(libDir, key, project);
        return new PcLib(libDir);
    }

    private static void reportContents(File libDir, String key, PcProject project) {
        File unsupported = new File(libDir, "unsupported.txt");
        if (unsupported.isFile()) {
            try {
                project.note("NOT SUPPORTED in " + key + ": " + readText(unsupported).trim()
                        + " is not used by the on-device build, so features that need it will not work.");
            } catch (Exception ignored) {}
        }
        File manifest = new File(libDir, "AndroidManifest.xml");
        if (manifest.isFile()) {
            try {
                String t = readText(manifest);
                List<String> found = new ArrayList<String>();
                String[] tags = {"uses-permission", "uses-feature", "activity", "service", "receiver", "provider"};
                for (String tag : tags) if (t.contains("<" + tag)) found.add(tag);
                if (!found.isEmpty()) {
                    project.note("MANIFEST " + key + " declares " + found + ". Manifest merging is not implemented: "
                            + "add what the library needs to your app's AndroidManifest.xml.");
                }
            } catch (Exception ignored) {}
        }
    }

    /** Downloads the AAR or, if the artifact has none, the JAR. Repositories are tried in order. */
    private static boolean downloadArtifact(Ctx x, String g, String a, String v, File aar, File jar) throws Exception {
        String base = g.replace('.', '/') + "/" + a + "/" + v + "/" + a + "-" + v + ".";
        for (String repo : REPOS) {
            if (fetchVerified(x, repo, base + "aar", aar)) return true;
            if (fetchVerified(x, repo, base + "jar", jar)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ downloading

    /**
     * Downloads to "<file>.part", checks length and checksum, then renames. Returns false when the repository
     * does not have the file or the transfer failed; throws when a checksum does not match.
     */
    private static boolean fetchVerified(Ctx x, String repo, String path, File dest) throws Exception {
        File parent = dest.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(dest.getPath() + ".part");
        tmp.delete();
        HttpURLConnection con = null;
        try {
            con = open(repo + path);
            if (con.getResponseCode() != 200) return false;
            String header = con.getHeaderField("Content-Length");
            long expected = -1;
            try { if (header != null) expected = Long.parseLong(header.trim()); } catch (NumberFormatException ignored) {}
            long total = 0;
            InputStream in = con.getInputStream();
            FileOutputStream out = new FileOutputStream(tmp);
            try { total = copyCount(in, out); } finally { in.close(); out.close(); }
            if (expected >= 0 && total != expected) {
                tmp.delete();
                x.lastError = "incomplete download of " + path + " from " + repo;
                return false;
            }
        } catch (IOException e) {
            tmp.delete();
            x.lastError = e.getClass().getSimpleName() + " while downloading " + path + " from " + repo;
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
        String algo = null, expectedHash = null;
        String sum = fetchChecksum(repo + path + ".sha256", 64);
        if (sum != null) { algo = "SHA-256"; expectedHash = sum; }
        else {
            sum = fetchChecksum(repo + path + ".sha1", 40);
            if (sum != null) { algo = "SHA-1"; expectedHash = sum; }
        }
        if (algo == null) {
            x.unverified++;
        } else {
            String got = digest(tmp, algo);
            if (!got.equalsIgnoreCase(expectedHash)) {
                tmp.delete();
                throw new Exception("Checksum mismatch (" + algo + ") for " + path + " from " + repo
                        + ": the server says " + expectedHash + " but the download is " + got + ". Nothing was kept.");
            }
            x.verified++;
        }
        dest.delete();
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new Exception("Cannot move the finished download into place: " + dest);
        }
        return true;
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(address).openConnection();
        con.setConnectTimeout(12000);
        con.setReadTimeout(20000);
        con.setRequestProperty("User-Agent", "PocketSyntax/2.0 MavenResolver");
        con.setRequestProperty("Accept-Encoding", "identity");
        return con;
    }

    /** The first token of a .sha1 / .sha256 file when it really is a hex digest of the expected length, else null. */
    private static String fetchChecksum(String address, int hexLength) {
        HttpURLConnection con = null;
        try {
            con = open(address);
            if (con.getResponseCode() != 200) return null;
            InputStream in = con.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[256];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 1024) b.write(buf, 0, n);
            } finally { in.close(); }
            String[] tokens = new String(b.toByteArray(), "UTF-8").trim().split("\\s+");
            return tokens.length > 0 && tokens[0].matches("[0-9a-fA-F]{" + hexLength + "}") ? tokens[0] : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String digest(File f, String algo) throws Exception {
        MessageDigest md = MessageDigest.getInstance(algo);
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally { in.close(); }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** A cached file is used only when it is complete: a readable zip for jar/aar, XML-looking text for a POM. */
    private static boolean isValid(File f, String ext) {
        if (!f.isFile() || f.length() == 0) return false;
        try {
            if (ext.equals("pom")) {
                FileInputStream in = new FileInputStream(f);
                try {
                    int c;
                    while ((c = in.read()) != -1 && Character.isWhitespace(c)) { /* skip */ }
                    return c == '<';
                } finally { in.close(); }
            }
            new ZipFile(f).close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ AAR

    private static void unzipAar(File aar, File dest, String key) throws Exception {
        String root = dest.getCanonicalPath() + File.separator;
        List<String> unsupported = new ArrayList<String>();
        ZipInputStream in = new ZipInputStream(new FileInputStream(aar));
        try {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                String n = e.getName();
                if (n.startsWith("/") || n.contains("../") || n.contains("..\\")) {
                    throw new Exception("Invalid AAR path in " + key + ": " + n + " (the archive is rejected)");
                }
                if (e.isDirectory()) continue;
                boolean wanted = n.equals("classes.jar") || n.equals("AndroidManifest.xml") || n.equals("R.txt")
                        || n.startsWith("res/") || n.startsWith("assets/") || n.startsWith("jni/")
                        || (n.startsWith("libs/") && n.endsWith(".jar") && n.indexOf('/', 5) < 0);
                if (!wanted) {
                    String top = n.indexOf('/') > 0 ? n.substring(0, n.indexOf('/')) : "";
                    if ((top.equals("aidl") || top.equals("renderscript")) && !unsupported.contains(top + "/")) unsupported.add(top + "/");
                    continue;
                }
                File f = new File(dest, n);
                if (!f.getCanonicalPath().startsWith(root)) throw new Exception("Invalid AAR path in " + key + ": " + n);
                File p = f.getParentFile();
                if (p != null) p.mkdirs();
                FileOutputStream o = new FileOutputStream(f);
                try { copy(in, o); } finally { o.close(); }
            }
        } finally { in.close(); }
        if (!unsupported.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String u : unsupported) { if (sb.length() > 0) sb.append(", "); sb.append(u); }
            FileOutputStream o = new FileOutputStream(new File(dest, "unsupported.txt"));
            try { o.write(sb.toString().getBytes("UTF-8")); } finally { o.close(); }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void trySetFeature(DocumentBuilderFactory f, String name, boolean value) {
        try { f.setFeature(name, value); } catch (Throwable ignored) {}
    }

    /** Returns the name of the built-in library that already provides this artifact, or null. */
    static String builtInFor(String group, String artifact) {
        boolean family = group.startsWith("androidx.") || group.equals("com.google.android.material")
                || group.equals("org.jetbrains") || group.startsWith("org.jetbrains.kotlin");
        if (!family) return null;
        for (String s : SKIPPED) if (s.equals(artifact)) return findBuiltIn("kotlin-stdlib");
        String base = artifact;
        for (int pass = 0; pass < 2; pass++) {
            String hit = findBuiltIn(base);
            if (hit != null) return hit;
            if (base.endsWith("-jvm")) base = base.substring(0, base.length() - 4);
            else if (base.endsWith("-android")) base = base.substring(0, base.length() - 8);
            else break;
        }
        return null;
    }

    private static String findBuiltIn(String artifactId) {
        for (String b : BUILTIN) {
            if (b.replaceFirst("-\\d[\\w.]*$", "").equals(artifactId)) return b;
        }
        return null;
    }

    /** Numeric version compare (1.10 > 1.9); a release beats the same version with a qualifier. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[.\\-+]"), y = b.split("[.\\-+]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0", q = i < y.length ? y[i] : "0";
            boolean pn = p.matches("\\d+"), qn = q.matches("\\d+");
            if (pn && qn) {
                int c = Long.compare(Long.parseLong(p), Long.parseLong(q));
                if (c != 0) return c;
            } else if (pn != qn) {
                return pn ? 1 : -1;
            } else {
                int c = p.compareToIgnoreCase(q);
                if (c != 0) return c;
            }
        }
        return 0;
    }

    private static boolean isPlaceholderCoordinate(String gav) {
        String[] parts = gav.split(":");
        if (parts.length != 3) return true;
        for (String part : parts) {
            String v = part.trim().toLowerCase(java.util.Locale.US);
            if (v.length() == 0 || v.equals("user") || v.equals("repository")
                    || v.equals("version") || v.equals("group") || v.equals("artifact")
                    || v.equals("your-library") || v.equals("your-artifact")
                    || v.equals("your-version") || v.contains("<") || v.contains(">")
                    || v.contains("replace-me") || v.contains("placeholder")) return true;
        }
        return false;
    }

    private static String expand(String s, Properties p) {
        for (int i = 0; i < 8; i++) {
            Matcher m = Pattern.compile("\\$\\{([^}]+)\\}").matcher(s);
            if (!m.find()) break;
            String k = m.group(1), v = p.getProperty(k);
            if (v == null) break;
            s = s.replace("${" + k + "}", v);
        }
        return s;
    }

    private static List<Element> childElements(Element e, String name) {
        List<Element> out = new ArrayList<Element>();
        NodeList n = e.getChildNodes();
        for (int i = 0; i < n.getLength(); i++) {
            if (n.item(i) instanceof Element && name.equals(local(n.item(i)))) out.add((Element) n.item(i));
        }
        return out;
    }

    private static String child(Element e, String name) {
        List<Element> l = childElements(e, name);
        return l.isEmpty() ? "" : l.get(0).getTextContent().trim();
    }

    private static String local(Node n) {
        String s = n.getLocalName();
        if (s != null) return s;
        s = n.getNodeName();
        int i = s.indexOf(':');
        return i < 0 ? s : s.substring(i + 1);
    }

    private static String readText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try { copy(in, b); } finally { in.close(); }
        return new String(b.toByteArray(), "UTF-8");
    }

    private static void copy(File in, File out) throws Exception {
        FileInputStream a = new FileInputStream(in);
        FileOutputStream b = new FileOutputStream(out);
        try { copy(a, b); } finally { a.close(); b.close(); }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception { copyCount(in, out); }

    private static long copyCount(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
        return total;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    private static String safe(String s) { return s.replaceAll("[^A-Za-z0-9._-]", "_"); }
}
