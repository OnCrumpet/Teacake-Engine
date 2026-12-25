package android.view;

import android.os.Handler;
import android.os.Looper;

/* AOSP InputQueue: the events of a window whose owner took them with Window.takeInputQueue(). They wait in a native
 * queue (libandroid, AInputQueue) for a thread of the app. */
public final class InputQueue {
	private final long native_ptr;
	private final Window window;

	InputQueue(Window window) {
		this.window = window;
		native_ptr = nativeInit();
	}

	public long getNativePtr() {
		return native_ptr;
	}

	/* as ViewRootImpl.NativePreImeInputStage, the window's views do not see the event before the app finished it */
	void send(InputEvent event) {
		nativeSend(native_ptr, event, event instanceof KeyEvent);
	}

	/* called from AInputQueue_finishEvent() on the app's thread */
	private void onKeyUnhandled(KeyEvent event) {
		new Handler(Looper.getMainLooper()).post(() -> window.onInputQueueKeyUnhandled(event));
	}

	private native long nativeInit();
	private static native void nativeSend(long ptr, InputEvent event, boolean isKey);

	public static interface Callback {
		/**
		 * Called when the given InputQueue is now associated with the
		 * thread making this call, so it can start receiving events from it.
		 */
		void onInputQueueCreated(InputQueue queue);

		/**
		 * Called when the given InputQueue is no longer associated with
		 * the thread and thus not dispatching events.
		 */
		void onInputQueueDestroyed(InputQueue queue);
	}
}
