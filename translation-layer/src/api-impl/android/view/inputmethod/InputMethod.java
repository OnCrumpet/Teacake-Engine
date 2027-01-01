package android.view.inputmethod;

public interface InputMethod {
	// constants of API 36 that native code and reflection look up by name
	public static final String SERVICE_INTERFACE = "android.view.InputMethod";
	public static final String SERVICE_META_DATA = "android.view.im";

	public static final int SHOW_EXPLICIT = 0x00001;
	public static final int SHOW_FORCED = 0x00002;

	public interface SessionCallback {
		public void sessionCreated(InputMethodSession session);
	}
}
