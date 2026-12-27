package android.atl.crypto;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGeneratorSpi;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.ProviderException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.KeyAgreementSpi;
import javax.crypto.SecretKey;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.SecretKeySpec;

/**
 * RSA and EC key pairs and ECDH in libcrypto, like Conscrypt's OpenSSLRSAKeyPairGenerator, OpenSSLECKeyPairGenerator and
 * OpenSSLECDHKeyAgreement. The keys are Bouncy Castle's. Its own generator looks for the primes of an RSA key in Java,
 * which took 20 seconds and more at the first start of an app (Privacy Friendly Finance).
 */
public final class NativeKeys {
	private NativeKeys() {}

	/** the key as the native code takes it: PKCS#8 or X.509 */
	static byte[] encoded(Key key, String algorithm) throws InvalidKeyException {
		if (key == null)
			throw new InvalidKeyException(algorithm + " private or public key is null");
		String format = key instanceof PrivateKey ? "PKCS#8" : key instanceof PublicKey ? "X.509" : null;
		if (format == null)
			throw new InvalidKeyException("Need " + algorithm + " private or public key; was " + key.getClass().getName());
		byte[] encoded = format.equals(key.getFormat()) ? key.getEncoded() : null;
		if (encoded == null) { // a key that has only the numbers
			try {
				encoded = OpenSSLProvider.bouncyCastleKeyFactory(algorithm).translateKey(key).getEncoded();
			} catch (NoSuchAlgorithmException e) {
				throw new InvalidKeyException(e);
			}
		}
		if (encoded == null)
			throw new InvalidKeyException("Key cannot be encoded");
		return encoded;
	}

	private static KeyPair keyPair(String algorithm, byte[][] encoded) {
		try {
			KeyFactory factory = OpenSSLProvider.bouncyCastleKeyFactory(algorithm);
			return new KeyPair(factory.generatePublic(new X509EncodedKeySpec(encoded[1])), factory.generatePrivate(new PKCS8EncodedKeySpec(encoded[0])));
		} catch (GeneralSecurityException e) {
			throw new ProviderException(e);
		}
	}

	public static final class RSAKeyPairGenerator extends KeyPairGeneratorSpi {
		private int bits = 2048;
		private BigInteger exponent = RSAKeyGenParameterSpec.F4;

		@Override
		public void initialize(int bits, SecureRandom random) {
			if (bits < 512 || bits > 16384)
				throw new InvalidParameterException("RSA key size of " + bits + " bits");
			this.bits = bits;
		}

		@Override
		public void initialize(AlgorithmParameterSpec params, SecureRandom random) throws InvalidAlgorithmParameterException {
			if (!(params instanceof RSAKeyGenParameterSpec))
				throw new InvalidAlgorithmParameterException("Only RSAKeyGenParameterSpec supported");
			RSAKeyGenParameterSpec spec = (RSAKeyGenParameterSpec)params;
			initialize(spec.getKeysize(), random);
			if (spec.getPublicExponent() != null)
				exponent = spec.getPublicExponent();
		}

		@Override
		public KeyPair generateKeyPair() {
			return keyPair("RSA", NativeCrypto.RSA_generate_key(bits, exponent.toByteArray()));
		}
	}

	public static final class ECKeyPairGenerator extends KeyPairGeneratorSpi {
		private String curve = "prime256v1";

		@Override
		public void initialize(int bits, SecureRandom random) {
			switch (bits) {
				case 224: curve = "secp224r1"; break;
				case 256: curve = "prime256v1"; break;
				case 384: curve = "secp384r1"; break;
				case 521: curve = "secp521r1"; break;
				default: throw new InvalidParameterException("unknown key size " + bits);
			}
		}

		@Override
		public void initialize(AlgorithmParameterSpec params, SecureRandom random) throws InvalidAlgorithmParameterException {
			String name;
			if (params instanceof ECGenParameterSpec) {
				name = ((ECGenParameterSpec)params).getName();
			} else if (params instanceof ECParameterSpec) {
				try {
					AlgorithmParameters ec = AlgorithmParameters.getInstance("EC");
					ec.init(params);
					name = ec.getParameterSpec(ECGenParameterSpec.class).getName();
				} catch (GeneralSecurityException e) {
					throw new InvalidAlgorithmParameterException("unknown curve", e);
				}
			} else {
				throw new InvalidAlgorithmParameterException("parameter must be ECParameterSpec or ECGenParameterSpec");
			}
			if (name.equalsIgnoreCase("secp256r1")) // libcrypto has it only by its older name
				name = "prime256v1";
			if (!NativeCrypto.EC_curve_exists(name))
				throw new InvalidAlgorithmParameterException("unknown curve name: " + name);
			curve = name;
		}

		@Override
		public KeyPair generateKeyPair() {
			return keyPair("EC", NativeCrypto.EC_generate_key(curve));
		}
	}

	public static final class ECDHKeyAgreement extends KeyAgreementSpi {
		private byte[] privateKey;
		private byte[] secret;

		@Override
		protected void engineInit(Key key, SecureRandom random) throws InvalidKeyException {
			if (!(key instanceof PrivateKey))
				throw new InvalidKeyException("Not a private key: " + (key == null ? null : key.getClass().getName()));
			privateKey = encoded(key, "EC");
			secret = null;
		}

		@Override
		protected void engineInit(Key key, AlgorithmParameterSpec params, SecureRandom random)
		    throws InvalidKeyException, InvalidAlgorithmParameterException {
			if (params != null)
				throw new InvalidAlgorithmParameterException("No algorithm parameters supported");
			engineInit(key, random);
		}

		@Override
		protected Key engineDoPhase(Key key, boolean lastPhase) throws InvalidKeyException {
			if (privateKey == null)
				throw new IllegalStateException("Not initialized");
			if (!lastPhase)
				throw new IllegalStateException("DH only has one phase");
			if (!(key instanceof PublicKey))
				throw new InvalidKeyException("Not a public key: " + (key == null ? null : key.getClass().getName()));
			secret = NativeCrypto.ECDH(privateKey, encoded(key, "EC"));
			if (secret == null)
				throw new InvalidKeyException("Error running ECDH");
			return null;
		}

		@Override
		protected byte[] engineGenerateSecret() {
			if (secret == null)
				throw new IllegalStateException("Not initialized");
			byte[] result = secret;
			secret = null; // ready for the next doPhase() with the same private key
			return result;
		}

		@Override
		protected int engineGenerateSecret(byte[] output, int offset) throws ShortBufferException {
			if (secret != null && output.length - offset < secret.length)
				throw new ShortBufferException("Needed: " + secret.length + ", available: " + (output.length - offset));
			byte[] result = engineGenerateSecret();
			System.arraycopy(result, 0, output, offset, result.length);
			return result.length;
		}

		@Override
		protected SecretKey engineGenerateSecret(String algorithm) {
			return new SecretKeySpec(engineGenerateSecret(), algorithm);
		}
	}
}
