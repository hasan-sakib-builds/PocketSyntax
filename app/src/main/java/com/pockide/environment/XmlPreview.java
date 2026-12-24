package com.pockide.environment;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;

/**
 * Approximate Android layout renderer. Raw XML can't be inflated on a device (that needs compiled resources),
 * so this parses the XML itself and builds real views. Good for LinearLayout / FrameLayout / RelativeLayout /
 * ScrollView / common widgets / shape drawables. ConstraintLayout and unknown containers are stacked like a FrameLayout.
 */
final class XmlPreview {
	private static final class Node {
		String tag;
		/** Position among all elements in document order. The designer maps views back to XML with it. */
		int idx;
		Node parent;
		final HashMap<String, String> a = new HashMap<String, String>();
		final ArrayList<Node> kids = new ArrayList<Node>();

		String get(String k) {
			String v = a.get(k);
			return v != null ? v : a.get("tools_" + k);
		}
	}

	private final Context ctx;
	private final float density;
	private final HashMap<String, String> res;
	private final File resDir;
	private final HashMap<String, Integer> ids = new HashMap<String, Integer>();

	private XmlPreview(Context c, HashMap<String, String> res, File resDir) {
		this.ctx = c;
		this.density = c.getResources().getDisplayMetrics().density;
		this.res = res;
		this.resDir = resDir;
	}

	static boolean isXml(String name) {
		return name.toLowerCase(Locale.ROOT).endsWith(".xml");
	}

	/** Renders the XML text. file is used to find sibling res/values and res/drawable (may be null). Throws with a readable message. */
	static View render(Context c, String xml, File file) throws Exception {
		File resDir = null;
		if (file != null && file.getParentFile() != null) resDir = file.getParentFile().getParentFile();
		HashMap<String, String> res = new HashMap<String, String>();
		if (resDir != null) loadValues(new File(resDir, "values"), res);
		Node root = parse(xml);
		if (root == null) throw new Exception("Empty XML");
		XmlPreview r = new XmlPreview(c, res, resDir);
		if (root.tag.equals("shape")) {
			View v = new View(c);
			v.setBackground(r.shape(root));
			v.setLayoutParams(new FrameLayout.LayoutParams(r.dp(160), r.dp(160), Gravity.CENTER));
			return v;
		}
		r.collectIds(root);
		View v = r.build(root, null);
		if (v.getLayoutParams() == null) v.setLayoutParams(new FrameLayout.LayoutParams(-1, -2));
		return v;
	}

	private static Node parse(String xml) throws Exception {
		XmlPullParser p = Xml.newPullParser();
		p.setInput(new StringReader(xml));
		Node root = null, cur = null;
		int count = 0;
		int ev = p.getEventType();
		while (ev != XmlPullParser.END_DOCUMENT) {
			if (ev == XmlPullParser.START_TAG) {
				Node n = new Node();
				n.idx = count++;
				String t = p.getName();
				n.tag = t.substring(t.lastIndexOf('.') + 1);
				n.parent = cur;
				for (int i = 0; i < p.getAttributeCount(); i++) {
					String an = p.getAttributeName(i);
					if (an.startsWith("xmlns")) continue;
					String key;
					if (an.startsWith("tools:")) key = "tools_" + an.substring(6);
					else key = an.indexOf(':') >= 0 ? an.substring(an.indexOf(':') + 1) : an;
					n.a.put(key, p.getAttributeValue(i));
				}
				if (cur != null) cur.kids.add(n);
				else root = n;
				cur = n;
			} else if (ev == XmlPullParser.END_TAG) {
				if (cur != null) cur = cur.parent;
			}
			ev = p.next();
		}
		return root;
	}

	/** Reads string / color / dimen resources from res/values/*.xml into "string/x", "color/x", "dimen/x" keys. */
	private static void loadValues(File dir, HashMap<String, String> out) {
		File[] fs = dir.listFiles();
		if (fs == null) return;
		for (File f : fs) {
			if (!f.isFile() || !f.getName().endsWith(".xml") || f.length() > 512 * 1024) continue;
			try {
				XmlPullParser p = Xml.newPullParser();
				p.setInput(new StringReader(Fs.read(f)));
				int ev = p.getEventType();
				while (ev != XmlPullParser.END_DOCUMENT) {
					if (ev == XmlPullParser.START_TAG) {
						String t = p.getName();
						if (t.equals("string") || t.equals("color") || t.equals("dimen")) {
							String name = p.getAttributeValue(null, "name");
							String val = p.nextText();
							if (name != null) out.put(t + "/" + name, val.trim());
						}
					}
					ev = p.next();
				}
			} catch (Exception ignored) {
			}
		}
	}

