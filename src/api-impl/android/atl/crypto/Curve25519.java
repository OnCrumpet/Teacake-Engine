package android.atl.crypto;

import java.math.BigInteger;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.Key;
import java.security.KeyFactorySpi;
import java.security.KeyPair;
import java.security.KeyPairGeneratorSpi;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.security.interfaces.XECPrivateKey;
import java.security.interfaces.XECPublicKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.EncodedKeySpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.security.spec.XECPrivateKeySpec;
import java.security.spec.XECPublicKeySpec;
import java.util.Arrays;
import java.util.Optional;
import javax.crypto.KeyAgreementSpi;
import javax.crypto.SecretKey;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.SecretKeySpec;

/**
 * X25519 key agreement ("XDH") and Ed25519 signatures ("EdDSA") in libcrypto, like Conscrypt's OpenSSLXDH* and
 * OpenSslEdDsa* classes: the same algorithm names, encodings (X.509, PKCS#8 and the 32 bytes as "raw") and errors.
 */
public final class Curve25519 {
	private Curve25519() {}

	static final int KEY_SIZE = 32;

	/* the last byte of the OIDs 1.3.101.110 and 1.3.101.112 */
	private static final byte X25519 = 0x6e;
	private static final byte ED25519 = 0x70;

	private static byte[] concat(byte[] a, byte[] b) {
		byte[] result = Arrays.copyOf(a, a.length + b.length);
		System.arraycopy(b, 0, result, a.length, b.length);
		return result;
	}

	private static boolean hasPrefix(byte[] array, byte[] prefix) {
		return array.length >= prefix.length && Arrays.equals(Arrays.copyOf(array, prefix.length), prefix);
	}

	/* SubjectPublicKeyInfo and PrivateKeyInfo (RFC 8410) up to the key's bytes */
	private static byte[] publicPrefix(byte oid) {
		return new byte[] {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, oid, 0x03, 0x21, 0x00};
	}

	private static byte[] privatePrefix(byte oid) {
		return new byte[] {0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, oid, 0x04, 0x22, 0x04, 0x20};
	}

	private static byte[] parsePublic(byte oid, EncodedKeySpec spec) throws InvalidKeySpecException {
		byte[] encoded = spec.getEncoded();
		if ("X.509".equals(spec.getFormat())) {
			byte[] prefix = publicPrefix(oid);
			if (!hasPrefix(encoded, prefix))
				throw new InvalidKeySpecException("Invalid format");
			encoded = Arrays.copyOfRange(encoded, prefix.length, encoded.length);
		} else if (!"raw".equalsIgnoreCase(spec.getFormat())) {
			throw new InvalidKeySpecException("Encoding must be in X.509 or raw format");
		}
		if (encoded.length != KEY_SIZE)
			throw new InvalidKeySpecException("Invalid key size");
		return encoded;
	}

	private static byte[] parsePrivate(byte oid, EncodedKeySpec spec) throws InvalidKeySpecException {
		byte[] encoded = spec.getEncoded();
		if ("PKCS#8".equals(spec.getFormat())) {
			/* version 1 (RFC 5958) has another version and total length, and attributes or the public key at the end */
			byte[] prefix = privatePrefix(oid);
			if (encoded.length < prefix.length + KEY_SIZE || encoded[0] != 0x30 || encoded[1] != encoded.length - 2 || (encoded[4] != 0 && encoded[4] != 1))
				throw new InvalidKeySpecException("Invalid format");
			for (int i = 2; i < prefix.length; i++)
				if (i != 4 && encoded[i] != prefix[i])
					throw new InvalidKeySpecException("Invalid format");
			encoded = Arrays.copyOfRange(encoded, prefix.length, prefix.length + KEY_SIZE);
		} else if (!"raw".equalsIgnoreCase(spec.getFormat())) {
			throw new InvalidKeySpecException("Encoding must be in PKCS#8 or raw format");
		}
		if (encoded.length != KEY_SIZE)
			throw new InvalidKeySpecException("Invalid key size");
		return encoded;
	}

