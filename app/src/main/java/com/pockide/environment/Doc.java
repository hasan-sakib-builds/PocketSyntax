package com.pockide.environment;

import java.io.File;

/** One open file. Text is only authoritative while the doc is not bound to an editor. */
final class Doc {
	File file;
	String text = "";
	boolean dirty;
	int selS, selE, scrollY, scrollX;
	final UndoMgr undo = new UndoMgr();

	Doc(File f) {
		file = f;
	}

	String name() {
		return file.getName();
	}

	Lang lang() {
		return Lang.forFile(file.getName());
	}
}
