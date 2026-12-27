package com.pockide.environment;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.StringReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import android.animation.LayoutTransition;
import java.util.regex.*;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.TextWatcher;
import android.text.Editable;

final class XmlDesigner extends ContextWrapper {
    /** What the designer needs from the app: the layout text, where to put the result, and a way to close. */
    interface Host {
        String text();
        java.io.File file();
        /** Puts the new XML into the code editor. */
        void apply(String xml);
        void close();
    }
    final Activity act; final Host host;
    String fileName = "layout.xml"; boolean decl = true; String applied = ""; View pageView; long blockedAt;
    LinkedHashMap<String,String> docNs = new LinkedHashMap<String,String>(), nsSeen = new LinkedHashMap<String,String>();

    XmlDesigner(Activity act, Host host) { super(act); this.act = act; this.host = host; }
    /** The whole designer screen. Build it once and show it in a full-screen dialog. */
    View view() { if (pageView == null) pageView = build(host.text()); return pageView; }
    android.content.SharedPreferences getPreferences(int mode) { return getSharedPreferences("xml_designer", 0); }
    void finish() { closing(); }
    /** Back key: leaves full-screen first, then closes. Always handled. */
    void back() { if (full) { full = false; chrome(); } else closing(); }
    void closing() {
        if (mode.equals("Code") && !code.getText().toString().equals(xml(root))) {
            if (!leaveCode()) {
                if (System.currentTimeMillis() - blockedAt < 3000) { host.close(); return; }
                blockedAt = System.currentTimeMillis();
                toast("Code e XML vul ache. Thik korun, na hole abar chaple code change bad diye bondho hobe"); return;
            }
            render();
        }
        host.close();
    }
    /** Writes the layout into the code editor, but only when it really changed. */
    void syncHost() {
        if (root == null) return;
        String x = xml(root);
        if (x.equals(applied)) return;
        applied = x; host.apply(x);
    }

    static class Node {
        String tag; Node parent;
        ArrayList<String> notes = new ArrayList<String>(), tail = new ArrayList<String>();
        LinkedHashMap<String,String> a = new LinkedHashMap<String,String>();
        ArrayList<Node> kids = new ArrayList<Node>();
        Node(String t) { tag = t; }
        String get(String k, String d) { String v = a.get("android:" + k); return v == null ? d : v; }
        boolean group() { return tag.endsWith("Layout") || tag.endsWith("ScrollView") || !kids.isEmpty(); }
        boolean full() { return tag.endsWith("ScrollView") && !kids.isEmpty(); }
    }
    static final String[][] CARDS = {
        {"Button","Button","Tap","PI"},{"Text","TextView","Label","PI"},{"Input","EditText","Field","PI"},{"Image","ImageView","Media","PM"},
        {"Card","Card","Container","PL"},{"Column","LinearLayout (V)","Layout","L"},{"Row","LinearLayout (H)","Layout","L"},{"Frame","FrameLayout","Stack","L"},
        {"Scroll","ScrollView","Layout","L"},{"Check","CheckBox","Toggle","I"},{"Switch","Switch","Toggle","I"},{"Seek","SeekBar","Slider","I"},{"Loader","ProgressBar","Media","M"},{"New","View","Custom","P"}};
    static final String[] PROPS = {"#Identity","ID","Parent","#Dimensions","Width","Height","#Margin & padding","Padding","Margin","#Gravity","Gravity","Layout Gravity","#Typography","Text","Text Size","Text Style","Text Color","#Background","Background","Bg Color","Alpha","#Visibility & access","Visibility","Description","#Transform","Rotate","Translation","Scale","#Advanced","Inject","Events","Delete"};
    static final int INDIGO = 0xFF3461E0, INK = 0xFF172033, LINE = 0xFFE2E8F0;

    Node root, selected, dragged;
    LinearLayout canvas, cards, drawer, sheet, quick, modes;
    FrameLayout stage, phone; ScrollView scroller, side; LinearLayout codeBox, suggest, pills; EditText code; TextView tip, trash, check; float fit = 1f; String prop = ""; TextView status, when; LinearLayout blocks, stack; String event = ""; int moving = -1; View hint;
    final ArrayList<String> undo = new ArrayList<String>(), redo = new ArrayList<String>();
    final HashMap<Node,View> views = new HashMap<Node,View>();
    boolean live; String mode = "Design", cat = "P", query = ""; float zoom = 1f;
    int hx, hy, ml, mt, rl, rt; View guideY; Runnable hold;
    Node dropTo, sizing; int dropAt, rw, rh, typed = -1; View ghost; float lx, ly, rx, ry; boolean fixing;

