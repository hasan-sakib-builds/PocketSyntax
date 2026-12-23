package com.pockide.environment;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;

/**
 * A real Gradle project that Android Studio opens as-is, plus one project.poc (JSON) that describes the app.
 * Exporting a project that has project.poc produces a single .poc bundle (a zip, like Sketchware's .swb);
 * rename it to .zip and it opens in Android Studio.
 *
 * Layout (same as Android Studio's "Empty Views Activity"):
 *   project.poc, settings.gradle, build.gradle, gradle.properties, gradle/wrapper/gradle-wrapper.properties
 *   app/build.gradle, app/proguard-rules.pro
 *   app/src/main/AndroidManifest.xml
 *   app/src/main/java/&lt;package path&gt;/MainActivity.java
 *   app/src/main/res/{layout,values,drawable,mipmap-anydpi-v26,mipmap-anydpi,xml}/...
 *   app/src/test/java/..., app/src/androidTest/java/...
 */
final class AndroidProject {
	/** Name of the project descriptor; its presence marks a folder as an Android project. */
	static final String FILE = "project.poc";
	static final int FORMAT = 1;
	/** Google Play requires new apps and updates to target API 36 (from 31 Aug 2026). */
	static final int TARGET_SDK = 36;
	static final String AGP = "8.13.2";
	static final String GRADLE = "8.13";

	private static final HashSet<String> KEYWORDS = new HashSet<String>(Arrays.asList(
			"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
			"double", "else", "enum", "extends", "false", "final", "finally", "float", "for", "goto", "if", "implements", "import",
			"instanceof", "int", "interface", "long", "native", "new", "null", "package", "private", "protected", "public", "return",
			"short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "true", "try",
			"void", "volatile", "while"));

	private AndroidProject() {
	}

	static boolean isProject(File dir) {
		return new File(dir, FILE).isFile();
	}

	/** "My App 2" -> "com.example.myapp2". Always a valid Java package name. */
	static String packageFor(String projectName) {
		StringBuilder sb = new StringBuilder();
		String n = projectName == null ? "" : projectName.toLowerCase(Locale.ROOT);
		for (int i = 0; i < n.length(); i++) {
			char c = n.charAt(i);
			if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
		}
		String s = sb.toString();
		if (s.length() == 0) s = "app";
		if (Character.isDigit(s.charAt(0))) s = "app" + s;
		if (KEYWORDS.contains(s)) s = s + "app";
		return "com.example." + s;
	}

	static JSONObject readMeta(File dir) {
		try {
			return new JSONObject(Fs.read(new File(dir, FILE)));
		} catch (Exception e) {
			return null;
		}
	}

	/** Package name from project.poc, or null when the folder is not an Android project (or the file is damaged). */
	static String packageOf(File dir) {
		JSONObject m = readMeta(dir);
		if (m == null) return null;
		String p = m.optString("package", "");
		return p.length() == 0 ? null : p;
	}

	/** Relative path of the launcher activity, so a new project opens straight into code. */
	static String entry(File dir) {
		String pkg = packageOf(dir);
		if (pkg == null) return "project.poc";
		return "app/src/main/java/" + pkg.replace('.', '/') + "/MainActivity.java";
	}

	/** Everything the new-project sheet can ask for. Empty / default values give the plain template. */
	static final class Options {
		String appName = "", pkg = "", versionName = "1.0", appClass = "";
		int versionCode = 1, minSdk = 21, compileSdk = TARGET_SDK, targetSdk = TARGET_SDK, rounding = 22;
		Bitmap icon;
	}

	static String sdkName(int api) {
		switch (api) {
			case 21: return "21 (Android 5.0)";
			case 22: return "22 (Android 5.1)";
			case 23: return "23 (Android 6.0)";
			case 24: return "24 (Android 7.0)";
			case 25: return "25 (Android 7.1)";
			case 26: return "26 (Android 8.0)";
			case 27: return "27 (Android 8.1)";
			case 28: return "28 (Android 9)";
			case 29: return "29 (Android 10)";
			case 30: return "30 (Android 11)";
			case 31: return "31 (Android 12)";
			case 32: return "32 (Android 12L)";
			case 33: return "33 (Android 13)";
			case 34: return "34 (Android 14)";
			case 35: return "35 (Android 15)";
			case 36: return "36 (Android 16)";
			default: return String.valueOf(api);
		}
	}

