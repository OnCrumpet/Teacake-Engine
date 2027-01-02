package android.widget;

import android.app.Notification;
import android.app.NotificationManager;
import android.atl.SystemDialogContext;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.WindowManagerImpl;
import java.util.ArrayList;

public class Toast {
	private final Context mContext;
	private CharSequence text;
	private int mDuration;
	private View mNextView;
	private int mGravity = android.view.Gravity.CENTER_HORIZONTAL | android.view.Gravity.BOTTOM;
	private static final int UNSET = Integer.MIN_VALUE;
	private int mX, mY = UNSET;
	private float mHorizontalMargin, mVerticalMargin;

	public static final int LENGTH_SHORT = 0;
	public static final int LENGTH_LONG = 1;

	public Toast(Context context) {
		mContext = context;
	}

	public static Toast makeText(Context context, int resId, int duration) {
		return makeText(context, context.getString(resId), duration);
	}

	public static Toast makeText(Context context, CharSequence text, int duration) {
		Toast toast = new Toast(context);
		/* AOSP: getView() of a text toast is null only for apps that target Android 11 or newer (CityZen counts on it) */
		if (context.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.R)
			toast.mNextView = textView(context, text);
		else
			toast.text = text;
		toast.mDuration = duration;
		return toast;
	}

	private static View textView(Context context, CharSequence text) {
		View view = LayoutInflater.from(new SystemDialogContext(context)).inflate(LayoutInflater.TOAST_LAYOUT, null);
		((TextView)view.findViewById(android.R.id.message)).setText(text);
		view.setElevation(4 * context.getResources().getDisplayMetrics().density);
		return view;
	}

	/* As on AOSP one toast shows after the other, over the page and without taking a touch. Only while no window of
	 * the app is on the screen does a text become a notification of the desktop. */
	private static final ArrayList<Toast> sQueue = new ArrayList<>();
	private static final int FADE = 150;
	private FrameLayout mLayer;
	private int mNotification;
	private final Runnable mHide = this::hide;

	private static Handler sHandler;

	private static synchronized Handler handler() {
		if (sHandler == null)
			sHandler = new Handler(Looper.getMainLooper());
		return sHandler;
	}

	public void show() {
		if (mNextView == null && text == null)
			throw new IllegalStateException("You must either set a text or a view");
		handler().post(() -> {
			if (sQueue.contains(this)) {
				/* AOSP: showing it again renews its time */
				if (sQueue.get(0) == this) {
					handler().removeCallbacks(mHide);
					handler().postDelayed(mHide, time());
				}
				return;
			}
			sQueue.add(this);
			if (sQueue.size() == 1)
				display();
		});
	}

	private long time() {
		return mDuration == LENGTH_LONG ? 3500 : 2000;
	}

	private void display() {
		if (WindowManagerImpl.isAppVisible())
			displayInWindow();
		else
			displayAsNotification();
		CharSequence message = message();
		NotificationManager.setLastWords(mContext, message != null ? message.toString() : null);
		handler().postDelayed(mHide, time());
		for (Callback callback : callbacks())
			callback.onToastShown();
	}

	private void displayInWindow() {
		View view = mNextView != null ? mNextView : textView(mContext, text);
		if (view.getParent() instanceof ViewGroup)
			((ViewGroup)view.getParent()).removeView(view);
		ViewGroup.LayoutParams size = view.getLayoutParams();
		FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size != null ? size.width : ViewGroup.LayoutParams.WRAP_CONTENT,
		                                                               size != null ? size.height : ViewGroup.LayoutParams.WRAP_CONTENT, mGravity);
		float density = mContext.getResources().getDisplayMetrics().density;
		int side = (int)(16 * density);
		int y = mY != UNSET ? mY : (int)(48 * density);
		params.setMargins(side, side, side, side);
		if ((mGravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP)
			params.topMargin = Math.max(y, 0);
		else if ((mGravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM)
			params.bottomMargin = Math.max(y, 0);
		else
			view.setTranslationY(mY != UNSET ? mY : 0);
		mLayer = new FrameLayout(mContext.getApplicationContext() != null ? mContext.getApplicationContext() : mContext);
		mLayer.addView(view, params);
		WindowManager.LayoutParams window = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
		                                                                   WindowManager.LayoutParams.TYPE_APPLICATION,
		                                                                   WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
		                                                                   PixelFormat.TRANSLUCENT);
		windowManager().addView(mLayer, window);
		mLayer.setAlpha(0);
		mLayer.animate().alpha(1).setDuration(FADE);
	}