    View build(String initial) {
        fileName = host.file() == null ? "layout.xml" : host.file().getName();
        decl = initial.trim().startsWith("<?xml");
        LinearLayout page = box(1); page.setBackgroundColor(0xFFFFFFFF);
        LinearLayout top = row(); final TextView back = label("\u2190", 24, INK); back.setPadding(dp(4), 0, dp(10), 0); top.addView(back);
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (full) { full = false; chrome(); } else finish(); } });
        TextView logo = label("P", 30, INDIGO); logo.setTypeface(null, 3); top.addView(logo);
        TextView title = label("PocketSyntax\nVisual Designer", 12, 0xFF9CA3AF); SpannableString ts = new SpannableString(title.getText());
        ts.setSpan(new android.text.style.RelativeSizeSpan(1.35f), 0, 12, 0); ts.setSpan(new ForegroundColorSpan(INK), 0, 12, 0); ts.setSpan(new android.text.style.StyleSpan(1), 0, 12, 0); title.setText(ts); title.setPadding(dp(8), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        for (String k : new String[]{"\u21B6","\u21B7","Save","\u22EE"}) chip(top, k, false);
        add(page, top, -2, 4); header = top;
        modes = row(); add(page, modes, -2, 6);
        
        status = label("", 12, 0xFF9CA3AF); status.setGravity(Gravity.CENTER); page.addView(status);

        stage = new FrameLayout(this); stage.setBackground(dots());
        LinearLayout body = row(); body.setPadding(0, 0, 0, 0); LinearLayout column = box(1);
        canvasBar = row(); column.addView(canvasBar); column.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(column, new LinearLayout.LayoutParams(0, -1, 1)); page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1)); this.body = body;

        phone = new FrameLayout(this); phone.setElevation(dp(2));
        LinearLayout inner = box(1); inner.setBackgroundColor(Color.WHITE);
        TextView appBar = label("\u2630   My App                      \u22EE", 16, Color.WHITE); appBar.setSingleLine();
        appBar.setPadding(dp(14), dp(16), dp(10), dp(16));
        appBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF3461E0, 0xFF3461E0}));
        inner.addView(appBar);
        scroller = new ScrollView(this); scroller.setFillViewport(true); canvas = box(1); scroller.addView(canvas);
        inner.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1)); phone.addView(inner);
        stage.addView(phone, new FrameLayout.LayoutParams(dp(devW), dp(devH), Gravity.CENTER));
        stage.addOnLayoutChangeListener(new View.OnLayoutChangeListener() { public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) { fit(); } });
        buildEditor();
        buildBlocks();
        hint = new View(this); hint.setBackground(round(0xFF10B981, 3, 0)); hint.setElevation(dp(12)); hideHint();
        stage.addView(hint, new FrameLayout.LayoutParams(1, 1));
        tip = label("", 12, Color.WHITE); tip.setBackground(round(0xF0101828, 14, 0)); tip.setPadding(dp(10), dp(6), dp(10), dp(6)); tip.setElevation(dp(13)); tip.setVisibility(View.GONE); stage.addView(tip, new FrameLayout.LayoutParams(-2, -2));
        trash = label("Drop here to delete", 13, Color.WHITE); trash.setGravity(Gravity.CENTER); trash.setBackground(round(0xEEDC2626, 18, 0)); trash.setElevation(dp(13)); trash.setVisibility(View.GONE);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, dp(52), Gravity.BOTTOM); tp.setMargins(dp(10), 0, dp(10), dp(8)); stage.addView(trash, tp);
        trash.setOnDragListener(new View.OnDragListener() { public boolean onDrag(View v, DragEvent e) {
            if (e.getAction() == DragEvent.ACTION_DRAG_ENTERED) { hideHint(); v.setScaleY(1.15f); } else v.setScaleY(1f);
            if (e.getAction() == DragEvent.ACTION_DROP && dragged != null && dragged.parent != null) { snapshot(); dragged.parent.kids.remove(dragged); selected = null; dragged = null; render(); }
            return true; } });
        stage.setOnDragListener(new View.OnDragListener() { public boolean onDrag(View v, DragEvent e) {
            if (e.getAction() == DragEvent.ACTION_DRAG_ENDED) stage.post(new Runnable() { public void run() { endDrag(); } });
            return e.getAction() != DragEvent.ACTION_DROP; } });
        quick = row(); quick.setBackground(round(0xFFFFFFFF, 20, LINE)); quick.setElevation(dp(10));
        for (String k : new String[]{"Copy","Props","\u2715"}) chip(quick, k, false);
        stage.addView(quick, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        side = new ScrollView(this); side.setBackgroundColor(0xFFFFFFFF); side.setElevation(dp(16)); drawer = box(1); drawer.setPadding(dp(12), dp(6), dp(12), dp(10)); side.addView(drawer);
        stage.addView(side, new FrameLayout.LayoutParams(-1, dp(260), Gravity.BOTTOM));
        library = box(1); library.setBackgroundColor(0xFFFFFFFF); library.setClickable(true);
        EditText search = new EditText(this); search.setHint("Search"); search.setSingleLine(); search.setTextSize(13); search.setTextColor(INK); search.setHintTextColor(0xFF8A90A0); library.addView(search);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) { query = c.toString().toLowerCase(Locale.US); palette(); }
            public void afterTextChanged(Editable e) {} });
        ScrollView ls = new ScrollView(this); cards = box(1); cards.setPadding(dp(8), 0, dp(8), dp(12)); ls.addView(cards); library.addView(ls, new LinearLayout.LayoutParams(-1, 0, 1));
        body.addView(library, 0, new LinearLayout.LayoutParams(dp(128), -1));
        bottom = row(); bottom.setPadding(dp(8), dp(8), dp(8), dp(8)); page.addView(bottom);
        try { root = parse(initial); docNs = new LinkedHashMap<String,String>(nsSeen); }
        catch (Exception e) { root = create("LinearLayout (V)"); root.a.put("android:layout_height", "match_parent"); }
        applied = xml(root);
        palette(); render();
        return page;
    }
    LinearLayout box(int o) { LinearLayout l = new LinearLayout(this); l.setOrientation(o); return l; }
    LinearLayout row() { LinearLayout l = box(0); l.setGravity(Gravity.CENTER_VERTICAL); l.setPadding(dp(6), dp(4), dp(6), dp(4)); return l; }
    HorizontalScrollView scrollX(View v) { HorizontalScrollView h = new HorizontalScrollView(this); h.setHorizontalScrollBarEnabled(false); h.addView(v); return h; }
    void add(LinearLayout to, View v, int h, int m) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, h); p.setMargins(dp(m), dp(m), dp(m), 0); to.addView(v, p); }
    void full(FrameLayout to, View v, int m) { FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -1); p.setMargins(dp(m), dp(m), dp(m), dp(m)); to.addView(v, p); }
    TextView label(String s, int size, int color) { TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color); return t; }
    GradientDrawable round(int fill, int r, int stroke) { GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(dp(r > 30 ? r : Math.min(r, 10))); if (stroke != 0) g.setStroke(dp(1), stroke); return g; }
    TextView chip(LinearLayout to, final String k, boolean on) {
        TextView t = label(k, 13, on ? Color.WHITE : INK); t.setGravity(Gravity.CENTER); t.setPadding(dp(11), dp(8), dp(11), dp(8));
        t.setBackground(round(k.contains("Run") || k.contains("Stop") || k.contains("Preview") ? 0xFF3461E0 : on ? INDIGO : 0xFFF1F4F9, 18, 0));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.setMargins(dp(2), 0, dp(2), 0); to.addView(t, p);
        boolean bare = k.equals("Props") || k.equals("\u21B6") || k.equals("\u21B7") || k.equals("Save") || k.equals("\u22EE") || k.equals("Up") || k.equals("Down") || k.equals("Copy") || k.equals("\u2715");
        if (bare) { t.setText(""); t.setContentDescription(k); icon(t, k, k.equals("\u2715") ? 0xFFDC2626 : INK, 0); }
        t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (k.contains("Run") || k.contains("Stop") || k.contains("Preview")) { if (!leaveCode()) return; mode = "Design"; live = !live; ((TextView) v).setText(live ? "\u25A0 Stop" : "\u25B6 Preview"); render(); }
            else action(k); } });
        return t;
    }
    android.graphics.drawable.Drawable dots() {
        Bitmap b = Bitmap.createBitmap(dp(18), dp(18), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(1); p.setColor(0xFFD5DAE4); new Canvas(b).drawCircle(dp(9), dp(9), dp(1), p);
        BitmapDrawable d = new BitmapDrawable(getResources(), b); d.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT); return d;
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    Node create(String label) {
        Node n = new Node(label.split(" ")[0]);
        boolean group = n.group();
        n.a.put("android:layout_width", group || n.tag.equals("SeekBar") ? "match_parent" : "wrap_content");
        n.a.put("android:layout_height", "wrap_content");
        if (n.tag.equals("LinearLayout")) n.a.put("android:orientation", label.endsWith("(H)") ? "horizontal" : "vertical");
        if (n.tag.matches("TextView|Button|CheckBox|Switch")) n.a.put("android:text", n.tag);
        if (n.tag.equals("EditText")) n.a.put("android:hint", "Type here");
        if (n.tag.equals("View")) { n.a.put("android:layout_width", "48dp"); n.a.put("android:layout_height", "48dp"); n.a.put("android:background", "#CCCCCC"); }
        return n;
    }

    static final String[][] ITEMS = {
        {"Layouts","Linear(H)","LinearLayout (H)","row","Row"},{"Layouts","Linear(V)","LinearLayout (V)","column","Column"},{"Layouts","Scroll(H)","HorizontalScrollView","sideways","Width"},{"Layouts","FrameLayout","FrameLayout","Overlap views","Frame"},{"Layouts","Scroll(V)","ScrollView","Scrolls one child","Scroll"},
        {"Widgets","TextView","TextView","Label","Text"},{"Widgets","Button","Button","Tap action","Button"},{"Widgets","EditText","EditText","Text input","Input"},{"Widgets","ImageView","ImageView","Picture","Image"},{"Widgets","CheckBox","CheckBox","Toggle","Check"},{"Widgets","RadioButton","RadioButton","Single choice","Check"},{"Widgets","Switch","Switch","On / off","Switch"},{"Widgets","SeekBar","SeekBar","Slider","Seek"},{"Widgets","ProgressBar","ProgressBar","Loading","Loader"},{"Widgets","Card","Card","Raised container","Card"},
        {"Other","Space","Space","Empty gap","Margin"},{"Other","Divider","Divider","Thin line","Width"},{"Other","View","View","Plain block","New"}};
    final HashSet<String> closed = new HashSet<String>(); LinearLayout library, toolbar; boolean props;
    void palette() {
        cards.removeAllViews(); String section = "";
        TextView make = label("+ Create widget", 12, INDIGO); make.setGravity(Gravity.CENTER); make.setPadding(0, dp(12), 0, dp(12));
        GradientDrawable dash = new GradientDrawable(); dash.setStroke(dp(1), 0xFF9BB8F5, dp(5), dp(4)); dash.setCornerRadius(dp(8)); make.setBackground(dash); add(cards, make, -2, 2);
        make.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (!ready()) return;
            if (selected == null || selected == root) { templates(); return; }
            try { edit(7); } catch (Exception e) { toast("Could not save widget"); } } });
        for (final String[] c : ITEMS) {
            if (query.length() > 0 && !(c[1] + " " + c[3]).toLowerCase(Locale.US).contains(query)) continue;
            if (!c[0].equals(section)) {
                section = c[0]; final String name = section;
                TextView h = label((closed.contains(name) ? "\u25B8 " : "\u25BE ") + name, 12, INDIGO); h.setPadding(dp(6), dp(12), 0, dp(6)); cards.addView(h);
                h.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (!closed.remove(name)) closed.add(name); palette(); } });
            }
            if (query.length() == 0 && closed.contains(section)) continue;
            TextView t = label(c[1], 12, INK); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); t.setPadding(dp(10), dp(8), dp(8), dp(8)); t.setGravity(Gravity.CENTER_VERTICAL); t.setBackground(round(0xFFF1F4F9, 8, 0)); icon(t, c[4], 0xFF475569, 0); t.setCompoundDrawablePadding(dp(8)); t.setPadding(dp(8), dp(11), dp(4), dp(11));
            add(cards, t, -2, 2);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (!ready()) return;
                Node to = selected == null ? root : selected;
                if (!to.group() || to.full()) to = to.parent == null ? root : to.parent;
                insert(make(c[2]), to, to.kids.size()); } });
            t.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) {
                if (!ready()) return true; dragged = make(c[2]); drag(v); return true; } });
        }
    }
    void showProps() { side.setVisibility(props && mode.equals("Design") && !live ? View.VISIBLE : View.GONE); fit(); }
    View header; LinearLayout body, canvasBar, bottom; boolean full, grid, snapOn = true;
    TextView button(LinearLayout to, String text, int fg, int bg, float weight, final Runnable run) {
        TextView t = label(text, 14, fg); t.setGravity(Gravity.CENTER); t.setPadding(dp(12), dp(9), dp(12), dp(9)); if (bg != 0) t.setBackground(round(bg, 8, 0));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(weight > 0 ? 0 : -2, -2, weight); p.setMargins(dp(2), 0, dp(2), 0); to.addView(t, p);
        t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { run.run(); } }); return t;
    }
    void chrome() {
        boolean editing = mode.equals("Design") && !live;
        header.setVisibility(full ? View.GONE : View.VISIBLE); modes.setVisibility(full ? View.GONE : View.VISIBLE); bottom.setVisibility(full ? View.GONE : View.VISIBLE);
        library.setVisibility(editing && !full ? View.VISIBLE : View.GONE);
        modes.removeAllViews(); modes.setBackground(round(0xFFF1F4F9, 10, LINE));
        final String[][] tabs = {{"View","Design"},{"Event","Blocks"},{"XML","Code"}};
        for (final String[] tab : tabs) {
            boolean on = tab[1].equals(mode);
            button(modes, tab[0], on ? INDIGO : INK, on ? Color.WHITE : 0, 1, new Runnable() { public void run() { live = false; action(tab[1]); render(); } });
        }
        canvasBar.removeAllViews(); canvasBar.setVisibility(mode.equals("Design") ? View.VISIBLE : View.GONE);
        button(canvasBar, fileName, INK, 0xFFF1F4F9, 0, new Runnable() { public void run() { moreMenu(); } });
        canvasBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        button(canvasBar, "#", grid ? INDIGO : INK, grid ? 0xFFEEF4FF : 0, 0, new Runnable() { public void run() { grid = !grid; render(); } });
        button(canvasBar, "Snap", snapOn ? INDIGO : INK, snapOn ? 0xFFEEF4FF : 0, 0, new Runnable() { public void run() { snapOn = !snapOn; chrome(); } });
        button(canvasBar, Math.round(zoom * 100) + "%", INK, 0xFFF1F4F9, 0, new Runnable() { public void run() { action("Zoom"); chrome(); } });
        button(canvasBar, "\u26F6", INK, 0, 0, new Runnable() { public void run() { full = !full; chrome(); } });
        bottom.removeAllViews();
        button(bottom, fileName + "  \u25BE", INK, 0xFFF1F4F9, 1, new Runnable() { public void run() { moreMenu(); } });
        button(bottom, live ? "\u25A0 Stop" : "\u25B6 Run", Color.WHITE, INDIGO, 0, new Runnable() { public void run() { if (leaveCode()) { mode = "Design"; live = !live; render(); } } });
        button(bottom, "\u2304", INK, 0xFFF1F4F9, 0, new Runnable() { public void run() { moreMenu(); } });
    }
    void moreMenu() {
        final String[] items = {"Properties", "Edit (copy, paste, wrap...)", "Component tree", "Move up", "Move down", "Device", "Check problems", "Save, export, import", "Templates"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            if (w == 0) action("Props"); else if (w == 1) action("Edit"); else if (w == 2) action("Tree"); else if (w == 3) action("Up"); else if (w == 4) action("Down");
            else if (w == 5) deviceMenu(); else if (w == 6) problems(); else if (w == 7) action("\u22EE"); else if (ready()) templates(); } }).show();
    }
    Node make(String kind) {
        if (kind.equals("Divider")) { Node n = create("View"); n.a.put("android:layout_width", "match_parent"); n.a.put("android:layout_height", "1dp"); return n; }
        if (kind.equals("RadioButton")) { Node n = create(kind); n.a.put("android:text", kind); return n; }
        if (!kind.equals("Card")) return create(kind);
        Node n = create("LinearLayout (V)"); n.a.put("android:padding", "16dp"); n.a.put("android:layout_margin", "8dp");
        n.a.put("android:background", "#FFFFFF"); n.a.put("android:elevation", "4dp"); return n;
    }
    boolean ready() { if (live || !mode.equals("Design")) { toast("Design mode e jan"); return false; } return true; }
    boolean leaveCode() {
        if (!mode.equals("Code") || code.getText().toString().equals(xml(root))) return true;
        try { Node n = parse(code.getText().toString()); snapshot(); root = n; selected = null; return true; }
        catch (Exception e) { toast("XML e vul ache: " + e.getMessage()); return false; }
    }

    void saveMenu() {
        final String[] items = {"Apply to editor", "Copy XML", "Paste XML (replace layout)", "Reset layout"};
        new AlertDialog.Builder(this).setTitle("Layout")
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    if (which == 0) { syncHost(); toast("Editor e apply hoyeche"); }
                    else if (which == 1) { ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("xml", xml(root))); toast("XML copy hoyeche"); }
                    else if (which == 2) {
                        try {
                            ClipData c = ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).getPrimaryClip();
                            String t = c == null || c.getItemCount() == 0 ? "" : String.valueOf(c.getItemAt(0).coerceToText(XmlDesigner.this));
                            Node imported = parse(t);
                            snapshot(); root = imported; docNs = new LinkedHashMap<String,String>(nsSeen); selected = null; mode = "Design"; live = false;
                            render(); toast("Layout paste hoyeche");
                        } catch (Exception e) { toast("Clipboard e valid XML nei: " + e.getMessage()); }
                    }
                    else new AlertDialog.Builder(XmlDesigner.this).setTitle("Reset layout?")
                        .setMessage("The current layout will be replaced with a clean vertical layout.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Reset", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface x, int y) {
                                snapshot(); root = create("LinearLayout (V)");
                                root.a.put("android:layout_width", "match_parent");
                                root.a.put("android:layout_height", "match_parent");
                                selected = null; mode = "Design"; live = false; render();
                            }
                        }).show();
                }
            }).show();
    }

    void action(String k) {
        if (k.equals("Design") || k.equals("Blocks") || k.equals("Code")) {
            if (!leaveCode()) return; mode = k; if (k.equals("Blocks") && selected != null && selected != root) event = idOf(selected); if (k.equals("Code")) { code.setText(xml(root)); jumpToSelected(); } render();
        }
        else if (k.equals("Popular") || k.equals("Layout") || k.equals("Input") || k.equals("Media")) { cat = k.substring(0, 1); palette(); }
        else if (k.equals("Edit")) { if (ready()) editMenu(); }
        else if (k.equals("Device")) deviceMenu();
        else if (k.equals("Check")) problems();
        else if (k.equals("Props")) { if (ready()) { props = !props; showProps(); } }
        else if (k.equals("Tree")) { if (ready()) tree(); }
        else if (k.equals("Java")) showJava();
        else if (k.equals("Zoom")) { zoom = zoom > 0.9f ? 0.85f : zoom > 0.75f ? 0.7f : 1f; fit(); quick.setVisibility(View.GONE); toast(Math.round(zoom * 100) + "%"); }
        else if (k.equals("Save")) { if (leaveCode()) saveMenu(); }
        else if (k.equals("\u21B6")) { if (ready()) history(undo, redo); }
        else if (k.equals("\u21B7")) { if (ready()) history(redo, undo); }
        else if (k.equals("\u22EE")) {
            new AlertDialog.Builder(this).setItems(new String[]{"XML copy", "New layout"}, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                if (w == 0) ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("xml", xml(root)));
                else { snapshot(); root = create("LinearLayout (V)"); root.a.put("android:layout_height", "match_parent"); selected = null; mode = "Design"; render(); } } }).show();
        }
        else if (!ready()) return;
        else if (selected == null) toast("Age ekta view select korun");
        else if (!k.equals(prop) && Arrays.asList(PROPS).contains(k) && !k.equals("Delete") && !k.equals("Parent")) { prop = k; select(selected); action(k); }
        else if (k.equals("ID")) ask("android:id");
        else if (k.equals("Parent")) { if (selected.parent != null) select(selected.parent); }
        else if (k.equals("Width")) pick("android:layout_width", new String[]{"match_parent", "wrap_content", "Custom..."});
        else if (k.equals("Height")) pick("android:layout_height", new String[]{"match_parent", "wrap_content", "Custom..."});
        else if (k.equals("Gravity")) pick("android:gravity", new String[]{"center", "center_horizontal", "center_vertical", "start", "end", "bottom"});
        else if (k.equals("Layout Gravity")) pick("android:layout_gravity", new String[]{"center", "center_horizontal", "center_vertical", "start", "end", "bottom"});
        else if (k.equals("Text Style")) pick("android:textStyle", new String[]{"normal", "bold", "italic", "bold|italic"});
        else if (k.equals("Padding")) ask("android:padding");
        else if (k.equals("Margin")) ask("android:layout_margin");
        else if (k.equals("Text")) ask("android:text");
        else if (k.equals("Text Size")) ask("android:textSize");
        else if (k.equals("Text Color")) pick("android:textColor", SWATCHES);
        else if (k.equals("Visibility")) pick("android:visibility", new String[]{"visible", "invisible", "gone"});
        else if (k.equals("Description")) ask("android:contentDescription");
        else if (k.equals("Background")) ask("android:background");
        else if (k.equals("Bg Color")) pick("android:background", SWATCHES);
        else if (k.equals("Alpha")) ask("android:alpha");
        else if (k.equals("Rotate")) ask("android:rotation");
        else if (k.equals("Translation")) pick("", new String[]{"android:translationX", "android:translationY"});
        else if (k.equals("Scale")) pick("", new String[]{"android:scaleX", "android:scaleY"});
        else if (k.equals("Events")) ask("android:onClick");
        else if (k.equals("Inject")) ask("");
        else if (selected == root) toast("Root e eta kora jabe na");
        else {
            Node p = selected.parent; int i = p.kids.indexOf(selected);
            if (k.equals("Delete") || k.equals("\u2715")) { snapshot(); p.kids.remove(i); selected = null; render(); }
            else if (k.equals("Copy")) {
                if (p.full()) { toast("ScrollView te ektai child"); return; }
                try { Node c = parse(xml(selected)); clearIds(c); insert(c, p, i + 1); } catch (Exception e) { toast("Copy failed"); }
            } else {
                int j = i + (k.equals("Up") ? -1 : 1);
                if (j >= 0 && j < p.kids.size()) { snapshot(); Collections.swap(p.kids, i, j); render(); }
            }
        }
    }
    static final String[] SWATCHES = {"#FFFFFF", "#000000", "#E86A17", "#DC2626", "#059669", "#2563EB", "#7C3AED", "#9CA3AF", "Custom..."};
    void pick(final String key, final String[] items) {
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            if (key.length() == 0) ask(items[w]);
            else if (items[w].equals("Custom...")) ask(key);
            else { snapshot(); for (Node q : targets()) q.a.put(key, items[w]); render(); } } }).show();
    }
    void ask(final String key) {
        final EditText e = new EditText(this); e.setSingleLine();
        String old = selected.a.get(key); e.setText(old == null ? "" : old);
        e.setHint(key.length() == 0 ? "android:name=value" : "16dp / #4F46E5 / text");
        new AlertDialog.Builder(this).setTitle(key.length() == 0 ? "Inject" : key).setView(e).setNegativeButton("Cancel", null)
            .setPositiveButton("Apply", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                String k = key, v = e.getText().toString();
                if (k.length() == 0) { int at = v.indexOf('='); if (at < 1 || !v.substring(0, at).trim().matches("(android|app|tools):\\w+")) { toast("Format: android:name=value"); return; } k = v.substring(0, at).trim(); v = v.substring(at + 1).trim(); }
                if (k.equals("android:id") && v.length() > 0 && !v.startsWith("@")) v = "@+id/" + v;
                snapshot(); for (Node q : k.equals("android:id") ? Collections.singletonList(selected) : targets()) { if (v.length() == 0) q.a.remove(k); else q.a.put(k, v); } render(); } }).show();
    }

    void render() {
        chrome();
        boolean design = mode.equals("Design");
        phone.setVisibility(design ? View.VISIBLE : View.GONE);
        codeBox.setVisibility(mode.equals("Code") ? View.VISIBLE : View.GONE);
        stage.setPadding(0, 0, 0, 0);
        blocks.setVisibility(mode.equals("Blocks") ? View.VISIBLE : View.GONE);
        showProps();
        views.clear(); canvas.removeAllViews();
        ViewGroup.LayoutParams p = params(root, canvas); if (p.height == -1) ((LinearLayout.LayoutParams) p).weight = 1;
        canvas.setBackgroundColor(dark ? 0xFF121212 : Color.WHITE); canvas.addView(build(root), p);
        select(selected);
        if (Build.VERSION.SDK_INT >= 23) scroller.setForeground(grid && !live ? dots() : null);
        if (mode.equals("Blocks")) showBlocks();
        syncHost();
    }
    void select(Node n) {
        View old = views.get(selected); selected = n; outline(old, false);
        View v = views.get(n); outline(v, true); if (multi) for (Node q : all()) outline(views.get(q), picks.contains(q) || q == n && n == root);
        status.setText(n == null ? "Tap = select  \u2022  Long press = drag" : "Selected: " + n.tag + " " + n.get("id", "").replace("@+id/", ""));
        drawer.removeAllViews(); drawer.addView(label("PROPERTIES", 11, 0xFF9CA3AF));
        for (String k : PROPS) {
            if (k.startsWith("#")) { TextView h = label(k.substring(1), 11, INDIGO); h.setPadding(0, dp(10), 0, dp(2)); drawer.addView(h); continue; }
            if (k.equals("-")) { View line = new View(this); line.setBackgroundColor(LINE); add(drawer, line, dp(1), 4); continue; }
            TextView t = chip(drawer, k, false); t.setGravity(Gravity.START); t.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            boolean on = k.equals(prop); int col = k.equals("Delete") ? 0xFFDC2626 : on ? INDIGO : INK;
            t.setTextSize(11); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); t.setTextColor(col); t.setGravity(Gravity.CENTER_VERTICAL); t.setPadding(dp(6), dp(7), dp(2), dp(7));
            t.setBackground(round(on ? 0xFFEEF4FF : 0xFFF1F4F9, 9, on ? INDIGO : LINE)); ((LinearLayout.LayoutParams) t.getLayoutParams()).topMargin = dp(3); icon(t, k, col, 0);
        }
        quick.setVisibility(View.GONE);
        if (v != null && n != root && !live && mode.equals("Design")) stage.post(new Runnable() { public void run() {
            View x = views.get(selected); if (x == null) return;
            int[] a = new int[2], b = new int[2]; x.getLocationInWindow(a); stage.getLocationInWindow(b);
            quick.setTranslationY(Math.max(0, a[1] - b[1] - dp(46))); quick.setVisibility(View.VISIBLE); } });
    }
    void outline(View v, boolean on) {
        if (v == null || Build.VERSION.SDK_INT < 23) return;
        v.setForeground(live ? null : on ? new Frame(getResources().getDisplayMetrics().density) : null);
    }

    View build(final Node n) {
        final View v;
        if (n.tag.equals("LinearLayout")) v = box(n.get("orientation", "horizontal").equals("vertical") ? 1 : 0);
        else if (n.tag.equals("FrameLayout")) v = new FrameLayout(this);
        else if (n.tag.equals("ScrollView")) v = new ScrollView(this);
        else if (n.tag.equals("HorizontalScrollView")) v = new HorizontalScrollView(this);
        else if (n.group()) v = box(1);
        else if (n.tag.equals("Button")) { v = new Button(this); ((Button) v).setAllCaps(false); }
        else if (n.tag.equals("EditText")) v = new EditText(this);
        else if (n.tag.equals("ImageView")) { v = new ImageView(this); ((ImageView) v).setImageResource(android.R.drawable.ic_menu_gallery); }
        else if (n.tag.equals("RadioButton")) v = new RadioButton(this);
        else if (n.tag.equals("Space")) v = new View(this);
        else if (n.tag.equals("CheckBox")) v = new CheckBox(this);
        else if (n.tag.equals("Switch")) v = new Switch(this);
        else if (n.tag.equals("ProgressBar")) v = new ProgressBar(this);
        else if (n.tag.equals("SeekBar")) v = new SeekBar(this);
        else if (n.tag.equals("View")) v = new View(this);
        else v = new TextView(this);
        views.put(n, v);
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            t.setText(n.get("text", n.tag.matches("TextView|Button|EditText|CheckBox|RadioButton|Switch") ? "" : n.tag));
            t.setHint(n.get("hint", ""));
            float size = number(n.get("textSize", "")); if (size > 0) t.setTextSize(size);
            String st = n.get("textStyle", "");
            if (st.length() > 0) t.setTypeface(null, (st.contains("bold") ? 1 : 0) | (st.contains("italic") ? 2 : 0));
            if (dark) t.setTextColor(0xFFE6E8EE); try { t.setTextColor(Color.parseColor(n.get("textColor", ""))); } catch (Exception ignored) {}
        }
        try { v.setBackgroundColor(Color.parseColor(n.get("background", ""))); } catch (Exception ignored) {}
        String pad = n.get("padding", null);
        if (pad != null || n.a.containsKey("android:paddingLeft") || n.a.containsKey("android:paddingTop") || n.a.containsKey("android:paddingRight") || n.a.containsKey("android:paddingBottom")) {
            String all = pad == null ? "0" : pad;
            v.setPadding(dim(n.get("paddingLeft", all)), dim(n.get("paddingTop", all)), dim(n.get("paddingRight", all)), dim(n.get("paddingBottom", all)));
        }
        if (v instanceof LinearLayout) ((LinearLayout) v).setGravity(gravity(n.get("gravity", "")));
        else if (v instanceof TextView && n.a.containsKey("android:gravity")) ((TextView) v).setGravity(gravity(n.get("gravity", "")));
        v.setAlpha(n.a.containsKey("android:alpha") ? number(n.get("alpha", "1")) : 1);
        v.setRotation(number(n.get("rotation", "0")));
        if (n.a.containsKey("android:scaleX")) v.setScaleX(number(n.get("scaleX", "1")));
        if (n.a.containsKey("android:scaleY")) v.setScaleY(number(n.get("scaleY", "1")));
        v.setTranslationX(dim(n.get("translationX", "0"))); v.setTranslationY(dim(n.get("translationY", "0")));
        v.setElevation(dim(n.get("elevation", "0")));
        if (v instanceof ViewGroup && n.group()) {
            if (!live) { v.setMinimumHeight(dp(48)); v.setMinimumWidth(dp(48)); }
            for (Node k : n.kids) ((ViewGroup) v).addView(build(k), params(k, (ViewGroup) v));
        }
        String vis = n.get("visibility", ""); if (vis.equals("gone") || vis.equals("invisible")) { if (live) v.setVisibility(vis.equals("gone") ? View.GONE : View.INVISIBLE); else v.setAlpha(0.3f); }
        if (live) { if (n.a.containsKey("tools:logic")) v.setOnClickListener(new View.OnClickListener() { public void onClick(View x) { execute(read(n)); } }); return v; }
        outline(v, false);
        final GestureDetector g = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) { if (multi && n != root && !picks.remove(n)) picks.add(n); select(n); return true; }
            @Override public void onLongPress(MotionEvent e) { if (n != root) { dragged = n; drag(v); } } });
        v.setOnTouchListener(new View.OnTouchListener() { public boolean onTouch(View x, MotionEvent e) { if (n == selected && n != root && resize(n, x, e)) return true; g.onTouchEvent(e); return !(x instanceof ScrollView || x instanceof HorizontalScrollView); } });
        v.setOnDragListener(new View.OnDragListener() { public boolean onDrag(View x, DragEvent e) {
            int a = e.getAction();
            if (a == DragEvent.ACTION_DRAG_LOCATION) aim(n, x, e.getX(), e.getY());
            else if (a == DragEvent.ACTION_DROP) { if (dropTo == null) aim(n, x, e.getX(), e.getY()); removeGhost(); if (dropTo != null) moveAll(dropTo, dropAt); dragged = null; hideHint(); }
            
            return true; } });
        return v;
    }
    void drag(View v) { dropTo = null; if (views.get(dragged) != null) views.get(dragged).setAlpha(0.3f); quick.setVisibility(View.GONE); mark(null); if (dragged.parent != null) trash.setVisibility(View.VISIBLE); v.startDrag(ClipData.newPlainText("view", "view"), new View.DragShadowBuilder(v), null, 0); }

    void aim(Node n, View v, float x, float y) {
        if (dragged == null) return;
        int[] w = new int[2]; v.getLocationInWindow(w); float sx = w[0] + x * fit, sy = w[1] + y * fit;
        int[] sc = new int[2]; scroller.getLocationInWindow(sc);
        if (sy < sc[1] + dp(48)) scroller.smoothScrollBy(0, -dp(20)); else if (sy > sc[1] + scroller.getHeight() * fit - dp(48)) scroller.smoothScrollBy(0, dp(20));
        if (dropTo != null && Math.abs(sx - lx) + Math.abs(sy - ly) < dp(12)) return;
        Node to; int i = 0;
        boolean edge = false;
        if (n != root && n.parent != null && !n.parent.full()) { boolean across = isRow(n.parent); float at = across ? x : y, len = across ? v.getWidth() : v.getHeight(), band = Math.min(dp(16), len / 4); edge = at < band || at > len - band; }
        if (n.group() && !edge && !(n.full() && dragged.parent != n)) {
            to = n; ViewGroup g = (ViewGroup) v; boolean row = isRow(n);
            for (int j = 0; j < g.getChildCount(); j++) { View c = g.getChildAt(j); if (c == ghost) continue; if (row ? x < c.getLeft() + c.getWidth() / 2 : y < c.getTop() + c.getHeight() / 2) break; i++; }
        } else {
            to = n.parent; if (to == null) return;
            i = to.kids.indexOf(n) + ((isRow(to) ? x > v.getWidth() / 2 : y > v.getHeight() / 2) ? 1 : 0);
        }
        for (Node p = to; p != null; p = p.parent) if (p == dragged) return;
        if (to == dropTo && i == dropAt) return;
        dropTo = to; dropAt = i; lx = sx; ly = sy;
        removeGhost();
        ViewGroup g = (ViewGroup) views.get(to);
        if (!(g instanceof ScrollView && g.getChildCount() > 0)) {
            HashMap<Node,View> keep = new HashMap<Node,View>(views); boolean was = live; live = true; ghost = build(dragged); live = was; views.clear(); views.putAll(keep);
            ghost.setOnDragListener(new View.OnDragListener() { public boolean onDrag(View x, DragEvent e) {
                if (e.getAction() == DragEvent.ACTION_DROP && dropTo != null && dragged != null) { removeGhost(); moveAll(dropTo, dropAt); dragged = null; hideHint(); }
                return true; } });
            ghost.setAlpha(0.6f);
            if (Build.VERSION.SDK_INT >= 23) { GradientDrawable f = new GradientDrawable(); f.setColor(0x3310B981); f.setStroke(dp(2), 0xFF10B981, dp(6), dp(3)); ghost.setForeground(f); }
            if (g.getLayoutTransition() == null) { LayoutTransition move = new LayoutTransition(); move.setDuration(140); move.disableTransitionType(LayoutTransition.DISAPPEARING); g.setLayoutTransition(move); }
            g.addView(ghost, Math.min(i, g.getChildCount()), params(dragged, g));
        }
        mark(to); stage.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        String trail = "";
        for (Node q = to; q != null; q = q.parent) trail = (q.get("id", "").length() > 0 ? q.get("id", "").replace("@+id/", "") : q.tag.replace("Layout", "")) + (trail.length() > 0 ? " \u203A " + trail : "");
        tip.setText("\u2193 " + trail + "  \u2022  position " + (i + 1)); tip.setTranslationX(dp(8)); tip.setTranslationY(dp(4)); tip.setVisibility(View.VISIBLE);
    }
    // Runs after Android finishes dispatching the drag, so views can be removed safely.
    void endDrag() {
        hideHint(); dragged = null; trash.setVisibility(View.GONE);
        for (View x : views.values()) outline(x, false);
        outline(views.get(selected), true);
    }
    void removeGhost() { if (ghost != null && ghost.getParent() != null) ((ViewGroup) ghost.getParent()).removeView(ghost); ghost = null; }
    boolean resize(Node n, View v, MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            int zx = Math.min(dp(24), v.getWidth() / 4), zy = Math.min(dp(24), v.getHeight() / 4);
            hx = e.getX() < zx ? -1 : e.getX() > v.getWidth() - zx ? 1 : 0;
            hy = e.getY() < zy ? -1 : e.getY() > v.getHeight() - zy ? 1 : 0;
            if (v.getWidth() < dp(72) || v.getHeight() < dp(56)) { boolean corner = e.getX() > v.getWidth() * 0.7f && e.getY() > v.getHeight() * 0.7f; hx = corner ? 1 : 0; hy = hx; }
            if (hx == 0 && hy == 0) return false;
            final Node held = n; final View source = v;
            hold = new Runnable() { public void run() { if (sizing == held) { sizing = null; dragged = held; drag(source); } } };
            v.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            sizing = n; rx = e.getRawX(); ry = e.getRawY(); rw = v.getWidth(); rh = v.getHeight(); ml = m.leftMargin; mt = m.topMargin; rl = v.getLeft(); rt = v.getTop();
            v.getParent().requestDisallowInterceptTouchEvent(true); quick.setVisibility(View.GONE); return true;
        }
        if (sizing != n) return false;
        ViewGroup parent = (ViewGroup) v.getParent(); float d = getResources().getDisplayMetrics().density;
        boolean moved = Math.abs(e.getRawX() - rx) + Math.abs(e.getRawY() - ry) > dp(6);
        int dx = Math.round((e.getRawX() - rx) / fit), dy = Math.round((e.getRawY() - ry) / fit), step = snapOn ? dp(4) : 1;
        dx = Math.round(dx / (float) step) * step; dy = Math.round(dy / (float) step) * step;
        if (hx != 0) { int edge = (hx > 0 ? rl + rw : rl) + dx, to = snap(parent, v, edge, true); guide(parent, to, true); if (to != Integer.MIN_VALUE) dx += to - edge; }
        if (hy != 0) { int edge = (hy > 0 ? rt + rh : rt) + dy, to = snap(parent, v, edge, false); guide(parent, to, false); if (to != Integer.MIN_VALUE) dy += to - edge; }
        int w = Math.max(dp(24), rw + hx * dx), h = Math.max(dp(24), rh + hy * dy);
        int left = hx < 0 ? ml + rw - w : ml, top = hy < 0 ? mt + rh - h : mt;
        if (moved || a != MotionEvent.ACTION_MOVE) v.removeCallbacks(hold);
        if (a == MotionEvent.ACTION_MOVE && moved) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            if (hx != 0) { m.width = w; m.leftMargin = left; }
            if (hy != 0) { m.height = h; m.topMargin = top; }
            v.setLayoutParams(m); status.setText(Math.round(w / d) + " \u00D7 " + Math.round(h / d) + " dp");
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            sizing = null; hideHint();
            if (a == MotionEvent.ACTION_UP && moved) {
                snapshot();
                if (hx != 0) { boolean wide = w >= parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight() - dp(12);
                    n.a.put("android:layout_width", wide ? "match_parent" : Math.round(w / d) + "dp"); if (hx < 0) n.a.put("android:layout_marginLeft", Math.round(left / d) + "dp"); }
                if (hy != 0) { n.a.put("android:layout_height", Math.round(h / d) + "dp"); if (hy < 0) n.a.put("android:layout_marginTop", Math.round(top / d) + "dp"); }
            }
            render();
        }
        return true;
    }
    int snap(ViewGroup p, View self, int edge, boolean x) {
        if (!snapOn) return Integer.MIN_VALUE;
        int size = x ? p.getWidth() : p.getHeight();
        ArrayList<Integer> marks = new ArrayList<Integer>();
        marks.add(x ? p.getPaddingLeft() : p.getPaddingTop()); marks.add(size / 2); marks.add(size - (x ? p.getPaddingRight() : p.getPaddingBottom()));
        for (int i = 0; i < p.getChildCount(); i++) { View c = p.getChildAt(i); if (c != self) { marks.add(x ? c.getLeft() : c.getTop()); marks.add(x ? c.getRight() : c.getBottom()); } }
        for (int m : marks) if (Math.abs(m - edge) <= dp(6)) return m;
        return Integer.MIN_VALUE;
    }
    void guide(ViewGroup p, int at, boolean x) {
        if (guideY == null) { guideY = new View(this); guideY.setElevation(dp(12)); stage.addView(guideY, new FrameLayout.LayoutParams(1, 1)); }
        View line = x ? hint : guideY;
        if (at == Integer.MIN_VALUE) { line.setVisibility(View.GONE); return; }
        int[] a = new int[2], b = new int[2]; p.getLocationInWindow(a); stage.getLocationInWindow(b);
        line.setBackgroundColor(0xFFEC4899);
        line.setLayoutParams(new FrameLayout.LayoutParams(x ? dp(2) : Math.round(p.getWidth() * fit), x ? Math.round(p.getHeight() * fit) : dp(2)));
        line.setTranslationX(a[0] - b[0] + (x ? at * fit : 0)); line.setTranslationY(a[1] - b[1] + (x ? 0 : at * fit)); line.setVisibility(View.VISIBLE);
    }
    void list(Node n, String in, ArrayList<Node> nodes, ArrayList<String> names) {
        nodes.add(n); names.add(in + (n.kids.isEmpty() ? "\u2022 " : "\u25BE ") + n.tag + "  " + n.get("id", "").replace("@+id/", "") + (n == selected ? "  \u2713" : ""));
        for (Node k : n.kids) list(k, in + "     ", nodes, names);
    }
    void tree() {
        final ArrayList<Node> nodes = new ArrayList<Node>(); ArrayList<String> names = new ArrayList<String>(); list(root, "", nodes, names);
        new AlertDialog.Builder(this).setTitle("Component tree").setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { select(nodes.get(w)); } }).show();
    }
    void assist(Editable e) {
        int at = typed; typed = -1;
        if (fixing || at < 0 || at >= e.length()) return;
        char ch = e.charAt(at); String before = e.toString().substring(0, at); fixing = true;
        if (ch == '\n') {
            String line = before.substring(before.lastIndexOf('\n') + 1), pad = line.substring(0, line.length() - line.replaceAll("^ +", "").length()), t = line.trim();
            if (t.endsWith(">") && !t.endsWith("/>") && !t.contains("</")) pad += "    ";
            e.insert(at + 1, pad);
        } else if (ch == '>') {
            Matcher m = Pattern.compile("<([\\w.]*(?:Layout|ScrollView))(?:\\s[^<>]*)?$").matcher(before);
            if (m.find() && !before.endsWith("/")) { e.insert(at + 1, "</" + m.group(1) + ">"); code.setSelection(at + 1); }
        }
        fixing = false;
    }
    String openTag(String s) {
        ArrayList<String> open = new ArrayList<String>(); Matcher m = Pattern.compile("<(/?)([A-Za-z][\\w.]*)[^<>]*?(/?)>").matcher(s);
        while (m.find()) { if (m.group(1).length() > 0) { if (!open.isEmpty()) open.remove(open.size() - 1); } else if (m.group(3).length() == 0) open.add(m.group(2)); }
        return open.isEmpty() ? null : open.get(open.size() - 1);
    }
    void fit() {
        if (stage.getWidth() == 0) return;
        int panel = side.getVisibility() == View.VISIBLE ? side.getLayoutParams().height : 0; phone.setTranslationY(-panel / 2);
        fit = Math.min(stage.getWidth() / (float) dp(devW), (stage.getHeight() - panel) / (float) dp(devH)) * zoom;
        phone.setScaleX(fit); phone.setScaleY(fit);
    }
    void hideHint() { if (guideY != null) guideY.setVisibility(View.GONE); removeGhost(); dropTo = null; if (views.get(dragged) != null) views.get(dragged).setAlpha(1); hint.setVisibility(View.GONE); if (tip != null) tip.setVisibility(View.GONE); }
    void mark(Node target) {
        if (Build.VERSION.SDK_INT < 23) return;
        for (Map.Entry<Node,View> e : views.entrySet()) {
            if (!e.getKey().group()) continue;
            boolean on = e.getKey() == target;
            GradientDrawable g = new GradientDrawable(); g.setColor(on ? 0x2610B981 : 0); g.setStroke(dp(on ? 3 : 1), on ? 0xFF10B981 : 0x993461E0, dp(6), dp(4)); e.getValue().setForeground(g);
        }
    }
    static class Frame extends android.graphics.drawable.Drawable {
        final float d; final Paint p = new Paint(1);
        Frame(float density) { d = density; }
        public void draw(Canvas c) {
            android.graphics.Rect r = getBounds(); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(INDIGO); c.drawRect(r.left + d, r.top + d, r.right - d, r.bottom - d, p);
            for (float x : new float[]{r.left + 5 * d, r.exactCenterX(), r.right - 5 * d}) for (float y : new float[]{r.top + 5 * d, r.exactCenterY(), r.bottom - 5 * d}) { if (x == r.exactCenterX() && y == r.exactCenterY()) continue; if ((r.width() < 72 * d || r.height() < 56 * d) && (x != r.right - 5 * d || y != r.bottom - 5 * d)) continue; p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); c.drawCircle(x, y, 4 * d, p); p.setStyle(Paint.Style.STROKE); p.setColor(INDIGO); c.drawCircle(x, y, 4 * d, p); }
        }
        public void setAlpha(int a) {} public void setColorFilter(ColorFilter f) {} public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
    // icons on a 24x24 grid: each group is a polyline
    static final String BOX = "4,4 20,4 20,20 4,20 4,4", T = "5,6 19,6;12,6 12,19";
    static final String[] ICONS = {"\u21B6","9,5 4,10 9,15;4,10 15,10 20,14 20,19","\u21B7","15,5 20,10 15,15;20,10 9,10 4,14 4,19","Save","4,4 16,4 20,8 20,20 4,20 4,4;8,4 8,9 15,9;8,20 8,14 16,14 16,20","\u22EE","12,5 12,6;12,11.5 12,12.5;12,18 12,19",
        "Props","5,19 8,13 17,4 20,7 11,16 5,19","Copy","9,9 20,9 20,20 9,20 9,9;5,15 4,15 4,4 15,4 15,5","Up","5,14 12,7 19,14","Down","5,10 12,17 19,10","\u2715","6,6 18,18;18,6 6,18","Delete","4,7 20,7;9,7 9,4 15,4 15,7;6,7 7,20 17,20 18,7","ID","5,7 5,17;10,7 10,17 14,17 18,14 18,10 14,7 10,7","Parent","9,4 15,4 15,9 9,9 9,4;12,9 12,13;6,18 6,13 18,13 18,18",
        "Width","3,12 21,12;7,8 3,12 7,16;17,8 21,12 17,16","Height","12,3 12,21;8,7 12,3 16,7;8,17 12,21 16,17","Padding",BOX+";9,9 15,9 15,15 9,15 9,9","Margin","3,8 3,3 8,3;16,3 21,3 21,8;21,16 21,21 16,21;8,21 3,21 3,16;8,8 16,8 16,16 8,16 8,8",
        "Gravity","4,6 20,6;4,12 14,12;4,18 18,18","Layout Gravity",BOX+";12,4 12,20;4,12 20,12","Text",T,"Text Size",T,"Text Style","7,5 14,5 16,9 14,12 7,12;7,12 15,12 17,16 15,19 7,19 7,5","Text Color","6,17 12,4 18,17;8,13 16,13;4,21 20,21",
        "Background",BOX+";5,18 10,12 13,15 16,11 19,15","Bg Color","12,3 19,13 17,19 12,21 7,19 5,13 12,3","Alpha","4,7 20,7;4,17 20,17;9,4 9,10;15,14 15,20","Rotate","19,8 16,5 9,5 5,9 5,15 9,19 15,19 19,15;19,3 19,8 14,8","Translation","4,20 20,4;12,4 20,4 20,12","Scale","5,19 19,5;5,12 5,19 12,19;12,5 19,5 19,12","Inject","5,19 8,13 17,4 20,7 11,16 5,19","Events","13,3 5,14 11,14 10,21 19,10 13,10 13,3",
        "Button","3,6 21,6 21,14 3,14 3,6;12,11 16,21 18,17 21,16 12,11","Input","3,7 21,7 21,17 3,17 3,7;7,9 7,15","Image",BOX+";5,18 10,12 13,15 16,11 19,15","Card","3,5 21,5 21,19 3,19 3,5;3,10 21,10;7,15 13,15","New","12,4 12,20;4,12 20,12",
        "Column",BOX+";4,9 20,9;4,15 20,15","Row",BOX+";9,4 9,20;15,4 15,20","Frame",BOX+";8,8 20,8","Scroll","12,3 12,21;8,7 12,3 16,7;8,17 12,21 16,17","Check",BOX+";7,12 11,16 17,8","Switch","7,7 17,7 21,12 17,17 7,17 3,12 7,7;16,10 16,14","Seek","3,12 21,12;9,8 9,16","Loader","12,3 21,12 12,21 3,12"};
    void icon(TextView t, String name, int color, int place) {
        for (int i = 0; i < ICONS.length; i += 2) {
            if (!ICONS[i].equals(name)) continue;
            int size = dp(place == 1 ? 26 : 16); Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b); c.scale(size / 24f, size / 24f);
            Paint p = new Paint(1); p.setColor(color); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            for (String line : ICONS[i + 1].split(";")) { Path path = new Path(); boolean first = true; for (String xy : line.split(" ")) { String[] q = xy.split(","); float x = Float.parseFloat(q[0]), y = Float.parseFloat(q[1]); if (first) path.moveTo(x, y); else path.lineTo(x, y); first = false; } c.drawPath(path, p); }
            android.graphics.drawable.Drawable d = new BitmapDrawable(getResources(), b); t.setCompoundDrawablePadding(dp(place == 1 ? 3 : 5));
            t.setCompoundDrawablesWithIntrinsicBounds(place == 0 ? d : null, place == 1 ? d : null, null, null);
        }
    }
    static final String[] HINTS = {"<LinearLayout","<FrameLayout","<ScrollView","<TextView","<Button","<EditText","<ImageView","<CheckBox","<Switch","<ProgressBar","<SeekBar","<View","</","/>",
        "android:id=\"@+id/\"","android:layout_width=\"match_parent\"","android:layout_width=\"wrap_content\"","android:layout_height=\"match_parent\"","android:layout_height=\"wrap_content\"","android:layout_weight=\"1\"","android:layout_gravity=\"center\"","android:layout_margin=\"8dp\"","android:padding=\"16dp\"","android:orientation=\"vertical\"","android:orientation=\"horizontal\"","android:gravity=\"center\"",
        "android:text=\"\"","android:hint=\"\"","android:textSize=\"16sp\"","android:textColor=\"#172033\"","android:textStyle=\"bold\"","android:background=\"#FFFFFF\"","android:alpha=\"0.8\"","android:elevation=\"4dp\"","android:rotation=\"0\"","android:onClick=\"\""};
    void buildEditor() {
        codeBox = box(1); codeBox.setBackground(round(0xFF111827, 16, 0)); codeBox.setPadding(dp(8), dp(6), dp(8), dp(6));
        check = label("", 12, 0xFF34D399); codeBox.addView(check); suggest = row(); codeBox.addView(scrollX(suggest));
        code = new EditText(this) {
            final Paint num = new Paint(1);
            @Override protected void onDraw(Canvas c) {
                super.onDraw(c); num.setColor(0xFF64748B); num.setTextSize(getTextSize() * 0.85f);
                for (int i = 0; i < getLineCount(); i++) c.drawText(String.valueOf(i + 1), dp(2), getLineBounds(i, null), num);
            }
        };
        code.setHorizontallyScrolling(true); code.setTypeface(Typeface.MONOSPACE); code.setTextSize(12); code.setTextColor(0xFFE5E7EB); code.setBackgroundColor(0); code.setPadding(dp(28), dp(4), dp(4), dp(4)); code.setGravity(Gravity.TOP);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        codeBox.addView(code, new LinearLayout.LayoutParams(-1, 0, 1)); full(stage, codeBox, 6);
        code.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) { if (!fixing) typed = b == 0 && d == 1 ? a : -1; }
            public void afterTextChanged(Editable e) { assist(e); paint(e); hints(); } });
        code.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hints(); } });
    }
    int tokenStart() { int i = Math.max(0, code.getSelectionStart()); String s = code.getText().toString(); while (i > 0 && " \n\t>\"".indexOf(s.charAt(i - 1)) < 0) i--; return i; }
    void hints() {
        suggest.removeAllViews(); if (code.getSelectionStart() < 0) return;
        String word = code.getText().toString().substring(tokenStart(), code.getSelectionStart()).toLowerCase(Locale.US);
        String before = code.getText().toString().substring(0, tokenStart()); int lt = before.lastIndexOf('<'); boolean inside = lt > before.lastIndexOf('>');
        TextView format = label("Format", 11, Color.WHITE); format.setBackground(round(INDIGO, 10, 0)); format.setPadding(dp(8), dp(6), dp(8), dp(6)); suggest.addView(format);
        format.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { try { code.setText(xml(parse(code.getText().toString()))); } catch (Exception e) { toast("Age XML er vul thik korun"); } } });
        tool("Find", new Runnable() { public void run() { findReplace(); } }); tool("Go to view", new Runnable() { public void run() { goToView(); } });
        ArrayList<String> list = new ArrayList<String>(); String close = openTag(before);
        if (word.startsWith("@")) for (Node q : all()) { String id = q.get("id", ""); if (id.length() > 0) list.add("@id/" + id.substring(id.indexOf('/') + 1)); }
        if (!inside && close != null) list.add("</" + close + ">");
        for (String h : HINTS) {
            boolean attr = h.startsWith("android:"), slash = h.equals("/>");
            if (inside ? (!attr && !slash) || (attr && before.substring(lt).contains(h.substring(0, h.indexOf('=') + 1))) : attr || slash || h.equals("</")) continue;
            list.add(h);
        }
        for (final String h : list) {
            if (suggest.getChildCount() >= 11 || !h.toLowerCase(Locale.US).contains(word)) continue;
            TextView t = label(h.replace("android:", ""), 11, 0xFFC7D2FE); t.setBackground(round(0xFF1F2A44, 10, 0)); t.setPadding(dp(8), dp(6), dp(8), dp(6));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.rightMargin = dp(4); suggest.addView(t, p);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                int a = tokenStart(), b = code.getSelectionStart(); code.getText().replace(a, b, h);
                if (h.endsWith("\"\"") || h.endsWith("/\"")) code.setSelection(a + h.length() - 1); } });
        }
    }
    void paint(Editable e) {
        for (ForegroundColorSpan x : e.getSpans(0, e.length(), ForegroundColorSpan.class)) e.removeSpan(x);
        String[] rx = {"</?[\\w.]+|/?>", "[\\w]+:[\\w]+(?==)", "\"[^\"]*\""}; int[] col = {0xFF60A5FA, 0xFFC4B5FD, 0xFF6EE7B7};
        for (int i = 0; i < 3; i++) { Matcher m = Pattern.compile(rx[i]).matcher(e); while (m.find()) e.setSpan(new ForegroundColorSpan(col[i]), m.start(), m.end(), 33); }
        try { parse(e.toString()); check.setText("\u2713 Valid XML"); check.setTextColor(0xFF34D399); }
        catch (Exception x) { check.setText("\u26A0 " + x.getMessage()); check.setTextColor(0xFFFCA5A5); check.setMaxLines(2); }
    }
    static final String[] KINDS = {"Toast","Set text","Copy text","Show","Hide","Bg color","Clear","Close app"};
    static final int[] TINT = {0xFF7C3AED, 0xFF2563EB, 0xFF0891B2, 0xFF059669, 0xFF64748B, 0xFFDB2777, 0xFFD97706, 0xFFDC2626};
    interface Pick { void on(String value); }
    ArrayList<Node> all() { ArrayList<Node> n = new ArrayList<Node>(); list(root, "", n, new ArrayList<String>()); return n; }
    Node find(String id) { for (Node n : all()) if (id.length() > 0 && n.get("id", "").endsWith("/" + id)) return n; return null; }
    String idOf(Node n) {
        String id = n.get("id", "");
        if (id.length() > 0) return id.substring(id.indexOf('/') + 1);
        int i = 1; String name = n.tag.toLowerCase(Locale.US).replace("layout", ""); while (find(name + i) != null) i++;
        n.a.put("android:id", "@+id/" + name + i); return name + i;
    }
    ArrayList<String[]> read(Node n) {
        ArrayList<String[]> out = new ArrayList<String[]>();
        for (String one : n.a.containsKey("tools:logic") ? n.a.get("tools:logic").split("\u00A6") : new String[0]) { String[] b = one.split("\u00A7", -1); if (b.length == 3 && b[0].matches("[0-7]")) out.add(b); }
        return out;
    }
    void save(Node n, ArrayList<String[]> list) {
        snapshot(); ArrayList<String> out = new ArrayList<String>(); for (String[] b : list) out.add(b[0] + "\u00A7" + b[1] + "\u00A7" + b[2]);
        if (out.isEmpty()) n.a.remove("tools:logic"); else n.a.put("tools:logic", TextUtils.join("\u00A6", out));
        showBlocks();
    }
    TextView block(String s, int color) { TextView t = label(s, 14, Color.WHITE); t.setTypeface(null, 1); t.setBackground(round(color, 10, 0)); t.setPadding(dp(14), dp(11), dp(14), dp(11)); t.setElevation(dp(2)); return t; }
    void buildBlocks() {
        blocks = box(1); blocks.setBackground(round(0xFFFFFFFF, 16, LINE)); blocks.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout head = row(); when = block("", 0xFFE89B0C); head.addView(when, new LinearLayout.LayoutParams(0, -2, 1)); chip(head, "Java", true); blocks.addView(head);
        when.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { pickView("Kon view er event?", new Pick() { public void on(String id) { event = id; showBlocks(); } }); } });
        ScrollView sv = new ScrollView(this); stack = box(1); sv.addView(stack); blocks.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout adds = row();
        for (int i = 0; i < KINDS.length; i++) {
            final int kind = i; TextView t = block("+ " + KINDS[i], TINT[i]);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.rightMargin = dp(6); adds.addView(t, p);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                final Node n = find(event); if (n == null) { toast("Age ekta view add korun"); return; }
                final String[] b = {String.valueOf(kind), "", ""};
                configure(b, new Runnable() { public void run() { ArrayList<String[]> l = read(n); l.add(b); save(n, l); } }); } });
        }
        blocks.addView(scrollX(adds)); full(stage, blocks, 8);
    }
    void showBlocks() {
        if (find(event) == null) { Node first = null; for (Node n : all()) if (n != root && (first == null || n.tag.equals("Button") && !first.tag.equals("Button"))) first = n; event = first == null ? "" : idOf(first); }
        final Node n = find(event); stack.removeAllViews();
        when.setText(n == null ? "Kono view nei" : "When " + event + " clicked  \u25BE");
        if (n == null) return;
        final ArrayList<String[]> l = read(n);
        if (l.isEmpty()) stack.addView(label("\n  Niche theke block add korun", 13, 0xFF9CA3AF));
        for (int i = 0; i < l.size(); i++) {
            final int at = i; final String[] b = l.get(i); int k = Integer.parseInt(b[0]);
            TextView t = block(KINDS[k] + (b[1].length() > 0 ? "  [" + b[1] + "]" : "") + (b[2].length() > 0 ? (k == 2 ? "  from [" + b[2] + "]" : "  \"" + b[2] + "\"") : ""), TINT[k]);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(dp(14), dp(2), 0, 0); stack.addView(t, p);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                new AlertDialog.Builder(XmlDesigner.this).setItems(new String[]{"Edit", "Duplicate", "Delete"}, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    if (w == 0) configure(b, new Runnable() { public void run() { save(n, l); } });
                    else { if (w == 1) l.add(at + 1, b.clone()); else l.remove(at); save(n, l); } } }).show(); } });
            t.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { moving = at; v.startDrag(ClipData.newPlainText("b", "b"), new View.DragShadowBuilder(v), null, 0); return true; } });
            t.setOnDragListener(new View.OnDragListener() { public boolean onDrag(View v, DragEvent e) {
                int a = e.getAction();
                v.setAlpha(a == DragEvent.ACTION_DRAG_ENTERED || a == DragEvent.ACTION_DRAG_LOCATION ? 0.5f : 1f);
                if (a == DragEvent.ACTION_DROP && moving >= 0 && moving < l.size()) { String[] x = l.remove(moving); l.add(at, x); moving = -1; stack.post(new Runnable() { public void run() { save(n, l); } }); }
                return true; } });
        }
    }
    void configure(final String[] b, final Runnable done) {
        final int k = Integer.parseInt(b[0]);
        if (k == 7) { done.run(); return; }
        final Pick value = new Pick() { public void on(String v) { b[2] = v.replace('\u00A6', ' ').replace('\u00A7', ' '); done.run(); } };
        if (k == 0) { input("Message", b[2], value); return; }
        pickView("Target view", new Pick() { public void on(String id) {
            b[1] = id;
            if (k == 1) input("Notun text", b[2], value);
            else if (k == 5) input("Color", b[2].length() > 0 ? b[2] : "#4F46E5", value);
            else if (k == 2) pickView("Kothar text nibe?", value);
            else done.run(); } });
    }
    void pickView(String title, final Pick pick) {
        final ArrayList<Node> nodes = all(); nodes.remove(root); String[] names = new String[nodes.size()];
        for (int i = 0; i < names.length; i++) names[i] = nodes.get(i).tag + "  " + nodes.get(i).get("id", "").replace("@+id/", "") + "  " + nodes.get(i).get("text", "");
        new AlertDialog.Builder(this).setTitle(title).setItems(names, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { pick.on(idOf(nodes.get(w))); } }).show();
    }
    void input(String title, String old, final Pick pick) {
        final EditText e = new EditText(this); e.setText(old);
        new AlertDialog.Builder(this).setTitle(title).setView(e).setNegativeButton("Cancel", null).setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { pick.on(e.getText().toString()); } }).show();
    }
    void execute(ArrayList<String[]> list) {
        for (String[] b : list) {
            int k = Integer.parseInt(b[0]); View t = views.get(find(b[1]));
            if (k == 0) toast(b[2]);
            else if (k == 7) toast("finish(): app ekhane bondho hobe");
            else if (t == null) continue;
            else if (k == 3) t.setVisibility(View.VISIBLE);
            else if (k == 4) t.setVisibility(View.GONE);
            else if (k == 5) { try { t.setBackgroundColor(Color.parseColor(b[2])); } catch (Exception e) { toast("Vul color: " + b[2]); } }
            else if (t instanceof TextView) { View from = views.get(find(b[2])); ((TextView) t).setText(k == 1 ? b[2] : k == 2 && from instanceof TextView ? ((TextView) from).getText().toString() : ""); }
        }
    }
    String quote(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""; }
    void showJava() {
        LinkedHashSet<String> ids = new LinkedHashSet<String>(); StringBuilder body = new StringBuilder();
        for (Node n : all()) {
            ArrayList<String[]> l = read(n); if (l.isEmpty()) continue;
            String id = idOf(n); ids.add(id);
            body.append(id).append(".setOnClickListener(new View.OnClickListener() {\n    @Override public void onClick(View v) {\n");
            for (String[] b : l) {
                int k = Integer.parseInt(b[0]); if (b[1].length() > 0) ids.add(b[1]); if (k == 2) ids.add(b[2]);
                String t = b[1], text = "((TextView) " + t + ").setText(";
                String[] line = {"Toast.makeText(getApplicationContext(), " + quote(b[2]) + ", Toast.LENGTH_SHORT).show();", text + quote(b[2]) + ");", text + "((TextView) " + b[2] + ").getText());",
                    t + ".setVisibility(View.VISIBLE);", t + ".setVisibility(View.GONE);", t + ".setBackgroundColor(Color.parseColor(" + quote(b[2]) + "));", text + "\"\");", "finish();"};
                body.append("        ").append(line[k]).append('\n');
            }
            body.append("    }\n});\n");
        }
        StringBuilder out = new StringBuilder();
        for (String id : ids) { Node n = find(id); if (n != null) out.append("final ").append(n.tag).append(' ').append(id).append(" = (").append(n.tag).append(") findViewById(R.id.").append(id).append(");\n"); }
        final String java = out.append(body).toString();
        new AlertDialog.Builder(this).setTitle("onCreate Java").setMessage(java.length() == 0 ? "Kono block nei" : java).setNegativeButton("Close", null)
            .setPositiveButton("Copy", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("java", java)); } }).show();
    }
    boolean multi, dark; int devW = 360, devH = 740;
    final LinkedHashSet<Node> picks = new LinkedHashSet<Node>();
    final ArrayList<String> clip = new ArrayList<String>();
    boolean attached(Node n) { while (n.parent != null) { if (!n.parent.kids.contains(n)) return false; n = n.parent; } return n == root; }
    ArrayList<Node> targets() {
        ArrayList<Node> out = new ArrayList<Node>();
        if (multi) for (Node n : all()) { if (n == root || !picks.contains(n)) continue; boolean nested = false; for (Node q = n.parent; q != null; q = q.parent) nested |= picks.contains(q); if (!nested) out.add(n); }
        if (out.isEmpty() && selected != null && attached(selected)) out.add(selected);
        return out;
    }
    void moveAll(Node to, int at) {
        if (!multi || !picks.contains(dragged)) { insert(dragged, to, at); return; }
        ArrayList<Node> move = targets();
        for (Node q = to; q != null; q = q.parent) if (move.contains(q)) return;
        if (to.tag.endsWith("ScrollView") && move.size() > 1) { toast("ScrollView takes one child"); return; }
        snapshot();
        for (Node n : move) { if (n.parent == to && to.kids.indexOf(n) < at) at--; n.parent.kids.remove(n); }
        for (Node n : move) { n.parent = to; to.kids.add(at++, n); }
        render();
    }
    void editMenu() {
        final String[] items = {multi ? "Multi-select off" : "Multi-select on", "Copy", "Paste", "Duplicate", "Delete", "Wrap in column", "Wrap in row", "Save as template", "Insert template"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { try { edit(w); } catch (Exception e) { toast("Failed: " + e.getMessage()); } } }).show();
    }
    void edit(int w) throws Exception {
        if (w == 0) { multi = !multi; picks.clear(); if (multi && selected != null && selected != root) picks.add(selected); render(); return; }
        if (w == 8) { templates(); return; }
        ArrayList<Node> t = targets(); if (w != 2) t.remove(root);
        if (w == 2) {
            Node to = selected == null ? root : selected.group() ? selected : selected.parent == null ? root : selected.parent;
            if (clip.isEmpty()) { toast("Copy something first"); return; }
            if (to.tag.endsWith("ScrollView") && to.kids.size() + clip.size() > 1) { toast("ScrollView takes one child"); return; }
            snapshot(); for (String x : clip) paste(x, to); render(); return;
        }
        if (t.isEmpty()) { toast("Select a view (not the root)"); return; }
        if (w == 1) { clip.clear(); for (Node n : t) clip.add(xml(n)); toast("Copied " + t.size()); }
        else if (w == 3) {
            for (Node n : t) if (n.parent.tag.endsWith("ScrollView")) { toast("ScrollView takes one child"); return; }
            snapshot(); for (Node n : t) paste(xml(n), n.parent); render();
        }
        else if (w == 4) { snapshot(); for (Node n : t) n.parent.kids.remove(n); picks.clear(); selected = null; render(); }
        else if (w == 7) { final String body = xml(t.get(0)); input("Template name", "", new Pick() { public void on(String name) { if (name.trim().length() > 0) { getPreferences(0).edit().putString("tpl:" + name.trim(), body).apply(); toast("Template saved"); } } }); }
        else {
            Node p = t.get(0).parent; for (Node n : t) if (n.parent != p) { toast("Pick views with the same parent"); return; }
            snapshot(); Node box = create(w == 5 ? "LinearLayout (V)" : "LinearLayout (H)"); int at = p.kids.indexOf(t.get(0));
            box.parent = p; p.kids.add(at, box); for (Node n : t) { p.kids.remove(n); n.parent = box; box.kids.add(n); }
            picks.clear(); selected = box; render();
        }
    }
    void paste(String x, Node to) throws Exception { Node c = parse(x); clearIds(c); c.parent = to; to.kids.add(c); }
    void templates() {
        final ArrayList<String> keys = new ArrayList<String>(); for (String k : getPreferences(0).getAll().keySet()) if (k.startsWith("tpl:")) keys.add(k);
        if (keys.isEmpty()) { toast("No templates yet"); return; }
        String[] names = new String[keys.size()]; for (int i = 0; i < names.length; i++) names[i] = keys.get(i).substring(4);
        new AlertDialog.Builder(this).setTitle("Insert template").setItems(names, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            try { clip.clear(); clip.add(getPreferences(0).getString(keys.get(w), "")); edit(2); } catch (Exception e) { toast("Template is damaged"); } } }).show();
    }
    void deviceMenu() {
        final String[] items = {"Small 320\u00D7568", "Phone 360\u00D7740", "Large 412\u00D7892", "Tablet 600\u00D7960", "Rotate", dark ? "Light preview" : "Dark preview"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            int[][] sizes = {{320, 568}, {360, 740}, {412, 892}, {600, 960}};
            if (w < 4) { devW = sizes[w][0]; devH = sizes[w][1]; } else if (w == 4) { int x = devW; devW = devH; devH = x; } else dark = !dark;
            ViewGroup.LayoutParams lp = phone.getLayoutParams(); lp.width = dp(devW); lp.height = dp(devH); phone.setLayoutParams(lp); fit(); render(); } }).show();
    }
    void problems() {
        final ArrayList<Node> where = new ArrayList<Node>(); ArrayList<String> text = new ArrayList<String>(); HashSet<String> ids = new HashSet<String>();
        for (Node n : all()) {
            String id = n.get("id", "").replace("@+id/", ""), name = id.length() > 0 ? id : n.tag; int depth = 0; for (Node q = n.parent; q != null; q = q.parent) depth++;
            View v = views.get(n); ArrayList<String> found = new ArrayList<String>();
            if (id.length() > 0 && !ids.add(id)) found.add("duplicate id");
            if (!n.a.containsKey("android:layout_width") || !n.a.containsKey("android:layout_height")) found.add("missing width/height");
            if (n.tag.equals("ImageView") && !n.a.containsKey("android:contentDescription")) found.add("no contentDescription");
            if (depth == 7) found.add("nested very deep");
            if (v != null && n.parent != null && !n.parent.tag.endsWith("ScrollView")) { View pv = (View) v.getParent(); if (v.getRight() > pv.getWidth() || v.getBottom() > pv.getHeight()) found.add("overflows parent in preview"); }
            for (String f : found) { where.add(n); text.add(name + ": " + f); }
        }
        if (text.isEmpty()) { toast("No problems found by these checks"); return; }
        new AlertDialog.Builder(this).setTitle(text.size() + " problems").setItems(text.toArray(new String[0]), new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { select(where.get(w)); } }).show();
    }
    void tool(String name, final Runnable run) {
        TextView t = label(name, 11, Color.WHITE); t.setBackground(round(0xFF374151, 8, 0)); t.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.leftMargin = dp(4); suggest.addView(t, p);
        t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { run.run(); } });
    }
    void jumpToSelected() {
        int k = all().indexOf(selected); Matcher m = Pattern.compile("<[A-Za-z]").matcher(code.getText());
        for (int i = 0; m.find(); i++) if (i == k) { code.requestFocus(); code.setSelection(m.start()); return; }
    }
    void goToView() {
        int cursor = Math.max(0, code.getSelectionStart()); String text = code.getText().toString();
        if (!leaveCode()) return;
        Matcher c = Pattern.compile("(?s)<!--.*?-->").matcher(text.substring(0, cursor)); Matcher m = Pattern.compile("<[A-Za-z]").matcher(c.replaceAll("")); int count = 0; while (m.find()) count++;
        if (cursor < text.length() && text.charAt(cursor) == '<') count++;
        ArrayList<Node> nodes = all(); mode = "Design"; selected = nodes.get(Math.max(0, Math.min(count, nodes.size()) - 1)); render();
    }
    void findReplace() {
        LinearLayout form = box(1); final EditText a = new EditText(this), b = new EditText(this); a.setHint("Find"); b.setHint("Replace with"); form.addView(a); form.addView(b);
        new AlertDialog.Builder(this).setView(form).setPositiveButton("Find next", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            String q = a.getText().toString(), all = code.getText().toString(); int at = all.indexOf(q, Math.max(0, code.getSelectionEnd()));
            if (at < 0) at = all.indexOf(q);
            if (q.length() == 0 || at < 0) toast("Not found"); else { code.requestFocus(); code.setSelection(at, at + q.length()); } } })
        .setNeutralButton("Replace all", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            String q = a.getText().toString(); if (q.length() > 0) code.setText(code.getText().toString().replace(q, b.getText().toString())); } })
        .setNegativeButton("Close", null).show();
    }
    boolean isRow(Node n) { return n.tag.equals("LinearLayout") && !n.get("orientation", "").equals("vertical"); }

    void clearIds(Node n) { n.a.remove("android:id"); for (Node k : n.kids) clearIds(k); }

    void insert(Node n, Node to, int index) {
        for (Node p = to; p != null; p = p.parent) if (p == n) return;
        if (to.full() && n.parent != to) { toast("ScrollView holds one child"); return; }
        snapshot();
        if (n.parent != null) {
            int old = n.parent.kids.indexOf(n);
            if (n.parent == to && old < index) index--;
            n.parent.kids.remove(old);
        }
        n.parent = to; to.kids.add(Math.min(index, to.kids.size()), n);
        selected = n; render();
    }

    void snapshot() { undo.add(xml(root)); if (undo.size() > 50) undo.remove(0); redo.clear(); }
    void history(ArrayList<String> from, ArrayList<String> to) {
        if (from.isEmpty()) return;
        try { to.add(xml(root)); root = parse(from.remove(from.size() - 1)); selected = null; render(); }
        catch (Exception e) { toast("History failed"); }
    }

    float number(String s) { try { return Float.parseFloat(s.replaceAll("[a-z]+$", "")); } catch (Exception e) { return 0; } }
    int dim(String s) {
        if (s.startsWith("@") || s.startsWith("?")) return -2;
        if (s.equals("match_parent") || s.equals("fill_parent")) return -1;
        if (s.equals("wrap_content")) return -2;
        return s.endsWith("px") ? (int) number(s) : dp(number(s));
    }
    int gravity(String s) {
        int r = 0;
        for (String p : s.split("\\|")) {
            if (p.equals("center")) r |= Gravity.CENTER;
            if (p.equals("center_vertical")) r |= Gravity.CENTER_VERTICAL;
            if (p.equals("center_horizontal")) r |= Gravity.CENTER_HORIZONTAL;
            if (p.equals("top")) r |= Gravity.TOP;
            if (p.equals("bottom")) r |= Gravity.BOTTOM;
            if (p.equals("left") || p.equals("start")) r |= Gravity.START;
            if (p.equals("right") || p.equals("end")) r |= Gravity.END;
        }
        return r == 0 ? Gravity.TOP | Gravity.START : r;
    }
    ViewGroup.LayoutParams params(Node n, ViewGroup parent) {
        int w = dim(n.get("layout_width", "wrap_content")), h = dim(n.get("layout_height", "wrap_content"));
        int m = dim(n.get("layout_margin", "0")), g = n.a.containsKey("android:layout_gravity") ? gravity(n.get("layout_gravity", "")) : -1;
        ViewGroup.MarginLayoutParams p;
        if (parent instanceof LinearLayout) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, number(n.get("layout_weight", "0")));
            l.gravity = g; p = l;
        } else { FrameLayout.LayoutParams f = new FrameLayout.LayoutParams(w, h); f.gravity = g; p = f; }
        p.setMargins(side(n, "Left", m), side(n, "Top", m), side(n, "Right", m), side(n, "Bottom", m));
        return p;
    }

    int side(Node n, String s, int all) { String v = n.get("layout_margin" + s, null); return v == null ? all : dim(v); }
    String xml(Node n) {
        StringBuilder b = new StringBuilder();
        if (n == root && decl) b.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        write(b, n, "");
        return b.toString();
    }
    String esc(String v) {
        StringBuilder b = new StringBuilder(v.length() + 8);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '&') b.append("&amp;"); else if (c == '<') b.append("&lt;"); else if (c == '"') b.append("&quot;");
            else if (c == '\n') b.append("&#10;"); else if (c == '\r') b.append("&#13;"); else if (c == '\t') b.append("&#9;"); else b.append(c);
        }
        return b.toString();
    }
    void write(StringBuilder b, Node n, String in) {
        for (String c : n.notes) b.append(in).append("<!--").append(c).append("-->\n");
        b.append(in).append('<').append(n.tag);
        if (in.length() == 0) {
            b.append(" xmlns:android=\"http://schemas.android.com/apk/res/android\"");
            if (usesPrefix(n, "app:") || docNs.containsKey("xmlns:app")) b.append(" xmlns:app=\"http://schemas.android.com/apk/res-auto\"");
            if (usesPrefix(n, "tools:") || docNs.containsKey("xmlns:tools")) b.append(" xmlns:tools=\"http://schemas.android.com/tools\"");
            if (n == root) for (Map.Entry<String,String> e : docNs.entrySet())
                if (!e.getKey().equals("xmlns:android") && !e.getKey().equals("xmlns:app") && !e.getKey().equals("xmlns:tools")) b.append(' ').append(e.getKey()).append("=\"").append(esc(e.getValue())).append('"');
        }
        for (Map.Entry<String,String> e : n.a.entrySet())
            b.append('\n').append(in).append("    ").append(e.getKey()).append("=\"").append(esc(e.getValue())).append('"');
        if (n.kids.isEmpty() && n.tail.isEmpty()) { b.append(" />\n"); return; }
        b.append(">\n");
        for (Node k : n.kids) write(b, k, in + "    ");
        for (String c : n.tail) b.append(in).append("    <!--").append(c).append("-->\n");
        b.append(in).append("</").append(n.tag).append(">\n");
    }
    boolean usesPrefix(Node n, String prefix) {
        for (String k : n.a.keySet()) if (k.startsWith(prefix)) return true;
        for (Node k : n.kids) if (usesPrefix(k, prefix)) return true;
        return false;
    }

    Node parse(String text) throws Exception {
        XmlPullParser x = Xml.newPullParser();
        x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        x.setInput(new StringReader(text.trim()));
        Node top = null, current = null;
        ArrayList<String> pending = new ArrayList<String>();
        nsSeen = new LinkedHashMap<String,String>();
        for (int e = x.nextToken(); e != XmlPullParser.END_DOCUMENT; e = x.nextToken()) {
            if (e == XmlPullParser.START_TAG) {
                Node n = new Node(x.getName());
                for (int i = 0; i < x.getAttributeCount(); i++) {
                    String name = x.getAttributeName(i);
                    if (!name.startsWith("xmlns")) n.a.put(name, x.getAttributeValue(i));
                    else if (current == null) nsSeen.put(name, x.getAttributeValue(i));
                }
                n.notes.addAll(pending); pending.clear();
                if (current == null) top = n; else { n.parent = current; current.kids.add(n); }
                current = n;
            } else if (e == XmlPullParser.END_TAG) { if (current == null) throw new Exception("Unexpected closing tag"); current.tail.addAll(pending); pending.clear(); current = current.parent; }
            else if (e == XmlPullParser.COMMENT) pending.add(x.getText());
        }
        if (top == null || current != null) throw new Exception("Incomplete XML");
        return top;
    }

}
