package android.atl;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.CalendarContract;
import android.text.format.DateUtils;
import android.util.Log;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

/* The calendar of Android (authority "com.android.calendar") after AOSP's CalendarProvider2, for one app: calendars,
 * events, their instances in a time range, attendees and reminders. It has one local calendar at first, so that an app
 * that adds events finds one. No reminders are shown and nothing is synchronized. */
public class ATLCalendarProvider extends ATLPersonalProvider {
	private static final String TAG = "ATLCalendarProvider";

	private static final int CALENDARS = 1, CALENDARS_ID = 2, EVENTS = 3, EVENTS_ID = 4, EXCEPTION = 5, EXCEPTION_ID2 = 6;
	private static final int INSTANCES = 7, INSTANCES_BY_DAY = 8, INSTANCES_SEARCH = 9, INSTANCES_SEARCH_BY_DAY = 10, EVENT_DAYS = 11;
	private static final int ATTENDEES = 20, REMINDERS = 22, ALERTS = 24, EXTENDED = 26, COLORS = 28, SYNCSTATE = 30; // + 1 for one row
	private static final int CALENDAR_ENTITIES = 40, EVENT_ENTITIES = 42, PROPERTIES = 44, ALERTS_BY_INSTANCE = 45;
	private static final String[] TABLES = {"attendees", "reminders", "calendar_alerts", "extendedproperties", "colors", "syncstate"};

	private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
	static {
		String a = CalendarContract.AUTHORITY;
		MATCHER.addURI(a, "calendars", CALENDARS);
		MATCHER.addURI(a, "calendars/#", CALENDARS_ID);
		MATCHER.addURI(a, "events", EVENTS);
		MATCHER.addURI(a, "events/#", EVENTS_ID);
		MATCHER.addURI(a, "exception/#", EXCEPTION);
		MATCHER.addURI(a, "exception/#/#", EXCEPTION_ID2);
		MATCHER.addURI(a, "instances/when/*/*", INSTANCES);
		MATCHER.addURI(a, "instances/whenbyday/*/*", INSTANCES_BY_DAY);
		MATCHER.addURI(a, "instances/search/*/*/*", INSTANCES_SEARCH);
		MATCHER.addURI(a, "instances/searchbyday/*/*/*", INSTANCES_SEARCH_BY_DAY);
		MATCHER.addURI(a, "instances/groupbyday/*/*", EVENT_DAYS);
		MATCHER.addURI(a, "calendar_alerts/by_instance", ALERTS_BY_INSTANCE);
		for (int i = 0; i < TABLES.length; i++) {
			MATCHER.addURI(a, TABLES[i], ATTENDEES + 2 * i);
			MATCHER.addURI(a, TABLES[i] + "/#", ATTENDEES + 2 * i + 1);
		}
		MATCHER.addURI(a, "calendar_entities", CALENDAR_ENTITIES);
		MATCHER.addURI(a, "calendar_entities/#", CALENDAR_ENTITIES + 1);
		MATCHER.addURI(a, "event_entities", EVENT_ENTITIES);
		MATCHER.addURI(a, "event_entities/#", EVENT_ENTITIES + 1);
		MATCHER.addURI(a, "properties", PROPERTIES);
	}

	public ATLCalendarProvider() {
		super("calendar.db", android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR);
	}

	@Override
	Uri notificationUri() {
		return CalendarContract.CONTENT_URI;
	}

	@Override
	int schemaVersion() {
		return 1;
	}

