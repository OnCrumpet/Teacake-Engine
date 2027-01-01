package android.graphics;

/* android.atl.GskCanvas draws the first shader and then the second with the mode */
public class ComposeShader extends Shader {

	public final Shader shaderA;
	public final Shader shaderB;
	private final Xfermode xfermode;
	private final BlendMode blendMode;

	private ComposeShader(Shader shaderA, Shader shaderB, Xfermode xfermode, BlendMode blendMode) {
		if (shaderA == null || shaderB == null)
			throw new IllegalArgumentException("Shader parameters must not be null");
		this.shaderA = shaderA;
		this.shaderB = shaderB;
		this.xfermode = xfermode;
		this.blendMode = blendMode;
	}

	public ComposeShader(Shader shaderA, Shader shaderB, Xfermode mode) {
		this(shaderA, shaderB, mode, null);
	}

	public ComposeShader(Shader shaderA, Shader shaderB, PorterDuff.Mode mode) {
		this(shaderA, shaderB, new PorterDuffXfermode(mode), null);
	}

	public ComposeShader(Shader shaderA, Shader shaderB, BlendMode blendMode) {
		this(shaderA, shaderB, null, blendMode);
	}

	/** gives the paint the mode in which the second shader is drawn */
	public void applyMode(Paint paint) {
		if (blendMode != null)
			paint.setBlendMode(blendMode);
		else
			paint.setXfermode(xfermode);
	}
}