	static boolean validPackage(String p) {
		if (p == null || !p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) return false;
		for (String part : p.split("\\.")) if (KEYWORDS.contains(part)) return false;
		return true;
	}

	/** Optional application class: "App", ".App" or a full name such as "com.me.App". */
	static boolean validClass(String c) {
		return c != null && c.matches("\\.?[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*") && !KEYWORDS.contains(c.substring(c.lastIndexOf('.') + 1));
	}

	/** Full class name of the application class, or "" when none was asked for. */
	private static String fullClass(String pkg, String c) {
		c = c == null ? "" : c.trim();
		if (c.length() == 0) return "";
		if (c.startsWith(".")) return pkg + c;
		if (c.indexOf('.') >= 0) return c;
		return pkg + "." + c;
	}

	/** Square, centre-cropped icon with rounded corners (pct = percent of the size, 50 = circle). */
	static Bitmap renderIcon(Bitmap src, int size, int pct) {
		int w = src.getWidth(), h = src.getHeight(), side = Math.min(w, h);
		Bitmap crop = Bitmap.createBitmap(src, (w - side) / 2, (h - side) / 2, side, side);
		Bitmap scaled = Bitmap.createScaledBitmap(crop, size, size, true);
		Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
		Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
		p.setShader(new BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
		float r = size * Math.max(0, Math.min(50, pct)) / 100f;
		new Canvas(out).drawRoundRect(new RectF(0, 0, size, size), r, r, p);
		return out;
	}

	private static void savePng(File f, Bitmap b) {
		try {
			f.getParentFile().mkdirs();
			FileOutputStream os = new FileOutputStream(f);
			b.compress(Bitmap.CompressFormat.PNG, 100, os);
			os.close();
		} catch (Exception ignored) {
		}
	}

	private static void writeIcons(File dir, Bitmap src, int pct) {
		String[] d = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
		int[] px = {48, 72, 96, 144, 192};
		for (int i = 0; i < d.length; i++) {
			String base = "app/src/main/res/mipmap-" + d[i] + "/";
			savePng(new File(dir, base + "ic_launcher.png"), renderIcon(src, px[i], pct));
			savePng(new File(dir, base + "ic_launcher_round.png"), renderIcon(src, px[i], 50));
		}
	}

	private static String clean(String s) {
		return s.replace("'", "").replace("\\", "").replace("\n", " ").trim();
	}

	static void create(File dir) {
		create(dir, null);
	}

	static void create(File dir, Options o) {
		if (o == null) o = new Options();
		String name = dir.getName();
		String appName = o.appName == null || o.appName.trim().length() == 0 ? name : o.appName.trim();
		String pkg = o.pkg == null || o.pkg.trim().length() == 0 ? packageFor(name) : o.pkg.trim();
		String vName = o.versionName == null || clean(o.versionName).length() == 0 ? "1.0" : clean(o.versionName);
		String cls = fullClass(pkg, o.appClass);
		String pp = pkg.replace('.', '/');
		dir.mkdirs();
		try {
			JSONObject m = new JSONObject();
			m.put("format", FORMAT);
			m.put("name", name);
			m.put("appName", appName);
			m.put("package", pkg);
			m.put("versionCode", Math.max(1, o.versionCode));
			m.put("versionName", vName);
			m.put("minSdk", o.minSdk);
			m.put("compileSdk", o.compileSdk);
			m.put("targetSdk", o.targetSdk);
			m.put("agp", AGP);
			m.put("gradle", GRADLE);
			m.put("mainActivity", ".MainActivity");
			if (cls.length() > 0) m.put("applicationClass", cls);
			m.put("dependencies", new JSONArray());
			Fs.write(new File(dir, FILE), m.toString(2) + "\n");
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		// project root
		Fs.write(new File(dir, ".gitignore"), gitignore());
		Fs.write(new File(dir, "settings.gradle"), settingsGradle(name));
		Fs.write(new File(dir, "build.gradle"), "plugins {\n    id 'com.android.application' version '" + AGP + "' apply false\n}\n");
		Fs.write(new File(dir, "gradle.properties"),
				"org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8\nandroid.useAndroidX=true\nandroid.nonTransitiveRClass=true\n");
		Fs.write(new File(dir, "gradle/wrapper/gradle-wrapper.properties"), wrapper());
		// app module
		Fs.write(new File(dir, "app/build.gradle"), appGradle(pkg, o.compileSdk, o.minSdk, o.targetSdk, Math.max(1, o.versionCode), vName));
		Fs.write(new File(dir, "app/proguard-rules.pro"), "# Add project specific ProGuard rules here.\n# https://developer.android.com/build/shrink-code\n");
		Fs.write(new File(dir, "app/src/main/AndroidManifest.xml"), manifest(cls.startsWith(pkg + ".") ? cls.substring(pkg.length()) : cls));
		Fs.write(new File(dir, "app/src/main/java/" + pp + "/MainActivity.java"), activity(pkg));
		if (cls.length() > 0) {
			int dot = cls.lastIndexOf('.');
			String cp = dot < 0 ? pkg : cls.substring(0, dot), simple = cls.substring(dot + 1);
			Fs.write(new File(dir, "app/src/main/java/" + cp.replace('.', '/') + "/" + simple + ".java"), applicationClass(cp, simple));
		}
		Fs.write(new File(dir, "app/src/test/java/" + pp + "/ExampleUnitTest.java"), unitTest(pkg));
		Fs.write(new File(dir, "app/src/androidTest/java/" + pp + "/ExampleInstrumentedTest.java"), instrumentedTest(pkg));
		// resources
		String res = "app/src/main/res/";
		Fs.write(new File(dir, res + "layout/activity_main.xml"), layout());
		Fs.write(new File(dir, res + "values/strings.xml"), strings(appName));
		Fs.write(new File(dir, res + "values/themes.xml"), "<resources>\n    <style name=\"Theme.App\" parent=\"Theme.Material3.DayNight\" />\n</resources>\n");
		Fs.write(new File(dir, res + "values/colors.xml"), "<resources>\n    <color name=\"ic_launcher_background\">#3DDC84</color>\n</resources>\n");
		if (o.icon != null) {
			// own PNG icons for every density (adaptive xml would override them on Android 8+, so it is not written)
			writeIcons(dir, o.icon, o.rounding);
		} else {
			Fs.write(new File(dir, res + "drawable/ic_launcher_foreground.xml"), iconForeground());
			Fs.write(new File(dir, res + "mipmap-anydpi-v26/ic_launcher.xml"), adaptiveIcon());
			Fs.write(new File(dir, res + "mipmap-anydpi-v26/ic_launcher_round.xml"), adaptiveIcon());
			Fs.write(new File(dir, res + "mipmap-anydpi/ic_launcher.xml"), legacyIcon());
			Fs.write(new File(dir, res + "mipmap-anydpi/ic_launcher_round.xml"), legacyIcon());
		}
		Fs.write(new File(dir, res + "xml/backup_rules.xml"), q("<?xml version=`1.0` encoding=`utf-8`?>\n<full-backup-content>\n</full-backup-content>\n"));
		Fs.write(new File(dir, res + "xml/data_extraction_rules.xml"),
				q("<?xml version=`1.0` encoding=`utf-8`?>\n<data-extraction-rules>\n    <cloud-backup>\n    </cloud-backup>\n</data-extraction-rules>\n"));
	}

	private static String applicationClass(String pkg, String simple) {
		return "package " + pkg + ";\n\n"
				+ "import android.app.Application;\n\n"
				+ "public class " + simple + " extends Application {\n\n"
				+ "    @Override\n"
				+ "    public void onCreate() {\n"
				+ "        super.onCreate();\n"
				+ "    }\n"
				+ "}\n";
	}

	// Backtick stands in for a double quote so the XML below stays readable.
	private static String q(String s) {
		return s.replace('`', '"');
	}

	private static String xml(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "\\\"").replace("'", "\\'");
	}

	private static String gitignore() {
		return "*.iml\n.gradle/\n/local.properties\n/.idea/\n.DS_Store\n/build/\n/captures/\n.externalNativeBuild/\n.cxx/\n"
				+ "app/build/\n*.apk\n*.aab\n*.jks\n*.keystore\n";
	}

	private static String settingsGradle(String name) {
		return "pluginManagement {\n    repositories {\n        google()\n        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n"
				+ "dependencyResolutionManagement {\n    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)\n    repositories {\n        google()\n        mavenCentral()\n        maven { url 'https://jitpack.io' }\n    }\n}\n\n"
				+ "rootProject.name = \"" + name.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\"\n"
				+ "include ':app'\n";
	}

	private static String wrapper() {
		return "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
				+ "distributionUrl=https\\://services.gradle.org/distributions/gradle-" + GRADLE + "-bin.zip\n"
				+ "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n";
	}

	private static String appGradle(String pkg, int compileSdk, int minSdk, int targetSdk, int versionCode, String versionName) {
		return "plugins {\n    id 'com.android.application'\n}\n\n"
				+ "android {\n"
				+ "    namespace '" + pkg + "'\n"
				+ "    compileSdk " + compileSdk + "\n\n"
				+ "    defaultConfig {\n"
				+ "        applicationId '" + pkg + "'\n"
				+ "        minSdk " + minSdk + "\n"
				+ "        targetSdk " + targetSdk + "\n"
				+ "        versionCode " + versionCode + "\n"
				+ "        versionName '" + versionName + "'\n\n"
				+ "        testInstrumentationRunner 'androidx.test.runner.AndroidJUnitRunner'\n"
				+ "    }\n\n"
				+ "    buildTypes {\n"
				+ "        release {\n"
				+ "            minifyEnabled true\n"
				+ "            proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'\n"
				+ "        }\n"
				+ "    }\n\n"
				+ "    compileOptions {\n"
				+ "        sourceCompatibility JavaVersion.VERSION_17\n"
				+ "        targetCompatibility JavaVersion.VERSION_17\n"
				+ "    }\n"
				+ "}\n\n"
				+ "dependencies {\n"
				+ "    implementation 'androidx.appcompat:appcompat:1.7.1'\n"
				+ "    implementation 'com.google.android.material:material:1.13.0'\n"
				+ "    testImplementation 'junit:junit:4.13.2'\n"
				+ "    androidTestImplementation 'androidx.test.ext:junit:1.2.1'\n"
				+ "    androidTestImplementation 'androidx.test.espresso:espresso-core:3.6.1'\n"
				+ "}\n";
	}

	private static String manifest(String appClass) {
		return q("<?xml version=`1.0` encoding=`utf-8`?>\n"
				+ "<manifest xmlns:android=`http://schemas.android.com/apk/res/android`>\n\n"
				+ "    <application\n"
				+ (appClass.length() > 0 ? "        android:name=`" + appClass + "`\n" : "")
				+ "        android:allowBackup=`true`\n"
				+ "        android:dataExtractionRules=`@xml/data_extraction_rules`\n"
				+ "        android:fullBackupContent=`@xml/backup_rules`\n"
				+ "        android:icon=`@mipmap/ic_launcher`\n"
				+ "        android:label=`@string/app_name`\n"
				+ "        android:roundIcon=`@mipmap/ic_launcher_round`\n"
				+ "        android:supportsRtl=`true`\n"
				+ "        android:theme=`@style/Theme.App`>\n"
				+ "        <activity\n"
				+ "            android:name=`.MainActivity`\n"
				+ "            android:exported=`true`>\n"
				+ "            <intent-filter>\n"
				+ "                <action android:name=`android.intent.action.MAIN` />\n"
				+ "                <category android:name=`android.intent.category.LAUNCHER` />\n"
				+ "            </intent-filter>\n"
				+ "        </activity>\n"
				+ "    </application>\n\n"
				+ "</manifest>\n");
	}

	private static String activity(String pkg) {
		return "package " + pkg + ";\n\n"
				+ "import android.os.Bundle;\n"
				+ "import android.widget.TextView;\n\n"
				+ "import androidx.appcompat.app.AppCompatActivity;\n\n"
				+ "public class MainActivity extends AppCompatActivity {\n\n"
				+ "    @Override\n"
				+ "    protected void onCreate(Bundle savedInstanceState) {\n"
				+ "        super.onCreate(savedInstanceState);\n"
				+ "        setContentView(R.layout.activity_main);\n"
				+ "        TextView title = findViewById(R.id.title);\n"
				+ "        title.setText(R.string.hello);\n"
				+ "    }\n"
				+ "}\n";
	}

	private static String unitTest(String pkg) {
		return "package " + pkg + ";\n\n"
				+ "import static org.junit.Assert.assertEquals;\n\n"
				+ "import org.junit.Test;\n\n"
				+ "public class ExampleUnitTest {\n"
				+ "    @Test\n"
				+ "    public void addition_isCorrect() {\n"
				+ "        assertEquals(4, 2 + 2);\n"
				+ "    }\n"
				+ "}\n";
	}

	private static String instrumentedTest(String pkg) {
		return "package " + pkg + ";\n\n"
				+ "import static org.junit.Assert.assertEquals;\n\n"
				+ "import android.content.Context;\n\n"
				+ "import androidx.test.ext.junit.runners.AndroidJUnit4;\n"
				+ "import androidx.test.platform.app.InstrumentationRegistry;\n\n"
				+ "import org.junit.Test;\n"
				+ "import org.junit.runner.RunWith;\n\n"
				+ "@RunWith(AndroidJUnit4.class)\n"
				+ "public class ExampleInstrumentedTest {\n"
				+ "    @Test\n"
				+ "    public void useAppContext() {\n"
				+ "        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();\n"
				+ "        assertEquals(\"" + pkg + "\", appContext.getPackageName());\n"
				+ "    }\n"
				+ "}\n";
	}

	private static String layout() {
		return q("<?xml version=`1.0` encoding=`utf-8`?>\n"
				+ "<LinearLayout xmlns:android=`http://schemas.android.com/apk/res/android`\n"
				+ "    android:layout_width=`match_parent`\n"
				+ "    android:layout_height=`match_parent`\n"
				+ "    android:gravity=`center`\n"
				+ "    android:orientation=`vertical`>\n\n"
				+ "    <TextView\n"
				+ "        android:id=`@+id/title`\n"
				+ "        android:layout_width=`wrap_content`\n"
				+ "        android:layout_height=`wrap_content`\n"
				+ "        android:textSize=`22sp` />\n\n"
				+ "</LinearLayout>\n");
	}

	private static String strings(String appName) {
		return "<resources>\n"
				+ "    <string name=\"app_name\">" + xml(appName) + "</string>\n"
				+ "    <string name=\"hello\">Hello, Android!</string>\n"
				+ "</resources>\n";
	}

	private static String iconForeground() {
		return q("<vector xmlns:android=`http://schemas.android.com/apk/res/android`\n"
				+ "    android:width=`108dp`\n"
				+ "    android:height=`108dp`\n"
				+ "    android:viewportWidth=`108`\n"
				+ "    android:viewportHeight=`108`>\n"
				+ "    <path\n"
				+ "        android:fillColor=`#FFFFFF`\n"
				+ "        android:pathData=`M54,54m-20,0a20,20 0,1 1,40 0a20,20 0,1 1,-40 0` />\n"
				+ "</vector>\n");
	}

	private static String adaptiveIcon() {
		return q("<?xml version=`1.0` encoding=`utf-8`?>\n"
				+ "<adaptive-icon xmlns:android=`http://schemas.android.com/apk/res/android`>\n"
				+ "    <background android:drawable=`@color/ic_launcher_background` />\n"
				+ "    <foreground android:drawable=`@drawable/ic_launcher_foreground` />\n"
				+ "    <monochrome android:drawable=`@drawable/ic_launcher_foreground` />\n"
				+ "</adaptive-icon>\n");
	}

	/** Fallback for Android 5 to 7, which have no adaptive icons. */
	private static String legacyIcon() {
		return q("<?xml version=`1.0` encoding=`utf-8`?>\n"
				+ "<layer-list xmlns:android=`http://schemas.android.com/apk/res/android`>\n"
				+ "    <item android:drawable=`@color/ic_launcher_background` />\n"
				+ "    <item android:drawable=`@drawable/ic_launcher_foreground` />\n"
				+ "</layer-list>\n");
	}
}
