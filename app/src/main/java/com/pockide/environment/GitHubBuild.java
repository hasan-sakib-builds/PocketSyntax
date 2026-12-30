package com.pockide.environment;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Toast;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.net.ssl.SSLException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pushes the project to GitHub and builds a debug APK with GitHub Actions.
 * This class only does the work and keeps a State; the build sheet in VCodeApp draws it.
 */
final class GitHubBuild {
	static final int REQ_APK = 7311;
	/** Overall phase. */
	static final int IDLE = 0, RUNNING = 1, DONE = 2, FAILED = 3;
	/** Task status. */
	static final int PENDING = 0, ACTIVE = 1, OK = 2, BAD = 3;

	private static final String API = "https://api.github.com";
	private static final String BRANCH = "pocketsyntax-build";
	private static final String WORKFLOW = ".github/workflows/ps-apk.yml";
	/** Lists "sha path" of every file packed in the bundle zips, so the next build can still send only what changed. */
	private static final String MANIFEST = ".ps/manifest.txt";
	/** Up to this many changed files travel one by one; more than that goes up as one zip (one request, no rate limit). */
	private static final int DELTA_MAX = 60;
	/** A bundle zip is split once it passes this size (GitHub refuses blobs over 100 MB). */
	private static final long PART_MAX = 40L * 1024 * 1024;
	private static final Handler UI = new Handler(Looper.getMainLooper());
	private static final Object LOCK = new Object();
	private static final State S = new State();
	private static volatile boolean cancel;
	private static Runnable listener;

	/** One line of the build timeline. */
	static final class Task {
		final String name;
		String detail = "";
		int status = PENDING;
		/** Epoch millis; t1 is 0 while the task is still running. */
		long t0, t1;

		Task(String name) {
			this.name = name;
		}
	}

	static final class State {
		int phase = IDLE;
		String repo = "", webUrl = "", headline = "", error = "";
		/** Notices of an on-device build: substitutions, overrides, skipped or unsupported items. */
		String notes = "";
		long startMs, endMs;
		int upDone, upTotal;
		/** Parsed log of a failed build; null when there is none. */
		BuildLog.Result log;
		File apk;
		boolean saved;
		final ArrayList<Task> tasks = new ArrayList<Task>();
	}

	private GitHubBuild() {
	}

	// ---------------------------------------------------------------- public api

	static boolean isGradleProject(File dir) {
		return dir != null && (new File(dir, "settings.gradle").exists() || new File(dir, "settings.gradle.kts").exists());
	}

	static String token(Context c) {
		return c.getSharedPreferences("github_build", 0).getString("token", "");
	}

	static void saveToken(Context c, String t) {
		c.getSharedPreferences("github_build", 0).edit().putString("token", t.trim()).apply();
	}

	static boolean running() {
		synchronized (LOCK) {
			return S.phase == RUNNING;
		}
	}

	/** The sheet registers here to be redrawn on the main thread whenever something changes. */
	static void setListener(Runnable r) {
		listener = r;
	}

	/** A copy that is safe to read while the worker thread keeps going. */
	static State snapshot() {
		synchronized (LOCK) {
			State c = new State();
			c.phase = S.phase;
			c.repo = S.repo;
			c.webUrl = S.webUrl;
			c.headline = S.headline;
			c.error = S.error;
			c.notes = S.notes;
			c.startMs = S.startMs;
			c.endMs = S.endMs;
			c.upDone = S.upDone;
			c.upTotal = S.upTotal;
			c.log = S.log;
			c.apk = S.apk;
			c.saved = S.saved;
			for (Task t : S.tasks) {
				Task n = new Task(t.name);
				n.detail = t.detail;
				n.status = t.status;
				n.t0 = t.t0;
				n.t1 = t.t1;
				c.tasks.add(n);
			}
			return c;
		}
	}

	/** Back to the start screen (only when no build is running). */
	static void reset() {
		synchronized (LOCK) {
			if (S.phase == RUNNING) return;
			S.phase = IDLE;
			S.tasks.clear();
			S.log = null;
			S.error = "";
			S.headline = "";
			S.saved = false;
			S.notes = "";
		}
		changed();
	}

	static void stop() {
		cancel = true;
	}

