package android.graphics;

public class RadialGradient extends Shader {

	/* android.atl.GskCanvas draws it, from the focal circle (start) to the circle (end) */
	public final float startX, startY, startRadius, endX, endY, endRadius;
	public final int[] colors;
	public final float[] positions;
	public final TileMode tileMode;

	public RadialGradient(float x, float y, float radius, int[] colors, float[] positions, android.graphics.Shader.TileMode tileMode) {
		this(x, y, 0, x, y, radius, colors, positions, tileMode);
	}

	public RadialGradient(float x, float y, float radius, long[] colors, float[] positions, android.graphics.Shader.TileMode tileMode) {
		this(x, y, radius, toArgb(colors), positions, tileMode);
	}

	/* AOSP two-point conical form: the same argument checks as AOSP; like the other forms the gradient itself is not kept */
	public RadialGradient(float startX, float startY, float startRadius, float endX, float endY, float endRadius, long[] colors, float[] stops, android.graphics.Shader.TileMode tileMode) {
		this(startX, startY, startRadius, endX, endY, endRadius, toArgb(colors), stops, tileMode);
	}

	private RadialGradient(float startX, float startY, float startRadius, float endX, float endY, float endRadius, int[] colors, float[] stops, TileMode tileMode) {
		if (startRadius < 0)
			throw new IllegalArgumentException("starting/focal radius must be >= 0");
		if (endRadius <= 0)
			throw new IllegalArgumentException("ending radius must be > 0");
		if (stops != null && colors.length != stops.length)
			throw new IllegalArgumentException("color and position arrays must be of equal length");
		if (colors.length < 2)
			throw new IllegalArgumentException("needs >= 2 number of colors");
		this.startX = startX;
		this.startY = startY;
		this.startRadius = startRadius;
		this.endX = endX;
		this.endY = endY;
		this.endRadius = endRadius;
		this.colors = colors.clone();
		this.positions = stops != null ? stops.clone() : null;
		this.tileMode = tileMode;
	}

	public RadialGradient(float centerX, float centerY, float radius, int centerColor, int edgeColor, android.graphics.Shader.TileMode tileMode) {
		this(centerX, centerY, radius, new int[] {centerColor, edgeColor}, null, tileMode);
	}

	public RadialGradient(float centerX, float centerY, float radius, long centerColor, long edgeColor, android.graphics.Shader.TileMode tileMode) {
		this(centerX, centerY, radius, new long[] {centerColor, edgeColor}, null, tileMode);
	}

	private static int[] toArgb(long[] colors) {
		int[] argb = new int[colors.length];
		for (int i = 0; i < colors.length; i++)
			argb[i] = Color.toArgb(colors[i]);
		return argb;
	}
}
