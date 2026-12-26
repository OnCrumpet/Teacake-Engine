package android.app;

import android.os.Bundle;
import java.util.HashMap;

/** AOSP ActivityGroup: a screen that contains and runs other activities, see {@link LocalActivityManager} */
@Deprecated
public class ActivityGroup extends Activity {
	private static final String STATES_KEY = "android:states";

	protected LocalActivityManager mLocalActivityManager;

	public ActivityGroup() {
		this(true);
	}

	public ActivityGroup(boolean singleActivityMode) {
		mLocalActivityManager = new LocalActivityManager(this, singleActivityMode);
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		mLocalActivityManager.dispatchCreate(savedInstanceState != null ? savedInstanceState.getBundle(STATES_KEY) : null);
	}

	@Override
	protected void onResume() {
		super.onResume();
		mLocalActivityManager.dispatchResume();
	}

	@Override
	protected void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		Bundle state = mLocalActivityManager.saveInstanceState();
		if (state != null)
			outState.putBundle(STATES_KEY, state);
	}

	@Override
	protected void onPause() {
		super.onPause();
		mLocalActivityManager.dispatchPause(isFinishing());
	}

	@Override
	protected void onStop() {
		super.onStop();
		mLocalActivityManager.dispatchStop();
	}

	@Override
	protected void onDestroy() {
		super.onDestroy();
		mLocalActivityManager.dispatchDestroy(isFinishing());
	}

	@Override
	HashMap<String, Object> onRetainNonConfigurationChildInstances() {
		return mLocalActivityManager.dispatchRetainNonConfigurationInstance();
	}

	/* AOSP: the Back key goes to the focused view and so to the activity it is in; here Back comes to the activity with
	 * the window */
	@Override
	public void onBackPressed() {
		Activity child = getCurrentActivity();
		if (child != null)
			child.onBackPressed();
		else
			super.onBackPressed();
	}

	public Activity getCurrentActivity() {
		return mLocalActivityManager.getCurrentActivity();
	}

	public final LocalActivityManager getLocalActivityManager() {
		return mLocalActivityManager;
	}
}
