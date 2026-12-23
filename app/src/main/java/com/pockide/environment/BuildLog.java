package com.pockide.environment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a raw GitHub Actions / Gradle log into a short list of errors the editor can jump to.
 * Pure Java (no Android classes) so it can be tested on a desktop JVM.
 */
final class BuildLog {
	/** One compiler / resource / Gradle error. */
	static final class Issue {
		/** Path relative to the project root, or "" when the error has no file. */
		final String file;
		/** 1-based; 0 when unknown. */
		final int line, col;
		final String msg;

		Issue(String file, int line, int col, String msg) {
			this.file = file;
			this.line = line;
			this.col = col;
			this.msg = msg;
		}

		String where() {
			if (file.length() == 0) return "";
			return line > 0 ? file + ":" + line : file;
		}
	}

	static final class Result {
		final ArrayList<Issue> issues = new ArrayList<Issue>();
		/** Gradle's "What went wrong" text (or the runner's error line); may be empty. */
		String gradle = "";
		/** Task that failed, e.g. ":app:compileDebugJavaWithJavac"; may be empty. */
		String failedTask = "";
		/** The whole log with timestamps and colour codes removed. */
		String text = "";

		boolean hasErrors() {
			return !issues.isEmpty() || gradle.length() > 0;
		}

		/** Compact description, used as the prompt when the user taps "Fix with AI". */
		String summary() {
			StringBuilder sb = new StringBuilder();
			for (Issue i : issues) {
				sb.append("- ");
				if (i.where().length() > 0) sb.append(i.where()).append("  ");
				sb.append(i.msg).append('\n');
			}
			if (gradle.length() > 0) sb.append("\nGradle said:\n").append(gradle).append('\n');
			return sb.toString().trim();
		}
	}

	private static final Pattern STAMP = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z ?");
	private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");
	private static final Pattern RUNNER = Pattern.compile("^/home/runner/work/[^/]+/[^/]+/(.*)$");

	private static final Pattern JAVAC = Pattern.compile("^(?:\\[ant:javac\\] )?(\\S.*?\\.java):(\\d+): error: (.*)$");
	private static final Pattern KOTLIN = Pattern.compile("^e: (?:file://)?(\\S.*?\\.kts?):(\\d+):(\\d+)\\s+(.*)$");
	private static final Pattern KOTLIN_OLD = Pattern.compile("^e: (?:file://)?(\\S.*?\\.kts?): \\((\\d+), (\\d+)\\): (.*)$");
	private static final Pattern MANIFEST = Pattern.compile("^(?:ERROR: )?(\\S.*?AndroidManifest\\.xml):(\\d+):(\\d+)(?:-\\d+)? [Ee]rror:?\\s*(.*)$");
	private static final Pattern XML = Pattern.compile("^(?:ERROR: )?(\\S.*?\\.xml):(\\d+)(?::(\\d+))?(?:-\\d+)?(?::\\d+)?: (?:AAPT: )?[Ee]rror:? (.*)$");
	private static final Pattern DETAIL = Pattern.compile("^\\s+(symbol|location):\\s*(.*)$");
	private static final Pattern TASK = Pattern.compile("Execution failed for task '([^']+)'");

	private BuildLog() {
	}

	/** Removes the machine path prefix so the result is relative to the project root. */
	static String rel(String path) {
		String p = path.replace('\\', '/');
		if (p.startsWith("file://")) p = p.substring(7);
		Matcher m = RUNNER.matcher(p);
		return m.matches() ? m.group(1) : p;
	}

	static Result parse(String raw) {
		Result r = new Result();
		String[] lines = raw.split("\r?\n", -1);
		ArrayList<String> clean = new ArrayList<String>(lines.length);
		for (String l : lines) {
			l = ANSI.matcher(l).replaceAll("");
			l = STAMP.matcher(l).replaceFirst("");
			if (l.startsWith("##[group]")) l = l.substring(9);
			else if (l.startsWith("##[endgroup]")) continue;
			clean.add(l);
		}
		StringBuilder text = new StringBuilder();
		for (String l : clean) text.append(l).append('\n');
		r.text = text.toString();

		HashSet<String> seen = new HashSet<String>();
		String runnerError = "";
		for (int i = 0; i < clean.size(); i++) {
			String l = clean.get(i);
			Matcher m;
			Issue is = null;
			if ((m = JAVAC.matcher(l)).matches()) {
				String msg = m.group(3).trim();
				StringBuilder extra = new StringBuilder();
				for (int k = i + 1; k < clean.size() && k <= i + 5; k++) {
					Matcher d = DETAIL.matcher(clean.get(k));
					if (d.matches()) extra.append(extra.length() == 0 ? "  (" : ", ").append(d.group(1)).append(": ").append(d.group(2).trim());
				}
				if (extra.length() > 0) msg += extra + ")";
				is = new Issue(rel(m.group(1)), Integer.parseInt(m.group(2)), 0, msg);
			} else if ((m = KOTLIN.matcher(l)).matches() || (m = KOTLIN_OLD.matcher(l)).matches()) {
				is = new Issue(rel(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), m.group(4).trim());
			} else if ((m = MANIFEST.matcher(l)).matches()) {
				String msg = m.group(4).trim();
				for (int k = i + 1; msg.length() == 0 && k < clean.size() && k <= i + 3; k++) msg = clean.get(k).trim();
				is = new Issue(rel(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), msg);
			} else if ((m = XML.matcher(l)).matches()) {
				int col = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
				is = new Issue(rel(m.group(1)), Integer.parseInt(m.group(2)), col, m.group(4).trim());
			} else if (l.startsWith("error: ") || (l.startsWith("ERROR: ") && l.length() > 7 && !l.contains(".xml:"))) {
				is = new Issue("", 0, 0, l.substring(l.indexOf(' ') + 1).trim());
			} else if (l.startsWith("##[error]")) {
				runnerError = l.substring(9).trim();
			} else if ((m = TASK.matcher(l)).find()) {
				r.failedTask = m.group(1);
			} else if (l.startsWith("* What went wrong:") && r.gradle.length() == 0) {
				StringBuilder g = new StringBuilder();
				for (int k = i + 1; k < clean.size() && k <= i + 15; k++) {
					String n = clean.get(k);
					if (n.startsWith("* Try:") || n.startsWith("* Exception is:") || n.startsWith("BUILD FAILED")) break;
					if (n.trim().length() == 0 && g.length() == 0) continue;
					g.append(n.trim()).append('\n');
				}
				r.gradle = g.toString().trim();
			}
			if (is != null && seen.add(is.file + "|" + is.line + "|" + is.msg.split("  \\(")[0])) r.issues.add(is);
		}
		if (r.gradle.length() == 0) r.gradle = runnerError;
		return r;
	}
}
