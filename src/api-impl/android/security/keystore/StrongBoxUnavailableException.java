package android.security.keystore;

import java.security.ProviderException;

public class StrongBoxUnavailableException extends ProviderException {
	public StrongBoxUnavailableException() {
		super("No StrongBox available");
	}

	public StrongBoxUnavailableException(String message) {
		super(message, new java.security.KeyStoreException("No StrongBox available"));
	}

	public StrongBoxUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}
}
