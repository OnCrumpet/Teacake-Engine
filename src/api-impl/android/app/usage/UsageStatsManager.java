package android.app.usage;

import java.util.Collections;
import java.util.List;

public class UsageStatsManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String EXTRA_EVENT_ACTION = "android.app.usage.extra.EVENT_ACTION";
	public static final String EXTRA_EVENT_CATEGORY = "android.app.usage.extra.EVENT_CATEGORY";

	/* AOSP UsageStatsManager standby buckets */
	public static final int STANDBY_BUCKET_EXEMPTED = 5;
	public static final int STANDBY_BUCKET_ACTIVE = 10;
	public static final int STANDBY_BUCKET_WORKING_SET = 20;
	public static final int STANDBY_BUCKET_FREQUENT = 30;
	public static final int STANDBY_BUCKET_RARE = 40;
	public static final int STANDBY_BUCKET_RESTRICTED = 45;
	public static final int STANDBY_BUCKET_NEVER = 50;

	/* AOSP asks AppStandbyController; an app ATL runs is in use, which is the active bucket */
	public int getAppStandbyBucket() {
		return STANDBY_BUCKET_ACTIVE;
	}

	/* AOSP's UsageStatsService records the activities of all apps; here only the app's own activities since its start
	 * are known (Activity reports them). An app that may read the usage always finds at least itself on Android */
	private static final int MAX_EVENTS = 1000;
	private static final java.util.ArrayDeque<UsageEvents.Event> sEvents = new java.util.ArrayDeque<>();

	/** @hide the ActivityTaskManager's report of an activity (UsageStatsManagerInternal.reportEvent()) */
	public static void reportEvent(android.app.Activity activity, int type) {
		long now = System.currentTimeMillis();
		synchronized (sEvents) {
			/* until its first window the desktop was in front, as the launcher is on Android; apps rely on
			 * at least one finished use (usageDirect) */
			if (sEvents.isEmpty()) {
				long start = now - (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime());
				addDesktopEvent(UsageEvents.Event.ACTIVITY_RESUMED, Math.min(start, now - 1));
				addDesktopEvent(UsageEvents.Event.ACTIVITY_PAUSED, now);
			}
		}
		UsageEvents.Event event = new UsageEvents.Event(type, now);
		event.mPackage = event.mTaskRootPackage = activity.getPackageName();
		event.mClass = event.mTaskRootClass = activity.getClass().getName();
		event.mInstanceId = System.identityHashCode(activity);
		synchronized (sEvents) {
			if (sEvents.size() == MAX_EVENTS)
				sEvents.removeFirst();
			sEvents.addLast(event);
		}
	}

	private static void addDesktopEvent(int type, long time) {
		UsageEvents.Event event = new UsageEvents.Event(type, time);
		event.mPackage = event.mTaskRootPackage = "android";
		event.mClass = event.mTaskRootClass = "android.app.Activity";
		sEvents.addLast(event);
	}

	private static UsageEvents events(long beginTime, long endTime) {
		java.util.ArrayList<UsageEvents.Event> events = new java.util.ArrayList<>();
		synchronized (sEvents) {
			for (UsageEvents.Event event : sEvents) {
				if (event.mTimeStamp >= beginTime && event.mTimeStamp < endTime)
					events.add(event);
			}
		}
		return new UsageEvents(events, null);
	}

	public static final int INTERVAL_DAILY = 0;
	public static final int INTERVAL_WEEKLY = 1;
	public static final int INTERVAL_MONTHLY = 2;
	public static final int INTERVAL_YEARLY = 3;
	public static final int INTERVAL_BEST = 4;

	public List<UsageStats> queryUsageStats(int intervalType, long beginTime, long endTime) {
		return Collections.emptyList();
	}

	public UsageEvents queryEvents(long beginTime, long endTime) {
		return events(beginTime, endTime);
	}

	public UsageEvents queryEvents(UsageEventsQuery query) {
		return events(query.getBeginTimeMillis(), query.getEndTimeMillis());
	}

	public UsageEvents queryEventsForSelf(long beginTime, long endTime) {
		return events(beginTime, endTime);
	}

	/* AOSP: the service's answer, false when it has none (an app ATL runs is in use) */
	public boolean isAppInactive(String packageName) {
		return false;
	}

	/* AOSP: one entry per package */
	public java.util.Map<String, UsageStats> queryAndAggregateUsageStats(long beginTime, long endTime) {
		java.util.Map<String, UsageStats> aggregated = new android.util.ArrayMap<>();
		List<UsageStats> stats = queryUsageStats(INTERVAL_BEST, beginTime, endTime);
		if (stats != null) {
			for (UsageStats stat : stats)
				aggregated.putIfAbsent(stat.getPackageName(), stat);
		}
		return aggregated;
	}
}
