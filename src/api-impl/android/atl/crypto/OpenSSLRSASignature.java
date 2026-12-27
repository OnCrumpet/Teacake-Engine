package android.atl.crypto;

import java.security.AlgorithmParameters;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.ProviderException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.security.interfaces.RSAKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Locale;

/**
 * RSA signatures in libcrypto, like Conscrypt's OpenSSLSignature: those that Android's Bouncy Castle does not have
 * (the PSS ones and SHA224withRSA).
 */
public abstract class OpenSSLRSASignature extends SignatureSpi {
	private static final String[] DIGESTS = {"MD5", "SHA-1", "SHA-224", "SHA-256", "SHA-384", "SHA-512"};
	private static final String[] DIGEST_OIDS = {"1.2.840.113549.2.5", "1.3.14.3.2.26", "2.16.840.1.101.3.4.2.4",
	                                             "2.16.840.1.101.3.4.2.1", "2.16.840.1.101.3.4.2.2", "2.16.840.1.101.3.4.2.3"};
	private static final int[] SIZES = {16, 20, 28, 32, 48, 64};

	private final int md;
	private final boolean pss;
	private int mgfMd;
	private int saltLength;
	private long ctx; // EVP_MD_CTX *
	private byte[] privateKey; // PKCS#8
	private byte[] publicKey; // X.509

	private OpenSSLRSASignature(int md, boolean pss) {
		this.md = md;
		this.pss = pss;
		this.mgfMd = md;
		this.saltLength = SIZES[md];
		this.ctx = NativeCrypto.EVP_MD_CTX_create(md);
	}

	/* the encoded key; of a key that only has the numbers through the RSA key factory */
	private static byte[] encoded(Key key, String format) throws InvalidKeyException {
		if (!(key instanceof RSAKey) && !(key != null && "RSA".equalsIgnoreCase(key.getAlgorithm())))
			throw new InvalidKeyException("Need RSA key; was " + (key == null ? null : key.getClass().getName()));
		byte[] bytes = format.equals(key.getFormat()) ? key.getEncoded() : null;
		if (bytes == null) {
			try {
				bytes = KeyFactory.getInstance("RSA").translateKey(key).getEncoded();
			} catch (GeneralSecurityException e) {
				throw new InvalidKeyException("Key cannot be encoded", e);
			}
		}
		if (bytes == null)
			throw new InvalidKeyException("Key cannot be encoded");
		return bytes;
	}

	@Override
	protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
		privateKey = encoded(key, "PKCS#8");
		publicKey = null;
		NativeCrypto.EVP_DigestReset(ctx);
	}

	@Override
	protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
		publicKey = encoded(key, "X.509");
		privateKey = null;
		NativeCrypto.EVP_DigestReset(ctx);
	}

	@Override
	protected void engineUpdate(byte b) {
		engineUpdate(new byte[] {b}, 0, 1);
	}

	@Override
	protected void engineUpdate(byte[] b, int off, int len) {
		NativeCrypto.EVP_DigestUpdate(ctx, b, off, len);
	}

	private byte[] digest() {
		byte[] digest = new byte[SIZES[md]];
		NativeCrypto.EVP_DigestFinal(ctx, digest, 0); // also starts over
		return digest;
	}

	@Override
	protected byte[] engineSign() throws SignatureException {
		if (privateKey == null)
			throw new SignatureException("Not initialized for signing");
		try {
			return NativeCrypto.RSA_sign(privateKey, md, pss, mgfMd, saltLength, digest());
		} catch (RuntimeException e) {
			throw new SignatureException(e);
		}
	}

	@Override
	protected boolean engineVerify(byte[] signature) throws SignatureException {
		if (publicKey == null)
			throw new SignatureException("Not initialized for verifying");
		try {
			return NativeCrypto.RSA_verify(publicKey, md, pss, mgfMd, saltLength, digest(), signature);
		} catch (RuntimeException e) {
			throw new SignatureException(e);
		}
	}

	private static int digestIndex(String name) throws InvalidAlgorithmParameterException {
		String upper = name.toUpperCase(Locale.US);
		for (int i = 0; i < DIGESTS.length; i++)
			if (upper.equals(DIGESTS[i]) || upper.equals(DIGESTS[i].replace("-", "")) || upper.equals(DIGEST_OIDS[i]))
				return i;
		if (upper.equals("SHA"))
			return NativeCrypto.SHA1;
		throw new InvalidAlgorithmParameterException("Unsupported digest algorithm: " + name);
	}

	@Override
	protected void engineSetParameter(AlgorithmParameterSpec params) throws InvalidAlgorithmParameterException {
		if (!pss) {
			if (params != null)
				throw new InvalidAlgorithmParameterException("No parameters supported");
			return;
		}
		if (!(params instanceof PSSParameterSpec))
			throw new InvalidAlgorithmParameterException("Unsupported parameter: " + params + ". Only " + PSSParameterSpec.class.getName() + " supported");
		PSSParameterSpec spec = (PSSParameterSpec)params;
		if (digestIndex(spec.getDigestAlgorithm()) != md)
			throw new InvalidAlgorithmParameterException("Changing content digest algorithm not supported");
		String mgf = spec.getMGFAlgorithm();
		if (!"MGF1".equalsIgnoreCase(mgf) && !"1.2.840.113549.1.1.8".equals(mgf))
			throw new InvalidAlgorithmParameterException("Unsupported MGF algorithm: " + mgf + ". Only MGF1 supported");
		if (!(spec.getMGFParameters() instanceof MGF1ParameterSpec))
			throw new InvalidAlgorithmParameterException("Unsupported MGF parameters: " + spec.getMGFParameters() + ". Only " + MGF1ParameterSpec.class.getName() + " supported");
		if (spec.getTrailerField() != 1)
			throw new InvalidAlgorithmParameterException("Unsupported trailer field: " + spec.getTrailerField() + ". Only 1 supported");
		mgfMd = digestIndex(((MGF1ParameterSpec)spec.getMGFParameters()).getDigestAlgorithm());
		saltLength = spec.getSaltLength();
	}

	@Override
	protected AlgorithmParameters engineGetParameters() {
		if (!pss)
			return null;
		try {
			AlgorithmParameters params = AlgorithmParameters.getInstance("PSS");
			params.init(new PSSParameterSpec(DIGESTS[md], "MGF1", new MGF1ParameterSpec(DIGESTS[mgfMd]), saltLength, 1));
			return params;
		} catch (GeneralSecurityException e) {
			throw new ProviderException("Failed to create PSS AlgorithmParameters", e);
		}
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

	@Override
	protected void finalize() throws Throwable {
		try {
			NativeCrypto.EVP_MD_CTX_free(ctx);
			ctx = 0;
		} finally {
			super.finalize();
		}
	}

	public static final class SHA224 extends OpenSSLRSASignature {
		public SHA224() { super(NativeCrypto.SHA224, false); }
	}

	public static final class SHA1PSS extends OpenSSLRSASignature {
		public SHA1PSS() { super(NativeCrypto.SHA1, true); }
	}

	public static final class SHA224PSS extends OpenSSLRSASignature {
		public SHA224PSS() { super(NativeCrypto.SHA224, true); }
	}

	public static final class SHA256PSS extends OpenSSLRSASignature {
		public SHA256PSS() { super(NativeCrypto.SHA256, true); }
	}

	public static final class SHA384PSS extends OpenSSLRSASignature {
		public SHA384PSS() { super(NativeCrypto.SHA384, true); }
	}

	public static final class SHA512PSS extends OpenSSLRSASignature {
		public SHA512PSS() { super(NativeCrypto.SHA512, true); }
	}
}
