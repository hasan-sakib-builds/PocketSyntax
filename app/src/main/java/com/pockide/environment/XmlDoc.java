package com.pockide.environment;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * An Android layout file as a tree that can be edited and written back (used by the drag-and-drop designer).
 * Comments are kept, attribute order is kept, and the namespace declarations stay on the root.
 * The tree is written back with one attribute per line, like Android Studio does.
 */
final class XmlDoc {

	static final class Node {
		String tag;
		/** Comment text when this node is a comment. */
		String text = "";
		Node parent;
		final LinkedHashMap<String, String> attrs = new LinkedHashMap<String, String>();
		final ArrayList<Node> kids = new ArrayList<Node>();

		Node(String tag) {
			this.tag = tag;
		}

		boolean isComment() {
			return "#comment".equals(tag);
		}

		/** Tag without its package: "com.google.android.material.button.MaterialButton" -> "MaterialButton". */
		String shortTag() {
			return tag.substring(tag.lastIndexOf('.') + 1);
		}

		/** Elements only (comments left out). */
		ArrayList<Node> elementKids() {
			ArrayList<Node> out = new ArrayList<Node>();
			for (Node k : kids) if (!k.isComment()) out.add(k);
			return out;
		}
	}

	static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";

	Node root;
	boolean declaration;
	/** Comments written before the root element. */
	final ArrayList<String> head = new ArrayList<String>();
	/** True when the file has text inside elements, which this tree would drop. The designer then stays read-only. */
	boolean lossy;

	static XmlDoc parse(String xml) throws Exception {
		XmlDoc d = new XmlDoc();
		d.declaration = xml.trim().startsWith("<?xml");
		XmlPullParser p = Xml.newPullParser();
		p.setInput(new StringReader(xml));
		Node cur = null;
		int ev = p.getEventType();
		while (ev != XmlPullParser.END_DOCUMENT) {
			if (ev == XmlPullParser.START_TAG) {
				Node n = new Node(p.getName());
				for (int i = 0; i < p.getAttributeCount(); i++) n.attrs.put(p.getAttributeName(i), p.getAttributeValue(i));
				n.parent = cur;
				if (cur != null) cur.kids.add(n);
				else if (d.root == null) d.root = n;
				cur = n;
			} else if (ev == XmlPullParser.END_TAG) {
				if (cur != null) cur = cur.parent;
			} else if (ev == XmlPullParser.COMMENT) {
				if (cur != null) {
					Node c = new Node("#comment");
					c.text = p.getText();
					c.parent = cur;
					cur.kids.add(c);
				} else if (d.root == null) {
					d.head.add(p.getText());
				}
			} else if (ev == XmlPullParser.TEXT || ev == XmlPullParser.CDSECT || ev == XmlPullParser.ENTITY_REF) {
				if (cur != null && p.getText() != null && p.getText().trim().length() > 0) d.lossy = true;
			}
			ev = p.nextToken();
		}
		if (d.root == null) throw new Exception("Empty XML");
		return d;
	}

	/** Every element in document order (comments left out). The designer relies on this being the same order as XmlPreview. */
	ArrayList<Node> elements() {
		ArrayList<Node> out = new ArrayList<Node>();
		collect(root, out);
		return out;
	}

	private static void collect(Node n, ArrayList<Node> out) {
		if (n.isComment()) return;
		out.add(n);
		for (Node k : n.kids) collect(k, out);
	}

	// ------------------------------------------------------------------ editing

	void insert(Node parent, int index, Node child) {
		child.parent = parent;
		parent.kids.add(Math.max(0, Math.min(index, parent.kids.size())), child);
		ensureAndroidNs();
	}

	void remove(Node n) {
		if (n.parent != null) n.parent.kids.remove(n);
		n.parent = null;
	}

	static boolean isAncestor(Node maybeAncestor, Node n) {
		for (Node c = n; c != null; c = c.parent) if (c == maybeAncestor) return true;
		return false;
	}

