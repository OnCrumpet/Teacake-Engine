package android.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;

/**
 * What {@link TextView#setError} shows: the sign in the field and, while the field has the focus, the text below it
 * (AOSP Editor.showError(), ErrorPopup and the drawable indicator_input_error).
 */
class ErrorPopup {
	private static final int RED = 0xffd32f2f;

	private final PopupWindow popup;

	ErrorPopup(TextView field, CharSequence error) {
		Context context = field.getContext();
		TextView message = new TextView(context);
		message.setText(error);
		message.setTextColor(Color.WHITE);
		message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
		int side = dp(context, 12), above = dp(context, 8);
		message.setPadding(side, above, side, above);
		GradientDrawable background = new GradientDrawable();
		background.setColor(0xff323232);
		background.setCornerRadius(dp(context, 4));
		message.setBackground(background);
		// AOSP: as wide as the text, up to 240 dp
		message.measure(View.MeasureSpec.makeMeasureSpec(dp(context, 240), View.MeasureSpec.AT_MOST),
		                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		popup = new PopupWindow(message, message.getMeasuredWidth(), message.getMeasuredHeight());
		popup.setFocusable(false);
		popup.setTouchable(false);
		boolean rtl = field.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
		popup.showAsDropDown(field, rtl ? 0 : Math.max(0, field.getWidth() - message.getMeasuredWidth()), 0);
	}

	void dismiss() {
		popup.dismiss();
	}

	private static int dp(Context context, float dp) {
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics()));
	}

	static Drawable icon(Context context) {
		Drawable icon = new Icon(dp(context, 24));
		icon.setBounds(0, 0, icon.getIntrinsicWidth(), icon.getIntrinsicHeight());
		return icon;
	}

	private static class Icon extends Drawable {
		private final int size;
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

		Icon(int size) {
			this.size = size;
		}

		@Override
		public void draw(Canvas canvas) {
			float unit = getBounds().width() / 24f, x = getBounds().exactCenterX(), y = getBounds().exactCenterY();
			paint.setColor(RED);
			canvas.drawCircle(x, y, 10 * unit, paint);
			paint.setColor(Color.WHITE);
			canvas.drawRect(x - unit, y - 5 * unit, x + unit, y + unit, paint);
			canvas.drawRect(x - unit, y + 3 * unit, x + unit, y + 5 * unit, paint);
		}

		@Override
		public int getIntrinsicWidth() {
			return size;
		}

		@Override
		public int getIntrinsicHeight() {
			return size;
		}

		@Override
		public void setAlpha(int alpha) {}

		@Override
		public void setColorFilter(android.graphics.ColorFilter filter) {}

		@Override
		public int getOpacity() {
			return PixelFormat.TRANSLUCENT;
		}
	}
}
