package android.security.keystore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.KeyFactorySpi;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECKey;
import java.security.interfaces.RSAKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;
import java.util.Date;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactorySpi;

/** What AndroidKeyStore tells about its keys: SecretKeyFactory and KeyFactory return a KeyInfo, like AOSP's
 *  AndroidKeyStoreSecretKeyFactorySpi and AndroidKeyStoreKeyFactorySpi. The part of the KeyGenParameterSpec or
 *  KeyProtection that KeyInfo repeats is kept beside the key. The keys live in files, so they never claim to be
 *  inside secure hardware. */
public final class AndroidKeyStoreKeyInfo {

	private static final int VERSION = 1;

	private AndroidKeyStoreKeyInfo() {}

	static byte[] describe(KeyGenParameterSpec spec) {
		return describe(KeyProperties.ORIGIN_GENERATED, spec.getPurposes(), spec.getEncryptionPaddings(), spec.getSignaturePaddings(),
		                spec.isDigestsSpecified() ? spec.getDigests() : null, spec.getBlockModes(), spec.getKeyValidityStart(),
		                spec.getKeyValidityForOriginationEnd(), spec.getKeyValidityForConsumptionEnd(), spec.isUserAuthenticationRequired(),
		                spec.getUserAuthenticationValidityDurationSeconds(), spec.getUserAuthenticationType(), spec.isInvalidatedByBiometricEnrollment());
	}

	static byte[] describe(KeyProtection spec) {
		return describe(KeyProperties.ORIGIN_IMPORTED, spec.getPurposes(), spec.getEncryptionPaddings(), spec.getSignaturePaddings(),
		                spec.isDigestsSpecified() ? spec.getDigests() : null, spec.getBlockModes(), spec.getKeyValidityStart(),
		                spec.getKeyValidityForOriginationEnd(), spec.getKeyValidityForConsumptionEnd(), spec.isUserAuthenticationRequired(),
		                spec.getUserAuthenticationValidityDurationSeconds(), spec.getUserAuthenticationType(), spec.isInvalidatedByBiometricEnrollment());
	}

