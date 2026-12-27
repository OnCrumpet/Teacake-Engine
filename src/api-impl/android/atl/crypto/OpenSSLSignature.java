package android.atl.crypto;

import java.security.AlgorithmParameters;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.ProviderException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;

/**
 * RSA and ECDSA signatures in libcrypto, like Conscrypt's OpenSSLSignature. Android's Bouncy Castle lacks the PSS ones
 * and computes the others in Java, which is slow with a private key.
 */
public abstract class OpenSSLSignature extends SignatureSpi {
	private final String algorithm; // of the key
	private final int md;
	private final boolean pss;
	private int mgfMd;
	private int saltLength;
	private long ctx; // EVP_MD_CTX *
	private byte[] privateKey; // PKCS#8
	private byte[] publicKey; // X.509

	private OpenSSLSignature(String algorithm, int md, boolean pss) {
		this.algorithm = algorithm;
		this.md = md;
		this.pss = pss;
		this.mgfMd = md;
		this.saltLength = NativeCrypto.DIGEST_SIZES[md];
		this.ctx = NativeCrypto.EVP_MD_CTX_create(md);
	}

	@Override
	protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
		privateKey = NativeKeys.encoded(key, algorithm);
		publicKey = null;
		NativeCrypto.EVP_DigestReset(ctx);
	}

	@Override
	protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
		publicKey = NativeKeys.encoded(key, algorithm);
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
		byte[] digest = new byte[NativeCrypto.DIGEST_SIZES[md]];
		NativeCrypto.EVP_DigestFinal(ctx, digest, 0); // also starts over
		return digest;
	}

	@Override
	protected byte[] engineSign() throws SignatureException {
		if (privateKey == null)
			throw new SignatureException("Not initialized for signing");
		try {
			return NativeCrypto.EVP_PKEY_sign(privateKey, md, pss, mgfMd, saltLength, digest());
		} catch (RuntimeException e) {
			throw new SignatureException(e);
		}
	}

	@Override
	protected boolean engineVerify(byte[] signature) throws SignatureException {
		if (publicKey == null)
			throw new SignatureException("Not initialized for verifying");
		try {
			return NativeCrypto.EVP_PKEY_verify(publicKey, md, pss, mgfMd, saltLength, digest(), signature);
		} catch (RuntimeException e) {
			throw new SignatureException(e);
		}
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
		if (NativeCrypto.digest(spec.getDigestAlgorithm()) != md)
			throw new InvalidAlgorithmParameterException("Changing content digest algorithm not supported");
		String mgf = spec.getMGFAlgorithm();
		if (!"MGF1".equalsIgnoreCase(mgf) && !"1.2.840.113549.1.1.8".equals(mgf))
			throw new InvalidAlgorithmParameterException("Unsupported MGF algorithm: " + mgf + ". Only MGF1 supported");
		if (!(spec.getMGFParameters() instanceof MGF1ParameterSpec))
			throw new InvalidAlgorithmParameterException("Unsupported MGF parameters: " + spec.getMGFParameters() + ". Only " + MGF1ParameterSpec.class.getName() + " supported");
		if (spec.getTrailerField() != 1)
			throw new InvalidAlgorithmParameterException("Unsupported trailer field: " + spec.getTrailerField() + ". Only 1 supported");
		mgfMd = NativeCrypto.digest(((MGF1ParameterSpec)spec.getMGFParameters()).getDigestAlgorithm());
		saltLength = spec.getSaltLength();
	}

	@Override
	protected AlgorithmParameters engineGetParameters() {
		if (!pss)
			return null;
		try {
			AlgorithmParameters params = AlgorithmParameters.getInstance("PSS");
			params.init(new PSSParameterSpec(NativeCrypto.DIGESTS[md], "MGF1", new MGF1ParameterSpec(NativeCrypto.DIGESTS[mgfMd]), saltLength, 1));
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

	public static final class MD5RSA extends OpenSSLSignature {
		public MD5RSA() { super("RSA", NativeCrypto.MD5, false); }
	}

	public static final class SHA1RSA extends OpenSSLSignature {
		public SHA1RSA() { super("RSA", NativeCrypto.SHA1, false); }
	}

	public static final class SHA224RSA extends OpenSSLSignature {
		public SHA224RSA() { super("RSA", NativeCrypto.SHA224, false); }
	}

	public static final class SHA256RSA extends OpenSSLSignature {
		public SHA256RSA() { super("RSA", NativeCrypto.SHA256, false); }
	}

	public static final class SHA384RSA extends OpenSSLSignature {
		public SHA384RSA() { super("RSA", NativeCrypto.SHA384, false); }
	}

	public static final class SHA512RSA extends OpenSSLSignature {
		public SHA512RSA() { super("RSA", NativeCrypto.SHA512, false); }
	}

	public static final class SHA1PSS extends OpenSSLSignature {
		public SHA1PSS() { super("RSA", NativeCrypto.SHA1, true); }
	}

	public static final class SHA224PSS extends OpenSSLSignature {
		public SHA224PSS() { super("RSA", NativeCrypto.SHA224, true); }
	}

	public static final class SHA256PSS extends OpenSSLSignature {
		public SHA256PSS() { super("RSA", NativeCrypto.SHA256, true); }
	}

	public static final class SHA384PSS extends OpenSSLSignature {
		public SHA384PSS() { super("RSA", NativeCrypto.SHA384, true); }
	}

	public static final class SHA512PSS extends OpenSSLSignature {
		public SHA512PSS() { super("RSA", NativeCrypto.SHA512, true); }
	}

	public static final class SHA1ECDSA extends OpenSSLSignature {
		public SHA1ECDSA() { super("EC", NativeCrypto.SHA1, false); }
	}

	public static final class SHA224ECDSA extends OpenSSLSignature {
		public SHA224ECDSA() { super("EC", NativeCrypto.SHA224, false); }
	}

	public static final class SHA256ECDSA extends OpenSSLSignature {
		public SHA256ECDSA() { super("EC", NativeCrypto.SHA256, false); }
	}

	public static final class SHA384ECDSA extends OpenSSLSignature {
		public SHA384ECDSA() { super("EC", NativeCrypto.SHA384, false); }
	}

	public static final class SHA512ECDSA extends OpenSSLSignature {
		public SHA512ECDSA() { super("EC", NativeCrypto.SHA512, false); }
	}
}