	/* the coordinate as a number: little endian, and the top bit does not count (RFC 7748 section 5) */
	private static BigInteger decodeCoordinate(byte[] raw) {
		byte[] bigEndian = new byte[raw.length];
		for (int i = 0; i < raw.length; i++)
			bigEndian[i] = raw[raw.length - 1 - i];
		bigEndian[0] &= 0x7f;
		return new BigInteger(1, bigEndian);
	}

	private static byte[] encodeCoordinate(BigInteger u) throws InvalidKeySpecException {
		if (u.signum() < 0 || u.bitLength() > 8 * KEY_SIZE)
			throw new InvalidKeySpecException("Invalid key size");
		byte[] bigEndian = u.toByteArray();
		byte[] raw = new byte[KEY_SIZE];
		for (int i = 0; i < raw.length && i < bigEndian.length; i++)
			raw[i] = bigEndian[bigEndian.length - 1 - i];
		return raw;
	}

	/* ---- keys ---- */

	/* serialized with their encoded form (java.security.KeyRep), as the keys of other providers */
	private static abstract class PublicKeyBase implements PublicKey {
		final byte[] raw;
		private final byte oid;

		PublicKeyBase(byte oid, byte[] raw) {
			this.oid = oid;
			this.raw = raw;
		}

		@Override
		public String getFormat() {
			return "X.509";
		}

		@Override
		public byte[] getEncoded() {
			return concat(publicPrefix(oid), raw);
		}

		@Override
		public boolean equals(Object o) {
			return o != null && o.getClass() == getClass() && Arrays.equals(raw, ((PublicKeyBase)o).raw);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(raw);
		}

		Object writeReplace() {
			return new java.security.KeyRep(java.security.KeyRep.Type.PUBLIC, getAlgorithm(), getFormat(), getEncoded());
		}
	}

	private static abstract class PrivateKeyBase implements PrivateKey {
		private byte[] raw;
		private final byte oid;

		PrivateKeyBase(byte oid, byte[] raw) {
			this.oid = oid;
			this.raw = raw;
		}

		byte[] raw() {
			if (raw == null)
				throw new IllegalStateException("key is destroyed");
			return raw;
		}

		@Override
		public String getFormat() {
			return "PKCS#8";
		}

		@Override
		public byte[] getEncoded() {
			return concat(privatePrefix(oid), raw());
		}

		@Override
		public void destroy() {
			if (raw != null)
				Arrays.fill(raw, (byte)0);
			raw = null;
		}

		@Override
		public boolean isDestroyed() {
			return raw == null;
		}

		@Override
		public boolean equals(Object o) {
			return o != null && o.getClass() == getClass() && MessageDigest.isEqual(raw, ((PrivateKeyBase)o).raw);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(raw);
		}

		Object writeReplace() {
			return new java.security.KeyRep(java.security.KeyRep.Type.PRIVATE, getAlgorithm(), getFormat(), getEncoded());
		}
	}

	static final class X25519PublicKey extends PublicKeyBase implements XECPublicKey {
		X25519PublicKey(byte[] raw) { super(X25519, raw); }

		@Override
		public String getAlgorithm() {
			return "XDH";
		}

		@Override
		public BigInteger getU() {
			return decodeCoordinate(raw);
		}

		@Override
		public AlgorithmParameterSpec getParams() {
			return NamedParameterSpec.X25519;
		}
	}

	static final class X25519PrivateKey extends PrivateKeyBase implements XECPrivateKey {
		X25519PrivateKey(byte[] raw) { super(X25519, raw); }

		@Override
		public String getAlgorithm() {
			return "XDH";
		}

		@Override
		public Optional<byte[]> getScalar() {
			return isDestroyed() ? Optional.<byte[]>empty() : Optional.of(raw().clone());
		}

		@Override
		public AlgorithmParameterSpec getParams() {
			return NamedParameterSpec.X25519;
		}
	}

	/* Conscrypt's Ed25519 keys name their algorithm by its OID, for the sake of AndroidKeyStore */
	static final class Ed25519PublicKey extends PublicKeyBase {
		Ed25519PublicKey(byte[] raw) { super(ED25519, raw); }