	private static final String CALENDAR_COLUMNS = "account_name TEXT, account_type TEXT, _sync_id TEXT, dirty INTEGER DEFAULT 0, "
	                                             + "mutators TEXT, name TEXT, calendar_displayName TEXT, calendar_color INTEGER, calendar_color_index TEXT, "
	                                             + "calendar_access_level INTEGER, visible INTEGER NOT NULL DEFAULT 1, sync_events INTEGER NOT NULL DEFAULT 0, "
	                                             + "calendar_location TEXT, calendar_timezone TEXT, ownerAccount TEXT, isPrimary INTEGER, "
	                                             + "canOrganizerRespond INTEGER NOT NULL DEFAULT 1, canModifyTimeZone INTEGER DEFAULT 1, "
	                                             + "canPartiallyUpdate INTEGER DEFAULT 0, maxReminders INTEGER DEFAULT 5, allowedReminders TEXT DEFAULT '0,1', "
	                                             + "allowedAvailability TEXT DEFAULT '0,1', allowedAttendeeTypes TEXT DEFAULT '0,1,2', deleted INTEGER NOT NULL DEFAULT 0, "
	                                             + "cal_sync1 TEXT, cal_sync2 TEXT, cal_sync3 TEXT, cal_sync4 TEXT, cal_sync5 TEXT, cal_sync6 TEXT, "
	                                             + "cal_sync7 TEXT, cal_sync8 TEXT, cal_sync9 TEXT, cal_sync10 TEXT";
	private static final String EVENT_COLUMNS = "_sync_id TEXT, dirty INTEGER DEFAULT 0, mutators TEXT, lastSynced INTEGER DEFAULT 0, "
	                                          + "calendar_id INTEGER NOT NULL, title TEXT, eventLocation TEXT, description TEXT, eventColor INTEGER, eventColor_index TEXT, "
	                                          + "eventStatus INTEGER, selfAttendeeStatus INTEGER NOT NULL DEFAULT 0, dtstart INTEGER, dtend INTEGER, eventTimezone TEXT, "
	                                          + "duration TEXT, allDay INTEGER NOT NULL DEFAULT 0, accessLevel INTEGER NOT NULL DEFAULT 0, availability INTEGER NOT NULL DEFAULT 0, "
	                                          + "hasAlarm INTEGER NOT NULL DEFAULT 0, hasExtendedProperties INTEGER NOT NULL DEFAULT 0, rrule TEXT, rdate TEXT, exrule TEXT, "
	                                          + "exdate TEXT, original_id INTEGER, original_sync_id TEXT, originalInstanceTime INTEGER, originalAllDay INTEGER, "
	                                          + "lastDate INTEGER, hasAttendeeData INTEGER NOT NULL DEFAULT 0, guestsCanModify INTEGER NOT NULL DEFAULT 0, "
	                                          + "guestsCanInviteOthers INTEGER NOT NULL DEFAULT 1, guestsCanSeeGuests INTEGER NOT NULL DEFAULT 1, organizer TEXT, "
	                                          + "isOrganizer INTEGER, deleted INTEGER NOT NULL DEFAULT 0, eventEndTimezone TEXT, customAppPackage TEXT, customAppUri TEXT, "
	                                          + "uid2445 TEXT, sync_data1 TEXT, sync_data2 TEXT, sync_data3 TEXT, sync_data4 TEXT, sync_data5 TEXT, sync_data6 TEXT, "
	                                          + "sync_data7 TEXT, sync_data8 TEXT, sync_data9 TEXT, sync_data10 TEXT";

	/* the names of the columns in a definition */
	private static List<String> names(String definition) {
		List<String> names = new ArrayList<>();
		for (String column : definition.replaceAll("'[^']*'", "").split(","))
			names.add(column.trim().split(" ")[0]);
		return names;
	}

	/* CalendarDatabaseHelper.createEventsView(): the events with the columns of their calendar */
	private static String eventView(String extra) {
		StringBuilder sql = new StringBuilder(extra);
		Set<String> own = new HashSet<>(names(EVENT_COLUMNS));
		for (String column : own)
			sql.append(", events.").append(column).append(" AS ").append(column);
		for (String column : names(CALENDAR_COLUMNS))
			if (!own.contains(column))
				sql.append(", calendars.").append(column).append(" AS ").append(column);
		return sql.append(", coalesce(events.eventColor, calendars.calendar_color) AS displayColor").toString();
	}

