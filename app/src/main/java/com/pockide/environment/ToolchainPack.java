package com.pockide.environment;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The on-device build tools that are plain data (android.jar, the AndroidX libraries and their prebuilt dex, the test signing key)
 * live in one pack that is downloaded once, instead of being packed into the APK. That keeps the app small.
 *
 * aapt2 is not part of the pack: Android 10+ only runs native programs from the app's own library folder, so it stays in the APK.
 * The pack is checked against a SHA-256 that is built into the app, so a changed or damaged file is never used.
 */
final class ToolchainPack {
	private ToolchainPack() {
	}

	static final String VERSION = "1";
	static final long SIZE = 41702239L;
	static final String SHA256 = "9c2c94ec07fc4f6bc536f0395a15f82dbe3bf368419f38f87719ac98856d3875";
	/** Tried in this order. The release is the proper home; the repository copy works until the release has the file. */
	static final String[] URLS = {
			"https://github.com/hasan-sakib-builds/PocketSyntax/releases/download/toolchain-v1/toolchain-v1.zip",
			"https://raw.githubusercontent.com/hasan-sakib-builds/PocketSyntax/main/toolchain/toolchain-v1.zip"
	};

	interface Progress {
		void onProgress(long done, long total);
	}

	static File dir(Context c) {
		return new File(c.getFilesDir(), "toolchain-pack");
	}

	static boolean installed(Context c) {
		File d = dir(c);
		return new File(d, ".ok" + VERSION).isFile() && new File(d, "android.jar").isFile();
	}

	/** Space the installed pack takes, in bytes. */
	static long diskBytes(Context c) {
		return size(dir(c));
	}

	private static long size(File f) {
		if (f.isFile()) return f.length();
		long n = 0;
		File[] l = f.listFiles();
		if (l != null) for (File x : l) n += size(x);
		return n;
	}

	static void remove(Context c) {
		PcFs.deleteRecursive(dir(c));
		PcFs.deleteRecursive(new File(c.getFilesDir(), "toolchain-dl"));
	}

	/**
	 * Downloads, checks and unpacks the pack. Blocks: run it on a background thread. A stopped or failed download keeps what it
	 * already has and carries on from there the next time.
	 */
	static void download(Context c, Progress p, AtomicBoolean cancel) throws Exception {
		File dl = new File(c.getFilesDir(), "toolchain-dl");
		dl.mkdirs();
		long free = c.getFilesDir().getUsableSpace();
		if (free < SIZE * 2 + 80L * 1024 * 1024) {
			throw new Exception("Not enough free space. The toolchain needs about " + ((SIZE * 2 + 80L * 1024 * 1024) / (1024 * 1024)) + " MB free while it installs.");
		}
		File part = new File(dl, "toolchain-v" + VERSION + ".zip.part");
		Exception last = null;
		boolean got = false;
		for (String url : URLS) {
			if (cancel.get()) throw new Exception("Stopped");
			try {
				fetch(url, part, p, cancel);
				got = true;
				break;
			} catch (Exception e) {
				if (cancel.get()) throw e;
				last = e;
			}
		}
		if (!got) throw new Exception("Could not download the toolchain.\n" + (last == null ? "" : last.getMessage()));
		if (part.length() != SIZE || !SHA256.equalsIgnoreCase(sha256(part))) {
			part.delete();
			throw new Exception("The downloaded file does not match what this app expects, so it was thrown away. Try again.");
		}
		File tmp = new File(c.getFilesDir(), "toolchain-pack.tmp");
		PcFs.deleteRecursive(tmp);
		tmp.mkdirs();
		FileInputStream in = new FileInputStream(part);
		try {
			unzip(in, tmp);
		} finally {
			in.close();
		}
		if (!new File(tmp, "android.jar").isFile()) {
			PcFs.deleteRecursive(tmp);
			throw new Exception("The toolchain pack is incomplete.");
		}
		new File(tmp, ".ok" + VERSION).createNewFile();
		File dest = dir(c);
		PcFs.deleteRecursive(dest);
		if (!tmp.renameTo(dest)) throw new Exception("Could not move the toolchain into place.");
		part.delete();
	}

	private static void fetch(String url, File part, Progress p, AtomicBoolean cancel) throws Exception {
		long have = part.isFile() ? part.length() : 0;
		if (have > SIZE) {
			part.delete();
			have = 0;
		}
		if (have == SIZE) return;
		HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
		try {
			c.setConnectTimeout(20000);
			c.setReadTimeout(30000);
			c.setInstanceFollowRedirects(true);
			c.setRequestProperty("User-Agent", "PocketSyntax");
			if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
			int code = c.getResponseCode();
			boolean resume = code == 206 && have > 0;
			if (code != 200 && !resume) throw new Exception(url.substring(0, Math.min(url.length(), 60)) + "... answered HTTP " + code);
			if (!resume) have = 0;
			InputStream in = c.getInputStream();
			OutputStream out = new FileOutputStream(part, resume);
			try {
				byte[] buf = new byte[64 * 1024];
				int n;
				long done = have;
				while ((n = in.read(buf)) > 0) {
					if (cancel.get()) throw new Exception("Stopped");
					out.write(buf, 0, n);
					done += n;
					if (p != null) p.onProgress(done, SIZE);
				}
			} finally {
				out.close();
				in.close();
			}
		} finally {
			c.disconnect();
		}
	}

	private static String sha256(File f) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		FileInputStream in = new FileInputStream(f);
		try {
			byte[] buf = new byte[64 * 1024];
			int n;
			while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
		} finally {
			in.close();
		}
		StringBuilder sb = new StringBuilder();
		for (byte b : md.digest()) sb.append(String.format("%02x", b));
		return sb.toString();
	}

	/** Unzips and refuses any entry that would land outside the target folder. */
	private static void unzip(InputStream raw, File dest) throws Exception {
		String root = dest.getCanonicalPath() + File.separator;
		ZipInputStream z = new ZipInputStream(raw);
		ZipEntry e;
		byte[] buf = new byte[64 * 1024];
		while ((e = z.getNextEntry()) != null) {
			File f = new File(dest, e.getName());
			if (!f.getCanonicalPath().startsWith(root)) throw new Exception("Unsafe path in the pack: " + e.getName());
			if (e.isDirectory()) {
				f.mkdirs();
				continue;
			}
			f.getParentFile().mkdirs();
			OutputStream out = new FileOutputStream(f);
			try {
				int n;
				while ((n = z.read(buf)) > 0) out.write(buf, 0, n);
			} finally {
				out.close();
			}
		}
	}
}
