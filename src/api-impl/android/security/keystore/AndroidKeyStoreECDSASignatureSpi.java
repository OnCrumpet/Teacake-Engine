package android.security.keystore;

/**
 * ECDSA signatures of AndroidKeyStoreBCWorkaroundProvider, like AOSP's android.security.keystore2.AndroidKeyStoreECDSASignatureSpi
 * (NONEwithECDSA truncates the input to the group size in the default provider as keystore2 does).
 */
public abstract class AndroidKeyStoreECDSASignatureSpi extends AndroidKeyStoreSignatureSpiBase {

	public static final class NONE extends AndroidKeyStoreECDSASignatureSpi {
		public NONE() { super("NONEwithECDSA"); }
	}

	public static final class SHA1 extends AndroidKeyStoreECDSASignatureSpi {
		public SHA1() { super("SHA1withECDSA"); }
	}

	public static final class SHA224 extends AndroidKeyStoreECDSASignatureSpi {
		public SHA224() { super("SHA224withECDSA"); }
	}

	public static final class SHA256 extends AndroidKeyStoreECDSASignatureSpi {
		public SHA256() { super("SHA256withECDSA"); }
	}

	public static final class SHA384 extends AndroidKeyStoreECDSASignatureSpi {
		public SHA384() { super("SHA384withECDSA"); }
	}

	public static final class SHA512 extends AndroidKeyStoreECDSASignatureSpi {
		public SHA512() { super("SHA512withECDSA"); }
	}

	AndroidKeyStoreECDSASignatureSpi(String algorithm) {
		super(algorithm, "EC");
	}
}
