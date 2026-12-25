package android.renderscript;

/* AOSP ScriptIntrinsicYuvToRGB for the input apps hand over as plain bytes: a camera picture in NV21 of the output's
 * size, computed as rsCpuIntrinsicYuvToRGB.cpp does */
public final class ScriptIntrinsicYuvToRGB extends ScriptIntrinsic {
	private Allocation mInput;

	private ScriptIntrinsicYuvToRGB(RenderScript rs) {
		super(rs);
	}

	public static ScriptIntrinsicYuvToRGB create(RenderScript rs, Element e) {
		e.checkValid();
		return new ScriptIntrinsicYuvToRGB(rs);
	}

	public void setInput(Allocation ain) {
		mInput = ain;
	}

	public void forEach(Allocation aout) {
		int w = aout.getType().getX(), h = Math.max(aout.getType().getY(), 1), stride = (w + 1) / 2 * 2;
		if (mInput == null || aout.getElement().getVectorSize() != 4 || mInput.mData.length < w * h + stride * ((h + 1) / 2))
			throw new RSIllegalArgumentException("Input is not an NV21 picture of the output's size");
		byte[] in = mInput.mData, out = aout.mData;
		for (int y = 0, o = 0; y < h; y++) {
			for (int x = 0; x < w; x++, o += 4) {
				int uv = w * h + y / 2 * stride + x / 2 * 2;
				int l = ((in[y * w + x] & 0xff) - 16) * 298 + 128, v = (in[uv] & 0xff) - 128, u = (in[uv + 1] & 0xff) - 128;
				out[o] = toByte((l + v * 409) >> 8);
				out[o + 1] = toByte((l - u * 100 - v * 208) >> 8);
				out[o + 2] = toByte((l + u * 516) >> 8);
				out[o + 3] = (byte)255;
			}
		}
	}
}
