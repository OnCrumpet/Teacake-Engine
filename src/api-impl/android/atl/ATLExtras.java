package android.atl;

import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.util.Slog;
import android.util.SparseArray;
import java.util.ArrayList;
import java.util.Map;

/**
 * Extras that cross from one package to another. On Android every intent between packages goes through a Parcel, so
 * each side gets objects of its own copy of a class: the app's SignInConfiguration (Google's client library) arrives
 * as the one of Play Services. Packages that ATL loads into the app's process (microG) would get the other side's
 * objects, which they cannot cast; those values are written to a Parcel and read with the receiver's class loader.
 */
public final class ATLExtras {
	private static final String TAG = "ATLExtras";

	private ATLExtras() {}

	/** the intent for `receiver`; the same one when nothing in it is of another loaded package */
	public static Intent carry(Intent intent, ATLLoadedApp receiver) {
		if (intent == null || receiver == null || !ATLLoadedAppManager.hasLoadedApps())
			return intent;
		Bundle extras = intent.getExtras();
		if (extras == null || !isForeign(extras, receiver))
			return intent;
		Bundle carried = new Bundle(receiver.class_loader);
		for (String key : new ArrayList<>(extras.keySet())) {
			Object value = extras.get(key);
			if (isForeign(value, receiver)) {
				Parcel parcel = Parcel.obtain();
				try {
					parcel.writeValue(value);
					parcel.setDataPosition(0);
					value = parcel.readValue(receiver.class_loader);
				} catch (ReflectiveOperationException | RuntimeException e) {
					/* like the lazy values of Android's Bundle: an object the receiver does not know matters only
					 * when the receiver asks for it */
					Slog.w(TAG, "the extra " + key + " does not reach " + receiver.pkg.packageName + ": " + e);
				} finally {
					parcel.recycle();
				}
			}
			carried.atlPut(key, value);
		}
		Intent result = new Intent(intent);
		result.replaceExtras(carried);
		return result;
	}

	private static boolean isForeign(Object value, ATLLoadedApp receiver) {
		if (value == null)
			return false;
		if (value instanceof Bundle) {
			for (String key : ((Bundle)value).keySet()) {
				if (isForeign(((Bundle)value).get(key), receiver))
					return true;
			}
			return false;
		}
		if (value instanceof Intent)
			return isForeign(((Intent)value).getExtras(), receiver);
		if (value instanceof Iterable) {
			for (Object item : (Iterable<?>)value) {
				if (isForeign(item, receiver))
					return true;
			}
		} else if (value instanceof Object[]) {
			for (Object item : (Object[])value) {
				if (isForeign(item, receiver))
					return true;
			}
		} else if (value instanceof Map) {
			if (isForeign(((Map<?, ?>)value).keySet(), receiver) || isForeign(((Map<?, ?>)value).values(), receiver))
				return true;
		} else if (value instanceof SparseArray) {
			SparseArray<?> array = (SparseArray<?>)value;
			for (int i = 0; i < array.size(); i++) {
				if (isForeign(array.valueAt(i), receiver))
					return true;
			}
		}
		Class<?> cls = value.getClass();
		while (cls.isArray())
			cls = cls.getComponentType();
		return ATLLoadedAppManager.isOfOtherApp(cls.getClassLoader(), receiver);
	}
}
