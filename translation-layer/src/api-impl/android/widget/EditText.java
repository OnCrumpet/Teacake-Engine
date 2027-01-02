package android.widget;

import android.atl.InputTrace;
import android.atl.annotation.Export;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Layout;
import android.text.NoCopySpan;
import android.text.Selection;
import android.text.SpanWatcher;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.SpannedString;
import android.text.StaticLayout;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.text.method.TransformationMethod;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.CharacterStyle;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TextAppearanceSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.util.AttributeSet;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import java.util.ArrayList;

public class EditText extends TextView {
	public EditText(Context context) {
		this(context, null);
	}

	public EditText(Context context, AttributeSet attrs) {
		this(context, attrs, com.android.internal.R.attr.editTextStyle);
	}

	public EditText(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public EditText(Context context, AttributeSet attrs, int defStyle, int defStyleRes) {
		super(context, attrs, defStyle, defStyleRes);
		/* the long press of the GtkText reaches performLongClick(), which selects a word like AOSP's Editor */
		gtk(() -> nativeSetOnLongClickListener(widget));
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
	protected native String native_getText(long widget);
	protected native void native_setText(long widget, String text);
	protected native void native_setHint(long widget, CharSequence s);
	protected native CharSequence native_getHint(long widget); // gtk_entry_set_placeholder_text

	/* ---- several lines: a GtkText has one line only, a GtkTextView shows the text of an EditText that is not single
	 * line (AtlEdit has both) ---- */

	private boolean mMultiline; // no initializer, TextView's constructor sets it

	@Override
	void onSingleLineChanged() {
		updateMultiline();
	}

	private void updateMultiline() {
		boolean multiline = !isSingleLine() && !(getTransformationMethod() instanceof PasswordTransformationMethod);
		if (mMultiline == multiline)
			return;
		mMultiline = multiline;
		gtk(() -> {
			native_setMultiline(widget, multiline);
			nativeSetOnLongClickListener(widget); // the other widget has its own gestures
		});
		showSpans();
		requestLayout();
	}
	private native void native_setMultiline(long widget, boolean multiline);

	@Override
	void applyNativeAlignment(float start, float yalign) {
		/* GTK's widgets for editing take the side where the text starts, as it is typed */
		gtk(() -> native_setEditAlignment(widget, start, yalign));
	}
	private native void native_setEditAlignment(long widget, float xalign, float yalign);

	/* the height of the text when it was measured, and whether it decides the height of the view */
	private int mContentHeight;
	private boolean mWrapsContent;

	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		if (mMultiline) {
			int minLines = getMinLines(), maxLines = getMaxLines();
			gtk(() -> native_setLineLimits(widget, minLines, maxLines == Integer.MAX_VALUE ? -1 : maxLines));
			mWrapsContent |= MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY;
		}
		super.onMeasure(widthMeasureSpec, heightMeasureSpec);
		if (mMultiline && mWrapsContent && gtkReady())
			mContentHeight = native_getContentHeight(widget, getMeasuredWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight());
	}
	private native void native_setLineLimits(long widget, int minLines, int maxLines);
	private native int native_getContentHeight(long widget, int width);

	/* AOSP TextView.checkForRelayout(): the view grows and shrinks with its lines */
	private void checkContentSize() {
		if (!mMultiline || isLayoutRequested())
			return;
		android.view.ViewGroup.LayoutParams params = getLayoutParams();
		if (params != null && params.width == android.view.ViewGroup.LayoutParams.WRAP_CONTENT
		    || mWrapsContent && native_getContentHeight(widget, getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight()) != mContentHeight)
			requestLayout();
	}

	/* AOSP TextView.bringPointIntoView(): the views around it scroll to the cursor (the GtkTextView scrolls itself) */
	private Runnable mShowCursor;

	private void showCursor() {
		if (!mMultiline || !isFocused())
			return;
		if (mShowCursor == null) {
			mShowCursor = () -> {
				int[] cursor = isFocused() ? native_getCursor(widget) : null;
				if (cursor != null) {
					Rect rect = new Rect(cursor[0], cursor[1], cursor[2], cursor[3]);
					rect.offset(getCompoundPaddingLeft(), getCompoundPaddingTop());
					requestRectangleOnScreen(rect, false, RECTANGLE_ON_SCREEN_REQUEST_SOURCE_TEXT_CURSOR);
				}
			};
		}
		removeCallbacks(mShowCursor);
		postDelayed(mShowCursor, 30); // after the layout that a new line needs
	}
	private native int[] native_getCursor(long widget);

	/* the lines of the text as the app sees them (an editor's line numbers); the GtkTextView breaks them itself */
	private Layout mLayout;
	private String mLayoutText;

	@Override
	public Layout getLayout() {
		if (!mMultiline)
			return super.getLayout();
		int width = Math.max(0, getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight());
		Editable text = getText();
		String string = text.toString();
		if (mLayout == null || mLayout.getWidth() != width || !string.equals(mLayoutText)) {
			mLayout = StaticLayout.Builder.obtain(text, 0, text.length(), getPaint(), width).setIncludePad(false).build();
			mLayoutText = string;
		}
		return mLayout;
	}

	@Override
	public int getLineCount() {
		return mMultiline ? getLayout().getLineCount() : super.getLineCount();
	}

	/* ---- the character spans of the text (syntax colours, bold ...) as the GtkTextView shows them ---- */

	private static final int STYLE_FOREGROUND = 0, STYLE_BACKGROUND = 1, STYLE_WEIGHT = 2, STYLE_ITALIC = 3,
	                         STYLE_UNDERLINE = 4, STYLE_STRIKETHROUGH = 5, STYLE_SCALE = 6, STYLE_MONOSPACE = 7;

	private Runnable mShowSpans;
	private boolean mHasSpans;

	/* many spans change at once: they are shown together */
	private void showSpans() {
		if (!mMultiline)
			return;
		if (mShowSpans == null)
			mShowSpans = this::setNativeSpans;
		removeCallbacks(mShowSpans);
		post(mShowSpans);
	}

	private void setNativeSpans() {
		if (!mMultiline || !gtkReady())
			return;
		Editable text = getText();
		CharacterStyle[] spans = text.getSpans(0, text.length(), CharacterStyle.class);
		if (spans.length == 0 && !mHasSpans)
			return;
		mHasSpans = spans.length > 0;
		/* Android counts UTF-16 units, GTK characters */
		int[] characters = new int[text.length() + 1];
		for (int i = 0; i < text.length(); i++)
			characters[i + 1] = characters[i] + (Character.isLowSurrogate(text.charAt(i)) && i > 0 && Character.isHighSurrogate(text.charAt(i - 1)) ? 0 : 1);
		SpanList list = new SpanList();
		for (CharacterStyle span : spans) {
			int start = characters[text.getSpanStart(span)], end = characters[text.getSpanEnd(span)];
			if (start >= end)
				continue;
			if (span instanceof ForegroundColorSpan) {
				list.add(STYLE_FOREGROUND, start, end, ((ForegroundColorSpan)span).getForegroundColor());
			} else if (span instanceof BackgroundColorSpan) {
				list.add(STYLE_BACKGROUND, start, end, ((BackgroundColorSpan)span).getBackgroundColor());
			} else if (span instanceof ClickableSpan) {
				list.add(STYLE_FOREGROUND, start, end, getLinkTextColors().getDefaultColor());
				list.add(STYLE_UNDERLINE, start, end, 0);
			} else if (span instanceof StyleSpan) {
				list.addStyle(start, end, ((StyleSpan)span).getStyle());
			} else if (span instanceof UnderlineSpan) {
				list.add(STYLE_UNDERLINE, start, end, 0);
			} else if (span instanceof StrikethroughSpan) {
				list.add(STYLE_STRIKETHROUGH, start, end, 0);
			} else if (span instanceof RelativeSizeSpan) {
				list.add(STYLE_SCALE, start, end, Math.round(((RelativeSizeSpan)span).getSizeChange() * 1000));
			} else if (span instanceof AbsoluteSizeSpan && getTextSize() > 0) {
				AbsoluteSizeSpan size = (AbsoluteSizeSpan)span;
				float px = size.getDip() ? size.getSize() * getResources().getDisplayMetrics().density : size.getSize();
				list.add(STYLE_SCALE, start, end, Math.round(px * 1000 / getTextSize()));
			} else if (span instanceof TextAppearanceSpan) {
				TextAppearanceSpan appearance = (TextAppearanceSpan)span;
				if (appearance.getTextColor() != null)
					list.add(STYLE_FOREGROUND, start, end, appearance.getTextColor().getDefaultColor());
				if (appearance.getTextSize() > 0 && getTextSize() > 0)
					list.add(STYLE_SCALE, start, end, Math.round(appearance.getTextSize() * 1000 / getTextSize()));
				list.addStyle(start, end, appearance.getTextStyle());
			} else if (span instanceof TypefaceSpan && "monospace".equals(((TypefaceSpan)span).getFamily())) {
				list.add(STYLE_MONOSPACE, start, end, 0);
			}
		}
		native_setSpans(widget, java.util.Arrays.copyOf(list.values, list.length));
	}
	private native void native_setSpans(long widget, int[] spans);

	private static class SpanList {
		int[] values = new int[64];
		int length;

		void add(int style, int start, int end, int value) {
			if (length + 4 > values.length)
				values = java.util.Arrays.copyOf(values, values.length * 2);
			values[length++] = style;
			values[length++] = start;
			values[length++] = end;
			values[length++] = value;
		}

		void addStyle(int start, int end, int typefaceStyle) {
			if ((typefaceStyle & Typeface.BOLD) != 0)
				add(STYLE_WEIGHT, start, end, 700);
			if ((typefaceStyle & Typeface.ITALIC) != 0)
				add(STYLE_ITALIC, start, end, 0);
		}
	}

	/* whether the GtkText gets the touches of the current gesture; if a view that lets them through lies over it, it
	 * does not (see Button.onTouchEvent()): then View.onTouchEvent() focuses and clicks */
	private boolean touchOnGtkPath = true;

	@Override
	public boolean onTouchEvent(MotionEvent event) {
		if (event.getActionMasked() == MotionEvent.ACTION_DOWN)
			touchOnGtkPath = native_gtkEventReaches();
		if (!touchOnGtkPath) {
			if (event.getActionMasked() == MotionEvent.ACTION_UP)
				requestFocus();
			placeCursor(event);
			super.onTouchEvent(event);
			return true;
		}
		return native_gtkEventPropagation();
	}

	/* What the GtkText does with a touch, for one that it does not get (Compose draws the views that it embeds in an
	 * order of its own, UnicodePad), as AOSP's Editor: the mouse places the cursor when it goes down, and selects when
	 * it is dragged, a finger places it when it goes up; a second click selects the word */
	private int mTouchDownOffset;
	private float mTouchDownX, mTouchDownY;
	private long mTouchUpTime;
	private boolean mTouchMoved, mTouchDouble;

	private void placeCursor(MotionEvent event) {
		final boolean mouse = event.isFromSource(InputDevice.SOURCE_MOUSE);
		final int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
		final boolean near = Math.abs(event.getX() - mTouchDownX) <= slop && Math.abs(event.getY() - mTouchDownY) <= slop;
		switch (event.getActionMasked()) {
			case MotionEvent.ACTION_DOWN:
				mTouchDouble = near && event.getEventTime() - mTouchUpTime < android.view.ViewConfiguration.getDoubleTapTimeout();
				mTouchDownX = event.getX();
				mTouchDownY = event.getY();
				mTouchDownOffset = offsetAt(event);
				mTouchMoved = false;
				if (mouse && !mTouchDouble)
					setSelection(mTouchDownOffset);
				break;
			case MotionEvent.ACTION_MOVE:
				mTouchMoved |= !near;
				if (mouse && mTouchMoved)
					setSelection(mTouchDownOffset, offsetAt(event));
				break;
			case MotionEvent.ACTION_UP:
				mTouchUpTime = event.getEventTime();
				if (mTouchMoved)
					break;
				if (mTouchDouble)
					selectWordAt(mTouchDownOffset);
				else if (!mouse && event.getEventTime() - event.getDownTime() < android.view.ViewConfiguration.getLongPressTimeout())
					setSelection(mTouchDownOffset);
				break;
		}
	}

	private int offsetAt(MotionEvent event) {
		return toUtf16(native_getText(widget), native_getOffsetAt(widget, event.getX(), event.getY()));
	}

	private void selectWordAt(int offset) {
		final String text = nativeText();
		final android.text.method.WordIterator words = getWordIterator();
		words.setCharSequence(text, 0, text.length());
		final int start = words.getBeginning(offset), end = words.getEnd(offset);
		if (start != java.text.BreakIterator.DONE && end != java.text.BreakIterator.DONE && start < end)
			setSelection(start, end);
	}

	/* As on AOSP the EditText has one Editable, made by the editable factory when the text is set; typing changes
	 * it in place (sendTextChanged()), getText() returns it and the TextWatchers get it. An app that sets its own
	 * factory (Notally: the factory hands out the note's body) so sees the typed text in its own buffer. */
	private Editable mEditable;

	/** AOSP TextView.onCheckIsTextEditor() for an EditText: it always has an Editor, with TYPE_CLASS_TEXT unless the
	 * app sets another type; ATL cannot tell an explicit TYPE_NULL from "not set" (0), so only that case differs */
	@Override
	public boolean onCheckIsTextEditor() {
		return true;
	}

	@Override
	protected boolean getDefaultEditable() {
		return true;
	}

	public Editable getText() {
		return editableText();
	}

	/* androidx's emoji support sets an editable factory in every AppCompatEditText's constructor */
	@Override
	CharSequence currentText() {
		return editableText();
	}

	private Editable editableText() {
		if (mEditable == null)
			watchEditable(getEditableFactory().newEditable(nativeText()));
		return mEditable;
	}

	/* AOSP TextView.ChangeWatcher: what the app changes in the text it got from getText() is shown. React Native sets
	 * the text of its inputs so */
	private class ChangeWatcher implements TextWatcher, SpanWatcher, NoCopySpan {
		private int start, before, count;

		@Override
		public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

		@Override
		public void onTextChanged(CharSequence s, int start, int before, int count) {
			this.start = start;
			this.before = before;
			this.count = count;
		}

		@Override
		public void afterTextChanged(Editable s) {
			String text = s.toString();
			if (s != mEditable || !gtkReady() || text.equals(native_getText(widget)))
				return;
			/* the cursor stays at its place in the text, inside of the changed part it goes to the end of that */
			int selectionStart = moved(getSelectionStart(), text.length()), selectionEnd = moved(getSelectionEnd(), text.length());
			setNativeText(text);
			if (text.equals(native_getText(widget)))
				setSelection(selectionStart, selectionEnd);
		}

		@Override
		public void onSpanAdded(Spannable text, Object what, int start, int end) {
			if (text == mEditable && what instanceof CharacterStyle)
				showSpans();
		}

		@Override
		public void onSpanRemoved(Spannable text, Object what, int start, int end) {
			onSpanAdded(text, what, start, end);
		}

		@Override
		public void onSpanChanged(Spannable text, Object what, int ostart, int oend, int nstart, int nend) {
			onSpanAdded(text, what, nstart, nend);
		}

		private int moved(int offset, int length) {
			if (offset >= start + before)
				offset += count - before;
			else if (offset > start)
				offset = start + count;
			return Math.max(0, Math.min(offset, length));
		}
	}

	private void watchEditable(Editable editable) {
		mEditable = editable;
		for (ChangeWatcher watcher : editable.getSpans(0, editable.length(), ChangeWatcher.class))
			editable.removeSpan(watcher);
		editable.setSpan(new ChangeWatcher(), 0, editable.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE | (100 << Spanned.SPAN_PRIORITY_SHIFT));
	}

	/* the GtkText takes the text in steps (empty, then the new one): only the last is news for the Editable */
	private String settingText;

	private void setNativeText(String text) {
		String outer = settingText;
		settingText = text;
		native_setText(widget, text);
		settingText = outer;
	}

	/* the GtkText's text; off the main thread the Editable's, which the GtkText gets when it is made there */
	private String nativeText() {
		if (gtkReady())
			return native_getText(widget);
		return mEditable != null ? mEditable.toString() : "";
	}

	/* AOSP TextView.getEditableText(): the text itself, not getText(), which apps override with getEditableText() */
	@Override
	public Editable getEditableText() {
		return editableText();
	}

	/* AOSP EditText.setText(CharSequence, BufferType): the text always goes into the editable buffer (here the
	 * GtkText); TextView.setText(CharSequence) and its other variants end up here */
	@Override
	public void setText(CharSequence text, BufferType type) {
		text = applyFilters(text);
		if (text == null)
			text = "";
		watchEditable(getEditableFactory().newEditable(text));
		String gtkText = mEditable.toString();
		gtk(() -> {
			programmatic_text = true;
			mTextChangeSent = false;
			setNativeText(gtkText);
			/* AOSP tells the listeners about every setText(). GTK is silent when an empty text stays empty, and
			 * pages that fill their list by setText(null) in onCreate() stayed empty */
			if (!mTextChangeSent)
				sendTextChanged(gtkText);
			programmatic_text = false;
		});
		if (mEditable.nextSpanTransition(-1, mEditable.length() + 1, CharacterStyle.class) <= mEditable.length() || mHasSpans)
			showSpans();
	}

	/* as AOSP: into the text itself, so that the cursor stays at the end */
	@Override
	public void append(CharSequence text, int start, int end) {
		editableText().append(text, start, end);
	}

	/* the typed change into the Editable: only the changed part is replaced, so spans elsewhere stay */
	private void syncEditable(String text) {
		Editable e = getText();
		String old = e.toString();
		if (old.equals(text))
			return;
		int start = 0, max = Math.min(old.length(), text.length());
		while (start < max && old.charAt(start) == text.charAt(start))
			start++;
		int oldEnd = old.length(), newEnd = text.length();
		while (oldEnd > start && newEnd > start && old.charAt(oldEnd - 1) == text.charAt(newEnd - 1)) {
			oldEnd--;
			newEnd--;
		}
		e.replace(start, oldEnd, text, start, newEnd);
	}

	/* as AOSP's Editor: typed or pasted text goes through the filters before it is inserted */
	@Override
	public void setFilters(InputFilter[] filters) {
		super.setFilters(filters);
		updateFiltered();
	}

	@Override
	void setKeyFilter(InputFilter filter) {
		super.setKeyFilter(filter);
		updateFiltered();
	}

	private void updateFiltered() {
		final boolean filtered = getFilters().length > 0 || getKeyFilter() != null;
		gtk(() -> native_setFiltered(widget, filtered));
	}

	@Override
	void onEditableChanged(boolean editable) {
		gtk(() -> native_setEditable(widget, editable));
	}
	private native void native_setEditable(long widget, boolean editable);
	private native void native_setFiltered(long widget, boolean filtered);

	/* called from native code before source is inserted at position (in characters): the filtered
	 * text, or null to insert it unchanged */
	@Export
	private String filterInsertion(String source, int position) {
		String text = native_getText(widget);
		int offset = text.offsetByCodePoints(0, Math.min(position, text.codePointCount(0, text.length())));
		SpannedString dest = new SpannedString(text);
		CharSequence result = source;
		boolean filtered = false;
		for (InputFilter filter : getFilters()) {
			CharSequence out = filter.filter(result, 0, result.length(), dest, offset, offset);
			if (out != null) {
				result = out;
				filtered = true;
			}
		}
		if (getKeyFilter() != null && settingText == null) { // it stops keys, not what the app sets
			CharSequence out = getKeyFilter().filter(result, 0, result.length(), dest, offset, offset);
			if (out != null) {
				result = out;
				filtered = true;
			}
		}
		return filtered ? result.toString() : null;
	}
	@Override
	protected void applyNativeTextSize(float size) {
		gtk(() -> native_setTextSize(widget, size));
		applyHintColor();
	}
	private native void native_setTextSize(long widget, float size);

	/* like on AOSP, the view keeps its listeners, the GtkText calls back the view (see native code) */
	private ArrayList<TextWatcher> listeners;

	@Override
	public void removeTextChangedListener(TextWatcher watcher) {
		if (listeners != null)
			listeners.remove(watcher);
	}

	@Override
	public void addTextChangedListener(TextWatcher watcher) {
		if (listeners == null)
			listeners = new ArrayList<TextWatcher>();
		listeners.add(watcher);
	}

	private boolean mTextChangeSent;

	/* the text is being set by the app, not typed (InputTrace) */
	private boolean programmatic_text;

	/* how many UTF-16 units at the start (and at the end, at most max) the texts share, without a half character */
	private static int samePrefix(String a, String b) {
		int max = Math.min(a.length(), b.length()), n = 0;
		while (n < max && a.charAt(n) == b.charAt(n))
			n++;
		return n > 0 && n < Math.max(a.length(), b.length()) && Character.isHighSurrogate(a.charAt(n - 1)) ? n - 1 : n;
	}

	private static int sameSuffix(String a, String b, int max) {
		int n = 0;
		while (n < max && a.charAt(a.length() - 1 - n) == b.charAt(b.length() - 1 - n))
			n++;
		return n > 0 && Character.isLowSurrogate(a.charAt(a.length() - n)) ? n - 1 : n;
	}

	/* called from native code when the text changed */
	@Export
	private void sendTextChanged(String text) {
		if (settingText != null && !settingText.equals(text))
			return;
		mTextChangeSent = true;
		if (!programmatic_text)
			InputTrace.textChanged(this, text.length());
		String previous = mPreviousText != null ? mPreviousText : "";
		mPreviousText = text;
		syncEditable(text);
		Editable s = getText();
		/* AOSP TextView.sendBeforeTextChanged(), sendOnTextChanged(), onTextChanged(), sendAfterTextChanged(): the
		 * GtkText has changed already, so the "before" call gets the text from before with the new length */
		mErrorWasChanged = false;
		ArrayList<TextWatcher> watchers = listeners == null ? new ArrayList<TextWatcher>() : new ArrayList<TextWatcher>(listeners);
		SpannableStringBuilder old = new SpannableStringBuilder(previous);
		/* setText() changes the whole text; what is typed only the place where the texts differ. NotallyX takes a
		 * line break that comes with other letters for a pasted list. */
		int same = programmatic_text ? 0 : samePrefix(previous, text);
		int sameEnd = programmatic_text ? 0 : sameSuffix(previous, text, Math.min(previous.length(), text.length()) - same);
		int start = same, before = old.length() - same - sameEnd, count = s.length() - same - sameEnd;
		for (TextWatcher watcher : watchers)
			watcher.beforeTextChanged(old, start, before, count);
		for (TextWatcher watcher : watchers)
			watcher.onTextChanged(s, start, before, count);
		onTextChanged(s, start, before, count);
		for (TextWatcher watcher : watchers)
			watcher.afterTextChanged(s);
		if (!programmatic_text)
			hideErrorIfUnchanged();
		if (mSelectionChangePending) {
			mSelectionChangePending = false;
			onSelectionChanged(getSelectionStart(), getSelectionEnd());
		}
		checkContentSize();
		showCursor();
		if (mHasSpans)
			showSpans();
		/* AOSP Editor.sendOnTextChanged(): a change of the text ends the text action mode */
		if (mParagraphSelection != null)
			mParagraphSelection.onTextChanged();
	}

	/* AOSP TextView.performLongClick() with Editor.performLongClick(): unless a long click listener takes the
	 * press, the word at the touch is selected and the floating toolbar of the selection starts */
	@Override
	public boolean performLongClick() {
		if (super.performLongClick())
			return true;
		if (!touchOnGtkPath)
			setSelection(mTouchDownOffset);
		if (!editTextSelection().performLongClickAtCursor())
			return false;
		performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
		return true;
	}

	/* no initializer: TextView's constructor sets the first text before EditText's field initializers run,
	 * so null is the empty text from before it */
	private String mPreviousText;

	/* called from native code when the GtkText took Enter: like a hardware Enter on AOSP, the key goes down and up
	 * through dispatchKeyEvent(), to the OnKeyListener and to onKeyDown()/onKeyUp() (a subclass's first:
	 * AutoCompleteTextView completes the item selected in its drop-down) */
	@Export
	private void sendEnterKey(int metaState) {
		long now = SystemClock.uptimeMillis();
		dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, metaState,
		                              KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD));
		dispatchKeyEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, metaState,
		                              KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD));
	}

	/* AOSP InputContentType.enterDown: the editor action listener took Enter down */
	private boolean mEnterDown;

	/* AOSP TextView.getActionIdForEnterEvent() */
	private int getActionIdForEnterEvent() {
		if (!isSingleLine())
			return EditorInfo.IME_NULL;
		return getImeOptions() & EditorInfo.IME_MASK_ACTION;
	}

	/* AOSP TextView.shouldAdvanceFocusOnEnter(); an EditText always has its key listener here */
	private boolean shouldAdvanceFocusOnEnter() {
		if (isSingleLine())
			return true;
		int type = getInputType();
		if ((type & EditorInfo.TYPE_MASK_CLASS) == EditorInfo.TYPE_CLASS_TEXT) {
			int variation = type & EditorInfo.TYPE_MASK_VARIATION;
			if (variation == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_SUBJECT)
				return true;
		}
		return false;
	}

	private static boolean isEnter(int keyCode) {
		return keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
	}

	/* The action of the screen keyboard's Enter in a single line, as TextView.onCreateInputConnection() gives it */
	private int getScreenKeyboardAction() {
		int action = getImeOptions() & EditorInfo.IME_MASK_ACTION;
		if (action == EditorInfo.IME_ACTION_UNSPECIFIED)
			action = focusSearchAsTouched(FOCUS_DOWN) != null ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE;
		return action;
	}

	/* Several lines whose input type says one line (setRawInputType()) and that name an action: the Enter of a screen
	 * keyboard is that action, as the next item of a list in NotallyX. TextView.onCreateInputConnection() */
	private boolean isActionOnEnter() {
		int type = getInputType(), options = getImeOptions(), action = options & EditorInfo.IME_MASK_ACTION;
		return !isSingleLine() && (type & EditorInfo.TYPE_MASK_CLASS) == EditorInfo.TYPE_CLASS_TEXT
		    && (type & (EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE | EditorInfo.TYPE_TEXT_FLAG_IME_MULTI_LINE)) == 0
		    && (options & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
		    && action != EditorInfo.IME_ACTION_UNSPECIFIED && action != EditorInfo.IME_ACTION_NONE;
	}

	/* A single line tells its listener of Enter once, as the screen keyboard of every phone does. Android calls it for
	 * a real keyboard's key going down and again for it going up; most apps never saw that and do things twice
	 * (AntennaPod opens a podcast in two pages, which then get in each other's way). AOSP TextView.onEditorAction(): an
	 * action that the listener did not take comes again as the key Enter, except for next, previous and done (NewPipe
	 * searches only then). */
	private boolean enterInSingleLine(KeyEvent event) {
		if (event.getRepeatCount() > 0)
			return true;
		int action = getScreenKeyboardAction();
		if (mOnEditorActionListener.onEditorAction(this, action, null))
			return true;
		return action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_PREVIOUS && action != EditorInfo.IME_ACTION_DONE
		    && mOnEditorActionListener != null && mOnEditorActionListener.onEditorAction(this, getActionIdForEnterEvent(), event);
	}

	/* AOSP TextView.onKeyDown() -> doKeyDown() for Enter: the editor action listener may take it; a single line
	 * editor does not take it as text. Otherwise AOSP's key listener types a new line. */
	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		if (!isEnter(keyCode) || !isEnabled()) {
			/* a key that the app made itself (the buttons of a dial pad) writes by the key listener, as on AOSP; GTK
			 * writes what the keyboard types */
			if (isEnabled() && !event.atlIsFromGtk() && getKeyListener() != null && getKeyListener().onKeyDown(this, getText(), keyCode, event))
				return true;
			return super.onKeyDown(keyCode, event);
		}
		if (event.hasNoModifiers()) {
			if (mOnEditorActionListener != null && (isSingleLine() || isActionOnEnter() ? enterInSingleLine(event)
			                                                       : mOnEditorActionListener.onEditorAction(this, getActionIdForEnterEvent(), event))) {
				mEnterDown = true;
				return true;
			}
			if ((event.getFlags() & KeyEvent.FLAG_EDITOR_ACTION) != 0 || shouldAdvanceFocusOnEnter()) {
				if (hasOnClickListeners())
					return super.onKeyDown(keyCode, event);
				return true;
			}
		}
		if (mMultiline && !event.isCtrlPressed() && !event.isAltPressed() && !event.isMetaPressed()) {
			int start = getSelectionStart(), end = getSelectionEnd();
			replaceText_internal(Math.min(start, end), Math.max(start, end), "\n");
		}
		return true;
	}

	/* AOSP TextView.onKeyUp() for Enter: the editor action listener that took Enter down gets it up as well; a
	 * single line editor moves the focus down */
	@Override
	public boolean onKeyUp(int keyCode, KeyEvent event) {
		if (!isEnter(keyCode) || !isEnabled() || !event.hasNoModifiers())
			return super.onKeyUp(keyCode, event);
		if (mOnEditorActionListener != null && mEnterDown) {
			mEnterDown = false;
			if (isSingleLine() || isActionOnEnter() || mOnEditorActionListener.onEditorAction(this, getActionIdForEnterEvent(), event))
				return true;
		}
		if ((event.getFlags() & KeyEvent.FLAG_EDITOR_ACTION) != 0 || shouldAdvanceFocusOnEnter()) {
			if (!hasOnClickListeners()) {
				View v = focusSearch(FOCUS_DOWN);
				if (v != null) {
					if (!v.requestFocus(FOCUS_DOWN))
						throw new IllegalStateException("focus search returned a view that wasn't able to take focus!");
					super.onKeyUp(keyCode, event);
					return true;
				}
			}
		}
		return super.onKeyUp(keyCode, event);
	}

	/* the GtkText shows the text itself, without the transformation: the password transformation is its invisible
	 * mode (and the password purpose for the input method) */
	@Override
	void setTransformationMethodInternal(TransformationMethod method) {
		super.setTransformationMethodInternal(method);
		updateMultiline();
		gtk(() -> native_setPassword(widget, method instanceof PasswordTransformationMethod));
	}
	private native void native_setPassword(long widget, boolean password);

	/* the GtkText has no room for compound drawables: it gets less room and onDraw() paints them beside it */
	@Override
	protected void updateNativeCompoundDrawables() {
		setContentInset(getCompoundPaddingLeft() - getPaddingLeft(), getCompoundPaddingTop() - getPaddingTop(),
		                getCompoundPaddingRight() - getPaddingRight(), getCompoundPaddingBottom() - getPaddingBottom());
		invalidate();
	}

	/* AOSP TextView.onDraw(): each drawable stands in the middle of its side */
	@Override
	protected void drawBesideContent(Canvas canvas) {
		Drawable[] d = getCompoundDrawables();
		int left = getCompoundPaddingLeft(), top = getCompoundPaddingTop();
		int width = getWidth() - left - getCompoundPaddingRight(), height = getHeight() - top - getCompoundPaddingBottom();
		if (d[0] != null)
			drawAt(canvas, d[0], getPaddingLeft(), top + (height - d[0].getBounds().height()) / 2);
		if (d[1] != null)
			drawAt(canvas, d[1], left + (width - d[1].getBounds().width()) / 2, getPaddingTop());
		if (d[2] != null)
			drawAt(canvas, d[2], getWidth() - getPaddingRight() - d[2].getBounds().width(), top + (height - d[2].getBounds().height()) / 2);
		if (d[3] != null)
			drawAt(canvas, d[3], left + (width - d[3].getBounds().width()) / 2, getHeight() - getPaddingBottom() - d[3].getBounds().height());
	}

	private static void drawAt(Canvas canvas, Drawable drawable, int x, int y) {
		canvas.save();
		canvas.translate(x, y);
		drawable.draw(canvas);
		canvas.restore();
	}

	@Override
	public void setHint(CharSequence s) {
		mHint = s == null ? "" : s.toString();
		gtk(() -> native_setHint(widget, mHint));
		applyHintColor();
	}

	@Override
	public void setHintTextColor(ColorStateList colors) {
		super.setHintTextColor(colors);
		applyHintColor();
	}

	private void applyHintColor() {
		ColorStateList colors = getHintTextColors();
		if (colors != null)
			gtk(() -> native_setHintColor(widget, colors.getColorForState(getDrawableState(), colors.getDefaultColor())));
	}
	private native void native_setHintColor(long widget, int color);

	@Override
	public CharSequence getHint() {
		return gtkReady() ? native_getHint(widget) : mHint;
	}
	private CharSequence mHint; // for getHint() off the main thread; no initializer, TextView's constructor sets it

	/* ---- selection: the GtkText's. GTK counts characters, Android UTF-16 units. ---- */

	private native int[] native_getSelectionBounds(long widget);
	private native void native_setSelectionBounds(long widget, int start, int end);
	/* the character closest to a point of the view */
	private native int native_getOffsetAt(long widget, float x, float y);

	/* the selection for threads that must not ask GTK (OpenCalc inserts the digits from one); sendSelectionChanged()
	 * keeps it up to date. No initializers: TextView's constructor may set the selection. */
	private volatile int mLastSelectionStart, mLastSelectionEnd;

	private int toUtf16(String s, int codePoints) {
		return s.offsetByCodePoints(0, Math.max(0, Math.min(codePoints, s.codePointCount(0, s.length()))));
	}

	@Override
	public boolean getFreezesText() {
		return true;
	}

	@Override
	public int getSelectionStart() {
		if (!gtkReady())
			return Math.min(mLastSelectionStart, nativeText().length());
		String s = native_getText(widget);
		return mLastSelectionStart = toUtf16(s, native_getSelectionBounds(widget)[0]);
	}

	@Override
	public int getSelectionEnd() {
		if (!gtkReady())
			return Math.min(mLastSelectionEnd, nativeText().length());
		String s = native_getText(widget);
		return mLastSelectionEnd = toUtf16(s, native_getSelectionBounds(widget)[1]);
	}

	/* AOSP EditText.setSelection(): Selection.setSelection() on the text, which throws if the range is not in it */
	@Override
	public void setSelection(int start, int stop) {
		String s = nativeText();
		int length = s.length();
		if (start < 0 || stop < 0 || start > length || stop > length) {
			throw new IndexOutOfBoundsException("setSpan (" + start + " ... " + stop + ") ends beyond length " + length);
		}
		int gtkStart = s.codePointCount(0, start), gtkStop = s.codePointCount(0, stop);
		if (!gtkReady()) { // as AOSP: the selection of the Editable
			Selection.setSelection(getText(), start, stop);
			mLastSelectionStart = start;
			mLastSelectionEnd = stop;
		}
		gtk(() -> native_setSelectionBounds(widget, gtkStart, gtkStop));
	}

	@Override
	public void setSelection(int index) {
		setSelection(index, index);
	}

	public void extendSelection(int index) {
		setSelection(getSelectionStart(), index);
	}

	public void selectAll() {
		setSelection(0, nativeText().length());
	}

	private boolean mSelectAllOnFocus; // no initializer, TextView's constructor may set it

	@Override
	public void setSelectAllOnFocus(boolean selectAllOnFocus) {
		mSelectAllOnFocus = selectAllOnFocus;
	}

	/* AOSP Editor.onFocusChanged(): android:selectAllOnFocus */
	@Override
	protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
		if (gainFocus && mSelectAllOnFocus)
			selectAll();
		super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
	}

	/* the cursor moved with a text change that sendTextChanged() has not passed on yet */
	private boolean mSelectionChangePending;

	/* called from native code when the cursor or the selection moved. GtkText moves the cursor before it reports
	 * the change of its text; AOSP's SpannableStringBuilder.replace() calls the TextWatchers first and the span
	 * watchers (TextView.spanChange() -> onSelectionChanged()) after them, with the Editable already changed. So
	 * while the typed text is not in the Editable yet, onSelectionChanged() waits for sendTextChanged(). */
	@Export
	private void sendSelectionChanged() {
		if (!native_getText(widget).equals(mPreviousText != null ? mPreviousText : "")) {
			mSelectionChangePending = true;
			return;
		}
		onSelectionChanged(getSelectionStart(), getSelectionEnd());
		showCursor();
		if (mParagraphSelection != null)
			mParagraphSelection.onEditTextSelectionChanged();
	}

	@Override
	boolean textChangesComeFromNative() {
		return true;
	}

	/* the paste, cut and typed replacement of the range [min, max) by new text: the cursor is after it. Like
	 * AOSP's Editable.replace() it is an edit of the text (the GtkText's, with its filters and the change
	 * reported to the TextWatchers as typing is), not a new text */
	@Override
	void replaceText_internal(int min, int max, CharSequence newText) {
		String s = nativeText();
		int gtkStart = s.codePointCount(0, min), gtkEnd = s.codePointCount(0, max);
		String gtkText = newText.toString();
		gtk(() -> native_replaceText(widget, gtkStart, gtkEnd, gtkText));
	}
	private native void native_replaceText(long widget, int start, int end, String text);

	@Override
	public CharSequence getAccessibilityClassName() {
		return EditText.class.getName();
	}

	@Override
	public void onInitializeAccessibilityNodeInfoInternal(android.view.accessibility.AccessibilityNodeInfo info) {
		super.onInitializeAccessibilityNodeInfoInternal(info);
		info.setClassName(EditText.class.getName());
		info.setEditable(isEnabled());
	}
}