	@Override
	void createSchema(SQLiteDatabase db) {
		db.execSQL("CREATE TABLE calendars (_id INTEGER PRIMARY KEY, " + CALENDAR_COLUMNS + ")");
		db.execSQL("CREATE TABLE events (_id INTEGER PRIMARY KEY AUTOINCREMENT, " + EVENT_COLUMNS + ")");
		db.execSQL("CREATE INDEX events_calendar ON events (calendar_id)");
		db.execSQL("CREATE TABLE attendees (_id INTEGER PRIMARY KEY, event_id INTEGER, attendeeName TEXT, attendeeEmail TEXT, attendeeStatus INTEGER, "
		           + "attendeeRelationship INTEGER, attendeeType INTEGER, attendeeIdentity TEXT, attendeeIdNamespace TEXT)");
		db.execSQL("CREATE TABLE reminders (_id INTEGER PRIMARY KEY, event_id INTEGER, minutes INTEGER, method INTEGER NOT NULL DEFAULT 0)");
		db.execSQL("CREATE TABLE calendar_alerts (_id INTEGER PRIMARY KEY, event_id INTEGER, begin INTEGER NOT NULL, end INTEGER NOT NULL, "
		           + "alarmTime INTEGER NOT NULL, creationTime INTEGER NOT NULL DEFAULT 0, receivedTime INTEGER NOT NULL DEFAULT 0, "
		           + "notifyTime INTEGER NOT NULL DEFAULT 0, state INTEGER NOT NULL, minutes INTEGER)");
		db.execSQL("CREATE TABLE extendedproperties (_id INTEGER PRIMARY KEY, event_id INTEGER, name TEXT, value TEXT)");
		db.execSQL("CREATE TABLE colors (_id INTEGER PRIMARY KEY, account_name TEXT NOT NULL, account_type TEXT NOT NULL, data TEXT, "
		           + "color_type INTEGER NOT NULL, color_index TEXT NOT NULL, color INTEGER NOT NULL)");
		db.execSQL("CREATE TABLE syncstate (_id INTEGER PRIMARY KEY, account_name TEXT NOT NULL, account_type TEXT NOT NULL, data BLOB, "
		           + "UNIQUE(account_name, account_type) ON CONFLICT REPLACE)");
		db.execSQL("CREATE TABLE instances (_id INTEGER PRIMARY KEY, event_id INTEGER, begin INTEGER, end INTEGER, startDay INTEGER, endDay INTEGER, "
		           + "startMinute INTEGER, endMinute INTEGER)");
		String join = " FROM events JOIN calendars ON events.calendar_id = calendars._id";
		db.execSQL("CREATE VIEW view_events AS SELECT events._id AS _id" + eventView("") + join);
		db.execSQL("CREATE VIEW view_instances AS SELECT instances._id AS _id, instances.event_id AS event_id, instances.begin AS begin, "
		           + "instances.end AS end, instances.startDay AS startDay, instances.endDay AS endDay, instances.startMinute AS startMinute, "
		           + "instances.endMinute AS endMinute" + eventView("") + join + " JOIN instances ON instances.event_id = events._id");
		db.execSQL("CREATE TRIGGER calendar_gone AFTER DELETE ON calendars BEGIN DELETE FROM events WHERE calendar_id = OLD._id; END");
		db.execSQL("CREATE TRIGGER event_gone AFTER DELETE ON events BEGIN DELETE FROM attendees WHERE event_id = OLD._id; "
		           + "DELETE FROM reminders WHERE event_id = OLD._id; DELETE FROM calendar_alerts WHERE event_id = OLD._id; "
		           + "DELETE FROM extendedproperties WHERE event_id = OLD._id; DELETE FROM events WHERE original_id = OLD._id; END");
		ContentValues local = new ContentValues();
		local.put("account_name", "Local");
		local.put("account_type", CalendarContract.ACCOUNT_TYPE_LOCAL);
		local.put("name", "Calendar");
		local.put("calendar_displayName", "Calendar");
		local.put("calendar_color", 0xff1a73e8);
		local.put("calendar_access_level", CalendarContract.Calendars.CAL_ACCESS_OWNER);
		local.put("ownerAccount", "Local");
		local.put("sync_events", 1);
		local.put("isPrimary", 1);
		local.put("calendar_timezone", TimeZone.getDefault().getID());
		db.insertOrThrow("calendars", null, local);
	}

