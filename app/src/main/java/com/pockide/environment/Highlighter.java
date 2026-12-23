package com.pockide.environment;

import java.util.ArrayList;

/**
 * Incremental line-based tokenizer. It keeps state checkpoints every 100 lines so only the visible
 * window has to be tokenized after an edit. Pure Java, no Android dependency.
 */
final class Highlighter {
	interface Sink {
		void token(int start, int end, int type);
	}

	static final class St {
		int mode, cmode, depth;
		char delim;

		St copy() {
			St s = new St();
			s.mode = mode;
			s.cmode = cmode;
			s.depth = depth;
			s.delim = delim;
			return s;
		}
	}

	private static final class Cp {
		final int off;
		final St st;

		Cp(int off, St st) {
			this.off = off;
			this.st = st;
		}
	}

	final Lang lang;
	boolean emitBrackets = true;
	private final ArrayList<Cp> cps = new ArrayList<Cp>();

	Highlighter(Lang lang) {
		this.lang = lang;
	}

	/** Drop checkpoints that lie after an edit at {@code off}. */
	void invalidateFrom(int off) {
		while (!cps.isEmpty() && cps.get(cps.size() - 1).off > off) cps.remove(cps.size() - 1);
	}

	void reset() {
		cps.clear();
	}

	void highlight(CharSequence t, int from, int to, Sink sink) {
		int n = t.length();
		if (from < 0) from = 0;
		if (to > n) to = n;
		int lo = 0, hi = cps.size() - 1, best = -1;
		while (lo <= hi) {
			int m = (lo + hi) >>> 1;
			if (cps.get(m).off <= from) {
				best = m;
				lo = m + 1;
			} else hi = m - 1;
		}
		St st;
		int pos;
		if (best < 0) {
			st = new St();
			pos = 0;
		} else {
			st = cps.get(best).st.copy();
			pos = cps.get(best).off;
		}
		int fromLs = from;
		while (fromLs > 0 && t.charAt(fromLs - 1) != '\n') fromLs--;
		int lastCp = cps.isEmpty() ? -1 : cps.get(cps.size() - 1).off;
		int since = 0;
		while (pos < n && pos < to) {
			int le = pos;
			while (le < n && t.charAt(le) != '\n') le++;
			if (pos > lastCp && since >= 100) {
				cps.add(new Cp(pos, st.copy()));
				lastCp = pos;
				since = 0;
			}
			Sink sk = pos >= fromLs ? sink : null;
			if (lang.markup) scanMarkup(t, pos, le, st, sk);
			else scanCode(t, pos, le, lang, st, sk);
			since++;
			pos = le + 1;
		}
	}

	private void emit(Sink sk, int s, int e, int type) {
		if (sk != null && e > s) sk.token(s, e, type);
	}

	private static boolean startsWith(CharSequence t, String p, int i, int end) {
		int l = p.length();
		if (i + l > end) return false;
		for (int k = 0; k < l; k++) if (t.charAt(i + k) != p.charAt(k)) return false;
		return true;
	}

	private static int indexOf(CharSequence t, String p, int from, int end) {
		int l = p.length();
		for (int i = from; i + l <= end; i++) if (startsWith(t, p, i, end)) return i;
		return -1;
	}

	private static int indexOfIgnoreCase(CharSequence t, String p, int from, int end) {
		int l = p.length();
		for (int i = from; i + l <= end; i++) {
			int k = 0;
			while (k < l && Character.toLowerCase(t.charAt(i + k)) == p.charAt(k)) k++;
			if (k == l) return i;
		}
		return -1;
	}

	private static int indexOf3(CharSequence t, char c, int from, int end) {
		for (int i = from; i + 3 <= end; i++) {
			if (t.charAt(i) == c && t.charAt(i + 1) == c && t.charAt(i + 2) == c) return i;
		}
		return -1;
	}

	private static boolean isDigit(char c) {
		return c >= '0' && c <= '9';
	}

