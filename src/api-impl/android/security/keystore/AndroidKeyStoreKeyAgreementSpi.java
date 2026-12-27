package android.security.keystore;

import java.security.GeneralSecurityException;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyAgreementSpi;
import javax.crypto.SecretKey;
import javax.crypto.ShortBufferException;

/**
 * ECDH with AndroidKeyStore's private keys (KeyProperties.PURPOSE_AGREE_KEY), like AOSP's
 * android.security.keystore2.AndroidKeyStoreKeyAgreementSpi. keystore2 does that work there; ATL has the key material
 * and lets the default provider use it.
 */
public class AndroidKeyStoreKeyAgreementSpi extends KeyAgreementSpi {

	public static class ECDH extends AndroidKeyStoreKeyAgreementSpi {
		public ECDH() { super("ECDH", "EC"); }
	}

	private final String algorithm;
	private final String keyAlgorithm;
	private KeyAgreement agreement;

	AndroidKeyStoreKeyAgreementSpi(String algorithm, String keyAlgorithm) {
		this.algorithm = algorithm;
		this.keyAlgorithm = keyAlgorithm;
	}

	@Override
	protected void engineInit(Key key, SecureRandom random) throws InvalidKeyException {
		agreement = null;
		if (!(key instanceof AndroidKeyStorePrivateKey))
			throw new InvalidKeyException("Unsupported private key type: " + (key == null ? null : key.getClass().getName()));
		if (!keyAlgorithm.equalsIgnoreCase(key.getAlgorithm()))
			throw new InvalidKeyException("Unsupported key algorithm: " + key.getAlgorithm() + ". Only " + keyAlgorithm + " supported");
		try {
			KeyAgreement a = KeyAgreement.getInstance(algorithm);
			a.init(((AndroidKeyStorePrivateKey)key).key);
			agreement = a;
		} catch (InvalidKeyException e) {
			throw e;
		} catch (GeneralSecurityException e) {
			throw new InvalidKeyException(e);
		}
	}

	@Override
	protected void engineInit(Key key, AlgorithmParameterSpec params, SecureRandom random)
	    throws InvalidKeyException, InvalidAlgorithmParameterException {
		if (params != null)
			throw new InvalidAlgorithmParameterException("Unsupported algorithm parameters: " + params);
		engineInit(key, random);
	}

	private KeyAgreement initialized() {
		if (agreement == null)
			throw new IllegalStateException("Not initialized");
		return agreement;
	}

	@Override
	protected Key engineDoPhase(Key key, boolean lastPhase) throws InvalidKeyException {
		return initialized().doPhase(key, lastPhase);
	}

	@Override
	protected byte[] engineGenerateSecret() {
		return initialized().generateSecret();
	}

	@Override
	protected int engineGenerateSecret(byte[] sharedSecret, int offset) throws ShortBufferException {
		return initialized().generateSecret(sharedSecret, offset);
	}

	@Override
	protected SecretKey engineGenerateSecret(String algorithm) throws NoSuchAlgorithmException, InvalidKeyException {
		return initialized().generateSecret(algorithm);
	}
}
