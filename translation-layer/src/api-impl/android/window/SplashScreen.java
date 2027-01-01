package android.window;

import android.annotation.NonNull;
import android.annotation.StyleRes;

/* AOSP: SplashScreen of an Activity. ATL shows no splash screen. */
public interface SplashScreen {
	// constants of API 36 that native code and reflection look up by name
	public static final int SPLASH_SCREEN_STYLE_ICON = 1;
	public static final int SPLASH_SCREEN_STYLE_SOLID_COLOR = 0;

	void setOnExitAnimationListener(@NonNull SplashScreen.OnExitAnimationListener listener);

	void clearOnExitAnimationListener();

	void setSplashScreenTheme(@StyleRes int themeId);

	interface OnExitAnimationListener {
		void onSplashScreenExit(@NonNull SplashScreenView view);
	}
}
