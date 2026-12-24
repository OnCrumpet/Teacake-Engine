package android.view.autofill;

/** AOSP VirtualViewFillInfo: the autofill hints of a virtual view */
public final class VirtualViewFillInfo {
	private final String[] mAutofillHints;

	private VirtualViewFillInfo(String[] autofillHints) {
		mAutofillHints = autofillHints;
	}

	public String[] getAutofillHints() {
		return mAutofillHints;
	}

	public static final class Builder {
		private String[] mAutofillHints;

		public Builder setAutofillHints(String... autofillHints) {
			mAutofillHints = autofillHints;
			return this;
		}

		public VirtualViewFillInfo build() {
			return new VirtualViewFillInfo(mAutofillHints);
		}
	}
}
