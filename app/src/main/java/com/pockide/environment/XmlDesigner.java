package com.pockide.environment;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Compact drag-and-drop layout designer. It opens over the editor like the AI panel and uses the app's own look:
 * the layout is drawn in a phone mock-up, widgets are dragged (or tapped) in from the Add strip, and the Edit tab
 * changes the selected element. Everything is written straight back into the code editor.
 *
 * Model: XmlDoc (keeps comments and attribute order). Drawing: XmlPreview, then a small "mock-up" polish so
 * buttons, inputs and images look finished. One touch controller handles select, move and drop for the whole canvas.
 */
final class XmlDesigner extends LinearLayout {

	interface Host {
		AlertDialog.Builder dialog(String title);

		void toast(String message);

		/** Puts the new XML into the code editor. */
		void apply(String xml);

		File file();

		/** Closes the designer. */
		void close();

		// the app's own pieces, so the designer looks like the rest of the app
		View topBar(String title, String sub, View... actions);

		View iconBtn(int icon, View.OnClickListener l);

		View divider();

		void backdrop(View v);

		TextView chip(String text, boolean on, View.OnClickListener l);

		void styleChip(TextView chip, boolean on);
	}

	private static final class Widget {
		final String label, tag, idBase, icon;
		final String[] attrs;

		Widget(String label, String tag, String idBase, String icon, String... attrs) {
			this.label = label;
			this.tag = tag;
			this.idBase = idBase;
			this.icon = icon;
			this.attrs = attrs;
		}
	}

	private static final Widget[][] GROUPS = {
			{
					new Widget("Linear V", "LinearLayout", "linear", "linearV", "layout_width", "match_parent", "layout_height", "100dp", "orientation", "vertical"),
					new Widget("Linear H", "LinearLayout", "linear", "linearH", "layout_width", "match_parent", "layout_height", "60dp", "orientation", "horizontal"),
					new Widget("Frame", "FrameLayout", "frame", "frame", "layout_width", "match_parent", "layout_height", "100dp"),
					new Widget("Relative", "RelativeLayout", "relative", "relative", "layout_width", "match_parent", "layout_height", "100dp"),
					new Widget("Scroll V", "ScrollView", "scroll", "scrollV", "layout_width", "match_parent", "layout_height", "200dp"),
					new Widget("Scroll H", "HorizontalScrollView", "hscroll", "scrollH", "layout_width", "match_parent", "layout_height", "100dp"),
					new Widget("CardView", "androidx.cardview.widget.CardView", "card", "card", "layout_width", "match_parent", "layout_height", "100dp"),
			},
			{
					new Widget("TextView", "TextView", "textview", "text", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "TextView"),
					new Widget("EditText", "EditText", "edittext", "edit", "layout_width", "match_parent", "layout_height", "wrap_content", "hint", "Enter text"),
					new Widget("Button", "Button", "button", "button", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "Button"),
					new Widget("ImageView", "ImageView", "imageview", "image", "layout_width", "100dp", "layout_height", "100dp", "scaleType", "centerCrop"),
					new Widget("CheckBox", "CheckBox", "checkbox", "check", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "CheckBox"),
					new Widget("Switch", "Switch", "switch", "switch", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "Switch"),
					new Widget("Radio", "RadioButton", "radiobutton", "radio", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "RadioButton"),
					new Widget("SeekBar", "SeekBar", "seekbar", "seek", "layout_width", "match_parent", "layout_height", "wrap_content"),
					new Widget("Progress", "ProgressBar", "progressbar", "progress", "layout_width", "wrap_content", "layout_height", "wrap_content"),
					new Widget("Divider", "View", "divider", "divider", "layout_width", "match_parent", "layout_height", "1dp", "background", "#CCCCCC"),
			},
			{
					new Widget("Spinner", "Spinner", "spinner", "spinner", "layout_width", "match_parent", "layout_height", "wrap_content"),
					new Widget("ListView", "ListView", "listview", "list", "layout_width", "match_parent", "layout_height", "150dp"),
					new Widget("WebView", "WebView", "webview", "web", "layout_width", "match_parent", "layout_height", "200dp"),
					new Widget("ImageButton", "ImageButton", "imagebutton", "image", "layout_width", "48dp", "layout_height", "48dp"),
			}
	};
	private static final String[] GROUP_NAMES = {"Layouts", "Widgets", "More"};

	private static final String[] SIZES = {"match_parent", "wrap_content", "0dp", "48dp", "100dp"};
	private static final String[] GRAVITIES = {"center", "center_horizontal", "center_vertical", "start", "end", "left", "right", "top", "bottom", "center|bottom"};

	/** Where a dragged widget would land. */
	private static final class Drop {
		boolean ok;
		XmlDoc.Node parent;
		int index;
		Rect box, line;
	}

	private final Context ctx;
	private final VTheme th;
	private final Host host;
	private final float density;
	private final boolean landscape;

	private XmlDoc doc;
	private String lastText = "";
	private boolean editable;
	private boolean editMode;
	private ArrayList<XmlDoc.Node> elems = new ArrayList<XmlDoc.Node>();
	private final ArrayList<String> undo = new ArrayList<String>();
	private final ArrayList<String> redo = new ArrayList<String>();

	private ScrollView scroll;
	private FrameLayout content, body;
	private Overlay overlay;
	private View rendered;
	private XmlDoc.Node selected;
	private TextView info, tabAdd, tabEdit;
	private HorizontalScrollView palette;
	private LinearLayout editPanel, propsBox;

	private XmlDoc.Node dragNode;
	private Widget dragWidget;
	private int scrollDir;
	private final Runnable autoScroll = new Runnable() {
		@Override
		public void run() {
			if (scrollDir == 0) return;
			scroll.scrollBy(0, scrollDir * dp(10));
			postDelayed(this, 16);
		}
	};

	XmlDesigner(Context c, VTheme th, Host host) {
		super(c);
		this.ctx = c;
		this.th = th;
		this.host = host;
		this.density = c.getResources().getDisplayMetrics().density;
		this.landscape = c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
		setOrientation(VERTICAL);
		host.backdrop(this);
		String file = host.file() == null ? "" : host.file().getName();
		addView(host.topBar("Layout designer", file,
				host.iconBtn(Ic.UNDO, v -> doUndo()), host.iconBtn(Ic.REDO, v -> doRedo()), host.iconBtn(Ic.CLOSE, v -> host.close())), new LayoutParams(-1, -2));
		addView(host.divider());
		View canvas = buildCanvas();
		View bottom = buildBottom();
		if (landscape) {
			LinearLayout row = new LinearLayout(c);
			row.addView(canvas, new LayoutParams(0, -1, 1f));
			row.addView(bottom, new LayoutParams(dp(300), -1));
			addView(row, new LayoutParams(-1, 0, 1f));
		} else {
			addView(canvas, new LayoutParams(-1, 0, 1f));
			int h = c.getResources().getDisplayMetrics().heightPixels;
			addView(bottom, new LayoutParams(-1, Math.max(dp(210), Math.min(dp(260), (int) (h * 0.34f)))));
		}
		setMode(false);
	}

