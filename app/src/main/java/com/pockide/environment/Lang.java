package com.pockide.environment;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Describes one language: keywords, comment markers, quoting rules. */
final class Lang {
	final String id, name;
	final Set<String> kw = new HashSet<String>();
	String line, bs, be, quotes = "";
	boolean triple, backtick, markup, css, json, annot, indent, html;
	String[] exts = new String[0];

	private Lang(String id, String name) {
		this.id = id;
		this.name = name;
	}

	private Lang kw(String words) {
		for (String w : words.split("\\s+")) if (w.length() > 0) kw.add(w);
		return this;
	}

	private Lang ext(String e) {
		exts = e.split(",");
		return this;
	}

	private Lang cm(String line, String bs, String be) {
		this.line = line;
		this.bs = bs;
		this.be = be;
		return this;
	}

	private Lang q(String quotes) {
		this.quotes = quotes;
		return this;
	}

	static final String C_KW = "break case continue default do else for goto if return switch while";

	static final Lang PLAIN = new Lang("text", "Plain Text").ext("txt,log,csv,gitignore");

	static final Lang JAVA = new Lang("java", "Java").ext("java,gradle,groovy")
			.kw(C_KW + " abstract assert boolean byte catch char class const double enum extends final finally float implements import "
					+ "instanceof int interface long native new package private protected public short static strictfp super synchronized "
					+ "this throw throws transient try void volatile var record sealed permits yield true false null def")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang KOTLIN = new Lang("kotlin", "Kotlin").ext("kt,kts")
			.kw("package import class interface fun val var object companion data sealed enum abstract open override private protected "
					+ "public internal final lateinit by lazy if else when for while do return break continue is in as typealias constructor "
					+ "init this super null true false try catch finally throw suspend inline reified operator infix vararg where get set out "
					+ "const tailrec annotation inner crossinline noinline external expect actual")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang JS = new Lang("js", "JavaScript").ext("js,mjs,cjs,jsx")
			.kw("break case catch class const continue debugger default delete do else export extends finally for function if import in "
					+ "instanceof let new return super switch this throw try typeof var void while with yield async await of static get set "
					+ "null undefined true false NaN Infinity")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang TS = new Lang("ts", "TypeScript").ext("ts,tsx")
			.kw("break case catch class const continue debugger default delete do else export extends finally for function if import in "
					+ "instanceof let new return super switch this throw try typeof var void while with yield async await of static get set "
					+ "null undefined true false NaN Infinity interface type enum implements namespace declare abstract readonly public "
					+ "private protected as is keyof any number string boolean unknown never")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang JSON = new Lang("json", "JSON").ext("json,webmanifest,poc").kw("true false null").q("\"");

	static final Lang CSS = new Lang("css", "CSS").ext("css,scss,less").cm(null, "/*", "*/").q("\"'");

	static final Lang HTML = new Lang("html", "HTML").ext("html,htm,xhtml,vue,svelte");

	static final Lang XML = new Lang("xml", "XML").ext("xml,svg,xsd,xsl,plist,iml");

	static final Lang PY = new Lang("python", "Python").ext("py,pyw")
			.kw("and as assert async await break class continue def del elif else except finally for from global if import in is lambda "
					+ "nonlocal not or pass raise return try while with yield None True False self cls")
			.cm("#", null, null).q("\"'");

	static final Lang C = new Lang("c", "C").ext("c,h")
			.kw(C_KW + " auto char const double enum extern float inline int long register short signed sizeof static struct typedef union "
					+ "unsigned void volatile NULL true false")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang CPP = new Lang("cpp", "C++").ext("cpp,cc,cxx,hpp,hh,hxx")
			.kw(C_KW + " auto char const double enum extern float inline int long register short signed sizeof static struct typedef union "
					+ "unsigned void volatile class namespace template typename public private protected virtual new delete this nullptr "
					+ "true false bool using override final constexpr")
			.cm("//", "/*", "*/").q("\"'");

	static final Lang SH = new Lang("shell", "Shell").ext("sh,bash,zsh")
			.kw("if then else elif fi for while do done case esac function in echo exit return export local")
			.cm("#", null, null).q("\"'");

	static final Lang YAML = new Lang("yaml", "YAML").ext("yml,yaml,toml,ini,properties,env")
			.kw("true false null yes no").cm("#", null, null).q("\"'");

	static final Lang MD = new Lang("markdown", "Markdown").ext("md,markdown");

	static final Lang[] ALL = {JAVA, KOTLIN, JS, TS, JSON, CSS, HTML, XML, PY, C, CPP, SH, YAML, MD, PLAIN};

	static {
		JAVA.annot = KOTLIN.annot = TS.annot = PY.annot = CSS.annot = true;
		KOTLIN.triple = PY.triple = true;
		JAVA.triple = false;
		JS.backtick = TS.backtick = true;
		HTML.markup = XML.markup = true;
		HTML.html = true;
		CSS.css = true;
		JSON.json = true;
		PY.indent = YAML.indent = HTML.indent = XML.indent = MD.indent = true;
	}

	static Lang forFile(String fileName) {
		String n = fileName.toLowerCase(Locale.ROOT);
		int dot = n.lastIndexOf('.');
		String e = dot >= 0 ? n.substring(dot + 1) : n;
		for (Lang l : ALL) for (String x : l.exts) if (x.equals(e)) return l;
		return PLAIN;
	}

	/** Comment prefix used by toggle-comment, or null when the language has no comments. */
	String lineComment() {
		return line;
	}

	@Override
	public String toString() {
		return name;
	}
}
