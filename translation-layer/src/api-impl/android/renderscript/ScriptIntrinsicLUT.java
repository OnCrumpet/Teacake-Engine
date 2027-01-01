package android.renderscript;

/* AOSP ScriptIntrinsicLUT: a table of 256 values for each of red, green, blue and alpha */
public final class ScriptIntrinsicLUT extends ScriptIntrinsic {
	private final byte[] mCache = new byte[1024];

	private ScriptIntrinsicLUT(RenderScript rs) {
		super(rs);
		for (int i = 0; i < mCache.length; i++)
			mCache[i] = (byte)i;
	}

	public static ScriptIntrinsicLUT create(RenderScript rs, Element e) {
		e.checkValid();
		return new ScriptIntrinsicLUT(rs);
	}

	private void set(int channel, int index, int value) {
		if (index < 0 || index > 255)
			throw new RSIllegalArgumentException("Index out of range (0-255).");
		if (value < 0 || value > 255)
			throw new RSIllegalArgumentException("Value out of range (0-255).");
		mCache[256 * channel + index] = (byte)value;
	}

	public void setRed(int index, int value) {
		set(0, index, value);
	}

	public void setGreen(int index, int value) {
		set(1, index, value);
	}

	public void setBlue(int index, int value) {
		set(2, index, value);
	}

	public void setAlpha(int index, int value) {
		set(3, index, value);
	}

	public void forEach(Allocation ain, Allocation aout) {
		forEach(ain, aout, null);
	}

	public void forEach(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		checkSameSize(ain, aout);
		int ch = ain.getElement().getVectorSize(), w = aout.getType().getX();
		if (ch != aout.getElement().getVectorSize())
			throw new RSIllegalArgumentException("Input and output do not match in element");
		int[] r = launchRange(aout, opt);
		for (int y = r[2]; y < r[3]; y++) {
			for (int i = (y * w + r[0]) * ch, end = (y * w + r[1]) * ch, c = 0; i < end; i++, c = (c + 1) % ch)
				aout.mData[i] = mCache[256 * c + (ain.mData[i] & 0xff)];
		}
	}
}
