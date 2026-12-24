package android.view.autofill;

import android.graphics.Rect;
import android.view.View;

/* ATL has no autofill service: the session calls of the app do nothing, as with autofill disabled */
public class AutofillManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String EXTRA_ASSIST_STRUCTURE = "android.view.autofill.extra.ASSIST_STRUCTURE";
	public static final String EXTRA_AUTHENTICATION_RESULT = "android.view.autofill.extra.AUTHENTICATION_RESULT";
	public static final String EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET = "android.view.autofill.extra.AUTHENTICATION_RESULT_EPHEMERAL_DATASET";
	public static final String EXTRA_CLIENT_STATE = "android.view.autofill.extra.CLIENT_STATE";
	public static final String EXTRA_INLINE_SUGGESTIONS_REQUEST = "android.view.autofill.extra.INLINE_SUGGESTIONS_REQUEST";


	public static abstract class AutofillCallback {
		public static final int EVENT_INPUT_SHOWN = 1;
		public static final int EVENT_INPUT_HIDDEN = 2;
		public static final int EVENT_INPUT_UNAVAILABLE = 3;

		public void onAutofillEvent(View view, int event) {}

		public void onAutofillEvent(View view, int virtualId, int event) {}
	}

	public interface AutofillClient {}

	public void registerCallback(AutofillCallback callback) {}

	public void unregisterCallback(AutofillCallback callback) {}

	public void notifyViewEntered(View view, int id, Rect bounds) {}

	public void notifyViewEntered(View view) {}

	public void notifyViewExited(View view) {}

	public void notifyValueChanged(View view) {}

	public void notifyValueChanged(View view, int id, AutofillValue value) {}

	public void notifyViewExited(View view, int id) {}

	public void notifyViewVisibilityChanged(View view, boolean isVisible) {}

	public void notifyViewVisibilityChanged(View view, int virtualId, boolean isVisible) {}

	public void requestAutofill(View view) {}

	public void requestAutofill(View view, int virtualId, Rect absBounds) {}

	public void commit() {}

	public void cancel() {}

	public boolean isEnabled() {
		return false;
	}

	/* AOSP: no autofill service is enabled, as ATL has none */
	public boolean hasEnabledAutofillServices() {
		return false;
	}

	/* AOSP AutofillManager.disableAutofillServices(): nothing without the autofill feature */
	public void disableAutofillServices() {}

	/* AOSP AutofillManager.getAutofillServiceComponentName(): null without the autofill service */
	public android.content.ComponentName getAutofillServiceComponentName() {
		return null;
	}

	public boolean isAutofillSupported() {
		return false;
	}

	/* AOSP getNextAutofillId(): null when there is no AutofillClient, which ATL does not provide */
	public AutofillId getNextAutofillId() {
		return null;
	}

	/* AOSP AutofillManager.ANY_HINT (@hide) */
	public static final String ANY_HINT = "any";

	public void notifyVirtualViewsReady(View view, android.util.SparseArray<VirtualViewFillInfo> infos) {}

	/* AOSP: false when there is nothing to fill */
	public boolean showAutofillDialog(View view) {
		return false;
	}

	public boolean showAutofillDialog(View view, int virtualId) {
		return false;
	}
}
