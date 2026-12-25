package android.app;

import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Parcelable;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.util.Slog;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/* ACTION_INSERT of an event or a contact: on Android the calendar and the contacts app show it filled in, for the user to
 * save. Here it goes to the desktop's calendar or address book as a file of iCalendar (RFC 5545) or vCard (RFC 6350),
 * which they offer to import. */
class DesktopImport {
	private static final String TAG = "DesktopImport";

	static boolean isEvent(Intent intent) {
		String action = intent.getAction();
		if (!Intent.ACTION_INSERT.equals(action) && !(Intent.ACTION_EDIT.equals(action) && intent.hasExtra("title")))
			return false;
		return names(intent, "vnd.android.cursor.item/event", "vnd.android.cursor.dir/event", CalendarContract.AUTHORITY);
	}

	static boolean isContact(Intent intent) {
		String action = intent.getAction();
		if (!Intent.ACTION_INSERT.equals(action) && !Intent.ACTION_INSERT_OR_EDIT.equals(action))
			return false;
		return names(intent, ContactsContract.Contacts.CONTENT_ITEM_TYPE, ContactsContract.Contacts.CONTENT_TYPE, ContactsContract.AUTHORITY)
		    || names(intent, ContactsContract.RawContacts.CONTENT_ITEM_TYPE, ContactsContract.RawContacts.CONTENT_TYPE, "contacts");
	}

	private static boolean names(Intent intent, String itemType, String dirType, String authority) {
		if (intent.getComponent() != null)
			return false;
		Uri data = intent.getData();
		return itemType.equals(intent.getType()) || dirType.equals(intent.getType())
		    || (data != null && "content".equals(data.getScheme()) && authority.equals(data.getAuthority()));
	}

	/* the file for the desktop, null when the intent is none of these */
	static File file(android.content.Context context, Intent intent) {
		boolean event = isEvent(intent);
		if (!event && !isContact(intent))
			return null;
		File file = new File(context.getCacheDir(), event ? "event.ics" : "contact.vcf");
		try {
			Files.write(file.toPath(), (event ? event(intent) : contact(intent)).getBytes(StandardCharsets.UTF_8));
			return file;
		} catch (IOException e) {
			Slog.w(TAG, "cannot write " + file + ": " + e);
			return null;
		}
	}

	private static String event(Intent intent) {
		StringBuilder s = new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Teacake//Android apps//EN\r\nBEGIN:VEVENT\r\n");
		boolean allDay = intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false);
		long now = System.currentTimeMillis();
		long begin = intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, now);
		long end = intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + (allDay ? 24 : 1) * 3600000L);
		line(s, "UID", UUID.randomUUID().toString());
		line(s, "DTSTAMP", time("yyyyMMdd'T'HHmmss'Z'", now, true));
		if (allDay) {
			/* the calendar app takes the days of both times, in UTC or as the device's midnight; DTEND is the day after */
			boolean utc = begin % (24 * 3600000L) == 0;
			String first = time("yyyyMMdd", begin, utc), last = time("yyyyMMdd", end, utc);
			line(s, "DTSTART;VALUE=DATE", first);
			line(s, "DTEND;VALUE=DATE", last.equals(first) ? time("yyyyMMdd", begin + 24 * 3600000L, utc) : last);
		} else {
			line(s, "DTSTART", time("yyyyMMdd'T'HHmmss'Z'", begin, true));
			line(s, "DTEND", time("yyyyMMdd'T'HHmmss'Z'", Math.max(begin, end), true));
		}
		text(s, "SUMMARY", extra(intent, CalendarContract.Events.TITLE));
		text(s, "DESCRIPTION", extra(intent, CalendarContract.Events.DESCRIPTION));
		text(s, "LOCATION", extra(intent, CalendarContract.Events.EVENT_LOCATION));
		String rule = extra(intent, CalendarContract.Events.RRULE);
		if (rule != null && !rule.contains("\n") && !rule.contains("\r"))
			line(s, "RRULE", rule);
		return s.append("END:VEVENT\r\nEND:VCALENDAR\r\n").toString();
	}

	private static String time(String format, long millis, boolean utc) {
		SimpleDateFormat f = new SimpleDateFormat(format, Locale.ROOT);
		if (utc)
			f.setTimeZone(TimeZone.getTimeZone("UTC"));
		return f.format(new Date(millis));
	}

	private static String contact(Intent intent) {
		StringBuilder s = new StringBuilder("BEGIN:VCARD\r\nVERSION:3.0\r\n");
		String name = extra(intent, ContactsContract.Intents.Insert.NAME);
		text(s, "FN", name != null ? name : "");
		int space = name != null ? name.lastIndexOf(' ') : -1;
		line(s, "N", name == null ? ";;;;" : escape(name.substring(space + 1)) + ";" + escape(space < 0 ? "" : name.substring(0, space)) + ";;;");
		for (String key : new String[] {ContactsContract.Intents.Insert.PHONE, ContactsContract.Intents.Insert.SECONDARY_PHONE, ContactsContract.Intents.Insert.TERTIARY_PHONE})
			text(s, "TEL", extra(intent, key));
		for (String key : new String[] {ContactsContract.Intents.Insert.EMAIL, ContactsContract.Intents.Insert.SECONDARY_EMAIL, ContactsContract.Intents.Insert.TERTIARY_EMAIL})
			text(s, "EMAIL", extra(intent, key));
		text(s, "ORG", extra(intent, ContactsContract.Intents.Insert.COMPANY));
		text(s, "TITLE", extra(intent, ContactsContract.Intents.Insert.JOB_TITLE));
		text(s, "NOTE", extra(intent, ContactsContract.Intents.Insert.NOTES));
		String postal = extra(intent, ContactsContract.Intents.Insert.POSTAL);
		if (postal != null)
			line(s, "ADR", ";;" + escape(postal) + ";;;;");
		for (ContentValues row : rows(intent)) {
			String type = row.getAsString(ContactsContract.Data.MIMETYPE), value = row.getAsString(ContactsContract.Data.DATA1);
			if (ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE.equals(type))
				text(s, "TEL", value);
			else if (ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE.equals(type))
				text(s, "EMAIL", value);
			else if (ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE.equals(type))
				text(s, "URL", value);
			else if (ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE.equals(type))
				text(s, "ORG", value);
			else if (ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE.equals(type))
				text(s, "NOTE", value);
		}
		return s.append("END:VCARD\r\n").toString();
	}

	private static List<ContentValues> rows(Intent intent) {
		List<ContentValues> rows = new ArrayList<>();
		ArrayList<Parcelable> data = intent.getParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA);
		if (data != null)
			for (Parcelable row : data)
				if (row instanceof ContentValues)
					rows.add((ContentValues)row);
		return rows;
	}

	private static String extra(Intent intent, String key) {
		CharSequence value = intent.getCharSequenceExtra(key);
		return value != null && value.length() > 0 ? value.toString() : null;
	}

	private static String escape(String value) {
		return value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n");
	}

	private static void text(StringBuilder s, String name, String value) {
		if (value != null)
			line(s, name, escape(value));
	}

	/* a line is folded after 75 bytes at most; 60 UTF-16 units may be more bytes, which readers accept */
	private static void line(StringBuilder s, String name, String value) {
		String line = name + ":" + value;
		int start = 0;
		while (line.length() - start > 60) {
			int end = start + 60;
			if (Character.isHighSurrogate(line.charAt(end - 1)))
				end--;
			s.append(line, start, end).append("\r\n ");
			start = end;
		}
		s.append(line, start, line.length()).append("\r\n");
	}
}
