package android.content;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.util.AttributeSet;
import android.util.Log;
import android.util.Xml;
import com.android.internal.R;
import com.android.internal.util.XmlUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

public class RestrictionsManager {
	private static final String TAG = "RestrictionsManager";
	private static final String TAG_RESTRICTION = "restriction";

	private final Context mContext;

	public RestrictionsManager(Context context) {
		mContext = context;
	}

	/* AOSP RestrictionsManager public constants */
	public static final String ACTION_PERMISSION_RESPONSE_RECEIVED = "android.content.action.PERMISSION_RESPONSE_RECEIVED";
	public static final String ACTION_REQUEST_PERMISSION = "android.content.action.REQUEST_PERMISSION";
	public static final String ACTION_REQUEST_LOCAL_APPROVAL = "android.content.action.REQUEST_LOCAL_APPROVAL";
	public static final String EXTRA_PACKAGE_NAME = "android.content.extra.PACKAGE_NAME";
	public static final String EXTRA_REQUEST_TYPE = "android.content.extra.REQUEST_TYPE";
	public static final String EXTRA_REQUEST_ID = "android.content.extra.REQUEST_ID";
	public static final String EXTRA_REQUEST_BUNDLE = "android.content.extra.REQUEST_BUNDLE";
	public static final String EXTRA_RESPONSE_BUNDLE = "android.content.extra.RESPONSE_BUNDLE";
	public static final String REQUEST_TYPE_APPROVAL = "android.request.type.approval";
	public static final String REQUEST_KEY_ID = "android.request.id";
	public static final String REQUEST_KEY_DATA = "android.request.data";
	public static final String REQUEST_KEY_TITLE = "android.request.title";
	public static final String REQUEST_KEY_MESSAGE = "android.request.mesg";
	public static final String REQUEST_KEY_ICON = "android.request.icon";
	public static final String REQUEST_KEY_APPROVE_LABEL = "android.request.approve_label";
	public static final String REQUEST_KEY_DENY_LABEL = "android.request.deny_label";
	public static final String REQUEST_KEY_NEW_REQUEST = "android.request.new_request";
	public static final String RESPONSE_KEY_RESULT = "android.response.result";
	public static final int RESULT_APPROVED = 1;
	public static final int RESULT_DENIED = 2;
	public static final int RESULT_NO_RESPONSE = 3;
	public static final int RESULT_UNKNOWN_REQUEST = 4;
	public static final int RESULT_ERROR = 5;
	public static final int RESULT_ERROR_BAD_REQUEST = 1;
	public static final int RESULT_ERROR_NETWORK = 2;
	public static final int RESULT_ERROR_INTERNAL = 3;
	public static final String RESPONSE_KEY_ERROR_CODE = "android.response.errorcode";
	public static final String RESPONSE_KEY_MESSAGE = "android.response.msg";
	public static final String RESPONSE_KEY_RESPONSE_TIMESTAMP = "android.response.timestamp";
	public static final String META_DATA_APP_RESTRICTIONS = "android.content.APP_RESTRICTIONS";

	/**
	 * Returns any available set of application-specific restrictions applicable
	 * to this application. As AOSP without a device policy controller that set any
	 * (ATL has no managed configurations), the bundle is empty.
	 */
	public Bundle getApplicationRestrictions() {
		return new Bundle();
	}

	public boolean hasRestrictionsProvider() {
		return false;
	}

	public List<Bundle> getApplicationRestrictionsPerAdmin() {
		return Collections.emptyList();
	}

	/* nobody here answers such requests, as AOSP without a restrictions provider */
	public void requestPermission(String requestType, String requestId, PersistableBundle request) {
		if (requestType == null)
			throw new NullPointerException("requestType cannot be null");
		if (requestId == null)
			throw new NullPointerException("requestId cannot be null");
		if (request == null)
			throw new NullPointerException("request cannot be null");
	}

	public Intent createLocalApprovalIntent() {
		return null;
	}

	public void notifyPermissionResponse(String packageName, PersistableBundle response) {
	}