	static void start(final Context ctx, final File dir, final String token) {
		synchronized (LOCK) {
			if (S.phase == RUNNING) return;
			S.phase = RUNNING;
			S.tasks.clear();
			S.log = null;
			S.error = "";
			S.headline = "Building";
			S.webUrl = "";
			S.repo = "";
			S.apk = null;
			S.saved = false;
			S.notes = "";
			S.upDone = 0;
			S.upTotal = 0;
			S.startMs = System.currentTimeMillis();
			S.endMs = 0;
		}
		cancel = false;
		changed();
		new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					work(ctx, dir, token);
				} catch (Exception e) {
					fail(friendly(e), null);
				}
			}
		}).start();
	}

	/** Builds on this phone with the PcLocalBuild engine. Shares the state and the build sheet with the GitHub build. */
	static void startLocal(final Context ctx, final File dir) {
		String why = PcGradle.needsGradle(dir);
		if (why != null && isGradleProject(dir) && token(ctx).length() > 0) {
			android.widget.Toast.makeText(ctx, "This project has " + why + ". Building on GitHub.", android.widget.Toast.LENGTH_LONG).show();
			start(ctx, dir, token(ctx));
			return;
		}
		synchronized (LOCK) {
			if (S.phase == RUNNING) return;
			S.phase = RUNNING;
			S.tasks.clear();
			S.log = null;
			S.error = "";
			S.headline = "Building on this phone";
			S.webUrl = "";
			S.repo = "";
			S.apk = null;
			S.saved = false;
			S.notes = "";
			S.upDone = 0;
			S.upTotal = 0;
			S.startMs = System.currentTimeMillis();
			S.endMs = 0;
		}
		cancel = false;
		changed();
		new Thread(new Runnable() {
			@Override
			public void run() {
				final int[] cur = {-1};
				PcResult r = PcLocalBuild.run(ctx.getApplicationContext(), dir, new PcPipeline.Events() {
					@Override
					public void onStepStart(String name) {
						cur[0] = begin(name);
					}

					@Override
					public void onStepEnd(boolean ok, String detail) {
						finish(cur[0], ok, detail);
					}

					@Override
					public void onNote(String note) {
						if (cur[0] >= 0) detail(cur[0], note);
					}

					@Override
					public boolean isCancelled() {
						return cancel;
					}
				});
				synchronized (LOCK) {
					S.notes = r.notes;
				}
				if (r.success && r.apk != null) succeed(r.apk);
				else fail(cancel ? "Stopped." : r.message, null);
			}
		}).start();
	}

	static void saveApk(Activity a) {
		State s = snapshot();
		if (s.apk == null) return;
		Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
		i.addCategory(Intent.CATEGORY_OPENABLE);
		i.setType("application/vnd.android.package-archive");
		i.putExtra(Intent.EXTRA_TITLE, s.apk.getName());
		a.startActivityForResult(i, REQ_APK);
	}

	static boolean onResult(Activity a, int req, int result, Intent data) {
		if (req != REQ_APK) return false;
		File apk = snapshot().apk;
		if (result != Activity.RESULT_OK || data == null || data.getData() == null || apk == null) return true;
		try {
			InputStream in = new FileInputStream(apk);
			OutputStream out = a.getContentResolver().openOutputStream(data.getData());
			copy(in, out);
			in.close();
			out.close();
			synchronized (LOCK) {
				S.saved = true;
			}
			changed();
			Toast.makeText(a, "APK saved. Open it in your file manager to install.", Toast.LENGTH_LONG).show();
		} catch (Exception e) {
			Toast.makeText(a, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
		}
		return true;
	}

	// ---------------------------------------------------------------- state helpers

	private static void changed() {
		final Runnable r = listener;
		if (r != null) UI.post(r);
	}

	private static int begin(String name) {
		int i;
		synchronized (LOCK) {
			Task t = new Task(name);
			t.status = ACTIVE;
			t.t0 = System.currentTimeMillis();
			S.tasks.add(t);
			i = S.tasks.size() - 1;
		}
		changed();
		return i;
	}

	private static void detail(int i, String d) {
		synchronized (LOCK) {
			if (i < S.tasks.size()) S.tasks.get(i).detail = d;
		}
		changed();
	}

	private static void finish(int i, boolean ok, String d) {
		synchronized (LOCK) {
			if (i < S.tasks.size()) {
				Task t = S.tasks.get(i);
				t.status = ok ? OK : BAD;
				t.t1 = System.currentTimeMillis();
				if (d != null) t.detail = d;
			}
		}
		changed();
	}

	private static void fail(String message, BuildLog.Result log) {
		synchronized (LOCK) {
			for (Task t : S.tasks) {
				if (t.status == ACTIVE) {
					t.status = BAD;
					t.t1 = System.currentTimeMillis();
				}
			}
			S.phase = FAILED;
			S.headline = cancel ? "Stopped" : "Build failed";
			S.error = message;
			S.log = log;
			S.endMs = System.currentTimeMillis();
		}
		changed();
	}

	private static void succeed(File apk) {
		synchronized (LOCK) {
			S.phase = DONE;
			S.headline = "APK ready";
			S.apk = apk;
			S.endMs = System.currentTimeMillis();
		}
		changed();
	}

	/** Replaces the timeline from index base on with the real steps of the GitHub job. */
	private static void setSteps(int base, JSONArray steps) {
		if (steps == null) return;
		synchronized (LOCK) {
			while (S.tasks.size() > base) S.tasks.remove(S.tasks.size() - 1);
			for (int i = 0; i < steps.length(); i++) {
				JSONObject s = steps.optJSONObject(i);
				if (s == null) continue;
				String n = s.optString("name", "");
				if (n.equals("Complete job") || n.startsWith("Post ")) continue;
				if (n.equals("Set up job")) n = "Prepare runner";
				Task t = new Task(n);
				String st = s.optString("status", "");
				String concl = s.isNull("conclusion") ? "" : s.optString("conclusion", "");
				if (st.equals("in_progress")) t.status = ACTIVE;
				else if (st.equals("completed")) t.status = concl.equals("success") || concl.equals("skipped") ? OK : BAD;
				t.t0 = iso(s.isNull("started_at") ? "" : s.optString("started_at", ""));
				t.t1 = t.status == OK || t.status == BAD ? iso(s.isNull("completed_at") ? "" : s.optString("completed_at", "")) : 0;
				if (t.status == ACTIVE && t.t0 == 0) t.t0 = System.currentTimeMillis();
				if (t.status == ACTIVE && n.startsWith("Build")) t.detail = "Compiling. The first build takes a few minutes.";
				S.tasks.add(t);
			}
		}
		changed();
	}

	private static long iso(String s) {
		if (s == null || s.length() < 19) return 0;
		try {
			SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
			f.setTimeZone(TimeZone.getTimeZone("UTC"));
			return f.parse(s.substring(0, 19)).getTime();
		} catch (Exception e) {
			return 0;
		}
	}

	private static String friendly(Exception e) {
		String m = String.valueOf(e.getMessage());
		if (cancel) return "Stopped.";
		if (m.startsWith("GitHub 401")) return "GitHub rejected the token. Create a new one with repo and workflow access.";
		if (m.startsWith("GitHub 403") && m.toLowerCase(Locale.ROOT).contains("rate limit")) return "GitHub is limiting requests. Wait a few minutes and build again; only changed files are sent next time.";
		if (m.startsWith("GitHub 403")) return "GitHub refused the request. The token needs repo and workflow access, or the rate limit was reached.";
		if (m.startsWith("GitHub 404")) return "GitHub could not find the repository. Check the token's access.";
		if (e instanceof UnknownHostException || e instanceof SocketTimeoutException) return "No connection to GitHub. Check your internet and try again.";
		if (e instanceof SocketException || e instanceof EOFException || e instanceof SSLException) return "The connection to GitHub dropped. Check your internet and try again.";
		return m;
	}

	// ---------------------------------------------------------------- the build

	private static void work(Context ctx, File dir, String token) throws Exception {
		int t = begin("Connect to GitHub");
		String user = call("GET", "/user", token, null).getString("login");
		String name = "ps-" + dir.getName().replaceAll("[^A-Za-z0-9._-]", "-");
		String repo = "/repos/" + user + "/" + name;
		try {
			call("GET", repo, token, null);
		} catch (FileNotFoundException e) {
			detail(t, "Creating private repository " + name);
			call("POST", "/user/repos", token, new JSONObject().put("name", name).put("private", true).put("auto_init", true));
			Thread.sleep(3000);
		}
		final String web = "https://github.com/" + user + "/" + name + "/actions";
		synchronized (LOCK) {
			S.repo = user + "/" + name;
			S.webUrl = web;
		}
		finish(t, true, user + "/" + name);

		// What does GitHub already have from the last build? Only changed files are sent.
		t = begin("Compare files");
		String parent = null, baseTree = null;
		HashMap<String, String> remote = new HashMap<String, String>();
		HashSet<String> bundled = new HashSet<String>(); // paths whose remote copy lives inside the bundle zips
		try {
			JSONObject ref = call("GET", repo + "/git/ref/heads/" + BRANCH, token, null);
			parent = ref.getJSONObject("object").getString("sha");
			baseTree = call("GET", repo + "/git/commits/" + parent, token, null).getJSONObject("tree").getString("sha");
			JSONArray items = call("GET", repo + "/git/trees/" + baseTree + "?recursive=1", token, null).getJSONArray("tree");
			HashMap<String, String> overlay = new HashMap<String, String>();
			String manifestSha = null;
			for (int i = 0; i < items.length(); i++) {
				JSONObject o = items.getJSONObject(i);
				if (!"blob".equals(o.optString("type", ""))) continue;
				String p = o.getString("path");
				if (p.equals(MANIFEST)) manifestSha = o.getString("sha");
				else if (!p.startsWith(".ps/") && !p.startsWith(".github/")) overlay.put(p, o.getString("sha"));
			}
			if (manifestSha != null) {
				String text = new String(Base64.decode(call("GET", repo + "/git/blobs/" + manifestSha, token, null).getString("content"), Base64.DEFAULT), "UTF-8");
				for (String line : text.split("\n")) {
					if (line.length() > 41 && line.charAt(40) == ' ') {
						remote.put(line.substring(41), line.substring(0, 40));
						bundled.add(line.substring(41));
					}
				}
			}
			remote.putAll(overlay); // single files sent after the bundle win over the zip
		} catch (FileNotFoundException e) {
			parent = null;
			baseTree = null; // first build of this project
			remote.clear();
			bundled.clear();
		}
		ArrayList<String> paths = new ArrayList<String>();
		ArrayList<File> files = new ArrayList<File>();
		collect(dir, "", paths, files);
		String[] shas = new String[paths.size()];
		ArrayList<Integer> changed = new ArrayList<Integer>();
		HashSet<String> local = new HashSet<String>();
		for (int i = 0; i < paths.size(); i++) {
			if (cancel) throw new IOException("Stopped");
			local.add(paths.get(i));
			shas[i] = gitSha(files.get(i));
			if (!shas[i].equals(remote.get(paths.get(i)))) changed.add(i);
			if (i % 50 == 0) detail(t, "Checking " + (i + 1) + " / " + paths.size());
		}
		ArrayList<String> removed = new ArrayList<String>();
		boolean removedFromBundle = false;
		for (String rp : remote.keySet()) {
			if (local.contains(rp)) continue;
			removed.add(rp);
			if (bundled.contains(rp)) removedFromBundle = true;
		}
		// Many changes (first build, big project): one zip is far faster than thousands of requests.
		final boolean bundle = changed.size() > DELTA_MAX || removedFromBundle;
		finish(t, true, paths.size() + " files, " + changed.size() + " changed");

		// Nothing changed and that exact commit already built fine: hand back its APK instead of building again.
		if (changed.isEmpty() && removed.isEmpty() && parent != null) {
			int r = begin("Look for a finished build");
			File old = null;
			try {
				JSONArray runs = call("GET", repo + "/actions/runs?head_sha=" + parent + "&per_page=5", token, null).getJSONArray("workflow_runs");
				for (int i = 0; i < runs.length() && old == null; i++) {
					JSONObject run = runs.getJSONObject(i);
					if (!"success".equals(run.optString("conclusion", ""))) continue;
					JSONArray arts = call("GET", repo + "/actions/runs/" + run.getLong("id") + "/artifacts", token, null).getJSONArray("artifacts");
					for (int k = 0; k < arts.length() && old == null; k++) {
						JSONObject a = arts.getJSONObject(k);
						if (a.optBoolean("expired", false) || !"apk".equals(a.optString("name", "apk"))) continue;
						old = download(ctx, a.getString("archive_download_url"), token);
					}
				}
			} catch (Exception e) {
				if (cancel) throw new IOException("Stopped");
				old = null; // fall back to a normal build
			}
			if (old != null) {
				finish(r, true, "Nothing changed, using the last APK (" + (old.length() / 1024) + " KB)");
				succeed(old);
				return;
			}
			finish(r, true, "No finished build to reuse");
		}

		t = begin("Upload changes");
		synchronized (LOCK) {
			S.upTotal = bundle ? paths.size() : changed.size();
			S.upDone = 0;
		}
		// new for every build, so each push starts a fresh run
		String yml = "name: APK\n# " + System.currentTimeMillis() + "\non:\n  push:\n    branches: [" + BRANCH + "]\n"
				+ "concurrency:\n  group: ps-apk\n  cancel-in-progress: true\n"
				+ "jobs:\n  build:\n    runs-on: ubuntu-latest\n    timeout-minutes: 40\n    steps:\n"
				+ "      - name: Fetch project\n        uses: actions/checkout@v6\n"
				+ "      - name: Unpack project\n        run: |\n          shopt -s nullglob\n          for z in .ps/bundle-*.zip; do unzip -q -n \"$z\" || [ $? -eq 1 ]; done\n"
				+ "      - name: Restore build folders\n        uses: actions/cache/restore@v4\n        with:\n          path: |\n            .gradle\n            build\n            */build\n            */*/build\n          key: ps-${{ runner.os }}-${{ github.run_id }}\n          restore-keys: ps-${{ runner.os }}-\n"
				+ "      - name: Set up Java 17\n        uses: actions/setup-java@v5\n        with:\n          distribution: temurin\n          java-version: 17\n"
				+ "      - name: Set up Gradle\n        uses: gradle/actions/setup-gradle@v6\n        with:\n          cache-read-only: false\n          add-job-summary: never\n          gradle-version: '" + gradleVersion(dir) + "'\n"
				+ "      - name: Build debug APK\n        run: gradle assembleDebug --stacktrace --parallel --build-cache\n"
				+ "      - name: Collect APK\n        uses: actions/upload-artifact@v7\n        with:\n          name: apk\n          compression-level: 0\n          path: '**/build/outputs/apk/debug/*.apk'\n          if-no-files-found: error\n"
				+ "      - name: Save build folders\n        if: always()\n        uses: actions/cache/save@v4\n        with:\n          path: |\n            .gradle\n            build\n            */build\n            */*/build\n          key: ps-${{ runner.os }}-${{ github.run_id }}\n";
		String cur, summary, commitParent = parent;
		int requests = 0;
		if (bundle) {
			File tmp = new File(ctx.getCacheDir(), "ps-bundle");
			try {
				ArrayList<File> parts = pack(tmp, paths, files, t);
				long total = 0, sent = 0;
				for (File part : parts) total += part.length();
				JSONArray batch = new JSONArray();
				for (int k = 0; k < parts.size(); k++) {
					batch.put(entry(".ps/bundle-" + k + ".zip").put("sha", uploadBlob(repo, token, parts.get(k), t, sent, total)));
					sent += parts.get(k).length();
					requests++;
				}
				StringBuilder mf = new StringBuilder();
				for (int i = 0; i < paths.size(); i++) mf.append(shas[i]).append(' ').append(paths.get(i)).append('\n');
				batch.put(entry(MANIFEST).put("content", mf.toString()));
				batch.put(entry(WORKFLOW).put("content", yml));
				cur = flush(repo, token, null, batch); // fresh tree: old single files and old zips are dropped
				requests++;
				commitParent = null; // no history to carry: the old zips can be cleaned up by GitHub
				synchronized (LOCK) {
					S.upDone = paths.size();
				}
				summary = paths.size() + " files as one package, " + mb(total);
			} finally {
				deleteTree(tmp);
			}
		} else {
			cur = baseTree;
			JSONArray batch = new JSONArray();
			int batchBytes = 0;
			for (int k = 0; k < changed.size(); k++) {
				if (cancel) throw new IOException("Stopped");
				int i = changed.get(k);
				byte[] data = bytes(new FileInputStream(files.get(i)));
				JSONObject e = entry(paths.get(i));
				if (isText(data)) {
					e.put("content", new String(data, "UTF-8"));
					batchBytes += data.length;
				} else {
					e.put("sha", call("POST", repo + "/git/blobs", token,
							new JSONObject().put("content", Base64.encodeToString(data, Base64.NO_WRAP)).put("encoding", "base64")).getString("sha"));
					requests++;
				}
				batch.put(e);
				synchronized (LOCK) {
					S.upDone++;
				}
				detail(t, S.upDone + " / " + S.upTotal + "  " + paths.get(i));
				if (batch.length() >= 150 || batchBytes > 1000000) {
					cur = flush(repo, token, cur, batch);
					requests++;
					batch = new JSONArray();
					batchBytes = 0;
				}
			}
			for (String rp : removed) batch.put(entry(rp).put("sha", JSONObject.NULL));
			batch.put(entry(WORKFLOW).put("content", yml));
			cur = flush(repo, token, cur, batch);
			requests++;
			summary = changed.size() == 0 && removed.isEmpty() ? "Nothing changed" : changed.size() + " changed, " + removed.size() + " removed";
		}
		JSONObject commit = new JSONObject().put("message", "PocketSyntax build").put("tree", cur);
		if (commitParent != null) commit.put("parents", new JSONArray().put(commitParent));
		String sha = call("POST", repo + "/git/commits", token, commit).getString("sha");
		try {
			call("PATCH", repo + "/git/refs/heads/" + BRANCH, token, new JSONObject().put("sha", sha).put("force", true));
		} catch (IOException e) {
			call("POST", repo + "/git/refs", token, new JSONObject().put("ref", "refs/heads/" + BRANCH).put("sha", sha));
		}
		finish(t, true, summary);

		int q = begin("Start build");
		int base = -1;
		long runId = 0, jobId = 0;
		for (int i = 0; i < 600; i++) { // about 30 minutes
			if (cancel) throw new IOException("Stopped");
			Thread.sleep(3000);
			JSONArray runs = call("GET", repo + "/actions/runs?head_sha=" + sha, token, null).getJSONArray("workflow_runs");
			if (runs.length() == 0) {
				detail(q, "Waiting for GitHub to pick it up");
				continue;
			}
			JSONObject run = runs.getJSONObject(0);
			runId = run.getLong("id");
			if (base < 0) {
				finish(q, true, "");
				synchronized (LOCK) {
					base = S.tasks.size();
				}
			}
			JSONArray jobs = call("GET", repo + "/actions/runs/" + runId + "/jobs", token, null).getJSONArray("jobs");
			boolean ready = false; // the APK is uploaded: no need to wait for the cache save that follows
			if (jobs.length() > 0) {
				JSONObject job = jobs.getJSONObject(0);
				jobId = job.getLong("id");
				JSONArray steps = job.optJSONArray("steps");
				setSteps(base, steps);
				for (int k = 0; steps != null && k < steps.length(); k++) {
					JSONObject st = steps.optJSONObject(k);
					if (st != null && "Collect APK".equals(st.optString("name", "")) && "completed".equals(st.optString("status", ""))
							&& "success".equals(st.isNull("conclusion") ? "" : st.optString("conclusion", ""))) ready = true;
				}
			}
			boolean completed = "completed".equals(run.getString("status"));
			if (!completed && !ready) continue;
			String conclusion = run.optString("conclusion", "");
			if (!ready && !"success".equals(conclusion)) {
				BuildLog.Result log = null;
				try {
					log = BuildLog.parse(fetchLog(repo, jobId, token));
				} catch (Exception ignored) {
					// the sheet falls back to the GitHub link
				}
				fail("The build " + (conclusion.length() == 0 ? "failed" : conclusion) + ".", log);
				return;
			}
			int d = begin("Download APK");
			JSONArray arts = call("GET", repo + "/actions/runs/" + runId + "/artifacts", token, null).getJSONArray("artifacts");
			if (arts.length() == 0 && !completed) {
				finish(d, false, "");
				continue; // listed a moment later
			}
			JSONObject art = arts.getJSONObject(0);
			File apk = download(ctx, art.getString("archive_download_url"), token);
			finish(d, true, (apk.length() / 1024) + " KB");
			succeed(apk);
			return;
		}
		throw new IOException("Timed out waiting for GitHub. Check " + web);
	}

	/** Creates one tree on top of base (null = empty) holding all entries; text files travel inline, so this is a single request. */
	private static String flush(String repo, String token, String base, JSONArray entries) throws IOException, JSONException {
		JSONObject body = new JSONObject().put("tree", entries);
		if (base != null) body.put("base_tree", base);
		return call("POST", repo + "/git/trees", token, body).getString("sha");
	}

	private static String fetchLog(String repo, long jobId, String token) throws IOException {
		HttpURLConnection c = open(API + repo + "/actions/jobs/" + jobId + "/logs", token);
		c.setInstanceFollowRedirects(false);
		c.setRequestProperty("Accept", "application/vnd.github+json");
		int code = c.getResponseCode();
		if (code >= 300 && code < 400) {
			String next = c.getHeaderField("Location");
			if (next == null) throw new IOException("No log link");
			c = open(next, null); // signed link: do not send the token
		} else if (code >= 400) {
			throw new IOException("Log not available (" + code + ")");
		}
		InputStream in = c.getInputStream();
		try {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			byte[] b = new byte[16384];
			int n, total = 0;
			while ((n = in.read(b)) > 0 && total < 6 * 1024 * 1024) {
				o.write(b, 0, n);
				total += n;
			}
			return o.toString("UTF-8");
		} finally {
			in.close();
		}
	}

	private static JSONObject entry(String path) throws JSONException {
		return new JSONObject().put("path", path).put("mode", "100644").put("type", "blob");
	}

	private static boolean skipDir(String n) {
		return n.matches("build|\\.gradle|\\.git|\\.idea|\\.github|\\.ps");
	}

	private static boolean skipFile(String n) {
		// never upload secrets
		return n.matches("local\\.properties|keystore\\.properties|\\.env.*|.*\\.(jks|keystore|apk)");
	}

	private static void collect(File d, String prefix, ArrayList<String> paths, ArrayList<File> files) {
		File[] list = d.listFiles();
		if (list == null) return;
		Arrays.sort(list);
		for (File f : list) {
			String n = f.getName();
			if (f.isDirectory()) {
				if (!skipDir(n)) collect(f, prefix + n + "/", paths, files);
			} else if (!skipFile(n)) {
				paths.add(prefix + n);
				files.add(f);
			}
		}
	}

	/** The SHA-1 git itself would give this file, so unchanged files can be skipped. */
	private static String gitSha(File f) throws IOException {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-1");
			md.update(("blob " + f.length() + "\u0000").getBytes("UTF-8"));
			InputStream in = new FileInputStream(f);
			try {
				byte[] b = new byte[16384];
				for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
			} finally {
				in.close();
			}
			StringBuilder sb = new StringBuilder();
			for (byte x : md.digest()) sb.append(String.format(Locale.US, "%02x", x));
			return sb.toString();
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IOException(e);
		}
	}

	/** Valid UTF-8 without NUL bytes can be sent inline as text. */
	private static boolean isText(byte[] b) {
		for (byte x : b) if (x == 0) return false;
		try {
			Charset.forName("UTF-8").newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b));
			return true;
		} catch (CharacterCodingException e) {
			return false;
		}
	}

	private static String gradleVersion(File dir) {
		try {
			String s = new String(bytes(new FileInputStream(new File(dir, "gradle/wrapper/gradle-wrapper.properties"))), "UTF-8");
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("gradle-([0-9.]+)-").matcher(s);
			if (m.find()) return m.group(1);
		} catch (IOException ignored) {
			// no wrapper file: use the current Gradle
		}
		return "current";
	}

	private static byte[] bytes(InputStream in) throws IOException {
		try {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			copy(in, o);
			return o.toByteArray();
		} finally {
			in.close();
		}
	}

	private static void copy(InputStream in, OutputStream out) throws IOException {
		byte[] b = new byte[8192];
		for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
	}

	private static HttpURLConnection open(String url, String token) throws IOException {
		HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
		c.setConnectTimeout(30000);
		c.setReadTimeout(60000);
		if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
		c.setRequestProperty("User-Agent", "PocketSyntax");
		return c;
	}

	private static boolean transientNet(IOException e) {
		return e instanceof UnknownHostException || e instanceof SocketTimeoutException || e instanceof SocketException
				|| e instanceof EOFException || e instanceof SSLException;
	}

	/** GitHub slows down heavy callers (secondary rate limit): wait and try again. */
	private static boolean slowDown(int code, String retry, String text, int attempt) throws IOException {
		if (!((code == 403 || code == 429) && attempt < 4 && (retry != null || text.toLowerCase(Locale.ROOT).contains("rate limit")))) return false;
		int wait = 60;
		try {
			if (retry != null) wait = Integer.parseInt(retry.trim());
		} catch (NumberFormatException ignored) {
			// keep the default
		}
		pause(Math.max(5, Math.min(wait, 90)), "GitHub asked to slow down");
		return true;
	}

	private static JSONObject call(String method, String path, String token, JSONObject body) throws IOException, JSONException {
		int net = 0;
		for (int attempt = 0; ; attempt++) {
			try {
				HttpURLConnection c = open(API + path, token);
				c.setRequestMethod(method);
				c.setRequestProperty("Accept", "application/vnd.github+json");
				if (body != null) {
					c.setDoOutput(true);
					c.setRequestProperty("Content-Type", "application/json");
					OutputStream o = c.getOutputStream();
					o.write(body.toString().getBytes("UTF-8"));
					o.close();
				}
				int code = c.getResponseCode();
				if (code == 404 && "GET".equals(method)) throw new FileNotFoundException("Not found: " + path);
				if (code >= 300) {
					InputStream e = c.getErrorStream();
					String text = e == null ? "" : new String(bytes(e), "UTF-8");
					if (slowDown(code, c.getHeaderField("Retry-After"), text, attempt)) continue;
					if (code >= 500 && net < 3) {
						net++;
						pause(2 << net, "GitHub is busy. Retrying");
						continue;
					}
					throw new IOException("GitHub " + code + " " + path + "\n" + text);
				}
				return new JSONObject(new String(bytes(c.getInputStream()), "UTF-8"));
			} catch (IOException e) {
				// a short drop of the mobile connection must not throw away the whole build
				if (!transientNet(e) || net >= 3) throw e;
				net++;
				pause(2 << net, "Connection problem. Retrying");
			}
		}
	}

	/** Uploads one big file as a git blob without holding it in memory (base64 is streamed). Returns the blob sha. */
	private static String uploadBlob(String repo, String token, File f, int task, long before, long total) throws IOException, JSONException {
		int net = 0;
		for (int attempt = 0; ; attempt++) {
			if (cancel) throw new IOException("Stopped");
			try {
				HttpURLConnection c = open(API + repo + "/git/blobs", token);
				c.setRequestMethod("POST");
				c.setRequestProperty("Accept", "application/vnd.github+json");
				c.setRequestProperty("Content-Type", "application/json");
				c.setReadTimeout(180000);
				c.setDoOutput(true);
				c.setChunkedStreamingMode(65536);
				OutputStream o = c.getOutputStream();
				InputStream in = new FileInputStream(f);
				try {
					o.write("{\"encoding\":\"base64\",\"content\":\"".getBytes("UTF-8"));
					byte[] buf = new byte[3 * 21845]; // a multiple of 3, so base64 pieces join without padding
					long sent = 0, shown = 0;
					int n;
					while ((n = readFully(in, buf)) > 0) {
						if (cancel) throw new IOException("Stopped");
						o.write(Base64.encode(buf, 0, n, Base64.NO_WRAP));
						sent += n;
						if (sent - shown > 262144) {
							shown = sent;
							detail(task, "Uploading " + mb(before + sent) + " / " + mb(total));
						}
					}
					o.write("\"}".getBytes("UTF-8"));
				} finally {
					in.close();
					o.close();
				}
				int code = c.getResponseCode();
				if (code >= 300) {
					InputStream e = c.getErrorStream();
					String text = e == null ? "" : new String(bytes(e), "UTF-8");
					if (slowDown(code, c.getHeaderField("Retry-After"), text, attempt)) continue;
					if (code >= 500 && net < 3) {
						net++;
						pause(2 << net, "GitHub is busy. Retrying");
						continue;
					}
					throw new IOException("GitHub " + code + " /git/blobs\n" + text);
				}
				return new JSONObject(new String(bytes(c.getInputStream()), "UTF-8")).getString("sha");
			} catch (IOException e) {
				if (!transientNet(e) || net >= 3) throw e;
				net++;
				pause(2 << net, "Connection dropped. Sending again");
			}
		}
	}

	private static int readFully(InputStream in, byte[] b) throws IOException {
		int got = 0, n;
		while (got < b.length && (n = in.read(b, got, b.length - got)) > 0) got += n;
		return got;
	}

	private static String mb(long bytes) {
		return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
	}

	/** Counts what reaches the zip file, so a part can be closed when it is big enough. */
	private static final class Counter extends FilterOutputStream {
		long n;

		Counter(OutputStream o) {
			super(o);
		}

		@Override
		public void write(int b) throws IOException {
			out.write(b);
			n++;
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			out.write(b, off, len);
			n += len;
		}
	}

	/** Zips the whole project into one or more files (split at PART_MAX) inside dir. */
	private static ArrayList<File> pack(File dir, ArrayList<String> paths, ArrayList<File> files, int task) throws IOException {
		deleteTree(dir);
		dir.mkdirs();
		ArrayList<File> parts = new ArrayList<File>();
		ZipOutputStream z = null;
		Counter cnt = null;
		byte[] b = new byte[16384];
		try {
			for (int i = 0; i < paths.size(); i++) {
				if (cancel) throw new IOException("Stopped");
				if (z == null) {
					File pf = new File(dir, "bundle-" + parts.size() + ".zip");
					parts.add(pf);
					cnt = new Counter(new FileOutputStream(pf));
					z = new ZipOutputStream(new BufferedOutputStream(cnt, 65536));
				}
				z.putNextEntry(new ZipEntry(paths.get(i)));
				InputStream in = new FileInputStream(files.get(i));
				try {
					for (int n; (n = in.read(b)) > 0; ) z.write(b, 0, n);
				} finally {
					in.close();
				}
				z.closeEntry();
				if (cnt.n > PART_MAX) {
					z.close();
					z = null;
				}
				if (i % 100 == 0) detail(task, "Packing " + (i + 1) + " / " + paths.size());
			}
		} finally {
			if (z != null) z.close();
		}
		return parts;
	}

	private static void deleteTree(File f) {
		File[] list = f.listFiles();
		if (list != null) for (File c : list) deleteTree(c);
		f.delete();
	}

	private static void pause(int seconds, String what) throws IOException {
		for (int i = seconds; i > 0; i--) {
			if (cancel) throw new IOException("Stopped");
			noteActive(what + ". Waiting " + i + "s");
			try {
				Thread.sleep(1000);
			} catch (InterruptedException e) {
				throw new IOException("Stopped");
			}
		}
		noteActive("");
	}

	private static void noteActive(String d) {
		synchronized (LOCK) {
			for (int i = S.tasks.size() - 1; i >= 0; i--) {
				if (S.tasks.get(i).status == ACTIVE) {
					S.tasks.get(i).detail = d;
					break;
				}
			}
		}
		changed();
	}

	/**
	 * Downloads the artifact zip to a temp file and reads it through the central directory (ZipFile).
	 * ZipInputStream cannot be used here: GitHub streams the zip with data descriptors, and for stored entries
	 * (compression-level 0) Android's ZipInputStream then reports a size of 0 and silently returns an empty file.
	 */
	private static File download(Context ctx, String url, String token) throws IOException {
		HttpURLConnection c = open(url, token);
		c.setInstanceFollowRedirects(false);
		int code = c.getResponseCode();
		if (code >= 300 && code < 400) {
			String next = c.getHeaderField("Location");
			if (next == null) throw new IOException("No download link from GitHub");
			c = open(next, null); // signed link: do not send the token
		} else if (code >= 400) {
			throw new IOException("Download failed (HTTP " + code + ")");
		}
		File tmp = new File(ctx.getCacheDir(), "ps-artifact.zip");
		try {
			InputStream in = c.getInputStream();
			try {
				FileOutputStream o = new FileOutputStream(tmp);
				try {
					copy(in, o);
				} finally {
					o.close();
				}
			} finally {
				in.close();
			}
			ZipFile zf = new ZipFile(tmp);
			try {
				for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
					ZipEntry e = en.nextElement();
					if (e.isDirectory() || !e.getName().endsWith(".apk")) continue;
					File apk = new File(ctx.getCacheDir(), new File(e.getName()).getName());
					InputStream zi = zf.getInputStream(e);
					try {
						FileOutputStream o = new FileOutputStream(apk);
						try {
							copy(zi, o);
						} finally {
							o.close();
						}
					} finally {
						zi.close();
					}
					if (apk.length() < 1024) {
						apk.delete();
						throw new IOException("The downloaded APK is empty. Press Build again.");
					}
					return apk;
				}
			} finally {
				zf.close();
			}
		} finally {
			tmp.delete();
		}
		throw new IOException("No APK in the build output");
	}
}
