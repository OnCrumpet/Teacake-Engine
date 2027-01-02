package android.atl;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlendMode;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import java.util.WeakHashMap;

/* GSK cannot combine a drawing with what is below it other than by SRC_OVER (only two drawings of its own with each
 * other). The modes that only darken or brighten what is below can be had from SRC_OVER with another color, though:
 * MULTIPLY with a grey of 90% is black of 10%, SCREEN with it is white of 90%. That is exact for greys on an opaque
 * background and close to it for other colors; the color itself drawn over the background, as it was before, hid
 * everything below a texture (the faces on the tiles of com.vortessence.mahjong). */
final class BlendStandIn {
	private static final class Changed {
		Bitmap bitmap;
		int generation;
	}

	// what a bitmap became, for each kind
	@SuppressWarnings("unchecked")
	private static final WeakHashMap<Bitmap, Changed>[] changed = new WeakHashMap[] {new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(),
	                                                                                     new WeakHashMap<>(), new WeakHashMap<>()};

	/* 0 MULTIPLY, 1 MODULATE (the darkening modes), 2 SCREEN (the brightening ones), 3 HARD_LIGHT, 4 SOFT_LIGHT (both do
	 * either), -1 for the other modes */
	private static int kind(Paint paint) {
		BlendMode mode = paint != null ? paint.getBlendMode() : null;
		if (mode == null)
			return -1;
		switch (mode) {
			case MULTIPLY:
			case DARKEN:
			case COLOR_BURN:
				return 0;
			case MODULATE:
				return 1;
			case SCREEN:
			case PLUS:
			case COLOR_DODGE:
			case LIGHTEN:
				return 2;
			case HARD_LIGHT:
				return 3;
			case OVERLAY: // HARD_LIGHT on a middle grey, nothing on black and white: half of it
			case SOFT_LIGHT:
				return 4;
			default:
				return -1;
		}
	}

	/* what is below is multiplied with (red, green, blue) for the darkening modes: a black that leaves the smallest of
	 * them, and what the others have more; SCREEN adds the color and keeps 1 - color of what is below */
	private static int convert(int color, int kind) {
		if (kind >= 3)
			return convertLight(color, kind == 4);
		int a = color >>> 24, r = (color >> 16 & 255) * a / 255, g = (color >> 8 & 255) * a / 255, b = (color & 255) * a / 255;
		int alpha;
		if (kind == 2) {
			alpha = Math.max(r, Math.max(g, b));
		} else {
			if (kind == 0) {
				r += 255 - a;
				g += 255 - a;
				b += 255 - a;
			}
			int least = Math.min(r, Math.min(g, b));
			alpha = 255 - least;
			r -= least;
			g -= least;
			b -= least;
		}
		if (alpha == 0)
			return 0;
		return alpha << 24 | r * 255 / alpha << 16 | g * 255 / alpha << 8 | b * 255 / alpha;
	}

	/* HARD_LIGHT is MULTIPLY with twice the color up to a middle grey, and SCREEN with the rest above it; SOFT_LIGHT does
	 * half as much to a middle grey. Where the three differ, a middle grey is taken for what is below. */
	private static int convertLight(int color, boolean soft) {
		int a = color >>> 24;
		int[] keep = new int[3], add = new int[3];
		int least = 255;
		for (int i = 0; i < 3; i++) {
			int c = color >> (16 - 8 * i) & 255;
			if (soft)
				c = (c + 128) / 2;
			add[i] = Math.max(0, 2 * c - 255) * a / 255;
			keep[i] = 255 - a + Math.min(255, Math.min(2 * c, 510 - 2 * c)) * a / 255;
			least = Math.min(least, keep[i]);
		}
		int alpha = 255 - least, result = 0;
		if (alpha <= 1) // a middle grey changes nothing
			return 0;
		for (int i = 0; i < 3; i++)
			result = result << 8 | Math.min(255, (add[i] + (keep[i] - least) / 2) * 255 / alpha);
		return alpha << 24 | result;
	}

