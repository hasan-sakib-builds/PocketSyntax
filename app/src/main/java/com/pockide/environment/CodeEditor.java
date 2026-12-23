package com.pockide.environment;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.widget.EditText;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Code editor built on EditText so IME, selection handles and accessibility keep working.
 * Adds: highlighting of the visible window, line-number gutter, active line, bracket match/colors,
 * folding, multi-cursor, smart typing, undo/redo, completion hints and diagnostics.
 */
public class CodeEditor extends EditText {

	interface Listener {
		void onModified();

		void onCaret();

		void onSuggest(ArrayList<Complete.Item> items, int prefixLen);

		void onDiag(ArrayList<Diag.Issue> issues);

		void onAction(String action);
	}

	static final class HlSpan extends ForegroundColorSpan {
		HlSpan(int c) {
			super(c);
		}
	}

	static final class FoldSpan {
		final CharSequence hidden;
		final int lines;

		FoldSpan(CharSequence h) {
			hidden = h;
			int n = 0;
			for (int i = 0; i < h.length(); i++) if (h.charAt(i) == '\n') n++;
			if (h instanceof Spanned) for (FoldSpan f : ((Spanned) h).getSpans(0, h.length(), FoldSpan.class)) n += f.lines;
			lines = n;
		}
	}

	private static final class PlanEd {
		int s, e, caret, selLen, move;
		String t;

		PlanEd(int s, int e, String t, int caret) {
			this.s = s;
			this.e = e;
			this.t = t;
			this.caret = caret;
		}
	}

	private static final String MARK = "\u2026";
	private static final ExecutorService BG = Executors.newSingleThreadExecutor();

