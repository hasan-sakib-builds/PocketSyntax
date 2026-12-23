package com.pockide.environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds libraries on Maven Central / Google Maven and adds them to a Gradle file. */
final class MavenLibs {

	static final class Hit {
		final String group, artifact, version;

		Hit(String group, String artifact, String version) {
			this.group = group;
			this.artifact = artifact;
			this.version = version;
		}

		String coord() {
			return group + ":" + artifact + ":" + version;
		}
	}

	private static final Pattern DEPS = Pattern.compile("(?m)^[ \\t]*dependencies[ \\t]*\\{[ \\t]*\\r?$");

	private MavenLibs() {
	}

	/** Blocks on the network: call it from a background thread. "group:artifact" or "group:artifact:version" skips the search. */
	static ArrayList<Hit> search(String query) throws Exception {
		String q = query.trim();
		ArrayList<Hit> out = new ArrayList<Hit>();
		if (q.matches("[A-Za-z0-9_.\\-]+:[A-Za-z0-9_.\\-]+(:[A-Za-z0-9_.\\-+]+)?")) {
			String[] p = q.split(":");
			String v = p.length > 2 ? p[2] : latest(p[0], p[1]);
			out.add(new Hit(p[0], p[1], v));
			return out;
		}
		String url = "https://search.maven.org/solrsearch/select?q=" + URLEncoder.encode(q, "UTF-8") + "&rows=15&wt=json";
		AiNet.Resp r = new AiNet().send("GET", url, null, null, 20000);
		if (r.code != 200) throw new Exception("Maven search answered HTTP " + r.code);
		JSONArray docs = new JSONObject(r.body).getJSONObject("response").getJSONArray("docs");
		for (int i = 0; i < docs.length(); i++) {
			JSONObject d = docs.getJSONObject(i);
			String v = d.optString("latestVersion", d.optString("v", ""));
			if (v.length() > 0) out.add(new Hit(d.optString("g"), d.optString("a"), v));
		}
		return out;
	}

	/** Newest release of group:artifact, from Maven Central or Google Maven. */
	static String latest(String group, String artifact) throws Exception {
		String path = group.replace('.', '/') + "/" + artifact + "/maven-metadata.xml";
		String[] bases = {"https://repo1.maven.org/maven2/", "https://dl.google.com/dl/android/maven2/"};
		for (String b : bases) {
			AiNet.Resp r = new AiNet().send("GET", b + path, null, null, 20000);
			if (r.code != 200) continue;
			String v = tag(r.body, "release");
			if (v.length() == 0) v = tag(r.body, "latest");
			if (v.length() == 0) {
				Matcher m = Pattern.compile("<version>([^<]+)</version>").matcher(r.body);
				while (m.find()) v = m.group(1);
			}
			if (v.length() > 0) return v;
		}
		throw new Exception("No " + group + ":" + artifact + " on Maven Central or Google Maven");
	}

	private static String tag(String xml, String name) {
		Matcher m = Pattern.compile("<" + name + ">([^<]+)</" + name + ">").matcher(xml);
		return m.find() ? m.group(1).trim() : "";
	}

	/** app/build.gradle(.kts) when it has a dependencies block, else the root one; null when there is none. */
	static File gradleFile(File project) {
		String[] names = {"app/build.gradle", "app/build.gradle.kts", "build.gradle", "build.gradle.kts"};
		for (String n : names) {
			File f = new File(project, n);
			if (f.isFile() && DEPS.matcher(Fs.read(f)).find()) return f;
		}
		return null;
	}

	/** The line to add, in the file's own syntax. */
	static String line(File gradle, String coord) {
		return gradle.getName().endsWith(".kts") ? "implementation(\"" + coord + "\")" : "implementation '" + coord + "'";
	}

	/** Adds the dependency. Returns the new file text, or null when group:artifact is already there. */
	static String insert(String text, String coordLine, String group, String artifact) {
		if (text.contains(group + ":" + artifact + ":") || text.contains(group + ":" + artifact + "'") || text.contains(group + ":" + artifact + "\"")) return null;
		Matcher m = null;
		int at = -1, endOfLine = -1;
		m = DEPS.matcher(text);
		while (m.find()) {
			at = m.start();
			endOfLine = m.end();
		}
		if (at < 0) return null;
		String nl = text.indexOf("\r\n") >= 0 ? "\r\n" : "\n";
		String head = text.substring(0, endOfLine);
		if (!head.endsWith("\n")) head += nl;
		String tail = text.substring(endOfLine);
		if (tail.startsWith("\n")) tail = tail.substring(1);
		else if (tail.startsWith("\r\n")) tail = tail.substring(2);
		return head + "    " + coordLine + nl + tail;
	}
}
