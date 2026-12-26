package android.widget;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/**
 * AOSP CalendarView (android16 core/java/android/widget/CalendarView.java) delegates to a drawing delegate
 * (CalendarViewLegacyDelegate / CalendarViewMaterialDelegate). In ATL it holds the calendar of DatePicker (GTK's); the
 * legacy delegate's looks (week separators, number of weeks) have no effect.
 */
public class CalendarView extends FrameLayout {
	public interface OnDateChangeListener {
		void onSelectedDayChange(CalendarView view, int year, int month, int dayOfMonth);
	}

	/* AOSP CalendarViewLegacyDelegate.DATE_FORMAT, for android:minDate and android:maxDate */
	private static final String DATE_FORMAT = "MM/dd/yyyy";

	private final Calendar mDate = Calendar.getInstance();
	private final DatePickerCalendarDelegate mPicker;
	private OnDateChangeListener mOnDateChangeListener;

	public CalendarView(Context context) {
		this(context, null);
	}

	public CalendarView(Context context, AttributeSet attrs) {
		this(context, attrs, com.android.internal.R.attr.calendarViewStyle);
	}

	public CalendarView(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public CalendarView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
		mPicker = new DatePickerCalendarDelegate(null, context);
		addView(mPicker, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
		mPicker.init(mDate.get(Calendar.YEAR), mDate.get(Calendar.MONTH), mDate.get(Calendar.DAY_OF_MONTH), (view, year, month, day) -> {
			if (mDate.get(Calendar.YEAR) == year && mDate.get(Calendar.MONTH) == month && mDate.get(Calendar.DAY_OF_MONTH) == day)
				return; // set by the app
			mDate.set(year, month, day);
			if (mOnDateChangeListener != null)
				mOnDateChangeListener.onSelectedDayChange(this, year, month, day);
		});

		TypedArray a = context.obtainStyledAttributes(attrs, com.android.internal.R.styleable.CalendarView, defStyleAttr, defStyleRes);
		Calendar parsed = Calendar.getInstance();
		if (parseDate(a.getString(com.android.internal.R.styleable.CalendarView_minDate), parsed))
			setMinDate(parsed.getTimeInMillis());
		if (parseDate(a.getString(com.android.internal.R.styleable.CalendarView_maxDate), parsed))
			setMaxDate(parsed.getTimeInMillis());
		int firstDayOfWeek = a.getInt(com.android.internal.R.styleable.CalendarView_firstDayOfWeek, 0);
		if (firstDayOfWeek != 0)
			setFirstDayOfWeek(firstDayOfWeek);
		a.recycle();
	}

	/** @hide AOSP CalendarView.parseDate() */
	public static boolean parseDate(String date, Calendar outDate) {
		if (date == null || date.isEmpty())
			return false;
		try {
			outDate.setTime(new SimpleDateFormat(DATE_FORMAT, Locale.US).parse(date));
			return true;
		} catch (ParseException e) {
			android.util.Log.w("CalendarView", "Date: " + date + " not in format: " + DATE_FORMAT);
			return false;
		}
	}

	/* AOSP setDate(): the listener is not called for a programmatic change */
	public void setDate(long date) {
		setDate(date, false, false);
	}

	public void setDate(long date, boolean animate, boolean center) {
		mDate.setTimeInMillis(date);
		mPicker.updateDate(mDate.get(Calendar.YEAR), mDate.get(Calendar.MONTH), mDate.get(Calendar.DAY_OF_MONTH));
	}

	public long getDate() {
		return mDate.getTimeInMillis();
	}

	public void setMinDate(long minDate) {
		mPicker.setMinDate(minDate);
	}

	public long getMinDate() {
		return mPicker.getMinDate();
	}

	public void setMaxDate(long maxDate) {
		mPicker.setMaxDate(maxDate);
	}

	public long getMaxDate() {
		return mPicker.getMaxDate();
	}

	public void setFirstDayOfWeek(int firstDayOfWeek) {
		mPicker.setFirstDayOfWeek(firstDayOfWeek);
	}

	public int getFirstDayOfWeek() {
		return mPicker.getFirstDayOfWeek();
	}

	@Override
	public void setEnabled(boolean enabled) {
		super.setEnabled(enabled);
		mPicker.setEnabled(enabled);
	}

	public void setOnDateChangeListener(OnDateChangeListener listener) {
		mOnDateChangeListener = listener;
	}
}