	private Listener listener;
	private VPrefs prefs;
	private VTheme th = VTheme.get(0);
	private Lang lang = Lang.PLAIN;
	private Highlighter hl = new Highlighter(Lang.PLAIN);
	private UndoMgr undo = new UndoMgr();
	private Doc doc;
	private boolean ready, loading, noUndo, silent, applyingMulti, largeFile;
	private String pendOld;
	private int pendStart, pendSelS, pendSelE;
	private final ArrayList<int[]> extras = new ArrayList<int[]>();
	private int hlFrom = -1, hlTo = -1;
	private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG), pNum = new Paint(Paint.ANTI_ALIAS_FLAG), pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path tmpPath = new Path();
	private int gutterW, numW;
	private int[] lineStarts = new int[]{0};
	private int lineCount = 1;
	private boolean linesDirty = true;
	private ArrayList<int[]> foldRegions = new ArrayList<int[]>();
	private final SparseIntArray foldMap = new SparseIntArray();
	private FoldSpan[] foldSpans = new FoldSpan[0];
	private int[] foldLine = new int[0];
	private final HashSet<Integer> issueLines = new HashSet<Integer>();
	private ArrayList<Diag.Issue> issues = new ArrayList<Diag.Issue>();
	private HashSet<String> words = new HashSet<String>();
	private int matchA = -1, matchB = -1;
	private int version;
	private long lastEdit;
	private float downX, downY;
	private boolean gutterTouch, moved;
	private final Handler h = new Handler(Looper.getMainLooper());

	private final Runnable hlRun = new Runnable() {
		@Override
		public void run() {
			highlightNow();
		}
	};
	private final Runnable idleRun = new Runnable() {
		@Override
		public void run() {
			analyze();
		}
	};
	private final Runnable sugRun = new Runnable() {
		@Override
		public void run() {
			suggestNow();
		}
	};

	public CodeEditor(Context c) {
		super(c);
		init();
	}

	private int dp(int v) {
		return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
	}

	private void init() {
		setBackground(null);
		setGravity(Gravity.TOP | Gravity.START);
		setHorizontallyScrolling(true);
		setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
				| InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
		setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
		setIncludeFontPadding(false);
		setOverScrollMode(OVER_SCROLL_NEVER);
		setVerticalScrollBarEnabled(true);
		if (Build.VERSION.SDK_INT >= 23) {
			setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
			setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
		}
		pStroke.setStyle(Paint.Style.STROKE);
		pStroke.setStrokeWidth(dp(1));
		pNum.setTextAlign(Paint.Align.RIGHT);
		addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int st, int count, int after) {
				if (loading || noUndo) {
					pendOld = null;
					return;
				}
				pendStart = st;
				pendOld = s.subSequence(st, st + count).toString();
				pendSelS = getSelectionStart();
				pendSelE = getSelectionEnd();
			}

			@Override
			public void onTextChanged(CharSequence s, int st, int before, int count) {
				linesDirty = true;
				hl.invalidateFrom(st);
				if (loading) return;
				if (!applyingMulti && !extras.isEmpty()) extras.clear();
				if (!noUndo && pendOld != null) {
					undo.record(pendStart, pendOld, s.subSequence(st, st + count).toString(), pendSelS, pendSelE, SystemClock.uptimeMillis());
				}
				pendOld = null;
			}

			@Override
			public void afterTextChanged(Editable e) {
				if (loading) return;
				updateGutter();
				scheduleHighlight(24);
				if (!silent) {
					lastEdit = SystemClock.uptimeMillis();
					scheduleIdle(550);
					scheduleSuggest();
					if (listener != null) listener.onModified();
				}
			}
		});
		setCustomSelectionActionModeCallback(new ActionMode.Callback() {
			@Override
			public boolean onCreateActionMode(ActionMode mode, Menu menu) {
				menu.add(0, 9001, 0, "Expand");
				menu.add(0, 9002, 1, "Comment");
				menu.add(0, 9003, 2, "Dup line");
				return true;
			}

			@Override
			public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
				return false;
			}

			@Override
			public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
				switch (item.getItemId()) {
					case 9001:
						expandSelection();
						return true;
					case 9002:
						toggleComment();
						return true;
					case 9003:
						duplicateLine();
						return true;
				}
				return false;
			}

			@Override
			public void onDestroyActionMode(ActionMode mode) {
			}
		});
		ready = true;
	}

	// ------------------------------------------------------------------ setup

	void setListener(Listener l) {
		listener = l;
	}

	void apply(VPrefs p) {
		prefs = p;
		th = p.vtheme();
		setTypeface(p.typeface());
		setTextSize(TypedValue.COMPLEX_UNIT_SP, p.fontSize);
		setTextColor(th.fg);
		setHighlightColor(th.selection);
		setBackgroundColor(th.bg);
		pNum.setTypeface(p.typeface());
		pNum.setTextSize(getTextSize() * 0.85f);
		if (Build.VERSION.SDK_INT >= 29) {
			try {
				GradientDrawable g = new GradientDrawable();
				g.setColor(th.accent);
				g.setSize(dp(2), (int) getTextSize());
				setTextCursorDrawable(g);
			} catch (Throwable ignored) {
			}
		}
		boolean wrap = p.wrap;
		setHorizontallyScrolling(!wrap);
		if (wrap) scrollTo(0, getScrollY());
		hl.emitBrackets = p.brackets && !largeFile;
		hl.reset();
		updateGutter();
		hlFrom = -1;
		scheduleHighlight(0);
		invalidate();
	}

	Lang lang() {
		return lang;
	}

	void load(Doc d) {
		doc = d;
		loading = true;
		h.removeCallbacks(hlRun);
		h.removeCallbacks(idleRun);
		h.removeCallbacks(sugRun);
		extras.clear();
		undo = d.undo;
		lang = d.lang();
		largeFile = d.text.length() > 400000;
		hl = new Highlighter(lang);
		hl.emitBrackets = prefs == null || (prefs.brackets && !largeFile);
		version++;
		setText(d.text);
		loading = false;
		linesDirty = true;
		hlFrom = -1;
		foldRegions = new ArrayList<int[]>();
		foldMap.clear();
		issues = new ArrayList<Diag.Issue>();
		issueLines.clear();
		words = new HashSet<String>();
		foldSpans = new FoldSpan[0];
		foldLine = new int[0];
		matchA = matchB = -1;
		int n = getText().length();
		updateGutter();
		setSelection(Math.max(0, Math.min(n, d.selS)), Math.max(0, Math.min(n, d.selE)));
		final int sy = d.scrollY, sx = d.scrollX;
		post(new Runnable() {
			@Override
			public void run() {
				scrollTo(sx, sy);
				highlightNow();
			}
		});
		scheduleHighlight(0);
		scheduleIdle(80);
		if (listener != null) {
			listener.onSuggest(new ArrayList<Complete.Item>(), 0);
			listener.onDiag(issues);
			listener.onCaret();
		}
	}

	void capture(Doc d) {
		unfoldAll();
		d.text = getText().toString();
		d.selS = getSelectionStart();
		d.selE = getSelectionEnd();
		d.scrollY = getScrollY();
		d.scrollX = getScrollX();
	}

	String fullText() {
		Editable e = getText();
		FoldSpan[] fs = e.getSpans(0, e.length(), FoldSpan.class);
		if (fs.length == 0) return e.toString();
		StringBuilder sb = new StringBuilder(e.length() + 64);
		expandInto(e, sb);
		return sb.toString();
	}

	private static void expandInto(CharSequence cs, StringBuilder sb) {
		FoldSpan[] fs = cs instanceof Spanned ? ((Spanned) cs).getSpans(0, cs.length(), FoldSpan.class) : new FoldSpan[0];
		if (fs.length == 0) {
			sb.append(cs);
			return;
		}
		final Spanned sp = (Spanned) cs;
		Arrays.sort(fs, new Comparator<FoldSpan>() {
			@Override
			public int compare(FoldSpan a, FoldSpan b) {
				return sp.getSpanStart(a) - sp.getSpanStart(b);
			}
		});
		int pos = 0;
		for (FoldSpan f : fs) {
			int s = sp.getSpanStart(f);
			sb.append(cs, pos, s);
			expandInto(f.hidden, sb);
			pos = s + 1;
		}
		sb.append(cs, pos, cs.length());
	}

	// ------------------------------------------------------------------ lines

	private void ensureLines() {
		if (!linesDirty) return;
		CharSequence t = getText();
		int n = t.length(), c = 1;
		for (int i = 0; i < n; i++) if (t.charAt(i) == '\n') c++;
		if (lineStarts.length < c) lineStarts = new int[c + c / 4 + 16];
		lineStarts[0] = 0;
		int k = 1;
		for (int i = 0; i < n; i++) if (t.charAt(i) == '\n') lineStarts[k++] = i + 1;
		lineCount = c;
		linesDirty = false;
	}

	int lineOf(int off) {
		ensureLines();
		int lo = 0, hi = lineCount - 1;
		while (lo < hi) {
			int m = (lo + hi + 1) >>> 1;
			if (lineStarts[m] <= off) lo = m;
			else hi = m - 1;
		}
		return lo;
	}

	private int lineStartOff(int line) {
		ensureLines();
		return lineStarts[Math.max(0, Math.min(lineCount - 1, line))];
	}

	private int lineEndOff(int line) {
		ensureLines();
		if (line >= lineCount - 1) return getText().length();
		return lineStarts[line + 1] - 1;
	}

	private int hiddenBefore(int line) {
		int s = 0;
		for (int i = 0; i < foldSpans.length; i++) if (foldLine[i] < line) s += foldSpans[i].lines;
		return s;
	}

	int actualLineOf(int off) {
		return lineOf(off) + hiddenBefore(lineOf(off));
	}

	int curLine() {
		return actualLineOf(getSelectionStart()) + 1;
	}

	int curCol() {
		int s = getSelectionStart();
		return s - lineStartOff(lineOf(s)) + 1;
	}

	int totalLines() {
		ensureLines();
		int s = lineCount;
		for (FoldSpan f : foldSpans) s += f.lines;
		return s;
	}

	int cursorCount() {
		return 1 + extras.size();
	}

	private void updateGutter() {
		if (prefs == null) return;
		ensureLines();
		int digits = Math.max(2, String.valueOf(totalLines()).length());
		numW = prefs.lineNumbers ? (int) (pNum.measureText("0") * digits) + dp(10) : 0;
		gutterW = numW + dp(16);
		int left = gutterW + dp(6);
		if (getPaddingLeft() != left) setPadding(left, dp(4), dp(10), dp(24));
	}

	// ------------------------------------------------------------------ highlight / analysis

	private void scheduleHighlight(long delay) {
		h.removeCallbacks(hlRun);
		h.postDelayed(hlRun, delay);
	}

	private void scheduleIdle(long delay) {
		h.removeCallbacks(idleRun);
		h.postDelayed(idleRun, delay);
	}

	private void scheduleSuggest() {
		h.removeCallbacks(sugRun);
		h.postDelayed(sugRun, 50);
	}

	private void removeHl(Editable e) {
		HlSpan[] old = e.getSpans(0, e.length(), HlSpan.class);
		for (int i = old.length - 1; i >= 0; i--) e.removeSpan(old[i]);
	}

	void highlightNow() {
		Layout lay = getLayout();
		if (lay == null || loading) return;
		final Editable e = getText();
		int n = e.length();
		int l1 = lay.getLineForVertical(Math.max(0, getScrollY()));
		int l2 = lay.getLineForVertical(getScrollY() + getHeight());
		int margin = largeFile ? 80 : 150;
		int a = lay.getLineStart(Math.max(0, l1 - margin));
		int b = lay.getLineEnd(Math.min(lay.getLineCount() - 1, l2 + margin));
		if (lang == Lang.PLAIN || lang == Lang.MD) {
			removeHl(e);
			hlFrom = 0;
			hlTo = n;
			return;
		}
		removeHl(e);
		final VTheme t = th;
		hl.highlight(e, a, b, new Highlighter.Sink() {
			@Override
			public void token(int s, int en, int type) {
				if (t.syn[type] != t.fg) e.setSpan(new HlSpan(t.syn[type]), s, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
			}
		});
		hlFrom = a;
		hlTo = b;
	}

	@Override
	protected void onScrollChanged(int l, int t, int ol, int ot) {
		super.onScrollChanged(l, t, ol, ot);
		if (!ready || loading) return;
		Layout lay = getLayout();
		if (lay == null) return;
		int l1 = lay.getLineForVertical(Math.max(0, getScrollY()));
		int l2 = lay.getLineForVertical(getScrollY() + getHeight());
		int a = lay.getLineStart(l1), b = lay.getLineEnd(l2);
		if (hlFrom < 0 || a < hlFrom || b > hlTo) highlightNow();
	}

	private void analyze() {
		if (loading || foldSpans.length > 0 || lang == Lang.PLAIN) return;
		final int v = ++version;
		final String text = getText().toString();
		final Lang l = lang;
		BG.execute(new Runnable() {
			@Override
			public void run() {
				final ArrayList<int[]> f = Folds.compute(text, l);
				final ArrayList<Diag.Issue> d = Diag.check(text, l);
				final HashSet<String> w = Complete.words(text);
				post(new Runnable() {
					@Override
					public void run() {
						if (v != version || foldSpans.length > 0) return;
						foldRegions = f;
						foldMap.clear();
						for (int[] r : f) foldMap.put(r[0], r[1]);
						issues = d;
						issueLines.clear();
						for (Diag.Issue i : d) issueLines.add(i.line);
						words = w;
						invalidate();
						if (listener != null) listener.onDiag(d);
					}
				});
			}
		});
	}

	ArrayList<Diag.Issue> issues() {
		return issues;
	}

	// ------------------------------------------------------------------ suggestions

	private boolean isWordChar(char c) {
		return Character.isJavaIdentifierPart(c) || ((lang.css || lang.markup) && c == '-');
	}

	private void suggestNow() {
		if (listener == null || loading) return;
		int s = getSelectionStart();
		boolean recent = SystemClock.uptimeMillis() - lastEdit < 2500;
		if (!recent || s != getSelectionEnd() || !extras.isEmpty() || lang == Lang.PLAIN || lang == Lang.MD || lang == Lang.JSON) {
			listener.onSuggest(new ArrayList<Complete.Item>(), 0);
			return;
		}
		CharSequence t = getText();
		int i = s;
		while (i > 0 && isWordChar(t.charAt(i - 1))) i--;
		int len = s - i;
		boolean afterLt = i > 0 && t.charAt(i - 1) == '<';
		int min = afterLt ? 1 : 2;
		if (len < min || (len > 0 && Character.isDigit(t.charAt(i)))) {
			listener.onSuggest(new ArrayList<Complete.Item>(), 0);
			return;
		}
		String prefix = t.subSequence(i, s).toString();
		listener.onSuggest(Complete.suggest(lang, prefix, words, 14), len);
	}

	void acceptSuggestion(Complete.Item it, int prefixLen) {
		ensureUnfolded();
		extras.clear();
		Editable e = getText();
		int caret = getSelectionStart();
		int s = Math.max(0, caret - prefixLen);
		String ins = it.insert;
		int caretAt = -1;
		if (it.kind == Complete.SNIPPET) {
			if (s > 0 && e.charAt(s - 1) == '<' && ins.startsWith("<")) s--;
			int ls = s;
			while (ls > 0 && e.charAt(ls - 1) != '\n') ls--;
			int k = ls;
			while (k < e.length() && (e.charAt(k) == ' ' || e.charAt(k) == '\t')) k++;
			String indent = e.subSequence(ls, Math.min(k, s)).toString();
			StringBuilder sb = new StringBuilder();
			String unit = unit();
			for (int i = 0; i < ins.length(); i++) {
				char c = ins.charAt(i);
				if (c == '\n') sb.append('\n').append(indent);
				else if (c == '\t') sb.append(unit);
				else if (c == '$' && i + 1 < ins.length() && ins.charAt(i + 1) == '0') {
					caretAt = sb.length();
					i++;
				} else sb.append(c);
			}
			ins = sb.toString();
			if (caretAt < 0) caretAt = ins.length();
		} else caretAt = ins.length();
		e.replace(s, caret, ins);
		setSelection(Math.min(e.length(), s + caretAt));
		if (listener != null) listener.onSuggest(new ArrayList<Complete.Item>(), 0);
	}

	// ------------------------------------------------------------------ folding

	boolean hasFolds() {
		return foldSpans.length > 0;
	}

	private void ensureUnfolded() {
		if (foldSpans.length > 0) unfoldAll();
	}

	private void refreshFolds() {
		final Editable e = getText();
		FoldSpan[] fs = e.getSpans(0, e.length(), FoldSpan.class);
		Arrays.sort(fs, new Comparator<FoldSpan>() {
			@Override
			public int compare(FoldSpan a, FoldSpan b) {
				return e.getSpanStart(a) - e.getSpanStart(b);
			}
		});
		linesDirty = true;
		ensureLines();
		int[] fl = new int[fs.length];
		for (int i = 0; i < fs.length; i++) fl[i] = lineOf(e.getSpanStart(fs[i]));
		foldSpans = fs;
		foldLine = fl;
	}

	private void foldRegion(int a, int b) {
		ensureLines();
		if (a < 0 || a >= lineCount) return;
		int hs = lineEndOff(a);
		int he = b - 1 >= lineCount - 1 ? getText().length() : lineEndOff(b - 1);
		if (he <= hs) return;
		Editable e = getText();
		SpannableStringBuilder hidden = new SpannableStringBuilder(e, hs, he);
		HlSpan[] old = hidden.getSpans(0, hidden.length(), HlSpan.class);
		for (HlSpan s : old) hidden.removeSpan(s);
		FoldSpan fs = new FoldSpan(hidden);
		boolean ou = noUndo, os = silent;
		noUndo = true;
		silent = true;
		try {
			e.replace(hs, he, MARK);
			e.setSpan(fs, hs, hs + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
		} finally {
			noUndo = ou;
			silent = os;
		}
		refreshFolds();
	}

	private void unfoldSpan(FoldSpan f) {
		Editable e = getText();
		int s = e.getSpanStart(f);
		if (s < 0) return;
		boolean ou = noUndo, os = silent;
		noUndo = true;
		silent = true;
		try {
			e.removeSpan(f);
			e.replace(s, s + 1, f.hidden);
		} finally {
			noUndo = ou;
			silent = os;
		}
	}

	void unfoldAll() {
		Editable e = getText();
		boolean any = false;
		for (;;) {
			FoldSpan[] fs = e.getSpans(0, e.length(), FoldSpan.class);
			if (fs.length == 0) break;
			any = true;
			unfoldSpan(fs[0]);
		}
		if (any) {
			refreshFolds();
			hlFrom = -1;
			scheduleHighlight(0);
			scheduleIdle(100);
			invalidate();
		}
	}

	void foldAll() {
		unfoldAll();
		ArrayList<int[]> rs = Folds.compute(getText().toString(), lang);
		if (rs.isEmpty()) return;
		Folds.sort(rs);
		ArrayList<int[]> top = new ArrayList<int[]>(), second = new ArrayList<int[]>();
		ArrayList<Integer> stack = new ArrayList<Integer>();
		for (int[] r : rs) {
			while (!stack.isEmpty() && stack.get(stack.size() - 1) <= r[0]) stack.remove(stack.size() - 1);
			if (stack.isEmpty()) top.add(r);
			else if (stack.size() == 1) second.add(r);
			stack.add(r[1]);
		}
		ArrayList<int[]> use = (top.size() == 1 && !second.isEmpty()) ? second : top;
		for (int i = use.size() - 1; i >= 0; i--) foldRegion(use.get(i)[0], use.get(i)[1]);
		hlFrom = -1;
		scheduleHighlight(0);
		invalidate();
	}

	private void toggleFoldAtLine(int line) {
		for (int i = 0; i < foldSpans.length; i++) {
			if (foldLine[i] == line) {
				unfoldSpan(foldSpans[i]);
				refreshFolds();
				hlFrom = -1;
				scheduleHighlight(0);
				scheduleIdle(100);
				invalidate();
				return;
			}
		}
		int end = foldMap.get(line, -1);
		if (end >= 0) {
			foldRegion(line, end);
			hlFrom = -1;
			scheduleHighlight(0);
			invalidate();
		}
	}

	// ------------------------------------------------------------------ drawing

	@Override
	protected void onDraw(Canvas c) {
		Layout lay = getLayout();
		if (lay == null || prefs == null) {
			super.onDraw(c);
			return;
		}
		int sx = getScrollX(), sy = getScrollY(), w = getWidth(), hh = getHeight();
		int top = getExtendedPaddingTop(), left = getCompoundPaddingLeft();
		int selS = getSelectionStart(), selE = getSelectionEnd();
		if (prefs.activeLine && selS == selE && selS >= 0) {
			int ln = lay.getLineForOffset(selE);
			pFill.setColor(th.lineHl);
			c.drawRect(sx, top + lay.getLineTop(ln), sx + w, top + lay.getLineBottom(ln), pFill);
		}
		if (matchA >= 0 && matchB >= 0) {
			drawBox(c, lay, matchA, top, left);
			drawBox(c, lay, matchB, top, left);
		}
		super.onDraw(c);
		for (int[] r : extras) {
			if (r[0] == r[1]) {
				int ln = lay.getLineForOffset(r[0]);
				float x = left + lay.getPrimaryHorizontal(r[0]);
				pFill.setColor(th.accent);
				c.drawRect(x, top + lay.getLineTop(ln), x + dp(2), top + lay.getLineBottom(ln), pFill);
			} else {
				tmpPath.reset();
				lay.getSelectionPath(r[0], r[1], tmpPath);
				c.save();
				c.translate(left, top);
				pFill.setColor(th.selection);
				c.drawPath(tmpPath, pFill);
				c.restore();
			}
		}
		// gutter
		pFill.setColor(th.gutterBg);
		c.drawRect(sx, sy, sx + gutterW, sy + hh, pFill);
		pFill.setColor(th.border);
		c.drawRect(sx + gutterW - 1, sy, sx + gutterW, sy + hh, pFill);
		int l1 = lay.getLineForVertical(Math.max(0, sy - top));
		int l2 = Math.min(lay.getLineCount() - 1, lay.getLineForVertical(sy + hh - top));
		CharSequence t = getText();
		int activeVis = selS >= 0 ? lay.getLineForOffset(selE) : -1;
		boolean wrap = prefs.wrap;
		for (int vl = l1; vl <= l2; vl++) {
			int off = lay.getLineStart(vl);
			if (wrap && off > 0 && t.charAt(off - 1) != '\n') continue;
			int ln = wrap ? lineOf(off) : vl;
			float base = top + lay.getLineBaseline(vl);
			if (prefs.lineNumbers) {
				pNum.setColor(vl == activeVis ? th.gutterActive : th.gutterFg);
				c.drawText(String.valueOf(ln + 1 + hiddenBefore(ln)), sx + numW - dp(4), base, pNum);
			}
			if (!issueLines.isEmpty() && issueLines.contains(ln + hiddenBefore(ln))) {
				pFill.setColor(th.error);
				float cy = (top + lay.getLineTop(vl) + top + lay.getLineBottom(vl)) / 2f;
				c.drawCircle(sx + dp(3), cy, dp(2), pFill);
			}
			boolean folded = false;
			for (int i = 0; i < foldLine.length; i++) if (foldLine[i] == ln) folded = true;
			if (folded || foldMap.get(ln, -1) >= 0) {
				float cx = sx + numW + dp(8);
				float cy = (top + lay.getLineTop(vl) + top + lay.getLineBottom(vl)) / 2f;
				float r = dp(3);
				tmpPath.reset();
				if (folded) {
					tmpPath.moveTo(cx - r, cy - r * 1.3f);
					tmpPath.lineTo(cx + r, cy);
					tmpPath.lineTo(cx - r, cy + r * 1.3f);
					pFill.setColor(th.accent);
				} else {
					tmpPath.moveTo(cx - r * 1.3f, cy - r);
					tmpPath.lineTo(cx + r * 1.3f, cy - r);
					tmpPath.lineTo(cx, cy + r);
					pFill.setColor(vl == activeVis ? th.gutterActive : th.gutterFg);
				}
				tmpPath.close();
				c.drawPath(tmpPath, pFill);
			}
		}
	}

	private void drawBox(Canvas c, Layout lay, int off, int top, int left) {
		if (off < 0 || off >= getText().length()) return;
		int ln = lay.getLineForOffset(off);
		float x = left + lay.getPrimaryHorizontal(off);
		float x2 = left + lay.getPrimaryHorizontal(off + 1);
		if (x2 <= x) x2 = x + getPaint().measureText("(");
		RectF r = new RectF(x, top + lay.getLineTop(ln), x2, top + lay.getLineBottom(ln));
		pFill.setColor(VTheme.blend(th.bg, th.accent, 0.25f));
		c.drawRect(r, pFill);
		pStroke.setColor(th.accent);
		c.drawRect(r, pStroke);
	}

	@Override
	protected void onSelectionChanged(int s, int e) {
		super.onSelectionChanged(s, e);
		if (!ready || loading) return;
		computeMatch();
		invalidate();
		if (listener != null) listener.onCaret();
		scheduleSuggest();
	}

	private static boolean isBracket(char c) {
		return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
	}

	private static char closerOf(char c) {
		switch (c) {
			case '(': return ')';
			case '[': return ']';
			case '{': return '}';
			case '"': return '"';
			case '\'': return '\'';
			case '`': return '`';
		}
		return 0;
	}

	private void computeMatch() {
		matchA = matchB = -1;
		if (prefs == null || !prefs.brackets) return;
		int p = getSelectionStart();
		if (p != getSelectionEnd() || p < 0) return;
		CharSequence t = getText();
		int n = t.length(), idx = -1;
		if (p > 0 && isBracket(t.charAt(p - 1))) idx = p - 1;
		else if (p < n && isBracket(t.charAt(p))) idx = p;
		if (idx < 0) return;
		char c = t.charAt(idx);
		boolean open = c == '(' || c == '[' || c == '{';
		char m = open ? closerOf(c) : c == ')' ? '(' : c == ']' ? '[' : '{';
		int depth = 0, limit = 30000;
		if (open) {
			for (int i = idx + 1; i < n && i < idx + limit; i++) {
				char ch = t.charAt(i);
				if (ch == c) depth++;
				else if (ch == m) {
					if (depth == 0) {
						matchA = idx;
						matchB = i;
						return;
					}
					depth--;
				}
			}
		} else {
			for (int i = idx - 1; i >= 0 && i > idx - limit; i--) {
				char ch = t.charAt(i);
				if (ch == c) depth++;
				else if (ch == m) {
					if (depth == 0) {
						matchA = i;
						matchB = idx;
						return;
					}
					depth--;
				}
			}
		}
	}

	// ------------------------------------------------------------------ touch

	@Override
	public boolean onTouchEvent(MotionEvent ev) {
		int a = ev.getActionMasked();
		float x = ev.getX(), y = ev.getY();
		if (a == MotionEvent.ACTION_DOWN) {
			downX = x;
			downY = y;
			moved = false;
			gutterTouch = x < gutterW;
			if (gutterTouch) return true;
		}
		if (a == MotionEvent.ACTION_MOVE && (Math.abs(x - downX) > dp(8) || Math.abs(y - downY) > dp(8))) moved = true;
		if (gutterTouch) {
			if (a == MotionEvent.ACTION_UP && !moved) gutterTap(y);
			if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) gutterTouch = false;
			return true;
		}
		if (a == MotionEvent.ACTION_UP && !moved && foldSpans.length > 0) {
			int off = getOffsetForPosition(x, y);
			final Editable e = getText();
			for (FoldSpan f : foldSpans) {
				int s = e.getSpanStart(f);
				if (off >= s && off <= s + 1) {
					unfoldSpan(f);
					refreshFolds();
					hlFrom = -1;
					scheduleHighlight(0);
					scheduleIdle(100);
					invalidate();
					return true;
				}
			}
		}
		return super.onTouchEvent(ev);
	}

	private void gutterTap(float y) {
		Layout lay = getLayout();
		if (lay == null) return;
		int vl = lay.getLineForVertical((int) (y + getScrollY() - getExtendedPaddingTop()));
		int off = lay.getLineStart(vl);
		int ln = lineOf(off);
		if (issueLines.contains(ln + hiddenBefore(ln))) {
			for (Diag.Issue i : issues) {
				if (i.line == ln + hiddenBefore(ln)) {
					Toast.makeText(getContext(), "Line " + (i.line + 1) + ": " + i.msg, Toast.LENGTH_LONG).show();
					break;
				}
			}
		}
		toggleFoldAtLine(ln);
	}

	// ------------------------------------------------------------------ input connection

	private boolean composing() {
		return BaseInputConnection.getComposingSpanStart(getText()) >= 0;
	}

	@Override
	public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
		InputConnection ic = super.onCreateInputConnection(outAttrs);
		if (ic == null) return null;
		outAttrs.imeOptions |= EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
		return new InputConnectionWrapper(ic, true) {
			@Override
			public boolean commitText(CharSequence text, int newCursorPosition) {
				if (text.length() == 0 || (composing() && extras.isEmpty())) return super.commitText(text, newCursorPosition);
				typeText(text.toString());
				return true;
			}

			@Override
			public boolean deleteSurroundingText(int before, int after) {
				if (composing() && extras.isEmpty()) return super.deleteSurroundingText(before, after);
				deleteAround(before, after);
				return true;
			}

			@Override
			public boolean sendKeyEvent(KeyEvent ev) {
				if (composing() && extras.isEmpty()) return super.sendKeyEvent(ev);
				int k = ev.getKeyCode();
				boolean ours = k == KeyEvent.KEYCODE_DEL || k == KeyEvent.KEYCODE_FORWARD_DEL || k == KeyEvent.KEYCODE_ENTER
						|| k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_TAB;
				if (!ours) return super.sendKeyEvent(ev);
				if (ev.getAction() == KeyEvent.ACTION_DOWN) {
					if (k == KeyEvent.KEYCODE_DEL) deleteAround(1, 0);
					else if (k == KeyEvent.KEYCODE_FORWARD_DEL) deleteAround(0, 1);
					else if (k == KeyEvent.KEYCODE_TAB) typeText("\t");
					else typeText("\n");
				}
				return true;
			}
		};
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent ev) {
		if (ev.isCtrlPressed()) {
			switch (keyCode) {
				case KeyEvent.KEYCODE_Z:
					if (ev.isShiftPressed()) redo();
					else undo();
					return true;
				case KeyEvent.KEYCODE_Y:
					redo();
					return true;
				case KeyEvent.KEYCODE_SLASH:
					toggleComment();
					return true;
				case KeyEvent.KEYCODE_D:
					selectNextOccurrence();
					return true;
				case KeyEvent.KEYCODE_S:
					if (listener != null) listener.onAction("save");
					return true;
				case KeyEvent.KEYCODE_P:
					if (listener != null) listener.onAction(ev.isShiftPressed() ? "palette" : "quick");
					return true;
				case KeyEvent.KEYCODE_G:
					if (listener != null) listener.onAction("goto");
					return true;
				case KeyEvent.KEYCODE_B:
					if (listener != null) listener.onAction("explorer");
					return true;
				case KeyEvent.KEYCODE_W:
					if (listener != null) listener.onAction("closetab");
					return true;
				case KeyEvent.KEYCODE_COMMA:
					if (listener != null) listener.onAction("settings");
					return true;
				case KeyEvent.KEYCODE_ENTER:
					if (listener != null) listener.onAction("run");
					return true;
				case KeyEvent.KEYCODE_F:
					if (listener != null) listener.onAction("find");
					return true;
				case KeyEvent.KEYCODE_K:
					if (ev.isShiftPressed()) {
						deleteLine();
						return true;
					}
					break;
			}
		}
		if (ev.isAltPressed() && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
			moveLine(-1);
			return true;
		}
		if (ev.isAltPressed() && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
			moveLine(1);
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_TAB) {
			if (ev.isShiftPressed()) outdent();
			else typeText("\t");
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
			typeText("\n");
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_DEL) {
			deleteAround(1, 0);
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
			deleteAround(0, 1);
			return true;
		}
		return super.onKeyDown(keyCode, ev);
	}

	@Override
	public boolean onTextContextMenuItem(int id) {
		if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
			ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
			if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
				CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(getContext());
				if (cs != null && cs.length() > 0) typeText(cs.toString());
			}
			return true;
		}
		if (id == android.R.id.cut || id == android.R.id.copy || id == android.R.id.selectAll) ensureUnfolded();
		if (Build.VERSION.SDK_INT >= 23) {
			if (id == android.R.id.undo) {
				undo();
				return true;
			}
			if (id == android.R.id.redo) {
				redo();
				return true;
			}
		}
		return super.onTextContextMenuItem(id);
	}

	// ------------------------------------------------------------------ smart editing

	private String unit() {
		int n = prefs == null ? 4 : prefs.tabSize;
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < n; i++) sb.append(' ');
		return sb.toString();
	}

	private static boolean isIdent(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	private int lineStartRaw(CharSequence t, int off) {
		while (off > 0 && t.charAt(off - 1) != '\n') off--;
		return off;
	}

	private int lineEndRaw(CharSequence t, int off) {
		int n = t.length();
		while (off < n && t.charAt(off) != '\n') off++;
		return off;
	}

	private boolean allBlank(CharSequence t, int a, int b) {
		for (int i = a; i < b; i++) if (t.charAt(i) != ' ' && t.charAt(i) != '\t') return false;
		return true;
	}

	private PlanEd planInsert(CharSequence t, int s, int e, String ins) {
		int n = t.length();
		if (ins.length() == 1) {
			char ch = ins.charAt(0);
			if (ch == '\n') return planEnter(t, s, e);
			if (ch == '\t') return planTab(t, s, e);
			boolean code = lang != Lang.PLAIN && lang != Lang.MD && prefs != null && prefs.autoClose;
			if (code) {
				char cl = closerOf(ch);
				boolean quote = ch == '"' || ch == '\'' || ch == '`';
				boolean closerOnly = ch == ')' || ch == ']' || ch == '}';
				if (s == e && s < n && t.charAt(s) == ch && (closerOnly || quote)) {
					PlanEd p = new PlanEd(s, s, "", 0);
					p.move = 1;
					return p;
				}
				if (s != e && cl != 0 && !(quote && lang.markup)) {
					String sel = t.subSequence(s, e).toString();
					PlanEd p = new PlanEd(s, e, ch + sel + cl, 1);
					p.selLen = sel.length();
					return p;
				}
				if (cl != 0 && s == e) {
					char prev = s > 0 ? t.charAt(s - 1) : 0, next = s < n ? t.charAt(s) : 0;
					boolean ok = true;
					if (quote) {
						if (isIdent(prev) || prev == ch || isIdent(next)) ok = false;
					} else if (isIdent(next)) ok = false;
					if (ok) return new PlanEd(s, e, "" + ch + cl, 1);
				}
				if (ch == '>' && lang.markup && s == e) {
					int ls = lineStartRaw(t, s);
					int lt = -1;
					for (int i = s - 1; i >= ls; i--) {
						char c = t.charAt(i);
						if (c == '>') break;
						if (c == '<') {
							lt = i;
							break;
						}
					}
					if (lt >= 0 && lt + 1 < s && t.charAt(lt + 1) != '/' && t.charAt(lt + 1) != '!' && t.charAt(lt + 1) != '?' && t.charAt(s - 1) != '/') {
						int k = lt + 1;
						while (k < s && (isIdent(t.charAt(k)) || t.charAt(k) == '-' || t.charAt(k) == ':')) k++;
						String name = t.subSequence(lt + 1, k).toString();
						if (name.length() > 0 && !isVoid(name) && lang != Lang.XML || (lang == Lang.XML && name.length() > 0)) {
							return new PlanEd(s, e, "></" + name + ">", 1);
						}
					}
				}
				if (closerOnly && s == e) {
					int ls = lineStartRaw(t, s);
					if (s > ls && allBlank(t, ls, s)) {
						int k = Math.min(prefs.tabSize, s - ls);
						if (t.charAt(s - 1) == ' ') return new PlanEd(s - k, e, String.valueOf(ch), 1);
					}
				}
			}
		}
		return new PlanEd(s, e, ins, ins.length());
	}

	private static boolean isVoid(String n) {
		n = n.toLowerCase();
		return n.equals("br") || n.equals("img") || n.equals("input") || n.equals("hr") || n.equals("meta") || n.equals("link")
				|| n.equals("area") || n.equals("base") || n.equals("col") || n.equals("embed") || n.equals("source") || n.equals("track")
				|| n.equals("wbr") || n.equals("param");
	}

	private PlanEd planEnter(CharSequence t, int s, int e) {
		int n = t.length();
		int ls = lineStartRaw(t, s);
		int k = ls;
		while (k < s && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) k++;
		String indent = t.subSequence(ls, k).toString();
		char prev = 0;
		for (int i = s - 1; i >= ls; i--) {
			char c = t.charAt(i);
			if (c != ' ' && c != '\t') {
				prev = c;
				break;
			}
		}
		char next = e < n ? t.charAt(e) : 0;
		String unit = unit();
		boolean open = prev == '{' || prev == '(' || prev == '[';
		String trimmed = t.subSequence(k, s).toString();
		if (open && next != 0 && next == closerOf(prev)) {
			return new PlanEd(s, e, "\n" + indent + unit + "\n" + indent, 1 + indent.length() + unit.length());
		}
		if (lang.markup && prev == '>' && next == '<' && e + 1 < n && t.charAt(e + 1) == '/') {
			return new PlanEd(s, e, "\n" + indent + unit + "\n" + indent, 1 + indent.length() + unit.length());
		}
		if (open || ((lang == Lang.PY || lang == Lang.YAML) && prev == ':')) {
			String r = "\n" + indent + unit;
			return new PlanEd(s, e, r, r.length());
		}
		if (lang.bs != null && lang.bs.equals("/*")) {
			if (trimmed.startsWith("/**")) {
				String r = "\n" + indent + " * ";
				return new PlanEd(s, e, r, r.length());
			}
			if (trimmed.startsWith("*") && !trimmed.startsWith("*/")) {
				String r = "\n" + indent + "* ";
				return new PlanEd(s, e, r, r.length());
			}
		}
		if (lang == Lang.MD && (trimmed.startsWith("- ") || trimmed.startsWith("* ")) && trimmed.length() > 2) {
			String r = "\n" + indent + trimmed.substring(0, 2);
			return new PlanEd(s, e, r, r.length());
		}
		String r = "\n" + indent;
		return new PlanEd(s, e, r, r.length());
	}

	private PlanEd planTab(CharSequence t, int s, int e) {
		String unit = unit();
		if (s != e && t.subSequence(s, e).toString().indexOf('\n') >= 0) {
			int a = lineStartRaw(t, s);
			int b = e;
			if (b > a && t.charAt(b - 1) == '\n') b--;
			StringBuilder sb = new StringBuilder();
			int i = a;
			while (i <= b) {
				int le = lineEndRaw(t, i);
				if (le > b) le = b;
				sb.append(unit).append(t.subSequence(i, le));
				if (le < b) sb.append('\n');
				i = le + 1;
			}
			PlanEd p = new PlanEd(a, b, sb.toString(), 0);
			p.selLen = sb.length();
			return p;
		}
		int col = s - lineStartRaw(t, s);
		int tab = prefs == null ? 4 : prefs.tabSize;
		int cnt = tab - (col % tab);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < cnt; i++) sb.append(' ');
		return new PlanEd(s, e, sb.toString(), cnt);
	}

	private PlanEd planBackspace(CharSequence t, int s, int e) {
		if (s != e) return new PlanEd(s, e, "", 0);
		if (s == 0) return null;
		int n = t.length();
		char prev = t.charAt(s - 1), next = s < n ? t.charAt(s) : 0;
		char cl = closerOf(prev);
		if (prefs != null && prefs.autoClose && cl != 0 && next == cl) return new PlanEd(s - 1, s + 1, "", 0);
		int ls = lineStartRaw(t, s);
		if (s > ls && allBlank(t, ls, s) && prev == ' ') {
			int tab = prefs == null ? 4 : prefs.tabSize;
			int k = ((s - ls - 1) % tab) + 1;
			return new PlanEd(s - k, s, "", 0);
		}
		int k = 1;
		if (Character.isLowSurrogate(prev) && s >= 2 && Character.isHighSurrogate(t.charAt(s - 2))) k = 2;
		return new PlanEd(s - k, s, "", 0);
	}

	/** Returns sorted, non-overlapping carets as {start, end, isPrimary}. */
	private ArrayList<int[]> carets() {
		ArrayList<int[]> all = new ArrayList<int[]>();
		int a = Math.max(0, getSelectionStart()), b = Math.max(0, getSelectionEnd());
		all.add(new int[]{Math.min(a, b), Math.max(a, b), 1});
		for (int[] x : extras) all.add(new int[]{x[0], x[1], 0});
		Collections.sort(all, new Comparator<int[]>() {
			@Override
			public int compare(int[] p, int[] q) {
				return p[0] != q[0] ? p[0] - q[0] : p[1] - q[1];
			}
		});
		ArrayList<int[]> out = new ArrayList<int[]>();
		for (int[] c : all) {
			if (!out.isEmpty()) {
				int[] last = out.get(out.size() - 1);
				if (c[0] < last[1] || (c[0] == last[0] && c[1] == last[1]) || (c[0] == last[0])) {
					if (c[2] == 1) out.set(out.size() - 1, c);
					continue;
				}
			}
			out.add(c);
		}
		return out;
	}

	private void typeText(String ins) {
		ensureUnfolded();
		Editable ed = getText();
		ArrayList<int[]> cs = carets();
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		for (int[] c : cs) plans.add(planInsert(ed, c[0], c[1], ins));
		applyPlans(cs, plans);
	}

	private void deleteAround(int before, int after) {
		ensureUnfolded();
		Editable ed = getText();
		ArrayList<int[]> cs = carets();
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		int n = ed.length();
		for (int[] c : cs) {
			if (before == 1 && after == 0) plans.add(planBackspace(ed, c[0], c[1]));
			else if (c[0] != c[1]) plans.add(new PlanEd(c[0], c[1], "", 0));
			else plans.add(new PlanEd(Math.max(0, c[0] - before), Math.min(n, c[1] + after), "", 0));
		}
		applyPlans(cs, plans);
	}

	private void applyPlans(ArrayList<int[]> cs, ArrayList<PlanEd> plans) {
		Editable ed = getText();
		int n = cs.size();
		// drop carets whose plan is null or overlaps the previous one
		ArrayList<int[]> kc = new ArrayList<int[]>();
		ArrayList<PlanEd> kp = new ArrayList<PlanEd>();
		int prevEnd = -1;
		for (int i = 0; i < n; i++) {
			PlanEd p = plans.get(i);
			if (p == null) {
				if (cs.get(i)[2] == 1 && n == 1) return;
				continue;
			}
			if (p.s < prevEnd) continue;
			kc.add(cs.get(i));
			kp.add(p);
			prevEnd = Math.max(p.e, p.s);
		}
		cs = kc;
		plans = kp;
		n = cs.size();
		if (n == 0) return;
		int selS = getSelectionStart(), selE = getSelectionEnd();
		boolean group = n > 1;
		if (group) undo.begin(selS, selE);
		applyingMulti = true;
		beginBatchEdit();
		try {
			for (int i = n - 1; i >= 0; i--) {
				PlanEd p = plans.get(i);
				if (p.move > 0) continue;
				if (p.s == p.e && p.t.length() == 0) continue;
				ed.replace(p.s, p.e, p.t);
			}
		} finally {
			endBatchEdit();
			applyingMulti = false;
		}
		int[] ns = new int[n], ne = new int[n];
		int delta = 0, prim = 0;
		for (int i = 0; i < n; i++) {
			PlanEd p = plans.get(i);
			if (cs.get(i)[2] == 1) prim = i;
			if (p.move > 0) {
				ns[i] = ne[i] = p.s + p.move + delta;
			} else {
				ns[i] = p.s + delta + p.caret;
				ne[i] = ns[i] + p.selLen;
				delta += p.t.length() - (p.e - p.s);
			}
		}
		int len = ed.length();
		extras.clear();
		for (int i = 0; i < n; i++) {
			ns[i] = Math.max(0, Math.min(len, ns[i]));
			ne[i] = Math.max(0, Math.min(len, ne[i]));
			if (i != prim) extras.add(new int[]{ns[i], ne[i]});
		}
		setSelection(ns[prim], ne[prim]);
		if (group) undo.end(ns[prim], ne[prim]);
		invalidate();
	}

	/** Apply line-oriented plans (ascending, non-overlapping) and remap all carets through them. */
	private void applyLinePlans(ArrayList<PlanEd> plans) {
		if (plans.isEmpty()) return;
		ensureUnfolded();
		Editable ed = getText();
		ArrayList<int[]> cs = carets();
		int[] pos = new int[cs.size() * 2];
		int prim = 0;
		for (int i = 0; i < cs.size(); i++) {
			pos[i * 2] = cs.get(i)[0];
			pos[i * 2 + 1] = cs.get(i)[1];
			if (cs.get(i)[2] == 1) prim = i;
		}
		undo.begin(getSelectionStart(), getSelectionEnd());
		applyingMulti = true;
		beginBatchEdit();
		try {
			for (int i = plans.size() - 1; i >= 0; i--) {
				PlanEd p = plans.get(i);
				ed.replace(p.s, p.e, p.t);
			}
		} finally {
			endBatchEdit();
			applyingMulti = false;
		}
		int len = ed.length();
		for (int j = 0; j < pos.length; j++) {
			int orig = pos[j], np = orig;
			for (PlanEd p : plans) {
				if (orig >= p.e) np += p.t.length() - (p.e - p.s);
				else if (orig > p.s) np += (p.s + p.t.length()) - orig;
			}
			pos[j] = Math.max(0, Math.min(len, np));
		}
		extras.clear();
		for (int i = 0; i < cs.size(); i++) if (i != prim) extras.add(new int[]{pos[i * 2], pos[i * 2 + 1]});
		setSelection(pos[prim * 2], pos[prim * 2 + 1]);
		undo.end(pos[prim * 2], pos[prim * 2 + 1]);
		invalidate();
	}

	private ArrayList<Integer> selectedLines() {
		ensureUnfolded();
		ArrayList<Integer> lines = new ArrayList<Integer>();
		for (int[] c : carets()) {
			int a = lineOf(c[0]), b = lineOf(c[1]);
			if (c[1] > c[0] && c[1] == lineStartOff(b) && b > a) b--;
			for (int l = a; l <= b; l++) if (!lines.contains(l)) lines.add(l);
		}
		Collections.sort(lines);
		return lines;
	}

	// ------------------------------------------------------------------ public editing actions

	void insert(String s) {
		typeText(s);
	}

	void undo() {
		ensureUnfolded();
		ArrayList<UndoMgr.Ed> es = undo.popUndo();
		if (es.isEmpty()) return;
		Editable ed = getText();
		extras.clear();
		boolean o = noUndo;
		noUndo = true;
		try {
			for (UndoMgr.Ed e : es) ed.replace(e.start, e.start + e.newS.length(), e.oldS);
		} finally {
			noUndo = o;
		}
		UndoMgr.Ed first = es.get(es.size() - 1);
		int len = ed.length();
		setSelection(Math.min(len, first.selS), Math.min(len, first.selE));
	}

	void redo() {
		ensureUnfolded();
		ArrayList<UndoMgr.Ed> es = undo.popRedo();
		if (es.isEmpty()) return;
		Editable ed = getText();
		extras.clear();
		boolean o = noUndo;
		noUndo = true;
		try {
			for (UndoMgr.Ed e : es) ed.replace(e.start, e.start + e.oldS.length(), e.newS);
		} finally {
			noUndo = o;
		}
		UndoMgr.Ed last = es.get(es.size() - 1);
		int len = ed.length();
		setSelection(Math.min(len, last.aftS), Math.min(len, last.aftE));
	}

	boolean canUndo() {
		return undo.canUndo();
	}

	boolean canRedo() {
		return undo.canRedo();
	}

	void outdent() {
		ArrayList<Integer> lines = selectedLines();
		Editable ed = getText();
		int tab = prefs == null ? 4 : prefs.tabSize;
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		for (int l : lines) {
			int ls = lineStartOff(l), k = 0;
			if (ls < ed.length() && ed.charAt(ls) == '\t') plans.add(new PlanEd(ls, ls + 1, "", 0));
			else {
				while (k < tab && ls + k < ed.length() && ed.charAt(ls + k) == ' ') k++;
				if (k > 0) plans.add(new PlanEd(ls, ls + k, "", 0));
			}
		}
		applyLinePlans(plans);
	}

	void toggleComment() {
		String open, close = null;
		if (lang.line != null) open = lang.line;
		else if (lang.bs != null) {
			open = lang.bs;
			close = lang.be;
		} else if (lang.markup) {
			open = "<!--";
			close = "-->";
		} else {
			if (listener != null) listener.onAction("toast:No comment syntax for " + lang.name);
			return;
		}
		ArrayList<Integer> lines = selectedLines();
		Editable ed = getText();
		boolean allCommented = true, any = false;
		int minIndent = Integer.MAX_VALUE;
		for (int l : lines) {
			int ls = lineStartOff(l), le = lineEndOff(l), k = ls;
			while (k < le && (ed.charAt(k) == ' ' || ed.charAt(k) == '\t')) k++;
			if (k == le) continue;
			any = true;
			minIndent = Math.min(minIndent, k - ls);
			String body = ed.subSequence(k, le).toString().trim();
			boolean has = body.startsWith(open) && (close == null || body.endsWith(close));
			if (!has) allCommented = false;
		}
		if (!any) return;
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		for (int l : lines) {
			int ls = lineStartOff(l), le = lineEndOff(l), k = ls;
			while (k < le && (ed.charAt(k) == ' ' || ed.charAt(k) == '\t')) k++;
			if (k == le) continue;
			if (allCommented) {
				int rs = k, re = k + open.length();
				if (re < le && ed.charAt(re) == ' ') re++;
				plans.add(new PlanEd(rs, re, "", 0));
				if (close != null) {
					int ce = le;
					while (ce > k && (ed.charAt(ce - 1) == ' ' || ed.charAt(ce - 1) == '\r')) ce--;
					int cs = ce - close.length();
					if (cs > 0 && ed.charAt(cs - 1) == ' ') cs--;
					if (cs > re) plans.add(new PlanEd(cs, ce, "", 0));
				}
			} else {
				plans.add(new PlanEd(ls + minIndent, ls + minIndent, open + " ", 0));
				if (close != null) plans.add(new PlanEd(le, le, " " + close, 0));
			}
		}
		applyLinePlans(plans);
	}

	void duplicateLine() {
		ArrayList<Integer> lines = selectedLines();
		if (lines.isEmpty()) return;
		Editable ed = getText();
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		int i = 0;
		while (i < lines.size()) {
			int j = i;
			while (j + 1 < lines.size() && lines.get(j + 1) == lines.get(j) + 1) j++;
			int a = lineStartOff(lines.get(i)), b = lineEndOff(lines.get(j));
			String block = ed.subSequence(a, b).toString();
			plans.add(new PlanEd(b, b, "\n" + block, 0));
			i = j + 1;
		}
		applyLinePlans(plans);
	}

	void deleteLine() {
		ArrayList<Integer> lines = selectedLines();
		if (lines.isEmpty()) return;
		ensureLines();
		ArrayList<PlanEd> plans = new ArrayList<PlanEd>();
		int i = 0;
		while (i < lines.size()) {
			int j = i;
			while (j + 1 < lines.size() && lines.get(j + 1) == lines.get(j) + 1) j++;
			int a = lines.get(i), b = lines.get(j);
			int s, e;
			if (b + 1 < lineCount) {
				s = lineStartOff(a);
				e = lineStartOff(b + 1);
			} else {
				s = a > 0 ? lineStartOff(a) - 1 : 0;
				e = getText().length();
			}
			plans.add(new PlanEd(s, e, "", 0));
			i = j + 1;
		}
		applyLinePlans(plans);
	}

	void moveLine(int dir) {
		ensureUnfolded();
		extras.clear();
		ArrayList<Integer> lines = selectedLines();
		if (lines.isEmpty()) return;
		int a = lines.get(0), b = lines.get(lines.size() - 1);
		ensureLines();
		Editable ed = getText();
		int s0 = getSelectionStart(), e0 = getSelectionEnd();
		if (dir < 0 && a > 0) {
			int ps = lineStartOff(a - 1), pe = lineEndOff(a - 1);
			int bs = lineStartOff(a), be = lineEndOff(b);
			String prev = ed.subSequence(ps, pe).toString(), block = ed.subSequence(bs, be).toString();
			ed.replace(ps, be, block + "\n" + prev);
			int d = prev.length() + 1;
			setSelection(s0 - d, e0 - d);
		} else if (dir > 0 && b + 1 < lineCount) {
			int bs = lineStartOff(a), be = lineEndOff(b);
			int ns = lineStartOff(b + 1), ne = lineEndOff(b + 1);
			String next = ed.subSequence(ns, ne).toString(), block = ed.subSequence(bs, be).toString();
			ed.replace(bs, ne, next + "\n" + block);
			int d = next.length() + 1;
			setSelection(s0 + d, e0 + d);
		}
	}

	// ------------------------------------------------------------------ multi-cursor

	void addCursor(int dir) {
		ensureUnfolded();
		ArrayList<int[]> cs = carets();
		int[] ref = dir > 0 ? cs.get(cs.size() - 1) : cs.get(0);
		int off = dir > 0 ? ref[1] : ref[0];
		int line = lineOf(off), col = off - lineStartOff(line);
		int nl = line + dir;
		if (nl < 0 || nl >= lineCount) return;
		int pos = Math.min(lineStartOff(nl) + col, lineEndOff(nl));
		extras.add(new int[]{pos, pos});
		invalidate();
		if (listener != null) listener.onCaret();
	}

	void clearCursors() {
		extras.clear();
		invalidate();
		if (listener != null) listener.onCaret();
	}

	void selectNextOccurrence() {
		ensureUnfolded();
		Editable ed = getText();
		int s = getSelectionStart(), e = getSelectionEnd();
		if (s == e) {
			int[] w = wordAt(s);
			if (w == null) return;
			setSelection(w[0], w[1]);
			return;
		}
		String text = ed.toString();
		String sel = text.substring(s, e);
		int from = e;
		for (int[] x : extras) from = Math.max(from, x[1]);
		int idx = text.indexOf(sel, from);
		if (idx < 0) idx = text.indexOf(sel);
		if (idx < 0) return;
		for (int[] x : extras) if (x[0] == idx) return;
		if (idx == s) return;
		extras.add(new int[]{s, e});
		setSelection(idx, idx + sel.length());
		bringToView(idx);
	}

	private int[] wordAt(int off) {
		CharSequence t = getText();
		int a = off, b = off;
		while (a > 0 && isIdent(t.charAt(a - 1))) a--;
		while (b < t.length() && isIdent(t.charAt(b))) b++;
		return a == b ? null : new int[]{a, b};
	}

	void expandSelection() {
		ensureUnfolded();
		CharSequence t = getText();
		int n = t.length();
		int s = getSelectionStart(), e = getSelectionEnd();
		ArrayList<int[]> cands = new ArrayList<int[]>();
		int[] w = wordAt(s);
		if (w != null) cands.add(w);
		int from = s;
		for (int level = 0; level < 8; level++) {
			int[] pr = enclosing(t, from, e);
			if (pr == null) break;
			cands.add(new int[]{pr[0] + 1, pr[1]});
			cands.add(new int[]{pr[0], pr[1] + 1});
			from = pr[0];
		}
		int ls = lineStartRaw(t, s), le = lineEndRaw(t, e);
		cands.add(new int[]{ls, le});
		cands.add(new int[]{0, n});
		int[] best = null;
		for (int[] c : cands) {
			if (c[0] <= s && c[1] >= e && (c[0] < s || c[1] > e)) {
				if (best == null || (c[1] - c[0]) < (best[1] - best[0])) best = c;
			}
		}
		if (best != null) setSelection(best[0], best[1]);
	}

	private int[] enclosing(CharSequence t, int from, int to) {
		int depth = 0, open = -1;
		for (int i = from - 1; i >= 0 && i > from - 100000; i--) {
			char c = t.charAt(i);
			if (c == ')' || c == ']' || c == '}') depth++;
			else if (c == '(' || c == '[' || c == '{') {
				if (depth == 0) {
					open = i;
					break;
				}
				depth--;
			}
		}
		if (open < 0) return null;
		depth = 0;
		int n = t.length();
		for (int i = Math.max(to, open + 1); i < n && i < open + 100000; i++) {
			char c = t.charAt(i);
			if (c == '(' || c == '[' || c == '{') depth++;
			else if (c == ')' || c == ']' || c == '}') {
				if (depth == 0) return new int[]{open, i};
				depth--;
			}
		}
		return null;
	}

	// ------------------------------------------------------------------ navigation

	void moveCaret(int dx, int dy) {
		extras.clear();
		Layout lay = getLayout();
		int s = getSelectionStart(), n = getText().length();
		if (dx != 0) {
			setSelection(Math.max(0, Math.min(n, (getSelectionEnd() == s ? s : (dx < 0 ? s : getSelectionEnd())) + dx)));
		} else if (lay != null) {
			int line = lay.getLineForOffset(getSelectionEnd());
			int nl = line + dy;
			if (nl < 0) setSelection(0);
			else if (nl >= lay.getLineCount()) setSelection(n);
			else {
				float x = lay.getPrimaryHorizontal(getSelectionEnd());
				setSelection(lay.getOffsetForHorizontal(nl, x));
			}
		}
	}

	void gotoLine(int line1) {
		unfoldAll();
		ensureLines();
		int l = Math.max(0, Math.min(lineCount - 1, line1 - 1));
		int off = lineStartOff(l);
		requestFocus();
		setSelection(off);
		bringToView(off);
	}

	void jumpTo(int line0, int col, int len) {
		unfoldAll();
		ensureLines();
		int l = Math.max(0, Math.min(lineCount - 1, line0));
		int off = Math.min(lineStartOff(l) + col, lineEndOff(l));
		int end = Math.min(getText().length(), off + Math.max(0, len));
		requestFocus();
		setSelection(off, end);
		bringToView(off);
	}

	private void bringToView(final int off) {
		post(new Runnable() {
			@Override
			public void run() {
				Layout lay = getLayout();
				if (lay == null) return;
				int y = getExtendedPaddingTop() + lay.getLineTop(lay.getLineForOffset(Math.min(off, getText().length()))) - getHeight() / 3;
				int max = Math.max(0, lay.getHeight() + getTotalPaddingTop() + getTotalPaddingBottom() - getHeight());
				scrollTo(getScrollX(), Math.max(0, Math.min(y, max)));
			}
		});
	}

	String selectedText() {
		int s = getSelectionStart(), e = getSelectionEnd();
		return s == e ? "" : getText().subSequence(Math.min(s, e), Math.max(s, e)).toString();
	}
}
