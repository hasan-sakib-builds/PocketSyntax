package com.pockide.environment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.json.JSONException;
import org.json.JSONTokener;

/** Lightweight diagnostics: unbalanced brackets, mismatched tags and JSON syntax errors. */
final class Diag {
	static final class Issue {
		final int line, col;
		final String msg;

		Issue(int line, int col, String msg) {
			this.line = line;
			this.col = col;
			this.msg = msg;
		}
	}

	private static final Set<String> VOID = new HashSet<String>(Arrays.asList(
			"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr", "!doctype", "?xml"));
	private static final Set<String> OPTIONAL_CLOSE = new HashSet<String>(Arrays.asList(
			"p", "li", "dt", "dd", "tr", "td", "th", "option", "thead", "tbody", "tfoot", "body", "head", "html"));

	private Diag() {}

	static ArrayList<Issue> check(final String text, Lang lang) {
		final ArrayList<Issue> out = new ArrayList<Issue>();
		if (text.length() == 0 || text.length() > 1500000) return out;
		if (lang == Lang.JSON) {
			jsonCheck(text, out);
			return out;
		}
		if (lang.markup) {
			tagCheck(text, lang, out);
			return out;
		}
		if (lang.quotes.length() == 0 && lang.line == null && lang.bs == null) return out;
		if (lang.indent) return out;
		final char[] oc = new char[2048];
		final int[] op = new int[2048];
		final int[] sp = {0};
		Highlighter h = new Highlighter(lang);
		h.highlight(text, 0, text.length(), new Highlighter.Sink() {
			@Override
			public void token(int s, int e, int type) {
				if (type < Tok.BR0) return;
				char c = text.charAt(s);
				if (c == '(' || c == '[' || c == '{') {
					if (sp[0] < oc.length) {
						oc[sp[0]] = c;
						op[sp[0]] = s;
						sp[0]++;
					}
				} else if (sp[0] == 0) {
					add(out, text, s, "Unexpected '" + c + "'");
				} else {
					char o = oc[sp[0] - 1];
					char want = o == '(' ? ')' : o == '[' ? ']' : '}';
					if (c != want) add(out, text, s, "Expected '" + want + "' but found '" + c + "'");
					else sp[0]--;
				}
			}
		});
		for (int i = 0; i < sp[0]; i++) add(out, text, op[i], "Unclosed '" + oc[i] + "'");
		return out;
	}

	private static void add(ArrayList<Issue> out, String text, int off, String msg) {
		if (out.size() >= 50) return;
		int line = 0, ls = 0;
		for (int i = 0; i < off && i < text.length(); i++) {
			if (text.charAt(i) == '\n') {
				line++;
				ls = i + 1;
			}
		}
		out.add(new Issue(line, off - ls, msg));
	}

	private static void jsonCheck(String text, ArrayList<Issue> out) {
		try {
			JSONTokener tk = new JSONTokener(text);
			tk.nextValue();
			char c = tk.nextClean();
			if (c != 0) add(out, text, Math.max(0, text.length() - 1), "Unexpected data after JSON value");
		} catch (JSONException e) {
			String m = String.valueOf(e.getMessage());
			int off = 0;
			int at = m.indexOf("at character ");
			if (at >= 0) {
				int j = at + 13, k = j;
				while (k < m.length() && Character.isDigit(m.charAt(k))) k++;
				try {
					off = Integer.parseInt(m.substring(j, k));
				} catch (Exception ignored) {
				}
			}
			int of = m.indexOf(" of ");
			if (of > 0) m = m.substring(0, of);
			add(out, text, Math.min(off, Math.max(0, text.length() - 1)), m);
		} catch (Exception ignored) {
		}
	}

	private static void tagCheck(final String text, Lang lang, final ArrayList<Issue> out) {
		final boolean html = lang.html;
		final ArrayList<String> names = new ArrayList<String>();
		final ArrayList<Integer> offs = new ArrayList<Integer>();
		Highlighter h = new Highlighter(lang);
		h.emitBrackets = false;
		h.highlight(text, 0, text.length(), new Highlighter.Sink() {
			@Override
			public void token(int s, int e, int type) {
				if (type != Tok.TAG) return;
				boolean closing = text.charAt(s + 1) == '/';
				int ns = s + (closing ? 2 : 1);
				String name = text.substring(ns, e).toLowerCase();
				if (name.length() == 0) return;
				char f = text.charAt(ns);
				if (f == '!' || f == '?') return;
				if (html && VOID.contains(name)) return;
				if (!closing) {
					int k = e;
					char q = 0;
					while (k < text.length()) {
						char c = text.charAt(k);
						if (q != 0) {
							if (c == q) q = 0;
						} else if (c == '"' || c == '\'') q = c;
						else if (c == '>') break;
						k++;
					}
					if (k < text.length() && k > 0 && text.charAt(k - 1) == '/') return;
					names.add(name);
					offs.add(s);
					return;
				}
				int idx = names.size() - 1;
				while (idx >= 0 && !names.get(idx).equals(name)) idx--;
				if (idx < 0) {
					add(out, text, s, "Unexpected closing tag </" + name + ">");
					return;
				}
				for (int j = names.size() - 1; j > idx; j--) {
					if (!(html && OPTIONAL_CLOSE.contains(names.get(j)))) add(out, text, offs.get(j), "Unclosed <" + names.get(j) + ">");
					names.remove(j);
					offs.remove(j);
				}
				names.remove(idx);
				offs.remove(idx);
			}
		});
		for (int i = 0; i < names.size(); i++) {
			if (!(html && OPTIONAL_CLOSE.contains(names.get(i)))) add(out, text, offs.get(i), "Unclosed <" + names.get(i) + ">");
		}
	}
}
