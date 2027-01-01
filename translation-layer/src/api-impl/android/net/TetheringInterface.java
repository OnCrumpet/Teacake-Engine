package android.net;

import android.net.wifi.SoftApConfiguration;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.Objects;

/** AOSP TetheringInterface: an interface that shares the connection */
public final class TetheringInterface implements Parcelable {
	private final int mType;
	private final String mInterface;
	private final SoftApConfiguration mSoftApConfig;

	public TetheringInterface(int type, String iface, SoftApConfiguration softApConfig) {
		mType = type;
		mInterface = Objects.requireNonNull(iface);
		mSoftApConfig = softApConfig;
	}

	public int getType() {
		return mType;
	}

	public String getInterface() {
		return mInterface;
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
		dest.writeString(mInterface);
		dest.writeParcelable(mSoftApConfig, flags);
	}

	public static final Creator<TetheringInterface> CREATOR = new Creator<TetheringInterface>() {
		@Override
		public TetheringInterface createFromParcel(Parcel in) {
			return new TetheringInterface(in.readInt(), in.readString(), (SoftApConfiguration)in.readParcelable(SoftApConfiguration.class.getClassLoader()));
		}

		@Override
		public TetheringInterface[] newArray(int size) {
			return new TetheringInterface[size];
		}
	};

	@Override
	public int hashCode() {
		return Objects.hash(mType, mInterface, mSoftApConfig);
	}

	@Override
	public boolean equals(Object obj) {
		if (!(obj instanceof TetheringInterface))
			return false;
		TetheringInterface other = (TetheringInterface)obj;
		return mType == other.mType && mInterface.equals(other.mInterface) && Objects.equals(mSoftApConfig, other.mSoftApConfig);
	}

	@Override
	public String toString() {
		return "TetheringInterface {mType=" + mType + ", mInterface=" + mInterface + "}";
	}
}
