package com.pockide.environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for API keys, tokens and private keys in a project before it leaves the phone
 * (uploaded to GitHub for a build, or to a web host). Reports file, line and kind only:
 * the secret itself is never copied into a message or a log.
 */
final class SecretScan {

	static final class Finding {
		final String file;
		final int line;
		final String kind;

		Finding(String file, int line, String kind) {
			this.file = file;
			this.line = line;
			this.kind = kind;
		}

		@Override
		public String toString() {
			return file + (line > 0 ? ":" + line : "") + "  " + kind;
		}
	}

	private static final String[] KINDS = {"GitHub token", "GitHub token", "Google API key", "API key (sk-...)", "Groq API key", "AWS access key",
			"Slack token", "Private key", "Stripe live key", "Possible secret"};
	private static final Pattern[] PATTERNS = {
			Pattern.compile("(?<![A-Za-z0-9])gh[pousr]_[A-Za-z0-9]{36,}"),
			Pattern.compile("github_pat_[A-Za-z0-9_]{50,}"),
			Pattern.compile("(?<![A-Za-z0-9])AIza[0-9A-Za-z_\\-]{35}"),
			Pattern.compile("(?<![A-Za-z0-9])sk-[A-Za-z0-9_\\-]{20,}"),
			Pattern.compile("(?<![A-Za-z0-9])gsk_[A-Za-z0-9]{20,}"),
			Pattern.compile("(?<![A-Za-z0-9])AKIA[0-9A-Z]{16}"),
			Pattern.compile("xox[baprs]-[A-Za-z0-9-]{10,}"),
			Pattern.compile("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"),
			Pattern.compile("(?<![A-Za-z0-9])sk_live_[0-9a-zA-Z]{20,}"),
			Pattern.compile("(?i)(?:password|passwd|secret|api[_-]?key|access[_-]?token|auth[_-]?token|client[_-]?secret)[\"']?\\s*[:=]\\s*[\"']([^\"'\\s]{12,})[\"']")
	};
	private static final String[] PLACEHOLDER = {"example", "your", "xxxx", "placeholder", "changeme", "dummy", "sample", "<", "${", "{{", "process.env", "getenv"};

	private static final Set<String> SKIP_DIRS = new HashSet<String>(Arrays.asList(
			".git", "build", "node_modules", ".gradle", ".idea", "__MACOSX", ".hosting-backup"));
	private static final Set<String> SECRET_FILES = new HashSet<String>(Arrays.asList(
			".env", "local.properties", "wp-config.php", ".htpasswd", "id_rsa", "id_ed25519", "keystore.properties"));
	private static final String[] SECRET_EXT = {".jks", ".keystore", ".p12", ".pfx", ".pem", ".key"};

	private static final int MAX_FILES = 800;
	private static final long MAX_BYTES = 1024 * 1024;

	private SecretScan() {
	}

	/** Every finding in the project folder. Blocks while it reads files: call it from a background thread. */
	static ArrayList<Finding> scan(File dir) {
		ArrayList<Finding> out = new ArrayList<Finding>();
		walk(dir, "", out, new int[]{0});
		return out;
	}

	private static void walk(File dir, String rel, List<Finding> out, int[] seen) {
		File[] list = dir.listFiles();
		if (list == null) return;
		Arrays.sort(list);
		for (File f : list) {
			if (seen[0] >= MAX_FILES) return;
			String name = f.getName();
			String r = rel.length() == 0 ? name : rel + "/" + name;
			if (f.isDirectory()) {
				if (!SKIP_DIRS.contains(name)) walk(f, r, out, seen);
				continue;
			}
			seen[0]++;
			String low = name.toLowerCase(Locale.ROOT);
			boolean secretName = SECRET_FILES.contains(low) || low.startsWith(".env.");
			for (String e : SECRET_EXT) if (low.endsWith(e)) secretName = true;
			if (secretName) {
				out.add(new Finding(r, 0, "Private file"));
				continue;
			}
			if (f.length() > MAX_BYTES || f.length() == 0) continue;
			scanText(f, r, out);
		}
	}

	static void scanText(File f, String rel, List<Finding> out) {
		byte[] b;
		try {
			FileInputStream in = new FileInputStream(f);
			try {
				ByteArrayOutputStream bo = new ByteArrayOutputStream();
				byte[] buf = new byte[16 * 1024];
				int n;
				while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
				b = bo.toByteArray();
			} finally {
				in.close();
			}
		} catch (Exception e) {
			return;
		}
		for (int i = 0; i < Math.min(b.length, 4096); i++) if (b[i] == 0) return; // binary
		String[] lines = new String(b, StandardCharsets.UTF_8).split("\n", -1);
		int found = 0;
		for (int ln = 0; ln < lines.length && found < 3; ln++) {
			String line = lines[ln];
			if (line.length() > 2000) continue; // minified code: too many false hits
			for (int k = 0; k < PATTERNS.length; k++) {
				Matcher m = PATTERNS[k].matcher(line);
				if (!m.find()) continue;
				if (k == PATTERNS.length - 1 && isPlaceholder(m.group(1))) continue;
				out.add(new Finding(rel, ln + 1, KINDS[k]));
				found++;
				break;
			}
		}
	}

	private static boolean isPlaceholder(String v) {
		String low = v.toLowerCase(Locale.ROOT);
		for (String p : PLACEHOLDER) if (low.contains(p)) return true;
		char c = v.charAt(0);
		boolean same = true;
		for (int i = 1; i < v.length(); i++) if (v.charAt(i) != c) same = false;
		return same;
	}

	/** First 'max' findings as lines of text, plus how many were left out. */
	static String describe(List<Finding> f, int max) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < f.size() && i < max; i++) {
			if (i > 0) sb.append('\n');
			sb.append(f.get(i));
		}
		if (f.size() > max) sb.append("\n...and ").append(f.size() - max).append(" more");
		return sb.toString();
	}
}