	// ------------------------------------------------------------------ public

	/** Shows the layout in this text. */
	void load(String text) {
		undo.clear();
		redo.clear();
		selected = null;
		setText(text);
	}

	private static String norm(String s) {
		return s.replace("\r", "");
	}

	private void setText(String text) {
		lastText = text;
		try {
			doc = XmlDoc.parse(text);
		} catch (Throwable ex) {
			doc = null;
			editable = false;
			showError("The XML has an error, so the design can't be drawn:\n" + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			updateInfo();
			if (editMode) rebuildEdit();
			return;
		}
		editable = !doc.lossy && XmlDoc.looksLikeLayout(doc.root.tag, host.file() == null ? "" : host.file().getPath());
		render(text);
		updateInfo();
		if (editMode) rebuildEdit();
		if (doc.lossy) host.toast("This file has text inside elements, so the designer is read-only");
	}

	// ------------------------------------------------------------------ building the screen

	private View buildCanvas() {
		FrameLayout frame = new FrameLayout(ctx);
		frame.setPadding(dp(14), dp(10), dp(14), dp(10));
		FrameLayout screen = new FrameLayout(ctx);
		GradientDrawable sb = new GradientDrawable();
		sb.setColor(Color.WHITE);
		sb.setCornerRadius(dp(16));
		sb.setStroke(dp(1), th.border);
		screen.setBackground(sb);
		screen.setClipToOutline(true);
		scroll = new ScrollView(ctx);
		scroll.setFillViewport(true);
		scroll.setVerticalScrollBarEnabled(false);
		content = new FrameLayout(ctx);
		content.setBackgroundColor(Color.WHITE);
		scroll.addView(content, new FrameLayout.LayoutParams(-1, -1));
		screen.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
		frame.addView(screen, new FrameLayout.LayoutParams(-1, -1));
		overlay = new Overlay(ctx);
		content.setOnDragListener((v, e) -> onDrag(e));
		final GestureDetector gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
			@Override
			public boolean onDown(MotionEvent e) {
				return true;
			}

			@Override
			public boolean onSingleTapUp(MotionEvent e) {
				selectAt(e.getX(), e.getY() + scroll.getScrollY());
				return true;
			}

			@Override
			public void onLongPress(MotionEvent e) {
				beginMove(e.getX(), e.getY() + scroll.getScrollY());
			}
		});
		scroll.setOnTouchListener((v, e) -> {
			gestures.onTouchEvent(e);
			return false;
		});
		return frame;
	}

	private View buildBottom() {
		LinearLayout panel = new LinearLayout(ctx);
		panel.setOrientation(VERTICAL);
		panel.setBackgroundColor(th.bar);
		panel.addView(host.divider());
		LinearLayout tabs = new LinearLayout(ctx);
		tabs.setGravity(Gravity.CENTER_VERTICAL);
		tabs.setPadding(dp(10), dp(8), dp(10), dp(6));
		tabAdd = host.chip("Add", true, v -> setMode(false));
		tabEdit = host.chip("Edit", false, v -> setMode(true));
		LayoutParams tlp = new LayoutParams(-2, -2);
		tlp.rightMargin = dp(6);
		tabs.addView(tabAdd, tlp);
		tabs.addView(tabEdit, tlp);
		info = new TextView(ctx);
		info.setTextColor(th.muted);
		info.setTextSize(12);
		info.setSingleLine(true);
		info.setEllipsize(TextUtils.TruncateAt.END);
		info.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
		tabs.addView(info, new LayoutParams(0, -2, 1f));
		panel.addView(tabs, new LayoutParams(-1, -2));
		body = new FrameLayout(ctx);
		panel.addView(body, new LayoutParams(-1, 0, 1f));
		palette = buildPalette();
		editPanel = buildEditPanel();
		return panel;
	}

	private void setMode(boolean edit) {
		editMode = edit;
		body.removeAllViews();
		body.addView(edit ? editPanel : palette, new FrameLayout.LayoutParams(-1, -1));
		host.styleChip(tabAdd, !edit);
		host.styleChip(tabEdit, edit);
		if (edit) rebuildEdit();
		updateInfo();
	}

	private void updateInfo() {
		if (selected == null) {
			info.setText(doc == null ? "" : (editable ? "Tap an element to select it" : "Read-only"));
			return;
		}
		String id = selected.attrs.get("android:id");
		info.setText(selected.shortTag() + (id != null && id.indexOf('/') > 0 ? "  ·  " + id.substring(id.indexOf('/') + 1) : ""));
	}

	// ---- Add: one scrolling strip of widgets

	private HorizontalScrollView buildPalette() {
		HorizontalScrollView hs = new HorizontalScrollView(ctx);
		hs.setHorizontalScrollBarEnabled(false);
		LinearLayout row = new LinearLayout(ctx);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(dp(8), dp(4), dp(8), dp(8));
		for (int g = 0; g < GROUPS.length; g++) {
			if (g > 0) {
				View line = new View(ctx);
				line.setBackgroundColor(th.border);
				LayoutParams ll = new LayoutParams(dp(1), dp(44));
				ll.setMargins(dp(6), 0, dp(6), 0);
				row.addView(line, ll);
			}
			for (Widget w : GROUPS[g]) row.addView(tile(w), tileLp());
		}
		TextView hint = new TextView(ctx);
		hint.setText("Tap to add · drag up onto the layout");
		hint.setTextColor(th.muted);
		hint.setTextSize(11);
		hint.setPadding(dp(10), 0, dp(10), 0);
		row.addView(hint);
		hs.addView(row);
		return hs;
	}

	private LayoutParams tileLp() {
		LayoutParams lp = new LayoutParams(dp(62), dp(70));
		lp.setMargins(dp(3), 0, dp(3), 0);
		return lp;
	}

	/**
	 * One widget in the strip. Tap adds it to the selected layout. Drag it upwards, or long-press, to place it where you want.
	 * Moving sideways scrolls the strip.
	 */
	private View tile(final Widget w) {
		LinearLayout c = new LinearLayout(ctx);
		c.setOrientation(VERTICAL);
		c.setGravity(Gravity.CENTER);
		c.setBackground(rounded(th.surface, 12));
		c.addView(new IconView(ctx, w.icon), new LayoutParams(dp(26), dp(26)));
		TextView l = new TextView(ctx);
		l.setText(w.label);
		l.setTextColor(th.fg);
		l.setTextSize(10);
		l.setSingleLine(true);
		l.setGravity(Gravity.CENTER);
		l.setPadding(0, dp(4), 0, 0);
		c.addView(l, new LayoutParams(-2, -2));
		final float slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
		final float[] down = new float[2];
		final boolean[] dragged = {false};
		final Runnable[] longPress = new Runnable[1];
		c.setOnTouchListener((v, e) -> {
			switch (e.getActionMasked()) {
				case MotionEvent.ACTION_DOWN:
					down[0] = e.getRawX();
					down[1] = e.getRawY();
					dragged[0] = false;
					longPress[0] = () -> {
						if (!dragged[0]) {
							dragged[0] = true;
							v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
							startWidgetDrag(v, w);
						}
					};
					v.postDelayed(longPress[0], ViewConfiguration.getLongPressTimeout());
					v.setPressed(true);
					return true;
				case MotionEvent.ACTION_MOVE:
					float dx = e.getRawX() - down[0], dy = e.getRawY() - down[1];
					if (!dragged[0] && dy < -slop * 1.5f && Math.abs(dy) > Math.abs(dx)) {
						dragged[0] = true;
						v.removeCallbacks(longPress[0]);
						ViewParent p = v.getParent();
						if (p != null) p.requestDisallowInterceptTouchEvent(true);
						startWidgetDrag(v, w);
					} else if (Math.abs(dx) > slop) {
						v.removeCallbacks(longPress[0]);
					}
					return true;
				case MotionEvent.ACTION_UP:
					v.setPressed(false);
					v.removeCallbacks(longPress[0]);
					if (!dragged[0] && Math.abs(e.getRawX() - down[0]) < slop && Math.abs(e.getRawY() - down[1]) < slop) addTapped(w);
					return true;
				case MotionEvent.ACTION_CANCEL:
					v.setPressed(false);
					v.removeCallbacks(longPress[0]);
					return true;
				default:
					return true;
			}
		});
		return c;
	}

	// ---- Edit: actions on top, properties in two columns

	private LinearLayout buildEditPanel() {
		LinearLayout panel = new LinearLayout(ctx);
		panel.setOrientation(VERTICAL);
		HorizontalScrollView hs = new HorizontalScrollView(ctx);
		hs.setHorizontalScrollBarEnabled(false);
		LinearLayout row = new LinearLayout(ctx);
		row.setPadding(dp(8), 0, dp(8), dp(2));
		row.addView(small("Tree", v -> showTree()), smallLp());
		row.addView(small("Parent", v -> selectParent()), smallLp());
		row.addView(small("Up", v -> moveSelected(-1)), smallLp());
		row.addView(small("Down", v -> moveSelected(1)), smallLp());
		row.addView(small("Out", v -> outdentSelected()), smallLp());
		row.addView(small("In", v -> indentSelected()), smallLp());
		row.addView(small("Copy", v -> duplicateSelected()), smallLp());
		row.addView(small("Delete", v -> deleteSelected()), smallLp());
		hs.addView(row);
		panel.addView(hs, new LayoutParams(-1, -2));
		ScrollView sv = new ScrollView(ctx);
		propsBox = new LinearLayout(ctx);
		propsBox.setOrientation(VERTICAL);
		propsBox.setPadding(dp(10), dp(2), dp(10), dp(12));
		sv.addView(propsBox);
		panel.addView(sv, new LayoutParams(-1, 0, 1f));
		return panel;
	}

	private void rebuildEdit() {
		propsBox.removeAllViews();
		if (doc == null || !editable) {
			propsBox.addView(note(doc == null ? "Fix the XML first." : "This file is read-only in the designer."));
			return;
		}
		if (selected == null) {
			propsBox.addView(note("Tap an element on the layout to edit it."));
			return;
		}
		final XmlDoc.Node n = selected;
		String t = n.shortTag();
		boolean texty = t.equals("TextView") || t.equals("Button") || t.equals("EditText") || t.equals("CheckBox") || t.equals("Switch") || t.equals("RadioButton") || t.endsWith("Button");
		ArrayList<View> cells = new ArrayList<View>();
		cells.add(propCell(n, "id", "ID", null));
		cells.add(propCell(n, "layout_width", "Width", SIZES));
		cells.add(propCell(n, "layout_height", "Height", SIZES));
		if (texty) {
			cells.add(propCell(n, "text", "Text", null));
			cells.add(propCell(n, "textSize", "Text size", null));
			cells.add(propCell(n, "textColor", "Text color", null));
			cells.add(propCell(n, "textStyle", "Style", new String[]{"normal", "bold", "italic", "bold|italic"}));
			cells.add(propCell(n, "hint", "Hint", null));
		}
		if (t.equals("EditText")) cells.add(propCell(n, "inputType", "Input", new String[]{"text", "textPassword", "number", "phone", "textEmailAddress", "textMultiLine"}));
		if (t.equals("LinearLayout")) cells.add(propCell(n, "orientation", "Orientation", new String[]{"vertical", "horizontal"}));
		if (n.parent != null && n.parent.shortTag().equals("LinearLayout")) cells.add(propCell(n, "layout_weight", "Weight", new String[]{"0", "1", "2"}));
		cells.add(propCell(n, "layout_margin", "Margin", null));
		cells.add(propCell(n, "padding", "Padding", null));
		cells.add(propCell(n, "gravity", "Gravity", GRAVITIES));
		cells.add(propCell(n, "layout_gravity", "Layout gravity", GRAVITIES));
		cells.add(propCell(n, "background", "Background", null));
		cells.add(propCell(n, "visibility", "Visibility", new String[]{"visible", "invisible", "gone"}));
		if (t.equals("ImageView") || t.equals("ImageButton")) {
			cells.add(propCell(n, "src", "Image", null));
			cells.add(propCell(n, "scaleType", "Scale", new String[]{"centerCrop", "centerInside", "fitCenter", "fitXY", "center"}));
		}
		for (int i = 0; i < cells.size(); i += 2) {
			LinearLayout row = new LinearLayout(ctx);
			LayoutParams a = new LayoutParams(0, -2, 1f);
			a.rightMargin = dp(4);
			LayoutParams b = new LayoutParams(0, -2, 1f);
			b.leftMargin = dp(4);
			row.addView(cells.get(i), a);
			if (i + 1 < cells.size()) row.addView(cells.get(i + 1), b);
			else row.addView(new View(ctx), b);
			propsBox.addView(row);
		}
		LayoutParams mp = smallLp();
		mp.topMargin = dp(8);
		propsBox.addView(small("All attributes…", v -> showAllProps()), mp);
	}

	private View note(String s) {
		TextView t = new TextView(ctx);
		t.setText(s);
		t.setTextColor(th.muted);
		t.setTextSize(12);
		t.setPadding(dp(2), dp(10), dp(2), 0);
		return t;
	}

	/** One property: a small label (with a picker when there are presets) above its field. Changes apply on Done or when focus leaves. */
	private View propCell(final XmlDoc.Node n, final String name, final String label, final String[] presets) {
		final String key = "android:" + name;
		LinearLayout cell = new LinearLayout(ctx);
		cell.setOrientation(VERTICAL);
		cell.setPadding(0, dp(4), 0, dp(2));
		LinearLayout head = new LinearLayout(ctx);
		head.setGravity(Gravity.CENTER_VERTICAL);
		TextView l = new TextView(ctx);
		l.setText(label);
		l.setTextColor(th.muted);
		l.setTextSize(10);
		l.setSingleLine(true);
		l.setEllipsize(TextUtils.TruncateAt.END);
		head.addView(l, new LayoutParams(0, -2, 1f));
		cell.addView(head, new LayoutParams(-1, -2));
		final EditText e = new EditText(ctx);
		String cur = n.attrs.get(key);
		e.setText(cur == null ? "" : (name.equals("id") && cur.indexOf('/') > 0 ? cur.substring(cur.indexOf('/') + 1) : cur));
		e.setTextColor(th.fg);
		e.setTextSize(12);
		e.setSingleLine(true);
		e.setImeOptions(EditorInfo.IME_ACTION_DONE);
		e.setInputType(InputType.TYPE_CLASS_TEXT);
		e.setPadding(dp(10), 0, dp(10), 0);
		e.setBackground(rounded(th.surface, 10));
		e.setOnEditorActionListener((v, action, ev) -> {
			applyField(n, key, name, e.getText().toString());
			return false;
		});
		e.setOnFocusChangeListener((v, has) -> {
			if (!has) applyField(n, key, name, e.getText().toString());
		});
		cell.addView(e, new LayoutParams(-1, dp(36)));
		if (presets != null) {
			TextView pick = new TextView(ctx);
			pick.setText("▾");
			pick.setTextColor(th.accentText);
			pick.setTextSize(13);
			pick.setPadding(dp(8), 0, dp(2), 0);
			pick.setOnClickListener(v -> host.dialog(label).setItems(presets, (d, i) -> {
				e.setText(presets[i]);
				applyField(n, key, name, presets[i]);
			}).show());
			head.addView(pick);
		}
		return cell;
	}

	private void applyField(XmlDoc.Node n, String key, String name, String raw) {
		if (doc == null || !editable) return;
		if (setAttr(n, key, raw)) commit(selected, false);
	}

	/** A softer, finished look for the mock-up: filled buttons, outlined inputs, tinted controls and image placeholders. */
	private void polish(View v) {
		XmlDoc.Node n = nodeOf(v);
		if (n != null) {
			String t = n.shortTag();
			boolean noBg = !n.attrs.containsKey("android:background");
			if (v instanceof EditText) {
				if (noBg) {
					GradientDrawable g = new GradientDrawable();
					g.setColor(Color.WHITE);
					g.setCornerRadius(dp(10));
					g.setStroke(dp(1), 0xFFC9CED8);
					v.setBackground(g);
					v.setPadding(dp(12), dp(10), dp(12), dp(10));
				}
				((EditText) v).setHintTextColor(0xFF8A90A0);
			} else if (v instanceof TextView && !(v instanceof CompoundButton) && (t.equals("Button") || t.equals("MaterialButton") || t.equals("AppCompatButton"))) {
				if (noBg && !n.attrs.containsKey("app:backgroundTint") && !n.attrs.containsKey("android:backgroundTint")) {
					TextView b = (TextView) v;
					b.setAllCaps(false);
					if (!n.attrs.containsKey("android:textColor")) b.setTextColor(th.onAccent);
					GradientDrawable g = new GradientDrawable();
					g.setColor(th.accent);
					g.setCornerRadius(dp(10));
					b.setBackground(g);
					b.setMinHeight(dp(44));
					b.setPadding(dp(18), dp(8), dp(18), dp(8));
				}
			} else if (v instanceof ImageView && !(v instanceof ProgressBar)) {
				ImageView iv = (ImageView) v;
				if (t.equals("FloatingActionButton") && noBg) {
					GradientDrawable g = new GradientDrawable();
					g.setShape(GradientDrawable.OVAL);
					g.setColor(th.accent);
					iv.setBackground(g);
					if (iv.getDrawable() == null) iv.setImageResource(android.R.drawable.ic_input_add);
					iv.setColorFilter(th.onAccent);
					iv.setScaleType(ImageView.ScaleType.CENTER);
				} else if (iv.getDrawable() == null) {
					iv.setImageResource(android.R.drawable.ic_menu_gallery);
					iv.setColorFilter(0x889AA3B5);
					iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
					if (noBg) {
						GradientDrawable g = new GradientDrawable();
						g.setColor(0xFFEEF0F5);
						g.setCornerRadius(dp(8));
						iv.setBackground(g);
					}
				}
			} else if (v instanceof CompoundButton) {
				if (Build.VERSION.SDK_INT >= 21) ((CompoundButton) v).setButtonTintList(ColorStateList.valueOf(th.accent));
			} else if (v instanceof SeekBar) {
				SeekBar s = (SeekBar) v;
				if (Build.VERSION.SDK_INT >= 21) {
					s.setProgressTintList(ColorStateList.valueOf(th.accent));
					s.setThumbTintList(ColorStateList.valueOf(th.accent));
				}
			} else if (v instanceof ProgressBar) {
				if (Build.VERSION.SDK_INT >= 21) {
					((ProgressBar) v).setIndeterminateTintList(ColorStateList.valueOf(th.accent));
					((ProgressBar) v).setProgressTintList(ColorStateList.valueOf(th.accent));
				}
			}
		}
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = 0; i < g.getChildCount(); i++) polish(g.getChildAt(i));
		}
	}

	// ------------------------------------------------------------------ drawing the layout

	private void render(String text) {
		content.removeAllViews();
		rendered = null;
		try {
			rendered = XmlPreview.render(ctx, text, host.file());
		} catch (Throwable ex) {
			showError("Can't draw this layout:\n" + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			return;
		}
		quiet(rendered);
		polish(rendered);
		String rh = doc.root.attrs.get("android:layout_height");
		boolean fill = "match_parent".equals(rh) || "fill_parent".equals(rh);
		content.addView(rendered, new FrameLayout.LayoutParams(-1, fill ? -1 : -2));
		content.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
		elems = doc.elements();
		content.post(new Runnable() {
			@Override
			public void run() {
				refreshSelection();
			}
		});
	}

	private void showError(String msg) {
		content.removeAllViews();
		rendered = null;
		TextView t = new TextView(ctx);
		t.setText(msg);
		t.setTextColor(th.error);
		t.setTextSize(12);
		t.setTypeface(Typeface.MONOSPACE);
		t.setPadding(dp(14), dp(14), dp(14), dp(14));
		content.addView(t, new FrameLayout.LayoutParams(-1, -2));
	}

	/** The drawn views must not take focus or clicks, so touches reach the designer instead. */
	private static void quiet(View v) {
		v.setFocusable(false);
		v.setFocusableInTouchMode(false);
		v.setClickable(false);
		v.setLongClickable(false);
		v.setSaveEnabled(false);
		if (v instanceof EditText) ((EditText) v).setCursorVisible(false);
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = 0; i < g.getChildCount(); i++) quiet(g.getChildAt(i));
		}
	}

	private void refreshSelection() {
		if (selected == null || rendered == null) {
			overlay.set(null);
			return;
		}
		View v = viewFor(selected);
		overlay.set(v == null ? null : boundsOf(v));
	}

	// ------------------------------------------------------------------ mapping views and elements

	private XmlDoc.Node nodeOf(View v) {
		Object t = v == null ? null : v.getTag();
		if (!(t instanceof Integer)) return null;
		int i = (Integer) t;
		return i >= 0 && i < elems.size() ? elems.get(i) : null;
	}

	private View viewFor(XmlDoc.Node n) {
		int idx = elems.indexOf(n);
		return idx < 0 || rendered == null ? null : find(rendered, idx);
	}

	private static View find(View v, int idx) {
		if (v.getTag() instanceof Integer && (Integer) v.getTag() == idx) return v;
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = 0; i < g.getChildCount(); i++) {
				View r = find(g.getChildAt(i), idx);
				if (r != null) return r;
			}
		}
		return null;
	}

	/** Deepest drawn element at x,y (in v's own coordinates). */
	private static View hit(View v, float x, float y) {
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = g.getChildCount() - 1; i >= 0; i--) {
				View c = g.getChildAt(i);
				if (c.getVisibility() != View.VISIBLE) continue;
				float cx = x - c.getLeft(), cy = y - c.getTop();
				if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) {
					View r = hit(c, cx, cy);
					if (r != null) return r;
				}
			}
		}
		return v.getTag() instanceof Integer ? v : null;
	}

	/** Bounds of v inside the scrolling content. */
	private Rect boundsOf(View v) {
		int x = 0, y = 0;
		View c = v;
		while (c != null && c != content) {
			x += c.getLeft();
			y += c.getTop();
			ViewParent p = c.getParent();
			c = p instanceof View ? (View) p : null;
		}
		return new Rect(x, y, x + v.getWidth(), y + v.getHeight());
	}

	// ------------------------------------------------------------------ selecting

	private void selectAt(float x, float y) {
		if (doc == null || rendered == null) return;
		View v = hit(rendered, x - rendered.getLeft(), y - rendered.getTop());
		XmlDoc.Node n = v == null ? doc.root : nodeOf(v);
		select(n == null ? doc.root : n);
	}

	private void select(XmlDoc.Node n) {
		selected = n;
		refreshSelection();
		setMode(true);
	}

	/** The long list: every attribute of the element, and a way to add any other. */
	private void showAllProps() {
		if (selected == null || doc == null || !editable) return;
		final XmlDoc.Node n = selected;
		LinearLayout box = new LinearLayout(ctx);
		box.setOrientation(VERTICAL);
		box.setPadding(dp(18), dp(8), dp(18), dp(8));
		final LinkedHashMap<String, EditText> rows = new LinkedHashMap<String, EditText>();
		for (Map.Entry<String, String> e : n.attrs.entrySet()) {
			if (e.getKey().startsWith("xmlns")) continue;
			TextView l = new TextView(ctx);
			l.setText(e.getKey());
			l.setTextColor(th.muted);
			l.setTextSize(11);
			box.addView(l);
			EditText f = plainField("", e.getValue());
			box.addView(f);
			rows.put(e.getKey(), f);
		}
		TextView l = new TextView(ctx);
		l.setText("Add attribute");
		l.setTextColor(th.muted);
		l.setTextSize(11);
		l.setPadding(0, dp(10), 0, 0);
		box.addView(l);
		final EditText newName = plainField("name, e.g. alpha or app:cornerRadius", "");
		final EditText newVal = plainField("value", "");
		box.addView(newName);
		box.addView(newVal);
		ScrollView sv = new ScrollView(ctx);
		sv.addView(box);
		host.dialog(n.shortTag() + " attributes").setView(sv).setPositiveButton("Apply", (d, w) -> {
			boolean changed = false;
			for (Map.Entry<String, EditText> r : rows.entrySet()) changed |= setAttr(n, r.getKey(), r.getValue().getText().toString());
			String nn = newName.getText().toString().trim();
			if (nn.length() > 0) changed |= setAttr(n, nn.indexOf(':') >= 0 ? nn : "android:" + nn, newVal.getText().toString());
			if (changed) commit(n, true);
		}).setNegativeButton("Cancel", null).show();
	}

	/** Returns true when the attribute changed. Empty removes it; plain numbers get a unit; ids get @+id/. */
	private boolean setAttr(XmlDoc.Node n, String key, String raw) {
		String v = raw.trim();
		String old = n.attrs.get(key);
		if (v.length() == 0) {
			if (old == null) return false;
			n.attrs.remove(key);
			return true;
		}
		String name = key.startsWith("android:") ? key.substring(8) : key;
		if (name.equals("id") && key.startsWith("android:")) {
			if (v.indexOf('/') < 0) v = "@+id/" + v.replaceAll("[^A-Za-z0-9_]", "_");
		} else if (v.matches("-?[0-9]+(\\.[0-9]+)?")) {
			if (name.equals("textSize")) v += "sp";
			else if (name.startsWith("layout_margin") || name.startsWith("padding") || name.equals("layout_width") || name.equals("layout_height") || name.startsWith("minHeight") || name.startsWith("minWidth")) v += "dp";
		}
		if (v.equals(old)) return false;
		n.attrs.put(key, v);
		return true;
	}

	// ------------------------------------------------------------------ dragging

	private void beginMove(float x, float y) {
		if (!editable || doc == null || rendered == null) return;
		View v = hit(rendered, x - rendered.getLeft(), y - rendered.getTop());
		XmlDoc.Node n = v == null ? null : nodeOf(v);
		if (n == null || n == doc.root) return;
		select(n);
		dragNode = n;
		dragWidget = null;
		performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
		startDragOn(v);
	}

	private void startWidgetDrag(View source, Widget w) {
		if (!editable) {
			host.toast("Open a layout file to use the designer");
			return;
		}
		dragNode = null;
		dragWidget = w;
		startDragOn(source);
	}

	@SuppressWarnings("deprecation")
	private void startDragOn(View shadowSource) {
		ClipData clip = ClipData.newPlainText("pocketsyntax", "designer");
		View.DragShadowBuilder shadow = new View.DragShadowBuilder(shadowSource);
		if (Build.VERSION.SDK_INT >= 24) content.startDragAndDrop(clip, shadow, null, 0);
		else content.startDrag(clip, shadow, null, 0);
	}

	private boolean onDrag(DragEvent e) {
		switch (e.getAction()) {
			case DragEvent.ACTION_DRAG_STARTED:
				return dragNode != null || dragWidget != null;
			case DragEvent.ACTION_DRAG_ENTERED:
			case DragEvent.ACTION_DRAG_LOCATION:
				overlay.setDrop(computeDrop(e.getX(), e.getY()));
				edgeScroll(e.getY() - scroll.getScrollY());
				return true;
			case DragEvent.ACTION_DROP:
				performDrop(computeDrop(e.getX(), e.getY()));
				return true;
			case DragEvent.ACTION_DRAG_EXITED:
				overlay.setDrop(null);
				scrollDir = 0;
				return true;
			case DragEvent.ACTION_DRAG_ENDED:
				overlay.setDrop(null);
				scrollDir = 0;
				dragNode = null;
				dragWidget = null;
				return true;
			default:
				return true;
		}
	}

	private void edgeScroll(float yInView) {
		int old = scrollDir;
		int edge = dp(48);
		if (yInView < edge) scrollDir = -1;
		else if (yInView > scroll.getHeight() - edge) scrollDir = 1;
		else scrollDir = 0;
		if (scrollDir != 0 && old == 0) post(autoScroll);
	}

	private boolean isHorizontal(XmlDoc.Node n) {
		return n.shortTag().equals("LinearLayout") && "horizontal".equals(n.attrs.get("android:orientation"));
	}

	private Drop computeDrop(float x, float y) {
		Drop d = new Drop();
		if (doc == null || rendered == null) return d;
		View hv = hit(rendered, x - rendered.getLeft(), y - rendered.getTop());
		XmlDoc.Node tn = hv == null ? doc.root : nodeOf(hv);
		if (tn == null) tn = doc.root;
		View tv = hv == null ? rendered : hv;
		boolean accepts = XmlDoc.isContainer(tn.tag) && !(XmlDoc.singleChild(tn.tag) && !tn.elementKids().isEmpty());
		XmlDoc.Node parent;
		View parentView;
		int index;
		if (accepts) {
			parent = tn;
			parentView = tv;
			index = indexIn(parent, parentView, x, y, d);
		} else {
			if (tn.parent == null) return d;
			parent = tn.parent;
			if (XmlDoc.singleChild(parent.tag)) return d;
			parentView = viewFor(parent);
			if (parentView == null) return d;
			Rect b = boundsOf(tv);
			boolean horiz = isHorizontal(parent);
			boolean after = horiz ? x > b.centerX() : y > b.centerY();
			index = parent.kids.indexOf(tn) + (after ? 1 : 0);
			if (parent.shortTag().equals("LinearLayout")) d.line = lineAt(b, horiz, after);
		}
		if (dragNode != null && XmlDoc.isAncestor(dragNode, parent)) return d;
		d.parent = parent;
		d.index = index;
		d.box = boundsOf(parentView);
		d.ok = true;
		return d;
	}

	private int indexIn(XmlDoc.Node parent, View parentView, float x, float y, Drop d) {
		boolean linear = parent.shortTag().equals("LinearLayout");
		ArrayList<View> kids = new ArrayList<View>();
		if (parentView instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) parentView;
			for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i).getTag() instanceof Integer) kids.add(g.getChildAt(i));
		}
		if (!linear || kids.isEmpty()) return parent.kids.size();
		boolean horiz = isHorizontal(parent);
		for (View c : kids) {
			Rect b = boundsOf(c);
			float mid = horiz ? b.centerX() : b.centerY();
			if ((horiz ? x : y) < mid) {
				d.line = lineAt(b, horiz, false);
				XmlDoc.Node n = nodeOf(c);
				int at = n == null ? -1 : parent.kids.indexOf(n);
				return at >= 0 ? at : parent.kids.size();
			}
		}
		d.line = lineAt(boundsOf(kids.get(kids.size() - 1)), horiz, true);
		return parent.kids.size();
	}

	private Rect lineAt(Rect b, boolean horizontalLayout, boolean after) {
		int t = dp(3);
		if (horizontalLayout) {
			int x = after ? b.right : b.left;
			return new Rect(x - t / 2, b.top, x + t, b.bottom);
		}
		int y = after ? b.bottom : b.top;
		return new Rect(b.left, y - t / 2, b.right, y + t);
	}

	private void performDrop(Drop d) {
		if (!d.ok || doc == null) return;
		if (dragNode != null) {
			XmlDoc.Node n = dragNode;
			int idx = d.index;
			if (n.parent == d.parent && d.parent.kids.indexOf(n) < idx) idx--;
			doc.remove(n);
			doc.insert(d.parent, idx, n);
			commit(n, true);
		} else if (dragWidget != null) {
			XmlDoc.Node n = newNode(dragWidget);
			doc.insert(d.parent, d.index, n);
			commit(n, true);
		}
	}

	private XmlDoc.Node newNode(Widget w) {
		XmlDoc.Node n = new XmlDoc.Node(w.tag);
		n.attrs.put("android:id", "@+id/" + doc.uniqueId(w.idBase));
		for (int i = 0; i + 1 < w.attrs.length; i += 2) n.attrs.put("android:" + w.attrs[i], w.attrs[i + 1]);
		return n;
	}

	/** Tap on a library item: add it inside the selected layout, after the selected widget, or at the end of the root. */
	private void addTapped(Widget w) {
		if (!editable || doc == null) {
			host.toast("Open a layout file to use the designer");
			return;
		}
		XmlDoc.Node target = selected == null ? doc.root : selected;
		XmlDoc.Node parent;
		int index;
		if (XmlDoc.isContainer(target.tag) && !(XmlDoc.singleChild(target.tag) && !target.elementKids().isEmpty())) {
			parent = target;
			index = parent.kids.size();
		} else if (target.parent != null && !XmlDoc.singleChild(target.parent.tag)) {
			parent = target.parent;
			index = parent.kids.indexOf(target) + 1;
		} else {
			host.toast("Select a layout first, or drag the item onto the canvas");
			return;
		}
		XmlDoc.Node n = newNode(w);
		doc.insert(parent, index, n);
		commit(n, true);
	}

	// ------------------------------------------------------------------ changing the file

	/** Writes the tree into the code editor and draws it again. */
	private void commit(XmlDoc.Node newSelection, boolean rebuildProps) {
		String before = lastText;
		String t = doc.write();
		if (norm(t).equals(norm(before))) {
			render(before);
			return;
		}
		undo.add(before);
		if (undo.size() > 60) undo.remove(0);
		redo.clear();
		lastText = t;
		host.apply(t);
		selected = newSelection;
		render(t);
		updateInfo();
		if (rebuildProps && editMode) rebuildEdit();
	}

	private void restore(String t) {
		try {
			doc = XmlDoc.parse(t);
		} catch (Throwable ex) {
			host.toast("That version has an XML error");
			return;
		}
		lastText = t;
		selected = null;
		editable = !doc.lossy;
		host.apply(t);
		render(t);
		updateInfo();
		if (editMode) rebuildEdit();
	}

	private void doUndo() {
		if (undo.isEmpty()) {
			host.toast("Nothing to undo");
			return;
		}
		redo.add(lastText);
		restore(undo.remove(undo.size() - 1));
	}

	private void doRedo() {
		if (redo.isEmpty()) {
			host.toast("Nothing to redo");
			return;
		}
		undo.add(lastText);
		restore(redo.remove(redo.size() - 1));
	}

	private boolean needSelection() {
		if (!editable || doc == null) {
			host.toast("Open a layout file to use the designer");
			return false;
		}
		if (selected == null) {
			host.toast("Tap an element first");
			return false;
		}
		return true;
	}

	private void deleteSelected() {
		if (!needSelection()) return;
		if (selected == doc.root) {
			host.toast("The root layout can't be deleted");
			return;
		}
		XmlDoc.Node parent = selected.parent;
		doc.remove(selected);
		commit(parent, true);
	}

	private void duplicateSelected() {
		if (!needSelection()) return;
		if (selected == doc.root) {
			host.toast("The root layout can't be copied");
			return;
		}
		XmlDoc.Node c = XmlDoc.copy(selected);
		doc.insert(selected.parent, selected.parent.kids.indexOf(selected) + 1, c);
		renumber(c);
		commit(c, true);
	}

	/** A copy must not share ids with the original. */
	private void renumber(XmlDoc.Node n) {
		String id = n.attrs.get("android:id");
		if (id != null && id.indexOf('/') > 0) {
			String base = id.substring(id.indexOf('/') + 1).replaceAll("[0-9]+$", "");
			n.attrs.put("android:id", "@+id/" + doc.uniqueId(base.length() == 0 ? "view" : base));
		}
		for (XmlDoc.Node k : n.kids) if (!k.isComment()) renumber(k);
	}

	private void moveSelected(int dir) {
		if (!needSelection()) return;
		XmlDoc.Node n = selected;
		if (n.parent == null) return;
		ArrayList<XmlDoc.Node> sibs = n.parent.kids;
		int i = sibs.indexOf(n);
		int j = i + dir;
		while (j >= 0 && j < sibs.size() && sibs.get(j).isComment()) j += dir;
		if (j < 0 || j >= sibs.size()) {
			host.toast(dir < 0 ? "Already first" : "Already last");
			return;
		}
		XmlDoc.Node other = sibs.get(j);
		XmlDoc.Node parent = n.parent;
		doc.remove(n);
		int at = parent.kids.indexOf(other);
		doc.insert(parent, dir < 0 ? at : at + 1, n);
		commit(n, false);
	}

	/** Moves the selected element into the layout just above it. */
	private void indentSelected() {
		if (!needSelection()) return;
		XmlDoc.Node n = selected;
		if (n.parent == null) return;
		ArrayList<XmlDoc.Node> sibs = n.parent.kids;
		int i = sibs.indexOf(n) - 1;
		while (i >= 0 && sibs.get(i).isComment()) i--;
		XmlDoc.Node p = i >= 0 ? sibs.get(i) : null;
		if (p == null || !XmlDoc.isContainer(p.tag) || (XmlDoc.singleChild(p.tag) && !p.elementKids().isEmpty())) {
			host.toast("There is no layout above to move into");
			return;
		}
		doc.remove(n);
		doc.insert(p, p.kids.size(), n);
		commit(n, false);
	}

	/** Moves the selected element out of its layout, to just after it. */
	private void outdentSelected() {
		if (!needSelection()) return;
		XmlDoc.Node n = selected;
		XmlDoc.Node parent = n.parent;
		XmlDoc.Node gp = parent == null ? null : parent.parent;
		if (gp == null) {
			host.toast("Already at the top level");
			return;
		}
		if (XmlDoc.singleChild(gp.tag)) {
			host.toast("A ScrollView can only hold one element");
			return;
		}
		doc.remove(n);
		doc.insert(gp, gp.kids.indexOf(parent) + 1, n);
		commit(n, false);
	}

	private void selectParent() {
		if (!needSelection()) return;
		if (selected.parent == null) {
			host.toast("This is the top element");
			return;
		}
		select(selected.parent);
	}

	/** A list of every element, to pick one that is hidden behind another. */
	private void showTree() {
		if (doc == null) return;
		final ArrayList<XmlDoc.Node> nodes = new ArrayList<XmlDoc.Node>();
		ArrayList<String> names = new ArrayList<String>();
		collect(doc.root, 0, nodes, names);
		host.dialog("Elements").setItems(names.toArray(new String[0]), (d, i) -> select(nodes.get(i))).setNegativeButton("Close", null).show();
	}

	private void collect(XmlDoc.Node n, int depth, ArrayList<XmlDoc.Node> nodes, ArrayList<String> names) {
		if (n.isComment()) return;
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < depth; i++) sb.append("   ");
		sb.append(n.shortTag());
		String id = n.attrs.get("android:id");
		if (id != null && id.indexOf('/') > 0) sb.append("  ·  ").append(id.substring(id.indexOf('/') + 1));
		nodes.add(n);
		names.add(sb.toString());
		for (XmlDoc.Node k : n.kids) collect(k, depth + 1, nodes, names);
	}

	// ------------------------------------------------------------------ small views

	private int dp(int v) {
		return (int) (v * density + 0.5f);
	}

	private GradientDrawable rounded(int color, int radiusDp) {
		GradientDrawable g = new GradientDrawable();
		g.setCornerRadius(dp(radiusDp));
		g.setColor(color);
		return g;
	}

	private TextView button(String text, boolean primary) {
		TextView t = new TextView(ctx);
		t.setText(text);
		t.setTextColor(primary ? th.onAccent : th.fg);
		t.setTextSize(12);
		t.setSingleLine(true);
		t.setGravity(Gravity.CENTER);
		t.setPadding(dp(11), 0, dp(11), 0);
		t.setBackground(rounded(primary ? th.accent : th.surface, 17));
		return t;
	}

	private TextView button(String text, boolean primary, View.OnClickListener l) {
		TextView t = button(text, primary);
		t.setOnClickListener(l);
		return t;
	}

	private TextView small(String text, View.OnClickListener l) {
		TextView t = new TextView(ctx);
		t.setText(text);
		t.setTextColor(th.fg);
		t.setTextSize(11);
		t.setSingleLine(true);
		t.setGravity(Gravity.CENTER);
		t.setPadding(dp(9), 0, dp(9), 0);
		t.setBackground(rounded(th.surface, 12));
		t.setOnClickListener(l);
		return t;
	}

	private LayoutParams smallLp() {
		LayoutParams lp = new LayoutParams(-2, dp(26));
		lp.setMargins(dp(2), dp(3), dp(2), dp(3));
		return lp;
	}

	private EditText plainField(String hint, String value) {
		EditText e = new EditText(ctx);
		e.setHint(hint);
		e.setHintTextColor(th.muted);
		e.setTextColor(th.fg);
		e.setTextSize(14);
		e.setSingleLine(true);
		e.setText(value);
		return e;
	}

	/** Selection frame and drop hints drawn above the layout. */
	private final class Overlay extends View {
		private Rect sel, box, line;
		private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Paint fill = new Paint();

		Overlay(Context c) {
			super(c);
			setClickable(false);
			stroke.setStyle(Paint.Style.STROKE);
			stroke.setStrokeWidth(dp(2));
			stroke.setColor(th.accent);
			fill.setColor(th.accent);
		}

		void set(Rect r) {
			sel = r;
			invalidate();
		}

		void setDrop(Drop d) {
			if (d == null || !d.ok) {
				box = null;
				line = null;
			} else {
				box = d.box;
				line = d.line;
			}
			invalidate();
		}

		@Override
		protected void onDraw(Canvas canvas) {
			if (box != null) {
				fill.setAlpha(38);
				canvas.drawRect(box, fill);
			}
			if (line != null) {
				fill.setAlpha(255);
				canvas.drawRect(line, fill);
			}
			if (sel != null) {
				canvas.drawRect(sel, stroke);
				fill.setAlpha(255);
				int h = dp(4);
				canvas.drawRect(sel.left - h, sel.top - h, sel.left + h, sel.top + h, fill);
				canvas.drawRect(sel.right - h, sel.top - h, sel.right + h, sel.top + h, fill);
				canvas.drawRect(sel.left - h, sel.bottom - h, sel.left + h, sel.bottom + h, fill);
				canvas.drawRect(sel.right - h, sel.bottom - h, sel.right + h, sel.bottom + h, fill);
			}
		}
	}

	/** Small line drawings for the library, so no image files are needed. */
	private final class IconView extends View {
		private final String kind;
		private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();

		IconView(Context c, String kind) {
			super(c);
			this.kind = kind;
			p.setStyle(Paint.Style.STROKE);
			p.setStrokeCap(Paint.Cap.ROUND);
			p.setStrokeJoin(Paint.Join.ROUND);
			p.setColor(th.fg);
			f.setStyle(Paint.Style.FILL);
			f.setColor(th.accent);
		}

		private void box(Canvas c, float l, float t, float rr, float b, float rad) {
			r.set(l, t, rr, b);
			c.drawRoundRect(r, rad, rad, p);
		}

		@Override
		protected void onDraw(Canvas c) {
			c.save();
			c.scale(getWidth() / 24f, getHeight() / 24f);
			p.setStrokeWidth(1.6f);
			switch (kind) {
				case "linearV":
					box(c, 3, 3, 21, 21, 3);
					c.drawLine(7, 8, 17, 8, p);
					c.drawLine(7, 12, 17, 12, p);
					c.drawLine(7, 16, 17, 16, p);
					break;
				case "linearH":
					box(c, 3, 3, 21, 21, 3);
					c.drawLine(8, 7, 8, 17, p);
					c.drawLine(12, 7, 12, 17, p);
					c.drawLine(16, 7, 16, 17, p);
					break;
				case "frame":
					box(c, 3, 3, 21, 21, 3);
					box(c, 8, 8, 16, 16, 1.5f);
					break;
				case "relative":
					box(c, 3, 3, 21, 21, 3);
					box(c, 6, 6, 11, 11, 1);
					box(c, 13, 13, 18, 18, 1);
					break;
				case "scrollV":
					box(c, 3, 3, 21, 21, 3);
					c.drawLine(17, 7, 17, 14, p);
					c.drawLine(7, 9, 13, 9, p);
					c.drawLine(7, 13, 13, 13, p);
					break;
				case "scrollH":
					box(c, 3, 3, 21, 21, 3);
					c.drawLine(7, 17, 14, 17, p);
					c.drawLine(8, 8, 8, 13, p);
					c.drawLine(12, 8, 12, 13, p);
					break;
				case "card":
					box(c, 4, 4, 20, 18, 3);
					c.drawLine(7, 21, 17, 21, p);
					c.drawLine(7, 10, 17, 10, p);
					break;
				case "text":
					f.setColor(th.fg);
					f.setTextSize(20);
					f.setTypeface(Typeface.DEFAULT_BOLD);
					f.setTextAlign(Paint.Align.CENTER);
					c.drawText("T", 12, 18, f);
					f.setColor(th.accent);
					break;
				case "edit":
					box(c, 3, 7, 21, 17, 3);
					c.drawLine(7, 10, 7, 14, p);
					break;
				case "button":
					f.setAlpha(80);
					r.set(3, 7, 21, 17);
					c.drawRoundRect(r, 4, 4, f);
					f.setAlpha(255);
					box(c, 3, 7, 21, 17, 4);
					c.drawLine(8, 12, 16, 12, p);
					break;
				case "image":
					box(c, 3, 4, 21, 20, 3);
					c.drawCircle(9, 10, 1.8f, p);
					Path tri = new Path();
					tri.moveTo(4, 19);
					tri.lineTo(10, 13);
					tri.lineTo(14, 17);
					tri.lineTo(17, 14);
					tri.lineTo(21, 18);
					c.drawPath(tri, p);
					break;
				case "check":
					box(c, 4, 4, 20, 20, 3);
					Path ck = new Path();
					ck.moveTo(8, 12);
					ck.lineTo(11, 15);
					ck.lineTo(16.5f, 9);
					c.drawPath(ck, p);
					break;
				case "switch":
					box(c, 2, 8, 22, 16, 4);
					f.setAlpha(255);
					c.drawCircle(17, 12, 3, f);
					break;
				case "radio":
					c.drawCircle(12, 12, 8, p);
					c.drawCircle(12, 12, 3.5f, f);
					break;
				case "seek":
					c.drawLine(3, 12, 21, 12, p);
					c.drawCircle(13, 12, 3.2f, f);
					break;
				case "progress":
					r.set(4, 4, 20, 20);
					c.drawArc(r, -90, 270, false, p);
					break;
				case "divider":
					c.drawLine(3, 12, 21, 12, p);
					break;
				case "spinner":
					box(c, 3, 7, 21, 17, 3);
					Path dn = new Path();
					dn.moveTo(14, 11);
					dn.lineTo(17, 14);
					dn.lineTo(20, 11);
					c.drawPath(dn, p);
					break;
				case "list":
					for (int i = 0; i < 3; i++) {
						c.drawCircle(5, 7 + i * 5, 1.2f, f);
						c.drawLine(9, 7 + i * 5, 20, 7 + i * 5, p);
					}
					break;
				case "web":
					c.drawCircle(12, 12, 8, p);
					c.drawLine(4, 12, 20, 12, p);
					box(c, 8, 4, 16, 20, 4);
					break;
				default:
					box(c, 4, 4, 20, 20, 3);
			}
			c.restore();
		}
	}
}
