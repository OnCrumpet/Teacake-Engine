package android.view;

import java.util.HashMap;

/* Compose lets only fingers scroll lists, turn pages and pull to refresh: on Android hardly anybody has a mouse, and
 * one has a wheel. Here most people have nothing else, and the wheel neither refreshes nor turns pages. So a drag of
 * the primary button that nothing in a ComposeView takes becomes the same drag of a finger, from its start. Selecting
 * text, sliders and whatever else knows the mouse take it before, and a click stays one of the mouse. */
final class MouseSwipe {
	private static final HashMap<Class<?>, Boolean> sCompose = new HashMap<>();

	private static View sView;        // the ComposeView where the button is held, while it may become or is a finger
	private static MotionEvent sDown; // until it is one

	/* AndroidComposeView, by the methods of View that it overrides: most apps are built with other class names */
	private static boolean isCompose(View view) {
		Class<?> c = view.getClass();
		if (c.getSuperclass() != ViewGroup.class)
			return false;
		Boolean known = sCompose.get(c);
		if (known == null) {
			try {
				c.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
				c.getDeclaredMethod("dispatchHoverEvent", MotionEvent.class);
				c.getDeclaredMethod("onCheckIsTextEditor");
				c.getDeclaredMethod("onProvideAutofillVirtualStructure", ViewStructure.class, int.class);
				known = true;
			} catch (NoSuchMethodException | NoClassDefFoundError e) {
				known = false;
			}
			sCompose.put(c, known);
		}
		return known;
	}

	private static void forget() {
		if (sDown != null)
			sDown.recycle();
		sDown = null;
		sView = null;
	}

	private static boolean asFinger(View view, MotionEvent event) {
		MotionEvent finger = MotionEvent.obtain(event);
		finger.buttonState = 0;
		finger.actionButton = 0;
		finger.setSource(InputDevice.SOURCE_TOUCHSCREEN);
		boolean handled = view.dispatchTouchEvent(finger);
		finger.recycle();
		return handled;
	}

	/* view.dispatchTouchEvent(event); the event is in the view's coordinates */
	static boolean dispatch(ViewGroup parent, View view, MotionEvent event) {
		int action = event.getActionMasked();
		if (action == MotionEvent.ACTION_DOWN) {
			forget();
			if (event.getSource() == InputDevice.SOURCE_MOUSE && event.getButtonState() == MotionEvent.BUTTON_PRIMARY && isCompose(view)
			    && view.embeddedViewAt(event.getX(), event.getY()) == null) {
				sView = view;
				sDown = MotionEvent.obtain(event);
			}
			return view.dispatchTouchEvent(event);
		}
		if (view != sView)
			return view.dispatchTouchEvent(event);
		boolean finger = sDown == null;
		if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
			forget();
		if (finger)
			return asFinger(view, event);
		boolean handled = view.dispatchTouchEvent(event);
		if (sView != view || sDown == null || action != MotionEvent.ACTION_MOVE)
			return handled;
		if (parent.disallowIntercept || event.getButtonState() != MotionEvent.BUTTON_PRIMARY) { // ComposeView: «anyMovementConsumed»
			forget();
			return handled;
		}
		int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
		if (Math.hypot(event.getX() - sDown.getX(), event.getY() - sDown.getY()) <= slop)
			return handled;
		MotionEvent cancel = MotionEvent.obtainNoHistory(event), down = sDown;
		cancel.setAction(MotionEvent.ACTION_CANCEL);
		view.dispatchTouchEvent(cancel);
		cancel.recycle();
		sDown = null;
		asFinger(view, down);
		down.recycle();
		return asFinger(view, event);
	}
}
