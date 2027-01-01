package android.app;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.util.Log;
import android.view.Window;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * AOSP LocalActivityManager: activities that run inside the window of another one, usually in its tabs. Each has a Window
 * without a GtkWindow (its container is the parent's), whose decor view the parent puts among its own views.
 */
@Deprecated
public class LocalActivityManager {
	private static final String TAG = "LocalActivityManager";

	static final int RESTORED = 0;     // State restored, but no startActivity().
	static final int INITIALIZING = 1; // Ready to launch (after startActivity()).
	static final int CREATED = 2;      // Created, not started or resumed.
	static final int STARTED = 3;      // Created and started, not resumed.
	static final int RESUMED = 4;      // Created started and resumed.
	static final int DESTROYED = 5;    // No longer with us.

	private static class LocalActivityRecord {
		LocalActivityRecord(String _id, Intent _intent) {
			id = _id;
			intent = _intent;
		}

		final String id;
		Intent intent;
		ActivityInfo activityInfo;
		Activity activity;
		Window window;
		Bundle instanceState;
		int curState = RESTORED;
	}

	private final Activity mParent;
	private LocalActivityRecord mResumed;
	private final Map<String, LocalActivityRecord> mActivities = new HashMap<String, LocalActivityRecord>();
	private final ArrayList<LocalActivityRecord> mActivityArray = new ArrayList<LocalActivityRecord>();
	private boolean mSingleMode;
	private int mCurState = INITIALIZING;

	/**
	 * @param parent the activity that holds the others
	 * @param singleMode whether at most one of them is resumed at a time
	 */
	public LocalActivityManager(Activity parent, boolean singleMode) {
		mParent = parent;
		mSingleMode = singleMode;
	}

	private ActivityInfo resolveActivityInfo(Intent intent) {
		ActivityInfo info = intent.resolveActivityInfo(mParent.getPackageManager(), 0);
		if (info == null)
			throw new ActivityNotFoundException("Unable to find activity for " + intent);
		return info;
	}

	private void launch(LocalActivityRecord r) {
		if (r.activityInfo == null)
			r.activityInfo = resolveActivityInfo(r.intent);
		Intent intent = new Intent(r.intent);
		intent.setClassName(r.activityInfo.packageName, r.activityInfo.name);
		try {
			r.activity = Activity.createChild(mParent, intent);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException("Unable to instantiate activity " + intent.getComponent(), e);
		}
		HashMap<String, Object> retained = mParent.getLastNonConfigurationChildInstances();
		if (retained != null)
			r.activity.setLastNonConfigurationInstance(retained.get(r.id));
		r.window = r.activity.getWindow();
		Bundle state = r.instanceState;
		r.instanceState = null;
		r.activity.performCreate(state);
		r.activity.performStart();
		r.curState = STARTED;
	}

	private void moveToState(LocalActivityRecord r, int desiredState) {
		if (r.curState == RESTORED || r.curState == DESTROYED)
			return; // startActivity() has not yet been called, so nothing to do.

		if (r.curState == INITIALIZING) {
			launch(r);
			if (desiredState == RESUMED) {
				r.activity.performResume();
				r.curState = RESUMED;
			}
			// Don't do anything more here: if this is being done as part of onCreate() of the group, the activity
			// gets its state a little ahead of the group's, which catches up.
			return;
		}

		if (r.curState == CREATED && desiredState > CREATED) {
			r.activity.performRestart();
			r.curState = STARTED;
		}
		if (r.curState == STARTED && desiredState == RESUMED) {
			r.activity.performResume();
			r.instanceState = null;
			r.curState = RESUMED;
		}
		if (r.curState == RESUMED && desiredState < RESUMED) {
			performPause(r);
			r.curState = STARTED;
		}
		if (r.curState == STARTED && desiredState == CREATED) {
			r.activity.performStop(false);
			r.curState = CREATED;
		}
	}

	private void performPause(LocalActivityRecord r) {
		if (r.instanceState == null)
			r.instanceState = r.activity.performSaveInstanceState();
		r.activity.performPause();
	}

	/**
	 * Starts an activity in the group, or gives a running one of the same id the new intent.
	 *
	 * @return the window of the activity, whose decor view the caller shows
	 */
	public Window startActivity(String id, Intent intent) {
		if (mCurState == INITIALIZING)
			throw new IllegalStateException("Activities can't be added until the containing group has been created.");

		boolean adding = false;
		boolean sameIntent = false;
		ActivityInfo aInfo = null;

		LocalActivityRecord r = mActivities.get(id);
		if (r == null) {
			r = new LocalActivityRecord(id, intent);
			adding = true;
		} else if (r.intent != null) {
			sameIntent = r.intent.filterEquals(intent);
			if (sameIntent)
				aInfo = r.activityInfo;
		}
		if (aInfo == null)
			aInfo = resolveActivityInfo(intent);

		// Pause the currently running activity if only a single activity is allowed to be running at a time.
		if (mSingleMode && mResumed != null && mResumed != r && mCurState == RESUMED)
			moveToState(mResumed, STARTED);

		if (adding) {
			mActivities.put(id, r);
			mActivityArray.add(r);
		} else if (r.activityInfo != null) {
			// If the new activity is the same as the current one, then we may be able to reuse it.
			if (aInfo == r.activityInfo || (aInfo.name.equals(r.activityInfo.name) && aInfo.packageName.equals(r.activityInfo.packageName))) {
				boolean newIntent = aInfo.launchMode != ActivityInfo.LAUNCH_MULTIPLE || (intent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0;
				if (newIntent || sameIntent && (intent.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) == 0) {
					if (newIntent && r.activity != null)
						r.activity.onNewIntent(intent);
					r.intent = intent;
					moveToState(r, mCurState);
					if (mSingleMode)
						mResumed = r;
					return r.window;
				}
			}
			// The new activity is different than the current one, or it is a multiple launch activity
			performDestroy(r, true);
		}

		r.intent = intent;
		r.curState = INITIALIZING;
		r.activityInfo = aInfo;
		moveToState(r, mCurState);

		if (mSingleMode)
			mResumed = r;
		return r.window;
	}

	private Window performDestroy(LocalActivityRecord r, boolean finish) {
		Window win = r.window;
		if (r.activity != null) {
			if (r.curState == RESUMED)
				performPause(r);
			if (r.curState == RESUMED || r.curState == STARTED)
				r.activity.performStop(false);
			r.activity.performDestroy();
		}
		r.activity = null;
		r.window = null;
		if (finish)
			r.instanceState = null;
		r.curState = DESTROYED;
		return win;
	}

	public Window destroyActivity(String id, boolean finish) {
		LocalActivityRecord r = mActivities.get(id);
		if (r == null)
			return null;
		Window win = performDestroy(r, finish);
		if (finish) {
			mActivities.remove(id);
			mActivityArray.remove(r);
		}
		return win;
	}

	public Activity getCurrentActivity() {
		return mResumed != null ? mResumed.activity : null;
	}

	public String getCurrentId() {
		return mResumed != null ? mResumed.id : null;
	}

	public Activity getActivity(String id) {
		LocalActivityRecord r = mActivities.get(id);
		return r != null ? r.activity : null;
	}

	public void dispatchCreate(Bundle state) {
		if (state != null) {
			for (String id : state.keySet()) {
				try {
					Bundle astate = state.getBundle(id);
					LocalActivityRecord r = mActivities.get(id);
					if (r != null) {
						r.instanceState = astate;
					} else {
						r = new LocalActivityRecord(id, null);
						r.instanceState = astate;
						mActivities.put(id, r);
						mActivityArray.add(r);
					}
				} catch (Exception e) {
					// Recover from -all- app errors.
					Log.e(TAG, "Exception thrown when restoring LocalActivityManager state", e);
				}
			}
		}
		mCurState = CREATED;
	}

	public Bundle saveInstanceState() {
		Bundle state = null;
		for (LocalActivityRecord r : mActivityArray) {
			if (state == null)
				state = new Bundle();
			// save the state now, if we don't already have it or the activity is currently resumed
			if ((r.instanceState != null || r.curState == RESUMED) && r.activity != null)
				r.instanceState = r.activity.performSaveInstanceState();
			if (r.instanceState != null)
				state.putBundle(r.id, r.instanceState);
		}
		return state;
	}

	public void dispatchResume() {
		mCurState = RESUMED;
		if (mSingleMode) {
			if (mResumed != null)
				moveToState(mResumed, RESUMED);
		} else {
			for (int i = 0; i < mActivityArray.size(); i++)
				moveToState(mActivityArray.get(i), RESUMED);
		}
	}

	public void dispatchPause(boolean finishing) {
		mCurState = STARTED;
		if (mSingleMode) {
			if (mResumed != null)
				moveToState(mResumed, STARTED);
		} else {
			for (int i = 0; i < mActivityArray.size(); i++) {
				LocalActivityRecord r = mActivityArray.get(i);
				if (r.curState == RESUMED)
					moveToState(r, STARTED);
			}
		}
	}

	public void dispatchStop() {
		mCurState = CREATED;
		for (int i = 0; i < mActivityArray.size(); i++)
			moveToState(mActivityArray.get(i), CREATED);
	}

	/** @hide */
	public HashMap<String, Object> dispatchRetainNonConfigurationInstance() {
		HashMap<String, Object> instanceMap = null;
		for (LocalActivityRecord r : mActivityArray) {
			Object instance = r.activity != null ? r.activity.onRetainNonConfigurationInstance() : null;
			if (instance != null) {
				if (instanceMap == null)
					instanceMap = new HashMap<String, Object>();
				instanceMap.put(r.id, instance);
			}
		}
		return instanceMap;
	}

	public void removeAllActivities() {
		dispatchDestroy(true);
	}

	public void dispatchDestroy(boolean finishing) {
		for (int i = 0; i < mActivityArray.size(); i++)
			performDestroy(mActivityArray.get(i), finishing);
		mActivities.clear();
		mActivityArray.clear();
	}
}
