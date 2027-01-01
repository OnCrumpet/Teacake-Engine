package android.atl.crypto;

import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.InvalidParameterSpecException;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.CipherSpi;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * RSA encryption in libcrypto, after Conscrypt's OpenSSLCipherRSA. Bouncy Castle computes the same in Java, for which a
 * slow computer takes a second or more with a private key.
 */
public abstract class RSACipher extends CipherSpi {
	private static final byte[] EMPTY = new byte[0];

	final int padding;
	private byte[] key; // PKCS#8 or X.509
	private boolean privateKey;
	private boolean encrypting;
	private byte[] buffer;
	private int buffered;
	private boolean inputTooLarge;

	RSACipher(int padding) {
		this.padding = padding;
	}

	/* the bytes of a block that the padding needs */
	abstract int overhead();

	byte[] crypt(byte[] input) throws BadPaddingException, IllegalBlockSizeException {
		return NativeCrypto.RSA_crypt(key, privateKey, encrypting, padding, 0, 0, null, input);
	}

	final byte[] encodedKey() {
		return key;
	}

	final boolean isEncrypting() {
		return encrypting;
	}

	private int keySize() {
		if (buffer == null)
			throw new IllegalStateException("cipher is not initialized");
		return buffer.length;
	}

	@Override
	protected void engineSetMode(String mode) throws NoSuchAlgorithmException {
		if (!mode.equalsIgnoreCase("NONE") && !mode.equalsIgnoreCase("ECB"))
			throw new NoSuchAlgorithmException("mode not supported: " + mode);
	}

	/* every padding has its own transformation */
	@Override
	protected void engineSetPadding(String padding) throws NoSuchPaddingException {
		throw new NoSuchPaddingException("padding not supported: " + padding);
	}

	@Override
	protected int engineGetBlockSize() {
		return encrypting ? keySize() - overhead() : keySize();
	}

	@Override
	protected int engineGetOutputSize(int inputLen) {
		return encrypting ? keySize() : keySize() - overhead();
	}

	@Override
	protected byte[] engineGetIV() {
		return null;
	}

	@Override
	protected AlgorithmParameters engineGetParameters() {
		return null;
	}

	void checkKey(boolean encrypting, Key key) throws InvalidKeyException {}

	final void init(int opmode, Key key) throws InvalidKeyException {
		if (opmode == Cipher.ENCRYPT_MODE || opmode == Cipher.WRAP_MODE)
			encrypting = true;
		else if (opmode == Cipher.DECRYPT_MODE || opmode == Cipher.UNWRAP_MODE)
			encrypting = false;
		else
			throw new InvalidParameterException("Unsupported opmode " + opmode);
		checkKey(encrypting, key);
		privateKey = key instanceof PrivateKey;
		this.key = NativeKeys.encoded(key, "RSA");
		buffer = new byte[(((RSAKey)key).getModulus().bitLength() + 7) / 8];
		buffered = 0;
		inputTooLarge = false;
	}

	@Override
	protected int engineGetKeySize(Key key) throws InvalidKeyException {
		if (!(key instanceof RSAKey))
			throw new InvalidKeyException("Need RSA private or public key");
		return ((RSAKey)key).getModulus().bitLength();
	}

	@Override
	protected void engineInit(int opmode, Key key, SecureRandom random) throws InvalidKeyException {
		init(opmode, key);
	}

	@Override
	protected void engineInit(int opmode, Key key, AlgorithmParameterSpec params, SecureRandom random)
	    throws InvalidKeyException, InvalidAlgorithmParameterException {
		if (params != null)
			throw new InvalidAlgorithmParameterException("unknown param type: " + params.getClass().getName());
		init(opmode, key);
	}

	@Override
	protected void engineInit(int opmode, Key key, AlgorithmParameters params, SecureRandom random)
	    throws InvalidKeyException, InvalidAlgorithmParameterException {
		if (params != null)
			throw new InvalidAlgorithmParameterException("unknown param type: " + params.getClass().getName());
		init(opmode, key);
	}

	@Override
	protected byte[] engineUpdate(byte[] input, int offset, int len) {
		if (buffered + len > buffer.length) {
			inputTooLarge = true;
			return EMPTY;
		}
		System.arraycopy(input, offset, buffer, buffered, len);
		buffered += len;
		return EMPTY;
	}

	@Override
	protected int engineUpdate(byte[] input, int offset, int len, byte[] output, int outputOffset) {
		engineUpdate(input, offset, len);
		return 0;
	}

	@Override
	protected byte[] engineDoFinal(byte[] input, int offset, int len) throws IllegalBlockSizeException, BadPaddingException {
		if (input != null)
			engineUpdate(input, offset, len);
		int size = buffered;
		boolean tooLarge = inputTooLarge;
		buffered = 0;
		inputTooLarge = false; // Conscrypt stays unusable until the next init()
		if (tooLarge)
			throw new IllegalBlockSizeException("input must be under " + buffer.length + " bytes");
		byte[] block;
		if (padding == NativeCrypto.RSA_NO_PADDING) { // a number, so a short one gets zeros in front
			block = new byte[buffer.length];
			System.arraycopy(buffer, 0, block, block.length - size, size);
		} else {
			block = Arrays.copyOf(buffer, size);
		}
		return crypt(block);
	}

	@Override
	protected int engineDoFinal(byte[] input, int offset, int len, byte[] output, int outputOffset)
	    throws ShortBufferException, IllegalBlockSizeException, BadPaddingException {
		byte[] result = engineDoFinal(input, offset, len);
		if (outputOffset + result.length > output.length)
			throw new ShortBufferException("output buffer is too small " + output.length + " < " + (outputOffset + result.length));
		System.arraycopy(result, 0, output, outputOffset, result.length);
		return result.length;
	}

