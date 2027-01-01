package android.webkit;

/** AOSP android.webkit.JsPromptResult: the answer to prompt(), with the text */
public class JsPromptResult extends JsResult {
	private String mStringResult;

	public JsPromptResult(ResultReceiver receiver) {
		super(receiver);
	}

	/** AOSP: handles a confirmation response from the user */
	public void confirm(String result) {
		mStringResult = result;
		confirm();
	}

	public String getStringResult() {
		return mStringResult;
	}
}
