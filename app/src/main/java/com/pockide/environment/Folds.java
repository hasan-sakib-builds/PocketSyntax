package com.pockide.environment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.TreeMap;

/** Computes collapsible regions as {startLine, endLine}: lines start+1..end-1 get hidden, end stays visible. */
final class Folds {
	private Folds() {}

	static ArrayList<int[]> compute(final String text, Lang lang) {
		if (lang == Lang.PLAIN || text.length() == 0) return new ArrayList<int[]>();
		if (lang.indent) return byIndent(text);
		return byBrackets(text, lang);
	}

	private static ArrayList<int[]> byBrackets(final String text, Lang lang) {
		final TreeMap<Integer, Integer> best = new TreeMap<Integer, Integer>();
		final int[] stack = new int[4096];
		final int[] sp = {0};
		final int[] line = {0};
		final int[] pos = {0};
		Highlighter h = new Highlighter(lang);
		h.highlight(text, 0, text.length(), new Highlighter.Sink() {
			@Override
			public void token(int s, int e, int type) {
				if (type < Tok.BR0) return;
				while (pos[0] < s) {
					if (text.charAt(pos[0]) == '\n') line[0]++;
					pos[0]++;
				}
				char c = text.charAt(s);
				if (c == '(' || c == '[' || c == '{') {
					if (sp[0] < stack.length) stack[sp[0]++] = line[0];
				} else if (sp[0] > 0) {
					int a = stack[--sp[0]];
					if (line[0] - a >= 2) {
						Integer old = best.get(a);
						if (old == null || old < line[0]) best.put(a, line[0]);
					}
				}
			}
		});
		ArrayList<int[]> r = new ArrayList<int[]>();
		for (java.util.Map.Entry<Integer, Integer> en : best.entrySet()) r.add(new int[]{en.getKey(), en.getValue()});
		return r;
	}

	private static ArrayList<int[]> byIndent(String text) {
		String[] lines = text.split("\n", -1);
		int n = lines.length;
		int[] ind = new int[n];
		for (int i = 0; i < n; i++) ind[i] = indentOf(lines[i]);
		ArrayList<int[]> r = new ArrayList<int[]>();
		for (int i = 0; i < n; i++) {
			if (ind[i] < 0) continue;
			int j = i + 1;
			while (j < n && ind[j] < 0) j++;
			if (j >= n || ind[j] <= ind[i]) continue;
			int last = j;
			int k = j;
			while (k < n && (ind[k] < 0 || ind[k] > ind[i])) {
				if (ind[k] >= 0) last = k;
				k++;
			}
			int endLine = last + 1;
			if (endLine - i >= 2) r.add(new int[]{i, endLine});
		}
		return r;
	}

	/** Leading whitespace width, or -1 for a blank line. */
	private static int indentOf(String s) {
		int w = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == ' ') w++;
			else if (c == '\t') w += 4;
			else if (c == '\r') continue;
			else return w;
		}
		return -1;
	}

	static void sort(ArrayList<int[]> l) {
		int[][] a = l.toArray(new int[0][]);
		Arrays.sort(a, new Comparator<int[]>() {
			@Override
			public int compare(int[] x, int[] y) {
				return x[0] - y[0];
			}
		});
		l.clear();
		l.addAll(Arrays.asList(a));
	}
}