		@Override
		public String getAlgorithm() {
			return "1.3.101.112";
		}
	}

	static final class Ed25519PrivateKey extends PrivateKeyBase {
		Ed25519PrivateKey(byte[] raw) { super(ED25519, raw); }

		@Override
		public String getAlgorithm() {
			return "1.3.101.112";
		}
	}

	/* ---- KeyPairGenerator ---- */

	private static abstract class Generator extends KeyPairGeneratorSpi {
		private final String name;
		private SecureRandom random;

		Generator(String name) {
			this.name = name;
		}

		abstract KeyPair keyPair(byte[] privateKey);

		@Override
		public KeyPair generateKeyPair() {
			return keyPair(OpenSSLCipher.randomIv(KEY_SIZE, random));
		}

		@Override
		public void initialize(int keysize, SecureRandom random) {
			if (keysize != 255)
				throw new InvalidParameterException("Only " + name + " supported");
			this.random = random;
		}

		/* newer Conscrypt takes no parameters at all; the standard name of the only curve does no harm */
		@Override
		public void initialize(AlgorithmParameterSpec params, SecureRandom random) throws InvalidAlgorithmParameterException {
			if (!(params instanceof NamedParameterSpec) || !((NamedParameterSpec)params).getName().equalsIgnoreCase(name))
				throw new InvalidAlgorithmParameterException("Only " + name + " supported");
			this.random = random;
		}
	}

	public static final class XDHKeyPairGenerator extends Generator {
		public XDHKeyPairGenerator() { super("X25519"); }

		@Override
		KeyPair keyPair(byte[] privateKey) {
			return new KeyPair(new X25519PublicKey(NativeCrypto.EVP_PKEY_public_from_private(true, privateKey)), new X25519PrivateKey(privateKey));
		}
	}

	public static final class EdDSAKeyPairGenerator extends Generator {
		public EdDSAKeyPairGenerator() { super("Ed25519"); }

		@Override
		KeyPair keyPair(byte[] privateKey) {
			return new KeyPair(new Ed25519PublicKey(NativeCrypto.EVP_PKEY_public_from_private(false, privateKey)), new Ed25519PrivateKey(privateKey));
		}
	}

	/* ---- KeyFactory ---- */

	private static abstract class Factory extends KeyFactorySpi {
		abstract PublicKey publicKey(EncodedKeySpec spec) throws InvalidKeySpecException;
		abstract PrivateKey privateKey(EncodedKeySpec spec) throws InvalidKeySpecException;

		@Override
		protected PublicKey engineGeneratePublic(KeySpec spec) throws InvalidKeySpecException {
			if (spec instanceof EncodedKeySpec)
				return publicKey((EncodedKeySpec)spec);
			throw new InvalidKeySpecException("Must use X509EncodedKeySpec or Raw EncodedKeySpec; was " + (spec == null ? null : spec.getClass().getName()));
		}

		@Override
		protected PrivateKey engineGeneratePrivate(KeySpec spec) throws InvalidKeySpecException {
			if (spec instanceof EncodedKeySpec)
				return privateKey((EncodedKeySpec)spec);
			throw new InvalidKeySpecException("Must use PKCS8EncodedKeySpec or Raw EncodedKeySpec; was " + (spec == null ? null : spec.getClass().getName()));
		}

		@Override
		protected Key engineTranslateKey(Key key) throws InvalidKeyException {
			if (key == null)
				throw new InvalidKeyException("key == null");
			if (key instanceof PublicKeyBase || key instanceof PrivateKeyBase)
				return key;
			byte[] encoded = key.getEncoded();
			if (encoded == null)
				throw new InvalidKeyException("Key does not support encoding");
			try {
				if (key instanceof PrivateKey && "PKCS#8".equals(key.getFormat()))
					return privateKey(new PKCS8EncodedKeySpec(encoded));
				if (key instanceof PublicKey && "X.509".equals(key.getFormat()))
					return publicKey(new X509EncodedKeySpec(encoded));
			} catch (InvalidKeySpecException e) {
				throw new InvalidKeyException(e);
			}
			throw new InvalidKeyException("Key must be a public or private key; was " + key.getClass().getName());
		}

