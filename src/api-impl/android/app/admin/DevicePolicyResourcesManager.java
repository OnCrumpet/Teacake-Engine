package android.app.admin;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import java.util.function.Supplier;

/** The texts and pictures a device owner can replace (API 33): nobody owns this device, so the app's own are used. */
public class DevicePolicyResourcesManager {
	DevicePolicyResourcesManager() {}

	private static <T> T own(String id, Supplier<T> defaultLoader) {
		if (id == null)
			throw new NullPointerException("id can't be null");
		if (defaultLoader == null)
			throw new NullPointerException("defaultLoader can't be null");
		return defaultLoader.get();
	}

	public Drawable getDrawable(String drawableId, String drawableStyle, Supplier<Drawable> defaultDrawableLoader) {
		return own(drawableId, defaultDrawableLoader);
	}
	public Drawable getDrawable(String drawableId, String drawableStyle, String drawableSource, Supplier<Drawable> defaultDrawableLoader) {
		return own(drawableId, defaultDrawableLoader);
	}
	public Drawable getDrawableForDensity(String drawableId, String drawableStyle, int density, Supplier<Drawable> defaultDrawableLoader) {
		return own(drawableId, defaultDrawableLoader);
	}
	public Drawable getDrawableForDensity(String drawableId, String drawableStyle, String drawableSource, int density, Supplier<Drawable> defaultDrawableLoader) {
		return own(drawableId, defaultDrawableLoader);
	}
	public Icon getDrawableAsIcon(String drawableId, String drawableStyle, Icon defaultIcon) {
		return defaultIcon;
	}
	public Icon getDrawableAsIcon(String drawableId, String drawableStyle, String drawableSource, Icon defaultIcon) {
		return defaultIcon;
	}
	public String getString(String stringId, Supplier<String> defaultStringLoader) {
		return own(stringId, defaultStringLoader);
	}
	/* AOSP formats only texts of the device owner; the app's supplier formats its own */
	public String getString(String stringId, Supplier<String> defaultStringLoader, Object... formatArgs) {
		return own(stringId, defaultStringLoader);
	}
}