	private static String eventTable(int match) {
		return match >= ATTENDEES && match < ATTENDEES + 2 * TABLES.length ? TABLES[(match - ATTENDEES) / 2] : null;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String order) {
		check(false, uri);
		int match = MATCHER.match(uri);
		String table = eventTable(match);
		if (table != null) {
			if ((match - ATTENDEES) % 2 == 1)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			boolean ofEvent = match < COLORS;
			/* AOSP joins these with the event, whose columns apps ask for too */
			return select(uri, ofEvent && needsEvent(projection, selection) ? "(SELECT e.*, t.* FROM " + table + " t JOIN (SELECT _id AS event__id, "
			                                                                      + android.text.TextUtils.join(", ", names(EVENT_COLUMNS)) + ", displayColor FROM view_events) e ON t.event_id = e.event__id)"
			                                                                : table, projection, selection, selectionArgs, order);
		}
		switch (match) {
			case CALENDARS_ID:
			case CALENDAR_ENTITIES + 1:
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			case CALENDARS:
			case CALENDAR_ENTITIES:
				return select(uri, "calendars", projection, selection, selectionArgs, order);
			case EVENTS_ID:
			case EVENT_ENTITIES + 1:
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			case EVENTS:
			case EVENT_ENTITIES:
				return select(uri, "view_events", projection, selection, selectionArgs, order);
			case ALERTS_BY_INSTANCE:
				return select(uri, "calendar_alerts", projection, selection, selectionArgs, order);
			case INSTANCES:
			case INSTANCES_BY_DAY:
			case INSTANCES_SEARCH:
			case INSTANCES_SEARCH_BY_DAY:
			case EVENT_DAYS:
				return instances(uri, match, projection, selection, selectionArgs, order);
			case PROPERTIES: {
				MatrixCursor c = new MatrixCursor(new String[] {"key", "value"});
				c.addRow(new Object[] {"timezoneType", "auto"});
				c.addRow(new Object[] {"timezoneInstances", TimeZone.getDefault().getID()});
				c.addRow(new Object[] {"timezoneInstancesPrevious", TimeZone.getDefault().getID()});
				return c;
			}
			default:
				throw new IllegalArgumentException("Unknown URL " + uri);
		}
	}

	private static boolean needsEvent(String[] projection, String selection) {
		if (projection == null)
			return false;
		List<String> names = names(EVENT_COLUMNS);
		for (String name : names) {
			for (String asked : projection)
				if (asked != null && asked.equals(name))
					return true;
			if (selection != null && selection.contains(name))
				return true;
		}
		return false;
	}