	/**
	 * Parse and return the list of restrictions defined in the manifest for the specified
	 * package, if any.
	 *
	 * @param packageName The application for which to fetch the restrictions list.
	 * @return The list of RestrictionEntry objects created from the XML file specified
	 * in the manifest, or null if none was specified.
	 */
	public List<RestrictionEntry> getManifestRestrictions(String packageName) {
		ApplicationInfo appInfo = null;
		try {
			appInfo = mContext.getPackageManager().getApplicationInfo(packageName,
					PackageManager.GET_META_DATA);
		} catch (NameNotFoundException pnfe) {
			throw new IllegalArgumentException("No such package " + packageName);
		}
		if (appInfo == null || !appInfo.metaData.containsKey(META_DATA_APP_RESTRICTIONS)) {
			return null;
		}

		XmlResourceParser xml;
		try { // loadXmlMetaData() declares Exception here, and returns null in AOSP when the file is missing
			xml = appInfo.loadXmlMetaData(mContext.getPackageManager(), META_DATA_APP_RESTRICTIONS);
		} catch (Exception e) {
			Log.w(TAG, "Reading restriction metadata for " + packageName, e);
			return null;
		}
		return loadManifestRestrictions(packageName, xml);
	}

	private List<RestrictionEntry> loadManifestRestrictions(String packageName,
			XmlResourceParser xml) {
		Context appContext = mContext.createPackageContext(packageName, 0 /* flags */);
		ArrayList<RestrictionEntry> restrictions = new ArrayList<>();
		RestrictionEntry restriction;

		try {
			int tagType = xml.next();
			while (tagType != XmlPullParser.END_DOCUMENT) {
				if (tagType == XmlPullParser.START_TAG) {
					restriction = loadRestrictionElement(appContext, xml);
					if (restriction != null) {
						restrictions.add(restriction);
					}
				}
				tagType = xml.next();
			}
		} catch (XmlPullParserException e) {
			Log.w(TAG, "Reading restriction metadata for " + packageName, e);
			return null;
		} catch (IOException e) {
			Log.w(TAG, "Reading restriction metadata for " + packageName, e);
			return null;
		}

		return restrictions;
	}

	private RestrictionEntry loadRestrictionElement(Context appContext, XmlResourceParser xml)
			throws IOException, XmlPullParserException {
		if (xml.getName().equals(TAG_RESTRICTION)) {
			AttributeSet attrSet = Xml.asAttributeSet(xml);
			if (attrSet != null) {
				TypedArray a = appContext.obtainStyledAttributes(attrSet,
						com.android.internal.R.styleable.RestrictionEntry);
				return loadRestriction(appContext, a, xml);
			}
		}
		return null;
	}

	private RestrictionEntry loadRestriction(Context appContext, TypedArray a, XmlResourceParser xml)
			throws IOException, XmlPullParserException {
		String key = a.getString(R.styleable.RestrictionEntry_key);
		int restrictionType = a.getInt(
				R.styleable.RestrictionEntry_restrictionType, -1);
		String title = a.getString(R.styleable.RestrictionEntry_title);
		String description = a.getString(R.styleable.RestrictionEntry_description);
		int entries = a.getResourceId(R.styleable.RestrictionEntry_entries, 0);
		int entryValues = a.getResourceId(R.styleable.RestrictionEntry_entryValues, 0);

		if (restrictionType == -1) {
			Log.w(TAG, "restrictionType cannot be omitted");
			return null;
		}

		if (key == null) {
			Log.w(TAG, "key cannot be omitted");
			return null;
		}

		RestrictionEntry restriction = new RestrictionEntry(restrictionType, key);
		restriction.setTitle(title);
		restriction.setDescription(description);
		if (entries != 0) {
			restriction.setChoiceEntries(appContext, entries);
		}
		if (entryValues != 0) {
			restriction.setChoiceValues(appContext, entryValues);
		}
		// Extract the default value based on the type
		switch (restrictionType) {
			case RestrictionEntry.TYPE_NULL: // hidden
			case RestrictionEntry.TYPE_STRING:
			case RestrictionEntry.TYPE_CHOICE:
				restriction.setSelectedString(
						a.getString(R.styleable.RestrictionEntry_defaultValue));
				break;
			case RestrictionEntry.TYPE_INTEGER:
				restriction.setIntValue(
						a.getInt(R.styleable.RestrictionEntry_defaultValue, 0));
				break;
			case RestrictionEntry.TYPE_MULTI_SELECT:
				int resId = a.getResourceId(R.styleable.RestrictionEntry_defaultValue, 0);
				if (resId != 0) {
					restriction.setAllSelectedStrings(
							appContext.getResources().getStringArray(resId));
				}
				break;
			case RestrictionEntry.TYPE_BOOLEAN:
				restriction.setSelectedState(
						a.getBoolean(R.styleable.RestrictionEntry_defaultValue, false));
				break;
			case RestrictionEntry.TYPE_BUNDLE:
			case RestrictionEntry.TYPE_BUNDLE_ARRAY:
				final int outerDepth = xml.getDepth();
				List<RestrictionEntry> restrictionEntries = new ArrayList<>();
				while (XmlUtils.nextElementWithin(xml, outerDepth)) {
					RestrictionEntry childEntry = loadRestrictionElement(appContext, xml);
					if (childEntry == null) {
						Log.w(TAG, "Child entry cannot be loaded for bundle restriction " + key);
					} else {
						restrictionEntries.add(childEntry);
						if (restrictionType == RestrictionEntry.TYPE_BUNDLE_ARRAY
								&& childEntry.getType() != RestrictionEntry.TYPE_BUNDLE) {
							Log.w(TAG, "bundle_array " + key
									+ " can only contain entries of type bundle");
						}
					}
				}
				restriction.setRestrictions(restrictionEntries.toArray(new RestrictionEntry[
						restrictionEntries.size()]));
				break;
			default:
				Log.w(TAG, "Unknown restriction type " + restrictionType);
		}
		return restriction;
	}