	@Override
	protected byte[] engineWrap(Key key) throws IllegalBlockSizeException, InvalidKeyException {
		try {
			byte[] encoded = key.getEncoded();
			return engineDoFinal(encoded, 0, encoded.length);
		} catch (BadPaddingException e) {
			IllegalBlockSizeException newE = new IllegalBlockSizeException();
			newE.initCause(e);
			throw newE;
		}
	}

	@Override
	protected Key engineUnwrap(byte[] wrappedKey, String algorithm, int type) throws InvalidKeyException, NoSuchAlgorithmException {
		try {
			byte[] encoded = engineDoFinal(wrappedKey, 0, wrappedKey.length);
			switch (type) {
				case Cipher.PUBLIC_KEY: return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(encoded));
				case Cipher.PRIVATE_KEY: return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(encoded));
				case Cipher.SECRET_KEY: return new SecretKeySpec(encoded, algorithm);
				default: throw new UnsupportedOperationException("wrappedKeyType == " + type);
			}
		} catch (IllegalBlockSizeException | BadPaddingException | InvalidKeySpecException e) {
			throw new InvalidKeyException(e);
		}
	}

	public static final class Raw extends RSACipher {
		public Raw() { super(NativeCrypto.RSA_NO_PADDING); }

		@Override
		int overhead() {
			return 0;
		}
	}

	public static final class PKCS1 extends RSACipher {
		public PKCS1() { super(NativeCrypto.RSA_PKCS1_PADDING); }

		@Override
		int overhead() {
			return 11;
		}
	}

	public static class OAEP extends RSACipher {
		private int md;
		private int mgfMd;
		private byte[] label;

		OAEP(int md) {
			super(NativeCrypto.RSA_OAEP_PADDING);
			this.md = md;
			this.mgfMd = md;
		}

		@Override
		int overhead() {
			return 2 * NativeCrypto.DIGEST_SIZES[md] + 2;
		}

		@Override
		byte[] crypt(byte[] input) throws BadPaddingException, IllegalBlockSizeException {
			return NativeCrypto.RSA_crypt(encodedKey(), !isEncrypting(), isEncrypting(), padding, md, mgfMd, label, input);
		}

		@Override
		void checkKey(boolean encrypting, Key key) throws InvalidKeyException {
			if (encrypting && !(key instanceof PublicKey))
				throw new InvalidKeyException("Only public keys may be used to encrypt");
			if (!encrypting && !(key instanceof PrivateKey))
				throw new InvalidKeyException("Only private keys may be used to decrypt");
		}

		@Override
		protected void engineInit(int opmode, Key key, AlgorithmParameterSpec params, SecureRandom random)
		    throws InvalidKeyException, InvalidAlgorithmParameterException {
			if (params != null) {
				if (!(params instanceof OAEPParameterSpec))
					throw new InvalidAlgorithmParameterException("Only OAEPParameterSpec accepted in OAEP mode");
				OAEPParameterSpec spec = (OAEPParameterSpec)params;
				String mgf = spec.getMGFAlgorithm();
				if ((!"MGF1".equalsIgnoreCase(mgf) && !"1.2.840.113549.1.1.8".equals(mgf)) || !(spec.getMGFParameters() instanceof MGF1ParameterSpec))
					throw new InvalidAlgorithmParameterException("Only MGF1 supported as mask generation function");
				if (!(spec.getPSource() instanceof PSource.PSpecified))
					throw new InvalidAlgorithmParameterException("Only PSpecified accepted for PSource");
				md = NativeCrypto.digest(spec.getDigestAlgorithm());
				mgfMd = NativeCrypto.digest(((MGF1ParameterSpec)spec.getMGFParameters()).getDigestAlgorithm());
				label = ((PSource.PSpecified)spec.getPSource()).getValue();
			}
			init(opmode, key);
		}

		@Override
		protected void engineInit(int opmode, Key key, AlgorithmParameters params, SecureRandom random)
		    throws InvalidKeyException, InvalidAlgorithmParameterException {
			try {
				engineInit(opmode, key, params == null ? null : params.getParameterSpec(OAEPParameterSpec.class), random);
			} catch (InvalidParameterSpecException e) {
				throw new InvalidAlgorithmParameterException("Only OAEP parameters are supported", e);
			}
		}

		@Override
		protected AlgorithmParameters engineGetParameters() {
			try {
				AlgorithmParameters params = AlgorithmParameters.getInstance("OAEP");
				params.init(new OAEPParameterSpec(NativeCrypto.DIGESTS[md], "MGF1", new MGF1ParameterSpec(NativeCrypto.DIGESTS[mgfMd]),
				                                  label == null ? PSource.PSpecified.DEFAULT : new PSource.PSpecified(label)));
				return params;
			} catch (GeneralSecurityException e) {
				throw new RuntimeException("No providers of AlgorithmParameters.OAEP available", e);
			}
		}
	}

	public static final class OAEP_SHA1 extends OAEP {
		public OAEP_SHA1() { super(NativeCrypto.SHA1); }
	}

	public static final class OAEP_SHA224 extends OAEP {
		public OAEP_SHA224() { super(NativeCrypto.SHA224); }
	}

	public static final class OAEP_SHA256 extends OAEP {
		public OAEP_SHA256() { super(NativeCrypto.SHA256); }
	}

	public static final class OAEP_SHA384 extends OAEP {
		public OAEP_SHA384() { super(NativeCrypto.SHA384); }
	}

	public static final class OAEP_SHA512 extends OAEP {
		public OAEP_SHA512() { super(NativeCrypto.SHA512); }
	}
}
