package com.pockide.environment;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Drag-and-drop editor for Android layout XML. The layout is drawn by XmlPreview; tap selects an element,
 * long-press moves it, and widgets from the strip on top are dragged (or tapped) into place.
 * Every change is written back into the code editor, so code and design always show the same file.
 */
final class XmlDesigner extends LinearLayout {

	interface Host {
		AlertDialog.Builder dialog(String title);

		void toast(String message);

		/** Puts the new XML into the code editor. */
		void apply(String xml);

		File file();

		/** Back to the plain preview. */
		void closeDesigner();
	}

	private static final class Widget {
		final String label, tag, idBase;
		final String[] attrs;

		Widget(String label, String tag, String idBase, String... attrs) {
			this.label = label;
			this.tag = tag;
			this.idBase = idBase;
			this.attrs = attrs;
		}
	}

	private static final Widget[] LAYOUTS = {
			new Widget("Linear (V)", "LinearLayout", "linear", "layout_width", "match_parent", "layout_height", "100dp", "orientation", "vertical"),
			new Widget("Linear (H)", "LinearLayout", "linear", "layout_width", "match_parent", "layout_height", "60dp", "orientation", "horizontal"),
			new Widget("Frame", "FrameLayout", "frame", "layout_width", "match_parent", "layout_height", "100dp"),
			new Widget("Relative", "RelativeLayout", "relative", "layout_width", "match_parent", "layout_height", "100dp"),
			new Widget("Scroll (V)", "ScrollView", "scroll", "layout_width", "match_parent", "layout_height", "200dp"),
			new Widget("Scroll (H)", "HorizontalScrollView", "hscroll", "layout_width", "match_parent", "layout_height", "100dp"),
			new Widget("CardView", "androidx.cardview.widget.CardView", "card", "layout_width", "match_parent", "layout_height", "100dp"),
	};
	private static final Widget[] WIDGETS = {
			new Widget("TextView", "TextView", "textview", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "TextView"),
			new Widget("EditText", "EditText", "edittext", "layout_width", "match_parent", "layout_height", "wrap_content", "hint", "Enter text"),
			new Widget("Button", "Button", "button", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "Button"),
			new Widget("ImageView", "ImageView", "imageview", "layout_width", "100dp", "layout_height", "100dp", "scaleType", "centerCrop"),
			new Widget("CheckBox", "CheckBox", "checkbox", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "CheckBox"),
			new Widget("Switch", "Switch", "switch", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "Switch"),
			new Widget("RadioButton", "RadioButton", "radiobutton", "layout_width", "wrap_content", "layout_height", "wrap_content", "text", "RadioButton"),
			new Widget("ProgressBar", "ProgressBar", "progressbar", "layout_width", "wrap_content", "layout_height", "wrap_content"),
			new Widget("SeekBar", "SeekBar", "seekbar", "layout_width", "match_parent", "layout_height", "wrap_content"),
			new Widget("Divider", "View", "divider", "layout_width", "match_parent", "layout_height", "1dp", "background", "#CCCCCC"),
	};

	private static final String[] COMMON = {"id", "layout_width", "layout_height", "layout_margin", "padding", "background", "gravity", "layout_gravity", "layout_weight", "visibility"};
	private static final String[] TEXTY = {"text", "textSize", "textColor", "textStyle", "hint"};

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

	private XmlDoc doc;
	private String lastText = "";
	private boolean editable;
	private ArrayList<XmlDoc.Node> elems = new ArrayList<XmlDoc.Node>();
	private final ArrayList<String> undo = new ArrayList<String>();
	private final ArrayList<String> redo = new ArrayList<String>();

	private final ScrollView scroll;
	private final FrameLayout content;
	private final Overlay overlay;
	private final TextView info;
	private View rendered;
	private XmlDoc.Node selected;

	private XmlDoc.Node dragNode;
	private Widget dragWidget;
	private Drop drop = new Drop();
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
		setOrientation(VERTICAL);
		setBackgroundColor(th.bar);

		// ---- palette strip
		HorizontalScrollView strip = new HorizontalScrollView(c);
		strip.setHorizontalScrollBarEnabled(false);
		LinearLayout row = new LinearLayout(c);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(dp(6), dp(4), dp(6), dp(4));
		TextView back = chip("◀ Preview");
		back.setOnClickListener(v -> host.closeDesigner());
		row.addView(back, rowLp());
		row.addView(label("Layouts"), rowLp());
		for (Widget w : LAYOUTS) row.addView(widgetChip(w), rowLp());
		row.addView(label("Widgets"), rowLp());
		for (Widget w : WIDGETS) row.addView(widgetChip(w), rowLp());
		strip.addView(row);
		addView(strip, new LayoutParams(-1, -2));

		// ---- canvas
		scroll = new ScrollView(c);
		scroll.setFillViewport(true);
		content = new FrameLayout(c);
		content.setBackgroundColor(Color.WHITE);
		scroll.addView(content, new ScrollView.LayoutParams(-1, -1));
		overlay = new Overlay(c);
		content.setOnDragListener((v, e) -> onDrag(e));
		final GestureDetector gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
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
		addView(scroll, new LayoutParams(-1, 0, 1f));

