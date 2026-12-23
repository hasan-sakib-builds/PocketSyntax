package com.pockide.environment;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * One bottom sheet for the whole app: rounded top, drag handle, title, scrolling body and an optional button bar.
 * Swipe it down, tap outside or press back to close it. Everything is plain views, so it follows the active theme.
 */
final class Sheet {
	/** Button handler: return true to close the sheet, false to keep it open (for example when a field is empty). */
	interface Go {
		boolean run();
	}

	private final Activity act;
	private final VTheme th;
	private final Dialog dialog;
	private final LinearLayout panel, head, body, foot;
	private final CapScroll scroll;
	private EditText focus;
	private TextView positive;
	private LinearLayout tileRow;
	private int tileCount;
	private Runnable onClose;
	private boolean hasFoot;

	Sheet(Activity act, VTheme th) {
		this.act = act;
		this.th = th;
		dialog = new Dialog(act, th.light ? android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar : android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);

		float r = dp(28);
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(VTheme.blend(th.bar, th.fg, 0.03f));
		bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
		bg.setStroke(Math.max(1, dp(1)), th.border);

		panel = new LinearLayout(act);
		panel.setOrientation(LinearLayout.VERTICAL);
		panel.setBackground(bg);

		// drag handle (the whole strip is the grab area)
		FrameLayout grab = new FrameLayout(act);
		View handle = new View(act);
		handle.setBackground(shape(VTheme.blend(th.bar, th.fg, 0.28f), dp(3), 0));
		grab.addView(handle, new FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER));
		grab.setOnTouchListener(new DragClose());
		panel.addView(grab, new LinearLayout.LayoutParams(-1, dp(24)));

		head = new LinearLayout(act);
		head.setOrientation(LinearLayout.VERTICAL);
		head.setPadding(dp(22), 0, dp(22), dp(6));
		panel.addView(head);

