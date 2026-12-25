package android.widget;

import android.atl.annotation.Export;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.SoundEffectConstants;
import com.android.internal.R;

/**
 * A button with two states. As on AOSP the text is that of a TextView, and the button drawable of the style (the box of
 * a CheckBox, the circle of a RadioButton, whatever the app gives) is drawn beside it in onDraw(); a Switch,
 * SwitchCompat or Chip draws itself on top of that. No GTK button is involved.
 */
public abstract class CompoundButton extends Button implements Checkable {
	private boolean mChecked;
	private boolean mBroadcasting;

	private int mButtonResource;
	private Drawable mButtonDrawable; // read by AndroidX's CompoundButtonCompat
	private ColorStateList mButtonTintList;
	private PorterDuff.Mode mButtonTintMode;

	private OnCheckedChangeListener mOnCheckedChangeListener;
	private OnCheckedChangeListener mOnCheckedChangeWidgetListener;

	private static final int[] CHECKED_STATE_SET = {R.attr.state_checked};

	public CompoundButton(Context context) {
		this(context, null);
	}

	public CompoundButton(Context context, AttributeSet attributeSet) {
		this(context, attributeSet, 0);
	}

	public CompoundButton(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public CompoundButton(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		super(context, attrs, defStyleAttr, defStyleRes);
		final TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.CompoundButton, defStyleAttr, defStyleRes);
		if (a.hasValue(R.styleable.CompoundButton_buttonTintMode))
			mButtonTintMode = Drawable.parseTintMode(a.getInt(R.styleable.CompoundButton_buttonTintMode, -1), mButtonTintMode);
		if (a.hasValue(R.styleable.CompoundButton_buttonTint))
			mButtonTintList = a.getColorStateList(R.styleable.CompoundButton_buttonTint);
		final Drawable d = a.getDrawable(R.styleable.CompoundButton_button);
		if (d != null)
			setButtonDrawable(d);
		setChecked(a.getBoolean(R.styleable.CompoundButton_checked, false));
		a.recycle();
		applyButtonTint();
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
	@Override
	protected native void nativeSetOnClickListener(long widget);

	@Override
	public void toggle() {
		setChecked(!mChecked);
	}

	@Override
	public boolean performClick() {
		toggle();
		final boolean handled = super.performClick();
		if (!handled)
			playSoundEffect(SoundEffectConstants.CLICK);
		return handled;
	}

	@Export
	@Override
	public boolean isChecked() {
		return mChecked;
	}

	@Override
	public void setChecked(boolean checked) {
		if (mChecked == checked)
			return;
		mChecked = checked;
		refreshDrawableState();

		// Avoid infinite recursions if setChecked() is called from a listener
		if (mBroadcasting)
			return;
		mBroadcasting = true;
		if (mOnCheckedChangeListener != null)
			mOnCheckedChangeListener.onCheckedChanged(this, mChecked);
		if (mOnCheckedChangeWidgetListener != null)
			mOnCheckedChangeWidgetListener.onCheckedChanged(this, mChecked);
		mBroadcasting = false;
	}

	public static interface OnCheckedChangeListener {
		@Export
		public void onCheckedChanged(CompoundButton buttonView, boolean isChecked);
	}

	public void setOnCheckedChangeListener(OnCheckedChangeListener listener) {
		mOnCheckedChangeListener = listener;
	}

	/* for RadioGroup, beside the listener of the app */
	void setOnCheckedChangeWidgetListener(OnCheckedChangeListener listener) {
		mOnCheckedChangeWidgetListener = listener;
	}

	public void setButtonDrawable(int resId) {
		if (resId != 0 && resId == mButtonResource)
			return;
		mButtonResource = resId;
		setButtonDrawable(resId != 0 ? getContext().getDrawable(resId) : null);
	}

	public void setButtonDrawable(Drawable drawable) {
		if (mButtonDrawable == drawable)
			return;
		if (mButtonDrawable != null) {
			mButtonDrawable.setCallback(null);
			unscheduleDrawable(mButtonDrawable);
		}
		mButtonDrawable = drawable;
		if (drawable != null) {
			drawable.setCallback(this);
			drawable.setLayoutDirection(getLayoutDirection());
			if (drawable.isStateful())
				drawable.setState(getDrawableState());
			drawable.setVisible(getVisibility() == VISIBLE, false);
			setMinHeight(drawable.getIntrinsicHeight());
			applyButtonTint();
		}
		requestLayout();
		invalidate();
	}

	public Drawable getButtonDrawable() {
		return mButtonDrawable;
	}

	public void setButtonTintList(ColorStateList list) {
		mButtonTintList = list;
		applyButtonTint();
	}

	public ColorStateList getButtonTintList() {
		return mButtonTintList;
	}

	public void setButtonTintMode(PorterDuff.Mode tintMode) {
		mButtonTintMode = tintMode;
		applyButtonTint();
	}

	public PorterDuff.Mode getButtonTintMode() {
		return mButtonTintMode;
	}

	private void applyButtonTint() {
		if (mButtonDrawable != null && (mButtonTintList != null || mButtonTintMode != null)) {
			mButtonDrawable = mButtonDrawable.mutate();
			if (mButtonTintList != null)
				mButtonDrawable.setTintList(mButtonTintList);
			if (mButtonTintMode != null)
				mButtonDrawable.setTintMode(mButtonTintMode);
			if (mButtonDrawable.isStateful())
				mButtonDrawable.setState(getDrawableState());
		}
	}

	@Override
	public int getCompoundPaddingLeft() {
		int padding = super.getCompoundPaddingLeft();
		if (!isLayoutRtl() && mButtonDrawable != null)
			padding += mButtonDrawable.getIntrinsicWidth();
		return padding;
	}

	@Override
	public int getCompoundPaddingRight() {
		int padding = super.getCompoundPaddingRight();
		if (isLayoutRtl() && mButtonDrawable != null)
			padding += mButtonDrawable.getIntrinsicWidth();
		return padding;
	}

	/* ATL: the room that AOSP's TextView leaves for what is drawn beside the text (the overridden compound paddings: the
	 * button drawable, the switch of SwitchCompat), as padding of the native label */
	private int mNativeExtraLeft;
	private int mNativeExtraRight;

	@Override
	public void native_setPadding(long widget, int left, int top, int right, int bottom) {
		super.native_setPadding(widget, left + mNativeExtraLeft, top, right + mNativeExtraRight, bottom);
	}

	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		final int left = getCompoundPaddingLeft() - getDrawablesPaddingLeft();
		final int right = getCompoundPaddingRight() - getDrawablesPaddingRight();
		if (left != mNativeExtraLeft || right != mNativeExtraRight) {
			mNativeExtraLeft = left;
			mNativeExtraRight = right;
			gtk(() -> native_setPadding(widget, getPaddingLeft(), getPaddingTop(), getPaddingRight(), getPaddingBottom()));
		}
		super.onMeasure(widthMeasureSpec, heightMeasureSpec);
	}

