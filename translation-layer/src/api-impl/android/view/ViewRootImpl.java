package android.view;

/**
 * AOSP's hidden root of a window's views. Apps that were built against it (launchers from AOSP's Launcher3)
 * ask View.getViewRootImpl() for it to blur what is behind them and go on without when it is null, as it is
 * for a view without a window; ATL's windows have no such object.
 */
public final class ViewRootImpl {
	private ViewRootImpl() {
	}
}
