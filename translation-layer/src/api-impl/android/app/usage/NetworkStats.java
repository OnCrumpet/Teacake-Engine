package android.app.usage;

/* AOSP NetworkStats (modules/Connectivity framework-t). ATL has no INetworkStatsService, so the session is
 * empty: a summary with no entries. The enumeration methods follow AOSP's summary enumeration over it. */
public final class NetworkStats implements AutoCloseable {
	public static class Bucket {
		public static final int STATE_ALL = -1;
		public static final int STATE_DEFAULT = 0x1;
		public static final int STATE_FOREGROUND = 0x2;

		public static final int UID_ALL = -1;
		public static final int UID_REMOVED = -4;
		public static final int UID_TETHERING = -5;

		public static final int METERED_ALL = -1;
		public static final int METERED_NO = 0x1;
		public static final int METERED_YES = 0x2;

		public static final int ROAMING_ALL = -1;
		public static final int ROAMING_NO = 0x1;
		public static final int ROAMING_YES = 0x2;

		public static final int DEFAULT_NETWORK_ALL = -1;
		public static final int DEFAULT_NETWORK_NO = 0x1;
		public static final int DEFAULT_NETWORK_YES = 0x2;

		public static final int TAG_NONE = 0;

		private int uid;
		private int state;
		private int metered;
		private int roaming;
		private int defaultNetworkStatus;
		private long startTimeStamp;
		private long endTimeStamp;

		public Bucket() {
		}

		/* the summary of a whole device without any traffic */
		Bucket(long startTimeStamp, long endTimeStamp) {
			uid = UID_ALL;
			state = STATE_ALL;
			metered = METERED_ALL;
			roaming = ROAMING_ALL;
			defaultNetworkStatus = DEFAULT_NETWORK_ALL;
			this.startTimeStamp = startTimeStamp;
			this.endTimeStamp = endTimeStamp;
		}

		public int getUid() {
			return uid;
		}

		public int getTag() {
			return TAG_NONE;
		}

		public int getState() {
			return state;
		}

		public int getMetered() {
			return metered;
		}

		public int getRoaming() {
			return roaming;
		}

		public int getDefaultNetworkStatus() {
			return defaultNetworkStatus;
		}

		public long getStartTimeStamp() {
			return startTimeStamp;
		}

		public long getEndTimeStamp() {
			return endTimeStamp;
		}

		public long getRxBytes() {
			return 0;
		}

		public long getTxBytes() {
			return 0;
		}

		public long getRxPackets() {
			return 0;
		}

		public long getTxPackets() {
			return 0;
		}
	}

	/* AOSP: NetworkStats(...) opens a session and startSummaryEnumeration() fetches the summary; here it has no entries */
	NetworkStats() {
	}

	/* AOSP getNextBucket() -> getNextSummaryBucket(): false when the summary is exhausted (and for a null bucket) */
	public boolean getNextBucket(Bucket bucketOut) {
		return false;
	}

	/* AOSP hasNextBucket(): mEnumerationIndex < mSummary.size(), i.e. 0 < 0 */
	public boolean hasNextBucket() {
		return false;
	}

	/* AOSP close(): closes the session; there is none */
	@Override
	public void close() {
	}
}
