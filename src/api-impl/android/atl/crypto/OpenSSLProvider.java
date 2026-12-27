package android.atl.crypto;

import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;

/**
 * The first security provider, as Conscrypt's ("AndroidOpenSSL") is on Android: digests, HMAC, AES (ECB, CBC, CTR,
 * GCM, GCM-SIV, CMAC), ChaCha20, SecureRandom, key generation, RSA, ECDSA, ECDH, X25519 and Ed25519 in OpenSSL's libcrypto, with Conscrypt's algorithm
 * names, aliases and key constraints. Without it these come from Bouncy Castle, which computes them in Java; that is
 * much slower whenever Java runs slowly (interpreter, method trace, debugger), and an app that hashes or decrypts on
 * one thread then takes much longer for it than on Android. The rest of what Conscrypt has stays with Bouncy Castle,
 * also when an app removes that (see getService()).
 */
public final class OpenSSLProvider extends Provider {
	private static final String PREFIX = OpenSSLProvider.class.getPackage().getName() + ".";

	public OpenSSLProvider() {
		super("AndroidOpenSSL", 1.0, "Android's OpenSSL-backed security provider, on libcrypto");

		/* === AlgorithmParameters === */
		put("AlgorithmParameters.AES", PREFIX + "IvParameters$AES");
		putAliases("AlgorithmParameters", "AES", "2.16.840.1.101.3.4.1.2", "2.16.840.1.101.3.4.1.22", "2.16.840.1.101.3.4.1.42");
		put("AlgorithmParameters.ChaCha20", PREFIX + "IvParameters$ChaCha20");
		put("AlgorithmParameters.GCM", PREFIX + "IvParameters$GCM");
		putAliases("AlgorithmParameters", "GCM", "2.16.840.1.101.3.4.1.6", "2.16.840.1.101.3.4.1.26", "2.16.840.1.101.3.4.1.46");

		put("AlgorithmParameters.DESEDE", PREFIX + "IvParameters$DESEDE");
		putAliases("AlgorithmParameters", "DESEDE", "TDEA", "1.2.840.113549.3.7");
		put("AlgorithmParameters.EC", PREFIX + "ECParameters");
		putAliases("AlgorithmParameters", "EC", "1.2.840.10045.2.1");

		/* === MessageDigest === */
		put("MessageDigest.SHA-1", PREFIX + "OpenSSLMessageDigest$SHA1");
		put("Alg.Alias.MessageDigest.SHA1", "SHA-1");
		put("Alg.Alias.MessageDigest.SHA", "SHA-1");
		put("Alg.Alias.MessageDigest.1.3.14.3.2.26", "SHA-1");
		put("MessageDigest.SHA-224", PREFIX + "OpenSSLMessageDigest$SHA224");
		put("Alg.Alias.MessageDigest.SHA224", "SHA-224");
		put("Alg.Alias.MessageDigest.2.16.840.1.101.3.4.2.4", "SHA-224");
		put("MessageDigest.SHA-256", PREFIX + "OpenSSLMessageDigest$SHA256");
		put("Alg.Alias.MessageDigest.SHA256", "SHA-256");
		put("Alg.Alias.MessageDigest.2.16.840.1.101.3.4.2.1", "SHA-256");
		put("MessageDigest.SHA-384", PREFIX + "OpenSSLMessageDigest$SHA384");
		put("Alg.Alias.MessageDigest.SHA384", "SHA-384");
		put("Alg.Alias.MessageDigest.2.16.840.1.101.3.4.2.2", "SHA-384");
		put("MessageDigest.SHA-512", PREFIX + "OpenSSLMessageDigest$SHA512");
		put("Alg.Alias.MessageDigest.SHA512", "SHA-512");
		put("Alg.Alias.MessageDigest.2.16.840.1.101.3.4.2.3", "SHA-512");
		put("MessageDigest.MD5", PREFIX + "OpenSSLMessageDigest$MD5");
		put("Alg.Alias.MessageDigest.1.2.840.113549.2.5", "MD5");

		/* === KeyGenerator === */
		put("KeyGenerator.AES", PREFIX + "KeyGeneratorImpl$AES");
		put("KeyGenerator.ChaCha20", PREFIX + "KeyGeneratorImpl$ChaCha20");
		put("KeyGenerator.DESEDE", PREFIX + "KeyGeneratorImpl$DESEDE");
		putAliases("KeyGenerator", "DESEDE", "TDEA");
		put("KeyGenerator.ARC4", PREFIX + "KeyGeneratorImpl$ARC4");
		putAliases("KeyGenerator", "ARC4", "RC4", "1.2.840.113549.3.4");
		put("KeyGenerator.HmacMD5", PREFIX + "KeyGeneratorImpl$HmacMD5");
		putAliases("KeyGenerator", "HmacMD5", "1.3.6.1.5.5.8.1.1", "HMAC-MD5", "HMAC/MD5");
		put("KeyGenerator.HmacSHA1", PREFIX + "KeyGeneratorImpl$HmacSHA1");
		putAliases("KeyGenerator", "HmacSHA1", "1.2.840.113549.2.7", "1.3.6.1.5.5.8.1.2", "HMAC-SHA1", "HMAC/SHA1");
		put("KeyGenerator.HmacSHA224", PREFIX + "KeyGeneratorImpl$HmacSHA224");
		putAliases("KeyGenerator", "HmacSHA224", "1.2.840.113549.2.8", "HMAC-SHA224", "HMAC/SHA224");
		put("KeyGenerator.HmacSHA256", PREFIX + "KeyGeneratorImpl$HmacSHA256");
		putAliases("KeyGenerator", "HmacSHA256", "1.2.840.113549.2.9", "2.16.840.1.101.3.4.2.1", "HMAC-SHA256", "HMAC/SHA256");
		put("KeyGenerator.HmacSHA384", PREFIX + "KeyGeneratorImpl$HmacSHA384");
		putAliases("KeyGenerator", "HmacSHA384", "1.2.840.113549.2.10", "HMAC-SHA384", "HMAC/SHA384");
		put("KeyGenerator.HmacSHA512", PREFIX + "KeyGeneratorImpl$HmacSHA512");
		putAliases("KeyGenerator", "HmacSHA512", "1.2.840.113549.2.11", "HMAC-SHA512", "HMAC/SHA512");

		/* === SecretKeyFactory === */
		put("SecretKeyFactory.DESEDE", PREFIX + "SecretKeyFactoryImpl$DESEDE");
		putAliases("SecretKeyFactory", "DESEDE", "TDEA");
		put("SecretKeyFactory.SCRYPT", PREFIX + "SecretKeyFactoryImpl$SCRYPT");
		putAliases("SecretKeyFactory", "SCRYPT", "1.3.6.1.4.1.11591.4.11", "OID.1.3.6.1.4.1.11591.4.11");

		/* === X25519 and Ed25519 === */
		put("KeyPairGenerator.XDH", PREFIX + "Curve25519$XDHKeyPairGenerator");
		put("KeyFactory.XDH", PREFIX + "Curve25519$XDHKeyFactory");
		put("KeyAgreement.XDH", PREFIX + "Curve25519$XDHKeyAgreement");
		put("KeyPairGenerator.EdDSA", PREFIX + "Curve25519$EdDSAKeyPairGenerator");
		put("KeyFactory.EdDSA", PREFIX + "Curve25519$EdDSAKeyFactory");
		put("Signature.EdDSA", PREFIX + "Curve25519$EdDSASignature");
		for (String type : new String[] {"KeyPairGenerator", "KeyFactory", "KeyAgreement"})
			putAliases(type, "XDH", "X25519", "1.3.101.110");
		for (String type : new String[] {"KeyPairGenerator", "KeyFactory", "Signature"})
			putAliases(type, "EdDSA", "Ed25519", "1.3.101.112");
		for (String service : new String[] {"KeyAgreement.XDH", "Signature.EdDSA"})
			put(service + " SupportedKeyFormats", "PKCS#8|X.509");

		/* === RSA and EC === (the keys are Bouncy Castle's, whose key factories make them) */
		put("KeyPairGenerator.RSA", PREFIX + "NativeKeys$RSAKeyPairGenerator");
		putAliases("KeyPairGenerator", "RSA", "1.2.840.113549.1.1.1", "1.2.840.113549.1.1.7", "2.5.8.1.1");
		put("KeyPairGenerator.EC", PREFIX + "NativeKeys$ECKeyPairGenerator");
		putAliases("KeyPairGenerator", "EC", "1.2.840.10045.2.1", "1.3.133.16.840.63.0.2");
		put("KeyAgreement.ECDH", PREFIX + "NativeKeys$ECDHKeyAgreement");
		put("KeyAgreement.ECDH SupportedKeyClasses", EC_KEYS);

		final String rsa = "1.2.840.113549.1.1.", ecdsa = "1.2.840.10045.4.", sha = "2.16.840.1.101.3.4.2.";
		putRSASignature("MD5", rsa + "4", "1.2.840.113549.2.5");
		putRSASignature("SHA1", rsa + "5", "1.3.14.3.2.26");
		putAliases("Signature", "SHA1withRSA", "SHA-1/RSA", "1.3.14.3.2.29", "OID.1.3.14.3.2.29");
		putRSASignature("SHA224", rsa + "14", sha + "4");
		putRSASignature("SHA256", rsa + "11", sha + "1");
		putRSASignature("SHA384", rsa + "12", sha + "2");
		putRSASignature("SHA512", rsa + "13", sha + "3");
		putECDSASignature("SHA1", ecdsa + "1", "1.3.14.3.2.26");
		putAliases("Signature", "SHA1withECDSA", "ECDSA", "ECDSAwithSHA1");
		putECDSASignature("SHA224", ecdsa + "3.1", sha + "4");
		putECDSASignature("SHA256", ecdsa + "3.2", sha + "1");
		putECDSASignature("SHA384", ecdsa + "3.3", sha + "2");
		putECDSASignature("SHA512", ecdsa + "3.4", sha + "3");
		for (String digest : new String[] {"SHA1", "SHA224", "SHA256", "SHA384", "SHA512"}) {
			putSignature(digest + "withRSA/PSS", digest + "PSS", RSA_KEYS);
			putAliases("Signature", digest + "withRSA/PSS", digest + "withRSAandMGF1");
		}

		putRSACipher("NoPadding", "Raw");
		putRSACipher("PKCS1Padding", "PKCS1");
		putRSACipher("OAEPPadding", "OAEP_SHA1");
		for (String digest : new String[] {"1", "224", "256", "384", "512"})
			putRSACipher("OAEPWithSHA-" + digest + "AndMGF1Padding", "OAEP_SHA" + digest);

		/* === SecureRandom === (the provider's only one, hence also what new SecureRandom() gets) */
		put("SecureRandom.SHA1PRNG", PREFIX + "OpenSSLRandom");
		put("SecureRandom.SHA1PRNG ImplementedIn", "Software");
		put("SecureRandom.SHA1PRNG ThreadSafe", "true");

		/* === Cipher === */
		final String aes = "OpenSSLEvpCipherAES$";
		putCipher("AES/ECB/NoPadding", aes + "AES$ECB_NoPadding");
		putCipher("AES/ECB/PKCS5Padding", aes + "AES$ECB_PKCS5Padding");
		put("Alg.Alias.Cipher.AES/ECB/PKCS7Padding", "AES/ECB/PKCS5Padding");
		putCipher("AES/CBC/NoPadding", aes + "AES$CBC_NoPadding");
		putCipher("AES/CBC/PKCS5Padding", aes + "AES$CBC_PKCS5Padding");
		put("Alg.Alias.Cipher.AES/CBC/PKCS7Padding", "AES/CBC/PKCS5Padding");
		putCipher("AES/CTR/NoPadding", aes + "AES$CTR");
		for (String size : new String[] {"128", "256"}) {
			String name = "AES_" + size;
			putCipher(name + "/ECB/NoPadding", aes + name + "$ECB_NoPadding");
			putCipher(name + "/ECB/PKCS5Padding", aes + name + "$ECB_PKCS5Padding");
			put("Alg.Alias.Cipher." + name + "/ECB/PKCS7Padding", name + "/ECB/PKCS5Padding");
			putCipher(name + "/CBC/NoPadding", aes + name + "$CBC_NoPadding");
			putCipher(name + "/CBC/PKCS5Padding", aes + name + "$CBC_PKCS5Padding");
			put("Alg.Alias.Cipher." + name + "/CBC/PKCS7Padding", name + "/CBC/PKCS5Padding");
			for (String mac : new String[] {"SHA1", "SHA224", "SHA256", "SHA384", "SHA512"})
				put("Alg.Alias.Cipher.PBEWithHmac" + mac + "And" + name, name + "/CBC/PKCS5PADDING");
		}
		putCipher("AES/GCM/NoPadding", "OpenSSLAeadCipher$AES_GCM");
		putAliases("Cipher", "AES/GCM/NoPadding", "GCM", "2.16.840.1.101.3.4.1.6", "2.16.840.1.101.3.4.1.26", "2.16.840.1.101.3.4.1.46");
		putCipher("AES_128/GCM/NoPadding", "OpenSSLAeadCipher$AES_GCM$AES_128");
		putCipher("AES_256/GCM/NoPadding", "OpenSSLAeadCipher$AES_GCM$AES_256");
		putCipher("AES/GCM-SIV/NoPadding", "OpenSSLAeadCipher$AES_GCM_SIV");
		putCipher("AES_128/GCM-SIV/NoPadding", "OpenSSLAeadCipher$AES_GCM_SIV$AES_128");
		putCipher("AES_256/GCM-SIV/NoPadding", "OpenSSLAeadCipher$AES_GCM_SIV$AES_256");
		putCipher("ARC4", "OpenSSLStreamCipher$ARC4");
		putAliases("Cipher", "ARC4", "ARCFOUR", "RC4", "1.2.840.113549.3.4", "OID.1.2.840.113549.3.4");
		putCipher("ChaCha20", "OpenSSLStreamCipher$ChaCha20");
		putCipher("ChaCha20/Poly1305/NoPadding", "OpenSSLAeadCipher$ChaCha20Poly1305");
		put("Alg.Alias.Cipher.ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding");

		/* === Mac === */
		putMac("HmacMD5", "1.3.6.1.5.5.8.1.1", "HMAC-MD5", "HMAC/MD5");
		putMac("HmacSHA1", "1.2.840.113549.2.7", "1.3.6.1.5.5.8.1.2", "HMAC-SHA1", "HMAC/SHA1");
		putMac("HmacSHA224", "1.2.840.113549.2.8", "HMAC-SHA224", "HMAC/SHA224", "PBEWITHHMACSHA224");
		putMac("HmacSHA256", "1.2.840.113549.2.9", "2.16.840.1.101.3.4.2.1", "HMAC-SHA256", "HMAC/SHA256", "PBEWITHHMACSHA256");
		putMac("HmacSHA384", "1.2.840.113549.2.10", "HMAC-SHA384", "HMAC/SHA384", "PBEWITHHMACSHA384");
		putMac("HmacSHA512", "1.2.840.113549.2.11", "HMAC-SHA512", "HMAC/SHA512", "PBEWITHHMACSHA512");
		putMac("AESCMAC");
	}