	@Override
	public void onDraw(Canvas canvas) {
		final Drawable buttonDrawable = mButtonDrawable;
		if (buttonDrawable != null) {
			final int verticalGravity = getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
			final int drawableHeight = buttonDrawable.getIntrinsicHeight();
			final int drawableWidth = buttonDrawable.getIntrinsicWidth();
			final int top;
			switch (verticalGravity) {
				case Gravity.BOTTOM:
					top = getHeight() - drawableHeight;
					break;
				case Gravity.CENTER_VERTICAL:
					top = (getHeight() - drawableHeight) / 2;
					break;
				default:
					top = 0;
			}
			final int left = isLayoutRtl() ? getWidth() - drawableWidth : 0;
			final int right = isLayoutRtl() ? getWidth() : drawableWidth;
			buttonDrawable.setBounds(left, top, right, top + drawableHeight);
			final Drawable background = getBackground();
			if (background != null)
				background.setHotspotBounds(left, top, right, top + drawableHeight);
		}
		super.onDraw(canvas);
		if (buttonDrawable != null) {
			final int scrollX = getScrollX();
			final int scrollY = getScrollY();
			if (scrollX == 0 && scrollY == 0) {
				buttonDrawable.draw(canvas);
			} else {
				canvas.translate(scrollX, scrollY);
				buttonDrawable.draw(canvas);
				canvas.translate(-scrollX, -scrollY);
			}
		}
	}

	@Override
	protected int[] onCreateDrawableState(int extraSpace) {
		final int[] drawableState = super.onCreateDrawableState(extraSpace + 1);
		if (isChecked())
			mergeDrawableStates(drawableState, CHECKED_STATE_SET);
		return drawableState;
	}

	@Override
	protected void drawableStateChanged() {
		super.drawableStateChanged();
		final Drawable buttonDrawable = mButtonDrawable;
		if (buttonDrawable != null && buttonDrawable.isStateful() && buttonDrawable.setState(getDrawableState()))
			invalidateDrawable(buttonDrawable);
	}

	@Override
	public void drawableHotspotChanged(float x, float y) {
		super.drawableHotspotChanged(x, y);
		if (mButtonDrawable != null)
			mButtonDrawable.setHotspot(x, y);
	}

	@Override
	protected boolean verifyDrawable(Drawable who) {
		return super.verifyDrawable(who) || who == mButtonDrawable;
	}

	@Override
	public void jumpDrawablesToCurrentState() {
		super.jumpDrawablesToCurrentState();
		if (mButtonDrawable != null)
			mButtonDrawable.jumpToCurrentState();
	}

	static class SavedState extends BaseSavedState {
		boolean checked;

		SavedState(Parcelable superState) {
			super(superState);
		}

		private SavedState(Parcel in) {
			super(in);
			checked = in.readInt() != 0;
		}

		@Override
		public void writeToParcel(Parcel out, int flags) {
			super.writeToParcel(out, flags);
			out.writeInt(checked ? 1 : 0);
		}

		public static final Parcelable.Creator<SavedState> CREATOR = new Parcelable.Creator<SavedState>() {
			@Override
			public SavedState createFromParcel(Parcel in) {
				return new SavedState(in);
			}

			@Override
			public SavedState[] newArray(int size) {
				return new SavedState[size];
			}
		};
	}

	@Override
	public Parcelable onSaveInstanceState() {
		final SavedState ss = new SavedState(super.onSaveInstanceState());
		ss.checked = isChecked();
		return ss;
	}

	@Override
	public void onRestoreInstanceState(Parcelable state) {
		final SavedState ss = (SavedState)state;
		super.onRestoreInstanceState(ss.getSuperState());
		setChecked(ss.checked);
		requestLayout();
	}

	public android.graphics.BlendMode getButtonTintBlendMode() {
		android.graphics.PorterDuff.Mode mode = getButtonTintMode();
		return mode != null ? android.graphics.BlendMode.fromValue(mode.nativeInt) : null;
	}

	public void setButtonTintBlendMode(android.graphics.BlendMode mode) {
		setButtonTintMode(mode != null ? android.graphics.BlendMode.blendModeToPorterDuffMode(mode) : null);
	}

	public void setButtonIcon(android.graphics.drawable.Icon icon) {
		setButtonDrawable(icon != null ? icon.loadDrawable(getContext()) : null);
	}
}
