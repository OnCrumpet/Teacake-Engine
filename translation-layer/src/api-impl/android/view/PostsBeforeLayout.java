package android.view;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * What is posted to the views of a dialog that is being shown waits for the dialog's first layout: on Android that is a
 * part of the traversal that attaches them, which runs before any message posted meanwhile, so apps read the size of the
 * views there. In ATL GTK lays the window out somewhat later.
 *
 * @hide
 */
public final class PostsBeforeLayout {
	/* a window that never gets a size must not hold anything back for good */
	private static final long LONGEST_MS = 500;

	/* by decor view; empty nearly always */
	private static final HashMap<View, ArrayList<Runnable>> waiting = new HashMap<>();
	private static volatile boolean any;

	/** the window of this decor view is about to be laid out for the first time */
	public static void hold(View decor) {
		synchronized (waiting) {
			if (waiting.putIfAbsent(decor, new ArrayList<>()) != null)
				return;
			any = true;
		}
		new Handler(Looper.getMainLooper()).postDelayed(() -> release(decor), LONGEST_MS);
	}

	/** it has its size, or is gone */
	public static void release(View decor) {
		if (!any)
			return;
		synchronized (waiting) {
			ArrayList<Runnable> actions = waiting.remove(decor);
			any = !waiting.isEmpty();
			if (actions != null) {
				for (Runnable action : actions)
					decor.getHandler().post(action);
			}
		}
	}

	static boolean add(View view, Runnable action) {
		if (!any)
			return false;
		synchronized (waiting) {
			ArrayList<Runnable> actions = waiting.get(view.getRootView());
			return actions != null && actions.add(action);
		}
	}

	static void remove(View view, Runnable action) {
		if (!any)
			return;
		synchronized (waiting) {
			ArrayList<Runnable> actions = waiting.get(view.getRootView());
			if (actions != null)
				actions.removeIf(a -> a == action);
		}
	}
}
