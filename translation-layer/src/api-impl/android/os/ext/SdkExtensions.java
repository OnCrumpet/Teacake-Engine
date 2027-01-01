package android.os.ext;

public class SdkExtensions {
	// constants of API 36 that native code and reflection look up by name
	public static final int AD_SERVICES = 0x000f4240;

	public static int getExtensionVersion(int extension) {
		return 0;
	}

	/* ATL reports no extension (getExtensionVersion() is 0 for all), so the map of the versions is empty
	 * (SdkExtensions source not available locally) */
	public static java.util.Map<Integer, Integer> getAllExtensionVersions() {
		return java.util.Collections.emptyMap();
	}
}
