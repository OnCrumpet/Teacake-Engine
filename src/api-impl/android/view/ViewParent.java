package android.view;

public interface ViewParent {
	public abstract ViewParent getParent();

	public boolean isLayoutRequested();

	public void requestDisallowInterceptTouchEvent(boolean disallowIntercept);

	public abstract boolean onStartNestedScroll(View child, View target, int nestedScrollAxes);

	public boolean onNestedPreFling(View target, float velocityX, float velocityY);

	public boolean onNestedFling(View target, float velocityX, float velocityY, boolean consumed);

	public void onNestedScrollAccepted(View child, View target, int nestedScrollAxes);

	public void onNestedPreScroll(View target, int dx, int dy, int[] consumed);

	public void onNestedScroll(View target, int dxConsumed, int dyConsumed, int dxUnconsumed, int dyUnconsumed);

	public void onStopNestedScroll(View target);

	public void onDescendantInvalidated(View child, View target);

	public void bringChildToFront(View child);

	public void requestLayout();

	/** AOSP ViewParent.childHasTransientStateChanged(): a child's setHasTransientState() changed its state */
	public void childHasTransientStateChanged(View child, boolean hasTransientState);

	public View focusSearch(View v, int direction);

	public void requestChildFocus(View child, View focused);

	public void clearChildFocus(View child);

	public boolean requestSendAccessibilityEvent(View child, android.view.accessibility.AccessibilityEvent event);

	public void notifySubtreeAccessibilityStateChanged(View child, View source, int changeType);

	public boolean requestChildRectangleOnScreen(View child, android.graphics.Rect rectangle, boolean immediate);

	public boolean getChildVisibleRect(View child, android.graphics.Rect r, android.graphics.Point offset);

	public boolean showContextMenuForChild(View originalView);

	/* AOSP ViewParent.createContextMenu(): the parents add their items to the menu of a child */
	public void createContextMenu(ContextMenu menu);

	/* AOSP ViewParent.showContextMenuForChild(View, float, float): the same with the position of the press in the child */
	public boolean showContextMenuForChild(View originalView, float x, float y);

	/* AOSP ViewParent.startActionModeForChild(View, ActionMode.Callback): the primary type */
	public ActionMode startActionModeForChild(View originalView, ActionMode.Callback callback);

	/* AOSP default method: the source is not used by the parents that do not know it */
	default boolean requestChildRectangleOnScreen(View child, android.graphics.Rect rectangle, boolean immediate, int source) {
		return requestChildRectangleOnScreen(child, rectangle, immediate);
	}

	public ActionMode startActionModeForChild(View originalView, ActionMode.Callback callback, int type);

	/* the rest of AOSP's interface, answered by View and ViewGroup; the defaults are for the parents of apps' own */
	default void requestTransparentRegion(View child) {}

	default void invalidateChild(View child, android.graphics.Rect r) {
		onDescendantInvalidated(child, child);
	}

	default ViewParent invalidateChildInParent(int[] location, android.graphics.Rect r) {
		return null;
	}

	default void recomputeViewAttributes(View child) {}

	default void focusableViewAvailable(View v) {}

	default void childDrawableStateChanged(View child) {}

	default void requestFitSystemWindows() {}

	default ViewParent getParentForAccessibility() {
		return getParent();
	}

	default View keyboardNavigationClusterSearch(View currentCluster, int direction) {
		return null;
	}

	default boolean canResolveLayoutDirection() {
		return true;
	}

	default boolean isLayoutDirectionResolved() {
		return true;
	}

	default int getLayoutDirection() {
		return View.LAYOUT_DIRECTION_LTR;
	}

	default boolean canResolveTextDirection() {
		return true;
	}

	default boolean isTextDirectionResolved() {
		return true;
	}

	default int getTextDirection() {
		return View.TEXT_DIRECTION_FIRST_STRONG;
	}

	default boolean canResolveTextAlignment() {
		return true;
	}

	default boolean isTextAlignmentResolved() {
		return true;
	}

	default int getTextAlignment() {
		return View.TEXT_ALIGNMENT_GRAVITY;
	}

	default boolean onNestedPrePerformAccessibilityAction(View target, int action, android.os.Bundle arguments) {
		return false;
	}

	default android.window.OnBackInvokedDispatcher findOnBackInvokedDispatcherForChild(View child, View requester) {
		return null;
	}
}
