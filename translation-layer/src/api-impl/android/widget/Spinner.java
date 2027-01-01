package android.widget;

import android.R;
import android.content.Context;
import android.content.res.TypedArray;
import android.database.DataSetObserver;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

public class Spinner extends AbsSpinner implements android.content.DialogInterface.OnClickListener {
	/** AOSP Spinner.MODE_DIALOG: the choices are shown in a dialog; ATL's GTK drop-down popup is used in both modes */
	public static final int MODE_DIALOG = 0;
	/** AOSP Spinner.MODE_DROPDOWN */
	public static final int MODE_DROPDOWN = 1;
	/* AOSP: take the mode from the spinnerMode attribute */
	private static final int MODE_THEME = -1;

	private Observer observer;
	private Drawable popupBackground;
	private Context mPopupContext;
	/* no initial values here: the super constructor can already set an adapter (android:entries) */
	private boolean updating;
	private Runnable selectionReporter;
	private View selectedView;
	private View widenedView; // an item that is as wide as the spinner

	/* AOSP Spinner.layout(): where a narrower item goes. 0 the whole width, 1 in the middle, 2 at the right. */
	private int selectedAlignment() {
		if (selectedView == widenedView)
			return 0;
		int gravity = android.view.Gravity.getAbsoluteGravity(mGravity, getLayoutDirection()) & android.view.Gravity.HORIZONTAL_GRAVITY_MASK;
		return gravity == android.view.Gravity.CENTER_HORIZONTAL ? 1 : gravity == android.view.Gravity.RIGHT ? 2 : 0;
	}

	/** AOSP getPopupContext(): the context of the popup theme (constructor argument), else the spinner's context */
	public Context getPopupContext() {
		return mPopupContext;
	}

	/** @hide AOSP Spinner.setOnItemClickListenerInt(): the listener for the framework's own spinners
	 * (AOSP Spinner.setOnItemClickListener() throws) */
	public void setOnItemClickListenerInt(OnItemClickListener l) {
		super.setOnItemClickListener(l);
	}

	public Spinner(Context context) {
		this(context, null);
		haveCustomMeasure = false;
	}

	/** AOSP Spinner(Context, int mode): the mode is not used, the GTK drop-down is the only popup */
	public Spinner(Context context, int mode) {
		this(context, null, R.attr.spinnerStyle, mode);
	}

	public Spinner(Context context, AttributeSet attributeSet) {
		this(context, attributeSet, R.attr.spinnerStyle);
		haveCustomMeasure = false;
	}

	public Spinner(Context context, AttributeSet attributeSet, int defStyle) {
		this(context, attributeSet, defStyle, 0, MODE_THEME);
	}

	public Spinner(Context context, AttributeSet attrs, int defStyleAttr, int mode) {
		this(context, attrs, defStyleAttr, 0, mode);
	}

	public Spinner(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes, int mode) {
		this(context, attrs, defStyleAttr, defStyleRes, mode, null);
	}