	static Node copy(Node n) {
		Node c = new Node(n.tag);
		c.text = n.text;
		c.attrs.putAll(n.attrs);
		for (Node k : n.kids) {
			Node kc = copy(k);
			kc.parent = c;
			c.kids.add(kc);
		}
		return c;
	}

	/** An id that is not used yet: base + 1, base + 2... */
	String uniqueId(String base) {
		ArrayList<String> used = new ArrayList<String>();
		for (Node n : elements()) {
			String v = n.attrs.get("android:id");
			if (v != null && v.indexOf('/') > 0) used.add(v.substring(v.indexOf('/') + 1));
		}
		int i = 1;
		while (used.contains(base + i)) i++;
		return base + i;
	}

	/** New widgets use android: attributes, so the root has to declare that prefix. */
	void ensureAndroidNs() {
		if (root.attrs.containsKey("xmlns:android")) return;
		LinkedHashMap<String, String> old = new LinkedHashMap<String, String>(root.attrs);
		root.attrs.clear();
		root.attrs.put("xmlns:android", NS_ANDROID);
		root.attrs.putAll(old);
	}

	// ------------------------------------------------------------------ writing

	String write() {
		StringBuilder sb = new StringBuilder();
		if (declaration) sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
		for (String h : head) sb.append("<!--").append(h).append("-->\n");
		write(root, 0, sb);
		return sb.toString();
	}

	private static void write(Node n, int depth, StringBuilder sb) {
		StringBuilder ind = new StringBuilder();
		for (int i = 0; i < depth; i++) ind.append("    ");
		if (n.isComment()) {
			sb.append(ind).append("<!--").append(n.text).append("-->\n");
			return;
		}
		sb.append(ind).append('<').append(n.tag);
		for (Map.Entry<String, String> e : n.attrs.entrySet()) {
			sb.append('\n').append(ind).append("    ").append(e.getKey()).append("=\"").append(esc(e.getValue())).append('"');
		}
		if (n.kids.isEmpty()) {
			sb.append(" />\n");
			return;
		}
		sb.append(">\n");
		for (Node k : n.kids) write(k, depth + 1, sb);
		sb.append(ind).append("</").append(n.tag).append(">\n");
	}

	private static String esc(String v) {
		StringBuilder sb = new StringBuilder(v.length() + 8);
		for (int i = 0; i < v.length(); i++) {
			char c = v.charAt(i);
			switch (c) {
				case '&':
					sb.append("&amp;");
					break;
				case '<':
					sb.append("&lt;");
					break;
				case '"':
					sb.append("&quot;");
					break;
				case '\n':
					sb.append("&#10;");
					break;
				case '\r':
					sb.append("&#13;");
					break;
				case '\t':
					sb.append("&#9;");
					break;
				default:
					sb.append(c);
			}
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ what the tags can do

	/** Can this element hold other views? */
	static boolean isContainer(String tag) {
		String t = tag.substring(tag.lastIndexOf('.') + 1);
		return t.endsWith("Layout") || t.endsWith("ScrollView") || t.equals("CardView") || t.equals("RadioGroup") || t.equals("TableRow")
				|| t.equals("ViewGroup") || t.equals("MaterialCardView");
	}

	/** ScrollView and friends take exactly one child. */
	static boolean singleChild(String tag) {
		String t = tag.substring(tag.lastIndexOf('.') + 1);
		return t.equals("ScrollView") || t.equals("HorizontalScrollView") || t.equals("NestedScrollView");
	}

	/** Layout files start with a view, not with shape/selector/vector/resources and so on. */
	static boolean looksLikeLayout(String rootTag, String path) {
		String t = rootTag.substring(rootTag.lastIndexOf('.') + 1);
		String[] other = {"shape", "selector", "layer-list", "vector", "resources", "manifest", "menu", "paths", "animated-vector", "ripple", "inset", "adaptive-icon", "set", "rotate", "network-security-config", "PreferenceScreen", "level-list", "bitmap", "transition", "item"};
		for (String o : other) if (o.equalsIgnoreCase(t)) return false;
		String low = path == null ? "" : path.toLowerCase(Locale.ROOT).replace('\\', '/');
		return low.contains("/layout") || isContainer(t);
	}
}
