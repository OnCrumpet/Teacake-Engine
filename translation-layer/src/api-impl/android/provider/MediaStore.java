package android.provider;

import android.content.ContentResolver;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.Size;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.text.Collator;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/* the URIs and helpers of AOSP 14's MediaStore; ATLMediaContentProvider answers them */
public class MediaStore {
	public interface DownloadColumns extends MediaColumns {
		String DOWNLOAD_URI = "download_uri";
		String REFERER_URI = "referer_uri";
	}

	public interface MediaColumns extends BaseColumns {
		String ALBUM = "album";
		String ALBUM_ARTIST = "album_artist";
		String ARTIST = "artist";
		String AUTHOR = "author";
		String BITRATE = "bitrate";
		String BUCKET_DISPLAY_NAME = "bucket_display_name";
		String BUCKET_ID = "bucket_id";
		String CAPTURE_FRAMERATE = "capture_framerate";
		String CD_TRACK_NUMBER = "cd_track_number";
		String COMPILATION = "compilation";
		String COMPOSER = "composer";
		String DATA = "_data";
		String DATE_ADDED = "date_added";
		String DATE_EXPIRES = "date_expires";
		String DATE_MODIFIED = "date_modified";
		String DATE_TAKEN = "datetaken";
		String DISC_NUMBER = "disc_number";
		String DISPLAY_NAME = "_display_name";
		String DOCUMENT_ID = "document_id";
		String DURATION = "duration";
		String GENERATION_ADDED = "generation_added";
		String GENERATION_MODIFIED = "generation_modified";
		String GENRE = "genre";
		String HEIGHT = "height";
		String INFERRED_DATE = "inferred_date";
		String INSTANCE_ID = "instance_id";
		String IS_DOWNLOAD = "is_download";
		String IS_DRM = "is_drm";
		String IS_FAVORITE = "is_favorite";
		String IS_PENDING = "is_pending";
		String IS_TRASHED = "is_trashed";
		String MIME_TYPE = "mime_type";
		String NUM_TRACKS = "num_tracks";
		String OEM_METADATA = "oem_metadata";
		String ORIENTATION = "orientation";
		String ORIGINAL_DOCUMENT_ID = "original_document_id";
		String OWNER_PACKAGE_NAME = "owner_package_name";
		String RELATIVE_PATH = "relative_path";
		String RESOLUTION = "resolution";
		String SIZE = "_size";
		String TITLE = "title";
		String VOLUME_NAME = "volume_name";
		String WIDTH = "width";
		String WRITER = "writer";
		String XMP = "xmp";
		String YEAR = "year";
	}

	// constants of API 36 that native code and reflection look up by name
	public static final String ACCESS_MEDIA_OWNER_PACKAGE_NAME_PERMISSION = "com.android.providers.media.permission.ACCESS_MEDIA_OWNER_PACKAGE_NAME";
	public static final String ACCESS_OEM_METADATA_PERMISSION = "com.android.providers.media.permission.ACCESS_OEM_METADATA";
	public static final String ACTION_IMAGE_CAPTURE = "android.media.action.IMAGE_CAPTURE";
	public static final String ACTION_IMAGE_CAPTURE_SECURE = "android.media.action.IMAGE_CAPTURE_SECURE";
	public static final String ACTION_MOTION_PHOTO_CAPTURE = "android.provider.action.MOTION_PHOTO_CAPTURE";
	public static final String ACTION_MOTION_PHOTO_CAPTURE_SECURE = "android.provider.action.MOTION_PHOTO_CAPTURE_SECURE";
	public static final String ACTION_REVIEW = "android.provider.action.REVIEW";
	public static final String ACTION_REVIEW_SECURE = "android.provider.action.REVIEW_SECURE";
	public static final String ACTION_VIDEO_CAPTURE = "android.media.action.VIDEO_CAPTURE";
	public static final String EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT = "android.provider.extra.ACCEPT_ORIGINAL_MEDIA_FORMAT";
	public static final String EXTRA_BRIGHTNESS = "android.provider.extra.BRIGHTNESS";
	public static final String EXTRA_DURATION_LIMIT = "android.intent.extra.durationLimit";
	public static final String EXTRA_FINISH_ON_COMPLETION = "android.intent.extra.finishOnCompletion";
	public static final String EXTRA_FULL_SCREEN = "android.intent.extra.fullScreen";
	public static final String EXTRA_MEDIA_ALBUM = "android.intent.extra.album";
	public static final String EXTRA_MEDIA_ARTIST = "android.intent.extra.artist";
	public static final String EXTRA_MEDIA_CAPABILITIES = "android.provider.extra.MEDIA_CAPABILITIES";
	public static final String EXTRA_MEDIA_CAPABILITIES_UID = "android.provider.extra.MEDIA_CAPABILITIES_UID";
	public static final String EXTRA_MEDIA_FOCUS = "android.intent.extra.focus";
	public static final String EXTRA_MEDIA_GENRE = "android.intent.extra.genre";
	public static final String EXTRA_MEDIA_PLAYLIST = "android.intent.extra.playlist";
	public static final String EXTRA_MEDIA_RADIO_CHANNEL = "android.intent.extra.radio_channel";
	public static final String EXTRA_MEDIA_TITLE = "android.intent.extra.title";
	public static final String EXTRA_OUTPUT = "output";
	public static final String EXTRA_PICKER_PRE_SELECTION_URIS = "android.provider.extra.PICKER_PRE_SELECTION_URIS";
	public static final String EXTRA_PICK_IMAGES_ACCENT_COLOR = "android.provider.extra.PICK_IMAGES_ACCENT_COLOR";
	public static final String EXTRA_PICK_IMAGES_LAUNCH_TAB = "android.provider.extra.PICK_IMAGES_LAUNCH_TAB";
	public static final String EXTRA_SCREEN_ORIENTATION = "android.intent.extra.screenOrientation";
	public static final String EXTRA_SHOW_ACTION_ICONS = "android.intent.extra.showActionIcons";
	public static final String EXTRA_SIZE_LIMIT = "android.intent.extra.sizeLimit";
	public static final String EXTRA_VIDEO_QUALITY = "android.intent.extra.videoQuality";
	public static final String INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH";
	public static final String INTENT_ACTION_MEDIA_SEARCH = "android.intent.action.MEDIA_SEARCH";
	public static final String INTENT_ACTION_MUSIC_PLAYER = "android.intent.action.MUSIC_PLAYER";
	public static final String INTENT_ACTION_STILL_IMAGE_CAMERA = "android.media.action.STILL_IMAGE_CAMERA";
	public static final String INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE = "android.media.action.STILL_IMAGE_CAMERA_SECURE";
	public static final String INTENT_ACTION_TEXT_OPEN_FROM_SEARCH = "android.media.action.TEXT_OPEN_FROM_SEARCH";
	public static final String INTENT_ACTION_VIDEO_CAMERA = "android.media.action.VIDEO_CAMERA";
	public static final String INTENT_ACTION_VIDEO_PLAY_FROM_SEARCH = "android.media.action.VIDEO_PLAY_FROM_SEARCH";
	public static final String MEDIA_IGNORE_FILENAME = ".nomedia";
	public static final String MEDIA_SCANNER_VOLUME = "volume";
	public static final String META_DATA_REVIEW_GALLERY_PREWARM_SERVICE = "android.media.review_gallery_prewarm_service";
	public static final String META_DATA_STILL_IMAGE_CAMERA_PREWARM_SERVICE = "android.media.still_image_camera_preview_service";
	public static final int PICK_IMAGES_TAB_ALBUMS = 0;
	public static final int PICK_IMAGES_TAB_IMAGES = 1;
	public static final String QUERY_ARG_INCLUDE_RECENTLY_UNMOUNTED_VOLUMES = "android:query-arg-recently-unmounted-volumes";
	public static final String QUERY_ARG_LATEST_SELECTION_ONLY = "android:query-arg-latest-selection-only";
	public static final String QUERY_ARG_MEDIA_STANDARD_SORT_ORDER = "android:query-arg-media-standard-sort-order";
	public static final String QUERY_ARG_RELATED_URI = "android:query-arg-related-uri";


