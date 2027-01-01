package android.security.keystore;

import java.security.InvalidAlgorithmParameterException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.KeyGeneratorSpi;
import javax.crypto.SecretKey;

public abstract class KeyGenerator extends KeyGeneratorSpi {

	protected javax.crypto.KeyGenerator keyGenerator;
	protected AlgorithmParameterSpec params;

	private final String algorithm;
	private final int defaultKeySizeBits;

	private KeyGenerator(String algorithm, int defaultKeySizeBits) {
		this.algorithm = algorithm;
		this.defaultKeySizeBits = defaultKeySizeBits;
	}

	public static class AES extends KeyGenerator {
		public AES() {
			super("AES", 128);
		}
	}

	public static class HmacSHA1 extends KeyGenerator {
		public HmacSHA1() {
			super("HmacSHA1", 160);
		}
	}

	public static class HmacSHA224 extends KeyGenerator {
		public HmacSHA224() {
			super("HmacSHA224", 224);
		}
	}

	public static class HmacSHA256 extends KeyGenerator {
		public HmacSHA256() {
			super("HmacSHA256", 256);
		}
	}

	public static class HmacSHA384 extends KeyGenerator {
		public HmacSHA384() {
			super("HmacSHA384", 384);
		}
	}

	public static class HmacSHA512 extends KeyGenerator {
		public HmacSHA512() {
			super("HmacSHA512", 512);
		}
	}

	@Override
	protected void engineInit(AlgorithmParameterSpec params, SecureRandom random)
	    throws InvalidAlgorithmParameterException {
		try {
			keyGenerator = javax.crypto.KeyGenerator.getInstance(algorithm, "BC");
			this.params = params;
			keyGenerator.init(keySize(params, defaultKeySizeBits), random);
		} catch (NoSuchAlgorithmException | NoSuchProviderException e) {
			e.printStackTrace();
			throw new UnsupportedOperationException("Unimplemented method 'engineInit'");
		}
	}

	/* like AndroidKeyStoreKeyGeneratorSpi.engineInit: the spec's key size, or the algorithm's default
	 * (AES 128 bits, HMAC the digest's output size) */
	private static int keySize(AlgorithmParameterSpec params, int defaultKeySizeBits) {
		int keySize = ((KeyGenParameterSpec)params).getKeySize();
		return keySize > 0 ? keySize : defaultKeySizeBits;
	}

	@Override
	protected SecretKey engineGenerateKey() {
		System.out.println("generating key with alias " + ((KeyGenParameterSpec)params).getKeystoreAlias());
		SecretKey key = keyGenerator.generateKey();
		try {
			new AndroidKeyStore().engineSetKeyEntry(((KeyGenParameterSpec)params).getKeystoreAlias(), key, null, null);
			AndroidKeyStore.writeInfo(((KeyGenParameterSpec)params).getKeystoreAlias(), AndroidKeyStoreKeyInfo.describe((KeyGenParameterSpec)params));
		} catch (KeyStoreException e) {
			throw new ProviderException("Keystore key generation failed", e);
		}
		return new AndroidKeyStoreSecretKey(((KeyGenParameterSpec)params).getKeystoreAlias(), key.getEncoded(), key.getAlgorithm());
	}

	@Override
	protected void engineInit(SecureRandom random) {
		// TODO Auto-generated method stub
		throw new UnsupportedOperationException("Unimplemented method 'engineInit'");
	}

	@Override
	protected void engineInit(int keysize, SecureRandom random) {
		// TODO Auto-generated method stub
		throw new UnsupportedOperationException("Unimplemented method 'engineInit'");
	}
}