	private static int[] convert(int[] colors, int kind) {
		int[] result = new int[colors.length];
		for (int i = 0; i < colors.length; i++)
			result[i] = convert(colors[i], kind);
		return result;
	}

	private static Bitmap convert(Bitmap bitmap, int kind) {
		synchronized (changed) {
			Changed known = changed[kind].get(bitmap);
			if (known != null && known.generation == bitmap.getGenerationId())
				return known.bitmap;
			int width = bitmap.getWidth(), height = bitmap.getHeight();
			if (bitmap.isRecycled() || (long)width * height > 1 << 24)
				return null;
			if (known == null)
				changed[kind].put(bitmap, known = new Changed());
			known.generation = bitmap.getGenerationId();
			int[] row = new int[width];
			/* a new one each time: a picture that is not drawn yet may still have the last one */
			known.bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
			for (int y = 0; y < height; y++) {
				bitmap.getPixels(row, 0, width, 0, y, width, 1);
				int last = 0, last_converted = convert(0, kind);
				for (int x = 0; x < width; x++) {
					if (row[x] != last) {
						last = row[x];
						last_converted = convert(last, kind);
					}
					row[x] = last_converted;
				}
				known.bitmap.setPixels(row, 0, width, 0, y, width, 1);
			}
			return known.bitmap;
		}
	}

	/* the bitmap to draw in place of this one with of(paint); null if the paint's mode has no stand-in for it */
	static Bitmap of(Bitmap bitmap, Paint paint) {
		int kind = kind(paint);
		return kind < 0 || paint.getColorFilter() != null ? null : convert(bitmap, kind);
	}

	private static Shader convert(Shader shader, int kind) {
		if (shader instanceof BitmapShader) {
			BitmapShader bitmap = (BitmapShader)shader;
			Bitmap converted = convert(bitmap.bitmap, kind);
			if (converted == null)
				return null;
			BitmapShader result = new BitmapShader(converted, bitmap.tileX, bitmap.tileY);
			result.setFilterMode(bitmap.getFilterMode());
			return result;
		} else if (shader instanceof LinearGradient) {
			LinearGradient gradient = (LinearGradient)shader;
			return new LinearGradient(gradient.x0, gradient.y0, gradient.x1, gradient.y1, convert(gradient.colors, kind), gradient.positions, gradient.tileMode);
		} else if (shader instanceof RadialGradient) {
			RadialGradient gradient = (RadialGradient)shader;
			long[] colors = new long[gradient.colors.length];
			for (int i = 0; i < colors.length; i++)
				colors[i] = Color.pack(convert(gradient.colors[i], kind));
			return new RadialGradient(gradient.startX, gradient.startY, gradient.startRadius, gradient.endX, gradient.endY, gradient.endRadius, colors, gradient.positions, gradient.tileMode);
		} else if (shader instanceof SweepGradient) {
			SweepGradient gradient = (SweepGradient)shader;
			return new SweepGradient(gradient.mCx, gradient.mCy, convert(gradient.mColors, kind), gradient.mPositions);
		}
		return null;
	}

	/* a paint that draws SRC_OVER about what this one's mode draws; null if there is none */
	static Paint of(Paint paint) {
		int kind = kind(paint);
		if (kind < 0 || paint.getColorFilter() != null)
			return null;
		Paint result = new Paint(paint);
		result.setXfermode(null);
		Shader shader = paint.getShader();
		if (shader == null) {
			result.setColor(convert(paint.getColor(), kind));
			return result;
		}
		Shader converted = convert(shader, kind);
		if (converted == null)
			return null;
		Matrix local = new Matrix();
		if (shader.getLocalMatrix(local))
			converted.setLocalMatrix(local);
		result.setShader(converted);
		return result;
	}

	private BlendStandIn() {
	}
}
