package android.atl.crypto;

import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidParameterException;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import javax.crypto.KeyGeneratorSpi;
import javax.crypto.SecretKey;
import javax.crypto.spec.DESedeKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Random secret keys, like Conscrypt's KeyGeneratorImpl.
 */
public abstract class KeyGeneratorImpl extends KeyGeneratorSpi {
	private final String algorithm;
	private SecureRandom secureRandom;
	private int keySizeBits;

	private KeyGeneratorImpl(String algorithm, int defaultKeySizeBits) {
		this.algorithm = algorithm;
		this.keySizeBits = defaultKeySizeBits;
	}

	void checkKeySize(int keySize) {
		if (keySize <= 0)
			throw new InvalidParameterException("Key size must be positive");
	}

	@Override
	protected void engineInit(SecureRandom secureRandom) {
		this.secureRandom = secureRandom;
	}

	@Override
	protected void engineInit(AlgorithmParameterSpec params, SecureRandom secureRandom) throws InvalidAlgorithmParameterException {
		if (params == null)
			throw new InvalidAlgorithmParameterException("No params provided");
		throw new InvalidAlgorithmParameterException("Unknown param type: " + params.getClass().getName());
	}

	@Override
	protected void engineInit(int keySize, SecureRandom secureRandom) {
		checkKeySize(keySize);
		this.keySizeBits = keySize;
		this.secureRandom = secureRandom;
	}

	byte[] keyData(int keySizeBits) {
		return OpenSSLCipher.randomIv((keySizeBits + 7) / 8, secureRandom);
	}

	@Override
	protected SecretKey engineGenerateKey() {
		return new SecretKeySpec(keyData(keySizeBits), algorithm);
	}

	public static final class HmacMD5 extends KeyGeneratorImpl {
		public HmacMD5() { super("HmacMD5", 128); }
	}

	public static final class HmacSHA1 extends KeyGeneratorImpl {
		public HmacSHA1() { super("HmacSHA1", 160); }
	}

	public static final class HmacSHA224 extends KeyGeneratorImpl {
		public HmacSHA224() { super("HmacSHA224", 224); }
	}

	public static final class HmacSHA256 extends KeyGeneratorImpl {
		public HmacSHA256() { super("HmacSHA256", 256); }
	}

	public static final class HmacSHA384 extends KeyGeneratorImpl {
		public HmacSHA384() { super("HmacSHA384", 384); }
	}

	public static final class HmacSHA512 extends KeyGeneratorImpl {
		public HmacSHA512() { super("HmacSHA512", 512); }
	}

	public static final class AES extends KeyGeneratorImpl {
		public AES() { super("AES", 128); }

		@Override
		void checkKeySize(int keySize) {
			if (keySize != 128 && keySize != 192 && keySize != 256)
				throw new InvalidParameterException("Key size must be either 128, 192, or 256 bits");
		}
	}

	public static final class DESEDE extends KeyGeneratorImpl {
		public DESEDE() { super("DESEDE", 168); }

		@Override
		void checkKeySize(int keySize) {
			if (keySize != 112 && keySize != 168)
				throw new InvalidParameterException("Key size must be either 112 or 168 bits");
		}

		@Override
		byte[] keyData(int keySize) {
			byte[] key = super.keyData(8 * DESedeKeySpec.DES_EDE_KEY_LEN);
			for (int i = 0; i < key.length; i++)
				if (Integer.bitCount(key[i] & 0xff) % 2 == 0)
					key[i] ^= 1; // odd parity
			if (keySize == 112)
				System.arraycopy(key, 0, key, 16, 8);
			return key;
		}
	}

	public static final class ARC4 extends KeyGeneratorImpl {
		public ARC4() { super("ARC4", 128); }

		@Override
		void checkKeySize(int keySize) {
			if (keySize < 40 || keySize > 2048)
				throw new InvalidParameterException("Key size must be between 40 and 2048 bits");
		}
	}

	public static final class ChaCha20 extends KeyGeneratorImpl {
		public ChaCha20() { super("ChaCha20", 256); }

		@Override
		void checkKeySize(int keySize) {
			if (keySize != 256)
				throw new InvalidParameterException("Key size must be 256 bits");
		}
	}
}