	private WindowManager windowManager() {
		return (WindowManager)mContext.getSystemService(Context.WINDOW_SERVICE);
	}

	private CharSequence message() {
		if (text != null)
			return text;
		TextView found = mNextView.findViewById(android.R.id.message);
		return found != null ? found.getText() : firstText(mNextView);
	}

	private void displayAsNotification() {
		CharSequence message = message();
		if (message == null)
			return;
		mNotification = hashCode();
		((NotificationManager)mContext.getSystemService(Context.NOTIFICATION_SERVICE)).notify(mNotification, new Notification.Builder(mContext).setContentText(message).build());
	}

	private static CharSequence firstText(View view) {
		if (view instanceof TextView)
			return ((TextView)view).getText();
		CharSequence found = null;
		if (view instanceof ViewGroup) {
			for (int i = 0; found == null && i < ((ViewGroup)view).getChildCount(); i++)
				found = firstText(((ViewGroup)view).getChildAt(i));
		}
		return found;
	}

	private void hide() {
		if (mLayer != null) {
			mLayer.animate().alpha(0).setDuration(FADE);
			handler().postDelayed(this::remove, FADE);
		} else {
			remove();
		}
	}

	private void remove() {
		if (sQueue.isEmpty() || sQueue.get(0) != this)
			return;
		if (mLayer != null) {
			mLayer.animate().cancel();
			windowManager().removeView(mLayer);
			mLayer.removeAllViews();
			mLayer = null;
		}
		if (mNotification != 0) {
			((NotificationManager)mContext.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(mNotification);
			mNotification = 0;
		}
		sQueue.remove(0);
		for (Callback callback : callbacks())
			callback.onToastHidden();
		if (!sQueue.isEmpty())
			sQueue.get(0).display();
	}

	/** AOSP Toast.cancel(): hides the toast if it is showing, or does not show it if it isn't yet */
	public void cancel() {
		handler().post(() -> {
			if (!sQueue.isEmpty() && sQueue.get(0) == this) {
				handler().removeCallbacks(mHide);
				remove();
			} else {
				sQueue.remove(this);
			}
		});
	}

	private ArrayList<Callback> callbacks() {
		synchronized (mCallbacks) {
			return new ArrayList<>(mCallbacks);
		}
	}

	/* AOSP Toast: the accessors keep what the app sets */
	public void setView(View view) { mNextView = view; }
	public View getView() { return mNextView; }
	public void setDuration(int duration) { mDuration = duration; }
	public int getDuration() { return mDuration; }
	public void setText(int resId) { setText(mContext.getText(resId)); }
	public void setText(CharSequence s) {
		if (mNextView == null) {
			text = s;
			return;
		}
		TextView message = mNextView.findViewById(android.R.id.message);
		if (message == null)
			throw new RuntimeException("This Toast was not created with Toast.makeText()");
		message.setText(s);
	}
	public void setMargin(float horizontalMargin, float verticalMargin) { mHorizontalMargin = horizontalMargin; mVerticalMargin = verticalMargin; }
	public float getHorizontalMargin() { return mHorizontalMargin; }
	public float getVerticalMargin() { return mVerticalMargin; }
	public void setGravity(int gravity, int xOffset, int yOffset) { mGravity = gravity; mX = xOffset; mY = yOffset; }
	public int getGravity() { return mGravity; }
	public int getXOffset() { return mX; }
	public int getYOffset() { return mY != UNSET ? mY : (int)(48 * mContext.getResources().getDisplayMetrics().density); }

	/* AOSP Toast.Callback/addCallback()/removeCallback(): told when the toast is shown and when it is hidden (after the time or by cancel()) */
	public static class Callback {
		public void onToastShown() {}
		public void onToastHidden() {}
	}

	private final ArrayList<Callback> mCallbacks = new ArrayList<>();

	public void addCallback(Callback callback) {
		if (callback == null)
			throw new NullPointerException("callback is null");
		synchronized (mCallbacks) {
			mCallbacks.add(callback);
		}
	}

	public void removeCallback(Callback callback) {
		synchronized (mCallbacks) {
			mCallbacks.remove(callback);
		}
	}
}
