package com.pockide.environment;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Crisp vector icons drawn with Canvas, so they look the same on every device (no font glyphs). */
final class Ic extends Drawable {
	static final int MENU = 0, SEARCH = 1, PLAY = 2, MORE = 3, CLOSE = 4, PLUS = 5, FILE_PLUS = 6, FOLDER_PLUS = 7, REFRESH = 8, GEAR = 9,
			COMMAND = 10, UNDO = 11, REDO = 12, CHEVRON_DOWN = 13, CHEVRON_RIGHT = 14, FOLDER = 15, FILE = 16, SAVE = 17, ZIP = 18,
			BACK = 19, SPLIT = 20, WARN = 21, CHECK = 22, DESKTOP = 23, TERMINAL = 24, FOLDER_OPEN = 25, SPARK = 26,
			CODE = 27, HOME = 28, GRID = 29, BOX = 30, HISTORY = 31, INFO = 32, HEART = 33, ARROW = 34, EXTERNAL = 35, PLANE = 36, EDIT = 37, TRASH = 38, COPY = 39;

	private final int kind;
	private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path path = new Path();
	private final RectF r = new RectF();
	private int color;

	Ic(int kind, int color) {
		this.kind = kind;
		this.color = color;
	}

	void setColor(int c) {
		color = c;
		invalidateSelf();
	}

