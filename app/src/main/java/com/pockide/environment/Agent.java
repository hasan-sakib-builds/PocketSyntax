package com.pockide.environment;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.regex.Pattern;

/**
 * Tool-using coding agent. It can list / read / search files and edit them; every write goes through Host.confirm first
 * and is recorded so it can be undone. The network side lives in AiNet (HTTP, secure-DNS fallback, diagnostics) and
 * AiProvider (OpenAI-compatible and Gemini backends). run() blocks, so call it from a background thread.
 */
final class Agent {
	interface Host {
		File project();

		void log(String role, String text);

		void status(String s);

		void done();

		/** Blocks until the user answers. */
		boolean confirm(String path, String oldText, String newText, boolean isNew);

		void edited(File f);

		String context();
	}

	private static final String TOOLS = "[" +
			"{'type':'function','function':{'name':'list_files','description':'List project files as relative paths. Optional path prefix to narrow down.','parameters':{'type':'object','properties':{'path':{'type':'string'}}}}}," +
			"{'type':'function','function':{'name':'read_file','description':'Read a text file with line numbers. Use start_line/end_line for big files.','parameters':{'type':'object','properties':{'path':{'type':'string'},'start_line':{'type':'integer'},'end_line':{'type':'integer'}},'required':['path']}}}," +
			"{'type':'function','function':{'name':'search','description':'Case-insensitive text search across project files. Returns path:line: text. Optional path prefix narrows the search to one folder.','parameters':{'type':'object','properties':{'query':{'type':'string'},'path':{'type':'string'}},'required':['query']}}}," +
			"{'type':'function','function':{'name':'edit_file','description':'Replace exactly one occurrence of old_text with new_text in a file. old_text must match exactly (whitespace included) and be unique; include surrounding lines for context.','parameters':{'type':'object','properties':{'path':{'type':'string'},'old_text':{'type':'string'},'new_text':{'type':'string'}},'required':['path','old_text','new_text']}}}," +
			"{'type':'function','function':{'name':'write_file','description':'Create a new file or fully overwrite an existing one with content.','parameters':{'type':'object','properties':{'path':{'type':'string'},'content':{'type':'string'}},'required':['path','content']}}}" +
			"]";

	private static final int MAX_STEPS = 40;
	/** Free models only allow a few dozen requests a day, so a task there gets fewer steps. */
	private static final int MAX_STEPS_FREE = 16;
	private static final int MAX_RESULT = 6000;

	private final Host host;
	private final VPrefs prefs;
	private final AiNet net = new AiNet();
	private final ArrayList<AiProvider.Msg> msgs = new ArrayList<AiProvider.Msg>();
	private final ArrayList<Object[]> undo = new ArrayList<Object[]>();
	/** Provider + model the history belongs to; a change starts a fresh history (signatures and ids do not carry over). */
	private String histKey = "";
	volatile boolean cancelled;
	private int maxSteps = MAX_STEPS;
	/** The last real task; a short follow-up like "continue" gets it attached so the model does not wander. */
	private String lastTask = "";

	Agent(VPrefs prefs, Host host) {
		this.prefs = prefs;
		this.host = host;
	}

	/** Stops the current run, also breaking a request that is waiting on the network. */
	void cancel() {
		cancelled = true;
		net.abort();
	}

	// ---------------------------------------------------------------- loop

