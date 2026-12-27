package android.atl.crypto;

import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Arrays;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.IvParameterSpec;

/**
 * The stream ciphers of Conscrypt: ChaCha20 (OpenSSLCipherChaCha20) and ARC4 (OpenSSLEvpCipherARC4). doFinal() starts
 * over with the same key and nonce, as there.
 */
public abstract class OpenSSLStreamCipher extends OpenSSLCipher {
	/** writes len bytes; input and output may be the same place */
	abstract void crypt(byte[] input, int inputOffset, int len, byte[] output, int outputOffset);
	abstract void reset();

	@Override
	int updateInternal(byte[] input, int inputOffset, int inputLen, byte[] output, int outputOffset, int maximumLen)
	    throws ShortBufferException {
		if (inputLen > output.length - outputOffset)
			throw new ShortBufferException("Insufficient output space");
		if (inputLen == 0)
			return 0;
		if (overlaps(input, inputOffset, inputLen, output, outputOffset, inputLen)) {
			input = Arrays.copyOfRange(input, inputOffset, inputOffset + inputLen);
			inputOffset = 0;
		}
		crypt(input, inputOffset, inputLen, output, outputOffset);
		return inputLen;
	}

	@Override
	protected byte[] engineDoFinal(byte[] input, int inputOffset, int inputLen) {
		byte[] output = engineUpdate(input, inputOffset, inputLen);
		reset();
		return output;
	}

	@Override
	protected int engineDoFinal(byte[] input, int inputOffset, int inputLen, byte[] output, int outputOffset) throws ShortBufferException {
		if (output == null)
			throw new NullPointerException("output == null");
		int written = updateInternal(input, inputOffset, inputLen, output, outputOffset, inputLen);
		reset();
		return written;
	}

	@Override
	protected void engineSetPadding(String padding) throws NoSuchPaddingException {
		if (!padding.equalsIgnoreCase("NoPadding"))
			throw new NoSuchPaddingException("Must be NoPadding");
	}

	@Override
	protected int engineGetBlockSize() {
		return 0;
	}

	@Override
	int getOutputSizeForFinal(int inputLen) {
		return inputLen;
	}

	@Override
	int getOutputSizeForUpdate(int inputLen) {
		return inputLen;
	}

	public static final class ChaCha20 extends OpenSSLStreamCipher {
		private static final int NONCE_SIZE = 12;
		private long ctx = NativeCrypto.EVP_CIPHER_CTX_new();

		@Override
		void engineInitInternal(byte[] encodedKey, AlgorithmParameterSpec params, SecureRandom random) throws InvalidAlgorithmParameterException {
			if (params instanceof IvParameterSpec) {
				iv = ((IvParameterSpec)params).getIV();
				if (iv.length != NONCE_SIZE)
					throw new InvalidAlgorithmParameterException("IV must be 12 bytes long");
			} else if (isEncrypting()) {
				iv = randomIv(NONCE_SIZE, random);
			} else {
				throw new InvalidAlgorithmParameterException("IV must be specified when decrypting");
			}
			reset();
		}

		@Override
		void crypt(byte[] input, int inputOffset, int len, byte[] output, int outputOffset) {
			NativeCrypto.EVP_CipherUpdate(ctx, output, outputOffset, input, inputOffset, len);
		}

		@Override
		void reset() {
			byte[] counterAndNonce = new byte[4 + NONCE_SIZE]; // the block counter starts at 0
			System.arraycopy(iv, 0, counterAndNonce, 4, NONCE_SIZE);
			NativeCrypto.EVP_CipherInit(ctx, NativeCrypto.CHACHA20, encodedKey, counterAndNonce, isEncrypting(), false);
		}

		@Override
		String getBaseCipherName() {
			return "ChaCha20";
		}

		@Override
		void checkSupportedKeySize(int keySize) throws InvalidKeyException {
			if (keySize != 32)
				throw new InvalidKeyException("Unsupported key size: " + keySize + " bytes (must be 32)");
		}

		@Override
		protected void engineSetMode(String mode) throws NoSuchAlgorithmException {
			if (!mode.equalsIgnoreCase("NONE"))
				throw new NoSuchAlgorithmException("Mode must be NONE");
		}

		@Override
		protected void finalize() throws Throwable {
			try {
				NativeCrypto.EVP_CIPHER_CTX_free(ctx);
				ctx = 0;
			} finally {
				super.finalize();
			}
		}
	}

	/* in Java: libcrypto has RC4 only in its legacy module, which need not be installed */
	public static final class ARC4 extends OpenSSLStreamCipher {
		private final byte[] state = new byte[256];
		private int x, y;

		@Override
		void engineInitInternal(byte[] encodedKey, AlgorithmParameterSpec params, SecureRandom random) throws InvalidAlgorithmParameterException {
			if (params != null)
				throw new InvalidAlgorithmParameterException("ARC4 does not support parameters");
			reset();
		}

		@Override
		void crypt(byte[] input, int inputOffset, int len, byte[] output, int outputOffset) {
			for (int i = 0; i < len; i++) {
				x = (x + 1) & 0xff;
				byte a = state[x];
				y = (y + a) & 0xff;
				byte b = state[y];
				state[x] = b;
				state[y] = a;
				output[outputOffset + i] = (byte)(input[inputOffset + i] ^ state[(a + b) & 0xff]);
			}
		}

		@Override
		void reset() {
			for (int i = 0; i < 256; i++)
				state[i] = (byte)i;
			for (int i = 0, j = 0; i < 256; i++) {
				byte a = state[i];
				j = (j + a + encodedKey[i % encodedKey.length]) & 0xff;
				state[i] = state[j];
				state[j] = a;
			}
			x = y = 0;
		}

		@Override
		String getBaseCipherName() {
			return "ARCFOUR";
		}

		@Override
		void checkSupportedKeySize(int keySize) throws InvalidKeyException {
			if (keySize < 1 || keySize > 256)
				throw new InvalidKeyException("Unsupported key size: " + keySize + " bytes");
		}

		@Override
		protected void engineSetMode(String mode) throws NoSuchAlgorithmException {
			if (!mode.equalsIgnoreCase("NONE") && !mode.equalsIgnoreCase("ECB"))
				throw new NoSuchAlgorithmException("Unsupported mode " + mode);
		}
	}
}