		int maxH = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.9f) - dp(60);
		scroll = new CapScroll(act, maxH);
		scroll.setVerticalScrollBarEnabled(false);
		body = new LinearLayout(act);
		body.setOrientation(LinearLayout.VERTICAL);
		body.setPadding(dp(16), dp(4), dp(16), dp(10));
		scroll.addView(body);
		panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

		foot = new LinearLayout(act);
		foot.setPadding(dp(16), dp(6), dp(16), dp(18));
		foot.setVisibility(View.GONE);
		panel.addView(foot, new LinearLayout.LayoutParams(-1, -2));

		dialog.setContentView(panel);
		dialog.setCanceledOnTouchOutside(true);
		Window w = dialog.getWindow();
		if (w != null) {
			w.setBackgroundDrawable(new ColorDrawable(0));
			w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
			w.setGravity(Gravity.BOTTOM);
			w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
			w.setDimAmount(0.55f);
			w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
			w.getAttributes().windowAnimations = android.R.style.Animation_InputMethod;
		}
		dialog.setOnDismissListener(d -> {
			if (onClose != null) onClose.run();
		});
	}

	// ------------------------------------------------------------------ helpers

	private int dp(int v) {
		return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
	}

	private static int alpha(int color, int a) {
		return (a << 24) | (color & 0x00FFFFFF);
	}

	private GradientDrawable shape(int fill, float radiusPx, int stroke) {
		GradientDrawable g = new GradientDrawable();
		g.setColor(fill);
		g.setCornerRadius(radiusPx);
		if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
		return g;
	}

	private RippleDrawable ripple(int fill, float radiusPx, int stroke) {
		GradientDrawable mask = new GradientDrawable();
		mask.setColor(0xFFFFFFFF);
		mask.setCornerRadius(radiusPx);
		return new RippleDrawable(ColorStateList.valueOf(th.ripple), fill == 0 && stroke == 0 ? null : shape(fill, radiusPx, stroke), mask);
	}

	private GradientDrawable orange(float radiusPx, boolean danger) {
		int base = danger ? th.error : th.accent;
		GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{VTheme.blend(base, 0xFFFFFFFF, 0.22f), base});
		g.setCornerRadius(radiusPx);
		return g;
	}

	private TextView text(String t, int sp, int color, boolean bold) {
		TextView v = new TextView(act);
		v.setText(t);
		v.setTextSize(sp);
		v.setTextColor(color);
		if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
		return v;
	}

	private ImageView icon(int kind, int sizeDp, int color) {
		ImageView v = new ImageView(act);
		v.setImageDrawable(new Ic(kind, color));
		v.setScaleType(ImageView.ScaleType.FIT_CENTER);
		v.setLayoutParams(new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER));
		return v;
	}

	private View tile(int kind, int color, int sizeDp) {
		FrameLayout f = new FrameLayout(act);
		f.setBackground(shape(alpha(color, 0x22), dp(14), 0));
		f.addView(icon(kind, 20, color));
		f.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
		return f;
	}

	// ------------------------------------------------------------------ building

	Sheet title(String title, String sub) {
		TextView t = text(title, 20, th.fg, true);
		t.setSingleLine(true);
		t.setEllipsize(TextUtils.TruncateAt.END);
		head.addView(t);
		if (sub != null && sub.length() > 0) {
			TextView s = text(sub, 13, th.muted, false);
			s.setPadding(0, dp(3), 0, 0);
			head.addView(s);
		}
		return this;
	}

	/** The scrolling column; add your own views to it. */
	LinearLayout body() {
		return body;
	}

	Sheet add(View v) {
		endTiles();
		body.addView(v);
		return this;
	}

	Sheet add(View v, int topMarginDp) {
		endTiles();
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.topMargin = dp(topMarginDp);
		body.addView(v, lp);
		return this;
	}

	Sheet message(String msg) {
		TextView t = text(msg, 15, th.fg, false);
		t.setLineSpacing(0, 1.15f);
		t.setPadding(dp(6), dp(2), dp(6), dp(6));
		return add(t);
	}

	Sheet label(String t) {
		TextView v = text(t.toUpperCase(java.util.Locale.ROOT), 11, th.muted, true);
		v.setLetterSpacing(0.08f);
		v.setPadding(dp(6), dp(14), 0, dp(6));
		return add(v);
	}

	/** Styled one-line text field, not added anywhere yet (use it inside your own layout). */
	EditText input(String hint, String initial) {
		final EditText e = new EditText(act);
		e.setHint(hint);
		e.setHintTextColor(th.muted);
		e.setTextColor(th.fg);
		e.setTextSize(16);
		e.setSingleLine(true);
		e.setImeOptions(EditorInfo.IME_ACTION_NEXT);
		e.setBackground(shape(th.surface, dp(16), th.border));
		e.setPadding(dp(16), dp(14), dp(16), dp(14));
		if (initial != null) {
			e.setText(initial);
			e.setSelection(initial.length());
		}
		return e;
	}

	/** Styled one-line text field that gets focus and the keyboard when the sheet opens; Done presses the main button. */
	EditText field(String hint, String initial) {
		final EditText e = input(hint, initial);
		e.setImeOptions(EditorInfo.IME_ACTION_DONE);
		e.setOnEditorActionListener((v, id, ev) -> {
			if (positive != null) positive.performClick();
			return true;
		});
		focus = e;
		add(e, 4);
		return e;
	}

	/** Single-choice row (label, check mark when selected). Closes the sheet, then runs the action. */
	Sheet option(String label, boolean selected, final Runnable run) {
		endTiles();
		LinearLayout r = new LinearLayout(act);
		r.setGravity(Gravity.CENTER_VERTICAL);
		r.setPadding(dp(16), dp(14), dp(16), dp(14));
		r.setBackground(ripple(selected ? alpha(th.accent, 0x22) : 0, dp(16), 0));
		TextView t = text(label, 16, selected ? th.accent : th.fg, selected);
		r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
		if (selected) {
			ImageView ck = icon(Ic.CHECK, 20, th.accent);
			r.addView(ck, new LinearLayout.LayoutParams(dp(20), dp(20)));
		}
		r.setOnClickListener(v -> {
			dismiss();
			if (run != null) run.run();
		});
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.bottomMargin = dp(2);
		body.addView(r, lp);
		return this;
	}

	/** A tappable row: round icon, title, optional second line. The sheet closes first, then the action runs. */
	Sheet action(int iconKind, String label, String sub, boolean danger, final Runnable run) {
		endTiles();
		int col = danger ? th.error : th.accent;
		LinearLayout r = new LinearLayout(act);
		r.setGravity(Gravity.CENTER_VERTICAL);
		r.setPadding(dp(8), dp(8), dp(8), dp(8));
		r.setBackground(ripple(0, dp(18), 0));
		r.addView(tile(iconKind, col, 44));
		LinearLayout mid = new LinearLayout(act);
		mid.setOrientation(LinearLayout.VERTICAL);
		mid.setPadding(dp(14), 0, dp(8), 0);
		mid.addView(text(label, 16, danger ? th.error : th.fg, true));
		if (sub != null && sub.length() > 0) {
			TextView s = text(sub, 12, th.muted, false);
			s.setPadding(0, dp(1), 0, 0);
			mid.addView(s);
		}
		r.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));
		r.setOnClickListener(v -> {
			dismiss();
			if (run != null) run.run();
		});
		body.addView(r, new LinearLayout.LayoutParams(-1, -2));
		return this;
	}

	/** Square-ish tile in a 3-column grid (icon on top, label below). {@code on} paints it as active. */
	Sheet tile(int iconKind, String label, boolean on, final Runnable run) {
		if (tileRow == null || tileCount % 3 == 0) {
			tileRow = new LinearLayout(act);
			LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
			rl.topMargin = dp(tileCount == 0 ? 2 : 8);
			body.addView(tileRow, rl);
		}
		LinearLayout t = new LinearLayout(act);
		t.setOrientation(LinearLayout.VERTICAL);
		t.setGravity(Gravity.CENTER);
		t.setPadding(dp(4), dp(14), dp(4), dp(12));
		int col = on ? th.accent : th.fg;
		t.setBackground(ripple(on ? alpha(th.accent, 0x26) : th.surface, dp(18), on ? alpha(th.accent, 0x66) : th.border));
		t.addView(icon(iconKind, 24, col));
		TextView l = text(label, 12, col, on);
		l.setGravity(Gravity.CENTER);
		l.setSingleLine(true);
		l.setEllipsize(TextUtils.TruncateAt.END);
		l.setPadding(0, dp(8), 0, 0);
		t.addView(l, new LinearLayout.LayoutParams(-1, -2));
		t.setOnClickListener(v -> {
			dismiss();
			if (run != null) run.run();
		});
		LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
		if (tileCount % 3 != 0) tl.leftMargin = dp(8);
		tileRow.addView(t, tl);
		tileCount++;
		return this;
	}

	private void endTiles() {
		if (tileRow != null) {
			// pad the last row so the tiles keep their size
			while (tileCount % 3 != 0) {
				View sp = new View(act);
				LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, 1, 1f);
				tl.leftMargin = dp(8);
				tileRow.addView(sp, tl);
				tileCount++;
			}
			tileRow = null;
			tileCount = 0;
		}
	}

	Sheet divider() {
		endTiles();
		View v = new View(act);
		v.setBackgroundColor(th.border);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 1);
		lp.setMargins(dp(8), dp(8), dp(8), dp(8));
		body.addView(v, lp);
		return this;
	}

	/** Cancel / confirm button bar under the body. */
	Sheet buttons(String negative, String positiveLabel, boolean danger, final Go go) {
		hasFoot = true;
		foot.removeAllViews();
		foot.setVisibility(View.VISIBLE);
		if (negative != null) {
			TextView n = text(negative, 15, th.fg, true);
			n.setGravity(Gravity.CENTER);
			n.setBackground(ripple(0, dp(26), th.border));
			n.setOnClickListener(v -> dismiss());
			foot.addView(n, new LinearLayout.LayoutParams(0, dp(52), 1f));
		}
		TextView p = text(positiveLabel, 15, th.onAccent, true);
		p.setGravity(Gravity.CENTER);
		p.setBackground(orange(dp(26), danger));
		p.setOnClickListener(v -> {
			if (go == null || go.run()) dismiss();
		});
		positive = p;
		LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(0, dp(52), negative != null ? 1.4f : 1f);
		if (negative != null) pl.leftMargin = dp(10);
		foot.addView(p, pl);
		return this;
	}

	Sheet buttons(String negative, String positiveLabel, Go go) {
		return buttons(negative, positiveLabel, false, go);
	}

	/** Single "Close" style button. */
	Sheet done(String label) {
		return buttons(null, label, false, null);
	}

	Sheet onClose(Runnable r) {
		onClose = r;
		return this;
	}

	void show() {
		endTiles();
		if (!hasFoot) panel.setPadding(0, 0, 0, dp(14));
		try {
			dialog.show();
		} catch (Throwable t) {
			return;
		}
		if (focus != null) {
			final EditText f = focus;
			f.requestFocus();
			f.postDelayed(() -> {
				InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
				if (imm != null) imm.showSoftInput(f, 0);
			}, 150);
		}
	}

	void dismiss() {
		try {
			dialog.dismiss();
		} catch (Throwable ignored) {
		}
	}

	// ------------------------------------------------------------------ behaviour

	/** Scroll view that never grows taller than the space the sheet may use. */
	private static final class CapScroll extends ScrollView {
		private final int max;

		CapScroll(Context c, int max) {
			super(c);
			this.max = max;
		}

		@Override
		protected void onMeasure(int w, int h) {
			int parent = MeasureSpec.getSize(h);
			int cap = parent > 0 ? Math.min(max, parent) : max;
			super.onMeasure(w, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
		}
	}

	/** Drag the handle down to close the sheet. */
	private final class DragClose implements View.OnTouchListener {
		private float downY;

		@Override
		public boolean onTouch(View v, MotionEvent ev) {
			switch (ev.getActionMasked()) {
				case MotionEvent.ACTION_DOWN:
					downY = ev.getRawY();
					return true;
				case MotionEvent.ACTION_MOVE:
					panel.setTranslationY(Math.max(0, ev.getRawY() - downY));
					return true;
				case MotionEvent.ACTION_UP:
				case MotionEvent.ACTION_CANCEL:
					float dy = Math.max(0, ev.getRawY() - downY);
					if (dy > panel.getHeight() / 3f) {
						panel.animate().translationY(panel.getHeight()).setDuration(140).withEndAction(() -> dismiss()).start();
					} else {
						panel.animate().translationY(0).setDuration(140).start();
					}
					return true;
				default:
					return false;
			}
		}
	}
}
