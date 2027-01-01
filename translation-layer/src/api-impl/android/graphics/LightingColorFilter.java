package android.graphics;

/* AOSP graphics/java/android/graphics/LightingColorFilter.java: the Java side (mMul, mAdd and their accessors); like
 * ColorFilter itself it has no native Skia filter behind it in ATL */
public class LightingColorFilter extends ColorFilter {
	private int mMul;
	private int mAdd;

	public LightingColorFilter(int mul, int add) {
		mMul = mul;
		mAdd = add;
	}

	public int getColorMultiply() {
		return mMul;
	}

	public void setColorMultiply(int mul) {
		mMul = mul;
	}

	public int getColorAdd() {
		return mAdd;
	}

	public void setColorAdd(int add) {
		mAdd = add;
	}

	/* the drawing's color times mMul plus mAdd; the alpha stays */
	@Override
	public float[] toMatrix() {
		return new float[] {
		    Color.red(mMul) / 255f, 0, 0, 0, Color.red(mAdd),
		    0, Color.green(mMul) / 255f, 0, 0, Color.green(mAdd),
		    0, 0, Color.blue(mMul) / 255f, 0, Color.blue(mAdd),
		    0, 0, 0, 1, 0};
	}
}
