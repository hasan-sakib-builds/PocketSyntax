package com.pockide.environment;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;

/** WebView preview with mobile/desktop viewport toggle, console viewer and JS error capture. */
final class PreviewView extends LinearLayout {
	private final VTheme th;
	private final WebView web;
	private final ListView consoleList;
	private final ArrayList<CharSequence> lines = new ArrayList<CharSequence>();
	private final ArrayAdapter<CharSequence> adapter;
	private final LinearLayout consolePanel;
	private final FrameLayout webHolder;
	private boolean desktop;
	private int errors;
	private File current;
	private Runnable onErrors;

	private static final String INJECT = "(function(){if(window.__vc)return;window.__vc=1;"
			+ "window.addEventListener('unhandledrejection',function(e){console.error('Unhandled promise rejection: '+(e.reason&&e.reason.stack||e.reason));});"
			+ "window.addEventListener('error',function(e){if(e.target&&e.target!==window&&(e.target.src||e.target.href)){console.error('Failed to load: '+(e.target.src||e.target.href));}},true);})();";

	@SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
	PreviewView(Context c, VTheme t) {
		super(c);
		th = t;
		setOrientation(VERTICAL);
		setBackgroundColor(t.bg);
		webHolder = new FrameLayout(c);
		webHolder.setBackgroundColor(0xFF444444);
		web = new WebView(c);
		WebSettings s = web.getSettings();
		s.setJavaScriptEnabled(true);
		s.setDomStorageEnabled(true);
		s.setAllowFileAccess(true);
		s.setBuiltInZoomControls(true);
		s.setDisplayZoomControls(false);
		s.setUseWideViewPort(true);
		try {
			s.setAllowFileAccessFromFileURLs(true);
		} catch (Throwable ignored) {
		}
		web.setBackgroundColor(0xFFFFFFFF);
		web.setWebViewClient(new WebViewClient() {
			@Override
			public void onPageStarted(WebView v, String url, android.graphics.Bitmap b) {
				v.evaluateJavascript(INJECT, null);
			}

			@Override
			public void onPageFinished(WebView v, String url) {
				v.evaluateJavascript(INJECT, null);
				if (desktop) {
					v.evaluateJavascript("(function(){var m=document.querySelector('meta[name=viewport]');if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}m.content='width=1280';})()", null);
				}
			}
		});
		web.setWebChromeClient(new WebChromeClient() {
			@Override
			public boolean onConsoleMessage(ConsoleMessage m) {
				String lvl = m.messageLevel().name();
				String src = m.sourceId() == null ? "" : m.sourceId();
				int sl = src.lastIndexOf('/');
				if (sl >= 0) src = src.substring(sl + 1);
				log(lvl, m.message() + (src.length() > 0 ? "  (" + src + ":" + m.lineNumber() + ")" : ""));
				return true;
			}
		});
		webHolder.addView(web, new FrameLayout.LayoutParams(-1, -1));
		addView(webHolder, new LayoutParams(-1, 0, 1f));

		consolePanel = new LinearLayout(c);
		consolePanel.setOrientation(VERTICAL);
		consolePanel.setVisibility(GONE);
		consolePanel.setBackgroundColor(t.bar);
		LinearLayout head = new LinearLayout(c);
		head.setGravity(Gravity.CENTER_VERTICAL);
		TextView title = new TextView(c);
		title.setText("Console");
		title.setTextColor(t.fg);
		title.setPadding(dp(10), dp(6), dp(10), dp(6));
		head.addView(title, new LayoutParams(0, -2, 1f));
		TextView clear = new TextView(c);
		clear.setText("Clear");
		clear.setTextColor(t.accent);
		clear.setPadding(dp(12), dp(6), dp(12), dp(6));
		clear.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View v) {
				lines.clear();
				errors = 0;
				adapter.notifyDataSetChanged();
				if (onErrors != null) onErrors.run();
			}
		});
		head.addView(clear);
		consolePanel.addView(head);
		consoleList = new ListView(c);
		consoleList.setDivider(null);
		consoleList.setTranscriptMode(ListView.TRANSCRIPT_MODE_ALWAYS_SCROLL);
		adapter = new ArrayAdapter<CharSequence>(c, android.R.layout.simple_list_item_1, lines) {
			@Override
			public View getView(int p, View cv, ViewGroup parent) {
				TextView tv = (TextView) super.getView(p, cv, parent);
				tv.setTypeface(Typeface.MONOSPACE);
				tv.setTextSize(12);
				tv.setPadding(dp(10), dp(3), dp(10), dp(3));
				tv.setTextColor(th.fg);
				return tv;
			}
		};
		consoleList.setAdapter(adapter);
		consolePanel.addView(consoleList, new LayoutParams(-1, 0, 1f));
		final EditText eval = new EditText(c);
		eval.setHint("> run JavaScript");
		eval.setHintTextColor(t.muted);
		eval.setTextColor(t.fg);
		eval.setTypeface(Typeface.MONOSPACE);
		eval.setTextSize(13);
		eval.setSingleLine(true);
		eval.setImeOptions(EditorInfo.IME_ACTION_SEND);
		eval.setBackgroundColor(t.bg);
		eval.setPadding(dp(10), dp(8), dp(10), dp(8));
		eval.setOnEditorActionListener(new TextView.OnEditorActionListener() {
			@Override
			public boolean onEditorAction(TextView v, int id, android.view.KeyEvent e) {
				final String code = v.getText().toString();
				if (code.trim().length() == 0) return true;
				log("LOG", "> " + code);
				web.evaluateJavascript("(function(){try{return String(eval(" + quote(code) + "))}catch(e){return 'Error: '+e}})()",
						new android.webkit.ValueCallback<String>() {
							@Override
							public void onReceiveValue(String r) {
								log(r != null && r.startsWith("\"Error") ? "ERROR" : "LOG", "< " + r);
							}
						});
				v.setText("");
				return true;
			}
		});
		consolePanel.addView(eval, new LayoutParams(-1, -2));
		addView(consolePanel, new LayoutParams(-1, dp(220)));
	}

	private int dp(int v) {
		return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
	}

	private static String quote(String s) {
		StringBuilder sb = new StringBuilder("\"");
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' || c == '\\') sb.append('\\').append(c);
			else if (c == '\n') sb.append("\\n");
			else if (c == '\r') {
			} else sb.append(c);
		}
		return sb.append('"').toString();
	}

	void setOnErrors(Runnable r) {
		onErrors = r;
	}

	int errorCount() {
		return errors;
	}

	void log(String level, String msg) {
		int color = th.fg;
		String tag = level;
		if (level.equals("ERROR")) {
			color = 0xFFF14C4C;
			errors++;
		} else if (level.equals("WARNING")) color = 0xFFE5C07B;
		else if (level.equals("DEBUG") || level.equals("TIP")) color = th.muted;
		SpannableString sp = new SpannableString("[" + tag.toLowerCase() + "] " + msg);
		sp.setSpan(new ForegroundColorSpan(color), 0, sp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		lines.add(sp);
		if (lines.size() > 500) lines.remove(0);
		adapter.notifyDataSetChanged();
		if (onErrors != null) onErrors.run();
	}

	void load(File f) {
		current = f;
		lines.clear();
		errors = 0;
		adapter.notifyDataSetChanged();
		web.loadUrl("file://" + f.getAbsolutePath());
	}

	void reload() {
		if (current != null) load(current);
	}

	boolean toggleDesktop() {
		desktop = !desktop;
		WebSettings s = web.getSettings();
		s.setLoadWithOverviewMode(desktop);
		s.setUserAgentString(desktop
				? "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
				: null);
		reload();
		return desktop;
	}

	boolean toggleConsole() {
		boolean show = consolePanel.getVisibility() != VISIBLE;
		consolePanel.setVisibility(show ? VISIBLE : GONE);
		return show;
	}

	void destroy() {
		web.loadUrl("about:blank");
		web.destroy();
	}
}
