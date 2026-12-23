package com.pockide.environment;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Suggestion engine: snippets, keywords and words found in the open document. */
final class Complete {
	static final int SNIPPET = 0, KEYWORD = 1, WORD = 2;

	static final class Item {
		final String label, insert;
		final int kind;

		Item(String label, String insert, int kind) {
			this.label = label;
			this.insert = insert;
			this.kind = kind;
		}
	}

	private static final HashMap<String, LinkedHashMap<String, String>> SNIPS = new HashMap<String, LinkedHashMap<String, String>>();

	private static void sn(String lang, String trigger, String body) {
		LinkedHashMap<String, String> m = SNIPS.get(lang);
		if (m == null) {
			m = new LinkedHashMap<String, String>();
			SNIPS.put(lang, m);
		}
		m.put(trigger, body);
	}

	static {
		// \n = newline (auto indented), \t = one indent unit, $0 = caret position
		sn("java", "main", "public static void main(String[] args) {\n\t$0\n}");
		sn("java", "sout", "System.out.println($0);");
		sn("java", "fori", "for (int i = 0; i < $0; i++) {\n\t\n}");
		sn("java", "foreach", "for (String item : $0) {\n\t\n}");
		sn("java", "if", "if ($0) {\n\t\n}");
		sn("java", "ifelse", "if ($0) {\n\t\n} else {\n\t\n}");
		sn("java", "while", "while ($0) {\n\t\n}");
		sn("java", "try", "try {\n\t$0\n} catch (Exception e) {\n\te.printStackTrace();\n}");
		sn("java", "class", "public class $0 {\n\t\n}");
		sn("java", "method", "public void $0() {\n\t\n}");
		sn("java", "toast", "Toast.makeText(this, \"$0\", Toast.LENGTH_SHORT).show();");
		sn("java", "log", "Log.d(\"TAG\", \"$0\");");
		sn("java", "onclick", "view.setOnClickListener(new View.OnClickListener() {\n\t@Override\n\tpublic void onClick(View v) {\n\t\t$0\n\t}\n});");
		sn("java", "switch", "switch ($0) {\n\tcase 1:\n\t\tbreak;\n\tdefault:\n\t\tbreak;\n}");
		sn("kotlin", "main", "fun main() {\n\t$0\n}");
		sn("kotlin", "fun", "fun $0() {\n\t\n}");
		sn("kotlin", "println", "println($0)");
		sn("kotlin", "for", "for (i in 0 until $0) {\n\t\n}");
		sn("kotlin", "if", "if ($0) {\n\t\n}");
		sn("kotlin", "ifelse", "if ($0) {\n\t\n} else {\n\t\n}");
		sn("kotlin", "when", "when ($0) {\n\t1 -> {}\n\telse -> {}\n}");
		sn("kotlin", "class", "class $0 {\n\t\n}");
		sn("kotlin", "data", "data class $0(val name: String)");
		sn("kotlin", "try", "try {\n\t$0\n} catch (e: Exception) {\n\te.printStackTrace()\n}");
		sn("kotlin", "lateinit", "lateinit var $0: String");
		sn("kotlin", "toast", "Toast.makeText(this, \"$0\", Toast.LENGTH_SHORT).show()");
		sn("js", "log", "console.log($0);");
		sn("js", "fn", "function $0() {\n\t\n}");
		sn("js", "arrow", "const $0 = () => {\n\t\n};");
		sn("js", "for", "for (let i = 0; i < $0; i++) {\n\t\n}");
		sn("js", "foreach", "$0.forEach((item) => {\n\t\n});");
		sn("js", "if", "if ($0) {\n\t\n}");
		sn("js", "try", "try {\n\t$0\n} catch (err) {\n\tconsole.error(err);\n}");
		sn("js", "fetch", "fetch($0)\n\t.then((res) => res.json())\n\t.then((data) => console.log(data))\n\t.catch((err) => console.error(err));");
		sn("js", "qs", "document.querySelector('$0')");
		sn("js", "listener", "$0.addEventListener('click', (e) => {\n\t\n});");
		sn("js", "timeout", "setTimeout(() => {\n\t$0\n}, 1000);");
		sn("js", "async", "async function $0() {\n\t\n}");
		sn("python", "def", "def $0():\n\t");
		sn("python", "class", "class $0:\n\tdef __init__(self):\n\t\t");
		sn("python", "for", "for i in range($0):\n\t");
		sn("python", "if", "if $0:\n\t");
		sn("python", "ifmain", "if __name__ == \"__main__\":\n\t$0");
		sn("python", "try", "try:\n\t$0\nexcept Exception as e:\n\tprint(e)");
		sn("python", "print", "print($0)");
		sn("css", "flex", "display: flex;\nalign-items: center;\njustify-content: center;");
		sn("css", "grid", "display: grid;\ngrid-template-columns: repeat(3, 1fr);\ngap: 1rem;");
		sn("css", "center", "margin: 0 auto;\ntext-align: center;");
		sn("css", "media", "@media (max-width: 600px) {\n\t$0\n}");
		sn("css", "abs", "position: absolute;\ntop: 0;\nleft: 0;");
		sn("css", "transition", "transition: all 0.3s ease;");
		sn("html", "html5", "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n\t<meta charset=\"UTF-8\">\n\t<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n\t<title>$0</title>\n</head>\n<body>\n\t\n</body>\n</html>");
		sn("html", "div", "<div>$0</div>");
		sn("html", "span", "<span>$0</span>");
		sn("html", "p", "<p>$0</p>");
		sn("html", "a", "<a href=\"$0\"></a>");
		sn("html", "img", "<img src=\"$0\" alt=\"\">");
		sn("html", "ul", "<ul>\n\t<li>$0</li>\n</ul>");
		sn("html", "button", "<button id=\"$0\"></button>");
		sn("html", "input", "<input type=\"text\" name=\"$0\">");
		sn("html", "form", "<form action=\"$0\" method=\"post\">\n\t\n</form>");
		sn("html", "link", "<link rel=\"stylesheet\" href=\"$0\">");
		sn("html", "script", "<script src=\"$0\"></script>");
		sn("html", "style", "<style>\n\t$0\n</style>");
		sn("html", "table", "<table>\n\t<tr>\n\t\t<td>$0</td>\n\t</tr>\n</table>");
		sn("html", "h1", "<h1>$0</h1>");
		sn("html", "h2", "<h2>$0</h2>");
		sn("html", "section", "<section>\n\t$0\n</section>");
		sn("c", "main", "int main(void) {\n\t$0\n\treturn 0;\n}");
		sn("c", "for", "for (int i = 0; i < $0; i++) {\n\t\n}");
		sn("cpp", "main", "int main() {\n\t$0\n\treturn 0;\n}");
		sn("cpp", "for", "for (int i = 0; i < $0; i++) {\n\t\n}");
		sn("ts", "interface", "interface $0 {\n\t\n}");
		SNIPS.put("ts", merge(SNIPS.get("ts"), SNIPS.get("js")));
		sn("shell", "if", "if [ $0 ]; then\n\t\nfi");
	}

