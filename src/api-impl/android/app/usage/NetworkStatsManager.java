package android.app.usage;

import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.RemoteException;

/* AOSP asks the network statistics service, which counts the traffic of each app. Nothing counts it here, so every
 * valid query has an empty answer and no threshold is ever reached. */
public class NetworkStatsManager {
	public static final int CALLBACK_LIMIT_REACHED = 0;
	public static final int CALLBACK_RELEASED = 1;

	/* AOSP createTemplate(): other types throw IllegalArgumentException, which the summary queries turn into null */
	private static boolean isValidType(int networkType) {
		return networkType == ConnectivityManager.TYPE_MOBILE || networkType == ConnectivityManager.TYPE_WIFI;
	}

	private static NetworkStats emptyDetails(int networkType) {
		if (!isValidType(networkType))
			throw new IllegalArgumentException("Cannot create template for network type " + networkType);
		return new NetworkStats();
	}

	public NetworkStats.Bucket querySummaryForDevice(int networkType, String subscriberId, long startTime, long endTime)
	    throws SecurityException, RemoteException {
		return isValidType(networkType) ? new NetworkStats.Bucket(startTime, endTime) : null;
	}

	public NetworkStats.Bucket querySummaryForUser(int networkType, String subscriberId, long startTime, long endTime)
	    throws SecurityException, RemoteException {
		return isValidType(networkType) ? new NetworkStats.Bucket(startTime, endTime) : null;
	}

	public NetworkStats querySummary(int networkType, String subscriberId, long startTime, long endTime)
	    throws SecurityException, RemoteException {
		return isValidType(networkType) ? new NetworkStats() : null;
	}

	public NetworkStats queryDetails(int networkType, String subscriberId, long startTime, long endTime)
	    throws SecurityException, RemoteException {
		return isValidType(networkType) ? new NetworkStats() : null;
	}

	public NetworkStats queryDetailsForUid(int networkType, String subscriberId, long startTime, long endTime, int uid)
	    throws SecurityException {
		return emptyDetails(networkType);
	}

	public NetworkStats queryDetailsForUidTag(int networkType, String subscriberId, long startTime, long endTime, int uid,
	                                          int tag) throws SecurityException {
		return emptyDetails(networkType);
	}

	public NetworkStats queryDetailsForUidTagState(int networkType, String subscriberId, long startTime, long endTime,
	                                               int uid, int tag, int state) throws SecurityException {
		return emptyDetails(networkType);
	}

	public void registerUsageCallback(int networkType, String subscriberId, long thresholdBytes, UsageCallback callback) {}

	public void registerUsageCallback(int networkType, String subscriberId, long thresholdBytes, UsageCallback callback,
	                                  Handler handler) {}

	public void unregisterUsageCallback(UsageCallback callback) {}

	public abstract static class UsageCallback {
		public abstract void onThresholdReached(int networkType, String subscriberId);
	}
}
