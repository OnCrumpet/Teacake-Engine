package android.graphics.pdf;

/** How PdfRenderer opens a document (API 35): the password of a protected one. */
public final class LoadParams {
	private final String mPassword;

	private LoadParams(String password) {
		mPassword = password;
	}

	public String getPassword() {
		return mPassword;
	}

	public static final class Builder {
		private String mPassword;

		public Builder setPassword(String password) {
			mPassword = password;
			return this;
		}

		public LoadParams build() {
			return new LoadParams(mPassword);
		}
	}
}
