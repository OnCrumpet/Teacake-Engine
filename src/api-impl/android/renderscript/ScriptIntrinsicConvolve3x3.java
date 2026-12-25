package android.renderscript;

/* AOSP ScriptIntrinsicConvolve3x3, computed as rsCpuIntrinsicConvolve3x3.cpp does: the pixels beyond the edge are those of
 * the edge */
public final class ScriptIntrinsicConvolve3x3 extends ScriptIntrinsic {
	private final float[] mValues = new float[9];
	private Allocation mInput;

	private ScriptIntrinsicConvolve3x3(RenderScript rs) {
		super(rs);
		mValues[4] = 1;
	}

	public static ScriptIntrinsicConvolve3x3 create(RenderScript rs, Element e) {
		e.checkValid();
		return new ScriptIntrinsicConvolve3x3(rs);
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
		convolve(mInput, aout, mValues, 3, opt);
	}
}
