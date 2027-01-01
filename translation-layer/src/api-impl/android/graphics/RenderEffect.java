package android.graphics;

import android.atl.GskCanvas;

/* ATL: a render effect is applied to the drawing of an android.graphics.RenderNode (a GskRenderNode). A blur of a blur
 * adds the variances; GSK's blur is the same in x and y and has no edge treatment. */
public final class RenderEffect {
	private static final int OFFSET = 0;
	private static final int BLUR = 1;
	private static final int COLOR_FILTER = 2;
	private static final int SHADER = 3;
	private static final int BLEND = 4; // input2 on input
	private static final int CHAIN = 5; // input2 on the result of input

	private final int type;
	private final float x;
	private final float y;
	private final RenderEffect input;
	private final RenderEffect input2;
	private Paint paint;       // the color filter, the shader or the blend mode
	private String inputName;  // the content's name in a RuntimeShader

	private RenderEffect(int type, float x, float y, RenderEffect input, RenderEffect input2) {
		this.type = type;
		this.x = x;
		this.y = y;
		this.input = input;
		this.input2 = input2;
	}

	private RenderEffect(int type, Paint paint, RenderEffect input, RenderEffect input2) {
		this(type, 0, 0, input, input2);
		this.paint = paint;
	}

	public static RenderEffect createOffsetEffect(float offsetX, float offsetY) {
		return new RenderEffect(OFFSET, offsetX, offsetY, null, null);
	}

	public static RenderEffect createOffsetEffect(float offsetX, float offsetY, RenderEffect input) {
		return new RenderEffect(OFFSET, offsetX, offsetY, input, null);
	}

	public static RenderEffect createBlurEffect(float radiusX, float radiusY, RenderEffect inputEffect, Shader.TileMode edgeTreatment) {
		return new RenderEffect(BLUR, radiusX, radiusY, inputEffect, null);
	}

	public static RenderEffect createBlurEffect(float radiusX, float radiusY, Shader.TileMode edgeTreatment) {
		return new RenderEffect(BLUR, radiusX, radiusY, null, null);
	}

	public static RenderEffect createColorFilterEffect(ColorFilter colorFilter) {
		return createColorFilterEffect(colorFilter, null);
	}

	public static RenderEffect createColorFilterEffect(ColorFilter colorFilter, RenderEffect renderEffect) {
		Paint paint = new Paint();
		paint.setColorFilter(colorFilter);
		return new RenderEffect(COLOR_FILTER, paint, renderEffect, null);
	}

	public static RenderEffect createShaderEffect(Shader shader) {
		Paint paint = new Paint();
		paint.setShader(shader instanceof RuntimeShader ? new RuntimeShader((RuntimeShader)shader) : shader);
		return new RenderEffect(SHADER, paint, null, null);
	}

	/* AOSP: the effect keeps the uniforms as they are now */
	public static RenderEffect createRuntimeShaderEffect(RuntimeShader shader, String uniformShaderName) {
		RenderEffect effect = createShaderEffect(shader);
		effect.inputName = uniformShaderName;
		return effect;
	}

	public static RenderEffect createBlendModeEffect(RenderEffect dst, RenderEffect src, BlendMode blendMode) {
		Paint paint = new Paint();
		paint.setBlendMode(blendMode);
		return new RenderEffect(BLEND, paint, dst, src);
	}

	public static RenderEffect createChainEffect(RenderEffect outer, RenderEffect inner) {
		return new RenderEffect(CHAIN, 0, 0, inner, outer);
	}

	/* only blurs and offsets one after the other: accumulate() has it all */
	private boolean isSimple() {
		return (type == OFFSET || type == BLUR || type == CHAIN) && (input == null || input.isSimple()) && (input2 == null || input2.isSimple());
	}

	/** @hide a new GskRenderNode: the effect on the drawing of width x height */
	public long apply(long node, int width, int height) {
		if (isSimple()) {
			float[] effect = new float[3];
			accumulate(effect);
			return RenderNode.applyEffect(node, (float)Math.sqrt(effect[0]), effect[1], effect[2]);
		}
		long content = input != null ? input.apply(node, width, height) : RenderNode.applyEffect(node, 0, 0, 0);
		if (type == CHAIN) {
			long result = input2.apply(content, width, height);
			RenderNode.unref(content);
			return result;
		}
		if (type == OFFSET || type == BLUR) {
			long result = RenderNode.applyEffect(content, type == BLUR ? radiusToSigma(Math.max(x, y)) : 0, type == OFFSET ? x : 0, type == OFFSET ? y : 0);
			RenderNode.unref(content);
			return result;
		}
		long snapshot = RenderNode.createSnapshot();
		GskCanvas canvas = new GskCanvas(snapshot);
		if (type == COLOR_FILTER) {
			canvas.saveLayer(null, paint);
			canvas.drawNode(content);
			canvas.restore();
		} else if (type == BLEND) {
			long source = input2 != null ? input2.apply(node, width, height) : RenderNode.applyEffect(node, 0, 0, 0);
			canvas.drawNode(content);
			canvas.saveLayer(null, paint);
			canvas.drawNode(source);
			canvas.restore();
			RenderNode.unref(source);
		} else if (width > 0 && height > 0) {
			Bitmap picture = null;
			if (inputName != null) {
				picture = new Bitmap(RenderNode.renderNode(content, width, height));
				((RuntimeShader)paint.getShader()).setInputShader(inputName, new BitmapShader(picture, Shader.TileMode.DECAL, Shader.TileMode.DECAL));
			}
			canvas.drawRect(0, 0, width, height, paint);
			if (picture != null)
				picture.recycle();
		}
		RenderNode.unref(content);
		return RenderNode.endSnapshot(snapshot);
	}

	/* SkBlurMask::ConvertRadiusToSigma() */
	private static float radiusToSigma(float radius) {
		return radius > 0 ? 0.57735f * radius + 0.5f : 0.0f;
	}

	/* the blur variance and offset of this effect and its inputs: {variance, offset x, offset y} */
	public void accumulate(float[] out) {
		if (input != null)
			input.accumulate(out);
		if (input2 != null)
			input2.accumulate(out);
		if (type == BLUR) {
			float sigma = radiusToSigma(Math.max(x, y));
			out[0] += sigma * sigma;
		} else if (type == OFFSET) {
			out[1] += x;
			out[2] += y;
		}
	}
}
