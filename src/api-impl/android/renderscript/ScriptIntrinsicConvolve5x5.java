package android.renderscript;

/* AOSP ScriptIntrinsicConvolve5x5, computed as rsCpuIntrinsicConvolve5x5.cpp does: the pixels beyond the edge are those of
 * the edge */
public final class ScriptIntrinsicConvolve5x5 extends ScriptIntrinsic {
	private final float[] mValues = new float[25];
	private Allocation mInput;

	private ScriptIntrinsicConvolve5x5(RenderScript rs) {
		super(rs);
		mValues[12] = 1;
	}

	public static ScriptIntrinsicConvolve5x5 create(RenderScript rs, Element e) {
		e.checkValid();
		return new ScriptIntrinsicConvolve5x5(rs);
	}

	public void setInput(Allocation ain) {
		mInput = ain;
	}

	public void setCoefficients(float[] v) {
		System.arraycopy(v, 0, mValues, 0, mValues.length);
	}

	public void forEach(Allocation aout) {
		forEach(aout, null);
	}

	public void forEach(Allocation aout, Script.LaunchOptions opt) {
		convolve(mInput, aout, mValues, 5, opt);
	}
}
