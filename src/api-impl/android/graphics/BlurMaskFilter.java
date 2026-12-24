package android.graphics;

public class BlurMaskFilter extends MaskFilter {

	/* AOSP BlurMaskFilter.Blur, in AOSP order (native values 0-3) */
	public static enum Blur {
		NORMAL,
		SOLID,
		OUTER,
		INNER,
	}
	;

	/* android.atl.GskCanvas draws with them; hwui makes a blur of this sigma from the radius (Blur::convertRadiusToSigma()) */
	public final float sigma;
	public final Blur blur;

	public BlurMaskFilter(float radius, Blur blur) {
		this.sigma = radius > 0 ? 0.57735f * radius + 0.5f : 0;
		this.blur = blur;
	}
}
