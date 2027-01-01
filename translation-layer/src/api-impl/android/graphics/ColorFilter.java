package android.graphics;

public class ColorFilter {

	/* What the filter does to a color as the 4x5 matrix of a ColorMatrix (rows r, g, b, a; the last column is added,
	 * from 0 to 255), null if it leaves colors as they are. For ATL, not in AOSP. ATL's canvases apply every filter as such a matrix. */
	public float[] toMatrix() {
		return null;
	}

	/* The matrix of a filter that blends one color onto what is drawn. Like Skia, the color is the source and the
	 * drawing the destination of the mode. The result is exact for the modes that keep or scale the drawing's alpha.
	 * SRC_OVER, SCREEN and ADD are exact where the drawing is opaque; where it is translucent they keep its alpha,
	 * so that a filter never fills the transparent parts around a shape. */
	static float[] blendMatrix(int color, PorterDuff.Mode mode) {
		float a = Color.alpha(color) / 255f;
		float[] c = {Color.red(color), Color.green(color), Color.blue(color)};
		float[] m = new float[20];
		m[18] = 1;
		for (int i = 0; i < 3; i++) {
			int scale = i * 5 + i, offset = i * 5 + 4;
			switch (mode) {
				case DST:
				case DST_OVER:
				case DST_IN:
				case DST_OUT:
				case DST_ATOP:
				case XOR:
					m[scale] = 1;
					break;
				case SRC_OVER:
				case SRC_ATOP:
				case OVERLAY:
					m[scale] = 1 - a;
					m[offset] = c[i] * a;
					break;
				case MULTIPLY:
					m[scale] = c[i] / 255;
					break;
				case SCREEN:
					m[scale] = 1 - c[i] * a / 255;
					m[offset] = c[i] * a;
					break;
				case ADD:
					m[scale] = 1;
					m[offset] = c[i] * a;
					break;
				default: /* SRC, SRC_IN, SRC_OUT, CLEAR, and DARKEN and LIGHTEN, which no matrix can express */
					m[offset] = c[i];
					break;
			}
		}
		switch (mode) {
			case SRC:
			case SRC_IN:
			case DST_IN:
			case DST_ATOP:
			case MULTIPLY:
				m[18] = a;
				break;
			case DST_OUT:
			case XOR:
				m[18] = 1 - a;
				break;
			case SRC_OUT:
				m[18] = -a;
				m[19] = 255 * a;
				break;
			case CLEAR:
				m[18] = 0;
				break;
			default:
				break;
		}
		return m;
	}
}
