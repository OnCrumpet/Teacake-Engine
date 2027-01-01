package android.view;

import android.content.ClipData;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.drawable.BitmapDrawable;
import android.widget.FrameLayout;

/**
 * A drag that a view started with {@link View#startDragAndDrop}, inside the window of the view. It plays the part of
 * AOSP's window manager (DragState, DragDropController): from the start on the pointer that is down belongs to the
 * drag, the views get ACTION_CANCEL and then DragEvents, and the drag's shadow follows the pointer. The shadow is a
 * view on top of the others, which GTK moves without drawing anything anew.
 */
class WindowDrag {
	private final Window window;
	private final ViewGroup decor;
	private final ClipData data;
	private final Object localState;
	private final float shadowAlpha;
	private final Point touch = new Point();
	private View shadow;
	private float x, y;
	private boolean started, over;

	WindowDrag(Window window, ViewGroup decor, ClipData data, Object localState, int flags, float x, float y) {
		this.window = window;
		this.decor = decor;
		this.data = data;
		this.localState = localState;
		this.x = x;
		this.y = y;
		// AOSP DragState.DRAG_SHADOW_ALPHA_TRANSPARENT
		shadowAlpha = (flags & View.DRAG_FLAG_OPAQUE) != 0 ? 1 : .7071f;
	}

	void setShadow(View.DragShadowBuilder builder) {
		Point size = new Point();
		builder.onProvideShadowMetrics(size, touch);
		if (size.x < 0 || size.y < 0 || touch.x < 0 || touch.y < 0)
			throw new IllegalStateException("Drag shadow dimensions must not be negative");
		removeShadow();
		if (size.x == 0 || size.y == 0)
			return;
		Bitmap bitmap = Bitmap.createBitmap(size.x, size.y, Bitmap.Config.ARGB_8888);
		builder.onDrawShadow(new Canvas(bitmap));
		shadow = new View(decor.getContext());
		shadow.setBackground(new BitmapDrawable(decor.getResources(), bitmap));
		shadow.setAlpha(shadowAlpha);
		decor.addView(shadow, new FrameLayout.LayoutParams(size.x, size.y, Gravity.LEFT | Gravity.TOP));
		moveShadow();
	}

	private void moveShadow() {
		if (shadow != null) {
			shadow.setTranslationX(x - touch.x - decor.getPaddingLeft());
			shadow.setTranslationY(y - touch.y - decor.getPaddingTop());
		}
	}

	private void removeShadow() {
		if (shadow != null)
			decor.removeView(shadow);
		shadow = null;
	}

	/* The app hears of the drag after startDragAndDrop() has returned, as on Android */
	void start() {
		if (started || over)
			return;
		started = true;
		MotionEvent cancel = MotionEvent.obtain(android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(),
		                                        MotionEvent.ACTION_CANCEL, x, y, 0);
		window.dispatchToCallback(cancel);
		cancel.recycle();
		View.sCurrentDragView = null;
		send(DragEvent.ACTION_DRAG_STARTED, false);
	}

	boolean onTouch(MotionEvent event) {
		start();
		x = event.getX();
		y = event.getY();
		switch (event.getActionMasked()) {
			case MotionEvent.ACTION_MOVE:
				moveShadow();
				send(DragEvent.ACTION_DRAG_LOCATION, false);
				break;
			case MotionEvent.ACTION_UP:
				send(DragEvent.ACTION_DRAG_LOCATION, false); // the view under the pointer now is the one that gets the drop
				end(View.sCurrentDragView != null && send(DragEvent.ACTION_DROP, false));
				break;
			case MotionEvent.ACTION_CANCEL:
			case MotionEvent.ACTION_DOWN: // the end of the gesture never came
				end(false);
				break;
		}
		return true;
	}

	void end(boolean result) {
		if (over)
			return;
		over = true;
		window.drag = null;
		removeShadow();
		if (started) {
			send(DragEvent.ACTION_DRAG_ENDED, result);
			View.sCurrentDragView = null;
		}
	}

	private boolean send(int action, boolean result) {
		if (over && action != DragEvent.ACTION_DRAG_ENDED)
			return false;
		boolean place = action != DragEvent.ACTION_DRAG_ENDED;
		DragEvent event = DragEvent.obtain(action, place ? x : 0, place ? y : 0, touch.x, touch.y, localState,
		                                   data != null && place ? data.getDescription() : null,
		                                   action == DragEvent.ACTION_DROP ? data : null, null, null, result);
		boolean taken = decor.dispatchDragEvent(event);
		if (action == DragEvent.ACTION_DRAG_LOCATION && !event.mEventHandlerWasCalled)
			View.setDragFocus(null, event);
		event.recycle();
		return taken;
	}
}
