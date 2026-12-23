package com.pockide.environment;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

/** Shows the crash report that SketchApplication caught. */
public class DebugActivity extends AppCompatActivity {

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		setTitle("PocketSyntax crashed");

		final String error = getIntent() == null || getIntent().getStringExtra("error") == null
				? "No error details were passed."
				: getIntent().getStringExtra("error");

		LinearLayout root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);

		ScrollView scroll = new ScrollView(this);
		TextView text = new TextView(this);
		int p = (int) (16 * getResources().getDisplayMetrics().density);
		text.setPadding(p, p, p, p);
		text.setTypeface(Typeface.MONOSPACE);
		text.setTextSize(12);
		text.setTextIsSelectable(true);
		text.setText(error);
		scroll.addView(text);
		root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

		Button copy = new Button(this);
		copy.setText("Copy error");
		copy.setOnClickListener(v -> {
			ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
			if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("error", error));
			Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
		});
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
		lp.gravity = Gravity.CENTER_HORIZONTAL;
		lp.setMargins(p, 0, p, p);
		root.addView(copy, lp);

		setContentView(root);
	}
}