	public static final String AUTHORITY = "media";
	public static final Uri AUTHORITY_URI = Uri.parse("content://" + AUTHORITY);

	/** @hide AOSP MediaStore call() method names and extras of the permission requests */
	public static final String CREATE_WRITE_REQUEST_CALL = "create_write_request";
	/** @hide */
	public static final String CREATE_TRASH_REQUEST_CALL = "create_trash_request";
	public static final String CREATE_FAVORITE_REQUEST_CALL = "create_favorite_request";
	public static final String GET_VERSION_CALL = "get_version";
	public static final String GET_GENERATION_CALL = "get_generation";
	public static final String GET_DOCUMENT_URI_CALL = "get_document_uri";
	public static final String GET_MEDIA_URI_CALL = "get_media_uri";
	public static final String EXTRA_URI = "uri";
	public static final String EXTRA_URI_PERMISSIONS = "uriPermissions";
	public static final String CREATE_DELETE_REQUEST_CALL = "create_delete_request";
	/** @hide */
	public static final String EXTRA_CLIP_DATA = "clip_data";
	/** @hide */
	public static final String EXTRA_CONTENT_VALUES = "content_values";
	/** @hide */
	public static final String EXTRA_RESULT = "result";

	public static final String VOLUME_INTERNAL = "internal";
	public static final String VOLUME_EXTERNAL = "external";
	public static final String VOLUME_EXTERNAL_PRIMARY = "external_primary";

	public static final String PARAM_INCLUDE_PENDING = "includePending";
	public static final String PARAM_LIMIT = "limit";
	public static final String PARAM_REQUIRE_ORIGINAL = "requireOriginal";

	public static final String QUERY_ARG_MATCH_PENDING = "android:query-arg-match-pending";
	public static final String QUERY_ARG_MATCH_TRASHED = "android:query-arg-match-trashed";
	public static final String QUERY_ARG_MATCH_FAVORITE = "android:query-arg-match-favorite";
	public static final int MATCH_DEFAULT = 0;
	public static final int MATCH_INCLUDE = 1;
	public static final int MATCH_EXCLUDE = 2;
	public static final int MATCH_ONLY = 3;

	public static final String UNKNOWN_STRING = "<unknown>";

	/* AOSP MediaStore.getVolumeName(File): only /storage/<volume> is a volume of its own, every other path is
	 * internal; "emulated" is the primary external volume */
	private static final java.util.regex.Pattern PATTERN_VOLUME_NAME = java.util.regex.Pattern.compile("(?i)^/storage/([^/]+)");

	public static String getVolumeName(java.io.File path) {
		final java.util.regex.Matcher matcher = PATTERN_VOLUME_NAME.matcher(path.getAbsolutePath());
		if (matcher.find()) {
			final String volumeName = matcher.group(1);
			if (volumeName.equals("emulated"))
				return VOLUME_EXTERNAL_PRIMARY;
			return volumeName.toLowerCase(java.util.Locale.ROOT);
		}
		return VOLUME_INTERNAL;
	}

	/* AOSP MediaStore.setIncludePending() (deprecated, API 29): the query parameter getIncludePending() reads */
	@Deprecated
	public static Uri setIncludePending(Uri uri) {
		return setIncludePending(uri.buildUpon()).build();
	}

	/** @hide */
	@Deprecated
	public static Uri.Builder setIncludePending(Uri.Builder uriBuilder) {
		return uriBuilder.appendQueryParameter(PARAM_INCLUDE_PENDING, "1");
	}

