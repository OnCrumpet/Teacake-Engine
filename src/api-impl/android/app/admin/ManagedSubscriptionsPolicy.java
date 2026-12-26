package android.app.admin;

import android.os.Parcel;
import android.os.Parcelable;

/** Which phone contracts a work profile manages (API 34). */
public final class ManagedSubscriptionsPolicy implements Parcelable {
	public static final int TYPE_ALL_PERSONAL_SUBSCRIPTIONS = 0;
	public static final int TYPE_ALL_MANAGED_SUBSCRIPTIONS = 1;

	private final int policyType;

	public ManagedSubscriptionsPolicy(int policyType) {
		if (policyType != TYPE_ALL_PERSONAL_SUBSCRIPTIONS && policyType != TYPE_ALL_MANAGED_SUBSCRIPTIONS)
			throw new IllegalArgumentException("Invalid policy type");
		this.policyType = policyType;
	}

	public int getPolicyType() { return policyType; }

	@Override
	public boolean equals(Object other) {
		return other instanceof ManagedSubscriptionsPolicy && ((ManagedSubscriptionsPolicy)other).policyType == policyType;
	}
	@Override
	public int hashCode() { return policyType + 31; }
	@Override
	public String toString() { return "ManagedSubscriptionsPolicy (type: " + policyType + ")"; }

	@Override
	public int describeContents() { return 0; }
	@Override
	public void writeToParcel(Parcel dest, int flags) { dest.writeInt(policyType); }

	public static final Parcelable.Creator<ManagedSubscriptionsPolicy> CREATOR = new Parcelable.Creator<ManagedSubscriptionsPolicy>() {
		@Override
		public ManagedSubscriptionsPolicy createFromParcel(Parcel source) { return new ManagedSubscriptionsPolicy(source.readInt()); }
		@Override
		public ManagedSubscriptionsPolicy[] newArray(int size) { return new ManagedSubscriptionsPolicy[size]; }
	};
}