	private static LinkedHashMap<String, String> merge(LinkedHashMap<String, String> a, LinkedHashMap<String, String> b) {
		LinkedHashMap<String, String> m = new LinkedHashMap<String, String>();
		if (a != null) m.putAll(a);
		if (b != null) for (Map.Entry<String, String> e : b.entrySet()) if (!m.containsKey(e.getKey())) m.put(e.getKey(), e.getValue());
		return m;
	}

	static ArrayList<Item> suggest(Lang lang, String prefix, Collection<String> words, int max) {
		ArrayList<Item> out = new ArrayList<Item>();
		if (prefix.length() == 0) return out;
		String lp = prefix.toLowerCase(Locale.ROOT);
		HashMap<String, Boolean> seen = new HashMap<String, Boolean>();
		LinkedHashMap<String, String> sm = SNIPS.get(lang.id);
		if (sm != null) {
			for (Map.Entry<String, String> e : sm.entrySet()) {
				if (e.getKey().toLowerCase(Locale.ROOT).startsWith(lp)) {
					out.add(new Item(e.getKey(), e.getValue(), SNIPPET));
					seen.put(e.getKey(), true);
				}
			}
		}
		ArrayList<String> kws = new ArrayList<String>();
		for (String k : lang.kw) if (k.toLowerCase(Locale.ROOT).startsWith(lp) && !seen.containsKey(k)) kws.add(k);
		java.util.Collections.sort(kws);
		for (String k : kws) {
			out.add(new Item(k, k, KEYWORD));
			seen.put(k, true);
		}
		ArrayList<String> ws = new ArrayList<String>();
		if (words != null) {
			for (String w : words) {
				if (w.length() > prefix.length() && w.toLowerCase(Locale.ROOT).startsWith(lp) && !seen.containsKey(w)) ws.add(w);
			}
		}
		java.util.Collections.sort(ws, new java.util.Comparator<String>() {
			@Override
			public int compare(String a, String b) {
				int d = a.length() - b.length();
				return d != 0 ? d : a.compareTo(b);
			}
		});
		for (String w : ws) out.add(new Item(w, w, WORD));
		if (out.size() > max) return new ArrayList<Item>(out.subList(0, max));
		if (out.size() == 1 && out.get(0).kind != SNIPPET && out.get(0).label.equals(prefix)) out.clear();
		return out;
	}

	/** Collect identifier-like words (length >= 3) from text. */
	static java.util.HashSet<String> words(String text) {
		java.util.HashSet<String> s = new java.util.HashSet<String>();
		int n = Math.min(text.length(), 600000);
		int i = 0;
		while (i < n && s.size() < 20000) {
			char c = text.charAt(i);
			if (Character.isJavaIdentifierStart(c)) {
				int j = i + 1;
				while (j < n && (Character.isJavaIdentifierPart(text.charAt(j)) || text.charAt(j) == '-')) j++;
				if (j - i >= 3 && j - i <= 40) s.add(text.substring(i, j));
				i = j;
			} else i++;
		}
		return s;
	}
}
