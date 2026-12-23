package com.pockide.environment;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;

import java.util.ArrayList;

/** User settings and per-project session (open tabs, recent files), persisted in SharedPreferences. */
final class VPrefs {
	static final String[] FONTS = {"Monospace", "Serif mono", "Sans mono", "Mono bold"};

	private final SharedPreferences sp;

	int theme, fontSize = 13, fontFamily, tabSize = 4;
	boolean wrap, lineNumbers = true, autoSave = true, autoClose = true, brackets = true, activeLine = true;
	boolean showKeys = true, restoreSession = true;
	/** AI assistant: any OpenAI-compatible endpoint (OpenRouter, Gemini, Groq, DeepSeek...). The key stays in this app's private storage. */
	String aiBase = "https://openrouter.ai/api/v1", aiKey = "", aiModel = "";

	VPrefs(Context c) {
		sp = c.getSharedPreferences("pockide_prefs", Context.MODE_PRIVATE);
		theme = sp.getInt("theme", VTheme.EMBER);
		if (!sp.getBoolean("emberIntro", false)) {
			// the new home design is built around the Ember theme: switch to it once, the theme picker still changes it back
			theme = VTheme.EMBER;
			sp.edit().putInt("theme", theme).putBoolean("emberIntro", true).apply();
		}
		fontSize = sp.getInt("fontSize", 13);
		fontFamily = sp.getInt("fontFamily", 0);
		tabSize = sp.getInt("tabSize", 4);
		wrap = sp.getBoolean("wrap", false);
		lineNumbers = sp.getBoolean("lineNumbers", true);
		autoSave = sp.getBoolean("autoSave", true);
		autoClose = sp.getBoolean("autoClose", true);
		brackets = sp.getBoolean("brackets", true);
		activeLine = sp.getBoolean("activeLine", true);
		showKeys = sp.getBoolean("showKeys", true);
		restoreSession = sp.getBoolean("restoreSession", true);
		aiBase = sp.getString("aiBase", aiBase);
		aiKey = sp.getString("aiKey", "");
		aiModel = sp.getString("aiModel", "");
	}

	/** Host part of a base URL ("https://api.deepseek.com/v1" -> "api.deepseek.com"); a bare host returns itself. */
	static String hostOf(String base) {
		if (base == null) return "";
		String b = base.trim().toLowerCase(java.util.Locale.ROOT);
		int i = b.indexOf("://");
		if (i >= 0) b = b.substring(i + 3);
		int j = b.indexOf('/');
		return j >= 0 ? b.substring(0, j) : b;
	}

	/** One key per provider host, so switching providers never sends the wrong key. */
	String keyFor(String base) {
		String k = sp.getString("aiKey@" + hostOf(base), "");
		return k.length() == 0 && hostOf(base).equals(hostOf(aiBase)) ? aiKey : k;
	}

	void rememberKey(String baseOrHost, String key) {
		sp.edit().putString("aiKey@" + hostOf(baseOrHost), key).apply();
	}

	void save() {
		sp.edit().putInt("theme", theme).putInt("fontSize", fontSize).putInt("fontFamily", fontFamily).putInt("tabSize", tabSize)
				.putBoolean("wrap", wrap).putBoolean("lineNumbers", lineNumbers).putBoolean("autoSave", autoSave)
				.putBoolean("autoClose", autoClose).putBoolean("brackets", brackets).putBoolean("activeLine", activeLine)
				.putBoolean("showKeys", showKeys).putBoolean("restoreSession", restoreSession)
				.putString("aiBase", aiBase).putString("aiKey", aiKey).putString("aiModel", aiModel).apply();
	}

	VTheme vtheme() {
		return VTheme.get(theme);
	}

	Typeface typeface() {
		switch (fontFamily) {
			case 1: return Typeface.create("serif-monospace", Typeface.NORMAL);
			case 2: return Typeface.create("sans-serif-monospace", Typeface.NORMAL);
			case 3: return Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
			default: return Typeface.MONOSPACE;
		}
	}

	/** Name of the project that was open when the app was last left; empty when on the home screen. */
	String getLast() {
		return sp.getString("lastProject", "");
	}

	void setLast(String s) {
		sp.edit().putString("lastProject", s).apply();
	}

	// ---- session: open files (relative paths, '|' separated) + active index + recent files ----

	void saveSession(String project, ArrayList<String> openRel, int activeIndex, int splitMode) {
		StringBuilder sb = new StringBuilder();
		for (String s : openRel) {
			if (sb.length() > 0) sb.append('|');
			sb.append(s);
		}
		sp.edit().putString("open:" + project, sb.toString()).putInt("act:" + project, activeIndex).putInt("split:" + project, splitMode).apply();
	}

	ArrayList<String> openFiles(String project) {
		return split(sp.getString("open:" + project, ""));
	}

	int activeIndex(String project) {
		return sp.getInt("act:" + project, 0);
	}

	int splitMode(String project) {
		return sp.getInt("split:" + project, 0);
	}

	ArrayList<String> recents(String project) {
		return split(sp.getString("recent:" + project, ""));
	}

	/** Most-recently-used first, capped at 12. */
	void touchRecent(String project, String rel) {
		ArrayList<String> r = recents(project);
		r.remove(rel);
		r.add(0, rel);
		while (r.size() > 12) r.remove(r.size() - 1);
		StringBuilder sb = new StringBuilder();
		for (String s : r) {
			if (sb.length() > 0) sb.append('|');
			sb.append(s);
		}
		sp.edit().putString("recent:" + project, sb.toString()).apply();
	}

	void forgetProject(String project) {
		sp.edit().remove("open:" + project).remove("act:" + project).remove("split:" + project).remove("recent:" + project).apply();
	}

	private static ArrayList<String> split(String s) {
		ArrayList<String> r = new ArrayList<String>();
		if (s == null || s.length() == 0) return r;
		for (String x : s.split("\\|")) if (x.length() > 0) r.add(x);
		return r;
	}
}
