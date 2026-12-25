package android.renderscript;

/* AOSP ScriptIntrinsic, with what the computations of the intrinsics share */
public abstract class ScriptIntrinsic extends Script {
	ScriptIntrinsic(RenderScript rs) {
		super(rs);
	}

	/* the pixels a kernel runs over: { x start, x end, y start, y end }, as AOSP an end of 0 is the whole extent */
	static int[] launchRange(Allocation aout, LaunchOptions opt) {
		int w = aout.getType().getX();
		int h = Math.max(aout.getType().getY(), 1);
		if (opt == null)
			return new int[] {0, w, 0, h};
		return new int[] {opt.getXStart(), opt.getXEnd() == 0 ? w : Math.min(opt.getXEnd(), w),
		                  opt.getYStart(), opt.getYEnd() == 0 ? h : Math.min(opt.getYEnd(), h)};
	}

	static void checkSameSize(Allocation ain, Allocation aout) {
		if (ain.getType().getX() != aout.getType().getX() || ain.getType().getY() != aout.getType().getY())
			throw new RSRuntimeException("Dimension mismatch between parameters ain and aout!");
	}

	static byte toByte(float v) {
		return (byte)Math.min(Math.max((int)v, 0), 255);
	}

	static void convolve(Allocation ain, Allocation aout, float[] k, int size, LaunchOptions opt) {
		if (ain == null)
			throw new RSIllegalArgumentException("Input must be set before the convolution runs");
		checkSameSize(ain, aout);
		int ch = ain.getElement().getVectorSize();
		if (ch != aout.getElement().getVectorSize())
			throw new RSIllegalArgumentException("Input and output do not match in element");
		int w = ain.getType().getX(), h = Math.max(ain.getType().getY(), 1), half = size / 2;
		byte[] in = ain == aout ? ain.mData.clone() : ain.mData;
		int[] r = launchRange(aout, opt);
		int[] offsets = new int[size];
		for (int y = r[2]; y < r[3]; y++) {
			for (int i = 0; i < size; i++)
				offsets[i] = Math.min(Math.max(y + i - half, 0), h - 1) * w;
			for (int x = r[0]; x < r[1]; x++) {
				for (int c = 0; c < ch; c++) {
					float sum = 0.5f;
					for (int j = 0, n = 0; j < size; j++) {
						for (int i = 0; i < size; i++, n++)
							sum += (in[(offsets[j] + Math.min(Math.max(x + i - half, 0), w - 1)) * ch + c] & 0xff) * k[n];
					}
					aout.mData[(y * w + x) * ch + c] = toByte(sum);
				}
			}
		}
	}
}
