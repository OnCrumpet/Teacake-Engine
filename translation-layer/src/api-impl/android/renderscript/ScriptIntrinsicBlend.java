package android.renderscript;

/* AOSP ScriptIntrinsicBlend: puts ain over aout, both with 4 premultiplied colours (rsCpuIntrinsicBlend.cpp) */
public class ScriptIntrinsicBlend extends ScriptIntrinsic {
	private enum Op { Clear, Src, Dst, SrcOver, DstOver, SrcIn, DstIn, SrcOut, DstOut, SrcAtop, DstAtop, Xor, Multiply, Add, Subtract }

	private ScriptIntrinsicBlend(RenderScript rs) {
		super(rs);
	}

	public static ScriptIntrinsicBlend create(RenderScript rs, Element e) {
		e.checkValid();
		return new ScriptIntrinsicBlend(rs);
	}

	private void blend(Op op, Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		if (ain.getElement().getVectorSize() != 4)
			throw new RSIllegalArgumentException("Input is not of expected format.");
		if (aout.getElement().getVectorSize() != 4)
			throw new RSIllegalArgumentException("Output is not of expected format.");
		checkSameSize(ain, aout);
		int[] r = launchRange(aout, opt);
		int w = aout.getType().getX();
		for (int y = r[2]; y < r[3]; y++) {
			for (int p = (y * w + r[0]) * 4, end = (y * w + r[1]) * 4; p < end; p += 4) {
				int sa = ain.mData[p + 3] & 0xff, da = aout.mData[p + 3] & 0xff;
				for (int c = 0; c < 4; c++)
					aout.mData[p + c] = (byte)Math.min(Math.max(blend(op, ain.mData[p + c] & 0xff, aout.mData[p + c] & 0xff, sa, da), 0), 255);
			}
		}
	}

	private static int blend(Op op, int s, int d, int sa, int da) {
		switch (op) {
			case Clear:
				return 0;
			case Src:
				return s;
			case SrcOver:
				return s + mul(d, 255 - sa);
			case DstOver:
				return d + mul(s, 255 - da);
			case SrcIn:
				return mul(s, da);
			case DstIn:
				return mul(d, sa);
			case SrcOut:
				return mul(s, 255 - da);
			case DstOut:
				return mul(d, 255 - sa);
			case SrcAtop:
				return mul(s, da) + mul(d, 255 - sa);
			case DstAtop:
				return mul(d, sa) + mul(s, 255 - da);
			case Xor:
				return mul(s, 255 - da) + mul(d, 255 - sa);
			case Multiply:
				return mul(s, d);
			case Add:
				return s + d;
			case Subtract:
				return d - s;
			default:
				return d;
		}
	}

	private static int mul(int a, int b) {
		return (a * b + 127) / 255;
	}

	public void forEachClear(Allocation ain, Allocation aout) {
		forEachClear(ain, aout, null);
	}

	public void forEachClear(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Clear, ain, aout, opt);
	}

	public void forEachSrc(Allocation ain, Allocation aout) {
		forEachSrc(ain, aout, null);
	}

	public void forEachSrc(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Src, ain, aout, opt);
	}

	public void forEachDst(Allocation ain, Allocation aout) {
		forEachDst(ain, aout, null);
	}

	public void forEachDst(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Dst, ain, aout, opt);
	}

	public void forEachSrcOver(Allocation ain, Allocation aout) {
		forEachSrcOver(ain, aout, null);
	}

	public void forEachSrcOver(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.SrcOver, ain, aout, opt);
	}

	public void forEachDstOver(Allocation ain, Allocation aout) {
		forEachDstOver(ain, aout, null);
	}

	public void forEachDstOver(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.DstOver, ain, aout, opt);
	}

	public void forEachSrcIn(Allocation ain, Allocation aout) {
		forEachSrcIn(ain, aout, null);
	}

	public void forEachSrcIn(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.SrcIn, ain, aout, opt);
	}

	public void forEachDstIn(Allocation ain, Allocation aout) {
		forEachDstIn(ain, aout, null);
	}

	public void forEachDstIn(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.DstIn, ain, aout, opt);
	}

	public void forEachSrcOut(Allocation ain, Allocation aout) {
		forEachSrcOut(ain, aout, null);
	}

	public void forEachSrcOut(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.SrcOut, ain, aout, opt);
	}

	public void forEachDstOut(Allocation ain, Allocation aout) {
		forEachDstOut(ain, aout, null);
	}

	public void forEachDstOut(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.DstOut, ain, aout, opt);
	}

	public void forEachSrcAtop(Allocation ain, Allocation aout) {
		forEachSrcAtop(ain, aout, null);
	}

	public void forEachSrcAtop(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.SrcAtop, ain, aout, opt);
	}

	public void forEachDstAtop(Allocation ain, Allocation aout) {
		forEachDstAtop(ain, aout, null);
	}

	public void forEachDstAtop(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.DstAtop, ain, aout, opt);
	}

	public void forEachXor(Allocation ain, Allocation aout) {
		forEachXor(ain, aout, null);
	}

	public void forEachXor(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Xor, ain, aout, opt);
	}

	public void forEachMultiply(Allocation ain, Allocation aout) {
		forEachMultiply(ain, aout, null);
	}

	public void forEachMultiply(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Multiply, ain, aout, opt);
	}

	public void forEachAdd(Allocation ain, Allocation aout) {
		forEachAdd(ain, aout, null);
	}

	public void forEachAdd(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Add, ain, aout, opt);
	}

	public void forEachSubtract(Allocation ain, Allocation aout) {
		forEachSubtract(ain, aout, null);
	}

	public void forEachSubtract(Allocation ain, Allocation aout, Script.LaunchOptions opt) {
		blend(Op.Subtract, ain, aout, opt);
	}
}