	private void scanCode(CharSequence t, int i, int end, Lang g, St st, Sink sk) {
		while (i < end) {
			char c = t.charAt(i);
			if (st.cmode == 1) {
				int e = g.be == null ? -1 : indexOf(t, g.be, i, end);
				if (e < 0) {
					emit(sk, i, end, Tok.COM);
					return;
				}
				e += g.be.length();
				emit(sk, i, e, Tok.COM);
				st.cmode = 0;
				i = e;
				continue;
			}
			if (st.cmode == 2) {
				int e = indexOf3(t, st.delim, i, end);
				if (e < 0) {
					emit(sk, i, end, Tok.STR);
					return;
				}
				e += 3;
				emit(sk, i, e, Tok.STR);
				st.cmode = 0;
				i = e;
				continue;
			}
			if (st.cmode == 3) {
				int j = i;
				while (j < end) {
					char d = t.charAt(j);
					if (d == '\\') {
						j += 2;
						continue;
					}
					if (d == '`') {
						j++;
						st.cmode = 0;
						break;
					}
					j++;
				}
				if (j > end) j = end;
				emit(sk, i, j, Tok.STR);
				i = j;
				continue;
			}
			if (c == ' ' || c == '\t') {
				i++;
				continue;
			}
			if (g.line != null && startsWith(t, g.line, i, end)) {
				emit(sk, i, end, Tok.COM);
				return;
			}
			if (g.bs != null && startsWith(t, g.bs, i, end)) {
				int e = indexOf(t, g.be, i + g.bs.length(), end);
				if (e < 0) {
					st.cmode = 1;
					emit(sk, i, end, Tok.COM);
					return;
				}
				e += g.be.length();
				emit(sk, i, e, Tok.COM);
				i = e;
				continue;
			}
			if (c == '`' && g.backtick) {
				int j = i + 1;
				boolean closed = false;
				while (j < end) {
					char d = t.charAt(j);
					if (d == '\\') {
						j += 2;
						continue;
					}
					if (d == '`') {
						j++;
						closed = true;
						break;
					}
					j++;
				}
				if (j > end) j = end;
				if (!closed) st.cmode = 3;
				emit(sk, i, j, Tok.STR);
				i = j;
				continue;
			}
			if (g.quotes.indexOf(c) >= 0) {
				if (g.triple && i + 2 < end && t.charAt(i + 1) == c && t.charAt(i + 2) == c) {
					int e = indexOf3(t, c, i + 3, end);
					if (e < 0) {
						st.cmode = 2;
						st.delim = c;
						emit(sk, i, end, Tok.STR);
						return;
					}
					e += 3;
					emit(sk, i, e, Tok.STR);
					i = e;
					continue;
				}
				int j = i + 1;
				while (j < end) {
					char d = t.charAt(j);
					if (d == '\\') {
						j += 2;
						continue;
					}
					if (d == c) {
						j++;
						break;
					}
					j++;
				}
				if (j > end) j = end;
				int type = Tok.STR;
				if (g.json && c == '"') {
					int k = j;
					while (k < end && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) k++;
					if (k < end && t.charAt(k) == ':') type = Tok.ATTR;
				}
				emit(sk, i, j, type);
				i = j;
				continue;
			}
			if (isDigit(c) || (c == '.' && i + 1 < end && isDigit(t.charAt(i + 1)))) {
				int j = i + 1;
				while (j < end) {
					char d = t.charAt(j);
					if (Character.isLetterOrDigit(d) || d == '_' || (d == '.' && j + 1 < end && isDigit(t.charAt(j + 1)))) j++;
					else break;
				}
				emit(sk, i, j, Tok.NUM);
				i = j;
				continue;
			}
			if (g.css && (c == '#' || c == '.') && i + 1 < end && Character.isLetterOrDigit(t.charAt(i + 1))) {
				int j = i + 1;
				while (j < end && (Character.isLetterOrDigit(t.charAt(j)) || t.charAt(j) == '-' || t.charAt(j) == '_')) j++;
				emit(sk, i, j, (c == '#' && st.depth > 0) ? Tok.NUM : Tok.TYPE);
				i = j;
				continue;
			}
			if (c == '@' && g.annot) {
				int j = i + 1;
				while (j < end && (Character.isJavaIdentifierPart(t.charAt(j)) || t.charAt(j) == '.' || (g.css && t.charAt(j) == '-'))) j++;
				emit(sk, i, j, Tok.ANN);
				i = j;
				continue;
			}
			if (Character.isJavaIdentifierStart(c) || (g.css && c == '-' && i + 1 < end && t.charAt(i + 1) == '-')) {
				int j = i + 1;
				while (j < end) {
					char d = t.charAt(j);
					if (Character.isJavaIdentifierPart(d) || (g.css && d == '-')) j++;
					else break;
				}
				String w = t.subSequence(i, j).toString();
				int k = j;
				while (k < end && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) k++;
				char nx = k < end ? t.charAt(k) : 0;
				if (g.kw.contains(w)) emit(sk, i, j, Tok.KW);
				else if (g.css && nx == ':' && st.depth > 0) emit(sk, i, j, Tok.PROP);
				else if (g.css && st.depth == 0) emit(sk, i, j, Tok.TYPE);
				else if (nx == '(' && !g.css) emit(sk, i, j, Tok.FUNC);
				else if (!g.css && Character.isUpperCase(w.charAt(0)) && !g.id.equals("yaml")) emit(sk, i, j, Tok.TYPE);
				i = j;
				continue;
			}
			if (c == '(' || c == '[' || c == '{') {
				if (emitBrackets) emit(sk, i, i + 1, Tok.BR0 + st.depth % 3);
				st.depth++;
				i++;
				continue;
			}
			if (c == ')' || c == ']' || c == '}') {
				if (st.depth > 0) st.depth--;
				if (emitBrackets) emit(sk, i, i + 1, Tok.BR0 + st.depth % 3);
				i++;
				continue;
			}
			i++;
		}
	}

