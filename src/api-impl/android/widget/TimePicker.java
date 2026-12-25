package android.widget;

import android.R;
import android.content.Context;
import android.os.Parcel;
import android.os.Parcelable;
import android.text.format.DateFormat;
import android.util.AttributeSet;
import android.view.Gravity;
import java.text.DateFormatSymbols;
import java.util.Calendar;

/* AOSP TimePicker with android:timePickerMode="spinner" (TimePickerSpinnerDelegate): wheels for the hour, the minute
 * and, without the 24 hour view, the half of the day. The clock face of the other mode is not drawn. */
public class TimePicker extends FrameLayout {

	private static final int HOURS_IN_HALF_DAY = 12;

	private final NumberPicker mHourSpinner;
	private final NumberPicker mMinuteSpinner;
	private final NumberPicker mAmPmSpinner;

	private int mHour, mMinute;
	private boolean mIs24HourView;
	private OnTimeChangedListener mOnTimeChangedListener;

	public interface OnTimeChangedListener {
		void onTimeChanged(TimePicker view, int hourOfDay, int minute);
	}

	public TimePicker(Context context) {
		this(context, null);
	}

	public TimePicker(Context context, AttributeSet attrs) {
		this(context, attrs, R.attr.timePickerStyle);
	}

	public TimePicker(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public TimePicker(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
		if (getImportantForAutofill() == IMPORTANT_FOR_AUTOFILL_AUTO)
			setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_YES);

		LinearLayout row = new LinearLayout(context);
		row.setGravity(Gravity.CENTER);
		int gap = (int)(8 * context.getResources().getDisplayMetrics().density);

		mHourSpinner = new NumberPicker(context);
		mHourSpinner.setOnLongPressUpdateInterval(100);
		mHourSpinner.setContentDescription(context.getString(com.android.internal.R.string.time_picker_hour_label));
		mHourSpinner.setOnValueChangedListener(new NumberPicker.OnValueChangeListener() {
			@Override
			public void onValueChange(NumberPicker picker, int oldVal, int newVal) {
				/* 11 -> 12 and back goes to the other half of the day */
				boolean pm = mHour >= HOURS_IN_HALF_DAY;
				if (!mIs24HourView && (oldVal == 11 && newVal == 12 || oldVal == 12 && newVal == 11))
					pm = !pm;
				changed(mIs24HourView ? newVal : newVal % HOURS_IN_HALF_DAY + (pm ? HOURS_IN_HALF_DAY : 0), mMinute);
			}
		});

		TextView divider = new TextView(context);
		divider.setText(":");
		divider.setPadding(gap, 0, gap, 0);

		mMinuteSpinner = new NumberPicker(context);
		mMinuteSpinner.setMinValue(0);
		mMinuteSpinner.setMaxValue(59);
		mMinuteSpinner.setOnLongPressUpdateInterval(100);
		mMinuteSpinner.setFormatter(NumberPicker.getTwoDigitFormatter());
		mMinuteSpinner.setContentDescription(context.getString(com.android.internal.R.string.time_picker_minute_label));
		mMinuteSpinner.setOnValueChangedListener(new NumberPicker.OnValueChangeListener() {
			@Override
			public void onValueChange(NumberPicker picker, int oldVal, int newVal) {
				/* past the full hour the hour follows */
				int hour = mHour;
				if (oldVal == 59 && newVal == 0)
					hour = (hour + 1) % 24;
				else if (oldVal == 0 && newVal == 59)
					hour = (hour + 23) % 24;
				changed(hour, newVal);
			}
		});

		mAmPmSpinner = new NumberPicker(context);
		mAmPmSpinner.setMinValue(0);
		mAmPmSpinner.setMaxValue(1);
		mAmPmSpinner.setDisplayedValues(new DateFormatSymbols().getAmPmStrings());
		mAmPmSpinner.setOnValueChangedListener(new NumberPicker.OnValueChangeListener() {
			@Override
			public void onValueChange(NumberPicker picker, int oldVal, int newVal) {
				picker.requestFocus();
				changed(mHour % HOURS_IN_HALF_DAY + newVal * HOURS_IN_HALF_DAY, mMinute);
			}
		});

		row.addView(mHourSpinner);
		row.addView(divider);
		row.addView(mMinuteSpinner);
		LinearLayout.LayoutParams amPm = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
		/* some languages write the half of the day first, as in AOSP's isAmPmAtStart() */
		boolean amPmAtStart = DateFormat.getBestDateTimePattern(context.getResources().getConfiguration().locale, "hm").startsWith("a");
		if (amPmAtStart)
			amPm.setMarginEnd(gap);
		else
			amPm.setMarginStart(gap);
		row.addView(mAmPmSpinner, amPmAtStart ? 0 : -1, amPm);
		addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

		Calendar now = Calendar.getInstance();
		mHour = now.get(Calendar.HOUR_OF_DAY);
		mMinute = now.get(Calendar.MINUTE);
		showHourRange();
		show();
	}

