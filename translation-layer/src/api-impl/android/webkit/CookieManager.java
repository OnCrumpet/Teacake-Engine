package android.webkit;

import android.atl.ATLLoadedApp;
import android.content.Context;
import android.util.Log;
import android.webkit.WebView;
import java.util.Locale;
import java.util.Objects;

public class CookieManager {
	static {
		System.loadLibrary("atl_webview");
	}

	private static final String TAG = "CookieManager";
	/* AwCookieManager / AwSettings: cookies are accepted, third-party cookies only where a WebView allows them
	 * (default off for apps since Android 5). WebKit has one policy for all views: third-party cookies are
	 * accepted while one WebView allows them. */
	private static boolean acceptCookie = true;
	private static final java.util.Map<WebView, Boolean> acceptThirdParty = new java.util.WeakHashMap<>();


	public static CookieManager getInstance() {
		// HACK: disable NewPipe's WebView based PoToken generator for now
		if (ATLLoadedApp.getPrimaryApplication().pkg.packageName.equals("org.schabi.newpipe")) {
			throw new RuntimeException("CookieManager not yet fully implemented");
		}
		try { // also handle NewPipe forks which can have a different packagename
			ATLLoadedApp.getPrimaryApplication().loadClass(
			    "org.schabi.newpipe.util.potoken.PoTokenWebView");
			throw new RuntimeException("CookieManager not yet fully implemented");
		} catch (ClassNotFoundException e) {
		}
		// AOSP CookieManager.getInstance() = WebViewFactory.getProvider().getCookieManager(): the provider sets up
		// the WebView's data directory, where the cookies are kept
		WebView.getFactory();
		return new CookieManager();
	}

	public void removeAllCookies(ValueCallback<Boolean> callback) {
		native_removeAllCookies();
		if (callback != null)
			callback.onReceiveValue(true);
	}

	/* AOSP (Chromium AwCookieManager.removeSessionCookies()): removes the cookies without an expiry date; the
	 * callback gets whether any was removed */
	public void removeSessionCookies(ValueCallback<Boolean> callback) {
		boolean removed = native_removeSessionCookies();
		if (callback != null)
			callback.onReceiveValue(removed);
	}

	public void removeExpiredCookie() {}

	public void removeAllCookie() {
		native_removeAllCookies();
	}

	/* AOSP (WebViewChromium CookieManagerAdapter): removeSessionCookies() without callback */
	public void removeSessionCookie() {
		removeSessionCookies(null);
	}

	/* AOSP (Chromium AwCookieManager.flushCookieStore()): the cookies set so far are in the persistent store when
	 * this returns */
	public void flush() {
		native_flush();
	}

	public boolean hasCookies() {
		return native_hasCookies();
	}

	/* AOSP (Chromium CookieManagerAdapter.getCookie() -> AwCookieManager.getCookieWithUrlFixup()): the URL fixup
	 * matches a pattern against the URL, so a null URL throws a NullPointerException */
	public String getCookie(String url) {
		Objects.requireNonNull(url, "url");
		return native_getCookie(isHostName(url) ? "http://" + url + "/" : url);
	}

	/* AOSP (Chromium AwCookieManager.guessInputType()): apps may give a bare host name where a URL belongs */
	private static boolean isHostName(String url) {
		if (url.isEmpty() || url.equals("."))
			return false;
		for (int i = 0; i < url.length(); i++)
			if (":/?#@[]\\ ".indexOf(url.charAt(i)) >= 0)
				return false;
		return true;
	}

	/* AOSP (Chromium AwCookieManager.fixupPossibleBareHostnameToUrlValue()): ".example.org" sets the cookie for the
	 * whole domain */
	private static boolean setFixedCookie(String url, String value) {
		if (isHostName(url)) {
			String host = url;
			if (url.startsWith(".")) {
				host = url.substring(1);
				if (!value.toLowerCase(Locale.ROOT).matches("(?s)^.*;\\s*domain=.*$"))
					value += (value.matches("(?s)^.*;\\s*$") ? "" : ";") + " Domain=" + url;
			}
			url = "http://" + host + "/";
		}
		return native_setCookie(url, value);
	}

	/* AOSP CookieManager.setCookie(): value is a Set-Cookie header, an invalid one is ignored. As Chromium's
	 * CookieManagerAdapter: a null value is only logged (the callback hears nothing), and the URL fixup
	 * (AwCookieManager.fixupUrlValue()) matches a pattern against the URL, so a null URL throws a
	 * NullPointerException */
	public void setCookie(String url, String value) {
		if (value == null) {
			Log.e(TAG, "Not setting cookie with null value for URL: " + url);
			return;
		}
		Objects.requireNonNull(url, "url");
		setFixedCookie(url, value);
	}

	public void setCookie(String url, String value, ValueCallback<Boolean> callback) {
		if (value == null) {
			Log.e(TAG, "Not setting cookie with null value for URL: " + url);
			return;
		}
		Objects.requireNonNull(url, "url");
		boolean set = setFixedCookie(url, value);
		if (callback != null)
			callback.onReceiveValue(set);
	}

	public void setAcceptCookie(boolean accept) {
		synchronized (CookieManager.class) {
			acceptCookie = accept;
			updateAcceptPolicy();
		}
	}

	public boolean acceptCookie() {
		synchronized (CookieManager.class) {
			return acceptCookie;
		}
	}

	public boolean acceptThirdPartyCookies(WebView webview) {
		synchronized (CookieManager.class) {
			Boolean accept = acceptThirdParty.get(webview);
			return accept != null && accept;
		}
	}

	public void setAcceptThirdPartyCookies(WebView webView, boolean accept) {
		synchronized (CookieManager.class) {
			acceptThirdParty.put(webView, accept);
			updateAcceptPolicy();
		}
	}

	private static void updateAcceptPolicy() {
		/* WebKitCookieAcceptPolicy: ALWAYS 0, NEVER 1, NO_THIRD_PARTY 2 */
		native_setAcceptPolicy(!acceptCookie ? 1 : acceptThirdParty.containsValue(Boolean.TRUE) ? 0 : 2);
	}

	public static void setAcceptFileSchemeCookies(boolean accept) {}

	private native String native_getCookie(String url);
	private static native boolean native_setCookie(String url, String value);
	private static native void native_removeAllCookies();
	private static native boolean native_hasCookies();
	private static native boolean native_removeSessionCookies();
	private static native void native_setAcceptPolicy(int policy);
	private static native void native_flush();

	/* AOSP CookieManager.allowFileSchemeCookies(): file scheme cookies are off by default */
	public static boolean allowFileSchemeCookies() {
		return false;
	}
}