	/* the instances of the events between two times, as rows that later queries don't change */
	private synchronized Cursor instances(Uri uri, int match, String[] projection, String selection, String[] selectionArgs, String order) {
		List<String> path = uri.getPathSegments();
		long begin, end;
		try {
			begin = Long.parseLong(path.get(2));
			end = Long.parseLong(path.get(3));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Cannot parse the range of " + uri);
		}
		TimeZone zone = TimeZone.getDefault();
		String range;
		if (match == INSTANCES || match == INSTANCES_SEARCH) {
			range = "begin <= " + end + " AND end >= " + begin;
		} else {
			range = "startDay <= " + end + " AND endDay >= " + begin;
			begin = dayStart(begin, zone);
			end = dayStart(end + 1, zone);
		}
		SQLiteDatabase db = db();
		db.beginTransaction();
		try {
			db.delete("instances", null, null);
			expand(db, begin, end, zone);
			if (match == INSTANCES_SEARCH || match == INSTANCES_SEARCH_BY_DAY) {
				for (String word : path.get(4).trim().split("\\s+")) {
					String like = android.database.DatabaseUtils.sqlEscapeString("%" + word + "%");
					range += " AND (title LIKE " + like + " OR description LIKE " + like + " OR eventLocation LIKE " + like + " OR _id IN (SELECT i._id FROM instances i "
					       + "JOIN attendees a ON a.event_id = i.event_id WHERE a.attendeeName LIKE " + like + " OR a.attendeeEmail LIKE " + like + "))";
				}
			}
			String group = match == EVENT_DAYS ? "startDay" : null;
			MatrixCursor rows;
			try (Cursor c = db.query("view_instances", projection, and(and(selection, range), "deleted = 0"), selectionArgs, group, null, order, uri.getQueryParameter("limit"))) {
				rows = new MatrixCursor(c.getColumnNames(), c.getCount());
				while (c.moveToNext()) {
					Object[] row = new Object[c.getColumnCount()];
					for (int i = 0; i < row.length; i++) {
						switch (c.getType(i)) {
							case Cursor.FIELD_TYPE_INTEGER: row[i] = c.getLong(i); break;
							case Cursor.FIELD_TYPE_FLOAT: row[i] = c.getDouble(i); break;
							case Cursor.FIELD_TYPE_STRING: row[i] = c.getString(i); break;
							case Cursor.FIELD_TYPE_BLOB: row[i] = c.getBlob(i); break;
							default: break;
						}
					}
					rows.addRow(row);
				}
			}
			db.setTransactionSuccessful();
			rows.setNotificationUri(app().getContentResolver(), notificationUri());
			return rows;
		} finally {
			db.endTransaction();
		}
	}

	private static long dayStart(long julianDay, TimeZone zone) {
		Calendar c = Calendar.getInstance(zone);
		c.clear();
		c.set(1970, 0, 1);
		c.add(Calendar.DAY_OF_MONTH, (int)Math.max(-700000, Math.min(700000, julianDay - 2440588)));
		return c.getTimeInMillis();
	}