	private static boolean isTagChar(char c) {
		return Character.isLetterOrDigit(c) || c == '-' || c == ':' || c == '_' || c == '.';
	}

	private void scanMarkup(CharSequence t, int i, int end, St st, Sink sk) {
		while (i < end) {
			int m = st.mode;
			if (m == 4) {
				int e = indexOf(t, "-->", i, end);
				if (e < 0) {
					emit(sk, i, end, Tok.COM);
					return;
				}
				e += 3;
				emit(sk, i, e, Tok.COM);
				st.mode = 0;
				i = e;
			} else if (m == 5 || m == 6) {
				int e = indexOfIgnoreCase(t, m == 5 ? "</script" : "</style", i, end);
				int stop = e < 0 ? end : e;
				scanCode(t, i, stop, m == 5 ? Lang.JS : Lang.CSS, st, sk);
				if (e < 0) return;
				st.mode = 0;
				st.cmode = 0;
				st.depth = 0;
				i = stop;
			} else if (m >= 7) {
				char c = t.charAt(i);
				if (c == ' ' || c == '\t') {
					i++;
				} else if (c == '>' || (c == '/' && i + 1 < end && t.charAt(i + 1) == '>')) {
					boolean plain = c == '>';
					int next = 0;
					if (plain && m == 8) next = 5;
					else if (plain && m == 9) next = 6;
					st.mode = next;
					if (next != 0) {
						st.cmode = 0;
						st.depth = 0;
					}
					i += plain ? 1 : 2;
				} else if (c == '"' || c == '\'') {
					int j = i + 1;
					while (j < end && t.charAt(j) != c) j++;
					if (j < end) j++;
					emit(sk, i, j, Tok.STR);
					i = j;
				} else if (c == '=') {
					i++;
				} else {
					int j = i;
					while (j < end) {
						char d = t.charAt(j);
						if (d == ' ' || d == '\t' || d == '=' || d == '>' || d == '"' || d == '\'') break;
						if (d == '/' && j + 1 < end && t.charAt(j + 1) == '>') break;
						j++;
					}
					if (j == i) j = i + 1;
					emit(sk, i, j, Tok.ATTR);
					i = j;
				}
			} else {
				int lt = i;
				while (lt < end && t.charAt(lt) != '<') lt++;
				if (lt >= end) return;
				i = lt;
				if (startsWith(t, "<!--", i, end)) {
					st.mode = 4;
					continue;
				}
				int j = i + 1;
				boolean closing = j < end && t.charAt(j) == '/';
				if (j < end && (t.charAt(j) == '/' || t.charAt(j) == '!' || t.charAt(j) == '?')) j++;
				int ns = j;
				while (j < end && isTagChar(t.charAt(j))) j++;
				if (j == ns) {
					i++;
					continue;
				}
				emit(sk, i, j, Tok.TAG);
				String name = t.subSequence(ns, j).toString().toLowerCase();
				st.mode = (!closing && name.equals("script") && lang.html) ? 8 : (!closing && name.equals("style") && lang.html) ? 9 : 7;
				i = j;
			}
		}
	}
}
