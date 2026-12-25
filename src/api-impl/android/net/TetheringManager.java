package android.net;

import android.net.wifi.SoftApConfiguration;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;

/** AOSP TetheringManager as on a device that cannot share its connection: the desktop does that, not an app */
public class TetheringManager {
	public static final int CONNECTIVITY_SCOPE_GLOBAL = 1;
	public static final int TETHERING_WIFI = 0;
	public static final int TETHER_ERROR_DHCPSERVER_ERROR = 12;
	public static final int TETHER_ERROR_DISABLE_FORWARDING_ERROR = 9;
	public static final int TETHER_ERROR_DUPLICATE_REQUEST = 18;
	public static final int TETHER_ERROR_ENABLE_FORWARDING_ERROR = 8;
	public static final int TETHER_ERROR_ENTITLEMENT_UNKNOWN = 13;
	public static final int TETHER_ERROR_IFACE_CFG_ERROR = 10;
	public static final int TETHER_ERROR_INTERNAL_ERROR = 5;
	public static final int TETHER_ERROR_NO_ACCESS_TETHERING_PERMISSION = 15;
	public static final int TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION = 14;
	public static final int TETHER_ERROR_NO_ERROR = 0;
	public static final int TETHER_ERROR_PROVISIONING_FAILED = 11;
	public static final int TETHER_ERROR_SERVICE_UNAVAIL = 2;
	public static final int TETHER_ERROR_TETHER_IFACE_ERROR = 6;
	public static final int TETHER_ERROR_UNAVAIL_IFACE = 4;
	public static final int TETHER_ERROR_UNKNOWN_IFACE = 1;
	public static final int TETHER_ERROR_UNKNOWN_REQUEST = 17;
	public static final int TETHER_ERROR_UNKNOWN_TYPE = 16;
	public static final int TETHER_ERROR_UNSUPPORTED = 3;
	public static final int TETHER_ERROR_UNTETHER_IFACE_ERROR = 7;

	public TetheringManager() {}

	public interface StartTetheringCallback {
		default void onTetheringStarted() {}
		default void onTetheringFailed(int error) {}
	}

	public interface StopTetheringCallback {
		default void onStopTetheringSucceeded() {}
		default void onStopTetheringFailed(int error) {}
	}

	public interface TetheringEventCallback {
		default void onTetheredInterfacesChanged(Set<TetheringInterface> interfaces) {}
		// the system API's, which apps with more rights implement
		default void onTetheringSupported(boolean supported) {}
	}

	public static final class TetheringRequest implements Parcelable {
		private final int mType;
		private final SoftApConfiguration mSoftApConfig;

		private TetheringRequest(int type, SoftApConfiguration softApConfig) {
			mType = type;
			mSoftApConfig = softApConfig;
		}

		public static class Builder {
			private final int mType;
			private SoftApConfiguration mSoftApConfig;

			public Builder(int type) {
				mType = type;
			}

			public Builder setSoftApConfiguration(SoftApConfiguration softApConfig) {
				if (mType != TETHERING_WIFI)
					throw new IllegalArgumentException("SoftApConfiguration can only be set if type is TETHERING_WIFI");
				mSoftApConfig = softApConfig;
				return this;
			}

			public TetheringRequest build() {
				return new TetheringRequest(mType, mSoftApConfig);
			}
		}

		public int getTetheringType() {
			return mType;
		}

		public SoftApConfiguration getSoftApConfiguration() {
			return mSoftApConfig;
		}

		@Override
		public int describeContents() {
			return 0;
		}

		@Override
		public void writeToParcel(Parcel dest, int flags) {
			dest.writeInt(mType);
			dest.writeParcelable(mSoftApConfig, flags);
		}

		public static final Creator<TetheringRequest> CREATOR = new Creator<TetheringRequest>() {
			@Override
			public TetheringRequest createFromParcel(Parcel in) {
				return new TetheringRequest(in.readInt(), (SoftApConfiguration)in.readParcelable(SoftApConfiguration.class.getClassLoader()));
			}

			@Override
			public TetheringRequest[] newArray(int size) {
				return new TetheringRequest[size];
			}
		};

		@Override
		public int hashCode() {
			return Objects.hash(mType, mSoftApConfig);
		}

		@Override
		public boolean equals(Object obj) {
			return obj instanceof TetheringRequest && mType == ((TetheringRequest)obj).mType && Objects.equals(mSoftApConfig, ((TetheringRequest)obj).mSoftApConfig);
		}

		@Override
		public String toString() {
			return "TetheringRequest [ type= " + mType + " ]";
		}
	}

	public void registerTetheringEventCallback(Executor executor, TetheringEventCallback callback) {
		Objects.requireNonNull(executor);
		Objects.requireNonNull(callback);
		executor.execute(() -> {
			callback.onTetheringSupported(false);
			callback.onTetheredInterfacesChanged(Collections.<TetheringInterface>emptySet());
		});
	}

	public void unregisterTetheringEventCallback(TetheringEventCallback callback) {}

	public void startTethering(TetheringRequest request, Executor executor, StartTetheringCallback callback) {
		executor.execute(() -> callback.onTetheringFailed(TETHER_ERROR_UNSUPPORTED));
	}

	public void startTethering(int type, Executor executor, StartTetheringCallback callback) {
		startTethering(new TetheringRequest.Builder(type).build(), executor, callback);
	}

	public void stopTethering(TetheringRequest request, Executor executor, StopTetheringCallback callback) {
		executor.execute(() -> callback.onStopTetheringFailed(TETHER_ERROR_UNKNOWN_REQUEST));
	}

	public void stopTethering(int type) {}
}