	/* fills the table of the instances with those that touch the range */
	private static void expand(SQLiteDatabase db, long begin, long end, TimeZone local) {
		/* an instance that was changed or cancelled is an event of its own, and replaces the one of the rule */
		Map<Long, Set<Long>> replaced = new HashMap<>();
		try (Cursor c = db.rawQuery("SELECT coalesce(original_id, (SELECT o._id FROM events o WHERE o._sync_id = events.original_sync_id AND "
		                            + "o.calendar_id = events.calendar_id)), originalInstanceTime FROM events WHERE originalInstanceTime IS NOT NULL AND deleted = 0", null)) {
			while (c.moveToNext()) {
				if (!replaced.containsKey(c.getLong(0)))
					replaced.put(c.getLong(0), new HashSet<Long>());
				replaced.get(c.getLong(0)).add(c.getLong(1));
			}
		}
		ContentValues row = new ContentValues();
		try (Cursor c = db.rawQuery("SELECT _id, dtstart, dtend, duration, allDay, eventTimezone, rrule, rdate, exdate, exrule FROM events WHERE deleted = 0 "
		                            + "AND dtstart IS NOT NULL AND dtstart <= " + end + " AND (lastDate IS NULL OR lastDate >= " + (begin - DateUtils.DAY_IN_MILLIS)
		                            + ") AND (eventStatus IS NULL OR eventStatus != 2)", null)) {
			while (c.moveToNext()) {
				boolean allDay = c.getInt(4) != 0;
				TimeZone zone = allDay || c.isNull(5) ? TimeZone.getTimeZone("UTC") : TimeZone.getTimeZone(c.getString(5));
				long start = c.getLong(1);
				long length = c.isNull(2) ? ATLRecurrence.duration(c.getString(3), allDay) : Math.max(0, c.getLong(2) - start);
				Set<Long> starts;
				try {
					starts = ATLRecurrence.expand(start, zone, c.getString(6), c.getString(7), c.getString(9), c.getString(8), begin - length - DateUtils.DAY_IN_MILLIS, end);
				} catch (RuntimeException e) {
					Log.w(TAG, "recurrence of event " + c.getLong(0) + ": " + e);
					starts = new TreeSet<>();
					starts.add(start);
				}
				Set<Long> without = replaced.get(c.getLong(0));
				TimeZone shown = allDay ? zone : local;
				for (long at : starts) {
					if (without != null && without.contains(at))
						continue;
					long until = at + length;
					row.put("event_id", c.getLong(0));
					row.put("begin", at);
					row.put("end", until);
					int startDay = julianDay(at, shown), endDay = julianDay(until, shown);
					int endMinute = minute(until, shown);
					if (endMinute == 0 && endDay > startDay) { // ends at midnight, so on the day before
						endDay--;
						endMinute = 24 * 60;
					}
					row.put("startDay", startDay);
					row.put("endDay", endDay);
					row.put("startMinute", minute(at, shown));
					row.put("endMinute", endMinute);
					db.insert("instances", null, row);
				}
			}
		}
	}

	private static int julianDay(long time, TimeZone zone) {
		return (int)Math.floorDiv(time + zone.getOffset(time), DateUtils.DAY_IN_MILLIS) + 2440588;
	}

	private static int minute(long time, TimeZone zone) {
		return (int)(Math.floorMod(time + zone.getOffset(time), DateUtils.DAY_IN_MILLIS) / DateUtils.MINUTE_IN_MILLIS);
	}

	private void setLastDate(long event) {
		ContentValues last = new ContentValues();
		try (Cursor c = db().rawQuery("SELECT dtstart, dtend, duration, allDay, rrule, rdate FROM events WHERE _id = " + event, null)) {
			if (!c.moveToFirst() || c.isNull(0))
				return;
			long length = c.isNull(1) ? ATLRecurrence.duration(c.getString(2), c.getInt(3) != 0) : c.getLong(1) - c.getLong(0);
			boolean repeats = (c.getString(4) != null && !c.getString(4).isEmpty()) || (c.getString(5) != null && !c.getString(5).isEmpty());
			if (repeats)
				last.putNull("lastDate"); // found when the rule is expanded
			else
				last.put("lastDate", c.getLong(0) + Math.max(0, length));
		}
		db().update("events", last, "_id = " + event, null);
	}

	private long insertEvent(ContentValues values, boolean sync) {
		ContentValues event = known("events", values);
		event.remove("_id");
		if (!event.containsKey("calendar_id"))
			throw new IllegalArgumentException("New events must include a calendar_id");
		if (event.getAsLong("dtstart") == null)
			throw new IllegalArgumentException("DTSTART cannot be empty.");
		if (!sync) {
			event.put("dirty", 1);
			if (!event.containsKey("eventTimezone"))
				event.put("eventTimezone", TimeZone.getDefault().getID());
			if (!event.containsKey("dtend") && !event.containsKey("duration"))
				event.put("dtend", event.getAsLong("dtstart"));
		}
		if (!event.containsKey("organizer")) {
			try (Cursor c = db().rawQuery("SELECT ownerAccount FROM calendars WHERE _id = " + event.getAsLong("calendar_id"), null)) {
				if (c.moveToFirst())
					event.put("organizer", c.getString(0));
			}
			event.put("isOrganizer", 1);
		}
		if (!event.containsKey("isOrganizer"))
			event.put("isOrganizer", count("calendars", "_id = ? AND ownerAccount = ?", event.getAsString("calendar_id"), String.valueOf(event.getAsString("organizer"))));
		long id = db().insertOrThrow("events", null, event);
		setLastDate(id);
		return id;
	}