		// ---- selection bar
		HorizontalScrollView bar = new HorizontalScrollView(c);
		bar.setHorizontalScrollBarEnabled(false);
		LinearLayout br = new LinearLayout(c);
		br.setGravity(Gravity.CENTER_VERTICAL);
		br.setPadding(dp(6), dp(4), dp(6), dp(4));
		info = new TextView(c);
		info.setTextColor(th.muted);
		info.setTextSize(12);
		info.setSingleLine(true);
		info.setEllipsize(TextUtils.TruncateAt.END);
		info.setMinWidth(dp(120));
		info.setMaxWidth(dp(190));
		br.addView(info, rowLp());
		br.addView(action("Undo", v -> doUndo()), rowLp());
		br.addView(action("Redo", v -> doRedo()), rowLp());
		br.addView(action("Edit", v -> showProps()), rowLp());
		br.addView(action("Up", v -> moveSelected(-1)), rowLp());
		br.addView(action("Down", v -> moveSelected(1)), rowLp());
		br.addView(action("Copy", v -> duplicateSelected()), rowLp());
		br.addView(action("Parent", v -> selectParent()), rowLp());
		br.addView(action("Delete", v -> deleteSelected()), rowLp());
		bar.addView(br);
		addView(bar, new LayoutParams(-1, -2));
		updateBar();
	}

	// ------------------------------------------------------------------ public

	/** First load, or the user switched to another file. */
	void load(String text) {
		undo.clear();
		redo.clear();
		selected = null;
		setText(text);
	}

	/** True when the code editor still holds what the designer last wrote. */
	boolean matches(String editorText) {
		return norm(editorText).equals(norm(lastText));
	}

	/** The code was edited by hand (or by the AI): show it. */
	void sync(String text) {
		if (matches(text)) return;
		if (lastText.length() > 0) {
			undo.add(lastText);
			redo.clear();
		}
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
			showError("The XML has an error, so the design can't be drawn:\n" + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			return;
		}
		editable = !doc.lossy && XmlDoc.looksLikeLayout(doc.root.tag, host.file() == null ? "" : host.file().getPath());
		if (selected != null) selected = null;
		render(text);
		updateBar();
		if (doc.lossy) host.toast("This file has text inside elements, so it is read-only in the designer");
	}

	// ------------------------------------------------------------------ drawing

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
		content.addView(rendered, new FrameLayout.LayoutParams(-1, -2));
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
		selected = n == null ? doc.root : n;
		refreshSelection();
		updateBar();
	}

	private void selectParent() {
		if (selected != null && selected.parent != null) {
			selected = selected.parent;
			refreshSelection();
			updateBar();
		}
	}

	private void updateBar() {
		if (selected == null) {
			info.setText(doc == null ? "No layout" : (editable ? "Tap to select, long-press to move" : "Read-only"));
			return;
		}
		String id = selected.attrs.get("android:id");
		info.setText(selected.shortTag() + (id != null && id.indexOf('/') > 0 ? "  " + id.substring(id.indexOf('/') + 1) : ""));
	}

	// ------------------------------------------------------------------ dragging

	private void beginMove(float x, float y) {
		if (!editable || doc == null || rendered == null) return;
		View v = hit(rendered, x - rendered.getLeft(), y - rendered.getTop());
		XmlDoc.Node n = v == null ? null : nodeOf(v);
		if (n == null || n == doc.root) return;
		selected = n;
		refreshSelection();
		updateBar();
		dragNode = n;
		dragWidget = null;
		performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
		startDragOn(v);
	}

	private void startWidgetDrag(View chip, Widget w) {
		if (!editable) {
			host.toast("Open a layout file to use the designer");
			return;
		}
		dragNode = null;
		dragWidget = w;
		startDragOn(chip);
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
				drop = computeDrop(e.getX(), e.getY());
				overlay.setDrop(drop);
				edgeScroll(e.getY() - scroll.getScrollY());
				return true;
			case DragEvent.ACTION_DROP:
				drop = computeDrop(e.getX(), e.getY());
				performDrop(drop);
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
			commit(n);
		} else if (dragWidget != null) {
			XmlDoc.Node n = newNode(dragWidget);
			doc.insert(d.parent, d.index, n);
			commit(n);
		}
	}

	private XmlDoc.Node newNode(Widget w) {
		XmlDoc.Node n = new XmlDoc.Node(w.tag);
		n.attrs.put("android:id", "@+id/" + doc.uniqueId(w.idBase));
		for (int i = 0; i + 1 < w.attrs.length; i += 2) n.attrs.put("android:" + w.attrs[i], w.attrs[i + 1]);
		return n;
	}

	/** Tap on a palette chip: add the widget inside the selected container, after the selected widget, or at the end of the root. */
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
			host.toast("Select a layout first, or drag the widget onto the canvas");
			return;
		}
		XmlDoc.Node n = newNode(w);
		doc.insert(parent, index, n);
		commit(n);
	}

	// ------------------------------------------------------------------ changing the file

	/** Writes the tree into the code editor and draws it again. */
	private void commit(XmlDoc.Node newSelection) {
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
		updateBar();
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
		updateBar();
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
		commit(parent);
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
		commit(c);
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
		doc.remove(n);
		int at = n.parent == null ? sibs.indexOf(other) : sibs.indexOf(other);
		XmlDoc.Node parent = other.parent;
		doc.insert(parent, dir < 0 ? at : at + 1, n);
		commit(n);
	}

	// ------------------------------------------------------------------ properties

	private static final class Row {
		final String key;
		final EditText edit;

		Row(String key, EditText edit) {
			this.key = key;
			this.edit = edit;
		}
	}

	private void showProps() {
		if (!needSelection()) return;
		final XmlDoc.Node n = selected;
		String t = n.shortTag();
		ArrayList<String> names = new ArrayList<String>(Arrays.asList(COMMON));
		if (t.equals("TextView") || t.equals("Button") || t.equals("EditText") || t.equals("CheckBox") || t.equals("Switch") || t.equals("RadioButton") || t.endsWith("Button"))
			names.addAll(Arrays.asList(TEXTY));
		if (t.equals("EditText")) names.add("inputType");
		if (t.equals("LinearLayout")) names.add("orientation");
		if (t.equals("ImageView")) names.addAll(Arrays.asList("src", "scaleType", "contentDescription"));

		LinearLayout box = new LinearLayout(ctx);
		box.setOrientation(VERTICAL);
		box.setPadding(dp(18), dp(8), dp(18), dp(8));
		final ArrayList<Row> rows = new ArrayList<Row>();
		LinkedHashMap<String, String> known = new LinkedHashMap<String, String>();
		for (String nm : names) known.put("android:" + nm, nm);
		for (Map.Entry<String, String> e : known.entrySet()) {
			String v = n.attrs.get(e.getKey());
			rows.add(addRow(box, e.getValue(), e.getKey(), v == null ? "" : v));
		}
		for (Map.Entry<String, String> e : n.attrs.entrySet()) {
			if (e.getKey().startsWith("xmlns") || known.containsKey(e.getKey())) continue;
			rows.add(addRow(box, e.getKey(), e.getKey(), e.getValue()));
		}
		final EditText newName = field("Add attribute, e.g. alpha or app:cornerRadius", "");
		final EditText newVal = field("value", "");
		TextView add = label("Another attribute");
		box.addView(add);
		box.addView(newName);
		box.addView(newVal);
		ScrollView sv = new ScrollView(ctx);
		sv.addView(box);
		host.dialog(t + " properties").setView(sv).setPositiveButton("Apply", (d, w) -> {
			boolean changed = false;
			for (Row r : rows) changed |= setAttr(n, r.key, r.edit.getText().toString());
			String nn = newName.getText().toString().trim();
			if (nn.length() > 0) {
				String key = nn.indexOf(':') >= 0 ? nn : "android:" + nn;
				changed |= setAttr(n, key, newVal.getText().toString());
			}
			if (changed) commit(n);
		}).setNegativeButton("Cancel", null).show();
	}

	private Row addRow(LinearLayout box, String label, String key, String value) {
		box.addView(label(label));
		EditText e = field("", value);
		box.addView(e);
		return new Row(key, e);
	}

	/** Returns true when the attribute changed. Empty removes it; plain numbers get a unit. */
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

	// ------------------------------------------------------------------ small views

	private int dp(int v) {
		return (int) (v * density + 0.5f);
	}

	private LinearLayout.LayoutParams rowLp() {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
		lp.rightMargin = dp(6);
		return lp;
	}

	private TextView chip(String text) {
		TextView t = new TextView(ctx);
		t.setText(text);
		t.setTextColor(th.fg);
		t.setTextSize(12);
		t.setSingleLine(true);
		t.setPadding(dp(11), dp(7), dp(11), dp(7));
		GradientDrawable g = new GradientDrawable();
		g.setCornerRadius(dp(14));
		g.setColor((th.fg & 0x00FFFFFF) | 0x22000000);
		t.setBackground(g);
		return t;
	}

	private TextView action(String text, View.OnClickListener l) {
		TextView t = chip(text);
		t.setOnClickListener(l);
		return t;
	}

	private TextView label(String text) {
		TextView t = new TextView(ctx);
		t.setText(text);
		t.setTextColor(th.muted);
		t.setTextSize(11);
		t.setPadding(dp(2), dp(6), dp(2), dp(2));
		return t;
	}

	private EditText field(String hint, String value) {
		EditText e = new EditText(ctx);
		e.setHint(hint);
		e.setHintTextColor(th.muted);
		e.setTextColor(th.fg);
		e.setTextSize(14);
		e.setSingleLine(true);
		e.setText(value);
		return e;
	}

	private TextView widgetChip(final Widget w) {
		TextView t = chip(w.label);
		t.setOnClickListener(v -> addTapped(w));
		t.setOnLongClickListener(v -> {
			startWidgetDrag(v, w);
			return true;
		});
		return t;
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
}
