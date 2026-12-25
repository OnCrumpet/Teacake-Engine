package android.graphics;

import android.content.res.AssetManager;
import android.graphics.fonts.FontVariationAxis;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;

/** AOSP's hidden android.graphics.FontFamily, which older versions of AndroidX (TypefaceCompatApi26Impl) reach by reflection */
public class FontFamily {
	private static class Entry {
		File file;
		int weight;
		int italic;
		FontVariationAxis[] axes;
	}

	private final ArrayList<Entry> fonts = new ArrayList<>();

	private boolean add(InputStream in, int weight, int italic, FontVariationAxis[] axes) throws IOException {
		Entry entry = new Entry();
		entry.file = Typeface.copyToFontFile(in);
		entry.weight = weight;
		entry.italic = italic;
		entry.axes = axes;
		return fonts.add(entry);
	}

	/* isAsset: a file of assets/, otherwise a path within the APK (res/font/...) */
	public boolean addFontFromAssetManager(AssetManager mgr, String path, int cookie, boolean isAsset, int ttcIndex, int weight, int isItalic, FontVariationAxis[] axes) {
		try {
			return add(isAsset ? mgr.open(path) : mgr.openNonAsset(path), weight, isItalic, axes);
		} catch (IOException e) {
			return false;
		}
	}

	public boolean addFontFromBuffer(ByteBuffer font, int ttcIndex, FontVariationAxis[] axes, int weight, int italic) {
		ByteBuffer data = font.duplicate();
		byte[] bytes = new byte[data.remaining()];
		data.get(bytes);
		try {
			return add(new ByteArrayInputStream(bytes), weight, italic, axes);
		} catch (IOException e) {
			return false;
		}
	}

	public boolean freeze() {
		return !fonts.isEmpty();
	}

	public void abortCreation() {
		fonts.clear();
	}

	/** the families as the ones of the public API, or null when there is no font in them */
	static Typeface createTypeface(FontFamily[] families, String fallbackName, int weight, int italic) {
		Typeface.CustomFallbackBuilder builder = null;
		android.graphics.fonts.Font first = null;
		try {
			for (FontFamily family : families) {
				android.graphics.fonts.FontFamily.Builder familyBuilder = null;
				for (Entry entry : family.fonts) {
					android.graphics.fonts.Font.Builder fontBuilder = new android.graphics.fonts.Font.Builder(entry.file)
					                                                      .setFontVariationSettings(entry.axes);
					if (entry.weight > 0)
						fontBuilder.setWeight(entry.weight);
					if (entry.italic == 0 || entry.italic == 1)
						fontBuilder.setSlant(entry.italic);
					android.graphics.fonts.Font font = fontBuilder.build();
					if (first == null)
						first = font;
					if (familyBuilder == null)
						familyBuilder = new android.graphics.fonts.FontFamily.Builder(font);
					else
						familyBuilder.addFont(font);
				}
				if (familyBuilder == null)
					continue;
				if (builder == null)
					builder = new Typeface.CustomFallbackBuilder(familyBuilder.build());
				else
					builder.addCustomFallback(familyBuilder.build());
			}
		} catch (IOException | IllegalArgumentException e) {
			return null;
		}
		if (builder == null)
			return null;
		if (fallbackName != null)
			builder.setSystemFallback(fallbackName);
		android.graphics.fonts.FontStyle style = first.getStyle();
		return builder.setStyle(new android.graphics.fonts.FontStyle(weight > 0 ? weight : style.getWeight(),
		                                                             italic == 0 || italic == 1 ? italic : style.getSlant()))
		    .build();
	}
}