	/* CalendarProvider2.handleInsertException(): one instance of a repeating event that is changed or cancelled */
	private long insertException(long original, ContentValues changes, boolean sync) {
		Long instance = changes.getAsLong("originalInstanceTime");
		if (instance == null)
			throw new IllegalArgumentException("Exceptions must specify originalInstanceTime");
		ContentValues event = new ContentValues();
		try (Cursor c = db().query("events", null, "_id = " + original, null, null, null, null)) {
			if (!c.moveToFirst())
				throw new IllegalArgumentException("No event " + original);
			android.database.DatabaseUtils.cursorRowToContentValues(c, event);
		}
		long length = event.getAsLong("dtend") != null ? event.getAsLong("dtend") - event.getAsLong("dtstart")
		                                               : ATLRecurrence.duration(event.getAsString("duration"), "1".equals(event.getAsString("allDay")));
		for (String key : new String[] {"_id", "_sync_id", "rrule", "rdate", "exrule", "exdate", "duration", "lastDate"})
			event.remove(key);
		event.put("original_id", original);
		try (Cursor c = db().rawQuery("SELECT _sync_id, allDay FROM events WHERE _id = " + original, null)) {
			c.moveToFirst();
			event.put("original_sync_id", c.getString(0));
			event.put("originalAllDay", c.getInt(1));
		}
		event.put("dtstart", instance);
		event.put("dtend", instance + length);
		event.putAll(changes);
		db().delete("events", "original_id = " + original + " AND originalInstanceTime = " + instance, null);
		return insertEvent(event, sync);
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		check(true, uri);
		boolean sync = flag(uri, CalendarContract.CALLER_IS_SYNCADAPTER);
		int match = MATCHER.match(uri);
		String table = eventTable(match);
		long id;
		if (table != null) {
			ContentValues row = known(table, values);
			if (match >= COLORS)
				accountOf(uri, row);
			else if (row.getAsLong("event_id") == null)
				throw new IllegalArgumentException(table + " values must contain an event_id");
			id = db().insertOrThrow(table, null, row);
			ContentValues event = new ContentValues();
			if (match == REMINDERS)
				event.put("hasAlarm", 1);
			else if (match == ATTENDEES)
				event.put("hasAttendeeData", 1);
			else if (match == EXTENDED)
				event.put("hasExtendedProperties", 1);
			if (event.size() > 0) {
				if (!sync)
					event.put("dirty", 1);
				db().update("events", event, "_id = " + row.getAsLong("event_id"), null);
			}
		} else if (match == CALENDARS) {
			ContentValues row = known("calendars", values);
			row.remove("_id");
			accountOf(uri, row);
			if (!sync)
				row.put("dirty", 1);
			id = db().insertOrThrow("calendars", null, row);
		} else if (match == EVENTS) {
			id = insertEvent(values, sync);
		} else if (match == EXCEPTION) {
			id = insertException(ContentUris.parseId(uri), values, sync);
		} else {
			throw new UnsupportedOperationException("Cannot insert into that URL: " + uri);
		}
		changed(sync);
		return ContentUris.withAppendedId(match == EXCEPTION ? CalendarContract.Events.CONTENT_URI : uri, id);
	}