	/* what Conscrypt has and this provider leaves to the system's Bouncy Castle */
	private static final java.util.List<String> LEFT_TO_BC = java.util.Arrays.asList(
	    "AlgorithmParameters", "CertificateFactory", "Cipher", "KeyAgreement", "KeyFactory", "KeyPairGenerator", "Signature");

	private static final String BC_CLASS = "com.android.org.bouncycastle.jce.provider.BouncyCastleProvider";
	private static Provider bouncyCastle;

	/* the system's Bouncy Castle, also when an app removed it or put its own copy in its place */
	private static synchronized Provider bouncyCastle() throws ReflectiveOperationException {
		Provider bc = java.security.Security.getProvider("BC");
		if (bc != null && bc.getClass().getName().equals(BC_CLASS))
			return bc;
		if (bouncyCastle == null)
			bouncyCastle = (Provider)Class.forName(BC_CLASS).newInstance();
		return bouncyCastle;
	}

	static KeyFactory bouncyCastleKeyFactory(String algorithm) throws NoSuchAlgorithmException {
		try {
			return KeyFactory.getInstance(algorithm, bouncyCastle());
		} catch (ReflectiveOperationException e) {
			throw new NoSuchAlgorithmException(e);
		}
	}

	/* Apps remove the system's provider "BC" to put their own copy of Bouncy Castle in its place (F-Droid Nearby). On
	 * Android they still get RSA and EC keys from Conscrypt then. */
	@Override
	public Provider.Service getService(String type, String algorithm) {
		Provider.Service service = super.getService(type, algorithm);
		if (service != null || !LEFT_TO_BC.contains(type))
			return service;
		Provider bc = java.security.Security.getProvider("BC");
		if (bc != null && bc.getClass().getName().equals(BC_CLASS))
			return null; // it is asked next
		try {
			return bouncyCastle().getService(type, algorithm);
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	private void putAliases(String type, String algorithm, String... aliases) {
		for (String alias : aliases)
			put("Alg.Alias." + type + "." + alias, algorithm);
	}

	/* like Conscrypt: only keys that give their key material as RAW */
	private void putCipher(String transformation, String className) {
		put("Cipher." + transformation, PREFIX + className);
		put("Cipher." + transformation + " SupportedKeyFormats", "RAW");
	}

	/* Keys with the numbers for libcrypto: AndroidKeyStore's private keys have their own provider, and an RSA key without
	 * its primes stays with Bouncy Castle */
	private static final String RSA_KEYS = "java.security.interfaces.RSAPrivateCrtKey|java.security.interfaces.RSAPublicKey";
	private static final String EC_KEYS = "java.security.interfaces.ECPrivateKey|java.security.interfaces.ECPublicKey";

	private void putSignature(String algorithm, String className, String keyClasses) {
		put("Signature." + algorithm, PREFIX + "OpenSSLSignature$" + className);
		put("Signature." + algorithm + " SupportedKeyClasses", keyClasses);
	}

	private void putRSASignature(String digest, String oid, String digestOid) {
		String algorithm = digest + "withRSA";
		putSignature(algorithm, digest + "RSA", RSA_KEYS);
		putAliases("Signature", algorithm, algorithm + "Encryption", digest + "/RSA", oid, "OID." + oid,
		           digestOid + "with1.2.840.113549.1.1.1", digestOid + "with" + oid);
	}

	private void putECDSASignature(String digest, String oid, String digestOid) {
		String algorithm = digest + "withECDSA";
		putSignature(algorithm, digest + "ECDSA", EC_KEYS);
		putAliases("Signature", algorithm, digest + "/ECDSA", oid, "OID." + oid, digestOid + "with1.2.840.10045.2.1");
	}

	private void putRSACipher(String padding, String className) {
		put("Cipher.RSA/ECB/" + padding, PREFIX + "RSACipher$" + className);
		put("Cipher.RSA/ECB/" + padding + " SupportedKeyClasses", RSA_KEYS);
		put("Alg.Alias.Cipher.RSA/None/" + padding, "RSA/ECB/" + padding);
	}

	private void putMac(String algorithm, String... aliases) {
		put("Mac." + algorithm, PREFIX + "OpenSSLMac$" + algorithm);
		put("Mac." + algorithm + " SupportedKeyFormats", "RAW");
		putAliases("Mac", algorithm, aliases);
	}
}
