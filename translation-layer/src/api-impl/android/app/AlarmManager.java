package android.app;

import android.atl.ATLLoadedApp;
import android.atl.annotation.Export;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.util.Slog;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

public class AlarmManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String ACTION_NEXT_ALARM_CLOCK_CHANGED = "android.app.action.NEXT_ALARM_CLOCK_CHANGED";
	public static final String ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED";
	public static final long INTERVAL_DAY = 86400000L;
	public static final long INTERVAL_FIFTEEN_MINUTES = 900000L;
	public static final long INTERVAL_HALF_DAY = 43200000L;
	public static final long INTERVAL_HALF_HOUR = 1800000L;
	public static final long INTERVAL_HOUR = 3600000L;

	private static final String TAG = "AlarmManager";

	public static final int RTC = 1;
	public static final int RTC_WAKEUP = 0;
	public static final int ELAPSED_REALTIME = 3;
	public static final int ELAPSED_REALTIME_WAKEUP = 2;

	/* the alarms set with a PendingIntent; AOSP's AlarmManagerService keeps one alarm per PendingIntent and holds the
	 * alarms of an app that is not running. Here they are written to a file in the app's data directory: the next
	 * start of the app reads it, and the launcher starts the app without a window when an alarm that is to wake
	 * the device is due (apk_starter/alarms.py). */
	private static final Handler sHandler = new Handler(Looper.getMainLooper());
	private static final LinkedHashMap<PendingIntent, Alarm> sAlarms = new LinkedHashMap<>();

	/* AOSP AlarmManagerService: an alarm rings 5 seconds from now at the earliest (MIN_FUTURITY), and a repeating one
	 * at most once a minute (MIN_INTERVAL) */
	private static final long MIN_FUTURITY = 5000;
	private static final long MIN_INTERVAL = 60000;
	/* the clock of the Handler stands still while the computer sleeps, so the time is looked at now and then */
	private static final long CHECK_INTERVAL = 60000;
	/* an alarm clock that could not ring for this long (the computer was off) does not ring any more */
	private static final long ALARM_CLOCK_TOO_LATE = 10 * 60000;

	private static final class Alarm {
		final PendingIntent operation;
		final boolean elapsed; // elapsedRealtime(), else currentTimeMillis()
		long time;
		final long period;     // 0: once
		boolean wake;          // starts the app when it is not running
		AlarmClockInfo clock;

		Alarm(PendingIntent operation, boolean elapsed, long time, long period, boolean wake) {
			this.operation = operation;
			this.elapsed = elapsed;
			this.time = time;
			this.period = period;
			this.wake = wake;
		}

		long delay() {
			return time - (elapsed ? SystemClock.elapsedRealtime() : System.currentTimeMillis());
		}
	}

	private static long delayUntil(int type, long triggerTime) {
		long now = type == ELAPSED_REALTIME_WAKEUP || type == ELAPSED_REALTIME ? SystemClock.elapsedRealtime() : System.currentTimeMillis();
		return Math.max(MIN_FUTURITY, triggerTime - now);
	}

	private static Alarm schedule(int type, long triggerTime, long period, boolean wake, PendingIntent operation) {
		boolean elapsed = type == ELAPSED_REALTIME_WAKEUP || type == ELAPSED_REALTIME;
		long now = elapsed ? SystemClock.elapsedRealtime() : System.currentTimeMillis();
		Alarm alarm = new Alarm(operation, elapsed, now + delayUntil(type, triggerTime), period, wake && type == RTC_WAKEUP);
		synchronized (sAlarms) {
			sAlarms.remove(operation);
			sAlarms.put(operation, alarm);
		}
		changed();
		return alarm;
	}

	private static final Runnable sCheck = new Runnable() {
		@Override
		public void run() {
			List<Alarm> due = new ArrayList<>();
			synchronized (sAlarms) {
				for (Alarm alarm : sAlarms.values()) {
					if (alarm.delay() <= 0)
						due.add(alarm);
				}
				for (Alarm alarm : due) {
					if (alarm.period == 0)
						sAlarms.remove(alarm.operation); // a one-shot alarm is gone once it went off
					else // AOSP: the times that were missed count as one
						alarm.time += alarm.period * (1 + -alarm.delay() / alarm.period);
				}
			}
			if (!due.isEmpty())
				save(); // should the app crash over it, its next start must not get the same alarm again
			for (Alarm alarm : due) {
				Slog.i(TAG, "delivering alarm: " + alarm.operation);
				alarm.operation.send();
			}
			changed();
		}
	};

	private static final Runnable sSave = new Runnable() {
		@Override
		public void run() {
			save();
		}
	};

	/* waits for the next alarm and writes the file, once for all changes that come together */
	private static void changed() {
		long delay = CHECK_INTERVAL;
		synchronized (sAlarms) {
			boolean restart = false;
			for (Alarm alarm : sAlarms.values()) {
				delay = Math.min(delay, alarm.delay());
				/* many apps restart themselves with an alarm for their first page, a moment before System.exit() */
				ComponentName page = alarm.operation.isActivity() && alarm.delay() <= 10000 ? alarm.operation.getIntent().getComponent() : null;
				restart |= page != null && Activity.atlIsFirstPage(page.getClassName());
			}
			android.os.Process.atlFirstPageAlarm(restart);
			sHandler.removeCallbacks(sCheck);
			if (!sAlarms.isEmpty())
				sHandler.postDelayed(sCheck, Math.max(0, delay));
			sHandler.removeCallbacks(sSave);
			sHandler.postDelayed(sSave, 100);
		}
	}

	private static boolean sRestored;
	private static String sSaved = "";

	private static File file() {
		return new File(ATLLoadedApp.getPrimaryApplication().getApplication().getDataDir(), "atl_alarms");
	}

	/* {"at": milliseconds since 1970, "wake": .., "every": period, "clock": .., "type", "code", "flags", "intent"} per line */
	private static void save() {
		if (!sRestored)
			return;
		StringBuilder lines = new StringBuilder();
		synchronized (sAlarms) {
			for (Alarm alarm : sAlarms.values()) {
				try {
					JSONObject line = alarm.operation.toJson();
					if (line == null)
						continue;
					line.put("at", alarm.elapsed ? (System.currentTimeMillis() + alarm.delay()) / 1000 * 1000 : alarm.time);
					line.put("wake", alarm.wake);
					line.put("every", alarm.period);
					line.put("clock", alarm.clock != null);
					lines.append(line).append('\n');
				} catch (JSONException e) {
					Slog.w(TAG, "cannot write " + alarm.operation + ": " + e);
				}
			}
		}
		String text = lines.toString();
		if (text.equals(sSaved))
			return;
		File file = file();
		File part = new File(file.getPath() + ".part");
		try {
			Files.write(part.toPath(), text.getBytes(StandardCharsets.UTF_8));
			if (part.renameTo(file))
				sSaved = text;
		} catch (IOException e) {
			Slog.w(TAG, "cannot write the alarms: " + e);
		}
	}

	/* after Application.onCreate() of the main process: the alarms that were set before this start */
	@Export
	static void restore() {
		boolean missed = false;
		try {
			sSaved = new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8);
			for (String text : sSaved.split("\n")) {
				if (text.isEmpty())
					continue;
				JSONObject line = new JSONObject(text);
				long at = line.getLong("at");
				if (line.getBoolean("clock") && System.currentTimeMillis() - at > ALARM_CLOCK_TOO_LATE) {
					missed = true;
					continue;
				}
				PendingIntent operation = PendingIntent.fromJson(line);
				Alarm alarm = new Alarm(operation, false, at, line.getLong("every"), line.getBoolean("wake"));
				if (line.getBoolean("clock"))
					alarm.clock = new AlarmClockInfo(at, null);
				synchronized (sAlarms) {
					if (!sAlarms.containsKey(operation)) // else the app has set it anew
						sAlarms.put(operation, alarm);
				}
			}
		} catch (NoSuchFileException e) {
		} catch (IOException | JSONException | URISyntaxException | RuntimeException e) {
			Slog.w(TAG, "cannot read the alarms: " + e);
		}
		sRestored = true;
		changed();
		if (missed) {
			/* Android forgets the alarms when it is off and tells the apps when it is on again; alarm clocks then
			 * set their next one */
			Application application = ATLLoadedApp.getPrimaryApplication().getApplication();
			application.sendBroadcast(new Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(application.getPackageName()));
		}
	}

	/* whether an app that was started for an alarm still has something to do for the user */
	@Export
	static boolean isBusy() {
		synchronized (sAlarms) {
			for (Alarm alarm : sAlarms.values()) {
				if (alarm.delay() < 30000)
					return true;
			}
		}
		return new NotificationManager().getActiveNotifications().length > 0;
	}


	public void setRepeating(int type, long triggerTime, long interval, PendingIntent operation) {
		Slog.i(TAG, "setRepeating(" + type + ", " + triggerTime + ", " + interval + ", " + operation + ") called");
		setInexactRepeating(type, triggerTime, interval, operation);
	}

	/* AOSP AlarmManager.cancel(): a null PendingIntent throws (target SDK N and later), else the
	 * alarm of that PendingIntent is removed */
	public void cancel(PendingIntent operation) {
		Slog.i(TAG, "cancel(" + operation + ") called");
		if (operation == null)
			throw new NullPointerException("cancel() called with a null PendingIntent");
		synchronized (sAlarms) {
			sAlarms.remove(operation);
		}
		changed();
	}

	/* AOSP AlarmManager.cancelAll(): all alarms of the app */
	public void cancelAll() {
		Slog.i(TAG, "cancelAll() called");
		synchronized (sAlarms) {
			sAlarms.clear();
			for (ListenerAlarm alarm : sListenerAlarms.values())
				alarm.handler.removeCallbacks(alarm);
			sListenerAlarms.clear();
		}
		changed();
	}

	/* AOSP AlarmManager.cancel(OnAlarmListener): null throws, an unknown listener is only logged */
	public void cancel(OnAlarmListener listener) {
		Slog.i(TAG, "cancel(" + listener + ") called");
		if (listener == null)
			throw new NullPointerException("cancel() called with a null OnAlarmListener");
		synchronized (sAlarms) {
			ListenerAlarm old = sListenerAlarms.remove(listener);
			if (old == null) {
				Slog.w(TAG, "Unrecognized alarm listener " + listener);
				return;
			}
			old.handler.removeCallbacks(old);
		}
	}

	/* a direct-callback alarm (AOSP ListenerWrapper): one-shot, onAlarm() runs on the given Handler or, when that is
	 * null, on the main looper; setting the same listener again replaces the earlier alarm */
	private static final HashMap<OnAlarmListener, ListenerAlarm> sListenerAlarms = new HashMap<>();

	private static final class ListenerAlarm implements Runnable {
		final OnAlarmListener listener;
		final Handler handler;
		final java.util.concurrent.Executor executor;

		ListenerAlarm(OnAlarmListener listener, Handler handler) {
			this(listener, handler, null);
		}

		ListenerAlarm(OnAlarmListener listener, Handler handler, java.util.concurrent.Executor executor) {
			this.listener = listener;
			this.handler = handler;
			this.executor = executor;
		}

		@Override
		public void run() {
			synchronized (sAlarms) {
				if (sListenerAlarms.get(listener) != this)
					return;
				sListenerAlarms.remove(listener);
			}
			if (executor != null)
				executor.execute(listener::onAlarm);
			else
				listener.onAlarm();
		}
	}

	private static void scheduleListener(int type, long triggerTime, OnAlarmListener listener, Handler targetHandler) {
		scheduleListener(type, triggerTime, listener, targetHandler, null);
	}

	private static void scheduleListener(int type, long triggerTime, OnAlarmListener listener, Handler targetHandler, java.util.concurrent.Executor executor) {
		if (listener == null) { // AlarmManagerService.setImpl() (services/, not in the local sources) logs and drops it
			Slog.w(TAG, "Alarms must either supply a PendingIntent or an AlarmReceiver");
			return;
		}
		long delay = delayUntil(type, triggerTime);
		ListenerAlarm alarm = new ListenerAlarm(listener, targetHandler != null ? targetHandler : sHandler, executor);
		synchronized (sAlarms) {
			ListenerAlarm old = sListenerAlarms.put(listener, alarm);
			if (old != null)
				old.handler.removeCallbacks(old);
		}
		alarm.handler.postDelayed(alarm, delay);
	}

	/* AOSP set(int, long, String, OnAlarmListener, Handler): tag only names the alarm in dumpsys */
	public void set(int type, long triggerAtMillis, String tag, OnAlarmListener listener, Handler targetHandler) {
		Slog.i(TAG, "set(" + type + ", " + triggerAtMillis + ", " + tag + ", " + listener + ") called");
		scheduleListener(type, triggerAtMillis, listener, targetHandler);
	}

	/* AOSP setExact(int, long, String, OnAlarmListener, Handler) */
	public void setExact(int type, long triggerAtMillis, String tag, OnAlarmListener listener, Handler targetHandler) {
		Slog.i(TAG, "setExact(" + type + ", " + triggerAtMillis + ", " + tag + ", " + listener + ") called");
		scheduleListener(type, triggerAtMillis, listener, targetHandler);
	}

	/* AOSP setWindow(int, long, long, String, OnAlarmListener, Handler): the window start is the earliest delivery,
	 * taken here as for the PendingIntent variant */
	public void setWindow(int type, long windowStartMillis, long windowLengthMillis, String tag, OnAlarmListener listener, Handler targetHandler) {
		Slog.i(TAG, "setWindow(" + type + ", " + windowStartMillis + ", " + windowLengthMillis + ", " + tag + ", " + listener + ") called");
		scheduleListener(type, windowStartMillis, listener, targetHandler);
	}

	/* AOSP setWindow(int, long, long, String, Executor, OnAlarmListener): like the Handler variant, onAlarm() runs
	 * on the executor (AOSP: a null executor throws, setImpl() wraps it in a ListenerWrapper) */
	public void setWindow(int type, long windowStartMillis, long windowLengthMillis, String tag, java.util.concurrent.Executor executor, OnAlarmListener listener) {
		if (executor == null)
			throw new NullPointerException("executor cannot be null");
		Slog.i(TAG, "setWindow(" + type + ", " + windowStartMillis + ", " + windowLengthMillis + ", " + tag + ", " + listener + ") called");
		scheduleListener(type, windowStartMillis, listener, null, executor);
	}

	/* AOSP AlarmManager.setTime(): AlarmManagerService.setTime() enforces android.permission.SET_TIME
	 * (signature|privileged), which an app does not hold */
	public void setTime(long millis) {
		throw new SecurityException("setTime: Neither user " + android.os.Process.myUid() + " nor current process has android.permission.SET_TIME.");
	}

	/* AOSP AlarmManager.setTimeZone(): empty is ignored, an unknown zone is rejected (target SDK M and later), then
	 * AlarmManagerService enforces android.permission.SET_TIME_ZONE (signature|privileged) */
	public void setTimeZone(String timeZone) {
		if (android.text.TextUtils.isEmpty(timeZone))
			return;
		if (!java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(timeZone))
			throw new IllegalArgumentException("Timezone: " + timeZone + " is not an Olson ID");
		throw new SecurityException("setTimeZone: Neither user " + android.os.Process.myUid() + " nor current process has android.permission.SET_TIME_ZONE.");
	}

	public void setInexactRepeating(int type, long triggerTime, long interval, PendingIntent operation) {
		Slog.i(TAG, "setInexactRepeating(" + type + ", " + triggerTime + ", " + interval + ", " + operation + ") called");
		schedule(type, triggerTime, Math.max(MIN_INTERVAL, interval), false, operation);
	}

	public void setExact(int type, long triggerTime, PendingIntent operation) {
		Slog.i(TAG, "setExact(" + type + ", " + triggerTime + ", " + operation + ") called");
		schedule(type, triggerTime, 0, true, operation);
	}

	public void set(int type, long triggerTime, PendingIntent operation) {
		Slog.i(TAG, "set(" + type + ", " + triggerTime + ", " + operation + ") called");
		/* exact up to Android 4.3 */
		schedule(type, triggerTime, 0, ATLLoadedApp.getPrimaryApplication().getApplication().getApplicationInfo().targetSdkVersion < 19, operation);
	}

	public void setExactAndAllowWhileIdle(int type, long triggerAtMillis, PendingIntent operation) {
		setExact(type, triggerAtMillis, operation);
	}

	/* AOSP setAlarmClock(): an exact RTC_WAKEUP alarm at the trigger time that the system also reports as the
	 * user's next alarm (getNextAlarmClock()) */
	public void setAlarmClock(AlarmClockInfo info, PendingIntent operation) {
		Slog.i(TAG, "setAlarmClock(" + info.getTriggerTime() + ", " + operation + ") called");
		schedule(RTC_WAKEUP, info.getTriggerTime(), 0, true, operation).clock = info;
	}

	/* AOSP getNextAlarmClock(): the alarm clock that goes off next; the other apps' are not known to ATL */
	public AlarmClockInfo getNextAlarmClock() {
		synchronized (sAlarms) {
			AlarmClockInfo next = null;
			for (Alarm alarm : sAlarms.values())
				if (alarm.clock != null && (next == null || alarm.clock.getTriggerTime() < next.getTriggerTime()))
					next = alarm.clock;
			return next;
		}
	}

	/* AOSP setWindow(): delivered somewhere in [windowStartMillis, windowStartMillis + windowLengthMillis];
	 * the start is the earliest delivery, taken here */
	public void setWindow(int type, long windowStartMillis, long windowLengthMillis, PendingIntent operation) {
		setExact(type, windowStartMillis, operation);
	}

	public void setAndAllowWhileIdle(int type, long triggerAtMillis, PendingIntent operation) {
		setExact(type, triggerAtMillis, operation);
	}

	public boolean canScheduleExactAlarms() {
		return true;
	}

	public static class AlarmClockInfo implements Parcelable {
		private long mTriggerTime;
		private PendingIntent mPendingIntent;
		public AlarmClockInfo(long triggerTime, PendingIntent showIntent) {
			mTriggerTime = triggerTime;
			mPendingIntent = showIntent;
		}

		public long getTriggerTime() {
			return mTriggerTime;
		}

		public PendingIntent getShowIntent() {
			return mPendingIntent;
		}
	}

	public static interface OnAlarmListener {
		void onAlarm();
	}
}
