package com.pockide.environment;

/** Color palettes. Syntax colors are indexed by Tok constants. */
final class VTheme {
	final String name;
	final int bg, bar, fg, accent, gutterBg, gutterFg, gutterActive, lineHl, selection, border, error, muted;
	/** Raised surface (cards, dialogs, inputs), subtle ripple color, and whether the palette is light. */
	final int surface, ripple, onAccent, warn;
	final boolean light;
	/** Look: 0 = flat (classic), 1 = One UI (big radii, soft cards), 2 = glass (translucent, gradient, hairline strokes). */
	final int style;
	/** Multiplier applied to every corner radius in the UI. */
	final float radius;
	/** Gradient backdrop for glass styles (top, bottom); both 0 when unused. */
	final int bgTop, bgBottom;
	final int[] syn = new int[Tok.COUNT];

	private VTheme(String name, int bg, int bar, int fg, int accent, int gutterFg, int gutterActive, int lineHl, int selection,
			int[] colors) {
		this(name, bg, bar, fg, accent, gutterFg, gutterActive, lineHl, selection, colors, 0, 1f, 0, 0, 0, 0);
	}

	private VTheme(String name, int bg, int bar, int fg, int accent, int gutterFg, int gutterActive, int lineHl, int selection,
			int[] colors, int style, float radius, int bgTop, int bgBottom, int surfaceOverride, int borderOverride) {
		this.name = name;
		this.style = style;
		this.radius = radius;
		this.bgTop = bgTop;
		this.bgBottom = bgBottom;
		this.bg = bg;
		this.bar = bar;
		this.fg = fg;
		this.accent = accent;
		this.gutterBg = bg;
		this.gutterFg = gutterFg;
		this.gutterActive = gutterActive;
		this.lineHl = lineHl;
		this.selection = selection;
		this.error = 0xFFF14C4C;
		this.muted = blend(bg, fg, 0.55f);
		int lum = (((bg >> 16) & 255) * 299 + ((bg >> 8) & 255) * 587 + (bg & 255) * 114) / 1000;
		this.light = lum > 150;
		this.border = borderOverride != 0 ? borderOverride : blend(bar, fg, 0.12f);
		this.surface = surfaceOverride != 0 ? surfaceOverride : blend(bar, fg, light ? 0.04f : 0.06f);
		this.ripple = (fg & 0x00FFFFFF) | 0x33000000;
		int al = (((accent >> 16) & 255) * 299 + ((accent >> 8) & 255) * 587 + (accent & 255) * 114) / 1000;
		this.onAccent = al > 150 ? 0xFF101010 : 0xFFFFFFFF;
		this.warn = light ? 0xFFB26A00 : 0xFFE5C07B;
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
		return style == 2;
	}

	boolean oneUi() {
		return style == 1;
	}

	/** Corner radius in px-independent dp, scaled by the theme (never below 2). */
	int r(int dp) {
		return Math.max(2, Math.round(dp * radius));
	}

