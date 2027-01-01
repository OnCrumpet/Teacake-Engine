package android.atl.crypto;

import java.io.IOException;
import java.security.AlgorithmParameters;
import java.security.AlgorithmParametersSpi;
import java.security.ProviderException;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.InvalidParameterSpecException;

/**
 * AlgorithmParameters of elliptic curves: Android's Bouncy Castle has them but leaves the name "EC" to Conscrypt. The
 * curves go by the names that Conscrypt's ECParameters gives, not by their OIDs.
 */
public class ECParameters extends AlgorithmParametersSpi {
	private static final String SPI = "com.android.org.bouncycastle.jcajce.provider.asymmetric.ec.AlgorithmParametersSpi";

	private static final class BouncyCastle extends AlgorithmParameters {
		BouncyCastle(AlgorithmParametersSpi spi) {
			super(spi, null, "EC");
		}
	}

	private final AlgorithmParameters params;

	public ECParameters() {
		try {
			params = new BouncyCastle((AlgorithmParametersSpi)Class.forName(SPI).newInstance());
		} catch (ReflectiveOperationException e) {
			throw new ProviderException(e);
		}
	}

	@Override
	protected void engineInit(AlgorithmParameterSpec spec) throws InvalidParameterSpecException {
		params.init(spec);
	}

	@Override
	protected void engineInit(byte[] bytes) throws IOException {
		params.init(bytes);
	}

	@Override
	protected void engineInit(byte[] bytes, String format) throws IOException {
		params.init(bytes, format);
	}

	@Override
	protected <T extends AlgorithmParameterSpec> T engineGetParameterSpec(Class<T> spec) throws InvalidParameterSpecException {
		T result = params.getParameterSpec(spec);
		if (spec != ECGenParameterSpec.class)
			return result;
		switch (((ECGenParameterSpec)result).getName()) {
			case "1.3.132.0.33": return spec.cast(new ECGenParameterSpec("secp224r1"));
			case "1.2.840.10045.3.1.7": return spec.cast(new ECGenParameterSpec("prime256v1"));
			case "1.3.132.0.34": return spec.cast(new ECGenParameterSpec("secp384r1"));
			case "1.3.132.0.35": return spec.cast(new ECGenParameterSpec("secp521r1"));
			case "1.3.132.0.10": return spec.cast(new ECGenParameterSpec("secp256k1"));
			default: return result;
		}
	}

	@Override
	protected byte[] engineGetEncoded() throws IOException {
		return params.getEncoded();
	}

	@Override
	protected byte[] engineGetEncoded(String format) throws IOException {
		return params.getEncoded(format);
	}

	@Override
	protected String engineToString() {
		return params.toString();
	}
}
