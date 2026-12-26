package android.widget;

import android.atl.annotation.Export;
import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import java.util.Calendar;

/* the calendar of a DatePicker (AOSP DatePickerCalendarDelegate) and of a CalendarView: GTK's */
class DatePickerCalendarDelegate extends View implements DatePicker.DatePickerDelegate {

	private final DatePicker mDelegator; // null in a CalendarView

	private DatePicker.OnDateChangedListener on_date_changed_listener = null;

	/* AOSP DatePickerCalendarDelegate: DEFAULT_START_YEAR 1900-01-01 .. DEFAULT_END_YEAR 2100-12-31 */
	private final Calendar mMinDate = Calendar.getInstance();
	private final Calendar mMaxDate = Calendar.getInstance();
	{
		mMinDate.set(1900, Calendar.JANUARY, 1);
		mMaxDate.set(2100, Calendar.DECEMBER, 31);
	}

	DatePickerCalendarDelegate(DatePicker delegator, Context context) {
		super(context, null);
		mDelegator = delegator;
		/* the calendar has the colors of the desktop, which can be light where the app is dark */
		android.content.res.TypedArray a = context.obtainStyledAttributes(new int[] {android.R.attr.textColorPrimary});
		android.content.res.ColorStateList text = a.getColorStateList(0);
		a.recycle();
		if (text != null) {
			final boolean dark = android.graphics.Color.luminance(text.getDefaultColor()) > 0.5f;
			gtk(() -> nativeSetDark(widget, dark));
		}
	}

	private native void nativeSetDark(long widget, boolean dark);

	/* GTK draws the picker */
	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		if (gtkReady())
			native_measure(widget, widthMeasureSpec, heightMeasureSpec);
		else // GTK measures on the main thread only
			super.onMeasure(widthMeasureSpec, heightMeasureSpec);
	}

	private Calendar currentDate() {
		Calendar c = Calendar.getInstance();
		c.set(getYear(), getMonth(), getDayOfMonth());
		return c;
	}

	private static boolean sameDay(Calendar a, Calendar b) {
		return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
	}

	/* AOSP DatePickerCalendarDelegate.setMinDate(): a current date before the new minimum moves to it
	 * (AOSP also tells the listener; here that is left to updateDate() as for any other update); the GTK
	 * calendar itself has no range, so earlier days stay selectable */
	public void setMinDate(long minDate) {
		Calendar temp = Calendar.getInstance();
		temp.setTimeInMillis(minDate);
		if (sameDay(temp, mMinDate))
			return;
		if (currentDate().before(temp)) {
			updateDate(temp.get(Calendar.YEAR), temp.get(Calendar.MONTH), temp.get(Calendar.DAY_OF_MONTH));
		}
		mMinDate.setTimeInMillis(minDate);
	}

	public long getMinDate() {
		return mMinDate.getTimeInMillis();
	}

	/* AOSP DatePickerCalendarDelegate.setMaxDate(), as setMinDate() */
	public void setMaxDate(long maxDate) {
		Calendar temp = Calendar.getInstance();
		temp.setTimeInMillis(maxDate);
		if (sameDay(temp, mMaxDate))
			return;
		if (currentDate().after(temp)) {
			updateDate(temp.get(Calendar.YEAR), temp.get(Calendar.MONTH), temp.get(Calendar.DAY_OF_MONTH));
		}
		mMaxDate.setTimeInMillis(maxDate);
	}

	public long getMaxDate() {
		return mMaxDate.getTimeInMillis();
	}

	public void init(int year, int monthOfYear, int dayOfMonth, DatePicker.OnDateChangedListener listener) {
		updateDate(year, monthOfYear, dayOfMonth);
		setOnDateChangedListener(listener);
	}

	/* AOSP DatePickerCalendarDelegate.setFirstDayOfWeek()/getFirstDayOfWeek(): 0 means the first day of the locale; an invalid day
	 * of week is ignored. ATL's calendar does not draw the week header from it. */
	private int mFirstDayOfWeek = 0;

	public void setFirstDayOfWeek(int firstDayOfWeek) {
		if (firstDayOfWeek != 0 && (firstDayOfWeek < Calendar.SUNDAY || firstDayOfWeek > Calendar.SATURDAY)) {
			return;
		}
		mFirstDayOfWeek = firstDayOfWeek;
	}

	public int getFirstDayOfWeek() {
		if (mFirstDayOfWeek != 0) {
			return mFirstDayOfWeek;
		}
		return Calendar.getInstance(java.util.Locale.getDefault()).getFirstDayOfWeek();
	}

	public void setOnDateChangedListener(DatePicker.OnDateChangedListener onDateChangedListener) {
		gtk(() -> nativeSetOnDateChangedListener(widget));
		on_date_changed_listener = onDateChangedListener;
	}

	@Export
	private void onDateChange() {
		if (on_date_changed_listener != null) {
			on_date_changed_listener.onDateChanged(mDelegator, getYear(), getMonth(), getDayOfMonth());
		}
	}

	/* the date set last, for the getters off the main thread (the GtkCalendar starts at today) */
	private Calendar mDate;

	private Calendar javaDate() {
		return mDate != null ? mDate : Calendar.getInstance();
	}

	public int getYear() {
		return gtkReady() ? nativeGetYear(widget) : javaDate().get(Calendar.YEAR);
	}

	public int getMonth() {
		return gtkReady() ? nativeGetMonth(widget) : javaDate().get(Calendar.MONTH);
	}

	public int getDayOfMonth() {
		return gtkReady() ? nativeGetDay(widget) : javaDate().get(Calendar.DAY_OF_MONTH);
	}

	public void updateDate(int year, int month, int dayOfMonth) {
		mDate = Calendar.getInstance();
		mDate.set(year, month, dayOfMonth);
		gtk(() -> nativeUpdateDate(widget, year, month, dayOfMonth));
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
	protected native void nativeSetOnDateChangedListener(long widget);

	protected native int nativeGetYear(long widget);
	protected native int nativeGetMonth(long widget);
	protected native int nativeGetDay(long widget);

	protected native void nativeUpdateDate(long widget, int year, int month, int dayOfMonth);

	/* AOSP: the calendar shows no spinners and no calendar view beside it, so these do nothing */
	public void setCalendarViewShown(boolean shown) {}

	public boolean getCalendarViewShown() {
		return false;
	}

	public void setSpinnersShown(boolean shown) {}

	public boolean getSpinnersShown() {
		return false;
	}

	public CalendarView getCalendarView() {
		throw new UnsupportedOperationException("Not supported by calendar-mode DatePicker");
	}
}
