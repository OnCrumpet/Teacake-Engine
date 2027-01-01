package android.media;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.Settings;

/* AOSP media/java/android/media/RingtoneManager.java. The list has the system's own sounds and those in the user's
 * Ringtones, Notifications and Alarms folders (ATLMediaContentProvider); getRingtone() opens the URI with a local
 * player (see Ringtone). */
public class RingtoneManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String EXTRA_RINGTONE_INCLUDE_DRM = "android.intent.extra.ringtone.INCLUDE_DRM";

	public static final int TYPE_RINGTONE = 1;
	public static final int TYPE_NOTIFICATION = 2;
	public static final int TYPE_ALARM = 4;
	public static final int TYPE_ALL = TYPE_RINGTONE | TYPE_NOTIFICATION | TYPE_ALARM;

	/* AOSP RingtoneManager: the ringtone picker action and its extras */
	public static final String ACTION_RINGTONE_PICKER = "android.intent.action.RINGTONE_PICKER";
	public static final String EXTRA_RINGTONE_SHOW_DEFAULT = "android.intent.extra.ringtone.SHOW_DEFAULT";
	public static final String EXTRA_RINGTONE_SHOW_SILENT = "android.intent.extra.ringtone.SHOW_SILENT";
	public static final String EXTRA_RINGTONE_EXISTING_URI = "android.intent.extra.ringtone.EXISTING_URI";
	public static final String EXTRA_RINGTONE_DEFAULT_URI = "android.intent.extra.ringtone.DEFAULT_URI";
	public static final String EXTRA_RINGTONE_TYPE = "android.intent.extra.ringtone.TYPE";
	public static final String EXTRA_RINGTONE_TITLE = "android.intent.extra.ringtone.TITLE";
	public static final String EXTRA_RINGTONE_AUDIO_ATTRIBUTES_FLAGS = "android.intent.extra.ringtone.AUDIO_ATTRIBUTES_FLAGS";
	public static final String EXTRA_RINGTONE_PICKED_URI = "android.intent.extra.ringtone.PICKED_URI";

	public static final int ID_COLUMN_INDEX = 0;
	public static final int TITLE_COLUMN_INDEX = 1;
	public static final int URI_COLUMN_INDEX = 2;

	/* AOSP INTERNAL_COLUMNS/MEDIA_COLUMNS */
	private static final String[] COLUMNS = {"_id", "title", "\"" + MediaStore.Audio.Media.INTERNAL_CONTENT_URI + "\"", "title_key"};

	private final Context mContext;
	private int mType = TYPE_RINGTONE;
	private Cursor mCursor;
	private boolean mStopPreviousRingtone = true;
	private Ringtone mPreviousRingtone;

	public RingtoneManager(Activity activity) {
		this((Context)activity);
	}

	public RingtoneManager(Context context) {
		mContext = context;
	}

	/* AOSP setType(): only before the ringtones are queried */
	public void setType(int type) {
		if (mCursor != null)
			throw new IllegalStateException("Setting filter columns should be done before querying for ringtones.");
		mType = type;
	}

	/* AOSP inferStreamType() */
	public int inferStreamType() {
		switch (mType) {
			case TYPE_ALARM:
				return /*AudioManager.STREAM_ALARM*/ 4;
			case TYPE_NOTIFICATION:
				return /*AudioManager.STREAM_NOTIFICATION*/ 5;
			default:
				return /*AudioManager.STREAM_RING*/ 2;
		}
	}

	public void setStopPreviousRingtone(boolean stopPreviousRingtone) {
		mStopPreviousRingtone = stopPreviousRingtone;
	}

	public boolean getStopPreviousRingtone() {
		return mStopPreviousRingtone;
	}

	public void stopPreviousRingtone() {
		if (mPreviousRingtone != null)
			mPreviousRingtone.stop();
	}

	/* AOSP getCursor(): the sounds of the internal volume and those of the media store, by title */
	public Cursor getCursor() {
		if (mCursor != null && mCursor.requery())
			return mCursor;
		java.util.List<Object[]> rows = new java.util.ArrayList<>();
		addRows(rows, MediaStore.Audio.Media.INTERNAL_CONTENT_URI);
		addRows(rows, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI);
		final java.text.Collator collator = java.text.Collator.getInstance();
		java.util.Collections.sort(rows, (x, y) -> collator.compare(String.valueOf(x[TITLE_COLUMN_INDEX]), String.valueOf(y[TITLE_COLUMN_INDEX])));
		MatrixCursor cursor = new MatrixCursor(COLUMNS);
		for (Object[] row : rows)
			cursor.addRow(row);
		return mCursor = cursor;
	}

	private void addRows(java.util.List<Object[]> rows, Uri volume) {
		StringBuilder where = new StringBuilder();
		String[] columns = {"is_ringtone", "is_notification", "is_alarm"}; // TYPE_RINGTONE, TYPE_NOTIFICATION, TYPE_ALARM
		for (int i = 0; i < columns.length; i++) {
			if ((mType & 1 << i) != 0)
				where.append(where.length() == 0 ? "(" : " or ").append(columns[i]).append("=1");
		}
		if (where.length() == 0)
			return;
		try (Cursor c = mContext.getContentResolver().query(volume, new String[] {"_id", "title", "title_key"}, where.append(")").toString(), null, null)) {
			while (c != null && c.moveToNext())
				rows.add(new Object[] {c.getLong(0), c.getString(1), volume.toString(), c.getString(2)});
		}
	}

	public Ringtone getRingtone(int position) {
		if (mStopPreviousRingtone && mPreviousRingtone != null)
			mPreviousRingtone.stop();
		mPreviousRingtone = getRingtone(mContext, getRingtoneUri(position), inferStreamType());
		return mPreviousRingtone;
	}

	/* AOSP getRingtoneUri(): null when the cursor has no such row */
	public Uri getRingtoneUri(int position) {
		if (mCursor == null || !mCursor.moveToPosition(position))
			return null;
		return Uri.parse(mCursor.getString(URI_COLUMN_INDEX) + "/" + mCursor.getLong(ID_COLUMN_INDEX));
	}

	/* AOSP getRingtonePosition(): -1 for a URI not in the list */
	public int getRingtonePosition(Uri ringtoneUri) {
		if (ringtoneUri == null)
			return -1;
		Cursor cursor = getCursor();
		cursor.moveToPosition(-1);
		while (cursor.moveToNext()) {
			if (ringtoneUri.equals(Uri.parse(cursor.getString(URI_COLUMN_INDEX) + "/" + cursor.getLong(ID_COLUMN_INDEX))))
				return cursor.getPosition();
		}
		return -1;
	}

	/* AOSP getRingtone(): a Ringtone whose local player is opened on the URI. AOSP returns null when the
	 * URI can be played neither locally nor by the remote ringtone player; ATL lacks the remote player and
	 * hands out the (silent) Ringtone instead, so callers keep the object they get on a device. */
	public static Ringtone getRingtone(Context context, Uri uri) {
		return getRingtone(context, uri, -1);
	}

	private static Ringtone getRingtone(Context context, Uri uri, int streamType) {
		Ringtone r = new Ringtone(context, true);
		if (streamType >= 0)
			r.setStreamType(streamType);
		r.setUri(uri);
		r.createLocalMediaPlayer();
		return r;
	}

	/* AOSP getDefaultUri(): the symbolic Settings.System.DEFAULT_*_URI of the type, null for another type */
	public static Uri getDefaultUri(int type) {
		if ((type & TYPE_RINGTONE) != 0)
			return Uri.parse("content://settings/system/ringtone");
		else if ((type & TYPE_NOTIFICATION) != 0)
			return Uri.parse("content://settings/system/notification_sound");
		else if ((type & TYPE_ALARM) != 0)
			return Uri.parse("content://settings/system/alarm_alert");
		return null;
	}

	/* AOSP getDefaultType(): the type of a Settings.System default URI, -1 otherwise */
	public static int getDefaultType(Uri defaultRingtoneUri) {
		if (defaultRingtoneUri == null)
			return -1;
		String s = defaultRingtoneUri.toString();
		if (s.equals("content://settings/system/ringtone"))
			return TYPE_RINGTONE;
		if (s.equals("content://settings/system/notification_sound"))
			return TYPE_NOTIFICATION;
		if (s.equals("content://settings/system/alarm_alert"))
			return TYPE_ALARM;
		return -1;
	}

	/* AOSP isDefault(): getDefaultType() != -1 */
	public static boolean isDefault(Uri ringtoneUri) {
		return getDefaultType(ringtoneUri) != -1;
	}

	/* AOSP getSettingForType() */
	private static String getSettingForType(int type) {
		if ((type & TYPE_RINGTONE) != 0)
			return "ringtone";
		else if ((type & TYPE_NOTIFICATION) != 0)
			return "notification_sound";
		else if ((type & TYPE_ALARM) != 0)
			return "alarm_alert";
		return null;
	}

	/* AOSP getActualDefaultRingtoneUri(): the Settings.System value of the type, null when unset */
	public static Uri getActualDefaultRingtoneUri(Context context, int type) {
		String setting = getSettingForType(type);
		if (setting == null)
			return null;
		String uriString = Settings.System.getString(context.getContentResolver(), setting);
		return uriString != null ? Uri.parse(uriString) : null;
	}
    /* AOSP 16 API; no backing hardware/service in ATL */
    public static void setActualDefaultRingtoneUri(android.content.Context arg0, int arg1, android.net.Uri arg2) {  }
    /* AOSP 16 API; no backing hardware/service in ATL */
    public boolean getIncludeDrm() { return false; }

	/* AOSP getValidRingtoneUri(): the first sound */
	public static Uri getValidRingtoneUri(Context context) {
		RingtoneManager rm = new RingtoneManager(context);
		rm.getCursor();
		return rm.getRingtoneUri(0);
	}

    /* AOSP 16 API; no backing hardware/service in ATL */
    public boolean hasHapticChannels(int arg0) { return false; }
    /* AOSP 16 API; no backing hardware/service in ATL */
    public static boolean hasHapticChannels(android.content.Context arg0, android.net.Uri arg1) { return false; }
    /* AOSP 16 API; no backing hardware/service in ATL */
    public static boolean hasHapticChannels(android.net.Uri arg0) { return false; }

	/* AOSP openDefaultRingtoneUri(): the sound behind one of the default URIs of Settings.System */
	public static android.content.res.AssetFileDescriptor openDefaultRingtoneUri(Context context, Uri uri) throws java.io.FileNotFoundException {
		int type = getDefaultType(uri);
		Uri actual = type != -1 ? getActualDefaultRingtoneUri(context, type) : null;
		return actual != null ? context.getContentResolver().openAssetFileDescriptor(actual, "r") : null;
	}

    /* AOSP 16 API; no backing hardware/service in ATL */
    public void setIncludeDrm(boolean arg0) {  }
}
