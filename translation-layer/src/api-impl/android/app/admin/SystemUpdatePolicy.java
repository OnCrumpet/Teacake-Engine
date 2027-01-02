package android.app.admin;

/** When a managed device installs updates of its system; nothing manages the one here, so there is never one. */
public class SystemUpdatePolicy {
	public static final int TYPE_INSTALL_AUTOMATIC = 1;
	public static final int TYPE_INSTALL_WINDOWED = 2;
	public static final int TYPE_POSTPONE = 3;

	private final int type;

	private SystemUpdatePolicy(int type) {
		this.type = type;
	}

	public static SystemUpdatePolicy createAutomaticInstallPolicy() {
		return new SystemUpdatePolicy(TYPE_INSTALL_AUTOMATIC);
	}

	public static SystemUpdatePolicy createPostponeInstallPolicy() {
		return new SystemUpdatePolicy(TYPE_POSTPONE);
	}

	public int getPolicyType() {
		return type;
	}

	public int getInstallWindowStart() {
		return -1;
	}

	public int getInstallWindowEnd() {
		return -1;
	}

	public java.util.List<FreezePeriod> getFreezePeriods() {
		return java.util.Collections.emptyList();
	}
}