	private void collectIds(Node n) {
		String id = n.a.get("id");
		if (id != null && id.indexOf('/') > 0) {
			String k = id.substring(id.indexOf('/') + 1);
			if (!ids.containsKey(k)) ids.put(k, View.generateViewId());
		}
		for (Node k : n.kids) collectIds(k);
	}

	// ---------------------------------------------------------------- value helpers

	private int dp(int v) {
		return (int) (v * density + 0.5f);
	}

	private String resolve(String v) {
		int guard = 0;
		while (v != null && v.startsWith("@") && guard++ < 4) {
			String k = v.substring(1);
			if (k.startsWith("android:")) return v;
			String r = res.get(k);
			if (r == null) return v;
			v = r;
		}
		return v;
	}

	private float num(String v, float def) {
		v = resolve(v);
		if (v == null) return def;
		v = v.trim();
		int i = 0;
		while (i < v.length() && (Character.isDigit(v.charAt(i)) || v.charAt(i) == '.' || v.charAt(i) == '-')) i++;
		if (i == 0) return def;
		try {
			float n = Float.parseFloat(v.substring(0, i));
			String u = v.substring(i);
			if (u.equals("px")) return n;
			float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
			if (u.equals("sp")) return n * sp;
			return n * density;
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private int size(String v, int def) {
		if (v == null) return def;
		if (v.equals("match_parent") || v.equals("fill_parent")) return -1;
		if (v.equals("wrap_content")) return -2;
		return (int) num(v, def);
	}

	private int color(String v, int def) {
		v = resolve(v);
		if (v == null) return def;
		v = v.trim();
		if (v.startsWith("@android:color/") || v.startsWith("@color/android:")) {
			String n = v.substring(v.indexOf('/') + 1);
			if (n.equals("white")) return Color.WHITE;
			if (n.equals("black")) return Color.BLACK;
			if (n.equals("transparent")) return Color.TRANSPARENT;
			if (n.contains("red")) return 0xFFFF4444;
			if (n.contains("green")) return 0xFF99CC00;
			if (n.contains("blue")) return 0xFF33B5E5;
			if (n.contains("orange")) return 0xFFFFBB33;
			if (n.contains("dark")) return 0xFF444444;
			if (n.contains("light")) return 0xFFDDDDDD;
			return def;
		}
		if (!v.startsWith("#")) return def;
		String h = v.substring(1);
		try {
			if (h.length() == 3 || h.length() == 4) {
				StringBuilder sb = new StringBuilder();
				for (int i = 0; i < h.length(); i++) sb.append(h.charAt(i)).append(h.charAt(i));
				h = sb.toString();
			}
			if (h.length() == 6) return 0xFF000000 | (int) Long.parseLong(h, 16);
			if (h.length() == 8) return (int) Long.parseLong(h, 16);
		} catch (NumberFormatException ignored) {
		}
		return def;
	}

	private String text(String v) {
		if (v == null) return "";
		String r = resolve(v);
		if (r.startsWith("@")) r = r.substring(r.indexOf('/') + 1);
		return r.replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"");
	}

	private int gravity(String v, int def) {
		if (v == null) return def;
		int g = 0;
		for (String s : v.split("\\|")) {
			s = s.trim();
			if (s.equals("center")) g |= Gravity.CENTER;
			else if (s.equals("center_horizontal")) g |= Gravity.CENTER_HORIZONTAL;
			else if (s.equals("center_vertical")) g |= Gravity.CENTER_VERTICAL;
			else if (s.equals("left") || s.equals("start")) g |= Gravity.LEFT;
			else if (s.equals("right") || s.equals("end")) g |= Gravity.RIGHT;
			else if (s.equals("top")) g |= Gravity.TOP;
			else if (s.equals("bottom")) g |= Gravity.BOTTOM;
		}
		return g == 0 ? def : g;
	}

	private static boolean yes(String v) {
		return v != null && v.equals("true");
	}

	// ---------------------------------------------------------------- drawables

	private GradientDrawable shape(Node n) {
		GradientDrawable g = new GradientDrawable();
		if ("oval".equals(n.a.get("shape"))) g.setShape(GradientDrawable.OVAL);
		for (Node k : n.kids) {
			if (k.tag.equals("solid")) g.setColor(color(k.get("color"), Color.TRANSPARENT));
			else if (k.tag.equals("corners")) {
				if (k.a.get("radius") != null) g.setCornerRadius(num(k.a.get("radius"), 0));
				else {
					float tl = num(k.a.get("topLeftRadius"), 0), tr = num(k.a.get("topRightRadius"), 0), br = num(k.a.get("bottomRightRadius"), 0), bl = num(k.a.get("bottomLeftRadius"), 0);
					g.setCornerRadii(new float[]{tl, tl, tr, tr, br, br, bl, bl});
				}
			} else if (k.tag.equals("stroke")) g.setStroke((int) Math.max(1, num(k.a.get("width"), 1)), color(k.get("color"), Color.GRAY));
			else if (k.tag.equals("gradient")) {
				g.setColors(new int[]{color(k.get("startColor"), Color.WHITE), color(k.get("endColor"), Color.BLACK)});
				int ang = 0;
				try {
					ang = (int) Float.parseFloat(String.valueOf(k.a.get("angle")).trim());
				} catch (NumberFormatException ignored) {
				}
				ang = ((ang % 360) + 360) % 360;
				GradientDrawable.Orientation o = ang == 90 ? GradientDrawable.Orientation.BOTTOM_TOP : ang == 180 ? GradientDrawable.Orientation.RIGHT_LEFT
						: ang == 270 ? GradientDrawable.Orientation.TOP_BOTTOM : GradientDrawable.Orientation.LEFT_RIGHT;
				g.setOrientation(o);
			}
		}
		return g;
	}

	private Drawable drawable(String v) {
		if (v == null) return null;
		v = resolve(v);
		if (v.startsWith("@drawable/") || v.startsWith("@mipmap/")) {
			if (resDir != null) {
				File f = new File(new File(resDir, "drawable"), v.substring(v.indexOf('/') + 1) + ".xml");
				if (f.isFile()) {
					try {
						Node r = parse(Fs.read(f));
						if (r != null && r.tag.equals("shape")) return shape(r);
					} catch (Exception ignored) {
					}
				}
			}
			return new ColorDrawable(0x33888888);
		}
		if (v.startsWith("#") || v.startsWith("@android:color")) return new ColorDrawable(color(v, Color.TRANSPARENT));
		return null;
	}

	// ---------------------------------------------------------------- build

	private View build(Node n, Node parent) throws Exception {
		View v = make(n);
		v.setTag(Integer.valueOf(n.idx));
		apply(v, n);
		String idv = n.a.get("id");
		if (idv != null && idv.indexOf('/') > 0) {
			Integer id = ids.get(idv.substring(idv.indexOf('/') + 1));
			if (id != null) v.setId(id);
		}
		if (v instanceof ViewGroup && !(v instanceof ScrollView) && !(v instanceof HorizontalScrollView)) {
			ViewGroup vg = (ViewGroup) v;
			for (Node k : n.kids) {
				if (k.tag.equals("requestFocus") || k.tag.equals("tag")) continue;
				View c = build(k, n);
				vg.addView(c);
			}
		} else if (v instanceof ViewGroup) {
			FrameLayout holder = (FrameLayout) v;
			for (Node k : n.kids) {
				View c = build(k, n);
				holder.addView(c);
				break;
			}
		}
		if (parent != null) v.setLayoutParams(params(n, parent, v));
		else v.setLayoutParams(params(n, null, v));
		return v;
	}

	private View make(Node n) {
		String t = n.tag;
		if (t.equals("TableLayout") || t.equals("AppBarLayout")) {
			LinearLayout l = new LinearLayout(ctx);
			l.setOrientation(LinearLayout.VERTICAL);
			return l;
		}
		if (t.equals("LinearLayout") || t.equals("RadioGroup") || t.equals("TableRow")) {
			LinearLayout l = new LinearLayout(ctx);
			l.setOrientation("vertical".equals(n.a.get("orientation")) || t.equals("RadioGroup") && !"horizontal".equals(n.a.get("orientation")) ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
			if (n.a.get("weightSum") != null) {
				try {
					l.setWeightSum(Float.parseFloat(n.a.get("weightSum").trim()));
				} catch (NumberFormatException ignored) {
				}
			}
			if (n.a.get("gravity") != null) l.setGravity(gravity(n.a.get("gravity"), Gravity.START | Gravity.TOP));
			return l;
		}
		if (t.equals("RelativeLayout")) return new RelativeLayout(ctx);
		if (t.equals("ScrollView") || t.equals("NestedScrollView")) return new ScrollView(ctx);
		if (t.equals("HorizontalScrollView")) return new HorizontalScrollView(ctx);
		if (t.equals("CardView") || t.equals("MaterialCardView")) {
			FrameLayout f = new FrameLayout(ctx);
			GradientDrawable g = new GradientDrawable();
			g.setColor(color(n.get("cardBackgroundColor"), Color.WHITE));
			g.setCornerRadius(num(n.a.get("cardCornerRadius"), 4 * density));
			g.setStroke(1, 0x22000000);
			f.setBackground(g);
			int pd = (int) num(n.a.get("contentPadding"), 0);
			f.setPadding(pd, pd, pd, pd);
			return f;
		}
		if (t.equals("FrameLayout") || t.equals("ConstraintLayout") || t.equals("CoordinatorLayout") || t.equals("GridLayout")
				|| t.equals("Toolbar") || t.equals("MaterialToolbar") || t.equals("TextInputLayout") || t.equals("LinearLayoutCompat")
				|| t.equals("SwipeRefreshLayout") || t.equals("DrawerLayout") || t.equals("ViewPager") || t.equals("ViewPager2")) {
			if (t.equals("LinearLayoutCompat")) {
				LinearLayout l = new LinearLayout(ctx);
				l.setOrientation("vertical".equals(n.a.get("orientation")) ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
				return l;
			}
			return new FrameLayout(ctx);
		}
		if (t.equals("EditText") || t.equals("TextInputEditText") || t.equals("AutoCompleteTextView")) return new EditText(ctx);
		if (t.equals("CheckBox") || t.equals("MaterialCheckBox")) return new CheckBox(ctx);
		if (t.equals("RadioButton")) return new RadioButton(ctx);
		if (t.equals("Switch") || t.equals("SwitchMaterial") || t.equals("SwitchCompat") || t.equals("ToggleButton")) return new Switch(ctx);
		if (t.equals("ImageView") || t.equals("ImageButton") || t.equals("FloatingActionButton") || t.equals("ShapeableImageView") || t.equals("CircleImageView"))
			return new ImageView(ctx);
		if (t.equals("ProgressBar")) {
			String st = n.a.get("style");
			if (st != null && st.contains("Horizontal")) return new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
			return new ProgressBar(ctx);
		}
		if (t.equals("SeekBar")) return new SeekBar(ctx);
		if (t.equals("View") || t.equals("Space")) return new View(ctx);
		if (t.equals("Button") || t.equals("MaterialButton") || t.equals("AppCompatButton") || t.equals("TextView") || t.equals("MaterialTextView")
				|| t.equals("AppCompatTextView") || t.equals("Chip") || t.equals("Spinner") || t.equals("ListView") || t.equals("RecyclerView") || t.equals("WebView")
				|| t.equals("GridView")) {
			TextView tv = new TextView(ctx);
			if (t.equals("RecyclerView") || t.equals("ListView") || t.equals("GridView") || t.equals("WebView") || t.equals("Spinner")) {
				tv.setText("[" + t + "]");
				tv.setGravity(Gravity.CENTER);
				tv.setTextColor(0xFF888888);
				tv.setBackground(dashed());
				tv.setMinHeight(dp(80));
				return tv;
			}
			if (t.endsWith("Button") || t.equals("Chip")) {
				tv.setAllCaps(true);
				tv.setGravity(Gravity.CENTER);
				tv.setTypeface(Typeface.DEFAULT_BOLD);
				tv.setPadding(dp(16), dp(8), dp(16), dp(8));
				GradientDrawable g = new GradientDrawable();
				g.setColor(color(n.get("backgroundTint"), 0xFFE0E0E0));
				g.setCornerRadius(dp(t.equals("Chip") ? 16 : 4));
				tv.setBackground(g);
				tv.setMinHeight(dp(40));
			}
			return tv;
		}
		// unknown view: dashed placeholder showing its tag
		TextView ph = new TextView(ctx);
		ph.setText("<" + t + ">");
		ph.setTextColor(0xFF888888);
		ph.setGravity(Gravity.CENTER);
		ph.setBackground(dashed());
		ph.setMinHeight(dp(48));
		return ph;
	}

	private Drawable dashed() {
		GradientDrawable g = new GradientDrawable();
		g.setColor(0x11888888);
		g.setStroke(dp(1), 0x66888888, dp(4), dp(3));
		return g;
	}

	private void apply(View v, Node n) {
		String s;
		if (v instanceof TextView) {
			TextView t = (TextView) v;
			boolean ph = t.getText().toString().startsWith("[") || t.getText().toString().startsWith("<");
			if (!ph) {
				s = n.get("text");
				if (s != null) t.setText(text(s));
				else if (!(v instanceof EditText) && !(v instanceof Switch) && !(v instanceof CheckBox) && !(v instanceof RadioButton)) t.setText("");
				t.setTextColor(color(n.get("textColor"), t instanceof EditText ? 0xFF000000 : (t.getBackground() instanceof GradientDrawable ? 0xFF000000 : 0xFF222222)));
			}
			s = n.get("textSize");
			if (s != null) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, num(s, 14 * density));
			s = n.get("hint");
			if (s != null) t.setHint(text(s));
			if (n.get("textColorHint") != null) t.setHintTextColor(color(n.get("textColorHint"), 0xFF888888));
			s = n.get("textStyle");
			if (s != null) t.setTypeface(null, s.contains("bold") && s.contains("italic") ? Typeface.BOLD_ITALIC : s.contains("bold") ? Typeface.BOLD : s.contains("italic") ? Typeface.ITALIC : Typeface.NORMAL);
			if (n.a.get("gravity") != null) t.setGravity(gravity(n.a.get("gravity"), Gravity.START));
			s = n.a.get("maxLines");
			if (s != null) {
				try {
					t.setMaxLines(Integer.parseInt(s.trim()));
				} catch (NumberFormatException ignored) {
				}
			}
			s = n.a.get("lines");
			if (s != null) {
				try {
					t.setLines(Integer.parseInt(s.trim()));
				} catch (NumberFormatException ignored) {
				}
			}
			if (v instanceof CheckBox) ((CheckBox) v).setChecked(yes(n.a.get("checked")));
			if (v instanceof Switch) ((Switch) v).setChecked(yes(n.a.get("checked")));
			if (v instanceof RadioButton) ((RadioButton) v).setChecked(yes(n.a.get("checked")));
		}
		if (v instanceof ImageView) {
			Drawable d = drawable(n.get("src"));
			if (d == null) d = new ColorDrawable(0x33888888);
			((ImageView) v).setImageDrawable(d);
			((ImageView) v).setScaleType(ImageView.ScaleType.CENTER_CROP);
		}
		if (v instanceof ProgressBar && n.a.get("progress") != null) {
			ProgressBar p = (ProgressBar) v;
			try {
				p.setProgress(Integer.parseInt(n.a.get("progress").trim()));
			} catch (NumberFormatException ignored) {
			}
		}
		if (v instanceof SeekBar && n.a.get("progress") != null) {
			try {
				((SeekBar) v).setProgress(Integer.parseInt(n.a.get("progress").trim()));
			} catch (NumberFormatException ignored) {
			}
		}
		s = n.a.get("background");
		if (s != null) {
			Drawable d = drawable(s);
			if (d != null) v.setBackground(d);
		}
		int pad = (int) num(n.a.get("padding"), -1);
		int h = (int) num(n.a.get("paddingHorizontal"), -1), vv = (int) num(n.a.get("paddingVertical"), -1);
		int l = pick(n, "paddingLeft", "paddingStart", h, pad, v.getPaddingLeft());
		int t = pick(n, "paddingTop", null, vv, pad, v.getPaddingTop());
		int r = pick(n, "paddingRight", "paddingEnd", h, pad, v.getPaddingRight());
		int b = pick(n, "paddingBottom", null, vv, pad, v.getPaddingBottom());
		v.setPadding(l, t, r, b);
		s = n.a.get("minWidth");
		if (s != null) v.setMinimumWidth((int) num(s, 0));
		s = n.a.get("minHeight");
		if (s != null) v.setMinimumHeight((int) num(s, 0));
		s = n.a.get("visibility");
		if (s != null) v.setVisibility(s.equals("gone") ? View.GONE : s.equals("invisible") ? View.INVISIBLE : View.VISIBLE);
		s = n.a.get("alpha");
		if (s != null) {
			try {
				v.setAlpha(Float.parseFloat(s.trim()));
			} catch (NumberFormatException ignored) {
			}
		}
		if (n.a.get("enabled") != null) v.setEnabled(yes(n.a.get("enabled")));
	}

	private int pick(Node n, String k1, String k2, int axis, int all, int def) {
		if (n.a.get(k1) != null) return (int) num(n.a.get(k1), 0);
		if (k2 != null && n.a.get(k2) != null) return (int) num(n.a.get(k2), 0);
		if (axis >= 0) return axis;
		if (all >= 0) return all;
		return def;
	}

	private int[] margins(Node n) {
		int all = (int) num(n.a.get("layout_margin"), -1);
		int h = (int) num(n.a.get("layout_marginHorizontal"), -1), vv = (int) num(n.a.get("layout_marginVertical"), -1);
		int l = pick(n, "layout_marginLeft", "layout_marginStart", h, all, 0);
		int t = pick(n, "layout_marginTop", null, vv, all, 0);
		int r = pick(n, "layout_marginRight", "layout_marginEnd", h, all, 0);
		int b = pick(n, "layout_marginBottom", null, vv, all, 0);
		return new int[]{l, t, r, b};
	}

	private ViewGroup.LayoutParams params(Node n, Node parent, View self) {
		int w = size(n.a.get("layout_width"), -2), h = size(n.a.get("layout_height"), -2);
		int[] m = margins(n);
		String pt = parent == null ? "FrameLayout" : parent.tag;
		if (pt.equals("LinearLayout") || pt.equals("RadioGroup") || pt.equals("TableRow") || pt.equals("LinearLayoutCompat") || pt.equals("TableLayout")
				|| pt.equals("AppBarLayout")) {
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
			String wt = n.a.get("layout_weight");
			if (wt != null) {
				try {
					lp.weight = Float.parseFloat(wt.trim());
				} catch (NumberFormatException ignored) {
				}
			}
			lp.setMargins(m[0], m[1], m[2], m[3]);
			if (n.a.get("layout_gravity") != null) lp.gravity = gravity(n.a.get("layout_gravity"), Gravity.NO_GRAVITY);
			return lp;
		}
		if (pt.equals("RelativeLayout")) {
			RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(w, h);
			lp.setMargins(m[0], m[1], m[2], m[3]);
			String[][] anchors = {{"layout_below", "" + RelativeLayout.BELOW}, {"layout_above", "" + RelativeLayout.ABOVE}, {"layout_toRightOf", "" + RelativeLayout.RIGHT_OF},
					{"layout_toEndOf", "" + RelativeLayout.RIGHT_OF}, {"layout_toLeftOf", "" + RelativeLayout.LEFT_OF}, {"layout_toStartOf", "" + RelativeLayout.LEFT_OF},
					{"layout_alignTop", "" + RelativeLayout.ALIGN_TOP}, {"layout_alignBottom", "" + RelativeLayout.ALIGN_BOTTOM},
					{"layout_alignLeft", "" + RelativeLayout.ALIGN_LEFT}, {"layout_alignRight", "" + RelativeLayout.ALIGN_RIGHT}};
			for (String[] a : anchors) {
				String val = n.a.get(a[0]);
				if (val != null && val.indexOf('/') > 0) {
					Integer id = ids.get(val.substring(val.indexOf('/') + 1));
					if (id != null) lp.addRule(Integer.parseInt(a[1]), id);
				}
			}
			String[][] flags = {{"layout_alignParentTop", "" + RelativeLayout.ALIGN_PARENT_TOP}, {"layout_alignParentBottom", "" + RelativeLayout.ALIGN_PARENT_BOTTOM},
					{"layout_alignParentLeft", "" + RelativeLayout.ALIGN_PARENT_LEFT}, {"layout_alignParentStart", "" + RelativeLayout.ALIGN_PARENT_LEFT},
					{"layout_alignParentRight", "" + RelativeLayout.ALIGN_PARENT_RIGHT}, {"layout_alignParentEnd", "" + RelativeLayout.ALIGN_PARENT_RIGHT},
					{"layout_centerInParent", "" + RelativeLayout.CENTER_IN_PARENT}, {"layout_centerHorizontal", "" + RelativeLayout.CENTER_HORIZONTAL},
					{"layout_centerVertical", "" + RelativeLayout.CENTER_VERTICAL}};
			for (String[] f : flags) if (yes(n.a.get(f[0]))) lp.addRule(Integer.parseInt(f[1]));
			return lp;
		}
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
		lp.setMargins(m[0], m[1], m[2], m[3]);
		if (n.a.get("layout_gravity") != null) lp.gravity = gravity(n.a.get("layout_gravity"), Gravity.NO_GRAVITY);
		return lp;
	}
}
