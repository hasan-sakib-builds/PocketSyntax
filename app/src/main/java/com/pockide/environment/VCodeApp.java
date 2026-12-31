package com.pockide.environment;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;

/**
 * Whole app UI: project home, workspace (explorer, tabs, split editors, key row), omnibar / command palette,
 * project search, settings and preview. Heavy work (file indexing, searching, counting) runs on a small
 * background pool so the UI thread stays free.
 */
final class VCodeApp {
	private static final int REQ_EXPORT = 7101, REQ_IMPORT = 7102, REQ_ICON = 7103;
	private static final int T_FILE = 0, T_CMD = 1, T_HIT = 2, T_HEAD = 3, T_INFO = 4;

	private final Activity act;
	private final VPrefs prefs;
	private final FrameLayout holder;
	private final File base;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final ExecutorService io = Executors.newFixedThreadPool(2);
	private VTheme th;
	private boolean destroyed;

	private int screen; // 0 home, 1 workspace, 2 preview
	private File project;
	private final ArrayList<Doc> docs = new ArrayList<Doc>();
	private final Pane[] panes = new Pane[2];
	private int active;
	private boolean split, explorerOpen, livePreview;
	private PreviewView live, full;
	private boolean xmlSplit;
	private Agent agent;
	private Thread aiThread;
	private final ArrayList<String[]> aiLog = new ArrayList<String[]>();
	private Dialog aiDlg;
	private LinearLayout aiList;
	private ScrollView aiScroll;
	private TextView aiStatus;
	private ImageView aiSend;
	private boolean aiBusy, aiAuto;
	private ScrollView xmlHost;
	private final Runnable xmlRender = new Runnable() {
		@Override
		public void run() {
			renderXml();
		}
	};
	private File pendingExport;
	private Bitmap iconBitmap;
	private Runnable iconPicked;

	// project file index (built in the background, used by the explorer filter and the omnibar)
	private ArrayList<File> fileCache;
	private ArrayList<String> fileRel;
	private boolean cacheBuilding;
	private final ArrayList<Runnable> waiters = new ArrayList<Runnable>();

	// home
	private final HashMap<String, Integer> counts = new HashMap<String, Integer>();
	private final HashSet<String> countPending = new HashSet<String>();
	private HomeUi home;

	// workspace views
	private LinearLayout tabsRow, keyRow, editorsBox;
	private HorizontalScrollView tabsScroll, keyScroll;
	private LinearLayout suggestRow;
	private TextView titleView, subView;
	private TextView stPos, stLang, stIndent, stInfo, stWarn;
	private View explorerPanel, scrim, tabCurrent;
	private ListView explorerList;
	private EditText explorerFilter;
	private ExpAdapter expAdapter;
	private final HashSet<String> expanded = new HashSet<String>();
	private ArrayList<Complete.Item> curSug = new ArrayList<Complete.Item>();
	private int curPrefix;
	private int diagCount;
	private final Runnable autosave = new Runnable() {
		@Override
		public void run() {
			if (prefs.autoSave) saveAll(false);
		}
	};

	private static final class Pane {
		CodeEditor ed;
		Doc doc;
		FrameLayout frame;
		View hint;
	}

	interface Cb {
		void run(String s);
	}

	private interface IntCb {
		void run(int i);
	}

	private interface EdCb {
		void run(CodeEditor e);
	}

	private interface Tx {
		String apply(String s);
	}

	VCodeApp(Activity a) {
		act = a;
		prefs = new VPrefs(a);
		th = prefs.vtheme();
		holder = new FrameLayout(a);
		File root = a.getExternalFilesDir(null);
		if (root == null) root = a.getFilesDir();
		base = new File(root, "projects");
		base.mkdirs();
	}

	// ------------------------------------------------------------------ ui kit

	private int dp(int v) {
		return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
	}

	private void toast(String m) {
		Toast.makeText(act, m, Toast.LENGTH_SHORT).show();
	}

	private TextView tv(String t, int sp, int color) {
		TextView v = new TextView(act);
		v.setText(t);
		v.setTextSize(sp);
		v.setTextColor(color);
		return v;
	}

	private GradientDrawable rounded(int color, int radiusDp) {
		GradientDrawable g = new GradientDrawable();
		g.setColor(color);
		g.setCornerRadius(dp(th.r(radiusDp)));
		// Liquid Glass: bright hairline edge on every visible surface (skip tiny bars and invisible masks).
		if (th.glass() && radiusDp >= 8 && (color >>> 24) != 0 && color != 0xFFFFFFFF) g.setStroke(Math.max(1, dp(1) / 2), th.border);
		return g;
	}

	/** Mask for ripples: plain, no stroke. */
	private GradientDrawable maskShape(int radiusDp) {
		GradientDrawable g = new GradientDrawable();
		g.setColor(0xFFFFFFFF);
		g.setCornerRadius(dp(th.r(radiusDp)));
		return g;
	}

