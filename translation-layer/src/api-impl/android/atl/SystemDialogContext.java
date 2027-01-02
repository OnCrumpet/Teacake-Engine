package android.atl;

import android.content.Context;
import android.content.res.Resources;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;

/**
 * For dialogs that Android's own programs show over an app (SystemUI, VpnDialogs): neither the app's theme nor the
 * views its LayoutInflater factory puts in the place of buttons and texts, whose colors may not fit.
 */
public final class SystemDialogContext extends ContextThemeWrapper {
	private LayoutInflater inflater;

	public SystemDialogContext(Context base) {
		super(base, theme(base));
	}

	/** for a dialog over the page that is shown, also when `context` is the application */
	public static SystemDialogContext over(Context context) {
		return new SystemDialogContext(ScreenLock.window(context));
	}

	private static Resources.Theme theme(Context base) {
		Resources.Theme theme = base.getResources().newTheme();
		theme.applyStyle(com.android.internal.R.style.Theme_Material_Light_Dialog_Alert, true);
		return theme;
	}

	@Override
	public Object getSystemService(String name) {
		if (!LAYOUT_INFLATER_SERVICE.equals(name))
			return super.getSystemService(name);
		if (inflater == null)
			inflater = LayoutInflater.from(getApplicationContext()).cloneInContext(this);
		return inflater;
	}
}
