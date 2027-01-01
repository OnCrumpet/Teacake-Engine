package android.renderscript;

/* AOSP ScriptIntrinsicResize: bicubic scaling (rsCpuIntrinsicResize.cpp) */
public final class ScriptIntrinsicResize extends ScriptIntrinsic {
	private Allocation mInput;

	private ScriptIntrinsicResize(RenderScript rs) {
		super(rs);
	}

	public static ScriptIntrinsicResize create(RenderScript rs) {
		return new ScriptIntrinsicResize(rs);
	}

	public void setInput(Allocation ain) {
		mInput = ain;
	}

	public void forEach_bicubic(Allocation aout) {
		if (aout == mInput)
			throw new RSIllegalArgumentException("Output cannot be same as Input.");
		forEach_bicubic(aout, null);
	}

	public void forEach_bicubic(Allocation aout, Script.LaunchOptions opt) {
		if (mInput == null || mInput.getElement().getVectorSize() != aout.getElement().getVectorSize())
			throw new RSIllegalArgumentException("Input and output do not match in element");
		int ch = aout.getElement().getVectorSize();
		int w = aout.getType().getX(), h = Math.max(aout.getType().getY(), 1);
		int iw = mInput.getType().getX(), ih = Math.max(mInput.getType().getY(), 1);
		int[] r = launchRange(aout, opt);
		int[] xs = new int[4], ys = new int[4];
		float[] wx = new float[4], wy = new float[4];
		for (int y = r[2]; y < r[3]; y++) {
			weights(y, ih, h, ys, wy);
			for (int x = r[0]; x < r[1]; x++) {
				weights(x, iw, w, xs, wx);
				for (int c = 0; c < ch; c++) {
					float sum = 0.5f;
					for (int j = 0; j < 4; j++) {
						for (int i = 0; i < 4; i++)
							sum += (mInput.mData[(ys[j] * iw + xs[i]) * ch + c] & 0xff) * wx[i] * wy[j];
					}
					aout.mData[(y * w + x) * ch + c] = toByte(sum);
				}
			}
		}
	}

	/* the four input pixels around output pixel n and their Catmull-Rom weights */
	private static void weights(int n, int inSize, int outSize, int[] at, float[] weight) {
		float f = (n + 0.5f) * inSize / outSize - 0.5f;
		int start = (int)Math.floor(f);
		float t = f - start, t2 = t * t, t3 = t2 * t;
		for (int i = 0; i < 4; i++)
			at[i] = Math.min(Math.max(start - 1 + i, 0), inSize - 1);
		weight[0] = 0.5f * (-t3 + 2 * t2 - t);
		weight[1] = 0.5f * (3 * t3 - 5 * t2 + 2);
		weight[2] = 0.5f * (-3 * t3 + 4 * t2 + t);
		weight[3] = 0.5f * (t3 - t2);
	}
}
