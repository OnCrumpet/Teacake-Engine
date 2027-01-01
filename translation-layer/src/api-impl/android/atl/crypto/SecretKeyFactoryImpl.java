package android.atl.crypto;

import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactorySpi;
import javax.crypto.spec.DESedeKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Conscrypt's secret key factories: Triple DES keys (DESEDESecretKeyFactory) and scrypt (ScryptSecretKeyFactory).
 */
public final class SecretKeyFactoryImpl {
	private SecretKeyFactoryImpl() {}

	public static final class DESEDE extends SecretKeyFactorySpi {
		private static void checkParity(byte[] key) throws InvalidKeySpecException {
			try {
				if (!DESedeKeySpec.isParityAdjusted(key, 0))
					throw new InvalidKeySpecException("SecretKeySpec is not a parity-adjusted DESEDE key");
			} catch (InvalidKeyException e) {
				throw new InvalidKeySpecException(e);
			}
		}

		@Override
		protected SecretKey engineGenerateSecret(KeySpec spec) throws InvalidKeySpecException {
			if (spec == null)
				throw new InvalidKeySpecException("Null KeySpec");
			if (spec instanceof SecretKeySpec) {
				checkParity(((SecretKeySpec)spec).getEncoded());
				return (SecretKeySpec)spec;
			}
			if (spec instanceof DESedeKeySpec)
				return new SecretKeySpec(((DESedeKeySpec)spec).getKey(), "DESEDE");
			throw new InvalidKeySpecException("Unsupported KeySpec class: " + spec.getClass().getName());
		}

		@Override
		protected KeySpec engineGetKeySpec(SecretKey key, Class<?> spec) throws InvalidKeySpecException {
			if (key == null)
				throw new InvalidKeySpecException("Null SecretKey");
			if (spec == SecretKeySpec.class) {
				checkParity(key.getEncoded());
				return key instanceof SecretKeySpec ? (SecretKeySpec)key : new SecretKeySpec(key.getEncoded(), "DESEDE");
			}
			if (spec == DESedeKeySpec.class) {
				try {
					return new DESedeKeySpec(key.getEncoded());
				} catch (InvalidKeyException e) {
					throw new InvalidKeySpecException(e);
				}
			}
			throw new InvalidKeySpecException("Unsupported KeySpec class: " + spec);
		}

		@Override
		protected SecretKey engineTranslateKey(SecretKey key) throws InvalidKeyException {
			if (key == null)
				throw new InvalidKeyException("Null SecretKey");
			return new SecretKeySpec(key.getEncoded(), key.getAlgorithm());
		}
	}

	public static final class SCRYPT extends SecretKeyFactorySpi {
		/* any KeySpec with these getters, such as Bouncy Castle's ScryptKeySpec */
		private static Object get(KeySpec spec, String getter) throws ReflectiveOperationException {
			return spec.getClass().getMethod(getter).invoke(spec);
		}

		@Override
		protected SecretKey engineGenerateSecret(KeySpec spec) throws InvalidKeySpecException {
			char[] password;
			byte[] salt;
			int n, r, p, bits;
			try {
				password = (char[])get(spec, "getPassword");
				salt = (byte[])get(spec, "getSalt");
				n = (int)get(spec, "getCostParameter");
				r = (int)get(spec, "getBlockSize");
				p = (int)get(spec, "getParallelizationParameter");
				bits = (int)get(spec, "getKeyLength");
			} catch (ReflectiveOperationException | RuntimeException e) {
				throw new InvalidKeySpecException("Not a valid scrypt KeySpec", e);
			}
			if (bits % 8 != 0 || bits <= 0)
				throw new InvalidKeySpecException("Cannot produce fractional-byte outputs");
			byte[] key = NativeCrypto.Scrypt_generate_key(new String(password).getBytes(StandardCharsets.UTF_8), salt, n, r, p, bits / 8);
			return new SecretKeySpec(key, "SCRYPT");
		}

		@Override
		protected KeySpec engineGetKeySpec(SecretKey key, Class<?> spec) throws InvalidKeySpecException {
			throw new InvalidKeySpecException("Not implemented");
		}

		@Override
		protected SecretKey engineTranslateKey(SecretKey key) throws InvalidKeyException {
			throw new InvalidKeyException("Not implemented");
		}
	}
}