	/* a sync adapter gives its account in the URI */
	private static void accountOf(Uri uri, ContentValues row) {
		for (String key : new String[] {"account_name", "account_type"})
			if (!row.containsKey(key) && uri.getQueryParameter(key) != null)
				row.put(key, uri.getQueryParameter(key));
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		check(true, uri);
		boolean sync = flag(uri, CalendarContract.CALLER_IS_SYNCADAPTER);
		int match = MATCHER.match(uri);
		String table = eventTable(match);
		int count;
		if (table != null) {
			if ((match - ATTENDEES) % 2 == 1)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			count = db().update(table, known(table, values), selection, selectionArgs);
		} else if (match == PROPERTIES) {
			return 0; // the time zone is the desktop's
		} else if (match == CALENDARS || match == CALENDARS_ID) {
			if (match == CALENDARS_ID)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			ContentValues row = known("calendars", values);
			if (!sync)
				row.put("dirty", 1);
			count = db().update("calendars", row, selection, selectionArgs);
		} else if (match == EVENTS || match == EVENTS_ID) {
			if (match == EVENTS_ID)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			Set<Long> ids = ids("view_events", "_id", selection, selectionArgs);
			ContentValues row = known("events", values);
			row.remove("_id");
			if (!sync && !row.containsKey("dirty"))
				row.put("dirty", 1);
			count = ids.isEmpty() ? 0 : db().update("events", row, "_id IN " + in(ids), null);
			if (row.containsKey("dtstart") || row.containsKey("dtend") || row.containsKey("duration") || row.containsKey("rrule") || row.containsKey("rdate"))
				for (long id : ids)
					setLastDate(id);
		} else {
			throw new IllegalArgumentException("Unknown URL " + uri);
		}
		if (count > 0)
			changed(sync);
		return count;
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		check(true, uri);
		boolean sync = flag(uri, CalendarContract.CALLER_IS_SYNCADAPTER);
		int match = MATCHER.match(uri);
		String table = eventTable(match);
		int count;
		if (table != null) {
			if ((match - ATTENDEES) % 2 == 1)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			count = db().delete(table, selection, selectionArgs);
			if (match == REMINDERS || match == REMINDERS + 1)
				db().execSQL("UPDATE events SET hasAlarm = 0 WHERE hasAlarm = 1 AND _id NOT IN (SELECT event_id FROM reminders)");
		} else if (match == CALENDARS || match == CALENDARS_ID) {
			if (match == CALENDARS_ID)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			count = db().delete("calendars", selection, selectionArgs);
		} else if (match == EVENTS || match == EVENTS_ID) {
			if (match == EVENTS_ID)
				selection = and(selection, "_id = " + ContentUris.parseId(uri));
			Set<Long> ids = ids("view_events", "_id", selection, selectionArgs);
			count = ids.size();
			if (count > 0 && !sync) // the app's own sync adapter has to delete these on its server first
				db().execSQL("UPDATE events SET deleted = 1, dirty = 1 WHERE _sync_id IS NOT NULL AND _id IN " + in(ids));
			if (count > 0)
				db().delete("events", "_id IN " + in(ids) + (sync ? "" : " AND _sync_id IS NULL"), null);
		} else if (match == EXCEPTION_ID2) {
			count = db().delete("events", "_id = " + ContentUris.parseId(uri), null);
		} else {
			throw new IllegalArgumentException("Unknown URL " + uri);
		}
		if (count > 0)
			changed(sync);
		return count;
	}

	@Override
	public String getType(Uri uri) {
		switch (MATCHER.match(uri)) {
			case EVENTS: return "vnd.android.cursor.dir/event";
			case EVENTS_ID: return "vnd.android.cursor.item/event";
			case REMINDERS: return "vnd.android.cursor.dir/reminder";
			case REMINDERS + 1: return "vnd.android.cursor.item/reminder";
			case ALERTS:
			case ALERTS_BY_INSTANCE: return "vnd.android.cursor.dir/calendar-alert";
			case ALERTS + 1: return "vnd.android.cursor.item/calendar-alert";
			case INSTANCES:
			case INSTANCES_BY_DAY:
			case EVENT_DAYS: return "vnd.android.cursor.dir/event-instance";
			case PROPERTIES: return "vnd.android.cursor.dir/property";
			default: return null;
		}
	}
}
