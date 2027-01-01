package android.app.slice;

import android.content.Context;
import android.net.Uri;

/* AOSP writes these to the statistics of the system, which are not collected here */
public class SliceMetrics {
	public SliceMetrics(Context context, Uri uri) {}

	public void logVisible() {}

	public void logHidden() {}

	public void logTouch(int actionType, Uri subSlice) {}
}
