package com.pockide.environment;

/**
 * The two official themes: Dark and White. Both use Sky Blue (#38BDF8) as the brand color.
 * Syntax colors are indexed by Tok constants.
 */
final class VTheme {
	/** Sky Blue, the brand color of both themes. */
	static final int SKY = 0xFF38BDF8;

	final String name;
	final int bg, bar, fg, accent, gutterBg, gutterFg, gutterActive, lineHl, selection, border, error, muted;
	/** Cards and inputs, raised surfaces such as sheets and menus, subtle ripple color, text/icons on top of the accent, warnings. */
	final int surface, elevated, ripple, onAccent, warn;
	/** The accent when it is used as text or a thin icon: Sky Blue on dark, a deeper sky blue on white so it stays readable. */
	final int accentText;
	final boolean light;
	/** Kept for the code that still asks: both themes are flat. */
	final int style;
	/** Multiplier applied to every corner radius in the UI. */
	final float radius;
	final int bgTop, bgBottom;
	final int[] syn = new int[Tok.COUNT];

	private VTheme(String name, boolean light, int bg, int bar, int surface, int elevated, int fg, int muted, int border, int accentText,
			int gutterFg, int gutterActive, int lineHl, int selection, int[] colors) {
		this.name = name;
		this.light = light;
		this.style = 0;
		this.radius = 1.25f;
		this.bgTop = 0;
		this.bgBottom = 0;
		this.bg = bg;
		this.bar = bar;
		this.surface = surface;
		this.elevated = elevated;
		this.fg = fg;
		this.muted = muted;
		this.border = border;
		this.accent = SKY;
		this.accentText = accentText;
		this.gutterBg = bg;
		this.gutterFg = gutterFg;
		this.gutterActive = gutterActive;
		this.lineHl = lineHl;
		this.selection = selection;
		this.error = light ? 0xFFDC2626 : 0xFFF87171;
		this.warn = light ? 0xFFB45309 : 0xFFFBBF24;
		this.ripple = (fg & 0x00FFFFFF) | 0x26000000;
		// dark text on Sky Blue reads better than white text (about 8:1 against 2:1)
		this.onAccent = 0xFF0B1220;
		syn[Tok.DEF] = fg;
		// kw, type, str, num, com, func, ann, tag, attr, prop, br0, br1, br2
		for (int i = 0; i < colors.length; i++) syn[i + 1] = colors[i];
	}

	static int blend(int a, int b, float t) {
		int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
		return 0xFF000000 | (r << 16) | (g << 8) | bl;
	}

	boolean glass() {
		return false;
	}

	boolean oneUi() {
		return false;
	}

	/** Corner radius in px-independent dp, scaled by the theme (never below 2). */
	int r(int dp) {
		return Math.max(2, Math.round(dp * radius));
	}

	static final int DARK = 0, WHITE = 1;

	static final VTheme[] ALL = {
		new VTheme("Dark", false,
			0xFF101010, 0xFF171717, 0xFF1C1C1C, 0xFF242424, 0xFFF5F5F5, 0xFF929292, 0xFF303030, SKY,
			0xFF5C5C5C, 0xFFBDBDBD, 0x14FFFFFF, 0x5538BDF8,
			new int[]{0xFFC4A5FF, 0xFF7DD3FC, 0xFF86EFAC, 0xFFFDBA74, 0xFF6B7280, 0xFF93C5FD, 0xFFFCD34D, 0xFFF87171, 0xFFFDBA74, 0xFF7DD3FC, 0xFFFACC15, 0xFFC4A5FF, 0xFF38BDF8}),
		new VTheme("White", true,
			0xFFFFFFFF, 0xFFF7F8FA, 0xFFFFFFFF, 0xFFF1F5F9, 0xFF171717, 0xFF71717A, 0xFFE5E7EB, 0xFF0277B5,
			0xFFA1A1AA, 0xFF52525B, 0x0D000000, 0x4438BDF8,
			new int[]{0xFF7C3AED, 0xFF0369A1, 0xFF15803D, 0xFFC2410C, 0xFF9CA3AF, 0xFF1D4ED8, 0xFFB45309, 0xFFDC2626, 0xFFB45309, 0xFF0369A1, 0xFFA16207, 0xFF7C3AED, 0xFF0284C7}),
	};

	static VTheme get(int i) {
		return ALL[Math.max(0, Math.min(ALL.length - 1, i))];
	}
}