	@Override
	public void draw(Canvas c) {
		float w = getBounds().width(), h = getBounds().height();
		float s = Math.min(w, h);
		c.save();
		c.translate(getBounds().left + (w - s) / 2f, getBounds().top + (h - s) / 2f);
		c.scale(s / 24f, s / 24f);
		p.setColor(color);
		p.setStyle(Paint.Style.STROKE);
		p.setStrokeWidth(2f);
		p.setStrokeCap(Paint.Cap.ROUND);
		p.setStrokeJoin(Paint.Join.ROUND);
		path.reset();
		switch (kind) {
			case MENU:
				c.drawLine(4, 7, 20, 7, p);
				c.drawLine(4, 12, 20, 12, p);
				c.drawLine(4, 17, 20, 17, p);
				break;
			case SEARCH:
				c.drawCircle(10.5f, 10.5f, 6f, p);
				c.drawLine(15f, 15f, 20f, 20f, p);
				break;
			case PLAY:
				p.setStyle(Paint.Style.FILL);
				path.moveTo(8, 5.5f);
				path.lineTo(19, 12);
				path.lineTo(8, 18.5f);
				path.close();
				c.drawPath(path, p);
				break;
			case MORE:
				p.setStyle(Paint.Style.FILL);
				c.drawCircle(12, 5.5f, 1.8f, p);
				c.drawCircle(12, 12, 1.8f, p);
				c.drawCircle(12, 18.5f, 1.8f, p);
				break;
			case CLOSE:
				c.drawLine(6, 6, 18, 18, p);
				c.drawLine(18, 6, 6, 18, p);
				break;
			case PLUS:
				c.drawLine(12, 5, 12, 19, p);
				c.drawLine(5, 12, 19, 12, p);
				break;
			case FILE_PLUS:
				path.moveTo(13, 3.5f);
				path.lineTo(6.5f, 3.5f);
				path.quadTo(5, 3.5f, 5, 5);
				path.lineTo(5, 19);
				path.quadTo(5, 20.5f, 6.5f, 20.5f);
				path.lineTo(17.5f, 20.5f);
				path.quadTo(19, 20.5f, 19, 19);
				path.lineTo(19, 9.5f);
				path.close();
				c.drawPath(path, p);
				c.drawLine(12, 11.5f, 12, 17, p);
				c.drawLine(9.2f, 14.2f, 14.8f, 14.2f, p);
				break;
			case FOLDER_PLUS:
				folder(c);
				c.drawLine(12, 10.5f, 12, 16.5f, p);
				c.drawLine(9, 13.5f, 15, 13.5f, p);
				break;
			case REFRESH:
				r.set(5, 5, 19, 19);
				c.drawArc(r, -40, 270, false, p);
				p.setStyle(Paint.Style.FILL);
				path.moveTo(17.5f, 2.8f);
				path.lineTo(18.5f, 8.2f);
				path.lineTo(13.2f, 7.2f);
				path.close();
				c.drawPath(path, p);
				break;
			case GEAR:
				c.drawCircle(12, 12, 3.2f, p);
				for (int i = 0; i < 8; i++) {
					double a = i * Math.PI / 4;
					float cx = (float) Math.cos(a), cy = (float) Math.sin(a);
					c.drawLine(12 + cx * 6.4f, 12 + cy * 6.4f, 12 + cx * 9, 12 + cy * 9, p);
				}
				c.drawCircle(12, 12, 6.4f, p);
				break;
			case COMMAND:
				// terminal prompt in a rounded box: ">_"
				r.set(3, 5, 21, 19);
				c.drawRoundRect(r, 3, 3, p);
				path.moveTo(7.5f, 9.5f);
				path.lineTo(11, 12);
				path.lineTo(7.5f, 14.5f);
				c.drawPath(path, p);
				c.drawLine(12.5f, 15, 16.5f, 15, p);
				break;
			case UNDO:
			case REDO:
				if (kind == REDO) {
					c.save();
					c.scale(-1, 1, 12, 12);
				}
				path.moveTo(9, 8);
				path.lineTo(4.5f, 12);
				path.lineTo(9, 16);
				c.drawPath(path, p);
				path.reset();
				path.moveTo(5, 12);
				path.lineTo(14, 12);
				path.quadTo(19.5f, 12, 19.5f, 17.5f);
				c.drawPath(path, p);
				if (kind == REDO) c.restore();
				break;
			case CHEVRON_DOWN:
				path.moveTo(7, 9.5f);
				path.lineTo(12, 14.5f);
				path.lineTo(17, 9.5f);
				c.drawPath(path, p);
				break;
			case CHEVRON_RIGHT:
				path.moveTo(9.5f, 7);
				path.lineTo(14.5f, 12);
				path.lineTo(9.5f, 17);
				c.drawPath(path, p);
				break;
			case FOLDER:
				folder(c);
				break;
			case FOLDER_OPEN:
				folder(c);
				c.drawLine(3.5f, 11, 20.5f, 11, p);
				break;
			case FILE:
				path.moveTo(13, 3.5f);
				path.lineTo(6.5f, 3.5f);
				path.quadTo(5, 3.5f, 5, 5);
				path.lineTo(5, 19);
				path.quadTo(5, 20.5f, 6.5f, 20.5f);
				path.lineTo(17.5f, 20.5f);
				path.quadTo(19, 20.5f, 19, 19);
				path.lineTo(19, 9.5f);
				path.close();
				c.drawPath(path, p);
				path.reset();
				path.moveTo(13, 3.5f);
				path.lineTo(13, 9.5f);
				path.lineTo(19, 9.5f);
				c.drawPath(path, p);
				break;
			case SAVE:
				r.set(4.5f, 4.5f, 19.5f, 19.5f);
				c.drawRoundRect(r, 2.5f, 2.5f, p);
				r.set(8, 4.5f, 16, 9.5f);
				c.drawRect(r, p);
				r.set(8, 13.5f, 16, 19.5f);
				c.drawRect(r, p);
				break;
			case ZIP:
				r.set(4.5f, 3.5f, 19.5f, 20.5f);
				c.drawRoundRect(r, 2.5f, 2.5f, p);
				c.drawLine(12, 3.5f, 12, 11, p);
				c.drawLine(10, 6, 14, 6, p);
				c.drawLine(10, 9, 14, 9, p);
				r.set(9.5f, 12.5f, 14.5f, 17.5f);
				c.drawRoundRect(r, 1.5f, 1.5f, p);
				break;
			case BACK:
				path.moveTo(15, 5.5f);
				path.lineTo(8.5f, 12);
				path.lineTo(15, 18.5f);
				c.drawPath(path, p);
				break;
			case SPLIT:
				r.set(3.5f, 5, 20.5f, 19);
				c.drawRoundRect(r, 2.5f, 2.5f, p);
				c.drawLine(12, 5, 12, 19, p);
				break;
			case WARN:
				path.moveTo(12, 4);
				path.lineTo(21, 19.5f);
				path.lineTo(3, 19.5f);
				path.close();
				c.drawPath(path, p);
				c.drawLine(12, 10, 12, 14.5f, p);
				p.setStyle(Paint.Style.FILL);
				c.drawCircle(12, 17f, 1.1f, p);
				break;
			case CHECK:
				path.moveTo(5, 12.5f);
				path.lineTo(10, 17.5f);
				path.lineTo(19.5f, 7);
				c.drawPath(path, p);
				break;
			case DESKTOP:
				r.set(3, 4.5f, 21, 16);
				c.drawRoundRect(r, 2, 2, p);
				c.drawLine(9, 20, 15, 20, p);
				c.drawLine(12, 16, 12, 20, p);
				break;
			case TERMINAL:
				path.moveTo(5, 7);
				path.lineTo(10.5f, 12);
				path.lineTo(5, 17);
				c.drawPath(path, p);
				c.drawLine(12.5f, 18, 19, 18, p);
				break;
			case SPARK:
				p.setStyle(Paint.Style.FILL);
				path.moveTo(12, 2.5f);
				path.lineTo(14.3f, 9.7f);
				path.lineTo(21.5f, 12);
				path.lineTo(14.3f, 14.3f);
				path.lineTo(12, 21.5f);
				path.lineTo(9.7f, 14.3f);
				path.lineTo(2.5f, 12);
				path.lineTo(9.7f, 9.7f);
				path.close();
				c.drawPath(path, p);
				break;
			case CODE:
				path.moveTo(8, 7);
				path.lineTo(3, 12);
				path.lineTo(8, 17);
				path.moveTo(16, 7);
				path.lineTo(21, 12);
				path.lineTo(16, 17);
				c.drawPath(path, p);
				c.drawLine(14, 5, 10, 19, p);
				break;
			case HOME:
				path.moveTo(3.5f, 11);
				path.lineTo(12, 3.8f);
				path.lineTo(20.5f, 11);
				path.moveTo(5.8f, 9.5f);
				path.lineTo(5.8f, 19.2f);
				path.quadTo(5.8f, 20.2f, 6.8f, 20.2f);
				path.lineTo(10, 20.2f);
				path.lineTo(10, 14.5f);
				path.lineTo(14, 14.5f);
				path.lineTo(14, 20.2f);
				path.lineTo(17.2f, 20.2f);
				path.quadTo(18.2f, 20.2f, 18.2f, 19.2f);
				path.lineTo(18.2f, 9.5f);
				c.drawPath(path, p);
				break;
			case GRID:
				r.set(4, 4, 10.5f, 10.5f);
				c.drawRoundRect(r, 2, 2, p);
				r.set(13.5f, 4, 20, 10.5f);
				c.drawRoundRect(r, 2, 2, p);
				r.set(4, 13.5f, 10.5f, 20);
				c.drawRoundRect(r, 2, 2, p);
				r.set(13.5f, 13.5f, 20, 20);
				c.drawRoundRect(r, 2, 2, p);
				break;
			case BOX:
				r.set(4.5f, 8.5f, 19.5f, 20.5f);
				c.drawRoundRect(r, 2.5f, 2.5f, p);
				path.moveTo(8.5f, 10.5f);
				path.lineTo(8.5f, 7.8f);
				path.quadTo(8.5f, 3.8f, 12, 3.8f);
				path.quadTo(15.5f, 3.8f, 15.5f, 7.8f);
				path.lineTo(15.5f, 10.5f);
				c.drawPath(path, p);
				break;
			case HISTORY:
				r.set(4, 4, 20, 20);
				c.drawArc(r, 215, 290, false, p);
				path.moveTo(3.5f, 4.5f);
				path.lineTo(3.8f, 9.8f);
				path.lineTo(9f, 9.4f);
				c.drawPath(path, p);
				path.reset();
				path.moveTo(12, 8);
				path.lineTo(12, 12);
				path.lineTo(15, 14);
				c.drawPath(path, p);
				break;
			case INFO:
				c.drawCircle(12, 12, 9, p);
				c.drawLine(12, 11, 12, 16.5f, p);
				p.setStyle(Paint.Style.FILL);
				c.drawCircle(12, 7.9f, 1.3f, p);
				break;
			case HEART:
				p.setStyle(Paint.Style.FILL);
				path.moveTo(12, 20.5f);
				path.cubicTo(3, 14.5f, 3.5f, 7, 8, 7);
				path.cubicTo(10, 7, 11.5f, 8, 12, 9.5f);
				path.cubicTo(12.5f, 8, 14, 7, 16, 7);
				path.cubicTo(20.5f, 7, 21, 14.5f, 12, 20.5f);
				path.close();
				c.drawPath(path, p);
				break;
			case ARROW:
				c.drawLine(4, 12, 19.5f, 12, p);
				path.moveTo(13.5f, 6);
				path.lineTo(19.5f, 12);
				path.lineTo(13.5f, 18);
				c.drawPath(path, p);
				break;
			case EXTERNAL:
				path.moveTo(14, 4);
				path.lineTo(20, 4);
				path.lineTo(20, 10);
				c.drawPath(path, p);
				c.drawLine(20, 4, 11, 13, p);
				path.reset();
				path.moveTo(18, 14);
				path.lineTo(18, 18.5f);
				path.quadTo(18, 20, 16.5f, 20);
				path.lineTo(5.5f, 20);
				path.quadTo(4, 20, 4, 18.5f);
				path.lineTo(4, 7.5f);
				path.quadTo(4, 6, 5.5f, 6);
				path.lineTo(10, 6);
				c.drawPath(path, p);
				break;
			case PLANE:
				path.moveTo(21, 3.5f);
				path.lineTo(3.5f, 10.5f);
				path.lineTo(10, 13.5f);
				path.lineTo(12.5f, 20.5f);
				path.close();
				c.drawPath(path, p);
				c.drawLine(10, 13.5f, 21, 3.5f, p);
				break;
			case EDIT:
				path.moveTo(4, 20);
				path.lineTo(4.8f, 15.6f);
				path.lineTo(15.6f, 4.8f);
				path.quadTo(16.6f, 3.8f, 17.6f, 4.8f);
				path.lineTo(19.2f, 6.4f);
				path.quadTo(20.2f, 7.4f, 19.2f, 8.4f);
				path.lineTo(8.4f, 19.2f);
				path.close();
				c.drawPath(path, p);
				c.drawLine(13.6f, 6.8f, 17.2f, 10.4f, p);
				break;
			case TRASH:
				c.drawLine(4, 7, 20, 7, p);
				path.moveTo(9.5f, 7);
				path.lineTo(9.5f, 4.8f);
				path.lineTo(14.5f, 4.8f);
				path.lineTo(14.5f, 7);
				c.drawPath(path, p);
				path.reset();
				path.moveTo(6.2f, 7);
				path.lineTo(7.2f, 19.2f);
				path.quadTo(7.3f, 20.2f, 8.3f, 20.2f);
				path.lineTo(15.7f, 20.2f);
				path.quadTo(16.7f, 20.2f, 16.8f, 19.2f);
				path.lineTo(17.8f, 7);
				c.drawPath(path, p);
				c.drawLine(10.2f, 10.5f, 10.2f, 16.5f, p);
				c.drawLine(13.8f, 10.5f, 13.8f, 16.5f, p);
				break;
			case COPY:
				r.set(8.5f, 8.5f, 19.5f, 19.5f);
				c.drawRoundRect(r, 2.5f, 2.5f, p);
				path.moveTo(15.5f, 8.5f);
				path.lineTo(15.5f, 6.5f);
				path.quadTo(15.5f, 4.5f, 13.5f, 4.5f);
				path.lineTo(6.5f, 4.5f);
				path.quadTo(4.5f, 4.5f, 4.5f, 6.5f);
				path.lineTo(4.5f, 13.5f);
				path.quadTo(4.5f, 15.5f, 6.5f, 15.5f);
				path.lineTo(8.5f, 15.5f);
				c.drawPath(path, p);
				break;
			default:
				break;
		}
		c.restore();
	}

	private void folder(Canvas c) {
		path.reset();
		path.moveTo(3.5f, 7);
		path.quadTo(3.5f, 5.5f, 5, 5.5f);
		path.lineTo(9.5f, 5.5f);
		path.lineTo(11.5f, 7.8f);
		path.lineTo(19, 7.8f);
		path.quadTo(20.5f, 7.8f, 20.5f, 9.3f);
		path.lineTo(20.5f, 17.5f);
		path.quadTo(20.5f, 19, 19, 19);
		path.lineTo(5, 19);
		path.quadTo(3.5f, 19, 3.5f, 17.5f);
		path.close();
		c.drawPath(path, p);
	}

	@Override
	public int getIntrinsicWidth() {
		return 96;
	}

	@Override
	public int getIntrinsicHeight() {
		return 96;
	}

	@Override
	public void setAlpha(int a) {
		p.setAlpha(a);
	}

	@Override
	public void setColorFilter(ColorFilter cf) {
		p.setColorFilter(cf);
	}

	@Override
	public int getOpacity() {
		return PixelFormat.TRANSLUCENT;
	}
}
