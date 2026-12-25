package android.renderscript;

/* AOSP ScriptIntrinsicColorMatrix for 8 bit data: every colour times a 4x4 matrix, plus a colour, where 1 is the
 * brightest value. Colours an element does not have count as 0 */
public final class ScriptIntrinsicColorMatrix extends ScriptIntrinsic {
	private final Matrix4f mMatrix = new Matrix4f();
	private final Float4 mAdd = new Float4();

	private ScriptIntrinsicColorMatrix(RenderScript rs) {
		super(rs);
	}

	public static ScriptIntrinsicColorMatrix create(RenderScript rs, Element e) {
		return create(rs);
	}

	public static ScriptIntrinsicColorMatrix create(RenderScript rs) {
		return new ScriptIntrinsicColorMatrix(rs);
	}

	public void setColorMatrix(Matrix4f m) {
		mMatrix.load(m);
	}

	public void setColorMatrix(Matrix3f m) {
		mMatrix.load(m);
	}

	public void setAdd(Float4 f) {
		setAdd(f.x, f.y, f.z, f.w);
	}

	public void setAdd(float r, float g, float b, float a) {
		mAdd.x = r;
		mAdd.y = g;
		mAdd.z = b;
		mAdd.w = a;
	}

	private void setRows(float... m) {
		mMatrix.loadIdentity();
		for (int y = 0; y < 3; y++) {
			for (int x = 0; x < 3; x++)
				mMatrix.set(x, y, m[3 * y + x]);
		}
	}

	public void setGreyscale() {
		setRows(0.299f, 0.587f, 0.114f, 0.299f, 0.587f, 0.114f, 0.299f, 0.587f, 0.114f);
	}

	public void setYUVtoRGB() {
		setRows(1.f, 0.f, 1.13983f, 1.f, -0.39465f, -0.5806f, 1.f, 2.03211f, 0.f);
	}

	public void setRGBtoYUV() {
		setRows(0.299f, 0.587f, 0.114f, -0.14713f, -0.28886f, 0.436f, 0.615f, -0.51499f, -0.10001f);
	}

	public void forEach(Allocation ain, Allocation aout) {
		forEach(ain, aout, null);
	}

	public void forEach(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		checkSameSize(ain, aout);
		int chIn = ain.getElement().getVectorSize(), chOut = aout.getElement().getVectorSize(), w = aout.getType().getX();
		float[] m = mMatrix.getArray();
		float[] add = {mAdd.x * 255 + 0.5f, mAdd.y * 255 + 0.5f, mAdd.z * 255 + 0.5f, mAdd.w * 255 + 0.5f};
		int[] r = launchRange(aout, opt);
		int[] c = new int[4];
		for (int y = r[2]; y < r[3]; y++) {
			for (int x = r[0]; x < r[1]; x++) {
				for (int i = 0, p = (y * w + x) * chIn; i < chIn; i++)
					c[i] = ain.mData[p + i] & 0xff;
				for (int i = 0, p = (y * w + x) * chOut; i < chOut; i++)
					aout.mData[p + i] = toByte(c[0] * m[i] + c[1] * m[4 + i] + c[2] * m[8 + i] + c[3] * m[12 + i] + add[i]);
			}
		}
	}
}