	static final VTheme[] ALL = {
		new VTheme("Dark+", 0xFF1E1E1E, 0xFF252526, 0xFFD4D4D4, 0xFF0E7AFE, 0xFF6E7681, 0xFFC6C6C6, 0x1AFFFFFF, 0x553A6EA5,
			new int[]{0xFFC586C0, 0xFF4EC9B0, 0xFFCE9178, 0xFFB5CEA8, 0xFF6A9955, 0xFFDCDCAA, 0xFFD7BA7D, 0xFF569CD6, 0xFF9CDCFE, 0xFF9CDCFE, 0xFFFFD700, 0xFFDA70D6, 0xFF179FFF}),
		new VTheme("OLED Black", 0xFF000000, 0xFF0A0A0A, 0xFFE0E0E0, 0xFF3DDC84, 0xFF555555, 0xFFBBBBBB, 0x22FFFFFF, 0x55226644,
			new int[]{0xFFFF7B72, 0xFF79C0FF, 0xFFA5D6FF, 0xFFD2A8FF, 0xFF6E7681, 0xFFD2A8FF, 0xFFFFA657, 0xFF7EE787, 0xFF79C0FF, 0xFF79C0FF, 0xFFFFD700, 0xFFDA70D6, 0xFF3DDC84}),
		new VTheme("Midnight", 0xFF0F111A, 0xFF171A26, 0xFFA6ACCD, 0xFF82AAFF, 0xFF3B4261, 0xFF8F93A2, 0x1A82AAFF, 0x55304A7A,
			new int[]{0xFFC792EA, 0xFFFFCB6B, 0xFFC3E88D, 0xFFF78C6C, 0xFF546E7A, 0xFF82AAFF, 0xFFFFCB6B, 0xFFF07178, 0xFFFFCB6B, 0xFF89DDFF, 0xFFFFD700, 0xFFDA70D6, 0xFF82AAFF}),
		new VTheme("Monokai", 0xFF272822, 0xFF1E1F1C, 0xFFF8F8F2, 0xFFA6E22E, 0xFF75715E, 0xFFC2C2B0, 0x1AFFFFFF, 0x5549483E,
			new int[]{0xFFF92672, 0xFF66D9EF, 0xFFE6DB74, 0xFFAE81FF, 0xFF75715E, 0xFFA6E22E, 0xFFFD971F, 0xFFF92672, 0xFFA6E22E, 0xFF66D9EF, 0xFFE6DB74, 0xFFF92672, 0xFF66D9EF}),
		new VTheme("Paper", 0xFFFAFAFA, 0xFFEDEDED, 0xFF24292E, 0xFF0969DA, 0xFF9AA0A6, 0xFF444444, 0x14000000, 0x44A5C8F5,
			new int[]{0xFFCF222E, 0xFF0550AE, 0xFF0A3069, 0xFF0550AE, 0xFF6E7781, 0xFF8250DF, 0xFF953800, 0xFF116329, 0xFF0550AE, 0xFF0550AE, 0xFFB08800, 0xFF8250DF, 0xFF0969DA}),
		new VTheme("GitHub Dark", 0xFF0D1117, 0xFF161B22, 0xFFC9D1D9, 0xFF58A6FF, 0xFF484F58, 0xFFC9D1D9, 0x14FFFFFF, 0x553B5B8F,
			new int[]{0xFFFF7B72, 0xFFFFA657, 0xFFA5D6FF, 0xFF79C0FF, 0xFF8B949E, 0xFFD2A8FF, 0xFFFFA657, 0xFF7EE787, 0xFF79C0FF, 0xFF79C0FF, 0xFFFFD700, 0xFFDA70D6, 0xFF58A6FF}),
		new VTheme("Nord", 0xFF2E3440, 0xFF3B4252, 0xFFD8DEE9, 0xFF88C0D0, 0xFF616E88, 0xFFD8DEE9, 0x14FFFFFF, 0x55434C5E,
			new int[]{0xFF81A1C1, 0xFF8FBCBB, 0xFFA3BE8C, 0xFFB48EAD, 0xFF616E88, 0xFF88C0D0, 0xFFD08770, 0xFF81A1C1, 0xFF8FBCBB, 0xFF88C0D0, 0xFFEBCB8B, 0xFFB48EAD, 0xFF88C0D0}),
		// One UI (Samsung): large radii, soft raised cards, Samsung blue.
		new VTheme("One UI Light", 0xFFF6F6F6, 0xFFFFFFFF, 0xFF1A1A1A, 0xFF3E91FF, 0xFF9AA0A6, 0xFF444444, 0x143E91FF, 0x443E91FF,
			new int[]{0xFFC2185B, 0xFF1565C0, 0xFF2E7D32, 0xFFEF6C00, 0xFF8A8A8A, 0xFF6A1B9A, 0xFFB26A00, 0xFFD32F2F, 0xFF1565C0, 0xFF00796B, 0xFFB08800, 0xFF8250DF, 0xFF3E91FF},
			1, 1.6f, 0, 0, 0xFFFFFFFF, 0x1F000000),
		new VTheme("One UI Dark", 0xFF000000, 0xFF121212, 0xFFEDEDED, 0xFF3E91FF, 0xFF666666, 0xFFBBBBBB, 0x1F3E91FF, 0x553E91FF,
			new int[]{0xFFFF7B9C, 0xFF6DB8FF, 0xFF8FD99B, 0xFFFFB86B, 0xFF7A7A7A, 0xFFC9A0FF, 0xFFFFC66D, 0xFFFF8A80, 0xFF6DB8FF, 0xFF5FD4C4, 0xFFFFD700, 0xFFDA70D6, 0xFF3E91FF},
			1, 1.6f, 0, 0, 0xFF1C1C1E, 0x22FFFFFF),
		// Liquid Glass (iOS 26 style): translucent frosted surfaces over a soft gradient, bright hairline edges.
		new VTheme("Liquid Glass", 0xFFEAF1FB, 0xCCFFFFFF, 0xFF0B1B33, 0xFF007AFF, 0xFF8E9BB0, 0xFF3A4A66, 0x1A007AFF, 0x40007AFF,
			new int[]{0xFFAF2E8E, 0xFF0A5FB8, 0xFF1D7A3A, 0xFFC25A00, 0xFF7C8AA0, 0xFF6B3FD1, 0xFF9A5B00, 0xFFC62828, 0xFF0A5FB8, 0xFF00796B, 0xFFB08800, 0xFF8250DF, 0xFF007AFF},
			2, 1.9f, 0xFFDDE9FF, 0xFFF3E6FF, 0x99FFFFFF, 0xCCFFFFFF),
		new VTheme("Liquid Glass Dark", 0xFF0B1020, 0xB3161C2E, 0xFFEAF0FF, 0xFF0A84FF, 0xFF5E6A85, 0xFFB8C4E0, 0x220A84FF, 0x550A84FF,
			new int[]{0xFFFF7EB6, 0xFF7CC4FF, 0xFF9BE3A8, 0xFFFFB27A, 0xFF6C7A96, 0xFFC4A4FF, 0xFFFFD27A, 0xFFFF8F8F, 0xFF7CC4FF, 0xFF6FE0D0, 0xFFFFD700, 0xFFDA70D6, 0xFF0A84FF},
			2, 1.9f, 0xFF0B1226, 0xFF2A1646, 0x26FFFFFF, 0x40FFFFFF),
		// Ember: near-black with warm surfaces and an orange accent (the PocketSyntax home design). Keep last: saved themes are indexes.
		new VTheme("Ember", 0xFF0A0908, 0xFF0E0C0A, 0xFFF3EEE9, 0xFFF6A04D, 0xFF6B625A, 0xFFCFC6BC, 0x1AFFFFFF, 0x55A8651F,
			new int[]{0xFFFF9E64, 0xFFFFCB6B, 0xFFC3E88D, 0xFFF78C6C, 0xFF6B625A, 0xFF82AAFF, 0xFFFFCB6B, 0xFFFF7B72, 0xFFFFCB6B, 0xFF9CDCFE, 0xFFFFD700, 0xFFDA70D6, 0xFFF6A04D},
			0, 1.25f, 0, 0, 0xFF16130F, 0xFF2A231D),
	};

	/** Index of the Ember theme (always the last one). */
	static final int EMBER = ALL.length - 1;

	static VTheme get(int i) {
		return ALL[Math.max(0, Math.min(ALL.length - 1, i))];
	}
}
