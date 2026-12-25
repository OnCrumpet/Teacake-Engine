package android.widget;

import android.content.Context;
import android.util.AttributeSet;

public class RadioButton extends CompoundButton {

	public RadioButton(Context context) {
		this(context, null);
	}

	public RadioButton(Context context, AttributeSet attrs) {
		this(context, attrs, com.android.internal.R.attr.radioButtonStyle);
	}

	public RadioButton(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public RadioButton(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
	}

	/** A checked radio button stays checked (AOSP). */
	@Override
	public void toggle() {
		if (!isChecked())
			super.toggle();
	}
}
