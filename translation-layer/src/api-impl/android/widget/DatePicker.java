package android.widget;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.AttributeSet;
import android.util.SparseArray;
import android.view.View;
import java.util.Calendar;

/**
 * AOSP DatePicker: a calendar, or three wheels for the day, the month and the year (android:datePickerMode="spinner"),
 * which may have a calendar beside them.
 */
public class DatePicker extends FrameLayout {
	/** Presentation mode for the Holo-style date picker that uses a set of {@link NumberPicker}s. */
	public static final int MODE_SPINNER = 1;

	/** Presentation mode for the Material-style date picker that uses a calendar. */
	public static final int MODE_CALENDAR = 2;

	private final DatePickerDelegate mDelegate;
	private final int mMode;

	public interface OnDateChangedListener {
		void onDateChanged(DatePicker view, int year, int monthOfYear, int dayOfMonth);
	}

	interface DatePickerDelegate {
		void init(int year, int monthOfYear, int dayOfMonth, OnDateChangedListener listener);
		void setOnDateChangedListener(OnDateChangedListener listener);
		void updateDate(int year, int month, int dayOfMonth);
		int getYear();
		int getMonth();
		int getDayOfMonth();
		void setFirstDayOfWeek(int firstDayOfWeek);
		int getFirstDayOfWeek();
		void setMinDate(long minDate);
		long getMinDate();
		void setMaxDate(long maxDate);
		long getMaxDate();
		void setEnabled(boolean enabled);
		boolean isEnabled();
		CalendarView getCalendarView();
		void setCalendarViewShown(boolean shown);
		boolean getCalendarViewShown();
		void setSpinnersShown(boolean shown);
		boolean getSpinnersShown();
	}

	public DatePicker(Context context) {
		this(context, null);
	}

	public DatePicker(Context context, AttributeSet attrs) {
		this(context, attrs, com.android.internal.R.attr.datePickerStyle);
	}

	public DatePicker(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public DatePicker(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
		if (getImportantForAutofill() == IMPORTANT_FOR_AUTOFILL_AUTO)
			setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_YES);

		final TypedArray a = context.obtainStyledAttributes(attrs, com.android.internal.R.styleable.DatePicker, defStyleAttr, defStyleRes);
		final boolean isDialogMode = a.getBoolean(com.android.internal.R.styleable.DatePicker_dialogMode, false);
		final int requestedMode = a.getInt(com.android.internal.R.styleable.DatePicker_datePickerMode, MODE_SPINNER);
		a.recycle();

		if (requestedMode == MODE_CALENDAR && isDialogMode) {
			// You want MODE_CALENDAR? YOU CAN'T HANDLE MODE_CALENDAR! Well, maybe you can depending on your screen size.
			mMode = context.getResources().getInteger(com.android.internal.R.integer.date_picker_mode);
		} else {
			mMode = requestedMode;
		}

		if (mMode == MODE_CALENDAR) {
			final DatePickerCalendarDelegate calendar = new DatePickerCalendarDelegate(this, context);
			addView(calendar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
			mDelegate = calendar;
		} else {
			mDelegate = new DatePickerSpinnerDelegate(this, context, attrs, defStyleAttr, defStyleRes);
		}
	}

	/** @hide */
	public int getMode() {
		return mMode;
	}

	public void init(int year, int monthOfYear, int dayOfMonth, OnDateChangedListener listener) {
		mDelegate.init(year, monthOfYear, dayOfMonth, listener);
	}

	public void setOnDateChangedListener(OnDateChangedListener listener) {
		mDelegate.setOnDateChangedListener(listener);
	}

	public void updateDate(int year, int month, int dayOfMonth) {
		mDelegate.updateDate(year, month, dayOfMonth);
	}

	public int getYear() {
		return mDelegate.getYear();
	}

	public int getMonth() {
		return mDelegate.getMonth();
	}

	public int getDayOfMonth() {
		return mDelegate.getDayOfMonth();
	}

	public void setMinDate(long minDate) {
		mDelegate.setMinDate(minDate);
	}

	public long getMinDate() {
		return mDelegate.getMinDate();
	}

	public void setMaxDate(long maxDate) {
		mDelegate.setMaxDate(maxDate);
	}

	public long getMaxDate() {
		return mDelegate.getMaxDate();
	}

	public void setFirstDayOfWeek(int firstDayOfWeek) {
		mDelegate.setFirstDayOfWeek(firstDayOfWeek);
	}

	public int getFirstDayOfWeek() {
		return mDelegate.getFirstDayOfWeek();
	}

	@Override
	public void setEnabled(boolean enabled) {
		if (mDelegate.isEnabled() == enabled)
			return;
		super.setEnabled(enabled);
		mDelegate.setEnabled(enabled);
	}

	@Override
	public boolean isEnabled() {
		return mDelegate.isEnabled();
	}

	@Deprecated
	public CalendarView getCalendarView() {
		return mDelegate.getCalendarView();
	}

	@Deprecated
	public void setCalendarViewShown(boolean shown) {
		mDelegate.setCalendarViewShown(shown);
	}

	@Deprecated
	public boolean getCalendarViewShown() {
		return mDelegate.getCalendarViewShown();
	}

	@Deprecated
	public void setSpinnersShown(boolean shown) {
		mDelegate.setSpinnersShown(shown);
	}

	@Deprecated
	public boolean getSpinnersShown() {
		return mDelegate.getSpinnersShown();
	}

	@Override
	public CharSequence getAccessibilityClassName() {
		return DatePicker.class.getName();
	}

	// Override so we are in complete control of save / restore for this widget.
	@Override
	protected void dispatchRestoreInstanceState(SparseArray<Parcelable> container) {
		dispatchThawSelfOnly(container);
	}

	@Override
	protected void dispatchSaveInstanceState(SparseArray<Parcelable> container) {
		dispatchFreezeSelfOnly(container);
	}

	@Override
	protected Parcelable onSaveInstanceState() {
		return new SavedState(super.onSaveInstanceState(), getYear(), getMonth(), getDayOfMonth());
	}

	@Override
	protected void onRestoreInstanceState(Parcelable state) {
		SavedState ss = (SavedState)state;
		super.onRestoreInstanceState(ss.getSuperState());
		mDelegate.updateDate(ss.year, ss.month, ss.day);
	}

	private static class SavedState extends BaseSavedState {
		final int year, month, day;

		SavedState(Parcelable superState, int year, int month, int day) {
			super(superState);
			this.year = year;
			this.month = month;
			this.day = day;
		}

		SavedState(Parcel source) {
			super(source);
			year = source.readInt();
			month = source.readInt();
			day = source.readInt();
		}

		@Override
		public void writeToParcel(Parcel dest, int flags) {
			super.writeToParcel(dest, flags);
			dest.writeInt(year);
			dest.writeInt(month);
			dest.writeInt(day);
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
}