	/** AOSP Spinner: the popup context wraps the popup theme; the mode only selects AOSP's dialog or drop-down popup,
	 * which ATL does not have (the GTK drop-down is used for both) */
	public Spinner(Context context, AttributeSet attributeSet, int defStyle, int defStyleRes, int mode,
	               android.content.res.Resources.Theme popupTheme) {
		super(context, attributeSet, defStyle, defStyleRes);
		haveCustomMeasure = false;

		TypedArray a = context.obtainStyledAttributes(attributeSet, R.styleable.Spinner, defStyle, defStyleRes);
		/* the android:popupTheme attribute is not in ATL's android.R.styleable.Spinner, only the argument counts */
		mPopupContext = popupTheme != null ? new android.view.ContextThemeWrapper(context, popupTheme) : context;
		mGravity = a.getInt(R.styleable.Spinner_gravity, android.view.Gravity.CENTER);
		popupBackground = a.getDrawable(R.styleable.Spinner_popupBackground);
		updatePopupColor(); // before a row is made
		prompt = a.getText(com.android.internal.R.styleable.Spinner_prompt);
		mDropDownWidth = a.getLayoutDimension(R.styleable.Spinner_dropDownWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
		a.recycle();
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
	protected native void native_setAdapter(long widget, SpinnerAdapter adapter);
	@Override
	protected native void native_setBackgroundDrawable(long widget, long paintable);
	@Override
	protected native void native_setBackgroundColor(long widget, int color);

	@Override
	public boolean onTouchEvent(MotionEvent event) {
		return native_gtkEventPropagation();
	}

	private native void native_setSelection(long widget, int position);
	private native void native_setPopupColor(long widget, int color, boolean dark);

	/* The background belongs to the popup, which is GTK's: it gets the color in the middle of the drawable, where that
	 * is opaque. Else each row draws the drawable (bind_listitem_cb()). */
	private boolean popupColored;

	private void updatePopupColor() {
		int color = 0;
		if (popupBackground != null) {
			android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888);
			android.graphics.Rect bounds = popupBackground.copyBounds();
			popupBackground.setBounds(0, 0, 64, 64);
			popupBackground.draw(new android.graphics.Canvas(bitmap));
			popupBackground.setBounds(bounds);
			color = bitmap.getPixel(32, 32);
		}
		popupColored = android.graphics.Color.alpha(color) == 255;
		int popupColor = popupColored ? color : 0;
		gtk(() -> native_setPopupColor(widget, popupColor, android.graphics.Color.luminance(popupColor) < 0.5f));
	}

	@Override
	public void setAdapter(SpinnerAdapter adapter) {
		if (observer == null)
			observer = new Observer();
		SpinnerAdapter oldAdapter = getAdapter();
		if (oldAdapter != null)
			oldAdapter.unregisterDataSetObserver(observer);
		super.setAdapter(adapter);
		if (adapter != null)
			adapter.registerDataSetObserver(observer);
		updateItems();
	}

	public SpinnerAdapter getAdapter() {
		return (SpinnerAdapter)super.getAdapter();
	}

	@Override
	public void setSelection(int position) {
		super.setSelection(position);
		setSelectedPositionInt(position);
		updateSelection();
	}

	@Override
	void setSelectionInt(int position, boolean animate) {
		super.setSelectionInt(position, animate);
		setSelectedPositionInt(position);
		updateSelection();
		/* AOSP lays the item out right here, which settles the selection: apps call setSelection(position, false)
		 * before they set their listener so that it hears of the user's choices only */
		if (getCount() > 0) {
			mBlockLayoutRequests = true; // a listener that is set already is told later
			checkSelectionChanged();
			mBlockLayoutRequests = false;
		}
	}

	/* gives the drop-down the items of the adapter, and the selection again, which GTK loses with the old items */
	private void updateItems() {
		gtk(() -> {
			updating = true;
			native_setAdapter(widget, getAdapter());
			updating = false;
		});
		updateSelection();
	}

	private void updateSelection() {
		contentWidth = 0;
		gtk(() -> {
			updating = true;
			native_setSelection(widget, getSelectedItemPosition());
			updating = false;
		});
		reportSelection();
	}

	/* AOSP tells the listener of a new selection in the next layout, never inside setAdapter() or setSelection(),
	 * and only when the spinner is in a window; a listener that is set before that layout is told, too. Inside a
	 * view that is gone there is no layout: the listener of GeoNotes would crash before its panel opens. Nor is there
	 * anything to tell of an item chosen before the adapter that has it (Privacy Friendly Finance, now and then) */
	private void reportSelection() {
		if (selectionReporter == null)
			selectionReporter = () -> {
				reportWhenMeasured = isInsideGoneView();
				if (isAttachedToWindow() && !reportWhenMeasured && getAdapter() != null && getSelectedItemPosition() < getCount())
					checkSelectionChanged();
			};
		removeCallbacks(selectionReporter);
		post(selectionReporter);
	}

	private boolean reportWhenMeasured;

	private boolean isInsideGoneView() {
		for (Object view = this; view instanceof View; view = ((View)view).getParent()) {
			if (((View)view).getVisibility() == GONE)
				return true;
		}
		return false;
	}

	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		super.onMeasure(widthMeasureSpec, heightMeasureSpec);
		if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST)
			setMeasuredDimension(Math.min(Math.max(getMeasuredWidth(), measureContentWidth()), MeasureSpec.getSize(widthMeasureSpec)), getMeasuredHeight());
		if (reportWhenMeasured)
			reportSelection();
	}

	/* AOSP measureContentWidth(): a spinner is as wide as the widest of up to 15 items around the selected one. The
	 * width is kept until the items or the selection change. */
	private static final int MAX_ITEMS_MEASURED = 15;
	private int contentWidth; // plus one, 0 for not measured

	private int measureContentWidth() {
		SpinnerAdapter adapter = getAdapter();
		if (adapter == null)
			return 0;
		if (contentWidth == 0) {
			int width = 0;
			int start = Math.max(0, getSelectedItemPosition());
			int end = Math.min(adapter.getCount(), start + MAX_ITEMS_MEASURED);
			start = Math.max(0, end - MAX_ITEMS_MEASURED);
			View itemView = null;
			int itemType = 0;
			for (int i = start; i < end; i++) {
				int positionType = adapter.getItemViewType(i);
				if (positionType != itemType) {
					itemType = positionType;
					itemView = null;
				}
				itemView = adapter.getView(i, itemView, this);
				if (itemView.getLayoutParams() == null)
					itemView.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
				itemView.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
				width = Math.max(width, itemView.getMeasuredWidth());
			}
			contentWidth = width + 1;
		}
		int width = contentWidth - 1;
		if (getBackground() != null) {
			android.graphics.Rect padding = new android.graphics.Rect();
			getBackground().getPadding(padding);
			width += padding.left + padding.right;
		}
		return width;
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		reportSelection();
	}

	/* called by the drop-down when its selection changes, which is the user's choice unless updating is set */
	private void onItemChosen(int position) {
		if (updating)
			return;
		setNextSelectedPositionInt(position);
		setSelectedPositionInt(position);
		checkSelectionChanged();
	}

	/* called when the drop-down shows the selected item: the view for it */
	private View bindSelectedView(SpinnerAdapter adapter, int position, View convertView) {
		selectedView = adapter.getView(position, convertView, this);
		/* in AOSP the item gets at most the spinner's width; GTK asks it for its size first, for which "as wide as
		 * the parent" has no answer */
		ViewGroup.LayoutParams params = selectedView.getLayoutParams();
		if (params == null) // AOSP setUpChild(), for an item inflated without a parent (OpenTasks)
			params = generateDefaultLayoutParams();
		if (params.width == ViewGroup.LayoutParams.MATCH_PARENT) {
			params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
			selectedView.setLayoutParams(params);
			widenedView = selectedView;
		}
		post(this::requestLayout); // measured before, without the item
		return selectedView;
	}

	/* AOSP: the child that shows the selected item, which the listener gets */
	@Override
	public View getSelectedView() {
		int position = getSelectedItemPosition();
		if (position < 0 || position >= getCount())
			return null;
		if (selectedView == null)
			selectedView = getAdapter().getView(position, null, this);
		return selectedView;
	}

	private Runnable itemsUpdater;

	private class Observer extends DataSetObserver {

		@Override
		public void onChanged() {
			/* AOSP handleDataChanged(): the position stays, as far as there still is an item */
			int position = getSelectedItemPosition();
			/* not getCount(): AbsSpinner's observer, which keeps it, is told after this one */
			int count = getAdapter().getCount();
			if (position >= count || position < 0)
				position = position < 0 && count > 0 ? 0 : count - 1;
			setNextSelectedPositionInt(position);
			setSelectedPositionInt(position);
			/* AOSP asks for views in the next layout only: an adapter may not be ready yet when it tells of new data
			 * (CursorAdapter.swapCursor() overridden to look up the columns afterwards, OpenTasks) */
			if (itemsUpdater == null)
				itemsUpdater = Spinner.this::updateItems;
			removeCallbacks(itemsUpdater);
			post(itemsUpdater);
			reportSelection();
		}
		@Override
		public void onInvalidated() {
			updateItems();
		}
	}

	@Override
	void layout(int delta, boolean animate) {}

	/* AOSP Spinner: mDropDownWidth from the dropDownWidth attribute, default WRAP_CONTENT; the GTK drop-down
	 * sizes its popup itself, so the value is only kept for the getter */
	private int mDropDownWidth = ViewGroup.LayoutParams.WRAP_CONTENT;

	public int getDropDownWidth() { return mDropDownWidth; }

	/* the GTK drop-down places and sizes its popup itself; the values are only kept for the getters */
	private int dropDownHorizontalOffset;
	private int dropDownVerticalOffset;
	private CharSequence prompt;

	public void setDropDownWidth(int pixels) { mDropDownWidth = pixels; }

	public void setDropDownHorizontalOffset(int pixels) {
		dropDownHorizontalOffset = pixels;
	}

	public int getDropDownHorizontalOffset() {
		return dropDownHorizontalOffset;
	}

	public void setDropDownVerticalOffset(int pixels) {
		dropDownVerticalOffset = pixels;
	}

	public int getDropDownVerticalOffset() {
		return dropDownVerticalOffset;
	}

	public void setPopupBackgroundDrawable(Drawable background) {
		popupBackground = background;
		updatePopupColor();
	}

	public void setPopupBackgroundResource(int resId) {
		setPopupBackgroundDrawable(getContext().getDrawable(resId));
	}

	public Drawable getPopupBackground() {
		return popupBackground;
	}

	public void setPrompt(CharSequence prompt) {
		this.prompt = prompt;
	}

	public void setPromptId(int promptId) {
		setPrompt(getContext().getText(promptId));
	}

	public CharSequence getPrompt() {
		return prompt;
	}

	/* AOSP Spinner.onClick(DialogInterface, int) (DialogInterface.OnClickListener): selects the item and
	 * dismisses the dialog */
	public void onClick(android.content.DialogInterface dialog, int which) {
		setSelection(which);
		dialog.dismiss();
	}

	private int mGravity;

	/* AOSP: where the selected item sits in the spinner; kept, the item fills it here */
	public int getGravity() {
		return mGravity;
	}

	public void setGravity(int gravity) {
		if (mGravity == gravity)
			return;
		mGravity = gravity;
		updateItems();
	}
}
