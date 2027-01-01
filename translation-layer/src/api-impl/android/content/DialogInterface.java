package android.content;

import android.atl.annotation.Export;
import android.view.KeyEvent;

public interface DialogInterface {
	// constants of API 36 that native code and reflection look up by name
	public static final int BUTTON1 = -1;
	public static final int BUTTON2 = -2;
	public static final int BUTTON3 = -3;

	/** The identifier for the positive button. */
	int BUTTON_POSITIVE = -1;
	/** The identifier for the negative button. */
	int BUTTON_NEGATIVE = -2;
	/** The identifier for the neutral button. */
	int BUTTON_NEUTRAL = -3;

	@Export
	public void dismiss();

	public void cancel();

	public interface OnDismissListener {
		void onDismiss(DialogInterface dialog);
	}
	public interface OnClickListener {
		@Export
		void onClick(DialogInterface dialog, int which);
	}
	public interface OnShowListener {
		void onShow(DialogInterface dialog);
	}
	public interface OnCancelListener {
		void onCancel(DialogInterface dialog);
	}
	public interface OnMultiChoiceClickListener {
		void onClick(DialogInterface dialog, int which, boolean isChecked);
	}
	public interface OnKeyListener {
		boolean onKey(DialogInterface dialog, int keyCode, KeyEvent event);
	}
}