	/**
	 * Converts a list of restrictions to the corresponding bundle, using the following mapping:
	 * <table>
	 *     <tr><th>RestrictionEntry</th><th>Bundle</th></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_BOOLEAN}</td><td>{@link Bundle#putBoolean}</td></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_CHOICE},
	 *     {@link RestrictionEntry#TYPE_MULTI_SELECT}</td>
	 *     <td>{@link Bundle#putStringArray}</td></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_INTEGER}</td><td>{@link Bundle#putInt}</td></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_STRING}</td><td>{@link Bundle#putString}</td></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_BUNDLE}</td><td>{@link Bundle#putBundle}</td></tr>
	 *     <tr><td>{@link RestrictionEntry#TYPE_BUNDLE_ARRAY}</td>
	 *     <td>{@link Bundle#putParcelableArray}</td></tr>
	 * </table>
	 * @param entries list of restrictions
	 */
	public static Bundle convertRestrictionsToBundle(List<RestrictionEntry> entries) {
		final Bundle bundle = new Bundle();
		for (RestrictionEntry entry : entries) {
			addRestrictionToBundle(bundle, entry);
		}
		return bundle;
	}

	private static Bundle addRestrictionToBundle(Bundle bundle, RestrictionEntry entry) {
		switch (entry.getType()) {
			case RestrictionEntry.TYPE_BOOLEAN:
				bundle.putBoolean(entry.getKey(), entry.getSelectedState());
				break;
			case RestrictionEntry.TYPE_CHOICE:
			case RestrictionEntry.TYPE_CHOICE_LEVEL:
			case RestrictionEntry.TYPE_MULTI_SELECT:
				bundle.putStringArray(entry.getKey(), entry.getAllSelectedStrings());
				break;
			case RestrictionEntry.TYPE_INTEGER:
				bundle.putInt(entry.getKey(), entry.getIntValue());
				break;
			case RestrictionEntry.TYPE_STRING:
			case RestrictionEntry.TYPE_NULL:
				bundle.putString(entry.getKey(), entry.getSelectedString());
				break;
			case RestrictionEntry.TYPE_BUNDLE:
				RestrictionEntry[] restrictions = entry.getRestrictions();
				Bundle childBundle = convertRestrictionsToBundle(Arrays.asList(restrictions));
				bundle.putBundle(entry.getKey(), childBundle);
				break;
			case RestrictionEntry.TYPE_BUNDLE_ARRAY:
				RestrictionEntry[] bundleRestrictionArray = entry.getRestrictions();
				Bundle[] bundleArray = new Bundle[bundleRestrictionArray.length];
				for (int i = 0; i < bundleRestrictionArray.length; i++) {
					RestrictionEntry[] bundleRestrictions =
							bundleRestrictionArray[i].getRestrictions();
					if (bundleRestrictions == null) {
						// Non-bundle entry found in bundle array.
						Log.w(TAG, "addRestrictionToBundle: " +
								"Non-bundle entry found in bundle array");
						bundleArray[i] = new Bundle();
					} else {
						bundleArray[i] = convertRestrictionsToBundle(Arrays.asList(
								bundleRestrictions));
					}
				}
				bundle.putParcelableArray(entry.getKey(), bundleArray);
				break;
			default:
				throw new IllegalArgumentException(
						"Unsupported restrictionEntry type: " + entry.getType());
		}
		return bundle;
	}
}