		@Override
		protected <T extends KeySpec> T engineGetKeySpec(Key key, Class<T> spec) throws InvalidKeySpecException {
			if (key == null || spec == null)
				throw new InvalidKeySpecException(key == null ? "key == null" : "keySpec == null");
			try {
				key = engineTranslateKey(key);
			} catch (InvalidKeyException e) {
				throw new InvalidKeySpecException("Unsupported key class: " + key.getClass(), e);
			}
			byte[] raw;
			if (key instanceof PublicKeyBase) {
				raw = ((PublicKeyBase)key).raw;
				if (spec == XECPublicKeySpec.class && key instanceof X25519PublicKey)
					return spec.cast(new XECPublicKeySpec(NamedParameterSpec.X25519, ((X25519PublicKey)key).getU()));
				if (spec == X509EncodedKeySpec.class)
					return spec.cast(new X509EncodedKeySpec(key.getEncoded()));
			} else {
				raw = ((PrivateKeyBase)key).raw();
				if (spec == XECPrivateKeySpec.class && key instanceof X25519PrivateKey)
					return spec.cast(new XECPrivateKeySpec(NamedParameterSpec.X25519, raw));
				if (spec == PKCS8EncodedKeySpec.class)
					return spec.cast(new PKCS8EncodedKeySpec(key.getEncoded()));
			}
			/* an app's own EncodedKeySpec for the bare bytes: Conscrypt makes one and looks whether its format is "raw" */
			if (EncodedKeySpec.class.isAssignableFrom(spec) && spec != X509EncodedKeySpec.class && spec != PKCS8EncodedKeySpec.class) {
				try {
					T result = spec.getConstructor(byte[].class).newInstance((Object)raw.clone());
					if ("raw".equalsIgnoreCase(((EncodedKeySpec)result).getFormat()))
						return result;
				} catch (ReflectiveOperationException e) {
					throw new InvalidKeySpecException("Can't process KeySpec class " + spec.getName(), e);
				}
			}
			throw new InvalidKeySpecException("Unsupported key type and key spec combination; key=" + key.getClass().getName() + ", keySpec=" + spec.getName());
		}
	}

	public static final class XDHKeyFactory extends Factory {
		@Override
		PublicKey publicKey(EncodedKeySpec spec) throws InvalidKeySpecException {
			return new X25519PublicKey(parsePublic(X25519, spec));
		}

		@Override
		PrivateKey privateKey(EncodedKeySpec spec) throws InvalidKeySpecException {
			return new X25519PrivateKey(parsePrivate(X25519, spec));
		}

		private static void checkCurve(AlgorithmParameterSpec params) throws InvalidKeySpecException {
			if (!(params instanceof NamedParameterSpec) || !((NamedParameterSpec)params).getName().equalsIgnoreCase("X25519"))
				throw new InvalidKeySpecException("Only X25519 supported");
		}

		@Override
		protected PublicKey engineGeneratePublic(KeySpec spec) throws InvalidKeySpecException {
			if (!(spec instanceof XECPublicKeySpec))
				return super.engineGeneratePublic(spec);
			checkCurve(((XECPublicKeySpec)spec).getParams());
			return new X25519PublicKey(encodeCoordinate(((XECPublicKeySpec)spec).getU()));
		}

		@Override
		protected PrivateKey engineGeneratePrivate(KeySpec spec) throws InvalidKeySpecException {
			if (!(spec instanceof XECPrivateKeySpec))
				return super.engineGeneratePrivate(spec);
			checkCurve(((XECPrivateKeySpec)spec).getParams());
			byte[] scalar = ((XECPrivateKeySpec)spec).getScalar();
			if (scalar.length != KEY_SIZE)
				throw new InvalidKeySpecException("Invalid key size");
			return new X25519PrivateKey(scalar);
		}
	}

	public static final class EdDSAKeyFactory extends Factory {
		@Override
		PublicKey publicKey(EncodedKeySpec spec) throws InvalidKeySpecException {
			return new Ed25519PublicKey(parsePublic(ED25519, spec));
		}