	/** Page backdrop: a solid colour, or the soft two-tone gradient the glass themes float their surfaces on. */
	private void paintBackdrop(View v, int solid) {
		if (th.glass()) v.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{th.bgTop, th.bgBottom}));
		else v.setBackgroundColor(solid);
	}

	/** Mini page preview used by the theme picker. */
	private Drawable previewBg(VTheme t) {
		GradientDrawable g = t.glass() ? new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{t.bgTop, t.bgBottom}) : new GradientDrawable();
		if (!t.glass()) g.setColor(t.bg);
		g.setCornerRadius(dp(Math.round(8 * Math.max(1f, t.radius * 0.7f))));
		return g;
	}

	/** Rounded fill (0 = none) with a touch ripple. */
	private Drawable ripple(int fill, int radiusDp) {
		GradientDrawable content = fill == 0 ? null : rounded(fill, radiusDp);
		GradientDrawable mask = maskShape(radiusDp);
		return new RippleDrawable(ColorStateList.valueOf(th.ripple), content, mask);
	}

	private View divider() {
		View v = new View(act);
		v.setBackgroundColor(th.border);
		v.setLayoutParams(new LinearLayout.LayoutParams(-1, 1));
		return v;
	}

	private ImageView iconView(int kind, int sizeDp, int color) {
		ImageView v = new ImageView(act);
		v.setImageDrawable(new Ic(kind, color));
		v.setScaleType(ImageView.ScaleType.FIT_CENTER);
		v.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
		return v;
	}

	private ImageView iconBtn(int kind, View.OnClickListener l) {
		ImageView v = new ImageView(act);
		v.setImageDrawable(new Ic(kind, th.fg));
		v.setScaleType(ImageView.ScaleType.FIT_CENTER);
		v.setPadding(dp(10), dp(10), dp(10), dp(10));
		v.setBackground(ripple(0, 21));
		v.setOnClickListener(l);
		v.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
		return v;
	}

	private TextView textBtn(String t, boolean primary, View.OnClickListener l) {
		TextView b = tv(t, 14, primary ? th.onAccent : th.accent);
		b.setTypeface(Typeface.DEFAULT_BOLD);
		b.setGravity(Gravity.CENTER);
		b.setPadding(dp(14), dp(9), dp(14), dp(9));
		b.setBackground(ripple(primary ? th.accent : 0, 10));
		b.setOnClickListener(l);
		return b;
	}

	private TextView key(String t, View.OnClickListener l) {
		TextView b = tv(t, 15, th.fg);
		b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
		b.setGravity(Gravity.CENTER);
		b.setMinWidth(dp(38));
		b.setPadding(dp(8), dp(8), dp(8), dp(8));
		b.setBackground(ripple(VTheme.blend(th.bar, th.fg, 0.1f), 7));
		b.setOnClickListener(l);
		return b;
	}

	private ImageView iconKey(int kind, View.OnClickListener l) {
		ImageView v = new ImageView(act);
		v.setImageDrawable(new Ic(kind, th.fg));
		v.setScaleType(ImageView.ScaleType.FIT_CENTER);
		v.setPadding(dp(9), dp(9), dp(9), dp(9));
		v.setBackground(ripple(VTheme.blend(th.bar, th.fg, 0.1f), 7));
		v.setOnClickListener(l);
		v.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(38)));
		return v;
	}

	private void styleChip(TextView c, boolean on) {
		c.setTextColor(on ? th.accent : th.muted);
		c.setBackground(rounded(on ? ((th.accent & 0x00FFFFFF) | 0x33000000) : th.surface, 16));
	}

	private TextView chip(String t, boolean on, View.OnClickListener l) {
		TextView c = tv(t, 13, th.fg);
		c.setGravity(Gravity.CENTER);
		c.setPadding(dp(13), dp(7), dp(13), dp(7));
		styleChip(c, on);
		c.setOnClickListener(l);
		return c;
	}

	private TextView sectionLabel(String t) {
		TextView v = tv(t.toUpperCase(Locale.ROOT), 11, th.muted);
		v.setTypeface(Typeface.DEFAULT_BOLD);
		v.setLetterSpacing(0.08f);
		v.setPadding(dp(2), dp(14), 0, dp(6));
		return v;
	}

	private EditText input(String hint) {
		EditText e = new EditText(act);
		e.setHint(hint);
		e.setHintTextColor(th.muted);
		e.setTextColor(th.fg);
		e.setTextSize(15);
		e.setSingleLine(true);
		e.setBackground(rounded(th.bg, 10));
		e.setPadding(dp(12), dp(10), dp(12), dp(10));
		return e;
	}

	private LinearLayout topBar(String title, String sub, View... actions) {
		LinearLayout b = new LinearLayout(act);
		b.setGravity(Gravity.CENTER_VERTICAL);
		b.setBackgroundColor(th.bar);
		b.setPadding(dp(4), dp(th.oneUi() ? 8 : 4), dp(4), dp(th.oneUi() ? 8 : 4));
		LinearLayout col = new LinearLayout(act);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setPadding(dp(th.oneUi() ? 14 : 10), 0, dp(8), 0);
		titleView = tv(title, th.oneUi() ? 20 : 17, th.fg);
		titleView.setTypeface(Typeface.DEFAULT_BOLD);
		titleView.setSingleLine(true);
		titleView.setEllipsize(TextUtils.TruncateAt.END);
		col.addView(titleView);
		subView = tv(sub == null ? "" : sub, 11, th.muted);
		subView.setSingleLine(true);
		subView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
		subView.setVisibility(sub == null || sub.length() == 0 ? View.GONE : View.VISIBLE);
		col.addView(subView);
		b.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
		for (View a : actions) b.addView(a);
		return b;
	}

	private void setPage(View v) {
		holder.removeAllViews();
		paintBackdrop(holder, th.bar);
		holder.addView(v, new FrameLayout.LayoutParams(-1, -1));
	}

	private View pad(View v) {
		FrameLayout f = new FrameLayout(act);
		f.setPadding(dp(18), dp(8), dp(18), 0);
		f.addView(v);
		return f;
	}

	/** Themed alert builder: rounded surface, accent buttons, light/dark base chosen from the palette. */
	private final class TB extends AlertDialog.Builder {
		TB(String title) {
			super(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_Alert : android.R.style.Theme_DeviceDefault_Dialog_Alert);
			setTitle(title);
		}

		@Override
		public AlertDialog show() {
			AlertDialog d = create();
			try {
				d.getWindow().setBackgroundDrawable(rounded(th.glass() ? ((th.bar & 0x00FFFFFF) | 0xEE000000) : th.bar, 16));
			} catch (Throwable ignored) {
			}
			d.show();
			int[] ids = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL};
			for (int id : ids) {
				TextView b = d.getButton(id);
				if (b != null) b.setTextColor(th.accentText);
			}
			return d;
		}
	}

	private AlertDialog.Builder dlg(String title) {
		return new TB(title);
	}

	/** One-line text prompt as a bottom sheet. */
	private void ask(String title, String hint, String initial, final Cb ok) {
		final Sheet sh = new Sheet(act, th).title(title, null);
		final EditText in = sh.field(hint, initial);
		sh.buttons("Cancel", "OK", () -> {
			String t = in.getText().toString().trim();
			if (t.length() == 0) return false;
			ok.run(t);
			return true;
		}).show();
	}

	private void confirm(String title, String action, final Runnable go) {
		new Sheet(act, th).title(title, null).buttons("Cancel", action, action.startsWith("Delete"), () -> {
			go.run();
			return true;
		}).show();
	}

	/** List of actions as a bottom sheet (labels[danger] is drawn red; pass -1 for none). */
	private void menuSheet(String title, String sub, String[] labels, int[] icons, int danger, final IntCb cb) {
		Sheet sh = new Sheet(act, th).title(title, sub);
		for (int i = 0; i < labels.length; i++) {
			final int idx = i;
			if (i == danger) sh.divider();
			sh.action(icons[i], labels[i], null, i == danger, () -> cb.run(idx));
		}
		sh.show();
	}

	private void copyText(String label, String text) {
		ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
		if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
		toast("Copied");
	}

	private static String ago(long t) {
		long s = (System.currentTimeMillis() - t) / 1000;
		if (s < 60) return "just now";
		if (s < 3600) return (s / 60) + " min ago";
		if (s < 86400) return (s / 3600) + " h ago";
		if (s < 7 * 86400) return (s / 86400) + " d ago";
		return new SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new Date(t));
	}

	private static int lineAt(String t, int off) {
		int line = 1;
		int n = Math.min(off, t.length());
		for (int i = 0; i < n; i++) if (t.charAt(i) == '\n') line++;
		return line;
	}

	// ------------------------------------------------------------------ lifecycle

	void start() {
		act.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
		if (Build.VERSION.SDK_INT >= 35 && act.getApplicationInfo().targetSdkVersion >= 35) {
			holder.setOnApplyWindowInsetsListener((v, ins) -> {
				android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
				v.setPadding(i.left, i.top, i.right, i.bottom);
				return ins;
			});
		}
		act.setContentView(holder);
		applyBars();
		String last = prefs.getLast();
		File lf = last.length() > 0 ? new File(base, last) : null;
		if (lf != null && lf.isDirectory() && prefs.restoreSession) openProject(lf);
		else showHome();
	}

	private void applyBars() {
		try {
			act.getWindow().setStatusBarColor(th.glass() ? th.bgTop | 0xFF000000 : th.bar);
			act.getWindow().setNavigationBarColor(th.glass() ? th.bgBottom | 0xFF000000 : th.bar);
			if (Build.VERSION.SDK_INT >= 23) {
				int f = act.getWindow().getDecorView().getSystemUiVisibility();
				if (th.light) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
				else f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
				act.getWindow().getDecorView().setSystemUiVisibility(f);
			}
		} catch (Throwable ignored) {
		}
	}

	void onPause() {
		saveAll(false);
		saveSession();
	}

	void onDestroy() {
		destroyed = true;
		io.shutdownNow();
		if (aiThread != null) aiThread.interrupt();
		if (live != null) live.destroy();
		if (full != null) full.destroy();
	}

	boolean back() {
		if (screen == 0 && home != null && home.back()) return true;
		if (screen == 2) {
			closePreview();
			return true;
		}
		if (screen == 1) {
			if (explorerOpen) {
				toggleExplorer();
				return true;
			}
			closeProject();
			return true;
		}
		return false;
	}

	private void refreshScreen() {
		if (screen == 1) showWorkspace();
		else if (screen == 0) showHome();
	}

	private void setTheme(int i) {
		prefs.theme = i;
		prefs.save();
		th = prefs.vtheme();
		applyBars();
		refreshScreen();
	}

	// ------------------------------------------------------------------ background file index

	private void invalidateCache() {
		fileCache = null;
		fileRel = null;
	}

	private void withFiles(final Runnable r) {
		if (project == null) return;
		if (fileCache != null) {
			r.run();
			return;
		}
		waiters.add(r);
		if (!cacheBuilding) startIndex();
	}

	private void startIndex() {
		cacheBuilding = true;
		final File root = project;
		io.execute(() -> {
			final ArrayList<File> l = new ArrayList<File>();
			Fs.walk(root, l, false, 20000);
			final ArrayList<String> rel = new ArrayList<String>(l.size());
			for (File f : l) rel.add(Fs.rel(root, f));
			main.post(() -> {
				cacheBuilding = false;
				if (destroyed) return;
				if (root != project) {
					if (!waiters.isEmpty()) startIndex();
					return;
				}
				fileCache = l;
				fileRel = rel;
				ArrayList<Runnable> w = new ArrayList<Runnable>(waiters);
				waiters.clear();
				for (Runnable x : w) x.run();
			});
		});
	}

	// ------------------------------------------------------------------ home

	private void showHome() {
		screen = 0;
		countPending.clear();
		home = new HomeUi(act, th, base, new HomeUi.Host() {
			@Override
			public void openProject(File f) {
				VCodeApp.this.openProject(f);
			}

			@Override
			public void projectMenu(File f) {
				VCodeApp.this.projectMenu(f);
			}

			@Override
			public void newProject(int template, boolean locked) {
				newProjectSheet(template, locked);
			}

			@Override
			public void importZip() {
				pickZip();
			}

			@Override
			public void settings() {
				settingsDialog();
			}

			@Override
			public Integer count(File f) {
				Integer c = counts.get(f.getPath());
				if (c == null) requestCount(f);
				return c;
			}

			@Override
			public void info(String title, String message) {
				new Sheet(act, th).title(title, null).message(message).done("OK").show();
			}
		});
		setPage(home.build());
	}

	private void requestCount(final File f) {
		final String key = f.getPath();
		if (!countPending.add(key) || destroyed) return;
		try {
			io.execute(() -> {
				final int n = Fs.count(f);
				main.post(() -> {
					counts.put(key, n);
					if (screen == 0 && home != null) home.countReady(key);
				});
			});
		} catch (Exception ignored) {
		}
	}

	private void projectMenu(final File f) {
		menuSheet(f.getName(), HomeUi.kind(f) + "  ·  " + ago(f.lastModified()), new String[]{"Open", "Export as ZIP", "Rename", "Delete"},
				new int[]{Ic.FOLDER_OPEN, Ic.ZIP, Ic.EDIT, Ic.TRASH}, 3, w -> {
			if (w == 0) openProject(f);
			else if (w == 1) exportZip(f);
			else if (w == 2) ask("Rename project", "name", f.getName(), s -> {
				File t = new File(base, Fs.safeName(s));
				if (t.exists()) toast("Already exists");
				else {
					prefs.forgetProject(f.getName());
					f.renameTo(t);
					showHome();
				}
			});
			else confirm("Delete " + f.getName() + "?", "Delete", () -> {
				prefs.forgetProject(f.getName());
				Fs.delete(f);
				showHome();
			});
		});
	}

	private Bitmap decodeIcon(Uri uri) {
		try {
			BitmapFactory.Options o = new BitmapFactory.Options();
			o.inJustDecodeBounds = true;
			InputStream is = act.getContentResolver().openInputStream(uri);
			BitmapFactory.decodeStream(is, null, o);
			is.close();
			int k = 1;
			while (o.outWidth / k > 1024 || o.outHeight / k > 1024) k *= 2;
			BitmapFactory.Options o2 = new BitmapFactory.Options();
			o2.inSampleSize = k;
			is = act.getContentResolver().openInputStream(uri);
			Bitmap b = BitmapFactory.decodeStream(is, null, o2);
			is.close();
			return b;
		} catch (Exception e) {
			return null;
		}
	}

	private TextView fieldLabel(String t) {
		TextView l = tv(t, 12, th.muted);
		l.setPadding(dp(6), dp(12), 0, dp(4));
		return l;
	}

	/** Tap-to-choose field (like a spinner): opens a sheet with the options, newest first. */
	private View sdkField(final String label, final int lo, final int hi, final int[] cur) {
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		c.addView(fieldLabel(label));
		LinearLayout f = new LinearLayout(act);
		f.setGravity(Gravity.CENTER_VERTICAL);
		f.setPadding(dp(16), dp(14), dp(14), dp(14));
		f.setBackground(rounded(th.surface, 16));
		final TextView val = tv(AndroidProject.sdkName(cur[0]), 16, th.fg);
		f.addView(val, new LinearLayout.LayoutParams(0, -2, 1f));
		f.addView(iconView(Ic.CHEVRON_DOWN, 18, th.muted));
		f.setOnClickListener(v -> {
			Sheet sh = new Sheet(act, th).title(label, null);
			for (int api = hi; api >= lo; api--) {
				final int a = api;
				sh.option(AndroidProject.sdkName(a), a == cur[0], () -> {
					cur[0] = a;
					val.setText(AndroidProject.sdkName(a));
				});
			}
			sh.show();
		});
		c.addView(f);
		return c;
	}

	/** Name + starting point. From the Templates tab the template is fixed (locked) and only the name is asked. */
	private void newProjectSheet(final int pre, final boolean locked) {
		final int ANDROID = 6;
		final int[] sel = {Math.max(0, Math.min(pre, Templates.NAMES.length - 1))};
		iconBitmap = null;
		final Sheet sh = new Sheet(act, th);
		if (locked) sh.title(Templates.NAMES[sel[0]], sel[0] < Templates.DESC.length ? Templates.DESC[sel[0]] : null);
		else sh.title("New project", "Give it a name and pick a starting point");
		final EditText name = sh.field("project-name", "");

		// ---- Android app options (shown only for the Android template)
		final LinearLayout box = new LinearLayout(act);
		box.setOrientation(LinearLayout.VERTICAL);
		box.setVisibility(sel[0] == ANDROID ? View.VISIBLE : View.GONE);

		// icon + roundness
		LinearLayout iconRow = new LinearLayout(act);
		iconRow.setGravity(Gravity.CENTER_VERTICAL);
		final FrameLayout prev = new FrameLayout(act);
		prev.setBackground(rounded(th.surface, 20));
		final ImageView prevImg = new ImageView(act);
		prevImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
		prev.addView(prevImg, new FrameLayout.LayoutParams(-1, -1));
		iconRow.addView(prev, new LinearLayout.LayoutParams(dp(84), dp(84)));
		LinearLayout rc = new LinearLayout(act);
		rc.setOrientation(LinearLayout.VERTICAL);
		rc.setPadding(dp(16), 0, 0, 0);
		rc.addView(tv("App icon", 14, th.muted));
		LinearLayout btns = new LinearLayout(act);
		final TextView pick = chip("Choose icon", true, null);
		final TextView clear = chip("Remove", false, null);
		LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
		bl.topMargin = dp(6);
		bl.rightMargin = dp(8);
		btns.addView(pick, bl);
		btns.addView(clear, new LinearLayout.LayoutParams(-2, -2));
		clear.setVisibility(View.GONE);
		LinearLayout.LayoutParams bl2 = new LinearLayout.LayoutParams(-2, -2);
		bl2.topMargin = dp(6);
		btns.setLayoutParams(bl2);
		rc.addView(btns);
		iconRow.addView(rc, new LinearLayout.LayoutParams(0, -2, 1f));
		box.addView(iconRow, lpTop(14));

		final int[] round = {22};
		final TextView roundL = tv("Roundness: 22%", 14, th.fg);
		roundL.setPadding(dp(6), dp(14), 0, 0);
		box.addView(roundL);
		final SeekBar bar = new SeekBar(act);
		bar.setMax(50);
		bar.setProgress(22);
		if (Build.VERSION.SDK_INT >= 21) {
			bar.setProgressTintList(ColorStateList.valueOf(th.accent));
			bar.setThumbTintList(ColorStateList.valueOf(th.accent));
		}
		box.addView(bar);
		final TextView roundHint = tv("Choose an icon first to set the corner radius.", 12, th.muted);
		roundHint.setPadding(dp(6), 0, 0, dp(2));
		box.addView(roundHint);

		final Runnable refreshIcon = () -> {
			boolean has = iconBitmap != null;
			if (has) {
				prevImg.setPadding(0, 0, 0, 0);
				prevImg.setImageBitmap(AndroidProject.renderIcon(iconBitmap, 192, round[0]));
			} else {
				prevImg.setPadding(dp(28), dp(28), dp(28), dp(28));
				prevImg.setImageDrawable(new Ic(Ic.PLUS, th.muted));
			}
			bar.setEnabled(has);
			bar.setAlpha(has ? 1f : 0.4f);
			roundHint.setVisibility(has ? View.GONE : View.VISIBLE);
			clear.setVisibility(has ? View.VISIBLE : View.GONE);
			pick.setText(has ? "Change icon" : "Choose icon");
		};
		bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			public void onProgressChanged(SeekBar sb, int p, boolean u) {
				round[0] = p;
				roundL.setText("Roundness: " + p + "%");
				if (iconBitmap != null) prevImg.setImageBitmap(AndroidProject.renderIcon(iconBitmap, 192, p));
			}

			public void onStartTrackingTouch(SeekBar sb) {
			}

			public void onStopTrackingTouch(SeekBar sb) {
			}
		});
		pick.setOnClickListener(v -> {
			iconPicked = refreshIcon;
			Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
			i.addCategory(Intent.CATEGORY_OPENABLE);
			i.setType("image/*");
			act.startActivityForResult(i, REQ_ICON);
		});
		clear.setOnClickListener(v -> {
			iconBitmap = null;
			refreshIcon.run();
		});
		refreshIcon.run();

		// text fields
		final EditText appName = sh.input("App name (defaults to the project name)", "");
		box.addView(fieldLabel("App name"));
		box.addView(appName);
		final EditText pkg = sh.input("com.example.app", AndroidProject.packageFor(""));
		box.addView(fieldLabel("Package name"));
		box.addView(pkg);
		final boolean[] syncing = {false}, touched = {false};
		pkg.addTextChangedListener(new TextWatcher() {
			public void beforeTextChanged(CharSequence c, int a, int b, int d) {
			}

			public void onTextChanged(CharSequence c, int a, int b, int d) {
				if (!syncing[0]) touched[0] = true;
			}

			public void afterTextChanged(Editable e) {
			}
		});
		name.addTextChangedListener(new TextWatcher() {
			public void beforeTextChanged(CharSequence c, int a, int b, int d) {
			}

			public void onTextChanged(CharSequence c, int a, int b, int d) {
				if (touched[0]) return;
				syncing[0] = true;
				pkg.setText(AndroidProject.packageFor(c.toString().trim()));
				syncing[0] = false;
			}

			public void afterTextChanged(Editable e) {
			}
		});

		LinearLayout vr = new LinearLayout(act);
		LinearLayout v1 = new LinearLayout(act);
		v1.setOrientation(LinearLayout.VERTICAL);
		final EditText vName = sh.input("1.0", "1.0");
		v1.addView(fieldLabel("Version name"));
		v1.addView(vName);
		LinearLayout v2 = new LinearLayout(act);
		v2.setOrientation(LinearLayout.VERTICAL);
		final EditText vCode = sh.input("1", "1");
		vCode.setInputType(InputType.TYPE_CLASS_NUMBER);
		v2.addView(fieldLabel("Version code"));
		v2.addView(vCode);
		vr.addView(v1, new LinearLayout.LayoutParams(0, -2, 1f));
		LinearLayout.LayoutParams v2l = new LinearLayout.LayoutParams(0, -2, 1f);
		v2l.leftMargin = dp(10);
		vr.addView(v2, v2l);
		box.addView(vr);

		final int[] compile = {AndroidProject.TARGET_SDK}, min = {21}, target = {AndroidProject.TARGET_SDK};
		box.addView(sdkField("Compile SDK version", 28, 36, compile));
		box.addView(sdkField("Minimum SDK version", 21, 36, min));
		box.addView(sdkField("Target SDK version", 28, 36, target));
		final EditText appCls = sh.input("Application class name (optional)", "");
		box.addView(fieldLabel("Application class"));
		box.addView(appCls);

		if (!locked) {
			sh.label("Start from");
			HorizontalScrollView hs = new HorizontalScrollView(act);
			hs.setHorizontalScrollBarEnabled(false);
			final TextView desc = tv(sel[0] < Templates.DESC.length ? Templates.DESC[sel[0]] : "", 13, th.muted);
			desc.setPadding(dp(4), dp(10), dp(4), 0);
			hs.addView(segmented(Templates.NAMES, sel[0], i -> {
				sel[0] = i;
				desc.setText(i < Templates.DESC.length ? Templates.DESC[i] : "");
				box.setVisibility(i == ANDROID ? View.VISIBLE : View.GONE);
			}));
			sh.add(hs);
			sh.add(desc);
		}
		sh.add(box);
		sh.onClose(() -> iconPicked = null);

		sh.buttons("Cancel", "Create", () -> {
			String n = Fs.safeName(name.getText().toString());
			if (n.length() == 0) {
				toast("Enter a name");
				return false;
			}
			File dir = new File(base, n);
			if (dir.exists()) {
				toast("Already exists");
				return false;
			}
			int t = sel[0];
			AndroidProject.Options o = null;
			if (t == ANDROID) {
				o = new AndroidProject.Options();
				o.appName = appName.getText().toString().trim();
				o.pkg = pkg.getText().toString().trim();
				if (!AndroidProject.validPackage(o.pkg)) {
					toast("Invalid package name (example: com.example.app)");
					return false;
				}
				o.versionName = vName.getText().toString().trim();
				try {
					o.versionCode = Integer.parseInt(vCode.getText().toString().trim());
				} catch (Exception e) {
					o.versionCode = 0;
				}
				if (o.versionCode < 1) {
					toast("Version code must be a number from 1");
					return false;
				}
				o.compileSdk = compile[0];
				o.minSdk = min[0];
				o.targetSdk = target[0];
				if (o.minSdk > o.targetSdk || o.targetSdk > o.compileSdk) {
					toast("SDK versions must satisfy: minimum <= target <= compile");
					return false;
				}
				o.appClass = appCls.getText().toString().trim();
				if (o.appClass.length() > 0 && !AndroidProject.validClass(o.appClass)) {
					toast("Invalid application class name");
					return false;
				}
				o.icon = iconBitmap;
				o.rounding = round[0];
				AndroidProject.create(dir, o);
			} else {
				Templates.create(t, dir);
			}
			openProject(dir);
			File entry = new File(dir, Templates.entry(t, dir));
			if (entry.exists()) openFile(entry);
			return true;
		}).show();
	}

	private LinearLayout.LayoutParams lpTop(int topDp) {
		LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
		l.topMargin = dp(topDp);
		return l;
	}

	// ------------------------------------------------------------------ zip via Storage Access Framework

	private void exportZip(File dir) {
		pendingExport = dir;
		Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
		i.addCategory(Intent.CATEGORY_OPENABLE);
		boolean poc = AndroidProject.isProject(dir);
		i.setType(poc ? "application/octet-stream" : "application/zip");
		i.putExtra(Intent.EXTRA_TITLE, dir.getName() + (poc ? ".poc" : ".zip"));
		act.startActivityForResult(i, REQ_EXPORT);
	}

	private void pickZip() {
		Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
		i.addCategory(Intent.CATEGORY_OPENABLE);
		i.setType("*/*");
		i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
		act.startActivityForResult(i, REQ_IMPORT);
	}

	boolean onResult(int req, int res, Intent data) {
		if (GitHubBuild.onResult(act, req, res, data)) return true;
		if (req == REQ_ICON) {
			if (res == Activity.RESULT_OK && data != null && data.getData() != null) {
				Bitmap b = decodeIcon(data.getData());
				if (b == null) toast("Could not read that image");
				else {
					iconBitmap = b;
					if (iconPicked != null) iconPicked.run();
				}
			}
			return true;
		}
		if (req != REQ_EXPORT && req != REQ_IMPORT) return false;
		if (res != Activity.RESULT_OK || data == null || data.getData() == null) return true;
		final Uri uri = data.getData();
		try {
			if (req == REQ_EXPORT && pendingExport != null) {
				saveAll(false);
				OutputStream os = act.getContentResolver().openOutputStream(uri);
				Fs.zip(pendingExport, os);
				os.close();
				toast("Exported " + pendingExport.getName() + (AndroidProject.isProject(pendingExport) ? ".poc" : ".zip"));
			} else if (req == REQ_IMPORT) {
				String nm = "imported";
				Cursor c = act.getContentResolver().query(uri, null, null, null, null);
				if (c != null) {
					if (c.moveToFirst()) {
						int ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
						if (ix >= 0) nm = c.getString(ix);
					}
					c.close();
				}
				if (nm.toLowerCase(Locale.ROOT).endsWith(".zip") || nm.toLowerCase(Locale.ROOT).endsWith(".poc")) nm = nm.substring(0, nm.length() - 4);
				nm = Fs.safeName(nm);
				if (nm.length() == 0) nm = "imported";
				File dir = new File(base, nm);
				int k = 2;
				while (dir.exists()) dir = new File(base, nm + "-" + k++);
				InputStream is = act.getContentResolver().openInputStream(uri);
				int n = Fs.unzip(is, dir);
				is.close();
				Fs.flattenSingleRoot(dir);
				String apk = AndroidProject.packageOf(dir);
				toast("Imported " + n + " files" + (apk == null ? "" : " (Android project " + apk + ")"));
				if (screen == 0) showHome();
			}
		} catch (Exception e) {
			toast("ZIP failed: " + e.getMessage());
		}
		return true;
	}

	// ------------------------------------------------------------------ workspace

	private void openProject(File dir) {
		project = dir;
		docs.clear();
		panes[0] = panes[1] = null;
		active = 0;
		split = false;
		livePreview = false;
		xmlSplit = false;
		expanded.clear();
		invalidateCache();
		waiters.clear();
		prefs.setLast(dir.getName());
		agent = null;
		aiLog.clear();
		String key = dir.getName();
		int activeIdx = 0, activeLine = 1;
		if (prefs.restoreSession) {
			ArrayList<String> open = prefs.openFiles(key);
			int want = prefs.activeIndex(key);
			for (String ent : open) {
				String rel = ent;
				int line = 1;
				int at = ent.indexOf("@@");
				if (at > 0) {
					rel = ent.substring(0, at);
					try {
						line = Integer.parseInt(ent.substring(at + 2));
					} catch (NumberFormatException ignored) {
					}
				}
				File f = new File(dir, rel);
				if (!f.isFile() || f.length() > 2L * 1024 * 1024 || Fs.isBinary(f)) continue;
				Doc d = new Doc(f);
				d.text = Fs.read(f);
				int off = 0, ln = 1;
				while (ln < line && off < d.text.length()) {
					int nl = d.text.indexOf('\n', off);
					if (nl < 0) break;
					off = nl + 1;
					ln++;
				}
				d.selS = d.selE = off;
				d.scrollY = Math.max(0, (int) ((ln - 6) * prefs.fontSize * 1.2f * act.getResources().getDisplayMetrics().scaledDensity));
				docs.add(d);
				if (open.indexOf(ent) == want) {
					activeIdx = docs.size() - 1;
					activeLine = ln;
				}
			}
			if (prefs.splitMode(key) == 1 && docs.size() > 1) split = true;
		}
		showWorkspace();
		if (!docs.isEmpty()) {
			showDoc(docs.get(Math.min(activeIdx, docs.size() - 1)));
			final int gl = activeLine;
			main.postDelayed(() -> {
				if (screen == 1 && pane() != null && pane().doc != null && pane().ed.getVisibility() == View.VISIBLE) pane().ed.gotoLine(gl);
			}, 120);
		}
	}

	private void saveSession() {
		if (project == null) return;
		ArrayList<String> ents = new ArrayList<String>();
		Pane ap = pane();
		Doc ad = ap != null ? ap.doc : null;
		int ai = 0;
		for (int i = 0; i < docs.size(); i++) {
			Doc d = docs.get(i);
			int line = -1;
			for (Pane p : panes) if (p != null && p.doc == d) line = p.ed.curLine();
			if (line < 0) line = lineAt(d.text, d.selS);
			ents.add(Fs.rel(project, d.file) + "@@" + line);
			if (d == ad) ai = i;
		}
		prefs.saveSession(project.getName(), ents, ai, split ? 1 : 0);
	}

	private void closeProject() {
		saveAll(false);
		saveSession();
		prefs.setLast("");
		xmlSplit = false;
		project = null;
		invalidateCache();
		waiters.clear();
		if (live != null) {
			live.destroy();
			live = null;
		}
		docs.clear();
		panes[0] = panes[1] = null;
		explorerOpen = false;
		showHome();
	}

	private void showWorkspace() {
		screen = 1;
		for (Pane p : panes) if (p != null && p.doc != null) p.ed.capture(p.doc);
		LinearLayout root = new LinearLayout(act);
		root.setOrientation(LinearLayout.VERTICAL);
		paintBackdrop(root, th.bg);
		final boolean gradle = GitHubBuild.isGradleProject(project);
		ImageView runBtn = gradle ? iconBtn(Ic.TERMINAL, v -> {
			saveAll(false);
			buildSheet();
		}) : iconBtn(Ic.PLAY, v -> runPreview());
		if (gradle) {
			runBtn.setImageDrawable(new Ic(Ic.TERMINAL, GitHubBuild.running() ? th.accent : th.fg));
			runBtn.setContentDescription("Build APK");
		}
		root.addView(topBar(project.getName(), "", iconBtn(Ic.MENU, v -> toggleExplorer()), iconBtn(Ic.SPARK, v -> aiPanel()),
				iconBtn(Ic.COMMAND, v -> omnibar("")), runBtn, iconBtn(Ic.MORE, this::quickMenu)));
		// the menu icon sits first so move the title column after it
		LinearLayout bar0 = (LinearLayout) root.getChildAt(0);
		View titleCol = bar0.getChildAt(0);
		bar0.removeViewAt(0);
		bar0.addView(titleCol, 1);
		titleCol.setOnClickListener(v -> toggleExplorer());
		root.addView(divider());

		tabsScroll = new HorizontalScrollView(act);
		tabsScroll.setBackgroundColor(th.bar);
		tabsScroll.setHorizontalScrollBarEnabled(false);
		tabsRow = new LinearLayout(act);
		tabsScroll.addView(tabsRow);
		root.addView(tabsScroll, new LinearLayout.LayoutParams(-1, -2));

		FrameLayout body = new FrameLayout(act);
		editorsBox = new LinearLayout(act);
		body.addView(editorsBox, new FrameLayout.LayoutParams(-1, -1));
		scrim = new View(act);
		scrim.setBackgroundColor(0x88000000);
		scrim.setVisibility(View.GONE);
		scrim.setOnClickListener(v -> toggleExplorer());
		body.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
		explorerPanel = buildExplorer();
		explorerPanel.setVisibility(explorerOpen ? View.VISIBLE : View.GONE);
		scrim.setVisibility(explorerOpen ? View.VISIBLE : View.GONE);
		body.addView(explorerPanel, new FrameLayout.LayoutParams(Math.min(dp(310), act.getResources().getDisplayMetrics().widthPixels * 85 / 100), -1));
		root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

		// suggestions share one row with the symbol keys (they used to be a second bar that popped in and out
		// and pushed the code up and down)
		suggestRow = new LinearLayout(act);
		suggestRow.setGravity(Gravity.CENTER_VERTICAL);
		suggestRow.setPadding(dp(4), dp(4), 0, dp(4));
		suggestRow.setVisibility(View.GONE);

		keyScroll = new HorizontalScrollView(act);
		keyScroll.setBackgroundColor(th.bar);
		keyScroll.setHorizontalScrollBarEnabled(false);
		keyRow = new LinearLayout(act);
		keyRow.setPadding(dp(4), dp(4), dp(4), dp(4));
		buildKeys();
		LinearLayout barRow = new LinearLayout(act);
		barRow.addView(suggestRow, new LinearLayout.LayoutParams(-2, -2));
		barRow.addView(keyRow, new LinearLayout.LayoutParams(-2, -2));
		keyScroll.addView(barRow);
		updateKeyBar();
		root.addView(keyScroll, new LinearLayout.LayoutParams(-1, -2));

		root.addView(divider());
		root.addView(buildStatusBar());
		setPage(root);
		buildPanes();
		refreshTabs();
		updateStatus();
	}

	private LinearLayout buildStatusBar() {
		LinearLayout sb = new LinearLayout(act);
		sb.setGravity(Gravity.CENTER_VERTICAL);
		sb.setBackgroundColor(th.bar);
		sb.setPadding(dp(4), 0, dp(4), 0);
		stPos = seg("Ln 1, Col 1", v -> {
			Pane p = pane();
			if (p != null && p.doc != null) gotoDialog();
		});
		stLang = seg("", null);
		stIndent = seg("", v -> {
			prefs.tabSize = prefs.tabSize == 2 ? 4 : prefs.tabSize == 4 ? 8 : 2;
			prefs.save();
			updateStatus();
			toast("Indent: " + prefs.tabSize + " spaces");
		});
		stWarn = seg("", v -> diagnosticsDialog());
		Ic wi = new Ic(Ic.WARN, th.warn);
		wi.setBounds(0, 0, dp(13), dp(13));
		stWarn.setCompoundDrawables(wi, null, null, null);
		stWarn.setCompoundDrawablePadding(dp(4));
		stWarn.setTextColor(th.warn);
		stWarn.setVisibility(View.GONE);
		stInfo = tv("", 11, th.muted);
		stInfo.setGravity(Gravity.END);
		stInfo.setSingleLine(true);
		stInfo.setPadding(dp(8), dp(5), dp(8), dp(5));
		sb.addView(stPos);
		sb.addView(stLang);
		sb.addView(stIndent);
		sb.addView(stWarn);
		sb.addView(stInfo, new LinearLayout.LayoutParams(0, -2, 1f));
		return sb;
	}

	private TextView seg(String t, View.OnClickListener l) {
		TextView s = tv(t, 11, th.muted);
		s.setSingleLine(true);
		s.setPadding(dp(8), dp(6), dp(8), dp(6));
		if (l != null) {
			s.setBackground(ripple(0, 6));
			s.setOnClickListener(l);
		}
		return s;
	}

	private void buildPanes() {
		editorsBox.removeAllViews();
		boolean portrait = act.getResources().getDisplayMetrics().heightPixels > act.getResources().getDisplayMetrics().widthPixels;
		editorsBox.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
		int n = (split || livePreview || xmlSplit) ? 2 : 1;
		for (int i = 0; i < n; i++) {
			if (i == 1 && xmlSplit) {
				panes[1] = null;
				xmlHost = new ScrollView(act);
				xmlHost.setFillViewport(true);
				xmlHost.setBackgroundColor(th.bar);
				editorsBox.addView(xmlHost, new LinearLayout.LayoutParams(portrait ? -1 : 0, portrait ? 0 : -1, 1f));
				main.post(xmlRender);
				continue;
			}
			if (i == 1 && livePreview) {
				panes[1] = null;
				if (live == null) live = new PreviewView(act, th);
				if (live.getParent() != null) ((ViewGroup) live.getParent()).removeView(live);
				editorsBox.addView(live, new LinearLayout.LayoutParams(portrait ? -1 : 0, portrait ? 0 : -1, 1f));
				reloadLive();
				continue;
			}
			final int idx = i;
			Pane p = new Pane();
			p.ed = new CodeEditor(act);
			p.ed.apply(prefs);
			p.ed.setListener(listener(p));
			p.ed.setOnFocusChangeListener((v, f) -> {
				if (f) setActive(idx);
			});
			p.frame = new FrameLayout(act);
			p.frame.setBackgroundColor(th.bg);
			p.frame.addView(p.ed, new FrameLayout.LayoutParams(-1, -1));
			p.hint = buildWelcome();
			p.frame.addView(p.hint, new FrameLayout.LayoutParams(-1, -1));
			editorsBox.addView(p.frame, new LinearLayout.LayoutParams(portrait ? -1 : 0, portrait ? 0 : -1, 1f));
			Doc d = panes[i] != null ? panes[i].doc : (i == 0 && !docs.isEmpty() ? docs.get(0) : null);
			if (i == 1 && d == null && docs.size() > 1) d = docs.get(1);
			panes[i] = p;
			bind(p, d);
		}
		if (n == 1) panes[1] = null;
		if (active >= n || panes[active] == null) active = 0;
		markActive();
	}

	/** Empty-editor screen: the few actions that matter, each with its shortcut. */
	private View buildWelcome() {
		ScrollView sv = new ScrollView(act);
		sv.setFillViewport(true);
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		c.setGravity(Gravity.CENTER);
		c.setPadding(dp(24), dp(24), dp(24), dp(24));
		ImageView logo = iconView(Ic.COMMAND, 52, VTheme.blend(th.bg, th.fg, 0.25f));
		c.addView(logo);
		TextView t = tv("Open something to start", 16, th.muted);
		t.setPadding(0, dp(10), 0, dp(14));
		c.addView(t);
		String[][] items = {{"Go to file", "Ctrl+P", "0"}, {"Command palette", "Ctrl+Shift+P", "1"}, {"New file", "", "2"}, {"Find in project", "Ctrl+F", "3"},
				{"File explorer", "Ctrl+B", "4"}, {"AI assistant", "", "5"}};
		for (final String[] it : items) {
			LinearLayout r = new LinearLayout(act);
			r.setGravity(Gravity.CENTER_VERTICAL);
			r.setPadding(dp(14), dp(11), dp(14), dp(11));
			r.setBackground(ripple(th.surface, 10));
			TextView a = tv(it[0], 14, th.fg);
			r.addView(a, new LinearLayout.LayoutParams(0, -2, 1f));
			TextView b = tv(it[1], 11, th.muted);
			b.setTypeface(Typeface.MONOSPACE);
			r.addView(b);
			final int which = Integer.parseInt(it[2]);
			r.setOnClickListener(v -> {
				if (which == 0) omnibar("");
				else if (which == 1) omnibar(">");
				else if (which == 2) createIn(project, false);
				else if (which == 3) searchDialog(false);
				else if (which == 5) aiPanel();
				else toggleExplorer();
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(280), -2);
			lp.bottomMargin = dp(8);
			c.addView(r, lp);
		}
		sv.addView(c, new FrameLayout.LayoutParams(-1, -2));
		return sv;
	}

	private void markActive() {
		for (int i = 0; i < 2; i++) {
			if (panes[i] == null) continue;
			panes[i].frame.setPadding(0, split ? dp(2) : 0, 0, 0);
			panes[i].frame.setBackgroundColor(split && i == active ? th.accent : th.bg);
			panes[i].ed.setBackgroundColor(th.bg);
		}
	}

	private void setActive(int i) {
		if (i == active || panes[i] == null) return;
		active = i;
		markActive();
		refreshTabs();
		updateStatus();
	}

	private Pane pane() {
		return panes[active] != null ? panes[active] : panes[0];
	}

	private void bind(Pane p, Doc d) {
		if (p.doc != null && p.doc != d) p.ed.capture(p.doc);
		p.doc = d;
		if (d == null) {
			p.hint.setVisibility(View.VISIBLE);
			p.ed.setVisibility(View.INVISIBLE);
			return;
		}
		p.hint.setVisibility(View.GONE);
		p.ed.setVisibility(View.VISIBLE);
		p.ed.load(d);
	}

	private CodeEditor.Listener listener(final Pane p) {
		return new CodeEditor.Listener() {
			@Override
			public void onModified() {
				if (p.doc != null && !p.doc.dirty) {
					p.doc.dirty = true;
					refreshTabs();
					updateStatus();
				}
				main.removeCallbacks(autosave);
				main.postDelayed(autosave, 1500);
				scheduleXml();
			}

			@Override
			public void onCaret() {
				if (pane() == p) updateStatus();
			}

			@Override
			public void onSuggest(ArrayList<Complete.Item> items, int prefixLen) {
				if (pane() == p) showSuggestions(items, prefixLen);
			}

			@Override
			public void onDiag(ArrayList<Diag.Issue> issues) {
				if (pane() == p) {
					diagCount = issues.size();
					updateStatus();
				}
			}

			@Override
			public void onAction(String a) {
				if (a.equals("save")) saveAll(true);
				else if (a.equals("quick")) omnibar("");
				else if (a.equals("palette")) omnibar(">");
				else if (a.equals("find")) searchDialog(false);
				else if (a.equals("goto")) gotoDialog();
				else if (a.equals("explorer")) toggleExplorer();
				else if (a.equals("closetab")) closeCurrent();
				else if (a.equals("settings")) settingsDialog();
				else if (a.equals("run")) runPreview();
				else if (a.startsWith("toast:")) toast(a.substring(6));
			}
		};
	}

	private void showSuggestions(ArrayList<Complete.Item> items, final int prefixLen) {
		curSug = items;
		curPrefix = prefixLen;
		suggestRow.removeAllViews();
		if (items.isEmpty()) {
			updateKeyBar();
			return;
		}
		for (final Complete.Item it : items) {
			String icon = it.kind == Complete.SNIPPET ? "▣ " : it.kind == Complete.KEYWORD ? "◆ " : "";
			TextView t = tv(icon + it.label, 14, it.kind == Complete.SNIPPET ? th.accent : th.fg);
			t.setPadding(dp(12), dp(7), dp(12), dp(7));
			t.setBackground(ripple(th.surface, 14));
			t.setOnClickListener(v -> pane().ed.acceptSuggestion(it, curPrefix));
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(5);
			suggestRow.addView(t, lp);
		}
		if (prefs.showKeys) {
			View sep = new View(act);
			sep.setBackgroundColor(th.border);
			LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(1, dp(22));
			sl.leftMargin = dp(2);
			sl.rightMargin = dp(2);
			suggestRow.addView(sep, sl);
		}
		updateKeyBar();
		keyScroll.scrollTo(0, 0);
	}

	/** One bar under the editor: suggestions first (when there are any), then the symbol keys. */
	private void updateKeyBar() {
		if (keyScroll == null || suggestRow == null) return;
		boolean sug = suggestRow.getChildCount() > 0;
		suggestRow.setVisibility(sug ? View.VISIBLE : View.GONE);
		keyRow.setVisibility(prefs.showKeys ? View.VISIBLE : View.GONE);
		keyScroll.setVisibility(prefs.showKeys || sug ? View.VISIBLE : View.GONE);
	}

	private void updateStatus() {
		if (stPos == null) return;
		Pane p = pane();
		if (subView != null) {
			Doc cd = p != null ? p.doc : null;
			subView.setText(cd == null ? "" : Fs.rel(project, cd.file) + (cd.dirty ? "  ●" : ""));
			subView.setVisibility(cd == null ? View.GONE : View.VISIBLE);
		}
		if (p == null || p.doc == null) {
			stPos.setText("");
			stLang.setText("");
			stIndent.setText("");
			stWarn.setVisibility(View.GONE);
			stInfo.setText(project == null ? "" : project.getName());
			return;
		}
		CodeEditor e = p.ed;
		String pos = "Ln " + e.curLine() + ", Col " + e.curCol();
		if (e.cursorCount() > 1) pos += "  (" + e.cursorCount() + " cursors)";
		stPos.setText(pos);
		stLang.setText(e.lang().name);
		stIndent.setText("Spaces: " + prefs.tabSize);
		stWarn.setText(String.valueOf(diagCount));
		stWarn.setVisibility(diagCount > 0 ? View.VISIBLE : View.GONE);
		stInfo.setText(p.doc.dirty ? "● Unsaved" : "Saved");
		stInfo.setTextColor(p.doc.dirty ? th.accent : th.muted);
	}

	// ------------------------------------------------------------------ key row

	private void buildKeys() {
		keyRow.removeAllViews();
		String[] ks = {"{", "}", "[", "]", "(", ")", ";", "<", ">", "\"", "'", "=", "/", ".", ":", ",", "!", "$", "#", "_", "-", "+", "*", "&", "|", "\\", "?", "%", "~", "`", "@", "^"};
		addKey(key("Tab", v -> pane().ed.insert("\t")));
		addKey(iconKey(Ic.UNDO, v -> pane().ed.undo()));
		addKey(iconKey(Ic.REDO, v -> pane().ed.redo()));
		addKey(iconKey(Ic.SAVE, v -> saveAll(true)));
		for (final String k : ks) addKey(key(k, v -> pane().ed.insert(k)));
		addKey(repeatKey("←", -1, 0));
		addKey(repeatKey("→", 1, 0));
		addKey(repeatKey("↑", 0, -1));
		addKey(repeatKey("↓", 0, 1));
	}

	private void addKey(View v) {
		LinearLayout.LayoutParams lp = v.getLayoutParams() instanceof LinearLayout.LayoutParams ? (LinearLayout.LayoutParams) v.getLayoutParams()
				: new LinearLayout.LayoutParams(-2, -2);
		lp.rightMargin = dp(4);
		keyRow.addView(v, lp);
	}

	private TextView repeatKey(String label, final int dx, final int dy) {
		final TextView k = key(label, null);
		final Runnable[] rep = new Runnable[1];
		rep[0] = () -> {
			pane().ed.moveCaret(dx, dy);
			main.postDelayed(rep[0], 60);
		};
		k.setOnTouchListener((v, ev) -> {
			int a = ev.getActionMasked();
			if (a == MotionEvent.ACTION_DOWN) {
				v.setPressed(true);
				pane().ed.moveCaret(dx, dy);
				main.postDelayed(rep[0], 350);
			} else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
				v.setPressed(false);
				main.removeCallbacks(rep[0]);
			}
			return true;
		});
		return k;
	}

	// ------------------------------------------------------------------ tabs / files

	private void refreshTabs() {
		if (tabsRow == null) return;
		scheduleXml();
		tabsRow.removeAllViews();
		tabCurrent = null;
		tabsScroll.setVisibility(docs.isEmpty() ? View.GONE : View.VISIBLE);
		Pane cp = pane();
		for (final Doc d : docs) {
			boolean cur = cp != null && cp.doc == d;
			boolean other = !cur && panes[0] != null && panes[1] != null && (panes[0].doc == d || panes[1].doc == d);
			LinearLayout outer = new LinearLayout(act);
			outer.setOrientation(LinearLayout.VERTICAL);
			outer.setBackgroundColor(cur ? th.bg : th.bar);
			View line = new View(act);
			line.setBackgroundColor(cur ? th.accent : Color.TRANSPARENT);
			outer.addView(line, new LinearLayout.LayoutParams(-1, dp(2)));
			LinearLayout t = new LinearLayout(act);
			t.setGravity(Gravity.CENTER_VERTICAL);
			t.setMinimumWidth(dp(84));
			TextView bd = tv(Fs.badge(d.name()), 10, Fs.kindColor(d.name()));
			bd.setTypeface(Typeface.DEFAULT_BOLD);
			bd.setPadding(dp(10), 0, dp(5), 0);
			t.addView(bd);
			TextView n = tv(d.name(), 13, cur ? th.fg : (other ? th.fg : th.muted));
			n.setSingleLine(true);
			n.setPadding(0, dp(9), dp(4), dp(9));
			t.addView(n);
			FrameLayout xbox = new FrameLayout(act);
			if (d.dirty) {
				TextView dot = tv("●", 12, th.accent);
				dot.setGravity(Gravity.CENTER);
				xbox.addView(dot, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
			} else {
				ImageView x = iconView(Ic.CLOSE, 14, th.muted);
				x.setLayoutParams(new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
				xbox.addView(x);
			}
			xbox.setOnClickListener(v -> closeDoc(d));
			t.addView(xbox, new LinearLayout.LayoutParams(dp(30), dp(30)));
			t.setOnClickListener(v -> showDoc(d));
			t.setOnLongClickListener(v -> {
				tabMenu(d);
				return true;
			});
			outer.addView(t);
			tabsRow.addView(outer);
			if (cur) tabCurrent = outer;
		}
		if (tabCurrent != null) {
			final View tc = tabCurrent;
			tabsScroll.post(() -> {
				int l = tc.getLeft(), r = tc.getRight(), sx = tabsScroll.getScrollX(), w = tabsScroll.getWidth();
				if (l < sx) tabsScroll.smoothScrollTo(l, 0);
				else if (r > sx + w) tabsScroll.smoothScrollTo(r - w, 0);
			});
		}
	}

	private void tabMenu(final Doc d) {
		String[] items = {"Close", "Close others", "Close all", "Copy path", "Reload from disk"};
		menuSheet(d.name(), Fs.rel(project, d.file), items, new int[]{Ic.CLOSE, Ic.CLOSE, Ic.CLOSE, Ic.COPY, Ic.REFRESH}, -1, w -> {
			if (w == 0) closeDoc(d);
			else if (w == 1) closeOthers(d);
			else if (w == 2) closeAll();
			else if (w == 3) copyText("path", Fs.rel(project, d.file));
			else reloadFromDisk(d);
		});
	}

	private void showDoc(Doc d) {
		for (int i = 0; i < 2; i++) {
			if (panes[i] != null && panes[i].doc == d) {
				setActive(i);
				panes[i].ed.requestFocus();
				refreshTabs();
				updateStatus();
				return;
			}
		}
		bind(pane(), d);
		refreshTabs();
		updateStatus();
	}

	private void openFile(File f) {
		if (f.isDirectory()) return;
		for (Doc d : docs) {
			if (d.file.equals(f)) {
				showDoc(d);
				if (explorerOpen) toggleExplorer();
				return;
			}
		}
		if (Fs.isBinary(f)) {
			toast("Binary file — can't edit");
			return;
		}
		if (f.length() > 12L * 1024 * 1024) {
			toast("File too large");
			return;
		}
		Doc d = new Doc(f);
		d.text = Fs.read(f);
		docs.add(d);
		prefs.touchRecent(project.getName(), Fs.rel(project, f));
		bind(pane(), d);
		refreshTabs();
		updateStatus();
		if (explorerOpen) toggleExplorer();
		if (pane().ed.getVisibility() == View.VISIBLE) pane().ed.requestFocus();
	}

	private void closeCurrent() {
		Pane p = pane();
		if (p != null && p.doc != null) closeDoc(p.doc);
	}

	private void closeOthers(Doc keep) {
		for (Doc d : new ArrayList<Doc>(docs)) if (d != keep) closeDoc(d);
		showDoc(keep);
	}

	private void closeAll() {
		for (Doc d : new ArrayList<Doc>(docs)) closeDoc(d);
	}

	private void closeDoc(final Doc d) {
		if (d.dirty) saveDoc(d);
		for (int i = 0; i < 2; i++) {
			if (panes[i] != null && panes[i].doc == d) {
				Doc other = null;
				for (Doc x : docs) if (x != d && (panes[1 - i] == null || panes[1 - i].doc != x)) other = x;
				panes[i].doc = null;
				bind(panes[i], other);
			}
		}
		docs.remove(d);
		refreshTabs();
		updateStatus();
	}

	private void reloadFromDisk(final Doc d) {
		Runnable go = () -> {
			d.text = Fs.read(d.file);
			d.dirty = false;
			d.undo.clear();
			for (Pane p : panes) if (p != null && p.doc == d) p.ed.load(d);
			refreshTabs();
			updateStatus();
		};
		if (d.dirty) confirm("Discard unsaved changes in " + d.name() + "?", "Reload", go);
		else go.run();
	}

	private void saveDoc(Doc d) {
		for (Pane p : panes) if (p != null && p.doc == d) d.text = p.ed.fullText();
		if (Fs.write(d.file, d.text)) d.dirty = false;
		else toast("Save failed: " + d.name());
	}

	private void saveAll(boolean msg) {
		boolean any = false;
		for (Doc d : docs) if (d.dirty) {
			saveDoc(d);
			any = true;
		}
		if (screen == 1) {
			refreshTabs();
			updateStatus();
		}
		if (any) reloadLive();
		if (msg) toast(any ? "Saved" : "Nothing to save");
	}

	private void reloadLive() {
		if (live == null || !livePreview) return;
		File f = previewTarget();
		if (f != null) live.load(f);
	}

	private File previewTarget() {
		Pane p = panes[0] != null ? panes[0] : null;
		Doc d = p != null ? p.doc : null;
		if (d != null && d.name().toLowerCase(Locale.ROOT).endsWith(".html")) return d.file;
		File idx = new File(project, "index.html");
		return idx.exists() ? idx : null;
	}

	// ------------------------------------------------------------------ explorer

	private static final class Row {
		File f;
		int depth;
	}

	private final class ExpAdapter extends BaseAdapter {
		final ArrayList<Row> rows = new ArrayList<Row>();
		boolean flat;

		@Override
		public int getCount() {
			return rows.size();
		}

		@Override
		public Object getItem(int p) {
			return rows.get(p);
		}

		@Override
		public long getItemId(int p) {
			return p;
		}

		@Override
		public View getView(int p, View cv, ViewGroup parent) {
			LinearLayout v;
			if (cv instanceof LinearLayout) v = (LinearLayout) cv;
			else {
				v = new LinearLayout(act);
				v.setGravity(Gravity.CENTER_VERTICAL);
				v.addView(iconView(Ic.CHEVRON_RIGHT, 14, th.muted));
				TextView bd = tv("", 10, th.fg);
				bd.setTypeface(Typeface.DEFAULT_BOLD);
				bd.setGravity(Gravity.CENTER);
				v.addView(bd, new LinearLayout.LayoutParams(dp(24), -2));
				v.addView(iconView(Ic.FOLDER, 17, th.muted));
				TextView nm = tv("", 14, th.fg);
				nm.setSingleLine(true);
				nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
				nm.setPadding(dp(6), 0, dp(8), 0);
				v.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
			}
			Row r = rows.get(p);
			boolean dir = r.f.isDirectory();
			ImageView chev = (ImageView) v.getChildAt(0);
			TextView bd = (TextView) v.getChildAt(1);
			ImageView fold = (ImageView) v.getChildAt(2);
			TextView nm = (TextView) v.getChildAt(3);
			boolean open = expanded.contains(r.f.getPath());
			chev.setVisibility(dir && !flat ? View.VISIBLE : View.INVISIBLE);
			chev.setImageDrawable(new Ic(open ? Ic.CHEVRON_DOWN : Ic.CHEVRON_RIGHT, th.muted));
			bd.setVisibility(dir ? View.GONE : View.VISIBLE);
			fold.setVisibility(dir ? View.VISIBLE : View.GONE);
			if (dir) fold.setImageDrawable(new Ic(open ? Ic.FOLDER_OPEN : Ic.FOLDER, th.accent));
			else {
				bd.setText(Fs.badge(r.f.getName()));
				bd.setTextColor(Fs.kindColor(r.f.getName()));
			}
			nm.setText(flat ? Fs.rel(project, r.f) : r.f.getName());
			nm.setTextColor(dir ? th.fg : VTheme.blend(th.fg, th.bg, 0.12f));
			Pane cp = pane();
			boolean isCur = !dir && cp != null && cp.doc != null && cp.doc.file.equals(r.f);
			v.setBackgroundColor(isCur ? ((th.accent & 0x00FFFFFF) | 0x26000000) : Color.TRANSPARENT);
			v.setPadding(dp(6 + (flat ? 0 : r.depth * 14)), dp(8), dp(4), dp(8));
			return v;
		}
	}

	private View buildExplorer() {
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		paintBackdrop(c, th.bar);
		LinearLayout head = new LinearLayout(act);
		head.setGravity(Gravity.CENTER_VERTICAL);
		TextView t = tv("EXPLORER", 11, th.muted);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setLetterSpacing(0.1f);
		t.setPadding(dp(14), dp(8), dp(8), dp(8));
		head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
		head.addView(iconBtn(Ic.FILE_PLUS, v -> createIn(project, false)));
		head.addView(iconBtn(Ic.FOLDER_PLUS, v -> createIn(project, true)));
		head.addView(iconBtn(Ic.REFRESH, v -> {
			invalidateCache();
			refreshExplorer();
		}));
		c.addView(head);
		explorerFilter = new EditText(act);
		explorerFilter.setHint("Filter files");
		explorerFilter.setHintTextColor(th.muted);
		explorerFilter.setTextColor(th.fg);
		explorerFilter.setTextSize(13);
		explorerFilter.setSingleLine(true);
		explorerFilter.setBackground(rounded(th.bg, 10));
		explorerFilter.setPadding(dp(12), dp(8), dp(12), dp(8));
		explorerFilter.addTextChangedListener(new TextWatcher() {
			public void beforeTextChanged(CharSequence s, int a, int b, int d) {
			}

			public void onTextChanged(CharSequence s, int a, int b, int d) {
				refreshExplorer();
			}

			public void afterTextChanged(Editable e) {
			}
		});
		LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
		flp.setMargins(dp(10), 0, dp(10), dp(6));
		c.addView(explorerFilter, flp);
		explorerList = new ListView(act);
		explorerList.setDivider(null);
		expAdapter = new ExpAdapter();
		explorerList.setAdapter(expAdapter);
		c.addView(explorerList, new LinearLayout.LayoutParams(-1, 0, 1f));
		explorerList.setOnItemClickListener((p, v, pos, id) -> {
			Row r = expAdapter.rows.get(pos);
			if (r.f.isDirectory()) {
				String k = r.f.getPath();
				if (!expanded.remove(k)) expanded.add(k);
				refreshExplorer();
			} else openFile(r.f);
		});
		explorerList.setOnItemLongClickListener((p, v, pos, id) -> {
			fileMenu(expAdapter.rows.get(pos).f);
			return true;
		});
		refreshExplorer();
		return c;
	}

	private void refreshExplorer() {
		if (explorerList == null || expAdapter == null || project == null) return;
		final String q = explorerFilter == null ? "" : explorerFilter.getText().toString().trim();
		if (q.length() > 0) {
			if (fileCache == null) {
				withFiles(() -> refreshExplorer());
				return;
			}
			final int n = fileCache.size();
			final int[] sc = new int[n];
			ArrayList<Integer> idx = new ArrayList<Integer>();
			for (int i = 0; i < n; i++) {
				int s = Fs.fuzzy(q, fileRel.get(i));
				if (s >= 0) {
					sc[i] = s;
					idx.add(i);
				}
			}
			Collections.sort(idx, (a, b) -> sc[b] - sc[a]);
			expAdapter.rows.clear();
			for (int i = 0; i < Math.min(idx.size(), 100); i++) {
				Row r = new Row();
				r.f = fileCache.get(idx.get(i));
				expAdapter.rows.add(r);
			}
			expAdapter.flat = true;
		} else {
			expAdapter.rows.clear();
			addRows(project, 0, expAdapter.rows);
			expAdapter.flat = false;
		}
		expAdapter.notifyDataSetChanged();
	}

	private void addRows(File dir, int depth, ArrayList<Row> out) {
		for (File f : Fs.children(dir)) {
			Row r = new Row();
			r.f = f;
			r.depth = depth;
			out.add(r);
			if (f.isDirectory() && expanded.contains(f.getPath())) addRows(f, depth + 1, out);
		}
	}

	private void toggleExplorer() {
		explorerOpen = !explorerOpen;
		explorerPanel.setVisibility(explorerOpen ? View.VISIBLE : View.GONE);
		scrim.setVisibility(explorerOpen ? View.VISIBLE : View.GONE);
		if (explorerOpen) {
			refreshExplorer();
			withFiles(() -> {
			});
		}
	}

	private void fileMenu(final File f) {
		final File parent = f.isDirectory() ? f : f.getParentFile();
		String[] items = {"New file here", "New folder here", "Rename", "Move to…", "Duplicate", "Copy path", "Delete"};
		menuSheet(f.getName(), Fs.rel(project, f), items, new int[]{Ic.FILE_PLUS, Ic.FOLDER_PLUS, Ic.EDIT, Ic.FOLDER_OPEN, Ic.COPY, Ic.FILE, Ic.TRASH}, 6, w -> {
			switch (w) {
				case 0: createIn(parent, false); break;
				case 1: createIn(parent, true); break;
				case 2: ask("Rename", "name", f.getName(), s -> {
					File t = new File(f.getParentFile(), Fs.safeName(s));
					if (t.exists()) toast("Already exists");
					else if (f.renameTo(t)) fileMoved(f, t);
					else toast("Rename failed");
				}); break;
				case 3: moveDialog(f); break;
				case 4: {
					File t = new File(f.getParentFile(), "copy_" + f.getName());
					int k = 2;
					while (t.exists()) t = new File(f.getParentFile(), "copy" + k++ + "_" + f.getName());
					if (!Fs.copy(f, t)) toast("Copy failed");
					invalidateCache();
					refreshExplorer();
					break;
				}
				case 5: copyText("path", Fs.rel(project, f)); break;
				default: confirm("Delete " + f.getName() + "?", "Delete", () -> {
					fileGone(f);
					Fs.delete(f);
					invalidateCache();
					refreshExplorer();
				});
			}
		});
	}

	private void createIn(final File dir, final boolean folder) {
		ask(folder ? "New folder" : "New file", folder ? "folder" : "file.ext or path/file.ext", "", s -> {
			File t = new File(dir, Fs.safeName(s));
			if (t.exists()) {
				toast("Already exists");
				return;
			}
			if (folder) t.mkdirs();
			else Fs.write(t, "");
			for (File x = t.getParentFile(); x != null && !x.equals(project) && Fs.isInside(project, x); x = x.getParentFile()) expanded.add(x.getPath());
			expanded.add(dir.getPath());
			invalidateCache();
			refreshExplorer();
			if (!folder) openFile(t);
		});
	}

	private void moveDialog(final File f) {
		final ArrayList<File> dirs = new ArrayList<File>();
		dirs.add(project);
		Fs.walk(project, dirs, true, 2000);
		ArrayList<String> names = new ArrayList<String>();
		for (int i = dirs.size() - 1; i >= 0; i--) if (Fs.isInside(f, dirs.get(i)) && f.isDirectory() || dirs.get(i).equals(f.getParentFile())) dirs.remove(i);
		for (File d : dirs) names.add(d.equals(project) ? "/ (project root)" : "/" + Fs.rel(project, d));
		dlg("Move " + f.getName() + " to").setItems(names.toArray(new String[0]), (d, w) -> {
			File t = Fs.move(f, dirs.get(w));
			if (t == null) toast("Move failed");
			else fileMoved(f, t);
		}).show();
	}

	private void fileMoved(File from, File to) {
		for (Doc d : docs) {
			if (d.file.equals(from)) d.file = to;
			else if (Fs.isInside(from, d.file) || d.file.getPath().startsWith(from.getPath() + File.separator)) {
				d.file = new File(to, Fs.rel(from, d.file));
			}
		}
		invalidateCache();
		refreshTabs();
		refreshExplorer();
	}

	private void fileGone(File f) {
		for (int i = docs.size() - 1; i >= 0; i--) {
			Doc d = docs.get(i);
			if (d.file.equals(f) || d.file.getPath().startsWith(f.getPath() + File.separator)) {
				d.dirty = false;
				closeDoc(d);
			}
		}
	}

	// ------------------------------------------------------------------ quick menu & editor actions

	private void quickMenu(View anchor) {
		new Sheet(act, th).title(project == null ? "Project" : project.getName(), "Tools and project actions")
				.tile(Ic.SAVE, "Save all", false, () -> saveAll(true))
				.tile(Ic.SEARCH, "Find", false, () -> searchDialog(false))
				.tile(Ic.WARN, "Problems", false, () -> diagnosticsDialog())
				.tile(Ic.SPLIT, split ? "Close split" : "Split view", split, () -> toggleSplit())
				.tile(Ic.DESKTOP, livePreview ? "Close live" : "Live preview", livePreview, () -> toggleLive())
				.tile(Ic.SPARK, "AI assistant", false, () -> aiPanel())
				.divider()
				.action(Ic.TERMINAL, "Build APK", "On this phone, or in the cloud with GitHub Actions", false, () -> {
					saveAll(false);
					buildSheet();
				})
				.action(Ic.DESKTOP, "Design layout", "Drag-and-drop editor for the open .xml layout", false, () -> openDesigner())
				.action(Ic.BOX, "Add library", "Search Maven Central and add it to build.gradle", false, () -> libraryPicker())
				.action(Ic.ZIP, "Export project", ".poc or ZIP backup", false, () -> exportZip(project))
				.action(Ic.GEAR, "Settings", "Theme, font and editor options", false, () -> settingsDialog())
				.divider()
				.action(Ic.CLOSE, "Close project", "Back to the home screen", true, () -> closeProject())
				.show();
	}

	private void toggleSplit() {
		livePreview = false;
		xmlSplit = false;
		split = !split;
		buildPanes();
		refreshTabs();
		updateStatus();
	}

	private void toggleLive() {
		split = false;
		xmlSplit = false;
		livePreview = !livePreview;
		if (!livePreview && live != null) {
			live.destroy();
			live = null;
		}
		saveAll(false);
		buildPanes();
		refreshTabs();
		updateStatus();
	}

	private void toggleXml() {
		Pane p = pane();
		if (!xmlSplit && (p == null || p.doc == null || !XmlPreview.isXml(p.doc.name()))) {
			toast("Open an .xml layout first");
			return;
		}
		split = false;
		livePreview = false;
		xmlSplit = !xmlSplit;
		if (!xmlSplit) xmlHost = null;
		saveAll(false);
		buildPanes();
		refreshTabs();
		updateStatus();
	}

	private void scheduleXml() {
		if (!xmlSplit) return;
		main.removeCallbacks(xmlRender);
		main.postDelayed(xmlRender, 400);
	}

	/** Re-renders the Android layout shown in the right pane from the left editor's current text. */
	private void renderXml() {
		if (!xmlSplit || xmlHost == null || panes[0] == null) return;
		xmlHost.removeAllViews();
		Doc d = panes[0].doc;
		if (d == null || !XmlPreview.isXml(d.name())) {
			TextView n = tv("Open an .xml layout in the left editor", 13, th.muted);
			n.setPadding(dp(16), dp(16), dp(16), dp(16));
			xmlHost.addView(n);
			return;
		}
		try {
			View v = XmlPreview.render(act, panes[0].ed.fullText(), d.file);
			FrameLayout frame = new FrameLayout(act);
			frame.setBackgroundColor(Color.WHITE);
			frame.addView(v);
			if (designAvailable(panes[0].ed.fullText(), d.file)) {
				TextView db = textBtn("Design", true, vv -> openDesigner());
				FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
				dlp.setMargins(0, dp(6), dp(6), 0);
				frame.addView(db, dlp);
			}
			xmlHost.addView(frame, new FrameLayout.LayoutParams(-1, -1));
		} catch (Throwable ex) {
			String m = ex.getMessage() == null ? ex.toString() : ex.getMessage();
			TextView e = tv("XML error\n" + m, 13, th.error);
			e.setTypeface(Typeface.MONOSPACE);
			e.setPadding(dp(16), dp(16), dp(16), dp(16));
			xmlHost.addView(e);
		}
	}

	private boolean designAvailable(String text, File f) {
		try {
			XmlDoc x = XmlDoc.parse(text);
			return XmlDoc.looksLikeLayout(x.root.tag, f == null ? "" : f.getPath());
		} catch (Throwable t) {
			return false;
		}
	}

	/** Opens the full-screen visual designer for the layout that is open in the editor. */
	private void openDesigner() {
		final Pane p = pane();
		if (p == null || p.doc == null || !XmlPreview.isXml(p.doc.name())) {
			toast("Open an .xml layout file first");
			return;
		}
		final String text = p.ed.fullText();
		if (!designAvailable(text, p.doc.file)) {
			toast("This XML is not a layout, or it has an error");
			return;
		}
		final android.app.Dialog dialog = new android.app.Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
		final XmlDesigner designer = new XmlDesigner(act, th, new XmlDesigner.Host() {
			@Override
			public AlertDialog.Builder dialog(String title) {
				return dlg(title);
			}

			@Override
			public void toast(String m) {
				VCodeApp.this.toast(m);
			}

			@Override
			public void apply(String xml) {
				if (p.ed == null) return;
				android.text.Editable e = p.ed.getText();
				e.replace(0, e.length(), xml);
			}

			@Override
			public File file() {
				return p.doc == null ? null : p.doc.file;
			}

			@Override
			public void close() {
				dialog.dismiss();
			}

			@Override
			public View topBar(String title, String sub, View... actions) {
				TextView keepT = titleView, keepS = subView;
				View bar = VCodeApp.this.topBar(title, sub, actions);
				titleView = keepT;
				subView = keepS;
				return bar;
			}

			@Override
			public View iconBtn(int icon, View.OnClickListener l) {
				return VCodeApp.this.iconBtn(icon, l);
			}

			@Override
			public View divider() {
				return VCodeApp.this.divider();
			}

			@Override
			public void backdrop(View v) {
				paintBackdrop(v, th.bg);
			}

			@Override
			public TextView chip(String text, boolean on, View.OnClickListener l) {
				return VCodeApp.this.chip(text, on, l);
			}

			@Override
			public void styleChip(TextView c, boolean on) {
				VCodeApp.this.styleChip(c, on);
			}
		});
		dialog.setContentView(designer);
		dialog.setOnDismissListener(d -> {
			saveAll(false);
			scheduleXml();
		});
		if (dialog.getWindow() != null) {
			dialog.getWindow().setLayout(-1, -1);
			dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
		}
		dialog.show();
		designer.load(text);
	}

	/** Runs an action on the active editor, or says why it can't. */
	private void ed(EdCb cb) {
		Pane p = pane();
		if (p == null || p.doc == null || p.ed.getVisibility() != View.VISIBLE) {
			toast("Open a file first");
			return;
		}
		cb.run(p.ed);
	}

	private void gotoDialog() {
		final Pane p = pane();
		if (p == null || p.doc == null) {
			toast("Open a file first");
			return;
		}
		final CodeEditor e = p.ed;
		ask("Go to line (1–" + e.totalLines() + ")", "line", "", s -> {
			try {
				e.gotoLine(Integer.parseInt(s.trim()));
			} catch (NumberFormatException ex) {
				toast("Not a number");
			}
		});
	}

	private void diagnosticsDialog() {
		final Pane p = pane();
		if (p == null || p.doc == null) return;
		final ArrayList<Diag.Issue> is = p.ed.issues();
		if (is.isEmpty()) {
			toast("No problems found");
			return;
		}
		String[] items = new String[is.size()];
		for (int i = 0; i < items.length; i++) items[i] = "Line " + (is.get(i).line + 1) + ":" + (is.get(i).col + 1) + "  " + is.get(i).msg;
		dlg("Problems (" + is.size() + ")").setItems(items, (d, w) -> p.ed.jumpTo(is.get(w).line, is.get(w).col, 1)).show();
	}

	/** Replaces the whole document as a single undoable edit. */
	private void replaceDoc(String nt, String okMsg) {
		Pane p = pane();
		if (p == null || p.doc == null) return;
		CodeEditor e = p.ed;
		e.unfoldAll();
		Editable t = e.getText();
		String old = t.toString();
		if (old.equals(nt)) {
			toast("Nothing to change");
			return;
		}
		int s = Math.min(e.getSelectionStart(), nt.length());
		t.replace(0, t.length(), nt);
		e.setSelection(Math.max(0, Math.min(s, e.getText().length())));
		toast(okMsg);
	}

	/** Applies a transform to the selection, or to the whole document when nothing is selected. */
	private void transform(Tx f, String okMsg) {
		Pane p = pane();
		if (p == null || p.doc == null) {
			toast("Open a file first");
			return;
		}
		CodeEditor e = p.ed;
		int a = Math.min(e.getSelectionStart(), e.getSelectionEnd()), b = Math.max(e.getSelectionStart(), e.getSelectionEnd());
		if (a == b) {
			e.unfoldAll();
			replaceDoc(f.apply(e.getText().toString()), okMsg);
			return;
		}
		String s = e.getText().subSequence(a, b).toString();
		String r = f.apply(s);
		if (r.equals(s)) {
			toast("Nothing to change");
			return;
		}
		e.getText().replace(a, b, r);
		e.setSelection(a, a + r.length());
		toast(okMsg);
	}

	private static String sortLines(String s) {
		boolean nl = s.endsWith("\n");
		String[] ls = (nl ? s.substring(0, s.length() - 1) : s).split("\n", -1);
		Arrays.sort(ls, String.CASE_INSENSITIVE_ORDER);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < ls.length; i++) {
			if (i > 0) sb.append('\n');
			sb.append(ls[i]);
		}
		return sb.append(nl ? "\n" : "").toString();
	}

	private static String trimTrailing(String s) {
		String[] ls = s.split("\n", -1);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < ls.length; i++) {
			if (i > 0) sb.append('\n');
			String l = ls[i];
			int e = l.length();
			while (e > 0 && (l.charAt(e - 1) == ' ' || l.charAt(e - 1) == '\t' || l.charAt(e - 1) == '\r')) e--;
			sb.append(l, 0, e);
		}
		return sb.toString();
	}

	/** Re-indents JSON text without touching any value (no parse/serialize round trip). Returns null when brackets don't balance. */
	private static String prettyJson(String s, String unit) {
		StringBuilder o = new StringBuilder(s.length() + s.length() / 3);
		int depth = 0;
		boolean str = false, esc = false;
		int n = s.length();
		for (int i = 0; i < n; i++) {
			char c = s.charAt(i);
			if (str) {
				o.append(c);
				if (esc) esc = false;
				else if (c == '\\') esc = true;
				else if (c == '"') str = false;
				continue;
			}
			if (c == '"') {
				str = true;
				o.append(c);
			} else if (c == '{' || c == '[') {
				int j = i + 1;
				while (j < n && Character.isWhitespace(s.charAt(j))) j++;
				char close = c == '{' ? '}' : ']';
				o.append(c);
				if (j < n && s.charAt(j) == close) {
					o.append(close);
					i = j;
				} else {
					depth++;
					nl(o, depth, unit);
				}
			} else if (c == '}' || c == ']') {
				depth--;
				if (depth < 0) return null;
				nl(o, depth, unit);
				o.append(c);
			} else if (c == ',') {
				o.append(c);
				nl(o, depth, unit);
			} else if (c == ':') {
				o.append(": ");
			} else if (!Character.isWhitespace(c)) {
				o.append(c);
			}
		}
		if (depth != 0 || str) return null;
		return o.toString();
	}

	private static void nl(StringBuilder o, int depth, String unit) {
		o.append('\n');
		for (int i = 0; i < depth; i++) o.append(unit);
	}

	private void formatJson() {
		Pane p = pane();
		if (p == null || p.doc == null) {
			toast("Open a file first");
			return;
		}
		String unit = prefs.tabSize == 2 ? "  " : prefs.tabSize == 8 ? "        " : "    ";
		p.ed.unfoldAll();
		String out = prettyJson(p.ed.getText().toString(), unit);
		if (out == null) toast("Not valid JSON structure");
		else replaceDoc(out.endsWith("\n") ? out : out + "\n", "Formatted JSON");
	}

	private void applyPrefsToEditors() {
		prefs.save();
		for (Pane p : panes) if (p != null) p.ed.apply(prefs);
		updateStatus();
	}

	// ------------------------------------------------------------------ omnibar / command palette

	private static final class Cmd {
		final String cat, title, keys;
		final Runnable run;

		Cmd(String cat, String title, String keys, Runnable run) {
			this.cat = cat;
			this.title = title;
			this.keys = keys;
			this.run = run;
		}
	}

	private static final class OItem {
		int type;
		String title = "", sub = "", right = "";
		File file;
		Cmd cmd;
		Fs.Hit hit;

		static OItem head(String t) {
			OItem i = new OItem();
			i.type = T_HEAD;
			i.title = t;
			return i;
		}

		static OItem info(String t) {
			OItem i = new OItem();
			i.type = T_INFO;
			i.title = t;
			return i;
		}
	}

	private ArrayList<Cmd> buildCommands() {
		ArrayList<Cmd> c = new ArrayList<Cmd>();
		c.add(new Cmd("File", "Save all", "Ctrl+S", () -> saveAll(true)));
		c.add(new Cmd("File", "New file…", "", () -> createIn(project, false)));
		c.add(new Cmd("File", "New folder…", "", () -> createIn(project, true)));
		c.add(new Cmd("File", "Go to file…", "Ctrl+P", () -> omnibar("")));
		c.add(new Cmd("File", "Close tab", "Ctrl+W", () -> closeCurrent()));
		c.add(new Cmd("File", "Close other tabs", "", () -> {
			Pane p = pane();
			if (p != null && p.doc != null) closeOthers(p.doc);
		}));
		c.add(new Cmd("File", "Close all tabs", "", () -> closeAll()));
		c.add(new Cmd("File", "Copy file path", "", () -> {
			Pane p = pane();
			if (p != null && p.doc != null) copyText("path", Fs.rel(project, p.doc.file));
			else toast("Open a file first");
		}));
		c.add(new Cmd("File", "Reload file from disk", "", () -> {
			Pane p = pane();
			if (p != null && p.doc != null) reloadFromDisk(p.doc);
			else toast("Open a file first");
		}));
		c.add(new Cmd("File", "Export project (.poc / ZIP)", "", () -> exportZip(project)));
		c.add(new Cmd("File", "Close project", "", () -> closeProject()));

		c.add(new Cmd("Edit", "Undo", "Ctrl+Z", () -> ed(e -> e.undo())));
		c.add(new Cmd("Edit", "Redo", "Ctrl+Y", () -> ed(e -> e.redo())));
		c.add(new Cmd("Edit", "Toggle comment", "Ctrl+/", () -> ed(e -> e.toggleComment())));
		c.add(new Cmd("Edit", "Duplicate line", "", () -> ed(e -> e.duplicateLine())));
		c.add(new Cmd("Edit", "Delete line", "Ctrl+Shift+K", () -> ed(e -> e.deleteLine())));
		c.add(new Cmd("Edit", "Move line up", "Alt+↑", () -> ed(e -> e.moveLine(-1))));
		c.add(new Cmd("Edit", "Move line down", "Alt+↓", () -> ed(e -> e.moveLine(1))));
		c.add(new Cmd("Edit", "Expand selection", "", () -> ed(e -> e.expandSelection())));
		c.add(new Cmd("Edit", "Select next occurrence", "Ctrl+D", () -> ed(e -> e.selectNextOccurrence())));
		c.add(new Cmd("Edit", "Add cursor below", "", () -> ed(e -> e.addCursor(1))));
		c.add(new Cmd("Edit", "Add cursor above", "", () -> ed(e -> e.addCursor(-1))));
		c.add(new Cmd("Edit", "Clear extra cursors", "", () -> ed(e -> e.clearCursors())));
		c.add(new Cmd("Edit", "Fold all", "", () -> ed(e -> e.foldAll())));
		c.add(new Cmd("Edit", "Unfold all", "", () -> ed(e -> e.unfoldAll())));
		c.add(new Cmd("Edit", "Go to line…", "Ctrl+G", () -> gotoDialog()));
		c.add(new Cmd("Edit", "Insert date and time", "", () -> ed(e -> e.insert(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date())))));

		c.add(new Cmd("Format", "Format JSON", "", () -> formatJson()));
		c.add(new Cmd("Format", "Sort lines (selection or file)", "", () -> transform(s -> sortLines(s), "Sorted lines")));
		c.add(new Cmd("Format", "Trim trailing whitespace", "", () -> transform(s -> trimTrailing(s), "Trimmed whitespace")));
		c.add(new Cmd("Format", "UPPERCASE selection", "", () -> transform(s -> s.toUpperCase(Locale.ROOT), "Uppercased")));
		c.add(new Cmd("Format", "lowercase selection", "", () -> transform(s -> s.toLowerCase(Locale.ROOT), "Lowercased")));

		c.add(new Cmd("Search", "Find & replace in project", "Ctrl+F", () -> searchDialog(false)));
		c.add(new Cmd("Search", "Find in this file", "", () -> searchDialog(true)));
		c.add(new Cmd("Search", "Problems", "", () -> diagnosticsDialog()));

		c.add(new Cmd("View", "Toggle explorer", "Ctrl+B", () -> toggleExplorer()));
		c.add(new Cmd("View", "Toggle split editor", "", () -> toggleSplit()));
		c.add(new Cmd("View", "Toggle live preview", "", () -> toggleLive()));
		c.add(new Cmd("View", "Preview Android XML layout (split)", "Ctrl+Enter", () -> toggleXml()));
		c.add(new Cmd("Build", "Build APK", "", () -> { saveAll(false); buildSheet(); }));
		c.add(new Cmd("View", "Run preview (fullscreen)", "Ctrl+Enter", () -> runPreview()));
		c.add(new Cmd("View", "Toggle word wrap", "", () -> {
			prefs.wrap = !prefs.wrap;
			applyPrefsToEditors();
			toast(prefs.wrap ? "Word wrap on" : "Word wrap off");
		}));
		c.add(new Cmd("View", "Toggle line numbers", "", () -> {
			prefs.lineNumbers = !prefs.lineNumbers;
			applyPrefsToEditors();
		}));
		c.add(new Cmd("View", "Toggle key row", "", () -> {
			prefs.showKeys = !prefs.showKeys;
			prefs.save();
			updateKeyBar();
		}));
		c.add(new Cmd("View", "Increase font size", "", () -> {
			prefs.fontSize = Math.min(24, prefs.fontSize + 1);
			applyPrefsToEditors();
			toast("Font " + prefs.fontSize + "sp");
		}));
		c.add(new Cmd("View", "Decrease font size", "", () -> {
			prefs.fontSize = Math.max(8, prefs.fontSize - 1);
			applyPrefsToEditors();
			toast("Font " + prefs.fontSize + "sp");
		}));
		c.add(new Cmd("View", "Toggle auto-save", "", () -> {
			prefs.autoSave = !prefs.autoSave;
			prefs.save();
			toast(prefs.autoSave ? "Auto-save on" : "Auto-save off");
		}));
		for (int i = 0; i < VTheme.ALL.length; i++) {
			final int idx = i;
			c.add(new Cmd("Theme", VTheme.ALL[i].name, "", () -> setTheme(idx)));
		}
		c.add(new Cmd("AI", "Open assistant", "", () -> aiPanel()));
		c.add(new Cmd("AI", "Assistant settings (provider, key, model)", "", () -> aiSettings()));
		c.add(new Cmd("AI", "New chat", "", () -> {
			agent = null;
			aiLog.clear();
			toast("New AI chat");
		}));
		c.add(new Cmd("AI", "Undo last AI edit", "", () -> toast(agent().undoLast())));
		c.add(new Cmd("AI", "Toggle auto-accept AI edits", "", () -> {
			aiAuto = !aiAuto;
			toast(aiAuto ? "AI edits apply without asking" : "AI edits need approval");
		}));
		c.add(new Cmd("App", "Settings", "Ctrl+,", () -> settingsDialog()));
		return c;
	}

	private void omnibar(String initial) {
		if (project == null || screen != 1) return;
		new Omni(initial);
	}

	/** One box for everything: files, > commands, : line, ? text search. */
	private final class Omni {
		Dialog d;
		EditText in;
		ListView lv;
		BaseAdapter ad;
		final ArrayList<OItem> items = new ArrayList<OItem>();
		final ArrayList<Cmd> cmds = buildCommands();
		int gen;
		Runnable pendingRun;
		boolean waitingIndex;

		Omni(String initial) {
			d = new Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
			LinearLayout c = new LinearLayout(act);
			c.setOrientation(LinearLayout.VERTICAL);
			c.setBackground(rounded(th.bar, 16));

			LinearLayout top = new LinearLayout(act);
			top.setGravity(Gravity.CENTER_VERTICAL);
			top.setPadding(dp(14), dp(6), dp(6), dp(2));
			top.addView(iconView(Ic.SEARCH, 20, th.muted));
			in = new EditText(act);
			in.setHint("Go to file…   > commands   : line   ? text");
			in.setHintTextColor(th.muted);
			in.setTextColor(th.fg);
			in.setTextSize(16);
			in.setSingleLine(true);
			in.setBackground(null);
			in.setPadding(dp(10), dp(12), dp(6), dp(12));
			in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
			in.setImeOptions(EditorInfo.IME_ACTION_GO);
			top.addView(in, new LinearLayout.LayoutParams(0, -2, 1f));
			top.addView(iconBtn(Ic.CLOSE, v -> d.dismiss()));
			c.addView(top);

			HorizontalScrollView hs = new HorizontalScrollView(act);
			hs.setHorizontalScrollBarEnabled(false);
			LinearLayout chips = new LinearLayout(act);
			chips.setPadding(dp(12), 0, dp(12), dp(8));
			String[][] cs = {{"Files", ""}, {"> Commands", ">"}, {": Line", ":"}, {"? Text", "?"}};
			for (final String[] x : cs) {
				TextView ch = chip(x[0], false, v -> {
					in.setText(x[1]);
					in.setSelection(in.getText().length());
					in.requestFocus();
				});
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
				lp.rightMargin = dp(6);
				chips.addView(ch, lp);
			}
			hs.addView(chips);
			c.addView(hs);
			c.addView(divider());

			lv = new ListView(act);
			lv.setDivider(null);
			ad = new BaseAdapter() {
				@Override
				public int getCount() {
					return items.size();
				}

				@Override
				public Object getItem(int p) {
					return items.get(p);
				}

				@Override
				public long getItemId(int p) {
					return p;
				}

				@Override
				public int getViewTypeCount() {
					return 2;
				}

				@Override
				public int getItemViewType(int p) {
					int t = items.get(p).type;
					return t == T_HEAD || t == T_INFO ? 1 : 0;
				}

				@Override
				public boolean isEnabled(int p) {
					int t = items.get(p).type;
					return t != T_HEAD && t != T_INFO;
				}

				@Override
				public View getView(int p, View cv, ViewGroup parent) {
					return omniRow(items.get(p), cv, p == firstSelectable());
				}
			};
			lv.setAdapter(ad);
			lv.setOnItemClickListener((pp, v, pos, id) -> choose(items.get(pos)));
			c.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));

			in.addTextChangedListener(new TextWatcher() {
				public void beforeTextChanged(CharSequence s, int a, int b, int e) {
				}

				public void onTextChanged(CharSequence s, int a, int b, int e) {
					refresh();
				}

				public void afterTextChanged(Editable e) {
				}
			});
			in.setOnEditorActionListener((v, a, ev) -> {
				int f = firstSelectable();
				if (f >= 0) choose(items.get(f));
				return true;
			});

			d.setContentView(c);
			d.setCanceledOnTouchOutside(true);
			if (d.getWindow() != null) {
				d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
				d.getWindow().setLayout(-1, (int) (act.getResources().getDisplayMetrics().heightPixels * 0.82f));
				d.getWindow().setGravity(Gravity.TOP);
				d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
			}
			in.setText(initial);
			in.setSelection(initial.length());
			refresh();
			d.show();
		}

		int firstSelectable() {
			for (int i = 0; i < items.size(); i++) if (items.get(i).type != T_HEAD && items.get(i).type != T_INFO) return i;
			return -1;
		}

		void choose(final OItem it) {
			d.dismiss();
			if (it.type == T_FILE) openFile(it.file);
			else if (it.type == T_CMD) main.post(it.cmd.run);
			else if (it.type == T_HIT) {
				openFile(it.hit.file);
				final Fs.Hit h = it.hit;
				main.post(() -> {
					if (pane() != null && pane().doc != null) pane().ed.jumpTo(h.line, h.col, h.len);
				});
			}
		}

		void refresh() {
			gen++;
			if (pendingRun != null) {
				main.removeCallbacks(pendingRun);
				pendingRun = null;
			}
			String raw = in.getText().toString();
			items.clear();
			if (raw.startsWith(">") || raw.startsWith("/")) modeCommands(raw.substring(1).trim());
			else if (raw.startsWith(":")) modeLine(raw.substring(1).trim());
			else if (raw.startsWith("?") || raw.startsWith("%")) modeText(raw.substring(1));
			else modeFiles(raw.trim());
			ad.notifyDataSetChanged();
			lv.setSelection(0);
		}

		void addCmd(Cmd c) {
			OItem i = new OItem();
			i.type = T_CMD;
			i.cmd = c;
			i.title = c.title;
			i.sub = c.cat;
			i.right = c.keys;
			items.add(i);
		}

		void addFile(File f, String rel) {
			OItem i = new OItem();
			i.type = T_FILE;
			i.file = f;
			i.title = f.getName();
			int sl = rel.lastIndexOf('/');
			i.sub = sl > 0 ? rel.substring(0, sl) : "";
			items.add(i);
		}

		void modeCommands(String q) {
			if (q.length() == 0) {
				String last = "";
				for (Cmd c : cmds) {
					if (!c.cat.equals(last)) {
						items.add(OItem.head(c.cat));
						last = c.cat;
					}
					addCmd(c);
				}
				return;
			}
			final HashMap<Cmd, Integer> sc = new HashMap<Cmd, Integer>();
			ArrayList<Cmd> hit = new ArrayList<Cmd>();
			for (Cmd c : cmds) {
				int s = Fs.fuzzy(q, c.cat + " " + c.title);
				if (s >= 0) {
					sc.put(c, s);
					hit.add(c);
				}
			}
			Collections.sort(hit, (a, b) -> sc.get(b) - sc.get(a));
			if (hit.isEmpty()) items.add(OItem.info("No matching command"));
			for (Cmd c : hit) addCmd(c);
		}

		void modeLine(String q) {
			Pane p = pane();
			if (p == null || p.doc == null) {
				items.add(OItem.info("Open a file first"));
				return;
			}
			final int max = p.ed.totalLines();
			int n = -1;
			try {
				n = Integer.parseInt(q);
			} catch (NumberFormatException ignored) {
			}
			if (n < 1) {
				items.add(OItem.info("Type a line number (1–" + max + ")"));
				return;
			}
			final int line = Math.min(n, max);
			addCmd(new Cmd("Line", "Go to line " + line, "", () -> {
				Pane pp = pane();
				if (pp != null && pp.doc != null) pp.ed.gotoLine(line);
			}));
		}

		void modeText(final String q) {
			if (q.trim().length() == 0) {
				items.add(OItem.info("Type to search text in every project file"));
				return;
			}
			items.add(OItem.info("Searching…"));
			final int my = gen;
			pendingRun = () -> {
				pendingRun = null;
				saveAll(false);
				final Pattern pat;
				try {
					pat = Fs.pattern(q.trim(), false, false, false);
				} catch (Exception ex) {
					return;
				}
				final File root = project;
				try {
					io.execute(() -> {
						final ArrayList<Fs.Hit> hs = Fs.search(root, pat, 200);
						main.post(() -> {
							if (my != gen || !d.isShowing() || destroyed) return;
							items.clear();
							if (hs.isEmpty()) items.add(OItem.info("No matches"));
							else {
								items.add(OItem.head(hs.size() + (hs.size() >= 200 ? "+" : "") + " matches"));
								for (Fs.Hit h : hs) {
									OItem i = new OItem();
									i.type = T_HIT;
									i.hit = h;
									i.title = h.preview;
									i.sub = Fs.rel(root, h.file) + ":" + (h.line + 1);
									items.add(i);
								}
							}
							ad.notifyDataSetChanged();
						});
					});
				} catch (Exception ignored) {
				}
			};
			main.postDelayed(pendingRun, 250);
		}

		void modeFiles(final String q) {
			if (fileCache == null) {
				items.add(OItem.info("Indexing files…"));
				if (!waitingIndex) {
					waitingIndex = true;
					withFiles(() -> {
						waitingIndex = false;
						if (d.isShowing()) refresh();
					});
				}
				return;
			}
			if (q.length() == 0) {
				ArrayList<String> rc = prefs.recents(project.getName());
				boolean head = false;
				int shown = 0;
				for (String rel : rc) {
					File f = new File(project, rel);
					if (!f.isFile()) continue;
					if (!head) {
						items.add(OItem.head("Recent"));
						head = true;
					}
					addFile(f, rel);
					if (++shown >= 8) break;
				}
				items.add(OItem.head("Suggested commands"));
				int k = 0;
				for (Cmd c : cmds) {
					if (c.title.equals("New file…") || c.title.equals("Find & replace in project") || c.title.equals("Toggle split editor")
							|| c.title.equals("Run preview (fullscreen)") || c.title.equals("Settings") || c.title.equals("Format JSON") || c.title.equals("Build APK on GitHub")) {
						addCmd(c);
					}
				}
				return;
			}
			final int n = fileCache.size();
			final int[] sc = new int[n];
			ArrayList<Integer> idx = new ArrayList<Integer>();
			for (int i = 0; i < n; i++) {
				int s = Fs.fuzzy(q, fileRel.get(i));
				if (s >= 0) {
					sc[i] = s;
					idx.add(i);
				}
			}
			Collections.sort(idx, (a, b) -> sc[b] - sc[a]);
			if (!idx.isEmpty()) items.add(OItem.head("Files"));
			for (int i = 0; i < Math.min(idx.size(), 40); i++) addFile(fileCache.get(idx.get(i)), fileRel.get(idx.get(i)));
			final HashMap<Cmd, Integer> cs = new HashMap<Cmd, Integer>();
			ArrayList<Cmd> hit = new ArrayList<Cmd>();
			for (Cmd c : cmds) {
				int s = Fs.fuzzy(q, c.title);
				if (s >= 0) {
					cs.put(c, s);
					hit.add(c);
				}
			}
			Collections.sort(hit, (a, b) -> cs.get(b) - cs.get(a));
			if (!hit.isEmpty()) items.add(OItem.head("Commands"));
			for (int i = 0; i < Math.min(hit.size(), 5); i++) addCmd(hit.get(i));
			if (items.isEmpty()) items.add(OItem.info("Nothing found"));
		}
	}

	private static final class ORow {
		LinearLayout root;
		TextView badge, title, sub, right;
	}

	private View omniRow(OItem it, View cv, boolean first) {
		if (it.type == T_HEAD || it.type == T_INFO) {
			TextView t = cv instanceof TextView ? (TextView) cv : new TextView(act);
			t.setText(it.type == T_HEAD ? it.title.toUpperCase(Locale.ROOT) : it.title);
			t.setTextSize(it.type == T_HEAD ? 11 : 14);
			t.setTextColor(th.muted);
			t.setTypeface(it.type == T_HEAD ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
			t.setLetterSpacing(it.type == T_HEAD ? 0.08f : 0f);
			t.setPadding(dp(16), dp(it.type == T_HEAD ? 12 : 14), dp(16), dp(it.type == T_HEAD ? 4 : 8));
			return t;
		}
		ORow r;
		if (cv != null && cv.getTag() instanceof ORow) r = (ORow) cv.getTag();
		else {
			r = new ORow();
			r.root = new LinearLayout(act);
			r.root.setGravity(Gravity.CENTER_VERTICAL);
			r.root.setPadding(dp(12), dp(8), dp(12), dp(8));
			r.badge = tv("", 11, th.fg);
			r.badge.setTypeface(Typeface.DEFAULT_BOLD);
			r.badge.setGravity(Gravity.CENTER);
			r.root.addView(r.badge, new LinearLayout.LayoutParams(dp(32), -2));
			LinearLayout mid = new LinearLayout(act);
			mid.setOrientation(LinearLayout.VERTICAL);
			mid.setPadding(dp(6), 0, dp(6), 0);
			r.title = tv("", 14, th.fg);
			r.title.setSingleLine(true);
			r.title.setEllipsize(TextUtils.TruncateAt.END);
			r.sub = tv("", 11, th.muted);
			r.sub.setSingleLine(true);
			r.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
			mid.addView(r.title);
			mid.addView(r.sub);
			r.root.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));
			r.right = tv("", 11, th.muted);
			r.right.setTypeface(Typeface.MONOSPACE);
			r.root.addView(r.right);
			r.root.setTag(r);
		}
		if (it.type == T_FILE) {
			r.badge.setText(Fs.badge(it.title));
			r.badge.setTextColor(Fs.kindColor(it.title));
			r.title.setTypeface(Typeface.DEFAULT);
		} else if (it.type == T_HIT) {
			r.badge.setText(Fs.badge(it.hit.file.getName()));
			r.badge.setTextColor(Fs.kindColor(it.hit.file.getName()));
			r.title.setTypeface(Typeface.MONOSPACE);
		} else {
			r.badge.setText(">");
			r.badge.setTextColor(th.accentText);
			r.title.setTypeface(Typeface.DEFAULT);
		}
		r.title.setText(it.title);
		r.sub.setText(it.sub);
		r.sub.setVisibility(it.sub.length() == 0 ? View.GONE : View.VISIBLE);
		r.right.setText(it.right);
		r.root.setBackgroundColor(first ? ((th.accent & 0x00FFFFFF) | 0x22000000) : Color.TRANSPARENT);
		return r.root;
	}

	// ------------------------------------------------------------------ project search / replace

	private TextView toggle(String label, boolean on) {
		final TextView t = chip(label, on, null);
		t.setOnClickListener(v -> {
			t.setSelected(!t.isSelected());
			styleChip(t, t.isSelected());
			Object o = t.getTag();
			if (o instanceof Runnable) ((Runnable) o).run();
		});
		t.setSelected(on);
		return t;
	}

	private void searchDialog(boolean thisFile) {
		if (project == null) return;
		final Dialog d = new Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		paintBackdrop(c, th.bar);
		LinearLayout top = new LinearLayout(act);
		top.setGravity(Gravity.CENTER_VERTICAL);
		top.setPadding(dp(14), dp(4), dp(4), dp(4));
		TextView ttl = tv("Find & replace", 17, th.fg);
		ttl.setTypeface(Typeface.DEFAULT_BOLD);
		top.addView(ttl, new LinearLayout.LayoutParams(0, -2, 1f));
		top.addView(iconBtn(Ic.CLOSE, v -> d.dismiss()));
		c.addView(top);
		LinearLayout form = new LinearLayout(act);
		form.setOrientation(LinearLayout.VERTICAL);
		form.setPadding(dp(12), 0, dp(12), dp(6));
		final EditText find = input("Find");
		final EditText repl = input("Replace with");
		find.setTypeface(Typeface.MONOSPACE);
		repl.setTypeface(Typeface.MONOSPACE);
		Pane cp = pane();
		String sel = cp != null && cp.doc != null ? cp.ed.selectedText() : "";
		if (sel.length() > 0 && sel.indexOf('\n') < 0) find.setText(sel);
		LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, -2);
		fl.bottomMargin = dp(8);
		form.addView(find, fl);
		form.addView(repl, fl);
		LinearLayout opts = new LinearLayout(act);
		final TextView rx = toggle(".*", false), cs = toggle("Aa", false), wd = toggle("Word", false), cur = toggle("This file", thisFile);
		for (TextView t : new TextView[]{rx, cs, wd, cur}) {
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(6);
			opts.addView(t, lp);
		}
		HorizontalScrollView hs = new HorizontalScrollView(act);
		hs.setHorizontalScrollBarEnabled(false);
		hs.addView(opts);
		form.addView(hs);
		c.addView(form);

		final TextView info = tv("", 12, th.muted);
		info.setPadding(dp(16), dp(4), dp(16), dp(6));
		final ListView lv = new ListView(act);
		lv.setDivider(null);
		final ArrayList<Fs.Hit> hits = new ArrayList<Fs.Hit>();
		final BaseAdapter ad = new BaseAdapter() {
			@Override
			public int getCount() {
				return hits.size();
			}

			@Override
			public Object getItem(int p) {
				return hits.get(p);
			}

			@Override
			public long getItemId(int p) {
				return p;
			}

			@Override
			public View getView(int p, View cv, ViewGroup parent) {
				OItem it = new OItem();
				it.type = T_HIT;
				it.hit = hits.get(p);
				it.title = it.hit.preview;
				it.sub = Fs.rel(project, it.hit.file) + ":" + (it.hit.line + 1);
				return omniRow(it, cv, false);
			}
		};
		lv.setAdapter(ad);
		final int[] gen = {0};
		final Runnable[] run = new Runnable[1];
		run[0] = () -> {
			final int my = ++gen[0];
			String q = find.getText().toString();
			hits.clear();
			if (q.length() == 0) {
				info.setText("");
				ad.notifyDataSetChanged();
				return;
			}
			final Pattern p;
			try {
				p = Fs.pattern(q, rx.isSelected(), cs.isSelected(), wd.isSelected());
			} catch (Exception ex) {
				info.setText("Invalid pattern: " + ex.getMessage());
				ad.notifyDataSetChanged();
				return;
			}
			saveAll(false);
			Pane ap = pane();
			if (cur.isSelected()) {
				if (ap != null && ap.doc != null) Fs.searchText(ap.doc.file, ap.ed.fullText(), p, hits, 1000);
				info.setText(hits.size() + " matches in this file");
				ad.notifyDataSetChanged();
				return;
			}
			info.setText("Searching…");
			ad.notifyDataSetChanged();
			final File root = project;
			try {
				io.execute(() -> {
					final ArrayList<Fs.Hit> res = Fs.search(root, p, 1000);
					main.post(() -> {
						if (my != gen[0] || destroyed || !d.isShowing()) return;
						hits.clear();
						hits.addAll(res);
						info.setText(hits.size() + (hits.size() >= 1000 ? "+" : "") + " matches in " + Fs.filesWithHits(hits).size() + " files");
						ad.notifyDataSetChanged();
					});
				});
			} catch (Exception ignored) {
			}
		};
		// re-run when an option flips, and as you type (debounced)
		for (TextView t : new TextView[]{rx, cs, wd, cur}) t.setTag(run[0]);
		final Runnable debounced = () -> run[0].run();
		find.addTextChangedListener(new TextWatcher() {
			public void beforeTextChanged(CharSequence s, int a, int b, int e) {
			}

			public void onTextChanged(CharSequence s, int a, int b, int e) {
				main.removeCallbacks(debounced);
				main.postDelayed(debounced, 300);
			}

			public void afterTextChanged(Editable e) {
			}
		});
		LinearLayout btns = new LinearLayout(act);
		btns.setGravity(Gravity.END);
		btns.setPadding(dp(8), 0, dp(8), dp(4));
		btns.addView(textBtn("Replace all", true, v -> {
			if (hits.isEmpty()) {
				toast("Nothing to replace");
				return;
			}
			final Pattern p;
			try {
				p = Fs.pattern(find.getText().toString(), rx.isSelected(), cs.isSelected(), wd.isSelected());
			} catch (Exception ex) {
				toast("Invalid pattern");
				return;
			}
			final ArrayList<File> files = Fs.filesWithHits(hits);
			final String rep = repl.getText().toString();
			final boolean isRx = rx.isSelected();
			confirm("Replace " + hits.size() + " matches in " + files.size() + " files?", "Replace", () -> {
				saveAll(false);
				io.execute(() -> {
					int n = 0;
					for (File f : files) n += Fs.replaceInFile(f, p, rep, isRx);
					final int total = n;
					main.post(() -> {
						if (destroyed) return;
						reloadDocsFromDisk(files);
						toast("Replaced " + total);
						run[0].run();
					});
				});
			});
		}));
		c.addView(btns);
		c.addView(info);
		c.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));
		lv.setOnItemClickListener((p, v, pos, id) -> {
			Fs.Hit h = hits.get(pos);
			d.dismiss();
			openFile(h.file);
			if (pane() != null && pane().doc != null) pane().ed.jumpTo(h.line, h.col, h.len);
		});
		find.setOnEditorActionListener((v, a, e) -> {
			run[0].run();
			return true;
		});
		d.setContentView(c);
		if (d.getWindow() != null) {
			d.getWindow().setLayout(-1, -1);
			d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
		}
		d.show();
		if (find.getText().length() > 0) run[0].run();
	}

	private void reloadDocsFromDisk(ArrayList<File> files) {
		for (Doc d : docs) {
			if (!files.contains(d.file)) continue;
			d.text = Fs.read(d.file);
			d.dirty = false;
			d.undo.clear();
			for (Pane p : panes) if (p != null && p.doc == d) p.ed.load(d);
		}
		refreshTabs();
		updateStatus();
	}

	// ------------------------------------------------------------------ preview (fullscreen)

	private void runPreview() {
		if (project == null) return;
		Pane xp = pane();
		if (xp != null && xp.doc != null && XmlPreview.isXml(xp.doc.name())) {
			toggleXml();
			return;
		}
		saveAll(false);
		File f = null;
		Pane cp = pane();
		Doc d = cp == null ? null : cp.doc;
		if (d != null && d.name().toLowerCase(Locale.ROOT).endsWith(".html")) f = d.file;
		else if (new File(project, "index.html").exists()) f = new File(project, "index.html");
		if (f == null) {
			toast("No index.html or open .html file to preview");
			return;
		}
		screen = 2;
		final File target = f;
		full = new PreviewView(act, th);
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		final TextView con = chip("Console", false, null), vp = chip("Mobile", false, null);
		con.setOnClickListener(v -> full.toggleConsole());
		vp.setOnClickListener(v -> vp.setText(full.toggleDesktop() ? "Desktop" : "Mobile"));
		LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
		cl.rightMargin = dp(6);
		con.setLayoutParams(cl);
		vp.setLayoutParams(cl);
		c.addView(topBar(f.getName(), "Preview", iconBtn(Ic.REFRESH, v -> full.reload()), vp, con, iconBtn(Ic.CLOSE, v -> closePreview())));
		c.addView(divider());
		full.setOnErrors(() -> {
			con.setText(full.errorCount() > 0 ? "Console · " + full.errorCount() : "Console");
			if (full.errorCount() > 0) con.setTextColor(th.error);
		});
		c.addView(full, new LinearLayout.LayoutParams(-1, 0, 1f));
		setPage(c);
		full.load(target);
	}

	private void closePreview() {
		if (full != null) {
			full.destroy();
			full = null;
		}
		showWorkspace();
	}

	// ------------------------------------------------------------------ settings

	private LinearLayout segmented(final String[] opts, int sel, final IntCb cb) {
		final LinearLayout row = new LinearLayout(act);
		final ArrayList<TextView> chips = new ArrayList<TextView>();
		for (int i = 0; i < opts.length; i++) {
			final int idx = i;
			TextView ch = chip(opts[i], i == sel, v -> {
				for (int k = 0; k < chips.size(); k++) styleChip(chips.get(k), k == idx);
				cb.run(idx);
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(6);
			chips.add(ch);
			row.addView(ch, lp);
		}
		return row;
	}

	private CheckBox sw(String label, boolean on) {
		CheckBox b = new CheckBox(act);
		b.setText(label);
		b.setTextColor(th.fg);
		b.setTextSize(14);
		b.setChecked(on);
		if (Build.VERSION.SDK_INT >= 21) b.setButtonTintList(ColorStateList.valueOf(th.accent));
		b.setPadding(dp(6), dp(4), 0, dp(4));
		return b;
	}

	private void settingsDialog() {
		ScrollView sv = new ScrollView(act);
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		sv.addView(c);

		c.addView(sectionLabel("Theme"));
		final int[] themeSel = {prefs.theme};
		final ArrayList<LinearLayout> cards = new ArrayList<LinearLayout>();
		HorizontalScrollView ths = new HorizontalScrollView(act);
		ths.setHorizontalScrollBarEnabled(false);
		LinearLayout trow = new LinearLayout(act);
		for (int i = 0; i < VTheme.ALL.length; i++) {
			final int idx = i;
			VTheme t = VTheme.ALL[i];
			LinearLayout card = new LinearLayout(act);
			card.setOrientation(LinearLayout.VERTICAL);
			card.setPadding(dp(8), dp(8), dp(8), dp(6));
			LinearLayout prev = new LinearLayout(act);
			prev.setOrientation(LinearLayout.VERTICAL);
			prev.setBackground(previewBg(t));
			prev.setPadding(dp(8), dp(8), dp(8), dp(8));
			int[] cols = {t.syn[Tok.KW], t.syn[Tok.STR], t.syn[Tok.FUNC], t.syn[Tok.COM]};
			int[] ws = {38, 54, 30, 46};
			for (int k = 0; k < cols.length; k++) {
				View bar = new View(act);
				bar.setBackground(rounded(cols[k], 2));
				LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(ws[k]), dp(4));
				bp.bottomMargin = dp(5);
				prev.addView(bar, bp);
			}
			card.addView(prev, new LinearLayout.LayoutParams(dp(88), -2));
			TextView nm = tv(t.name, 11, th.fg);
			nm.setSingleLine(true);
			nm.setGravity(Gravity.CENTER);
			nm.setPadding(0, dp(5), 0, 0);
			card.addView(nm, new LinearLayout.LayoutParams(dp(88), -2));
			card.setOnClickListener(v -> {
				themeSel[0] = idx;
				for (int k = 0; k < cards.size(); k++) cards.get(k).setBackground(rounded(k == idx ? ((th.accent & 0x00FFFFFF) | 0x44000000) : Color.TRANSPARENT, 12));
			});
			cards.add(card);
			trow.addView(card);
		}
		for (int k = 0; k < cards.size(); k++) cards.get(k).setBackground(rounded(k == themeSel[0] ? ((th.accent & 0x00FFFFFF) | 0x44000000) : Color.TRANSPARENT, 12));
		ths.addView(trow);
		c.addView(ths);

		c.addView(sectionLabel("Editor font"));
		final int[] fam = {prefs.fontFamily};
		HorizontalScrollView fh = new HorizontalScrollView(act);
		fh.setHorizontalScrollBarEnabled(false);
		fh.addView(segmented(VPrefs.FONTS, prefs.fontFamily, i -> fam[0] = i));
		c.addView(fh);
		final TextView sizeL = tv("Size: " + prefs.fontSize + "sp", 13, th.muted);
		sizeL.setPadding(0, dp(10), 0, dp(2));
		c.addView(sizeL);
		final SeekBar size = new SeekBar(act);
		size.setMax(16);
		size.setProgress(prefs.fontSize - 8);
		if (Build.VERSION.SDK_INT >= 21) {
			size.setProgressTintList(ColorStateList.valueOf(th.accent));
			size.setThumbTintList(ColorStateList.valueOf(th.accent));
		}
		size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			public void onProgressChanged(SeekBar s, int p, boolean u) {
				sizeL.setText("Size: " + (p + 8) + "sp");
			}

			public void onStartTrackingTouch(SeekBar s) {
			}

			public void onStopTrackingTouch(SeekBar s) {
			}
		});
		c.addView(size);

		c.addView(sectionLabel("Indent size"));
		final int[] tab = {prefs.tabSize == 2 ? 0 : prefs.tabSize == 8 ? 2 : 1};
		c.addView(segmented(new String[]{"2 spaces", "4 spaces", "8 spaces"}, tab[0], i -> tab[0] = i));

		c.addView(sectionLabel("Editor"));
		final CheckBox wrap = sw("Word wrap", prefs.wrap), ln = sw("Line numbers", prefs.lineNumbers), ac = sw("Auto-close brackets & quotes", prefs.autoClose),
				br = sw("Bracket pair colors & matching", prefs.brackets), al = sw("Highlight active line", prefs.activeLine);
		for (CheckBox b : new CheckBox[]{wrap, ln, ac, br, al}) c.addView(b);

		c.addView(sectionLabel("Workspace"));
		final CheckBox as = sw("Auto-save", prefs.autoSave), rs = sw("Reopen last project and tabs", prefs.restoreSession), kr = sw("Show symbol key row", prefs.showKeys);
		for (CheckBox b : new CheckBox[]{as, rs, kr}) c.addView(b);

		sv.removeAllViews();
		new Sheet(act, th).title("Settings", "Theme, editor and workspace").add(c).buttons("Cancel", "Apply", () -> {
			prefs.theme = themeSel[0];
			prefs.fontFamily = fam[0];
			prefs.fontSize = size.getProgress() + 8;
			prefs.tabSize = tab[0] == 0 ? 2 : tab[0] == 2 ? 8 : 4;
			prefs.wrap = wrap.isChecked();
			prefs.lineNumbers = ln.isChecked();
			prefs.autoSave = as.isChecked();
			prefs.autoClose = ac.isChecked();
			prefs.brackets = br.isChecked();
			prefs.activeLine = al.isChecked();
			prefs.restoreSession = rs.isChecked();
			prefs.showKeys = kr.isChecked();
			prefs.save();
			th = prefs.vtheme();
			applyBars();
			refreshScreen();
			return true;
		}).show();
	}

	// ------------------------------------------------------------------ AI assistant

	private <T> T callMain(Callable<T> c) throws Exception {
		if (Looper.myLooper() == Looper.getMainLooper()) return c.call();
		FutureTask<T> f = new FutureTask<T>(c);
		main.post(f);
		return f.get();
	}

	private String aiContext() {
		Pane p = pane();
		if (p == null || p.doc == null) return "No file is open in the editor.";
		String s = "Active file: " + Fs.rel(project, p.doc.file);
		String sel = p.ed.selectedText();
		if (sel.length() > 0) s += "\nSelected text:\n" + (sel.length() > 3000 ? sel.substring(0, 3000) : sel);
		return s;
	}

	private SpannableStringBuilder diffText(String oldT, String newT) {
		SpannableStringBuilder sb = new SpannableStringBuilder();
		addDiff(sb, oldT, "- ", 0xFFE06C75);
		addDiff(sb, newT, "+ ", 0xFF7FC27F);
		return sb;
	}

	private void addDiff(SpannableStringBuilder sb, String t, String pre, int col) {
		if (t == null || t.length() == 0) return;
		String[] ls = t.split("\n", -1);
		int max = 40;
		for (int i = 0; i < Math.min(ls.length, max); i++) {
			int st = sb.length();
			sb.append(pre).append(ls[i]).append('\n');
			sb.setSpan(new ForegroundColorSpan(col), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		}
		if (ls.length > max) sb.append("… " + (ls.length - max) + " more lines\n");
	}

	private Agent agent() {
		if (agent == null) {
			agent = new Agent(prefs, new Agent.Host() {
				public File project() {
					return project;
				}

				public void log(final String role, final String text) {
					main.post(() -> aiAdd(role, text));
				}

				public void status(final String s) {
					main.post(() -> {
						if (aiStatus != null) aiStatus.setText(s);
					});
				}

				public void done() {
					main.post(() -> {
						aiBusy = false;
						aiSendIcon();
					});
				}

				public boolean confirm(final String path, final String oldT, final String newT, final boolean isNew) {
					if (aiAuto) return true;
					final CountDownLatch latch = new CountDownLatch(1);
					final boolean[] ok = {false};
					main.post(() -> {
						ScrollView sv = new ScrollView(act);
						TextView t = tv("", 12, th.fg);
						t.setTypeface(Typeface.MONOSPACE);
						t.setText(diffText(oldT, newT));
						t.setPadding(dp(4), dp(4), dp(4), dp(4));
						sv.addView(t);
						dlg((isNew ? "Create " : "Edit ") + path).setView(pad(sv)).setCancelable(false)
								.setPositiveButton("Apply", (x, w) -> ok[0] = true)
								.setNeutralButton("Apply all", (x, w) -> {
									ok[0] = true;
									aiAuto = true;
								})
								.setNegativeButton("Reject", null)
								.setOnDismissListener(x -> latch.countDown()).show();
					});
					try {
						latch.await();
					} catch (InterruptedException e) {
						return false;
					}
					return ok[0];
				}

				public void edited(final File f) {
					main.post(() -> {
						invalidateCache();
						ArrayList<File> l = new ArrayList<File>();
						l.add(f);
						reloadDocsFromDisk(l);
						refreshExplorer();
					});
				}

				public String context() {
					try {
						return callMain(() -> aiContext());
					} catch (Exception e) {
						return "";
					}
				}
			});
		}
		return agent;
	}

	private void aiSendIcon() {
		if (aiSend != null) aiSend.setImageDrawable(new Ic(aiBusy ? Ic.CLOSE : Ic.PLAY, th.onAccent));
	}

	private View aiBubble(String role, String text) {
		TextView t = tv(text, role.equals("tool") ? 12 : 14, th.fg);
		t.setTextIsSelectable(true);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
		lp.setMargins(0, dp(4), 0, dp(4));
		if (role.equals("user")) {
			t.setBackground(rounded((th.accent & 0x00FFFFFF) | 0x33000000, 14));
			t.setPadding(dp(12), dp(9), dp(12), dp(9));
			lp.gravity = Gravity.END;
			lp.leftMargin = dp(40);
		} else if (role.equals("tool")) {
			t.setText("› " + text);
			t.setTypeface(Typeface.MONOSPACE);
			t.setTextColor(th.muted);
			t.setPadding(dp(8), dp(2), dp(8), dp(2));
		} else if (role.equals("err")) {
			t.setTextColor(th.error);
			t.setBackground(rounded(th.surface, 12));
			t.setPadding(dp(12), dp(9), dp(12), dp(9));
		} else if (role.equals("info")) {
			t.setTextColor(th.muted);
			t.setPadding(dp(8), dp(4), dp(8), dp(4));
		} else {
			t.setBackground(rounded(th.surface, 14));
			t.setPadding(dp(12), dp(9), dp(12), dp(9));
			lp.rightMargin = dp(24);
		}
		t.setLayoutParams(lp);
		return t;
	}

	private void aiAdd(String role, String text) {
		aiLog.add(new String[]{role, text});
		if (aiList == null) return;
		aiList.addView(aiBubble(role, text));
		if (aiScroll != null) aiScroll.post(() -> aiScroll.fullScroll(View.FOCUS_DOWN));
	}

	private void aiSubmit(String text) {
		if (aiBusy) {
			if (agent != null) agent.cancel();
			if (aiStatus != null) aiStatus.setText("Stopping…");
			return;
		}
		if (text.trim().length() == 0) return;
		if (prefs.aiKey.trim().length() == 0 || prefs.aiModel.trim().length() == 0) {
			toast("Set API key and model first");
			aiSettings();
			return;
		}
		saveAll(false);
		aiAdd("user", text.trim());
		aiBusy = true;
		aiSendIcon();
		final Agent a = agent();
		a.cancelled = false;
		final String t = text.trim();
		aiThread = new Thread(() -> a.run(t));
		aiThread.start();
	}

	private void aiPanel() {
		if (project == null) return;
		final Dialog d = new Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
		aiDlg = d;
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		paintBackdrop(c, th.bg);
		TextView keepT = titleView, keepS = subView;
		c.addView(topBar("AI assistant", prefs.aiModel.length() == 0 ? "No model selected — open settings" : prefs.aiModel,
				iconBtn(Ic.PLUS, v -> {
					if (aiBusy) {
						toast("Wait for the current task or stop it");
						return;
					}
					agent = null;
					aiLog.clear();
					if (aiList != null) aiList.removeAllViews();
				}), iconBtn(Ic.GEAR, v -> aiSettings()), iconBtn(Ic.CLOSE, v -> d.dismiss())));
		titleView = keepT;
		subView = keepS;
		c.addView(divider());

		aiScroll = new ScrollView(act);
		aiList = new LinearLayout(act);
		aiList.setOrientation(LinearLayout.VERTICAL);
		aiList.setPadding(dp(12), dp(8), dp(12), dp(8));
		aiScroll.addView(aiList);
		c.addView(aiScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
		if (aiLog.isEmpty()) {
			aiList.addView(aiBubble("info", "Ask me to explain, fix or build something. I can list, read, search and edit files in this project. Every edit asks for your approval first."));
		}
		for (String[] m : aiLog) aiList.addView(aiBubble(m[0], m[1]));

		aiStatus = tv("", 12, th.accent);
		aiStatus.setPadding(dp(16), dp(2), dp(16), dp(2));
		c.addView(aiStatus);

		final EditText in = new EditText(act);
		HorizontalScrollView hs = new HorizontalScrollView(act);
		hs.setHorizontalScrollBarEnabled(false);
		LinearLayout chips = new LinearLayout(act);
		chips.setPadding(dp(10), dp(4), dp(10), dp(4));
		String[][] qs = {{"Explain file", "Explain the active file briefly."}, {"Find bugs", "Review the active file for bugs and fix them."},
				{"Add comments", "Add short helpful comments to the active file."}, {"Fix problems", "Fix the problems/errors in the active file."}};
		for (final String[] q : qs) {
			TextView ch = chip(q[0], false, v -> {
				in.setText(q[1]);
				in.setSelection(in.getText().length());
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(6);
			chips.addView(ch, lp);
		}
		final TextView auto = toggle("Auto-accept edits", aiAuto);
		auto.setOnClickListener(v -> {
			aiAuto = !aiAuto;
			styleChip(auto, aiAuto);
		});
		TextView undo = chip("Undo last edit", false, v -> toast(agent().undoLast()));
		LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(-2, -2);
		l2.rightMargin = dp(6);
		chips.addView(auto, l2);
		chips.addView(undo, l2);
		hs.addView(chips);
		c.addView(hs);

		LinearLayout row = new LinearLayout(act);
		row.setGravity(Gravity.BOTTOM);
		row.setPadding(dp(10), dp(4), dp(10), dp(8));
		in.setHint("Ask the assistant…");
		in.setHintTextColor(th.muted);
		in.setTextColor(th.fg);
		in.setTextSize(15);
		in.setMaxLines(5);
		in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
		in.setBackground(rounded(th.surface, 20));
		in.setPadding(dp(14), dp(10), dp(14), dp(10));
		row.addView(in, new LinearLayout.LayoutParams(0, -2, 1f));
		aiSend = new ImageView(act);
		aiSend.setScaleType(ImageView.ScaleType.FIT_CENTER);
		aiSend.setPadding(dp(11), dp(11), dp(11), dp(11));
		aiSend.setBackground(ripple(th.accent, 22));
		LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(dp(44), dp(44));
		sl.leftMargin = dp(8);
		row.addView(aiSend, sl);
		aiSendIcon();
		aiSend.setOnClickListener(v -> {
			String t = in.getText().toString();
			if (aiBusy || t.trim().length() > 0) {
				in.setText("");
				aiSubmit(t);
			}
		});
		c.addView(row);

		d.setContentView(c);
		d.setOnDismissListener(x -> {
			aiDlg = null;
			aiList = null;
			aiScroll = null;
			aiStatus = null;
			aiSend = null;
		});
		if (d.getWindow() != null) {
			d.getWindow().setLayout(-1, -1);
			d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
		}
		d.show();
		aiScroll.post(() -> aiScroll.fullScroll(View.FOCUS_DOWN));
	}

	private void aiSettings() {
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		final EditText base = input("Base URL");
		base.setText(prefs.aiBase);
		final EditText key = input("API key");
		key.setText(prefs.aiKey);
		key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		final EditText model = input("Model id");
		model.setText(prefs.aiModel);
		final java.util.HashMap<String, String> keys = new java.util.HashMap<String, String>();
		c.addView(sectionLabel("Provider"));
		HorizontalScrollView hs = new HorizontalScrollView(act);
		hs.setHorizontalScrollBarEnabled(false);
		LinearLayout pr = new LinearLayout(act);
		String[][] presets = {{"OpenRouter", "https://openrouter.ai/api/v1"}, {"Gemini", "https://generativelanguage.googleapis.com/v1beta"},
				{"Groq", "https://api.groq.com/openai/v1"}, {"DeepSeek", "https://api.deepseek.com"}};
		for (final String[] ps : presets) {
			TextView ch = chip(ps[0], false, v -> {
				keys.put(VPrefs.hostOf(base.getText().toString()), Agent.cleanKey(key.getText().toString()));
				base.setText(ps[1]);
				String nk = keys.get(VPrefs.hostOf(ps[1]));
				key.setText(nk != null ? nk : prefs.keyFor(ps[1]));
				if (ps[0].equals("Gemini")) model.setText("gemini-flash-latest");
				else if (ps[0].equals("DeepSeek")) model.setText("deepseek-chat");
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(6);
			pr.addView(ch, lp);
		}
		hs.addView(pr);
		c.addView(hs);
		LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, -2);
		fl.topMargin = dp(8);
		c.addView(base, fl);
		c.addView(sectionLabel("API key (stays on this phone)"));
		c.addView(key);
		c.addView(sectionLabel("Model"));
		c.addView(model);
		TextView pick = textBtn("Pick from list (OpenRouter: free + tool-capable only)", false, v -> {
			toast("Loading models…");
			final String b = base.getText().toString().trim(), k = key.getText().toString().trim();
			new Thread(() -> {
				try {
					final ArrayList<String> ids = Agent.listModels(b, k);
					main.post(() -> {
						if (ids.isEmpty()) {
							toast("No models returned");
							return;
						}
						dlg("Pick model (" + ids.size() + ")").setItems(ids.toArray(new String[0]), (x, w) -> model.setText(ids.get(w))).show();
					});
				} catch (final Exception ex) {
					main.post(() -> toast("Failed: " + ex.getMessage()));
				}
			}).start();
		});
		c.addView(pick);
		final TextView verdict = tv("", 11, th.muted);
		verdict.setTypeface(Typeface.MONOSPACE);
		verdict.setTextIsSelectable(true);
		verdict.setPadding(dp(14), dp(4), dp(14), 0);
		TextView test = textBtn("Network check (tests key, DNS and connection)", false, v -> {
			verdict.setTextColor(th.muted);
			verdict.setText("Checking…");
			final String b = base.getText().toString().trim(), k = key.getText().toString(), m = model.getText().toString().trim();
			new Thread(() -> {
				final String res = Agent.diagnose(act, b, k, m);
				main.post(() -> {
					verdict.setTextColor(res.contains("RESULT: ready") ? 0xFF3DDC84 : th.fg);
					verdict.setText(res);
				});
			}).start();
		});
		c.addView(test);
		c.addView(verdict);
		c.addView(sectionLabel("Backup providers"));
		TextView bk = textBtn("Backup providers (" + prefs.aiBackups().size() + "): used automatically when this one fails", false, v -> aiBackups());
		c.addView(bk);
		TextView usage = tv(aiUsageText(), 11, th.muted);
		usage.setPadding(dp(14), dp(2), dp(14), 0);
		c.addView(usage);
		TextView note = tv("If chat fails, tap Network check: it shows whether permission, DNS, the connection or the key is the problem. Pick a model that supports tool calling. Gemini keys: aistudio.google.com/apikey", 12, th.muted);
		note.setPadding(0, dp(10), 0, 0);
		c.addView(note);
		ScrollView sv = new ScrollView(act);
		sv.addView(c);
		dlg("AI settings").setView(pad(sv)).setPositiveButton("Save", (d, w) -> {
			prefs.aiBase = base.getText().toString().trim();
			prefs.aiKey = Agent.cleanKey(key.getText().toString());
			prefs.aiModel = model.getText().toString().trim();
			keys.put(VPrefs.hostOf(prefs.aiBase), prefs.aiKey);
			for (java.util.Map.Entry<String, String> e : keys.entrySet()) prefs.rememberKey(e.getKey(), e.getValue());
			prefs.save();
			toast("Saved");
		}).setNegativeButton("Cancel", null).show();
	}

	/** "Requests today" per provider, so a free limit does not come as a surprise. */
	private String aiUsageText() {
		StringBuilder sb = new StringBuilder("Requests today (UTC):");
		for (AiChain.Profile p : prefs.aiProfiles()) {
			if (p.base.length() == 0) continue;
			sb.append("\n").append(p.label()).append(": ").append(prefs.usedToday(p.base, p.model));
			if (p.isFreeModel()) sb.append(" (free models: about 50 a day)");
		}
		return sb.toString();
	}

	private void aiBackups() {
		final ArrayList<String[]> list = prefs.aiBackups();
		ArrayList<String> items = new ArrayList<String>();
		for (String[] b : list) {
			AiChain.Profile p = new AiChain.Profile(b[0], b[1], b[2]);
			items.add(p.label() + "  (" + prefs.usedToday(p.base, p.model) + " today)");
		}
		if (list.size() < 3) items.add("+ Add a backup provider");
		dlg("Backup providers").setItems(items.toArray(new String[0]), (x, w) -> aiBackupEditor(w < list.size() ? w : -1))
				.setNegativeButton("Close", null).show();
	}

	private void aiBackupEditor(final int index) {
		final ArrayList<String[]> list = prefs.aiBackups();
		String[] cur = index >= 0 && index < list.size() ? list.get(index) : new String[]{"", "", ""};
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		final EditText base = input("Base URL");
		base.setText(cur[0]);
		final EditText key = input("API key");
		key.setText(cur[1]);
		key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		final EditText model = input("Model id");
		model.setText(cur[2]);
		c.addView(sectionLabel("Provider"));
		HorizontalScrollView hs = new HorizontalScrollView(act);
		hs.setHorizontalScrollBarEnabled(false);
		LinearLayout pr = new LinearLayout(act);
		String[][] presets = {{"Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"}, {"Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-flash-latest"},
				{"DeepSeek", "https://api.deepseek.com", "deepseek-chat"}, {"OpenRouter", "https://openrouter.ai/api/v1", ""}};
		for (final String[] ps : presets) {
			TextView ch = chip(ps[0], false, v -> {
				base.setText(ps[1]);
				key.setText(prefs.keyFor(ps[1]));
				model.setText(ps[2]);
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
			lp.rightMargin = dp(6);
			pr.addView(ch, lp);
		}
		hs.addView(pr);
		c.addView(hs);
		LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, -2);
		fl.topMargin = dp(8);
		c.addView(base, fl);
		c.addView(sectionLabel("API key (stays on this phone)"));
		c.addView(key);
		c.addView(sectionLabel("Model"));
		c.addView(model);
		c.addView(textBtn("Pick from list", false, v -> {
			toast("Loading models…");
			final String b = base.getText().toString().trim(), k = key.getText().toString().trim();
			new Thread(() -> {
				try {
					final ArrayList<String> ids = Agent.listModels(b, k);
					main.post(() -> {
						if (ids.isEmpty()) {
							toast("No models returned");
							return;
						}
						dlg("Pick model (" + ids.size() + ")").setItems(ids.toArray(new String[0]), (x, w) -> model.setText(ids.get(w))).show();
					});
				} catch (final Exception ex) {
					main.post(() -> toast("Failed: " + ex.getMessage()));
				}
			}).start();
		}));
		TextView note = tv("The agent switches to a backup when the main provider hits a limit, runs out of quota or goes down. Pick a model that supports tool calling. Free keys: Groq console.groq.com, Gemini aistudio.google.com/apikey.", 12, th.muted);
		note.setPadding(0, dp(10), 0, 0);
		c.addView(note);
		ScrollView sv = new ScrollView(act);
		sv.addView(c);
		AlertDialog.Builder b = dlg(index >= 0 ? "Edit backup" : "Add backup").setView(pad(sv)).setPositiveButton("Save", (d, w) -> {
			String bs = base.getText().toString().trim(), md = model.getText().toString().trim();
			String ky = Agent.cleanKey(key.getText().toString());
			if (bs.length() == 0 || md.length() == 0) {
				toast("Base URL and model are needed");
				return;
			}
			String[] nb = new String[]{bs, ky, md};
			if (index >= 0 && index < list.size()) list.set(index, nb);
			else list.add(nb);
			prefs.setAiBackups(list);
			if (ky.length() > 0) prefs.rememberKey(bs, ky);
			toast("Backup saved");
		}).setNegativeButton("Cancel", null);
		if (index >= 0 && index < list.size()) {
			b.setNeutralButton("Remove", (d, w) -> {
				list.remove(index);
				prefs.setAiBackups(list);
				toast("Removed");
			});
		}
		b.show();
	}

	// ------------------------------------------------------------------ build sheet

	private Dialog buildDlg;
	private LinearLayout buildHeader, buildBody, buildFooter;
	private TextView buildTimer;
	private long buildTimerStart, buildTimerEnd;
	private boolean buildEditToken, buildShowLog, buildLocal;
	private PcProjectType buildProjectType = PcProjectType.AUTO;
	private int buildLastPhase;
	private final Runnable buildRender = new Runnable() {
		@Override
		public void run() {
			renderBuild();
		}
	};
	private final Runnable buildTick = new Runnable() {
		@Override
		public void run() {
			if (buildDlg == null || !buildDlg.isShowing() || buildTimer == null || buildTimerStart == 0) return;
			long end = buildTimerEnd > 0 ? buildTimerEnd : System.currentTimeMillis();
			buildTimer.setText(buildDur(end - buildTimerStart));
			if (buildTimerEnd == 0) main.postDelayed(this, 1000);
		}
	};
	private final Runnable buildListener = new Runnable() {
		@Override
		public void run() {
			buildChanged();
		}
	};

	private static final int BUILD_GREEN = 0xFF3FB950;

	private static String buildDur(long ms) {
		long s = Math.max(0, ms) / 1000;
		return s < 60 ? s + "s" : (s / 60) + "m " + String.format(Locale.US, "%02d", s % 60) + "s";
	}

	/** Called by the build engine on the main thread whenever its state changes. */
	private void buildChanged() {
		GitHubBuild.State s = GitHubBuild.snapshot();
		if (buildDlg != null && buildDlg.isShowing()) {
			main.removeCallbacks(buildRender);
			main.postDelayed(buildRender, 120);
		} else if (s.phase != buildLastPhase && (s.phase == GitHubBuild.DONE || s.phase == GitHubBuild.FAILED)) {
			toast(s.phase == GitHubBuild.DONE ? "APK ready. Open Build to save it." : "Build failed. Open Build to see the errors.");
		}
		buildLastPhase = s.phase;
	}

	private void buildSheet() {
		if (project == null) return;
		if (buildDlg != null && buildDlg.isShowing()) return;
		GitHubBuild.setListener(buildListener);
		final Dialog d = new Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
		buildDlg = d;
		buildShowLog = false;
		buildEditToken = false;
		buildLocal = PcLocalBuild.available(act);

		float r = dp(th.r(24));
		GradientDrawable bg = th.glass() ? new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{th.bgTop, th.bgBottom}) : new GradientDrawable();
		if (!th.glass()) bg.setColor(th.bar);
		bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
		bg.setStroke(Math.max(1, dp(1) / 2), th.border);

		LinearLayout sheet = new LinearLayout(act);
		sheet.setOrientation(LinearLayout.VERTICAL);
		sheet.setBackground(bg);

		View handle = new View(act);
		handle.setBackground(rounded(VTheme.blend(th.bar, th.fg, 0.28f), 3));
		LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(dp(40), dp(4));
		hl.gravity = Gravity.CENTER_HORIZONTAL;
		hl.topMargin = dp(8);
		sheet.addView(handle, hl);

		buildHeader = new LinearLayout(act);
		buildHeader.setOrientation(LinearLayout.VERTICAL);
		sheet.addView(buildHeader);

		ScrollView sv = new ScrollView(act);
		buildBody = new LinearLayout(act);
		buildBody.setOrientation(LinearLayout.VERTICAL);
		buildBody.setPadding(dp(16), dp(6), dp(16), dp(12));
		sv.addView(buildBody);
		sheet.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

		buildFooter = new LinearLayout(act);
		buildFooter.setOrientation(LinearLayout.VERTICAL);
		sheet.addView(buildFooter);

		d.setContentView(sheet);
		d.setOnDismissListener(x -> {
			main.removeCallbacks(buildRender);
			main.removeCallbacks(buildTick);
			buildDlg = null;
			buildTimer = null;
		});
		android.view.Window w = d.getWindow();
		if (w != null) {
			w.setBackgroundDrawable(new ColorDrawable(0));
			w.setGravity(Gravity.BOTTOM);
			w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
			w.getAttributes().windowAnimations = android.R.style.Animation_InputMethod;
		}
		d.show();
		renderBuild();
	}

	private void renderBuild() {
		if (buildDlg == null || !buildDlg.isShowing() || buildBody == null) return;
		final GitHubBuild.State s = GitHubBuild.snapshot();
		buildLastPhase = s.phase;
		android.view.Window w = buildDlg.getWindow();
		if (w != null) {
			int full = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.84f);
			w.setLayout(-1, s.phase == GitHubBuild.IDLE ? -2 : full);
		}
		buildHeader.removeAllViews();
		buildBody.removeAllViews();
		buildFooter.removeAllViews();
		buildTimerStart = s.startMs;
		buildTimerEnd = s.endMs;

		// header: status orb, headline, repository, timer, close
		int tone = s.phase == GitHubBuild.DONE ? BUILD_GREEN : s.phase == GitHubBuild.FAILED ? th.error : th.accent;
		int glyph = s.phase == GitHubBuild.DONE ? Ic.CHECK : s.phase == GitHubBuild.FAILED ? Ic.WARN : Ic.TERMINAL;
		LinearLayout head = new LinearLayout(act);
		head.setGravity(Gravity.CENTER_VERTICAL);
		head.setPadding(dp(16), dp(10), dp(8), dp(10));
		FrameLayout orb = new FrameLayout(act);
		orb.setBackground(rounded((tone & 0x00FFFFFF) | 0x33000000, 20));
		ImageView gi = iconView(glyph, 22, tone);
		FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER);
		orb.addView(gi, gp);
		head.addView(orb, new LinearLayout.LayoutParams(dp(42), dp(42)));
		LinearLayout col = new LinearLayout(act);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setPadding(dp(12), 0, dp(8), 0);
		String title = s.phase == GitHubBuild.IDLE ? "Build APK" : s.headline;
		TextView t1 = tv(title, 17, th.fg);
		t1.setTypeface(Typeface.DEFAULT_BOLD);
		col.addView(t1);
		String sub = s.repo.length() > 0 ? s.repo : project.getName() + (buildLocal ? " · On this phone" : " · GitHub Actions");
		TextView t2 = tv(sub, 12, th.muted);
		t2.setSingleLine(true);
		t2.setEllipsize(TextUtils.TruncateAt.MIDDLE);
		col.addView(t2);
		head.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
		buildTimer = tv(s.startMs == 0 ? "" : buildDur((s.endMs > 0 ? s.endMs : System.currentTimeMillis()) - s.startMs), 13, th.muted);
		buildTimer.setTypeface(Typeface.MONOSPACE);
		head.addView(buildTimer);
		head.addView(iconBtn(Ic.CLOSE, v -> buildDlg.dismiss()));
		buildHeader.addView(head);
		if (s.phase == GitHubBuild.RUNNING) {
			android.widget.ProgressBar pb = new android.widget.ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
			pb.setIndeterminate(true);
			pb.setIndeterminateTintList(ColorStateList.valueOf(th.accent));
			buildHeader.addView(pb, new LinearLayout.LayoutParams(-1, dp(3)));
			main.removeCallbacks(buildTick);
			main.postDelayed(buildTick, 1000);
		} else {
			View line = new View(act);
			line.setBackgroundColor(s.phase == GitHubBuild.IDLE ? th.border : tone);
			buildHeader.addView(line, new LinearLayout.LayoutParams(-1, s.phase == GitHubBuild.IDLE ? 1 : dp(2)));
		}

		if (s.phase == GitHubBuild.IDLE) renderBuildIdle();
		else renderBuildRun(s, tone);
	}

	private View buildProjectTypeCard(final PcProjectType detected, final PcProjectType effective) {
		LinearLayout card = new LinearLayout(act);
		card.setOrientation(LinearLayout.VERTICAL);
		card.setBackground(rounded(th.surface, 16));
		card.setPadding(dp(14), dp(12), dp(14), dp(12));
		LinearLayout row = new LinearLayout(act);
		row.setGravity(Gravity.CENTER_VERTICAL);
		TextView title = tv("Project structure", 15, th.fg);
		title.setTypeface(Typeface.DEFAULT_BOLD);
		row.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
		row.addView(chip(PcProjectDetector.label(effective), true, v -> chooseBuildProjectType()));
		card.addView(row);
		TextView detail = tv("Detected: " + PcProjectDetector.label(detected) + " · Tap to change", 12, th.muted);
		detail.setPadding(0, dp(6), 0, 0);
		card.addView(detail);
		card.setOnClickListener(v -> chooseBuildProjectType());
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.bottomMargin = dp(12);
		card.setLayoutParams(lp);
		return card;
	}

	private void chooseBuildProjectType() {
		final String[] labels = {"Auto Detect", "Android Studio (Gradle)", "AIDE (Gradle)", "AIDE (Legacy)", "Sketchware / SWB"};
		final PcProjectType[] types = {PcProjectType.AUTO, PcProjectType.ANDROID_STUDIO, PcProjectType.AIDE_GRADLE, PcProjectType.AIDE_LEGACY, PcProjectType.SKETCHWARE};
		int checked = 0;
		for (int i = 0; i < types.length; i++) if (types[i] == buildProjectType) checked = i;
		new AlertDialog.Builder(act).setTitle("Select project structure")
			.setSingleChoiceItems(labels, checked, (dialog, which) -> {
				buildProjectType = types[which];
				dialog.dismiss();
				renderBuild();
			}).setNegativeButton("Cancel", null).show();
	}

	private void renderBuildIdle() {
		PcProjectType detected = PcProjectDetector.detect(project);
		PcProjectType effective = buildProjectType == PcProjectType.AUTO ? detected : buildProjectType;
		buildBody.addView(buildProjectTypeCard(detected, effective));
		if (!PcProjectDetector.usesCurrentGradleEngine(effective)) {
			buildBody.addView(sectionLabel("Build adapter status"));
			buildBody.addView(messageCard(PcProjectDetector.limitation(effective), th.error));
			return;
		}
		if (!GitHubBuild.isGradleProject(project)) {
			buildBody.addView(messageCard("A Gradle project was selected, but this folder does not contain a supported Gradle build file.", th.error));
			return;
		}
		LinearLayout modes = new LinearLayout(act);
		modes.setOrientation(LinearLayout.HORIZONTAL);
		LinearLayout.LayoutParams mp1 = new LinearLayout.LayoutParams(-2, -2);
		mp1.setMargins(0, 0, dp(8), dp(10));
		LinearLayout.LayoutParams mp2 = new LinearLayout.LayoutParams(-2, -2);
		mp2.setMargins(0, 0, dp(8), dp(10));
		modes.addView(chip("On this phone", buildLocal, v -> {
			buildLocal = true;
			renderBuild();
		}), mp1);
		modes.addView(chip("GitHub", !buildLocal, v -> {
			buildLocal = false;
			renderBuild();
		}), mp2);
		buildBody.addView(modes);
		if (buildLocal) {
			renderBuildLocalIdle();
			return;
		}

		LinearLayout card = new LinearLayout(act);
		card.setOrientation(LinearLayout.VERTICAL);
		card.setBackground(rounded(th.surface, 16));
		card.setPadding(dp(14), dp(12), dp(14), dp(12));
		TextView a = tv("Build a debug APK on GitHub", 15, th.fg);
		a.setTypeface(Typeface.DEFAULT_BOLD);
		card.addView(a);
		TextView b = tv("Your project is uploaded to a private repository and built with Gradle. Nothing is installed on your phone. A build usually takes 2 to 4 minutes.", 13, th.muted);
		b.setPadding(0, dp(4), 0, 0);
		card.addView(b);
		buildBody.addView(card);

		buildBody.addView(sectionLabel("GitHub token"));
		final String saved = GitHubBuild.token(act);
		final EditText in = input("ghp_… (repo + workflow access)");
		in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		if (saved.length() > 0 && !buildEditToken) {
			LinearLayout row = new LinearLayout(act);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setBackground(rounded(th.surface, 12));
			row.setPadding(dp(12), dp(10), dp(8), dp(10));
			row.addView(iconView(Ic.CHECK, 16, BUILD_GREEN));
			TextView t = tv("  Token saved on this device", 14, th.fg);
			row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
			row.addView(chip("Change", false, v -> {
				buildEditToken = true;
				renderBuild();
			}));
			buildBody.addView(row);
		} else {
			buildBody.addView(in);
			TextView h = tv("Create one at github.com/settings/tokens (classic) with the repo and workflow boxes ticked. It stays in this app's private storage.", 12, th.muted);
			h.setPadding(dp(2), dp(6), 0, 0);
			buildBody.addView(h);
		}

		LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
		bp.setMargins(dp(16), dp(4), dp(16), dp(14));
		buildFooter.addView(textBtn("Start build", true, v -> {
			String tk = (saved.length() > 0 && !buildEditToken) ? saved : in.getText().toString().trim();
			if (tk.length() == 0) {
				toast("Paste your GitHub token first");
				return;
			}
			GitHubBuild.saveToken(act, tk);
			buildEditToken = false;
			saveAll(false);
			startBuildChecked(tk);
		}), bp);
	}

	private void libraryPicker() {
		if (project == null) return;
		final File gradle = MavenLibs.gradleFile(project);
		if (gradle == null) {
			toast("No build.gradle with a dependencies block in this project");
			return;
		}
		final EditText q = input("Library name, or group:artifact");
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		c.addView(q);
		TextView n = tv("Adds to " + Fs.rel(project, gradle) + ". Examples: okhttp, glide, com.squareup.retrofit2:retrofit. Libraries come from Maven Central and Google Maven.", 12, th.muted);
		n.setPadding(0, dp(8), 0, 0);
		c.addView(n);
		dlg("Add library").setView(pad(c)).setPositiveButton("Search", (d, w) -> {
			final String query = q.getText().toString().trim();
			if (query.length() == 0) return;
			toast("Searching…");
			new Thread(() -> {
				try {
					final ArrayList<MavenLibs.Hit> hits = MavenLibs.search(query);
					main.post(() -> {
						if (hits.isEmpty()) {
							toast("Nothing found");
							return;
						}
						String[] items = new String[hits.size()];
						for (int i = 0; i < items.length; i++) items[i] = hits.get(i).artifact + " " + hits.get(i).version + "\n" + hits.get(i).group;
						dlg("Pick a library").setItems(items, (x, i) -> addLibrary(gradle, hits.get(i))).show();
					});
				} catch (final Exception ex) {
					main.post(() -> toast("Search failed: " + ex.getMessage()));
				}
			}).start();
		}).setNegativeButton("Cancel", null).show();
	}

	private void addLibrary(final File gradle, final MavenLibs.Hit hit) {
		final String line = MavenLibs.line(gradle, hit.coord());
		dlg("Add " + hit.artifact + "?").setMessage(line + "\n\nwill be added to " + Fs.rel(project, gradle) + ".")
				.setPositiveButton("Add", (d, w) -> {
					saveAll(false);
					String text = Fs.read(gradle);
					String out = MavenLibs.insert(text, line, hit.group, hit.artifact);
					if (out == null) {
						toast("Already in " + gradle.getName());
						return;
					}
					Fs.write(gradle, out);
					invalidateCache();
					ArrayList<File> l = new ArrayList<File>();
					l.add(gradle);
					reloadDocsFromDisk(l);
					refreshExplorer();
					toast("Added " + hit.artifact + " " + hit.version);
				}).setNegativeButton("Cancel", null).show();
	}

	/** The project is uploaded to GitHub for the build, so look for keys and private files first. */
	private void startBuildChecked(final String token) {
		final File proj = project;
		toast("Checking the project…");
		new Thread(() -> {
			final ArrayList<SecretScan.Finding> found = SecretScan.scan(proj);
			main.post(() -> {
				if (found.isEmpty()) {
					GitHubBuild.start(act, proj, token);
					return;
				}
				dlg("Possible secrets in this project")
						.setMessage(SecretScan.describe(found, 8) + "\n\nThe project is uploaded to GitHub for the build. Anyone can read a public repository. Remove or rotate these first, or upload anyway.")
						.setPositiveButton("Upload anyway", (d, w) -> GitHubBuild.start(act, proj, token))
						.setNegativeButton("Cancel", null).show();
			});
		}).start();
	}

	private void renderBuildLocalIdle() {
		final String missing = PcLocalBuild.missing(act);
		LinearLayout card = new LinearLayout(act);
		card.setOrientation(LinearLayout.VERTICAL);
		card.setBackground(rounded(th.surface, 16));
		card.setPadding(dp(14), dp(12), dp(14), dp(12));
		TextView a = tv("Build a debug APK on this phone", 15, th.fg);
		a.setTypeface(Typeface.DEFAULT_BOLD);
		card.addView(a);
		TextView b = tv(missing.length() == 0
				? "Your project is compiled right here with AAPT2, ECJ and D8. After the one-time toolchain download it works without internet. Java and Kotlin are supported. Kotlin needs Android 8+ and downloads its compiler (23 MB) on the first Kotlin build."
				: "Compiles right here with AAPT2, ECJ and D8, with no internet. Some tools are not packed into the app yet. GitHub works in the meantime.", 13, th.muted);
		b.setPadding(0, dp(4), 0, 0);
		card.addView(b);
		buildBody.addView(card);
		if (!PcLocalBuild.bundled(act)) buildBody.addView(toolchainCard());
		if (missing.length() > 0) {
			buildBody.addView(sectionLabel("Not set up yet"));
			buildBody.addView(messageCard(missing, th.error));
		}
		LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
		bp.setMargins(dp(16), dp(4), dp(16), dp(14));
		buildFooter.addView(textBtn("Start build", true, v -> {
			if (missing.length() > 0) {
				toast("On-device tools are not set up yet. Use GitHub for now.");
				return;
			}
			if (PcLocalBuild.needsPack(act)) {
				promptToolchain(() -> {
					saveAll(false);
					GitHubBuild.startLocal(act, project);
				});
				return;
			}
			saveAll(false);
			GitHubBuild.startLocal(act, project);
		}), bp);
	}

	private static String mb(long bytes) {
		return String.format(java.util.Locale.US, "%.0f MB", bytes / 1048576.0);
	}

	/** Status of the downloaded toolchain, with Download or Remove. */
	private View toolchainCard() {
		final boolean on = ToolchainPack.installed(act);
		LinearLayout card = new LinearLayout(act);
		card.setOrientation(LinearLayout.VERTICAL);
		card.setBackground(rounded(th.surface, 16));
		card.setPadding(dp(14), dp(12), dp(14), dp(12));
		TextView a = tv("Toolchain", 14, th.fg);
		a.setTypeface(Typeface.DEFAULT_BOLD);
		card.addView(a);
		TextView b = tv(on ? "Downloaded · " + mb(ToolchainPack.diskBytes(act)) + " on this phone. Offline builds work."
				: "Not downloaded yet · about " + mb(ToolchainPack.SIZE) + ". Needed once for offline builds: Android SDK jar and AndroidX libraries.", 12, th.muted);
		b.setPadding(0, dp(3), 0, dp(8));
		card.addView(b);
		card.addView(textBtn(on ? "Remove from this phone" : "Download", !on, v -> {
			if (on) {
				dlg("Remove the toolchain?").setMessage("Offline builds stop working until you download it again. GitHub builds are not affected.")
						.setPositiveButton("Remove", (d, w) -> {
							ToolchainPack.remove(act);
							renderBuild();
						}).setNegativeButton("Cancel", null).show();
			} else {
				downloadToolchain(() -> renderBuild());
			}
		}));
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.setMargins(dp(16), dp(8), dp(16), 0);
		card.setLayoutParams(lp);
		return card;
	}

	/** Asked before the first offline build, when the toolchain is not on the phone yet. */
	private void promptToolchain(final Runnable afterDownload) {
		dlg("Toolchain needed")
				.setMessage("The offline build needs its toolchain (about " + mb(ToolchainPack.SIZE) + "): the Android SDK jar and the AndroidX libraries.\n\nDownload it once. It stays on this phone, and after that builds work without internet.")
				.setPositiveButton("Download", (d, w) -> downloadToolchain(afterDownload))
				.setNegativeButton("Not now", null).show();
	}

	private void downloadToolchain(final Runnable done) {
		final java.util.concurrent.atomic.AtomicBoolean cancel = new java.util.concurrent.atomic.AtomicBoolean(false);
		LinearLayout box = new LinearLayout(act);
		box.setOrientation(LinearLayout.VERTICAL);
		final TextView msg = tv("Starting…", 13, th.fg);
		final android.widget.ProgressBar bar = new android.widget.ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
		bar.setMax(1000);
		box.addView(msg);
		LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
		bl.topMargin = dp(10);
		box.addView(bar, bl);
		final AlertDialog dd = dlg("Downloading toolchain").setView(pad(box)).setCancelable(false)
				.setNegativeButton("Stop", (x, w) -> cancel.set(true)).show();
		final long[] last = {0};
		new Thread(() -> {
			try {
				ToolchainPack.download(act, (got, total) -> {
					long now = System.currentTimeMillis();
					if (now - last[0] < 150 && got < total) return;
					last[0] = now;
					final int pm = (int) (got * 1000 / Math.max(1, total));
					final String t = mb(got) + " of " + mb(total) + "  (" + (pm / 10) + "%)";
					main.post(() -> {
						msg.setText(t);
						bar.setProgress(pm);
					});
				}, cancel);
				main.post(() -> {
					dd.dismiss();
					toast("Toolchain ready");
					if (done != null) done.run();
				});
			} catch (final Exception e) {
				main.post(() -> {
					dd.dismiss();
					if (cancel.get()) {
						toast("Stopped. Download again to continue where it stopped.");
						return;
					}
					dlg("Download failed").setMessage(e.getMessage() + "\n\nWhat was already downloaded is kept, so the next try continues from there.")
							.setPositiveButton("OK", null).show();
				});
			}
		}).start();
	}

	private void renderBuildRun(final GitHubBuild.State s, int tone) {
		final BuildLog.Result log = s.log;
		boolean failed = s.phase == GitHubBuild.FAILED;

		if (s.phase == GitHubBuild.DONE) {
			LinearLayout ok = new LinearLayout(act);
			ok.setOrientation(LinearLayout.VERTICAL);
			ok.setBackground(rounded((BUILD_GREEN & 0x00FFFFFF) | 0x22000000, 16));
			ok.setPadding(dp(14), dp(12), dp(14), dp(12));
			TextView a = tv(s.apk == null ? "APK ready" : s.apk.getName(), 15, th.fg);
			a.setTypeface(Typeface.DEFAULT_BOLD);
			ok.addView(a);
			String sz = s.apk == null ? "" : (s.apk.length() / 1024) + " KB · ";
			TextView b = tv(sz + "built in " + buildDur(s.endMs - s.startMs) + (s.saved ? " · saved" : ""), 12, th.muted);
			ok.addView(b);
			buildBody.addView(ok);
		}

		if (failed) {
			boolean any = log != null && log.hasErrors();
			if (any && !log.issues.isEmpty()) {
				buildBody.addView(sectionLabel("Errors (" + log.issues.size() + ")"));
				for (final BuildLog.Issue is : log.issues) buildBody.addView(issueCard(is));
			}
			if (any && log.gradle.length() > 0 && log.issues.isEmpty()) {
				buildBody.addView(sectionLabel("What went wrong"));
				buildBody.addView(messageCard(log.gradle, th.fg));
			} else if (!any) {
				buildBody.addView(sectionLabel("What went wrong"));
				buildBody.addView(messageCard(s.error.length() == 0 ? "The build failed." : s.error, th.error));
			}
			if (any && log.failedTask.length() > 0) {
				TextView ft = tv("Failed task  " + log.failedTask, 12, th.muted);
				ft.setTypeface(Typeface.MONOSPACE);
				ft.setPadding(dp(2), dp(8), 0, 0);
				buildBody.addView(ft);
			}
		}

		if (s.notes.length() > 0 && s.phase != GitHubBuild.RUNNING) {
			buildBody.addView(sectionLabel("Dependency notes"));
			buildBody.addView(messageCard(s.notes, th.fg));
		}
		buildBody.addView(sectionLabel(s.phase == GitHubBuild.RUNNING ? "Progress" : "Steps"));
		int n = s.tasks.size();
		for (int i = 0; i < n; i++) buildBody.addView(taskRow(s.tasks.get(i), i == n - 1));
		if (s.phase == GitHubBuild.RUNNING) {
			TextView hint = tv("You can hide this sheet. The build keeps running. Reopen it from Build.", 12, th.muted);
			hint.setPadding(dp(2), dp(10), 0, 0);
			buildBody.addView(hint);
		}

		if (failed && log != null && log.text.length() > 0) {
			buildBody.addView(sectionLabel("Full log"));
			LinearLayout chips = new LinearLayout(act);
			chips.addView(chip(buildShowLog ? "Hide log" : "Show log", buildShowLog, v -> {
				buildShowLog = !buildShowLog;
				renderBuild();
			}));
			TextView cp = chip("Copy log", false, v -> copyText("build log", log.text));
			LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
			cl.leftMargin = dp(8);
			chips.addView(cp, cl);
			buildBody.addView(chips);
			if (buildShowLog) {
				String[] lines = log.text.split("\n");
				StringBuilder sb = new StringBuilder();
				for (int i = Math.max(0, lines.length - 400); i < lines.length; i++) sb.append(lines[i]).append('\n');
				TextView lt = tv(sb.toString(), 11, th.fg);
				lt.setTypeface(Typeface.MONOSPACE);
				lt.setTextIsSelectable(true);
				lt.setBackground(rounded(th.bg, 12));
				lt.setPadding(dp(10), dp(8), dp(10), dp(8));
				LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
				ll.topMargin = dp(8);
				buildBody.addView(lt, ll);
			}
		}

		LinearLayout bar = new LinearLayout(act);
		bar.setPadding(dp(16), dp(6), dp(16), dp(14));
		LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1f);
		half.leftMargin = dp(4);
		half.rightMargin = dp(4);
		if (s.phase == GitHubBuild.RUNNING) {
			bar.addView(textBtn("Stop", false, v -> GitHubBuild.stop()), half);
			bar.addView(textBtn("Hide", true, v -> buildDlg.dismiss()), half);
		} else if (s.phase == GitHubBuild.DONE) {
			bar.addView(textBtn("Build again", false, v -> GitHubBuild.reset()), half);
			bar.addView(textBtn(s.saved ? "Save again" : "Save APK", true, v -> GitHubBuild.saveApk(act)), half);
		} else {
			bar.addView(textBtn("Retry", false, v -> GitHubBuild.reset()), half);
			if (log != null && log.hasErrors()) {
				bar.addView(textBtn("Fix with AI", true, v -> {
					buildDlg.dismiss();
					aiPanel();
					aiSubmit("The Android build failed. Fix these errors by editing the project files, then tell me what you changed.\n\n" + log.summary());
				}), half);
			} else if (s.webUrl.length() > 0) {
				bar.addView(textBtn("Open on GitHub", true, v -> act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(s.webUrl)))), half);
			}
		}
		buildFooter.addView(bar);
	}

	private View taskRow(GitHubBuild.Task t, boolean last) {
		LinearLayout row = new LinearLayout(act);
		row.setMinimumHeight(dp(40));
		FrameLayout rail = new FrameLayout(act);
		if (!last) {
			View line = new View(act);
			line.setBackgroundColor(th.border);
			FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(2), -1, Gravity.CENTER_HORIZONTAL);
			lp.topMargin = dp(22);
			rail.addView(line, lp);
		}
		FrameLayout node = new FrameLayout(act);
		if (t.status == GitHubBuild.ACTIVE) {
			android.widget.ProgressBar sp = new android.widget.ProgressBar(act);
			sp.setIndeterminate(true);
			sp.setIndeterminateTintList(ColorStateList.valueOf(th.accent));
			node.addView(sp, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
		} else if (t.status == GitHubBuild.OK || t.status == GitHubBuild.BAD) {
			int c = t.status == GitHubBuild.OK ? BUILD_GREEN : th.error;
			node.setBackground(rounded(c, 9));
			node.addView(iconView(t.status == GitHubBuild.OK ? Ic.CHECK : Ic.CLOSE, 12, 0xFFFFFFFF), new FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER));
		} else {
			GradientDrawable ring = new GradientDrawable();
			ring.setShape(GradientDrawable.OVAL);
			ring.setStroke(dp(2), th.border);
			node.setBackground(ring);
		}
		FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
		np.topMargin = dp(11);
		rail.addView(node, np);
		row.addView(rail, new LinearLayout.LayoutParams(dp(28), -1));

		LinearLayout mid = new LinearLayout(act);
		mid.setOrientation(LinearLayout.VERTICAL);
		mid.setPadding(dp(8), dp(10), dp(8), dp(8));
		TextView name = tv(t.name, 14, t.status == GitHubBuild.PENDING ? th.muted : th.fg);
		if (t.status == GitHubBuild.ACTIVE) name.setTypeface(Typeface.DEFAULT_BOLD);
		mid.addView(name);
		if (t.detail.length() > 0 && t.status != GitHubBuild.PENDING) {
			TextView dt = tv(t.detail, 12, t.status == GitHubBuild.BAD ? th.error : th.muted);
			dt.setSingleLine(true);
			dt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
			mid.addView(dt);
		}
		row.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

		if (t.t0 > 0 && t.status != GitHubBuild.PENDING) {
			long end = t.t1 > 0 ? t.t1 : System.currentTimeMillis();
			TextView du = tv(buildDur(end - t.t0), 12, th.muted);
			du.setTypeface(Typeface.MONOSPACE);
			du.setPadding(0, dp(11), 0, 0);
			row.addView(du);
		}
		return row;
	}

	private View issueCard(final BuildLog.Issue is) {
		LinearLayout c = new LinearLayout(act);
		c.setOrientation(LinearLayout.VERTICAL);
		c.setBackground(ripple(th.surface, 12));
		c.setPadding(dp(12), dp(9), dp(12), dp(9));
		if (is.where().length() > 0) {
			TextView w = tv(is.where(), 12, th.accent);
			w.setTypeface(Typeface.MONOSPACE);
			w.setSingleLine(true);
			w.setEllipsize(TextUtils.TruncateAt.START);
			c.addView(w);
		}
		TextView m = tv(is.msg, 13, th.fg);
		m.setPadding(0, dp(2), 0, 0);
		c.addView(m);
		c.setOnClickListener(v -> openIssue(is));
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.bottomMargin = dp(6);
		c.setLayoutParams(lp);
		return c;
	}

	private View messageCard(String text, int color) {
		TextView m = tv(text, 13, color);
		m.setBackground(rounded(th.surface, 12));
		m.setPadding(dp(12), dp(10), dp(12), dp(10));
		m.setTextIsSelectable(true);
		return m;
	}

	private void openIssue(BuildLog.Issue is) {
		final File f = new File(project, is.file);
		if (is.file.length() == 0 || !f.isFile()) {
			toast("That file is not in this project");
			return;
		}
		final int line = Math.max(0, is.line - 1), col = Math.max(0, is.col - 1);
		if (buildDlg != null) buildDlg.dismiss();
		openFile(f);
		main.postDelayed(() -> {
			Pane p = pane();
			if (p != null && p.ed != null) p.ed.jumpTo(line, col, 1);
		}, 150);
	}
}