	void run(String user) {
		int mark = msgs.size();
		boolean progressed = false;
		try {
			net.reset();
			String k = prefs.aiBase.trim() + "|" + prefs.aiModel.trim();
			if (!k.equals(histKey)) {
				msgs.clear();
				histKey = k;
			}
			trimHistory();
			mark = msgs.size();
			String sent = user;
			if (user.trim().length() < 60 && lastTask.length() > 0) sent = user + "\n\n[Context: this continues the earlier task below. Do not re-read files you already read; make the edits now.]\n" + lastTask;
			else lastTask = user.length() > 3000 ? user.substring(0, 3000) : user;
			msgs.add(AiProvider.Msg.user(sent));
			AiChain chain = new AiChain(prefs.aiProfiles(), System.currentTimeMillis());
			maxSteps = chain.current().isFreeModel() ? MAX_STEPS_FREE : MAX_STEPS;
			String system = system();
			boolean finished = false;
			for (int step = 0; step < maxSteps && !cancelled; step++) {
				host.status(step == 0 ? "Thinking…" : "Working…");
				compact();
				AiProvider.Reply r = chat(chain, system);
				msgs.add(AiProvider.Msg.model(r));
				progressed = true;
				if (r.text.trim().length() > 0) host.log("ai", r.text.trim());
				if (r.calls.isEmpty()) {
					finished = true;
					break;
				}
				for (AiProvider.Call c : r.calls) {
					String result;
					if (cancelled) {
						result = "Cancelled by the user.";
					} else {
						host.status(c.name + "…");
						result = runTool(c);
					}
					String out = clip(result);
					if (step >= maxSteps - 6) out += "\n[Only " + (maxSteps - 1 - step) + " steps left. Stop exploring: make the edits now and then reply with a short summary.]";
					msgs.add(AiProvider.Msg.tool(c, out));
				}
			}
			if (cancelled) host.log("info", "Stopped.");
			else if (!finished) host.log("info", "Reached the " + maxSteps + "-step limit. Send another message to continue.");
			String note = quotaNote(chain);
			if (note.length() > 0 && !cancelled) host.log("info", note);
		} catch (Exception e) {
			if (!progressed) truncate(mark);
			if (cancelled) host.log("info", "Stopped.");
			else host.log("err", e.getMessage() == null ? e.toString() : e.getMessage());
		} finally {
			host.status("");
			host.done();
		}
	}

	/**
	 * One request with retries and fallback. A short rate limit is waited out (using the Retry-After header when there is one),
	 * a daily limit, a bad key or an outage moves on to the next provider in the chain.
	 */
	private AiProvider.Reply chat(AiChain chain, String system) throws Exception {
		int attempt = 0;
		while (true) {
			AiChain.Profile p = chain.current();
			try {
				AiProvider provider = chain.provider(net);
				prefs.countRequest(p.base, p.model);
				return provider.chat(system, msgs, new JSONArray(TOOLS));
			} catch (AiProvider.AiError e) {
				if (cancelled) throw e;
				long wait = AiChain.waitFor(e, attempt);
				if (wait >= 0) {
					host.status((e.code == 0 ? "Slow connection" : "Busy (HTTP " + e.code + ")") + ", retrying in " + Math.max(1, wait / 1000) + "s…");
					attempt++;
					pause(wait);
					continue;
				}
				AiChain.block(p, e, System.currentTimeMillis());
				String tried = chain.triedList();
				if (!chain.next(System.currentTimeMillis())) {
					if (chain.size() > 1) throw new AiProvider.AiError(e.code, e.getMessage() + "\n\nAll providers failed (" + tried + "). Check Backup providers in AI settings.", false, e.retryAfterMs, e.daily);
					throw e;
				}
				attempt = 0;
				String why = e.daily ? "daily limit reached" : e.code == 429 ? "rate limited" : e.code == 0 ? "no connection" : "HTTP " + e.code;
				host.log("info", p.label() + ": " + why + ". Switching to " + chain.current().label() + ".");
				host.status("Switching provider…");
			}
		}
	}

	/** A heads-up when a free model is close to its daily limit. */
	private String quotaNote(AiChain chain) {
		AiChain.Profile p = chain.current();
		int n = prefs.usedToday(p.base, p.model);
		if (p.isFreeModel() && n >= 40) {
			return "Requests today on " + p.label() + ": " + n + ". OpenRouter free models allow about 50 a day (1,000 after a one-time $10 credit purchase). Add a backup provider in AI settings.";
		}
		return "";
	}

	private void pause(long ms) throws InterruptedException {
		long end = System.currentTimeMillis() + ms;
		while (!cancelled && System.currentTimeMillis() < end) Thread.sleep(200);
	}

