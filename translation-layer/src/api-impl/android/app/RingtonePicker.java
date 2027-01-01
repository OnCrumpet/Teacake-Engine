package android.app;

import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import com.android.internal.R;
import java.util.ArrayList;
import java.util.List;

/* RingtoneManager.ACTION_RINGTONE_PICKER, which AOSP's SoundPicker (RingtonePickerActivity) answers: a list of the
 * sounds of the wanted type, which plays the one that is clicked. */
class RingtonePicker implements DialogInterface.OnClickListener, DialogInterface.OnDismissListener {
	interface Listener {
		void onPicked(int resultCode, Intent data);
	}

	private final Activity activity;
	private final Listener listener;
	private final String title;
	private final List<CharSequence> titles = new ArrayList<>();
	private final List<Uri> uris = new ArrayList<>(); // null is silence
	private int checked = -1;
	private Ringtone playing;
	private Intent result;

	RingtonePicker(Activity activity, Intent intent, Listener listener) {
		this.activity = activity;
		this.listener = listener;
		int type = intent.getIntExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, -1);
		CharSequence wanted = intent.getCharSequenceExtra(RingtoneManager.EXTRA_RINGTONE_TITLE);
		title = wanted != null ? wanted.toString()
		                       : activity.getString(type == RingtoneManager.TYPE_ALARM ? R.string.ringtone_picker_title_alarm
		                                            : type == RingtoneManager.TYPE_NOTIFICATION ? R.string.ringtone_picker_title_notification
		                                                                                        : R.string.ringtone_picker_title);
		Uri existing = (Uri)intent.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI);
		if (intent.getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)) {
			Uri uri = (Uri)intent.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI);
			if (uri == null)
				uri = RingtoneManager.getDefaultUri(type == -1 ? RingtoneManager.TYPE_RINGTONE : type);
			add(RingtoneManager.getRingtone(activity, uri).getTitle(activity), uri, existing);
		}
		if (intent.getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true))
			add(activity.getString(R.string.ringtone_silent), null, existing);
		RingtoneManager manager = new RingtoneManager(activity);
		if (type != -1)
			manager.setType(type);
		Cursor cursor = manager.getCursor();
		for (int i = 0; i < cursor.getCount(); i++) {
			Uri uri = manager.getRingtoneUri(i);
			add(cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX), uri, existing);
		}
	}

	private void add(CharSequence title, Uri uri, Uri existing) {
		if (checked < 0 && (uri == null ? existing == null : uri.equals(existing)))
			checked = uris.size();
		titles.add(title);
		uris.add(uri);
	}

	void show() {
		AlertDialog dialog = new AlertDialog.Builder(activity)
		                         .setTitle(title)
		                         .setSingleChoiceItems(titles.toArray(new CharSequence[0]), checked, this)
		                         .setPositiveButton(android.R.string.ok, this)
		                         .setNegativeButton(android.R.string.cancel, this)
		                         .create();
		dialog.setOnDismissListener(this);
		dialog.show();
	}

	@Override
	public void onClick(DialogInterface dialog, int which) {
		if (which >= 0) {
			checked = which;
			stop();
			if (uris.get(which) != null) {
				playing = RingtoneManager.getRingtone(activity, uris.get(which));
				playing.play();
			}
		} else if (which == DialogInterface.BUTTON_POSITIVE && checked >= 0) {
			result = new Intent().putExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, uris.get(checked));
		}
	}

	@Override
	public void onDismiss(DialogInterface dialog) {
		stop();
		if (result != null)
			listener.onPicked(Activity.RESULT_OK, result);
		else
			listener.onPicked(Activity.RESULT_CANCELED, null);
	}

	private void stop() {
		if (playing != null)
			playing.stop();
		playing = null;
	}
}
