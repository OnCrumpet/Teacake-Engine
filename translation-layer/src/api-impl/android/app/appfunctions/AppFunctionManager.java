package android.app.appfunctions;

import android.annotation.NonNull;
import android.os.OutcomeReceiver;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;

/* API 36. The functions an app offers to assistants. ATL has no assistant that could call them, so executeAppFunction()
 * is left out; what the app switches on and off is kept while it runs. */
public final class AppFunctionManager {
	public static final int APP_FUNCTION_STATE_DEFAULT = 0;
	public static final int APP_FUNCTION_STATE_ENABLED = 1;
	public static final int APP_FUNCTION_STATE_DISABLED = 2;

	private final Map<String, Integer> states = new HashMap<>();

	/** @hide */
	public AppFunctionManager() {
	}

	public void isAppFunctionEnabled(@NonNull String functionIdentifier, @NonNull String targetPackage, @NonNull Executor executor,
	                                 @NonNull OutcomeReceiver<Boolean, Exception> callback) {
		isAppFunctionEnabled(functionIdentifier, executor, callback);
	}

	public void isAppFunctionEnabled(@NonNull String functionIdentifier, @NonNull Executor executor,
	                                 @NonNull OutcomeReceiver<Boolean, Exception> callback) {
		Objects.requireNonNull(functionIdentifier);
		Objects.requireNonNull(callback);
		Integer state;
		synchronized (states) {
			state = states.get(functionIdentifier);
		}
		boolean enabled = state == null || state != APP_FUNCTION_STATE_DISABLED;
		executor.execute(() -> callback.onResult(enabled));
	}

	public void setAppFunctionEnabled(@NonNull String functionIdentifier, int newEnabledState, @NonNull Executor executor,
	                                  @NonNull OutcomeReceiver<Void, Exception> callback) {
		Objects.requireNonNull(functionIdentifier);
		Objects.requireNonNull(callback);
		synchronized (states) {
			states.put(functionIdentifier, newEnabledState);
		}
		executor.execute(() -> callback.onResult(null));
	}
}
