package android.widget;

import android.content.Context;
import android.util.AttributeSet;

/* as in AOSP a TextView with a style of its own: background, gravity, clickable and focusable come from the theme */
public class Button extends TextView {

	public Button(Context context) {
		this(context, null);
	}

	/* AOSP: this(context, attrs, getButtonDefaultStyleAttr(context), getButtonDefaultStyleRes()), which are
	 * R.attr.buttonStyle and 0 except for the Material 3 style of Wear watches */
	public Button(Context context, AttributeSet attrs) {
		this(context, attrs, com.android.internal.R.attr.buttonStyle, 0);
	}

	public Button(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public Button(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
}
