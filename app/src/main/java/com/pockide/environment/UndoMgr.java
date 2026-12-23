package com.pockide.environment;

import java.util.ArrayList;

/** Undo/redo history with typing coalescing and grouped (multi-cursor) edits. */
final class UndoMgr {
	static final class Ed {
		int start, group, selS, selE, aftS, aftE;
		String oldS, newS;
		long time;
	}

	private final ArrayList<Ed> undo = new ArrayList<Ed>();
	private final ArrayList<Ed> redo = new ArrayList<Ed>();
	private int cur = 0, next = 1, gS, gE;
	private long chars;

	void begin(int selS, int selE) {
		cur = next++;
		gS = selS;
		gE = selE;
	}

	void end(int aftS, int aftE) {
		if (cur != 0 && !undo.isEmpty() && undo.get(undo.size() - 1).group == cur) {
			Ed l = undo.get(undo.size() - 1);
			l.aftS = aftS;
			l.aftE = aftE;
		}
		cur = 0;
	}

	boolean canUndo() {
		return !undo.isEmpty();
	}

	boolean canRedo() {
		return !redo.isEmpty();
	}

	void clear() {
		undo.clear();
		redo.clear();
		chars = 0;
		cur = 0;
	}

	void record(int start, String oldS, String newS, int selS, int selE, long now) {
		redo.clear();
		Ed last = undo.isEmpty() ? null : undo.get(undo.size() - 1);
		if (cur == 0 && last != null && last.group == 0 && now - last.time < 1000) {
			if (oldS.length() == 0 && last.oldS.length() == 0 && newS.length() > 0 && last.newS.length() > 0
					&& start == last.start + last.newS.length() && newS.indexOf('\n') < 0 && last.newS.indexOf('\n') < 0
					&& last.newS.length() < 200) {
				last.newS += newS;
				last.time = now;
				last.aftS = last.aftE = start + newS.length();
				chars += newS.length();
				return;
			}
			if (newS.length() == 0 && last.newS.length() == 0 && oldS.length() > 0 && last.oldS.length() < 200) {
				if (start + oldS.length() == last.start) {
					last.start = start;
					last.oldS = oldS + last.oldS;
					last.time = now;
					last.aftS = last.aftE = start;
					chars += oldS.length();
					return;
				}
				if (start == last.start) {
					last.oldS = last.oldS + oldS;
					last.time = now;
					chars += oldS.length();
					return;
				}
			}
		}
		Ed e = new Ed();
		e.start = start;
		e.oldS = oldS;
		e.newS = newS;
		e.group = cur;
		e.selS = cur != 0 ? gS : selS;
		e.selE = cur != 0 ? gE : selE;
		e.aftS = e.aftE = start + newS.length();
		e.time = now;
		undo.add(e);
		chars += oldS.length() + newS.length();
		while (chars > 4000000 && undo.size() > 1) {
			Ed d = undo.remove(0);
			chars -= d.oldS.length() + d.newS.length();
		}
	}

	/** Edits to revert, latest first. They are moved to the redo stack. */
	ArrayList<Ed> popUndo() {
		ArrayList<Ed> r = new ArrayList<Ed>();
		if (undo.isEmpty()) return r;
		Ed e = undo.remove(undo.size() - 1);
		r.add(e);
		redo.add(e);
		if (e.group != 0) {
			while (!undo.isEmpty() && undo.get(undo.size() - 1).group == e.group) {
				Ed x = undo.remove(undo.size() - 1);
				r.add(x);
				redo.add(x);
			}
		}
		return r;
	}

	/** Edits to re-apply, earliest first. They are moved back to the undo stack. */
	ArrayList<Ed> popRedo() {
		ArrayList<Ed> r = new ArrayList<Ed>();
		if (redo.isEmpty()) return r;
		Ed e = redo.remove(redo.size() - 1);
		r.add(e);
		undo.add(e);
		if (e.group != 0) {
			while (!redo.isEmpty() && redo.get(redo.size() - 1).group == e.group) {
				Ed x = redo.remove(redo.size() - 1);
				r.add(x);
				undo.add(x);
			}
		}
		return r;
	}
}
