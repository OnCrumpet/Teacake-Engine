package android.webkit;

/** AOSP android.webkit.JsResult: the answer to a dialog that a page asked for (alert(), confirm(), prompt(), leaving
 * a page); the script of the page waits for it */
public class JsResult {

	/** AOSP JsResult.ResultReceiver: hears that there is an answer */
	public interface ResultReceiver {
		void onJsResultComplete(JsResult result);
	}

	private final ResultReceiver mReceiver;
	private boolean mResult;

	public JsResult(ResultReceiver receiver) {
		mReceiver = receiver;
	}

	/** AOSP: handles the result if the user cancelled the dialog */
	public final void cancel() {
		mResult = false;
		wakeUp();
	}

	/** AOSP: handles a confirmation response from the user */
	public final void confirm() {
		mResult = true;
		wakeUp();
	}

	public final boolean getResult() {
		return mResult;
	}

	private void wakeUp() {
		mReceiver.onJsResultComplete(this);
	}
}