		@Override
		PrivateKey privateKey(EncodedKeySpec spec) throws InvalidKeySpecException {
			return new Ed25519PrivateKey(parsePrivate(ED25519, spec));
		}
	}

	/* ---- KeyAgreement ---- */

	public static final class XDHKeyAgreement extends KeyAgreementSpi {
		private byte[] privateKey;
		private byte[] secret;

		@Override
		protected void engineInit(Key key, SecureRandom random) throws InvalidKeyException {
			if (!(key instanceof PrivateKey))
				throw new InvalidKeyException("Not a private key: " + (key == null ? null : key.getClass().getName()));
			Key own = new XDHKeyFactory().engineTranslateKey(key);
			if (!(own instanceof X25519PrivateKey))
				throw new InvalidKeyException("Only X25519 private keys accepted");
			privateKey = ((X25519PrivateKey)own).raw();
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
			Key other = new XDHKeyFactory().engineTranslateKey(key);
			if (!(other instanceof X25519PublicKey))
				throw new InvalidKeyException("Only X25519 public keys accepted");
			secret = NativeCrypto.X25519(privateKey, ((X25519PublicKey)other).raw);
			if (secret == null)
				throw new InvalidKeyException("Error running X25519");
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
			if (output.length - offset < KEY_SIZE)
				throw new ShortBufferException("Needed: " + KEY_SIZE + ", available: " + (output.length - offset));
			System.arraycopy(engineGenerateSecret(), 0, output, offset, KEY_SIZE);
			return KEY_SIZE;
		}

		@Override
		protected SecretKey engineGenerateSecret(String algorithm) throws NoSuchAlgorithmException {
			return new SecretKeySpec(engineGenerateSecret(), algorithm);
		}
	}

	/* ---- Signature ---- */

	public static final class EdDSASignature extends SignatureSpi {
		private java.io.ByteArrayOutputStream message = new java.io.ByteArrayOutputStream();
		private Ed25519PrivateKey privateKey;
		private Ed25519PublicKey publicKey;

		@Override
		protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
			Key own = new EdDSAKeyFactory().engineTranslateKey(key);
			if (!(own instanceof Ed25519PrivateKey))
				throw new InvalidKeyException("Need Ed25519 private key; was " + key.getClass().getName());
			privateKey = (Ed25519PrivateKey)own;
			publicKey = null;
			message.reset();
		}

		@Override
		protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
			Key own = new EdDSAKeyFactory().engineTranslateKey(key);
			if (!(own instanceof Ed25519PublicKey))
				throw new InvalidKeyException("Need Ed25519 public key; was " + key.getClass().getName());
			publicKey = (Ed25519PublicKey)own;
			privateKey = null;
			message.reset();
		}

		@Override
		protected void engineUpdate(byte b) {
			message.write(b);
		}

		@Override
		protected void engineUpdate(byte[] b, int off, int len) {
			message.write(b, off, len);
		}

		@Override
		protected byte[] engineSign() throws SignatureException {
			if (privateKey == null)
				throw new SignatureException("Not initialized for signing");
			byte[] signature = NativeCrypto.ED25519_sign(privateKey.raw(), message.toByteArray());
			message.reset();
			return signature;
		}

		@Override
		protected boolean engineVerify(byte[] signature) throws SignatureException {
			if (publicKey == null)
				throw new SignatureException("Not initialized for verifying");
			boolean valid = NativeCrypto.ED25519_verify(publicKey.raw, message.toByteArray(), signature);
			message.reset();
			return valid;
		}

		@Override
		protected void engineSetParameter(AlgorithmParameterSpec params) throws InvalidAlgorithmParameterException {
			if (params != null)
				throw new InvalidAlgorithmParameterException("No AlgorithmParameterSpec classes are supported");
		}

		@Deprecated
		@Override
		protected void engineSetParameter(String param, Object value) {
			throw new InvalidParameterException();
		}

		@Deprecated
		@Override
		protected Object engineGetParameter(String param) {
			throw new InvalidParameterException();
		}
	}
}
