package android.graphics.drawable;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.Resources.Theme;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.NinePatch;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.util.AttributeSet;
import com.android.internal.R;
import java.io.IOException;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

public class NinePatchDrawable extends Drawable {

	/* the padding of the chunk, as the decoder reports it for the bitmap's density (AOSP NinePatchState.mPadding) */
	private Rect sourcePadding;
	/* AOSP NinePatchDrawable.mPadding: sourcePadding scaled to the density it is shown at */
	private Rect mPadding;

	public NinePatchDrawable(Resources res, Bitmap bitmap, byte[] data, Rect padding, String name) {
		if (bitmap != null && data != null)
			setPaintable(nativeCreate(data, bitmap.getTexture()));
		if (padding != null)
			sourcePadding = new Rect(padding);
		if (paintable != 0 && res != null)
			setScale(bitmap.getDensity(), res.getDisplayMetrics().densityDpi);
		else
			computePadding(0, 0);
	}

	/* AOSP's deprecated constructor without Resources: the bitmap's own density is what is shown */
	public NinePatchDrawable(Bitmap bitmap, byte[] chunk, Rect padding, String srcName) {
		this((Resources)null, bitmap, chunk, padding, srcName);
	}

	/* AOSP NinePatchDrawable(NinePatch), deprecated: no Resources, an empty padding */
	public NinePatchDrawable(NinePatch patch) {
		this((Resources)null, patch);
	}

	public NinePatchDrawable(Resources res, NinePatch patch) {
		this(res, patch.getBitmap(), patch.getChunk(), new Rect(), null);
	}

	NinePatchDrawable(String path) {
		setPaintable(nativeCreate(path));
	}

	/* a 9-patch made for density, shown at targetDensity */
	NinePatchDrawable(String path, int density, int targetDensity) {
		this(path);
		if (paintable != 0)
			setScale(density, targetDensity);
	}

	private void setScale(int density, int targetDensity) {
		if (density != Bitmap.DENSITY_NONE && targetDensity != 0 && density != targetDensity)
			nativeSetScale(paintable, density / (float)targetDensity);
		computePadding(density, targetDensity);
	}

	/* AOSP NinePatchDrawable.computeBitmapSize(): the padding of the chunk, scaled from the bitmap's density to the
	 * density of the display (the decoder of AOSP scales the pixels and the chunk, here only the paintable is scaled) */
	private void computePadding(int sourceDensity, int targetDensity) {
		if (sourcePadding == null) {
			mPadding = null;
			return;
		}
		if (mPadding == null)
			mPadding = new Rect();
		if (sourceDensity == Bitmap.DENSITY_NONE || sourceDensity == 0 || targetDensity == 0) {
			mPadding.set(sourcePadding);
			return;
		}
		mPadding.left = Drawable.scaleFromDensity(sourcePadding.left, sourceDensity, targetDensity, true);
		mPadding.top = Drawable.scaleFromDensity(sourcePadding.top, sourceDensity, targetDensity, true);
		mPadding.right = Drawable.scaleFromDensity(sourcePadding.right, sourceDensity, targetDensity, true);
		mPadding.bottom = Drawable.scaleFromDensity(sourcePadding.bottom, sourceDensity, targetDensity, true);
	}

	/* AOSP NinePatchDrawable.getPadding() (without the mirroring of auto-mirrored drawables) */
	@Override
	public boolean getPadding(Rect padding) {
		if (mPadding != null) {
			padding.set(mPadding);
			return (mPadding.left | mPadding.top | mPadding.right | mPadding.bottom) != 0;
		}
		return super.getPadding(padding);
	}

	private ColorStateList tintList;
	private PorterDuff.Mode tintMode = DEFAULT_TINT_MODE;
	private ColorFilter colorFilter;

	/* Like AOSP's draw(), a colour filter set with setColorFilter() overrides the filter made from the
	 * tint (updateTintFilter(), with the default mode SRC_IN) */
	private void updateNativeTint() {
		ColorFilter filter = colorFilter;
		if (filter == null && tintList != null && tintMode != null)
			filter = new PorterDuffColorFilter(tintList.getColorForState(getState(), Color.TRANSPARENT), tintMode);
		if (paintable != 0)
			nativeSetFilter(paintable, filter != null ? filter.toMatrix() : null);
	}