	private String runTool(AiProvider.Call c) {
		JSONObject args;
		try {
			args = new JSONObject(c.args.trim().length() == 0 ? "{}" : c.args);
		} catch (Exception e) {
			return "Error: tool arguments were not valid JSON. Send a single JSON object.";
		}
		try {
			return tool(c.name, args);
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	private static String clip(String s) {
		return s.length() > MAX_RESULT ? s.substring(0, MAX_RESULT) + "\n...[truncated]" : s;
	}

	/** Shrinks old tool output (everything but the last 10 messages) so requests stay small and fast. */
	private void compact() {
		for (int i = 0; i < msgs.size() - 10; i++) {
			AiProvider.Msg m = msgs.get(i);
			if (m.role == AiProvider.Msg.TOOL && m.text.length() > 500 && !m.text.startsWith("OK:")) {
				m.text = m.text.substring(0, 300) + "\n...[old output trimmed; read the file again if you need it]";
			}
		}
	}

	private void truncate(int mark) {
		while (msgs.size() > mark) msgs.remove(msgs.size() - 1);
	}

	private int chars() {
		int n = 0;
		for (AiProvider.Msg m : msgs) {
			n += m.text.length();
			for (AiProvider.Call c : m.calls) n += c.args.length();
		}
		return n;
	}

	/** Drops the oldest whole turns (a turn starts at a user message) when the history grows too big. */
	private void trimHistory() {
		while (!msgs.isEmpty() && (msgs.size() > 30 || chars() > 100000)) {
			int i = 1;
			while (i < msgs.size() && msgs.get(i).role != AiProvider.Msg.USER) i++;
			if (i >= msgs.size()) {
				msgs.clear();
				break;
			}
			for (int k = 0; k < i; k++) msgs.remove(0);
		}
	}

	String undoLast() {
		if (undo.isEmpty()) return "Nothing to undo";
		Object[] u = undo.remove(undo.size() - 1);
		File f = (File) u[0];
		String old = (String) u[1];
		if (old == null) f.delete();
		else Fs.write(f, old);
		host.edited(f);
		return "Reverted " + Fs.rel(host.project(), f);
	}

	private String system() {
		File proj = host.project();
		StringBuilder sb = new StringBuilder();
		sb.append("You are a coding agent inside PocketSyntax, a code editor running on an Android phone. ");
		sb.append("The project root is the working directory and every path is relative to it. ");
		sb.append("Explore with list_files, search and read_file before changing anything. ");
		sb.append("Use edit_file for small precise changes (old_text must be exact and unique) and write_file for new files. ");
		sb.append("Keep edits minimal and correct; never invent files you have not seen. ");
		sb.append("Call several tools in one reply when they are independent (for example read 3 files at once). ");
		sb.append("You have a limited number of steps: after reading about 6-8 files, start editing. Do not re-read a file you already read. ");
		sb.append("For build errors, check build.gradle, app/build.gradle, gradle.properties, gradle/wrapper/gradle-wrapper.properties and .github/workflows first, then fix the cause directly. ");
		sb.append("Do not open files that are unrelated to the task. ");
		sb.append("When you are done, reply with a short summary (at most 5 lines) in the language the user wrote in.\n\n");
		sb.append(host.context());
		for (String nm : new String[]{"CLAUDE.md", "AGENTS.md"}) {
			File f = new File(proj, nm);
			if (f.isFile() && f.length() < 20000) {
				String t = Fs.read(f);
				sb.append("\n\nProject instructions (").append(nm).append("):\n").append(t.length() > 4000 ? t.substring(0, 4000) : t);
				break;
			}
		}
		return sb.toString();
	}

	// ---------------------------------------------------------------- settings helpers

	/** Strips whitespace, quotes and a pasted "Bearer " prefix: the usual ways a key gets corrupted by copy/paste. */
	static String cleanKey(String k) {
		if (k == null) return "";
		k = k.replaceAll("\\s+", "").replace("\"", "").replace("'", "");
		if (k.regionMatches(true, 0, "Bearer", 0, 6)) k = k.substring(6);
		return k;
	}

	/** Model ids offered by the provider (OpenRouter: only free models that support tools). */
	static ArrayList<String> listModels(String baseUrl, String key) throws Exception {
		return AiProvider.create(new AiNet(), baseUrl, key, "").models();
	}

	/** Multi-line connectivity report (permission, DNS, TCP, HTTPS, key). Blocks: call it from a background thread. */
	static String diagnose(Context ctx, String baseUrl, String key, String model) {
		return AiNet.diagnose(ctx, baseUrl, key, model);
	}

	// ---------------------------------------------------------------- tools

	private File resolve(String rel) throws Exception {
		if (rel == null || rel.trim().length() == 0) throw new Exception("path is required");
		while (rel.startsWith("/")) rel = rel.substring(1);
		File root = host.project();
		File f = new File(root, rel);
		String rc = root.getCanonicalPath(), fc = f.getCanonicalPath();
		if (!fc.equals(rc) && !fc.startsWith(rc + File.separator)) throw new Exception("path is outside the project");
		return f;
	}

	private String tool(String name, JSONObject a) throws Exception {
		File root = host.project();
		if (name.equals("list_files")) {
			ArrayList<File> fs = new ArrayList<File>();
			Fs.walk(root, fs, false, 2000);
			String pre = a.optString("path", "");
			while (pre.startsWith("/")) pre = pre.substring(1);
			StringBuilder sb = new StringBuilder();
			int n = 0;
			for (File f : fs) {
				String rel = Fs.rel(root, f);
				if (pre.length() > 0 && !rel.startsWith(pre)) continue;
				if (n++ >= 300) {
					sb.append("...[more files not shown, use a path prefix]\n");
					break;
				}
				sb.append(rel).append('\n');
			}
			host.log("tool", "list_files " + pre);
			return n == 0 ? "No files" : sb.toString();
		}
		if (name.equals("read_file")) {
			File f = resolve(a.optString("path"));
			host.log("tool", "read_file " + a.optString("path"));
			if (!f.isFile()) return "Error: file not found";
			if (Fs.isBinary(f) || f.length() > 2L * 1024 * 1024) return "Error: binary or too large";
			String[] ls = Fs.read(f).split("\n", -1);
			int s = Math.max(1, a.optInt("start_line", 1));
			int e = Math.min(ls.length, a.optInt("end_line", s + 399));
			StringBuilder sb = new StringBuilder();
			for (int i = s; i <= e; i++) sb.append(i).append(": ").append(ls[i - 1]).append('\n');
			if (e < ls.length) sb.append("...[").append(ls.length - e).append(" more lines, use start_line/end_line]");
			return sb.toString();
		}
		if (name.equals("search")) {
			String q = a.optString("query");
			String pre = a.optString("path", "");
			while (pre.startsWith("/")) pre = pre.substring(1);
			host.log("tool", "search " + q + (pre.length() > 0 ? " in " + pre : ""));
			if (q.length() == 0) return "Error: query is required";
			Pattern p = Fs.pattern(q, false, false, false);
			ArrayList<Fs.Hit> hs = Fs.search(root, p, pre.length() > 0 ? 3000 : 200);
			if (hs.isEmpty()) return "No matches";
			StringBuilder sb = new StringBuilder();
			int n = 0;
			for (Fs.Hit h : hs) {
				String rel = Fs.rel(root, h.file);
				if (pre.length() > 0 && !rel.startsWith(pre)) continue;
				if (n >= 40) {
					sb.append("...[more matches, narrow the query or path]\n");
					break;
				}
				sb.append(rel).append(':').append(h.line + 1).append(": ").append(h.preview).append('\n');
				n++;
			}
			return n == 0 ? "No matches" : sb.toString();
		}
		if (name.equals("edit_file")) {
			String path = a.optString("path");
			File f = resolve(path);
			String oldT = a.optString("old_text"), newT = a.optString("new_text");
			host.log("tool", "edit_file " + path);
			if (!f.isFile()) return "Error: file not found (use write_file to create)";
			if (oldT.length() == 0) return "Error: old_text is empty";
			String cur = Fs.read(f);
			int i = cur.indexOf(oldT);
			if (i < 0) return "Error: old_text not found. It must match exactly, including whitespace. Read the file again.";
			if (cur.indexOf(oldT, i + 1) >= 0) return "Error: old_text matches more than once. Include more surrounding lines.";
			if (!host.confirm(path, oldT, newT, false)) return "The user rejected this edit. Do not retry the same change; ask what they want.";
			undo.add(new Object[]{f, cur});
			if (!Fs.write(f, cur.substring(0, i) + newT + cur.substring(i + oldT.length()))) return "Error: write failed";
			host.edited(f);
			return "OK: edited " + path;
		}
		if (name.equals("write_file")) {
			String path = a.optString("path");
			File f = resolve(path);
			String content = a.optString("content");
			host.log("tool", "write_file " + path);
			boolean isNew = !f.exists();
			String cur = isNew ? null : Fs.read(f);
			if (!host.confirm(path, cur == null ? "" : cur, content, isNew)) return "The user rejected this write.";
			undo.add(new Object[]{f, cur});
			if (!Fs.write(f, content)) return "Error: write failed";
			host.edited(f);
			return "OK: wrote " + path;
		}
		return "Error: unknown tool " + name;
	}
}
