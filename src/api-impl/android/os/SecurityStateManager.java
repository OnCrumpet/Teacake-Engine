package android.os;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/* AOSP SecurityStateManager with what SecurityStateManagerService answers; the system has no vendor part and no
 * packages with a patch level of their own */
public class SecurityStateManager {
	public static final String KEY_SYSTEM_SPL = "system_spl";
	public static final String KEY_VENDOR_SPL = "vendor_spl";
	public static final String KEY_KERNEL_VERSION = "kernel_version";

	private static final Pattern KERNEL_RELEASE_PATTERN = Pattern.compile("(\\d+\\.\\d+\\.\\d+)(.*)");

	/** @hide */
	public SecurityStateManager() {}

	public Bundle getGlobalSecurityState() {
		Bundle state = new Bundle();
		state.putString(KEY_SYSTEM_SPL, Build.VERSION.SECURITY_PATCH);
		state.putString(KEY_VENDOR_SPL, "");
		Matcher matcher = KERNEL_RELEASE_PATTERN.matcher(System.getProperty("os.version", ""));
		state.putString(KEY_KERNEL_VERSION, matcher.matches() ? matcher.group(1) : "");
		return state;
	}
}