	private NinePatchDrawable(NinePatchDrawable source) {
		if (source.paintable != 0)
			setPaintable(nativeCopy(source.paintable));
		sourcePadding = source.sourcePadding;
		mPadding = source.mPadding;
		tintList = source.tintList;
		tintMode = source.tintMode;
		if (tintList != null)
			updateNativeTint();
	}

	/* AOSP NinePatchDrawable.NinePatchState: what a drawable made from it starts with (not the colour filter, which
	 * AOSP keeps in the drawable's paint). The state holds a drawable of its own that nobody draws or changes. */
	private static class NinePatchState extends ConstantState {
		private final NinePatchDrawable source;

		NinePatchState(NinePatchDrawable drawable) {
			source = new NinePatchDrawable(drawable);
		}

		@Override
		public Drawable newDrawable() {
			return new NinePatchDrawable(source);
		}

		@Override
		public int getChangingConfigurations() {
			return source.getChangingConfigurations();
		}
	}

	@Override
	public ConstantState getConstantState() {
		return new NinePatchState(this);
	}

	/* <nine-patch android:src="..." android:tint="..."/> */
	@Override
	public void inflate(Resources r, XmlPullParser parser, AttributeSet attrs, Theme theme)
	    throws XmlPullParserException, IOException {
		final TypedArray a = obtainAttributes(r, theme, attrs, R.styleable.NinePatchDrawable);
		Drawable src = a.getDrawable(R.styleable.NinePatchDrawable_src);
		if (!(src instanceof NinePatchDrawable)) {
			a.recycle();
			throw new XmlPullParserException("<nine-patch> requires a valid 9-patch source image");
		}
		setPaintable(src.paintable);
		sourcePadding = ((NinePatchDrawable)src).sourcePadding;
		mPadding = ((NinePatchDrawable)src).mPadding;
		if (a.hasValue(R.styleable.NinePatchDrawable_tintMode))
			tintMode = Drawable.parseTintMode(a.getInt(R.styleable.NinePatchDrawable_tintMode, -1), tintMode);
		if (a.hasValue(R.styleable.NinePatchDrawable_tint))
			setTintList(a.getColorStateList(R.styleable.NinePatchDrawable_tint));
		a.recycle();
	}

	@Override
	public void setTintList(ColorStateList tint) {
		tintList = tint;
		updateNativeTint();
		invalidateSelf();
	}

	@Override
	public void setTintMode(PorterDuff.Mode tintMode) {
		this.tintMode = tintMode;
		updateNativeTint();
		invalidateSelf();
	}

	@Override
	public boolean isStateful() {
		return tintList != null && tintList.isStateful();
	}

	@Override
	protected boolean onStateChange(int[] stateSet) {
		if (tintList != null && tintMode != null) {
			updateNativeTint();
			return true;
		}
		return false;
	}

	@Override
	public void setColorFilter(ColorFilter colorFilter) {
		this.colorFilter = colorFilter;
		updateNativeTint();
		invalidateSelf();
	}

	@Override
	public ColorFilter getColorFilter() {
		return colorFilter;
	}

	private native long nativeCreate(byte[] data, long texture);
	private native long nativeCreate(String path);
	private native long nativeCopy(long paintable);
	private native void nativeSetFilter(long paintable, float[] matrix);
	private native void nativeSetScale(long paintable, float scale);
	private native int nativeGetWidth(long paintable);
	private native int nativeGetHeight(long paintable);

	@Override
	public int getIntrinsicWidth() {
		return paintable != 0 ? nativeGetWidth(paintable) : -1;
	}

	@Override
	public int getIntrinsicHeight() {
		return paintable != 0 ? nativeGetHeight(paintable) : -1;
	}

	private android.graphics.Paint mPaint;

	/* AOSP draws with it; here only the tint and the color filter of the drawable count */
	public android.graphics.Paint getPaint() {
		if (mPaint == null)
			mPaint = new android.graphics.Paint();
		return mPaint;
	}

	/* deprecated in AOSP: the density of the screen is used from the start */
	public void setTargetDensity(android.graphics.Canvas canvas) {}
	public void setTargetDensity(android.util.DisplayMetrics metrics) {}
	public void setTargetDensity(int density) {}
}