	private void showHourRange() {
		mHourSpinner.setFormatter(mIs24HourView ? NumberPicker.getTwoDigitFormatter() : null);
		if (mIs24HourView) {
			mHourSpinner.setMinValue(0);
			mHourSpinner.setMaxValue(23);
		} else {
			mHourSpinner.setMaxValue(12);
			mHourSpinner.setMinValue(1);
		}
		mAmPmSpinner.setVisibility(mIs24HourView ? GONE : VISIBLE);
	}

	private void show() {
		int half = mHour % HOURS_IN_HALF_DAY;
		mHourSpinner.setValue(mIs24HourView ? mHour : half == 0 ? HOURS_IN_HALF_DAY : half);
		mMinuteSpinner.setValue(mMinute);
		mAmPmSpinner.setValue(mHour / HOURS_IN_HALF_DAY);
	}

	private void changed(int hour, int minute) {
		if (hour == mHour && minute == mMinute)
			return;
		mHour = hour;
		mMinute = minute;
		show();
		if (mOnTimeChangedListener != null)
			mOnTimeChangedListener.onTimeChanged(this, mHour, mMinute);
	}

	public void setHour(int hour) {
		changed(Math.max(0, Math.min(23, hour)), mMinute);
	}

	public int getHour() {
		return mHour;
	}

	public void setMinute(int minute) {
		changed(mHour, Math.max(0, Math.min(59, minute)));
	}

	public int getMinute() {
		return mMinute;
	}

	public void setCurrentHour(Integer currentHour) {
		setHour(currentHour);
	}

	public Integer getCurrentHour() {
		return getHour();
	}

	public void setCurrentMinute(Integer currentMinute) {
		setMinute(currentMinute);
	}

	public Integer getCurrentMinute() {
		return getMinute();
	}

	public void setIs24HourView(Boolean is24HourView) {
		if (is24HourView == null || is24HourView == mIs24HourView)
			return;
		mIs24HourView = is24HourView;
		showHourRange();
		show();
	}

	public boolean is24HourView() {
		return mIs24HourView;
	}

	public void setOnTimeChangedListener(OnTimeChangedListener onTimeChangedListener) {
		mOnTimeChangedListener = onTimeChangedListener;
	}

	@Override
	public void setEnabled(boolean enabled) {
		super.setEnabled(enabled);
		mHourSpinner.setEnabled(enabled);
		mMinuteSpinner.setEnabled(enabled);
		mAmPmSpinner.setEnabled(enabled);
	}

	@Override
	public int getBaseline() {
		return mHourSpinner.getBaseline();
	}

	/* a value that is being typed is taken over */
	public boolean validateInput() {
		mHourSpinner.clearFocus();
		mMinuteSpinner.clearFocus();
		mAmPmSpinner.clearFocus();
		return true;
	}

	@Override
	protected Parcelable onSaveInstanceState() {
		return new SavedState(super.onSaveInstanceState(), mHour, mMinute);
	}

	@Override
	protected void onRestoreInstanceState(Parcelable state) {
		if (!(state instanceof SavedState)) {
			super.onRestoreInstanceState(state);
			return;
		}
		SavedState saved = (SavedState)state;
		super.onRestoreInstanceState(saved.getSuperState());
		mHour = saved.hour;
		mMinute = saved.minute;
		show();
	}

	private static class SavedState extends BaseSavedState {
		final int hour, minute;

		SavedState(Parcelable superState, int hour, int minute) {
			super(superState);
			this.hour = hour;
			this.minute = minute;
		}

		SavedState(Parcel source) {
			super(source);
			hour = source.readInt();
			minute = source.readInt();
		}

		@Override
		public void writeToParcel(Parcel dest, int flags) {
			super.writeToParcel(dest, flags);
			dest.writeInt(hour);
			dest.writeInt(minute);
		}

		public static final Parcelable.Creator<SavedState> CREATOR = new Parcelable.Creator<SavedState>() {
			@Override
			public SavedState createFromParcel(Parcel source) {
				return new SavedState(source);
			}

			@Override
			public SavedState[] newArray(int size) {
				return new SavedState[size];
			}
		};
	}

	@Override
	public CharSequence getAccessibilityClassName() {
		return TimePicker.class.getName();
	}
}
