package android.security.keystore;

/**
 * RSA signatures with AndroidKeyStore's private keys, like AOSP's android.security.keystore2.AndroidKeyStoreRSASignatureSpi.
 */
public abstract class AndroidKeyStoreRSASignatureSpi extends AndroidKeyStoreSignatureSpiBase {

	public static final class NONEPKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public NONEPKCS1() { super("NONEwithRSA"); }
	}

	public static final class MD5PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public MD5PKCS1() { super("MD5withRSA"); }
	}

	public static final class SHA1PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public SHA1PKCS1() { super("SHA1withRSA"); }
	}

	public static final class SHA224PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public SHA224PKCS1() { super("SHA224withRSA"); }
	}

	public static final class SHA256PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public SHA256PKCS1() { super("SHA256withRSA"); }
	}

	public static final class SHA384PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public SHA384PKCS1() { super("SHA384withRSA"); }
	}

	public static final class SHA512PKCS1 extends AndroidKeyStoreRSASignatureSpi {
		public SHA512PKCS1() { super("SHA512withRSA"); }
	}

	public static final class SHA1PSS extends AndroidKeyStoreRSASignatureSpi {
		public SHA1PSS() { super("SHA1withRSA/PSS"); }
	}

	public static final class SHA224PSS extends AndroidKeyStoreRSASignatureSpi {
		public SHA224PSS() { super("SHA224withRSA/PSS"); }
	}

	public static final class SHA256PSS extends AndroidKeyStoreRSASignatureSpi {
		public SHA256PSS() { super("SHA256withRSA/PSS"); }
	}

	public static final class SHA384PSS extends AndroidKeyStoreRSASignatureSpi {
		public SHA384PSS() { super("SHA384withRSA/PSS"); }
	}

	public static final class SHA512PSS extends AndroidKeyStoreRSASignatureSpi {
		public SHA512PSS() { super("SHA512withRSA/PSS"); }
	}

	AndroidKeyStoreRSASignatureSpi(String algorithm) {
		super(algorithm, "RSA");
	}
}