	public static boolean getIncludePending(Uri uri) {
		return uri.getBooleanQueryParameter(PARAM_INCLUDE_PENDING, false);
	}

	/* AOSP MediaStore.setRequireOriginal()/getRequireOriginal(): ask for the file without location redaction;
	 * ATLMediaContentProvider never redacts, so every file is the original */
	public static Uri setRequireOriginal(Uri uri) {
		return uri.buildUpon().appendQueryParameter(PARAM_REQUIRE_ORIGINAL, "1").build();
	}

	public static boolean getRequireOriginal(Uri uri) {
		return uri.getBooleanQueryParameter(PARAM_REQUIRE_ORIGINAL, false);
	}

	public static String getVolumeName(Uri uri) {
		final List<String> segments = uri.getPathSegments();
		if (AUTHORITY.equals(uri.getAuthority()) && segments != null && segments.size() > 0) {
			return segments.get(0);
		}
		throw new IllegalArgumentException("Missing volume name: " + uri);
	}

	/* On a phone the settings have a switch for this, and some galleries show nothing before it is on (MJ Gallery).
	 * There is none here: what an app can change is settled when it is given the files, and it still has to ask before
	 * it deletes one (ATLMediaContentProvider.createRequest()). */
	public static boolean canManageMedia(Context context) {
		try {
			String[] requested = context.getPackageManager().getPackageInfo(context.getPackageName(), android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
			return requested != null && java.util.Arrays.asList(requested).contains("android.permission.MANAGE_MEDIA");
		} catch (android.content.pm.PackageManager.NameNotFoundException e) {
			return false;
		}
	}

	/* ATL has one external volume, the user's folders (ATLMediaContentProvider) */
	public static Set<String> getExternalVolumeNames(Context context) {
		return Collections.singleton(VOLUME_EXTERNAL_PRIMARY);
	}

	/** @hide */
	public static class ThumbnailConstants {
		public static final int MINI_KIND = 1;
		public static final int FULL_SCREEN_KIND = 2;
		public static final int MICRO_KIND = 3;

		public static final Size MINI_SIZE = new Size(512, 384);
		public static final Size FULL_SCREEN_SIZE = new Size(1024, 786);
		public static final Size MICRO_SIZE = new Size(96, 96);

		public static Size getKindSize(int kind) {
			if (kind == ThumbnailConstants.MICRO_KIND) {
				return ThumbnailConstants.MICRO_SIZE;
			} else if (kind == ThumbnailConstants.FULL_SCREEN_KIND) {
				return ThumbnailConstants.FULL_SCREEN_SIZE;
			} else if (kind == ThumbnailConstants.MINI_KIND) {
				return ThumbnailConstants.MINI_SIZE;
			} else {
				throw new IllegalArgumentException("Unsupported kind: " + kind);
			}
		}
	}

	/* AOSP MediaStore.InternalThumbnails (packages/providers/MediaProvider) */
	private static class InternalThumbnails {
		private static final java.util.HashMap<Uri, CancellationSignal> sPending = new java.util.HashMap<>();

		static Bitmap getThumbnail(ContentResolver cr, Uri uri, int kind, BitmapFactory.Options opts) {
			final android.util.Size size = ThumbnailConstants.getKindSize(kind);

			CancellationSignal signal = null;
			synchronized (sPending) {
				signal = sPending.get(uri);
				if (signal == null) {
					signal = new CancellationSignal();
					sPending.put(uri, signal);
				}
			}

			try {
				return cr.loadThumbnail(uri, size, signal);
			} catch (IOException e) {
				android.util.Log.w("MediaStore", "Failed to obtain thumbnail for " + uri, e);
				return null;
			} finally {
				synchronized (sPending) {
					sPending.remove(uri);
				}
			}
		}
	}

	public static class Images {
		public interface ImageColumns extends MediaColumns {
			String DESCRIPTION = "description";
			String EXPOSURE_TIME = "exposure_time";
			String F_NUMBER = "f_number";
			String ISO = "iso";
			String IS_PRIVATE = "isprivate";
			String LATITUDE = "latitude";
			String LONGITUDE = "longitude";
			String MINI_THUMB_MAGIC = "mini_thumb_magic";
			String PICASA_ID = "picasa_id";
			String SCENE_CAPTURE_TYPE = "scene_capture_type";
		}


		public static class Media implements Images.ImageColumns {

			public static final Bitmap getBitmap(ContentResolver cr, Uri url) throws FileNotFoundException, IOException {
				InputStream input = cr.openInputStream(url);
				Bitmap bitmap = BitmapFactory.decodeStream(input);
				input.close();
				return bitmap;
			}

			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("images").appendPath("media").build();
			}

			public static Uri getContentUri(String volumeName, long id) {
				return ContentUris.withAppendedId(getContentUri(volumeName), id);
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/image";

			/* AOSP Images.Media.DEFAULT_SORT_ORDER = ImageColumns.BUCKET_DISPLAY_NAME */
			public static final String DEFAULT_SORT_ORDER = "bucket_display_name";

			public static final Cursor query(ContentResolver cr, Uri uri, String[] projection) {
				return cr.query(uri, projection, null, null, DEFAULT_SORT_ORDER);
			}

			public static final Cursor query(ContentResolver cr, Uri uri, String[] projection, String where, String orderBy) {
				return cr.query(uri, projection, where, null, orderBy == null ? DEFAULT_SORT_ORDER : orderBy);
			}

			public static final Cursor query(ContentResolver cr, Uri uri, String[] projection, String selection,
			                                 String[] selectionArgs, String orderBy) {
				return cr.query(uri, projection, selection, selectionArgs, orderBy == null ? DEFAULT_SORT_ORDER : orderBy);
			}

			/* AOSP Images.Media.insertImage(ContentResolver, String, String, String) */
			public static final String insertImage(ContentResolver cr, String imagePath, String name, String description)
			    throws FileNotFoundException {
				final Bitmap source;
				try {
					source = android.graphics.ImageDecoder.decodeBitmap(
					    android.graphics.ImageDecoder.createSource(new java.io.File(imagePath)));
				} catch (IOException e) {
					throw new FileNotFoundException(e.getMessage());
				}
				return insertImage(cr, source, name, description);
			}

			/* AOSP Images.Media.insertImage(ContentResolver, Bitmap, String, String): a pending row, the JPEG, then
			 * publish (MediaColumns.IS_PENDING is "is_pending" and so on) */
			public static final String insertImage(ContentResolver cr, Bitmap source, String title, String description) {
				if (android.text.TextUtils.isEmpty(title))
					title = "Image";
				final long now = System.currentTimeMillis();
				final ContentValues values = new ContentValues();
				values.put("_display_name", title);
				values.put("mime_type", "image/jpeg");
				values.put("date_added", now / 1000);
				values.put("date_modified", now / 1000);
				values.put("is_pending", 1);

				final Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
				try {
					try (java.io.OutputStream out = cr.openOutputStream(uri)) {
						source.compress(Bitmap.CompressFormat.JPEG, 90, out);
					}
					// everything went well above, publish it
					values.clear();
					values.put("is_pending", 0);
					cr.update(uri, values, null, null);
					return uri.toString();
				} catch (Exception e) {
					android.util.Log.w("MediaStore", "Failed to insert image", e);
					cr.delete(uri, null, null);
					return null;
				}
			}
		}

		public static class Thumbnails implements BaseColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DATA = "_data";
			public static final String HEIGHT = "height";
			public static final String IMAGE_ID = "image_id";
			public static final String KIND = "kind";
			public static final String THUMB_DATA = "thumb_data";
			public static final String WIDTH = "width";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("images").appendPath("thumbnails").build();
			}

			/* AOSP InternalThumbnails.cancelThumbnail(): cancels a pending request; ATL has no getThumbnail(), so
			 * none is ever pending */
			@Deprecated
			public static void cancelThumbnailRequest(android.content.ContentResolver cr, long origId) {
			}

			@Deprecated
			public static void cancelThumbnailRequest(android.content.ContentResolver cr, long origId, long groupId) {
				cancelThumbnailRequest(cr, origId);
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");

			public static final int MINI_KIND = ThumbnailConstants.MINI_KIND;
			public static final int FULL_SCREEN_KIND = ThumbnailConstants.FULL_SCREEN_KIND;
			public static final int MICRO_KIND = ThumbnailConstants.MICRO_KIND;

			public static Cursor queryMiniThumbnail(ContentResolver contentResolver, long id, int kind, String[] projection) {
				return null;
			}

			/* AOSP Images.Thumbnails.DEFAULT_SORT_ORDER, query(), queryMiniThumbnails() */
			public static final String DEFAULT_SORT_ORDER = "image_id ASC";

			public static final Cursor query(ContentResolver cr, Uri uri, String[] projection) {
				return cr.query(uri, projection, null, null, DEFAULT_SORT_ORDER);
			}

			public static final Cursor queryMiniThumbnails(ContentResolver cr, Uri uri, int kind, String[] projection) {
				return cr.query(uri, projection, "kind = " + kind, null, DEFAULT_SORT_ORDER);
			}

			/* AOSP MediaStore.Images.Thumbnails.getThumbnail: both forms go to InternalThumbnails.getThumbnail
			 * (ContentResolver.loadThumbnail at the kind's size; null when that fails) */
			public static Bitmap getThumbnail(ContentResolver cr, long origId, int kind, BitmapFactory.Options options) {
				final Uri uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, origId);
				return InternalThumbnails.getThumbnail(cr, uri, kind, options);
			}

			public static Bitmap getThumbnail(ContentResolver cr, long origId, long groupId, int kind, BitmapFactory.Options options) {
				return getThumbnail(cr, origId, kind, options);
			}
		}
	}

	public static class Video {
		public interface VideoColumns extends MediaColumns {
			String BOOKMARK = "bookmark";
			String CATEGORY = "category";
			String COLOR_RANGE = "color_range";
			String COLOR_STANDARD = "color_standard";
			String COLOR_TRANSFER = "color_transfer";
			String DESCRIPTION = "description";
			String IS_PRIVATE = "isprivate";
			String LANGUAGE = "language";
			String LATITUDE = "latitude";
			String LONGITUDE = "longitude";
			String MINI_THUMB_MAGIC = "mini_thumb_magic";
			String TAGS = "tags";
		}


		/* AOSP Video.DEFAULT_SORT_ORDER = MediaColumns.DISPLAY_NAME, Video.query() */
		public static final String DEFAULT_SORT_ORDER = "_display_name";

		public static final Cursor query(ContentResolver cr, Uri uri, String[] projection) {
			return cr.query(uri, projection, null, null, DEFAULT_SORT_ORDER);
		}

		public static class Media implements Video.VideoColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DEFAULT_SORT_ORDER = "title";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("video").appendPath("media").build();
			}

			public static Uri getContentUri(String volumeName, long id) {
				return ContentUris.withAppendedId(getContentUri(volumeName), id);
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/video";
		}

		public static class Thumbnails implements BaseColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DATA = "_data";
			public static final String DEFAULT_SORT_ORDER = "video_id ASC";
			public static final String HEIGHT = "height";
			public static final String KIND = "kind";
			public static final String VIDEO_ID = "video_id";
			public static final String WIDTH = "width";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("video").appendPath("thumbnails").build();
			}

			/* AOSP InternalThumbnails.cancelThumbnail(): cancels a pending request; ATL has no getThumbnail(), so
			 * none is ever pending */
			@Deprecated
			public static void cancelThumbnailRequest(android.content.ContentResolver cr, long origId) {
			}

			@Deprecated
			public static void cancelThumbnailRequest(android.content.ContentResolver cr, long origId, long groupId) {
				cancelThumbnailRequest(cr, origId);
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");

			public static final int MINI_KIND = ThumbnailConstants.MINI_KIND;
			public static final int FULL_SCREEN_KIND = ThumbnailConstants.FULL_SCREEN_KIND;
			public static final int MICRO_KIND = ThumbnailConstants.MICRO_KIND;

			/* AOSP MediaStore.Video.Thumbnails.getThumbnail: both forms go to InternalThumbnails.getThumbnail */
			@Deprecated
			public static Bitmap getThumbnail(ContentResolver cr, long origId, int kind, BitmapFactory.Options options) {
				Uri uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, origId);
				return InternalThumbnails.getThumbnail(cr, uri, kind, options);
			}

			@Deprecated
			public static Bitmap getThumbnail(ContentResolver cr, long origId, long groupId, int kind, BitmapFactory.Options options) {
				return getThumbnail(cr, origId, kind, options);
			}
		}
	}

	public static class Audio {
		private static final Pattern PATTERN_TRIM_BEFORE = Pattern.compile("(?i)(^(the|an|a) |,\\s*(the|an|a)$|[^\\w\\s]|^\\s+|\\s+$)");
		private static final Pattern PATTERN_TRIM_AFTER = Pattern.compile("(^(00)+|(00)+$)");

		public static String keyFor(String name) {
			if (TextUtils.isEmpty(name))
				return "";
			if (UNKNOWN_STRING.equals(name))
				return "01";
			final boolean sortFirst = name.startsWith("\001");
			name = PATTERN_TRIM_BEFORE.matcher(name).replaceAll("");
			if (TextUtils.isEmpty(name))
				return "";
			final Collator c = Collator.getInstance(Locale.ROOT);
			c.setStrength(Collator.PRIMARY);
			final StringBuilder sb = new StringBuilder();
			for (byte b : c.getCollationKey(name).toByteArray())
				sb.append(String.format("%02x", b));
			name = PATTERN_TRIM_AFTER.matcher(sb.toString()).replaceAll("");
			if (sortFirst)
				name = "01" + name;
			return name;
		}

		public interface AudioColumns extends MediaColumns {
			String ALBUM_ID = "album_id";
			String ALBUM_KEY = "album_key";
			String ARTIST_ID = "artist_id";
			String ARTIST_KEY = "artist_key";
			String BITS_PER_SAMPLE = "bits_per_sample";
			String BOOKMARK = "bookmark";
			String GENRE = "genre";
			String GENRE_ID = "genre_id";
			String GENRE_KEY = "genre_key";
			String IS_ALARM = "is_alarm";
			String IS_AUDIOBOOK = "is_audiobook";
			String IS_MUSIC = "is_music";
			String IS_NOTIFICATION = "is_notification";
			String IS_PODCAST = "is_podcast";
			String IS_RECORDING = "is_recording";
			String IS_RINGTONE = "is_ringtone";
			String SAMPLERATE = "samplerate";
			String TITLE_KEY = "title_key";
			String TITLE_RESOURCE_URI = "title_resource_uri";
			String TRACK = "track";
			String YEAR = "year";
		}

		public interface AlbumColumns {
			String ALBUM = "album";
			String ALBUM_ART = "album_art";
			String ALBUM_ID = "album_id";
			String ALBUM_KEY = "album_key";
			String ARTIST = "artist";
			String ARTIST_ID = "artist_id";
			String ARTIST_KEY = "artist_key";
			String FIRST_YEAR = "minyear";
			String LAST_YEAR = "maxyear";
			String NUMBER_OF_SONGS = "numsongs";
			String NUMBER_OF_SONGS_FOR_ARTIST = "numsongs_by_artist";
		}

		public interface GenresColumns {
			String NAME = "name";
		}

		public interface PlaylistsColumns extends MediaColumns {
			String DATA = "_data";
			String DATE_ADDED = "date_added";
			String DATE_MODIFIED = "date_modified";
			String NAME = "name";
		}

		public interface ArtistColumns {
			String ARTIST = "artist";
			String ARTIST_KEY = "artist_key";
			String NUMBER_OF_ALBUMS = "number_of_albums";
			String NUMBER_OF_TRACKS = "number_of_tracks";
		}


		public static class Media implements Audio.AudioColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DEFAULT_SORT_ORDER = "title_key";
			public static final String EXTRA_MAX_BYTES = "android.provider.MediaStore.extra.MAX_BYTES";
			public static final String RECORD_SOUND_ACTION = "android.provider.MediaStore.RECORD_SOUND";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("audio").appendPath("media").build();
			}

			/* AOSP Audio.Media.getContentUriForPath(): the volume of the path (see getVolumeName(File)) */
			public static Uri getContentUriForPath(String path) {
				return getContentUri(getVolumeName(new java.io.File(path)));
			}

			public static Uri getContentUri(String volumeName, long id) {
				return ContentUris.withAppendedId(getContentUri(volumeName), id);
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/audio";
			public static final String ENTRY_CONTENT_TYPE = "vnd.android.cursor.item/audio";
		}

		public static class Artists implements BaseColumns, Audio.ArtistColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DEFAULT_SORT_ORDER = "artist_key";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("audio").appendPath("artists").build();
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/artists";
			public static final String ENTRY_CONTENT_TYPE = "vnd.android.cursor.item/artist";

			/* AOSP MediaStore.Audio.Artists.Albums */
			public static final class Albums implements BaseColumns, Audio.AlbumColumns {
				public static final Uri getContentUri(String volumeName, long artistId) {
					return ContentUris.withAppendedId(Artists.getContentUri(volumeName), artistId).buildUpon().appendPath("albums").build();
				}
			}
		}

		public static class Albums implements BaseColumns, Audio.AlbumColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String DEFAULT_SORT_ORDER = "album_key";


			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("audio").appendPath("albums").build();
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/albums";
			public static final String ENTRY_CONTENT_TYPE = "vnd.android.cursor.item/album";
		}

		public static class Genres implements BaseColumns, Audio.GenresColumns {

			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("audio").appendPath("genres").build();
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/genre";
			public static final String ENTRY_CONTENT_TYPE = "vnd.android.cursor.item/genre";
			public static final String DEFAULT_SORT_ORDER = "name";

			public static Uri getContentUriForAudioId(String volumeName, int audioId) {
				return ContentUris.withAppendedId(Audio.Media.getContentUri(volumeName), audioId).buildUpon().appendPath("genres").build();
			}

			/* AOSP MediaStore.Audio.Genres.Members */
			public static final class Members implements Audio.AudioColumns {
				public static final Uri getContentUri(String volumeName, long genreId) {
					return ContentUris.withAppendedId(Genres.getContentUri(volumeName), genreId).buildUpon().appendPath("members").build();
				}

				public static final String CONTENT_DIRECTORY = "members";
				public static final String DEFAULT_SORT_ORDER = "title_key";
				public static final String AUDIO_ID = "audio_id";
				public static final String GENRE_ID = "genre_id";
			}
		}

		public static class Playlists implements BaseColumns, Audio.PlaylistsColumns {

			public static Uri getContentUri(String volumeName) {
				return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("audio").appendPath("playlists").build();
			}

			public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
			public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/playlist";
			public static final String ENTRY_CONTENT_TYPE = "vnd.android.cursor.item/playlist";
			public static final String DEFAULT_SORT_ORDER = "name";

			/* AOSP MediaStore.Audio.Playlists.Members */
			public static final class Members implements Audio.AudioColumns {
				public static final Uri getContentUri(String volumeName, long playlistId) {
					return ContentUris.withAppendedId(Playlists.getContentUri(volumeName), playlistId).buildUpon().appendPath("members").build();
				}

				public static final boolean moveItem(ContentResolver res, long playlistId, int from, int to) {
					Uri uri = Playlists.Members.getContentUri("external", playlistId).buildUpon().appendEncodedPath(String.valueOf(from))
					              .appendQueryParameter("move", "true").build();
					ContentValues values = new ContentValues();
					values.put(Playlists.Members.PLAY_ORDER, to);
					return res.update(uri, values, null, null) != 0;
				}

				public static final String _ID = "_id";
				public static final String CONTENT_DIRECTORY = "members";
				public static final String AUDIO_ID = "audio_id";
				public static final String PLAYLIST_ID = "playlist_id";
				public static final String PLAY_ORDER = "play_order";
				public static final String DEFAULT_SORT_ORDER = PLAY_ORDER;
			}
		}
	}

	public static class Downloads implements DownloadColumns {

		public static Uri getContentUri(String volumeName) {
			return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("downloads").build();
		}

		public static Uri getContentUri(String volumeName, long id) {
			return ContentUris.withAppendedId(getContentUri(volumeName), id);
		}

		public static final Uri EXTERNAL_CONTENT_URI = getContentUri("external");
		public static final Uri INTERNAL_CONTENT_URI = getContentUri("internal");
		public static final String CONTENT_TYPE = "vnd.android.cursor.dir/download";
	}

	public static class Files {

		public static Uri getContentUri(String volumeName) {
			return AUTHORITY_URI.buildUpon().appendPath(volumeName).appendPath("file").build();
		}

		public static Uri getContentUri(String volumeName, long rowId) {
			return ContentUris.withAppendedId(getContentUri(volumeName), rowId);
		}

		public static class FileColumns implements MediaColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String MEDIA_TYPE = "media_type";
			public static final String MIME_TYPE = "mime_type";
			public static final String PARENT = "parent";

			public static final int MEDIA_TYPE_NONE = 0;
			public static final int MEDIA_TYPE_IMAGE = 1;
			public static final int MEDIA_TYPE_AUDIO = 2;
			public static final int MEDIA_TYPE_VIDEO = 3;
			public static final int MEDIA_TYPE_PLAYLIST = 4;
			public static final int MEDIA_TYPE_SUBTITLE = 5;
			public static final int MEDIA_TYPE_DOCUMENT = 6;
		}
	}

	private static final int PICK_IMAGES_MAX_LIMIT = 100;

	/**
	 * Activity Action: Allow the user to select images or videos provided by
	 * system and return it. This is different than {@link Intent#ACTION_PICK}
	 * and {@link Intent#ACTION_GET_CONTENT} in that
	 * <ul>
	 * <li> the data for this action is provided by the system
	 * <li> this action is only used for picking images and videos
	 * <li> caller gets read access to user picked items even without storage
	 * permissions
	 * </ul>
	 * <p>
	 * Callers can optionally specify MIME type (such as {@code image/*} or
	 * {@code video/*}), resulting in a range of content selection that the
	 * caller is interested in. The optional MIME type can be requested with
	 * {@link Intent#setType(String)}.
	 * <p>
	 * If the caller needs multiple returned items (or caller wants to allow
	 * multiple selection), then it can specify
	 * {@link MediaStore#EXTRA_PICK_IMAGES_MAX} to indicate this.
	 * <p>
	 * When the caller requests multiple selection, the value of
	 * {@link MediaStore#EXTRA_PICK_IMAGES_MAX} must be a positive integer
	 * greater than 1 and less than or equal to
	 * {@link MediaStore#getPickImagesMaxLimit}, otherwise
	 * {@link Activity#RESULT_CANCELED} is returned.
	 * <p>
	 * Output: MediaStore content URI(s) of the item(s) that was picked.
	 */
	public static final String ACTION_PICK_IMAGES = "android.provider.action.PICK_IMAGES";

	/**
	 * Activity Action: Launch settings controlling images or videos selection with
	 * {@link #ACTION_PICK_IMAGES}.
	 */
	public static final String ACTION_PICK_IMAGES_SETTINGS =
	    "android.provider.action.PICK_IMAGES_SETTINGS";

	/**
	 * The name of an optional intent-extra used to allow multiple selection of
	 * items and constrain maximum number of items that can be returned by
	 * {@link MediaStore#ACTION_PICK_IMAGES}, action may still return nothing
	 * (0 items) if the user chooses to cancel.
	 * <p>
	 * The value of this intent-extra should be a positive integer greater
	 * than 1 and less than or equal to
	 * {@link MediaStore#getPickImagesMaxLimit}, otherwise
	 * {@link Activity#RESULT_CANCELED} is returned.
	 */
	public final static String EXTRA_PICK_IMAGES_MAX = "android.provider.extra.PICK_IMAGES_MAX";

	/* AOSP 16: the picked items in the order the user selected them (ACTION_PICK_IMAGES) */
	public static final String EXTRA_PICK_IMAGES_IN_ORDER = "android.provider.extra.PICK_IMAGES_IN_ORDER";

	/**
	 * The maximum limit for the number of items that can be selected using
	 * {@link MediaStore#ACTION_PICK_IMAGES} when launched in multiple selection mode.
	 * This can be used as a constant value for {@link MediaStore#EXTRA_PICK_IMAGES_MAX}.
	 */
	public static int getPickImagesMaxLimit() {
		return PICK_IMAGES_MAX_LIMIT;
	}

	/* AOSP MediaStore.createRequest(): the ClipData of the Uris and the ContentValues go to the media provider's
	 * call() (ATLMediaContentProvider) */
	private static PendingIntent createRequest(ContentResolver resolver, String method, Collection<Uri> uris, ContentValues values) {
		Objects.requireNonNull(resolver);
		Objects.requireNonNull(uris);

		final Iterator<Uri> it = uris.iterator();
		final ClipData clipData = ClipData.newRawUri(null, it.next());
		while (it.hasNext()) {
			clipData.addItem(new ClipData.Item(it.next()));
		}

		final Bundle extras = new Bundle();
		extras.putParcelable(EXTRA_CLIP_DATA, clipData);
		extras.putParcelable(EXTRA_CONTENT_VALUES, values);
		return (PendingIntent)resolver.call(AUTHORITY, method, null, extras).getParcelable(EXTRA_RESULT);
	}

	/* AOSP MediaStore.createWriteRequest() */
	public static PendingIntent createWriteRequest(ContentResolver resolver, Collection<Uri> uris) {
		return createRequest(resolver, CREATE_WRITE_REQUEST_CALL, uris, null);
	}

	/* AOSP MediaStore.createDeleteRequest() */
	public static PendingIntent createDeleteRequest(ContentResolver resolver, Collection<Uri> uris) {
		return createRequest(resolver, CREATE_DELETE_REQUEST_CALL, uris, null);
	}

	/* AOSP MediaStore.createTrashRequest() / createFavoriteRequest(): MediaColumns.IS_TRASHED / IS_FAVORITE are
	 * "is_trashed" / "is_favorite" */
	public static PendingIntent createTrashRequest(ContentResolver resolver, Collection<Uri> uris, boolean value) {
		final ContentValues values = new ContentValues();
		values.put("is_trashed", value ? 1 : 0);
		return createRequest(resolver, CREATE_TRASH_REQUEST_CALL, uris, values);
	}

	public static PendingIntent createFavoriteRequest(ContentResolver resolver, Collection<Uri> uris, boolean value) {
		final ContentValues values = new ContentValues();
		values.put("is_favorite", value ? 1 : 0);
		return createRequest(resolver, CREATE_FAVORITE_REQUEST_CALL, uris, values);
	}

	/* AOSP MediaStore.getVersion(): the media provider is reached through call() (acquireContentProviderClient
	 * + client.call() in AOSP, which ContentResolver.call() wraps) */
	public static String getVersion(Context context) {
		return getVersion(context, VOLUME_EXTERNAL_PRIMARY);
	}

	public static String getVersion(Context context, String volumeName) {
		final Bundle in = new Bundle();
		in.putString(android.content.Intent.EXTRA_TEXT, volumeName);
		final Bundle out = context.getContentResolver().call(AUTHORITY, GET_VERSION_CALL, null, in);
		return out.getString(android.content.Intent.EXTRA_TEXT);
	}

	public static long getGeneration(Context context, String volumeName) {
		return getGeneration(context.getContentResolver(), volumeName);
	}

	public static long getGeneration(ContentResolver resolver, String volumeName) {
		final Bundle in = new Bundle();
		in.putString(android.content.Intent.EXTRA_TEXT, volumeName);
		final Bundle out = resolver.call(AUTHORITY, GET_GENERATION_CALL, null, in);
		return out.getLong(android.content.Intent.EXTRA_INDEX);
	}

	private static Uri convertUri(Context context, String method, Uri uri) {
		final ContentResolver resolver = context.getContentResolver();
		final Bundle in = new Bundle();
		in.putParcelable(EXTRA_URI, uri);
		in.putParcelableArrayList(EXTRA_URI_PERMISSIONS, new ArrayList<>(resolver.getPersistedUriPermissions()));
		return (Uri)resolver.call(AUTHORITY, method, null, in).getParcelable(EXTRA_URI);
	}

	/** @hide */
	public static final String SCAN_FILE_CALL = "scan_file";

	/** AOSP MediaStore.scanFile() @hide */
	public static Uri scanFile(ContentResolver resolver, java.io.File file) {
		return (Uri)resolver.call(AUTHORITY, SCAN_FILE_CALL, file.getAbsolutePath(), null).getParcelable(android.content.Intent.EXTRA_STREAM);
	}

	/* AOSP MediaStore.getDocumentUri() / getMediaUri() */
	public static Uri getDocumentUri(Context context, Uri mediaUri) {
		return convertUri(context, GET_DOCUMENT_URI_CALL, mediaUri);
	}

	public static Uri getMediaUri(Context context, Uri documentUri) {
		return convertUri(context, GET_MEDIA_URI_CALL, documentUri);
	}

	public static Uri getMediaScannerUri() {
		return AUTHORITY_URI.buildUpon().appendPath("none").appendPath("media_scanner").build();
	}

	private static final String LOCAL_PICKER_PROVIDER_AUTHORITY =
	    "com.android.providers.media.photopicker";

	private static void checkMediaUri(Uri uri) {
		if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
		    || !AUTHORITY.equals(uri.getAuthority())) {
			throw new IllegalArgumentException("Given Uri " + uri + " should be a media URI");
		}
	}

	private static boolean isNonCloudPickerUri(Uri uri) {
		final android.content.UriMatcher matcher = new android.content.UriMatcher(android.content.UriMatcher.NO_MATCH);
		matcher.addURI(AUTHORITY, "picker/#/*/media/*", 1);
		matcher.addURI(AUTHORITY, "picker_get_content/#/*/media/*", 2);
		return matcher.match(uri) == android.content.UriMatcher.NO_MATCH
		    || LOCAL_PICKER_PROVIDER_AUTHORITY.equals(uri.getPathSegments().get(2));
	}

	/* AOSP MediaStore.openFileDescriptor()/openAssetFileDescriptor()/openTypedAssetFileDescriptor(): a media URI
	 * is opened through the resolver; a cloud picker URI is opened by MediaProvider's OPEN_FILE_CALL/
	 * OPEN_ASSET_FILE_CALL, which asks the cloud media provider. ATL has no cloud media providers, so it goes
	 * to the resolver too after the same checks, and the media provider answers for it. */

	/**
	 * Works exactly the same as
	 * {@link ContentResolver#openFileDescriptor(Uri, String, CancellationSignal)}, but only works
	 * for {@link Uri} whose scheme is {@link ContentResolver#SCHEME_CONTENT} and its authority is
	 * {@link MediaStore#AUTHORITY}.
	 *
	 * @throws FileNotFoundException if no file exists under the URI.
	 * @throws IllegalArgumentException if The URI is not for {@link MediaStore#AUTHORITY}
	 */
	public static ParcelFileDescriptor openFileDescriptor(
	    ContentResolver resolver, Uri uri, String mode,
	    CancellationSignal cancellationSignal) throws FileNotFoundException {
		Objects.requireNonNull(resolver, "resolver");
		Objects.requireNonNull(uri, "uri");
		Objects.requireNonNull(mode, "mode");
		checkMediaUri(uri);

		if (!isNonCloudPickerUri(uri) && ParcelFileDescriptor.parseMode(mode) != ParcelFileDescriptor.MODE_READ_ONLY) {
			throw new SecurityException("PhotoPicker Uris can only be accessed to read."
			                            + " Uri: " + uri);
		}
		return resolver.openFileDescriptor(uri, mode, cancellationSignal);
	}

	/**
	 * Works exactly the same as
	 * {@link ContentResolver#openAssetFileDescriptor(Uri, String, CancellationSignal)},
	 * but only works for {@link Uri} whose scheme is {@link ContentResolver#SCHEME_CONTENT}
	 * and its authority is {@link MediaStore#AUTHORITY}.
	 *
	 * @throws FileNotFoundException if no file exists under the URI.
	 * @throws IllegalArgumentException if The URI is not for {@link MediaStore#AUTHORITY}
	 */
	public static android.content.res.AssetFileDescriptor openAssetFileDescriptor(
	    ContentResolver resolver, Uri uri, String mode,
	    CancellationSignal cancellationSignal) throws FileNotFoundException {
		Objects.requireNonNull(resolver, "resolver");
		Objects.requireNonNull(uri, "uri");
		Objects.requireNonNull(mode, "mode");
		checkMediaUri(uri);

		if (isNonCloudPickerUri(uri)) {
			// In case of non cloud picker uris, use content resolver API normally
			return resolver.openAssetFileDescriptor(uri, mode, cancellationSignal);
		}

		if (ParcelFileDescriptor.parseMode(mode) != ParcelFileDescriptor.MODE_READ_ONLY) {
			throw new SecurityException("PhotoPicker Uris can only be accessed to read."
			                            + " Uri: " + uri);
		}
		return resolver.openTypedAssetFileDescriptor(uri, "*/*", null, cancellationSignal);
	}

	/**
	 * Works exactly the same as
	 * {@link ContentResolver#openTypedAssetFileDescriptor(Uri, String, Bundle, CancellationSignal)},
	 * but only works for {@link Uri} whose scheme is {@link ContentResolver#SCHEME_CONTENT}
	 * and its authority is {@link MediaStore#AUTHORITY}.
	 *
	 * @throws FileNotFoundException if no data of the desired type exists under the URI.
	 * @throws IllegalArgumentException if The URI is not for {@link MediaStore#AUTHORITY}
	 */
	public static android.content.res.AssetFileDescriptor openTypedAssetFileDescriptor(
	    ContentResolver resolver, Uri uri, String mimeType, Bundle opts,
	    CancellationSignal cancellationSignal) throws FileNotFoundException {
		Objects.requireNonNull(resolver, "resolver");
		Objects.requireNonNull(uri, "uri");
		Objects.requireNonNull(mimeType, "mimeType");
		checkMediaUri(uri);

		return resolver.openTypedAssetFileDescriptor(uri, mimeType, opts, cancellationSignal);
	}
}