	private static byte[] describe(int origin, int purposes, String[] encryptionPaddings, String[] signaturePaddings, String[] digests,
	                               String[] blockModes, Date start, Date originationEnd, Date consumptionEnd, boolean authentication,
	                               int authenticationSeconds, int authenticationType, boolean biometricEnrollment) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try {
			DataOutputStream out = new DataOutputStream(bytes);
			out.writeInt(VERSION);
			out.writeInt(origin);
			out.writeInt(purposes);
			write(out, encryptionPaddings);
			write(out, signaturePaddings);
			write(out, digests);
			write(out, blockModes);
			write(out, start);
			write(out, originationEnd);
			write(out, consumptionEnd);
			out.writeBoolean(authentication);
			out.writeInt(authenticationSeconds);
			out.writeInt(authenticationType);
			out.writeBoolean(biometricEnrollment);
		} catch (IOException e) {
			throw new AssertionError(e); // it writes to memory
		}
		return bytes.toByteArray();
	}

	private static void write(DataOutputStream out, String[] values) throws IOException {
		out.writeInt(values != null ? values.length : 0);
		if (values != null) {
			for (String value : values)
				out.writeUTF(value);
		}
	}

	private static void write(DataOutputStream out, Date date) throws IOException {
		out.writeLong(date != null ? date.getTime() : Long.MIN_VALUE);
	}

	private static String[] readStrings(DataInputStream in) throws IOException {
		int count = in.readInt();
		if (count < 0 || count > in.available())
			throw new IOException("not a key's description");
		String[] values = new String[count];
		for (int i = 0; i < count; i++)
			values[i] = in.readUTF();
		return values;
	}

	private static Date readDate(DataInputStream in) throws IOException {
		long time = in.readLong();
		return time != Long.MIN_VALUE ? new Date(time) : null;
	}

	/** null for a key that is not in AndroidKeyStore (any more) */
	static KeyInfo of(String alias, int keySize) {
		if (alias == null || !new AndroidKeyStore().engineIsKeyEntry(alias))
			return null;
		// a key of an earlier version has no description
		byte[] description = AndroidKeyStore.readInfo(alias);
		if (description == null)
			description = describe(KeyProperties.ORIGIN_UNKNOWN, 0, null, null, null, null, null, null, null, false, 0, 0, false);
		try {
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(description));
			if (in.readInt() != VERSION)
				return null;
			int origin = in.readInt();
			int purposes = in.readInt();
			String[] encryptionPaddings = readStrings(in);
			String[] signaturePaddings = readStrings(in);
			String[] digests = readStrings(in);
			String[] blockModes = readStrings(in);
			Date start = readDate(in);
			Date originationEnd = readDate(in);
			Date consumptionEnd = readDate(in);
			boolean authentication = in.readBoolean();
			int authenticationSeconds = in.readInt();
			int authenticationType = in.readInt();
			boolean biometricEnrollment = in.readBoolean();
			return new KeyInfo(alias, false, origin, keySize, start, originationEnd, consumptionEnd, purposes, encryptionPaddings,
			                   signaturePaddings, digests, blockModes, authentication, authenticationSeconds, authenticationType, false, false,
			                   false, false, biometricEnrollment, false, KeyProperties.SECURITY_LEVEL_SOFTWARE,
			                   KeyProperties.UNRESTRICTED_USAGE_COUNT);
		} catch (IOException e) {
			return null;
		}
	}

	public static class SecretKeyFactory extends SecretKeyFactorySpi {

		@Override
		protected KeySpec engineGetKeySpec(SecretKey key, Class keySpecClass) throws InvalidKeySpecException {
			if (keySpecClass == null)
				throw new InvalidKeySpecException("keySpecClass == null");
			if (!(key instanceof AndroidKeyStoreSecretKey))
				throw new InvalidKeySpecException("Only Android KeyStore secret keys supported: " + (key != null ? key.getClass().getName() : "null"));
			if (!KeyInfo.class.equals(keySpecClass))
				throw new InvalidKeySpecException("Unsupported key spec: " + keySpecClass.getName());
			KeyInfo info = of(((AndroidKeyStoreSecretKey)key).alias, key.getEncoded().length * 8);
			if (info == null)
				throw new InvalidKeySpecException("The key is not in Android KeyStore any more");
			return info;
		}

		@Override
		protected SecretKey engineGenerateSecret(KeySpec keySpec) throws InvalidKeySpecException {
			throw new InvalidKeySpecException("To generate secret key in Android Keystore, use KeyGenerator initialized with "
			                                  + KeyGenParameterSpec.class.getName());
		}

		@Override
		protected SecretKey engineTranslateKey(SecretKey key) throws InvalidKeyException {
			if (!(key instanceof AndroidKeyStoreSecretKey))
				throw new InvalidKeyException("To import a secret key into Android Keystore, use KeyStore.setEntry");
			return key;
		}
	}

	public static class KeyFactory extends KeyFactorySpi {

		@Override
		protected <T extends KeySpec> T engineGetKeySpec(Key key, Class<T> keySpecClass) throws InvalidKeySpecException {
			if (key == null)
				throw new InvalidKeySpecException("key == null");
			if (keySpecClass == null)
				throw new InvalidKeySpecException("keySpecClass == null");
			if (key instanceof PublicKey) {
				try {
					return java.security.KeyFactory.getInstance(key.getAlgorithm()).getKeySpec(key, keySpecClass);
				} catch (java.security.NoSuchAlgorithmException e) {
					throw new InvalidKeySpecException(e);
				}
			}
			if (!(key instanceof AndroidKeyStorePrivateKey))
				throw new InvalidKeySpecException("Unsupported key type: " + key.getClass().getName());
			if (!KeyInfo.class.equals(keySpecClass))
				throw new InvalidKeySpecException("Unsupported key spec: " + keySpecClass.getName()
				                                  + ". Key material of Android Keystore keys is not exported");
			BigInteger size = key instanceof ECKey ? ((ECKey)key).getParams().getOrder() : key instanceof RSAKey ? ((RSAKey)key).getModulus() : null;
			KeyInfo info = of(((AndroidKeyStorePrivateKey)key).alias, size != null ? size.bitLength() : -1);
			if (info == null)
				throw new InvalidKeySpecException("The key is not in Android KeyStore any more");
			return keySpecClass.cast(info);
		}

		@Override
		protected PrivateKey engineGeneratePrivate(KeySpec spec) throws InvalidKeySpecException {
			throw new InvalidKeySpecException("To generate a key pair in Android Keystore, use KeyPairGenerator initialized with "
			                                  + KeyGenParameterSpec.class.getName());
		}

		@Override
		protected PublicKey engineGeneratePublic(KeySpec spec) throws InvalidKeySpecException {
			throw new InvalidKeySpecException("To generate a key pair in Android Keystore, use KeyPairGenerator initialized with "
			                                  + KeyGenParameterSpec.class.getName());
		}

		@Override
		protected Key engineTranslateKey(Key key) throws InvalidKeyException {
			if (!(key instanceof AndroidKeyStorePrivateKey))
				throw new InvalidKeyException("To import a key into Android Keystore, use KeyStore.setEntry");
			return key;
		}
	}
}
