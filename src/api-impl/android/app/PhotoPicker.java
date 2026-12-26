package android.app;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;

/* MediaStore.ACTION_PICK_IMAGES: on Android, MediaProvider's photo picker answers it. ATL shows the GTK
 * file dialog instead (Activity.nativePickImages()); checking the request and building the result are
 * taken from the android-14 picker (packages/providers/MediaProvider, photopicker/). */
public class PhotoPicker {

	/* photopicker/util/MimeFilterUtils.getMimeTypeFilters(); null means all images and videos */
	static String[] getMimeTypeFilters(Intent intent) throws IllegalArgumentException {
		// EXTRA_MIME_TYPES has higher priority over getType() filter.
		if (intent.hasExtra(Intent.EXTRA_MIME_TYPES)) {
			final String[] extraMimeTypes = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);

			if (requiresUnsupportedFilters(extraMimeTypes)) {
				throw new IllegalArgumentException("Invalid EXTRA_MIME_TYPES value, only media "
				                                   + "mime type filters are accepted");
			}

			return extraMimeTypes;
		}

		final String mimeType = intent.getType();
		if (isMimeTypeMedia(mimeType)) {
			return new String[] {mimeType};
		}

		return null;
	}

	/* MimeFilterUtils.isMimeTypeMedia() with util/MimeUtils.isImageMimeType()/isVideoMimeType() */
	private static boolean isMimeTypeMedia(String mimeType) {
		return startsWithIgnoreCase(mimeType, "image/") || startsWithIgnoreCase(mimeType, "video/");
	}

	/* util/MimeUtils.startsWithIgnoreCase() */
	private static boolean startsWithIgnoreCase(String target, String other) {
		if (target == null || other == null)
			return false;
		if (other.length() > target.length())
			return false;
		return target.regionMatches(true, 0, other, 0, other.length());
	}

	/* MimeFilterUtils.requiresUnsupportedFilters() */
	private static boolean requiresUnsupportedFilters(String[] mimeTypeFilters) {
		// no filters imply that we should show non-media files as well
		if (mimeTypeFilters == null || mimeTypeFilters.length == 0) {
			return true;
		}

		for (String mimeTypeFilter : mimeTypeFilters) {
			if (!isMimeTypeMedia(mimeTypeFilter)) {
				return true;
			}
		}

		return false;
	}

	/* ACTION_GET_CONTENT goes to the picker (MediaProvider's PhotoPickerGetContentActivity, intent filter for
	 * image/* and video/*, which "*\/*" matches too) unless PhotoPickerActivity.rerouteGetContentRequestIfRequired()
	 * sends it on to DocumentsUI: android-16 MimeFilterUtils.requiresUnsupportedFilters(Intent) */
	static boolean handlesGetContent(Intent intent) {
		final String type = intent.getType();
		if (type == null || !(type.equals("*/*") || isMimeTypeMedia(type)))
			return false;
		// EXTRA_MIME_TYPES has higher priority over getType() filter.
		if (intent.hasExtra(Intent.EXTRA_MIME_TYPES)) {
			return !requiresUnsupportedFilters(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
		}

		// GET_CONTENT intent filter catches "images/*", "video/*" and "*/*" mimeTypes only
		// No need to check for other types like "audio/*" etc as they never reach PhotoPicker
		return !type.equals("*/*");
	}

	/* photopicker/data/Selection.parseSelectionValuesFromIntent() for ACTION_PICK_IMAGES and (android-16)
	 * ACTION_GET_CONTENT: how many items may be picked, 1 is single selection */
	static int getMaxSelectionLimit(Intent intent) throws IllegalArgumentException {
		final Bundle extras = intent.getExtras();
		final boolean isExtraPickImagesMaxSet =
		    extras != null && extras.containsKey(MediaStore.EXTRA_PICK_IMAGES_MAX);
		final boolean isExtraOrderedSelectionSet =
		    extras != null && extras.containsKey(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER);

		if (Intent.ACTION_GET_CONTENT.equals(intent.getAction())) {
			if (isExtraPickImagesMaxSet) {
				throw new IllegalArgumentException(
				    "EXTRA_PICK_IMAGES_MAX is not supported for " + "ACTION_GET_CONTENT");
			}

			if (isExtraOrderedSelectionSet) {
				throw new IllegalArgumentException(
				    "EXTRA_PICK_IMAGES_IN_ORDER is not supported for ACTION_GET_CONTENT");
			}

			return intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) ? MediaStore.getPickImagesMaxLimit() : 1;
		}

		// Check EXTRA_PICK_IMAGES_MAX value only if the flag is set.
		if (isExtraPickImagesMaxSet) {
			final int extraMax =
			    intent.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,
			                       /* defaultValue */ -1);
			// Multi selection max limit should always be greater than 1 and less than or equal
			// to PICK_IMAGES_MAX_LIMIT.
			if (extraMax <= 1 || extraMax > MediaStore.getPickImagesMaxLimit()) {
				throw new IllegalArgumentException("Invalid EXTRA_PICK_IMAGES_MAX value");
			}
			return extraMax;
		}
		return 1;
	}

	/* photopicker/data/PickerResult.getPickerResponseIntent(); like the picker, which lets the user
	 * select no more than the limit, only the first maxItems uris count */
	static Intent getPickerResponseIntent(int maxItems, String[] selectedUris) {
		final boolean canSelectMultiple = maxItems > 1;
		Intent intent = new Intent();
		final int size = Math.min(selectedUris.length, maxItems);
		if (size < 1) {
			return intent;
		}
		if (!canSelectMultiple) {
			intent.setData(Uri.parse(selectedUris[0]));
		}
		// TODO (b/169737761): use correct mime types
		String[] mimeTypes = new String[] {"image/*", "video/*"};
		final ClipData clipData = new ClipData(null /* label */, mimeTypes,
		                                       new ClipData.Item(Uri.parse(selectedUris[0])));
		for (int i = 1; i < size; i++) {
			clipData.addItem(new ClipData.Item(Uri.parse(selectedUris[i])));
		}
		intent.setClipData(clipData);
		intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
		intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);

		return intent;
	}

	/* ACTION_PICK of pictures, videos or sounds: on Android the gallery or the music app answers it with an entry of
	 * MediaStore. There is no such app here, so the same question goes to the file dialog as ACTION_GET_CONTENT. The kind
	 * is the intent's type, or else follows from MediaStore's collection in its data (MediaProvider.getType()).
	 * null: not such a pick */
	static Intent contentRequestForPick(Intent intent) {
		if (!Intent.ACTION_PICK.equals(intent.getAction()) || intent.getComponent() != null)
			return null;
		String type = intent.getType();
		Uri data = intent.getData();
		if ((type == null || type.equals("*/*")) && data != null && MediaStore.AUTHORITY.equals(data.getAuthority()) && data.getPathSegments().size() > 1) {
			String collection = data.getPathSegments().get(1);
			if (collection.equals("images") || collection.equals("video") || collection.equals("audio"))
				type = collection.equals("images") ? "image/*" : collection + "/*";
		} else if (type != null && type.startsWith("vnd.android.cursor.dir/")) {
			String kind = type.substring("vnd.android.cursor.dir/".length());
			type = kind.equals("image") || kind.equals("video") || kind.equals("audio") ? kind + "/*" : null;
		}
		if (!isMimeTypeMedia(type) && !startsWithIgnoreCase(type, "audio/"))
			return null;
		Intent request = new Intent(Intent.ACTION_GET_CONTENT).setType(type);
		request.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
		if (intent.hasExtra(Intent.EXTRA_MIME_TYPES))
			request.putExtra(Intent.EXTRA_MIME_TYPES, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
		else if ("*/*".equals(intent.getType()) && isMimeTypeMedia(type)) // any type: what the gallery has
			request.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/*", "video/*"});
		return request;
	}

	/** @hide ATL: the component, if Activity.startActivityForResult() answers the intent with a dialog; PackageManager then
	 * names the system's own activity for it, since apps ask before they start one (Flutter's file_picker) */
	public static String answeredBy(Intent intent) {
		if (contentRequestForPick(intent) != null || MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())
		    || (Intent.ACTION_GET_CONTENT.equals(intent.getAction()) && handlesGetContent(intent)))
			return "com.android.providers.media.module/com.android.providers.media.photopicker.PhotoPickerActivity";
		if (CameraCapture.handles(intent) && android.hardware.Camera.getNumberOfCameras() > 0)
			return "com.android.camera2/com.android.camera.CaptureActivity";
		if (DesktopImport.isEvent(intent))
			return "com.android.calendar/com.android.calendar.event.EditEventActivity";
		if (DesktopImport.isContact(intent))
			return "com.android.contacts/com.android.contacts.activities.ContactEditorActivity";
		if (DocumentsPicker.ACTIONS.contains(intent.getAction()))
			return "com.android.documentsui/com.android.documentsui.picker.PickActivity";
		return null;
	}

	/** @hide ATL: apps that list the activities for an intent name the chosen one in it; ATL answers by the action, so a
	 * component of PackageManager.systemActivity() is taken out again */
	static Intent withoutSystemComponent(Intent intent) {
		if (intent.getComponent() == null || !SYSTEM_PACKAGES.contains(intent.getComponent().getPackageName()))
			return intent;
		return new Intent(intent).setComponent(null).setPackage(null);
	}

	private static final java.util.List<String> SYSTEM_PACKAGES = java.util.Arrays.asList(
	    "com.android.providers.media.module", "com.android.documentsui", "com.android.settings", "com.android.camera2",
	    "com.android.calendar", "com.android.contacts", "atl");
}
