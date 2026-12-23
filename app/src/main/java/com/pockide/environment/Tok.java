package com.pockide.environment;

/** Token type ids shared by Highlighter, themes and the editor. */
final class Tok {
	static final int DEF = 0, KW = 1, TYPE = 2, STR = 3, NUM = 4, COM = 5, FUNC = 6, ANN = 7;
	static final int TAG = 8, ATTR = 9, PROP = 10;
	static final int BR0 = 11, BR1 = 12, BR2 = 13;
	static final int COUNT = 14;
	private Tok() {}
}
