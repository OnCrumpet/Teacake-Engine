/*
 * JNI part of android.atl.crypto: digests, MACs, AES, ChaCha20, X25519, Ed25519 and RSA signatures in OpenSSL's
 * libcrypto, as Conscrypt's NativeCrypto does them in BoringSSL on Android. The Java side checks offsets and lengths like Conscrypt's Java
 * classes; the checks here only keep a wrong length from reaching memory outside the arrays.
 */

#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/random.h>

#include <openssl/core_names.h>
#include <openssl/ec.h>
#include <openssl/err.h>
#include <openssl/evp.h>
#include <openssl/proverr.h>
#include <openssl/rsa.h>
#include <openssl/x509.h>

#include "../defines.h"

#include "../generated_headers/android_atl_crypto_NativeCrypto.h"

/* the same order as NativeCrypto.MD5 ... SHA512 */
static const char *const digest_names[] = {"MD5", "SHA1", "SHA224", "SHA256", "SHA384", "SHA512"};

static const EVP_MD *get_md(jint md)
{
	switch (md) {
		case 0: return EVP_md5();
		case 1: return EVP_sha1();
		case 2: return EVP_sha224();
		case 3: return EVP_sha256();
		case 4: return EVP_sha384();
		case 5: return EVP_sha512();
		default: return NULL;
	}
}

static void throw(JNIEnv *env, const char *class, const char *message)
{
	jclass exception = (*env)->FindClass(env, class);
	if (exception)
		(*env)->ThrowNew(env, exception, message);
}

/* throws the exception for the first error on OpenSSL's queue (like Conscrypt's throwExceptionFromBoringSSLError) and clears it */
static void throw_openssl(JNIEnv *env, const char *class, const char *what)
{
	char message[256];
	unsigned long error = ERR_peek_error();
	if (error) {
		ERR_error_string_n(error, message, sizeof(message));
	} else {
		strncpy(message, what, sizeof(message) - 1);
		message[sizeof(message) - 1] = '\0';
	}
	ERR_clear_error();
	throw(env, class, message);
}

static jboolean range_ok(JNIEnv *env, jbyteArray array, jint offset, jint len)
{
	jsize size = array ? (*env)->GetArrayLength(env, array) : 0;
	if (offset < 0 || len < 0 || offset > size || len > size - offset) {
		throw(env, "java/lang/ArrayIndexOutOfBoundsException", "offset/length outside the array");
		return JNI_FALSE;
	}
	return JNI_TRUE;
}

/* ---- MessageDigest ---- */

JNIEXPORT jlong JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1MD_1CTX_1create(JNIEnv *env, jclass clazz, jint md)
{
	EVP_MD_CTX *ctx = EVP_MD_CTX_new();
	if (!ctx || !EVP_DigestInit_ex(ctx, get_md(md), NULL)) {
		EVP_MD_CTX_free(ctx);
		throw_openssl(env, "java/lang/RuntimeException", "EVP_DigestInit_ex");
		return 0;
	}
	return _INTPTR(ctx);
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1DigestUpdate(JNIEnv *env, jclass clazz, jlong ctx, jbyteArray input, jint offset, jint len)
{
	if (!range_ok(env, input, offset, len))
		return;
	jbyte *data = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
	EVP_DigestUpdate(_PTR(ctx), data + offset, len);
	(*env)->ReleasePrimitiveArrayCritical(env, input, data, JNI_ABORT);
}

JNIEXPORT jint JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1DigestFinal(JNIEnv *env, jclass clazz, jlong ctx, jbyteArray output, jint offset)
{
	unsigned char digest[EVP_MAX_MD_SIZE];
	unsigned int len = 0;
	EVP_DigestFinal_ex(_PTR(ctx), digest, &len);
	/* MessageDigest starts over after digest() */
	EVP_DigestInit_ex(_PTR(ctx), NULL, NULL);
	if (!range_ok(env, output, offset, len))
		return 0;
	(*env)->SetByteArrayRegion(env, output, offset, len, (jbyte *)digest);
	return len;
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1DigestReset(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_DigestInit_ex(_PTR(ctx), NULL, NULL);
}

JNIEXPORT jlong JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1MD_1CTX_1copy(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_MD_CTX *copy = EVP_MD_CTX_new();
	if (!copy || !EVP_MD_CTX_copy_ex(copy, _PTR(ctx))) {
		EVP_MD_CTX_free(copy);
		throw_openssl(env, "java/lang/RuntimeException", "EVP_MD_CTX_copy_ex");
		return 0;
	}
	return _INTPTR(copy);
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1MD_1CTX_1free(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_MD_CTX_free(_PTR(ctx));
}

/* ---- HMAC and AES-CMAC ---- */

/* with a parameter that names the digest or the cipher */
static jlong mac_create(JNIEnv *env, const char *name, const char *param, const char *value, jbyteArray key)
{
	EVP_MAC *mac = EVP_MAC_fetch(NULL, name, NULL); // cached by libcrypto
	EVP_MAC_CTX *ctx = mac ? EVP_MAC_CTX_new(mac) : NULL;
	EVP_MAC_free(mac); // the context keeps its own reference
	OSSL_PARAM params[] = {
		OSSL_PARAM_construct_utf8_string(param, (char *)value, 0),
		OSSL_PARAM_construct_end(),
	};
	jsize key_len = (*env)->GetArrayLength(env, key);
	jbyte *key_bytes = (*env)->GetByteArrayElements(env, key, NULL);
	/* HMAC takes an empty key; OpenSSL wants a non-NULL pointer for it */
	static const unsigned char empty[1];
	int ret = ctx && EVP_MAC_init(ctx, key_len ? (unsigned char *)key_bytes : empty, key_len, params);
	(*env)->ReleaseByteArrayElements(env, key, key_bytes, JNI_ABORT);
	if (!ret) {
		EVP_MAC_CTX_free(ctx);
		throw_openssl(env, "java/lang/RuntimeException", "EVP_MAC_init");
		return 0;
	}
	return _INTPTR(ctx);
}

JNIEXPORT jlong JNICALL Java_android_atl_crypto_NativeCrypto_HMAC_1create(JNIEnv *env, jclass clazz, jint md, jbyteArray key)
{
	return mac_create(env, OSSL_MAC_NAME_HMAC, OSSL_MAC_PARAM_DIGEST, digest_names[md], key);
}

JNIEXPORT jlong JNICALL Java_android_atl_crypto_NativeCrypto_CMAC_1create(JNIEnv *env, jclass clazz, jbyteArray key)
{
	jsize key_len = (*env)->GetArrayLength(env, key);
	const char *cipher = key_len == 16 ? "AES-128-CBC" : key_len == 24 ? "AES-192-CBC" : "AES-256-CBC";
	return mac_create(env, OSSL_MAC_NAME_CMAC, OSSL_MAC_PARAM_CIPHER, cipher, key);
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_HMAC_1Update(JNIEnv *env, jclass clazz, jlong ctx, jbyteArray input, jint offset, jint len)
{
	if (!range_ok(env, input, offset, len))
		return;
	jbyte *data = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
	EVP_MAC_update(_PTR(ctx), (unsigned char *)data + offset, len);
	(*env)->ReleasePrimitiveArrayCritical(env, input, data, JNI_ABORT);
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_HMAC_1Final(JNIEnv *env, jclass clazz, jlong ctx)
{
	unsigned char mac[EVP_MAX_MD_SIZE];
	size_t len = 0;
	EVP_MAC_final(_PTR(ctx), mac, &len, sizeof(mac));
	/* ready for the next message with the same key, as Mac.doFinal() requires */
	EVP_MAC_init(_PTR(ctx), NULL, 0, NULL);
	jbyteArray result = (*env)->NewByteArray(env, len);
	if (result)
		(*env)->SetByteArrayRegion(env, result, 0, len, (jbyte *)mac);
	return result;
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_HMAC_1Reset(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_MAC_init(_PTR(ctx), NULL, 0, NULL);
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_HMAC_1free(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_MAC_CTX_free(_PTR(ctx));
}

/* ---- AES ECB/CBC/CTR and ChaCha20 ---- */

static const EVP_CIPHER *get_cipher(jint mode, jint key_len)
{
	static const EVP_CIPHER *(*const ciphers[3][3])(void) = {
		{EVP_aes_128_ecb, EVP_aes_192_ecb, EVP_aes_256_ecb},
		{EVP_aes_128_cbc, EVP_aes_192_cbc, EVP_aes_256_cbc},
		{EVP_aes_128_ctr, EVP_aes_192_ctr, EVP_aes_256_ctr},
	};
	if (mode == 3)
		return key_len == 32 ? EVP_chacha20() : NULL;
	if (mode < 0 || mode > 2 || (key_len != 16 && key_len != 24 && key_len != 32))
		return NULL;
	return ciphers[mode][(key_len - 16) / 8]();
}

JNIEXPORT jlong JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1CIPHER_1CTX_1new(JNIEnv *env, jclass clazz)
{
	EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
	if (!ctx)
		throw(env, "java/lang/OutOfMemoryError", "EVP_CIPHER_CTX_new");
	return _INTPTR(ctx);
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1CIPHER_1CTX_1free(JNIEnv *env, jclass clazz, jlong ctx)
{
	EVP_CIPHER_CTX_free(_PTR(ctx));
}

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1CipherInit(JNIEnv *env, jclass clazz, jlong ctx, jint mode, jbyteArray key, jbyteArray iv, jboolean encrypting, jboolean padding)
{
	const EVP_CIPHER *cipher = get_cipher(mode, (*env)->GetArrayLength(env, key));
	unsigned char key_bytes[32], iv_bytes[16];
	if (!cipher || (iv && (*env)->GetArrayLength(env, iv) != EVP_CIPHER_get_iv_length(cipher))) {
		throw(env, "java/lang/IllegalArgumentException", "key or IV length");
		return;
	}
	(*env)->GetByteArrayRegion(env, key, 0, EVP_CIPHER_get_key_length(cipher), (jbyte *)key_bytes);
	if (iv)
		(*env)->GetByteArrayRegion(env, iv, 0, sizeof(iv_bytes), (jbyte *)iv_bytes);
	if (!EVP_CipherInit_ex(_PTR(ctx), cipher, NULL, key_bytes, iv ? iv_bytes : NULL, encrypting)) {
		OPENSSL_cleanse(key_bytes, sizeof(key_bytes));
		throw_openssl(env, "java/lang/RuntimeException", "EVP_CipherInit_ex");
		return;
	}
	OPENSSL_cleanse(key_bytes, sizeof(key_bytes));
	EVP_CIPHER_CTX_set_padding(_PTR(ctx), padding);
}

JNIEXPORT jint JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1CipherUpdate(JNIEnv *env, jclass clazz, jlong ctx, jbyteArray output, jint output_offset, jbyteArray input, jint input_offset, jint input_len)
{
	if (!range_ok(env, input, input_offset, input_len) || !range_ok(env, output, output_offset, 0))
		return 0;
	/* OpenSSL writes at most input_len plus one block; the Java side makes room for what it will really write, which
	 * can be less, so go through a buffer when the array could be too short for the worst case */
	jint room = (*env)->GetArrayLength(env, output) - output_offset;
	jint worst = input_len + EVP_CIPHER_CTX_get_block_size(_PTR(ctx));
	unsigned char *buffer = worst > room ? malloc(worst) : NULL;
	if (worst > room && !buffer) {
		throw(env, "java/lang/OutOfMemoryError", "EVP_CipherUpdate");
		return 0;
	}
	jbyte *in = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
	jbyte *out = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
	int written = 0;
	int ret = EVP_CipherUpdate(_PTR(ctx), buffer ? buffer : (unsigned char *)out + output_offset, &written, (unsigned char *)in + input_offset, input_len);
	if (ret && buffer && written <= room)
		memcpy(out + output_offset, buffer, written);
	(*env)->ReleasePrimitiveArrayCritical(env, output, out, 0);
	(*env)->ReleasePrimitiveArrayCritical(env, input, in, JNI_ABORT);
	free(buffer);
	if (!ret) {
		throw_openssl(env, "java/lang/RuntimeException", "EVP_CipherUpdate");
		return 0;
	}
	if (written > room) {
		throw(env, "java/lang/IllegalStateException", "EVP_CipherUpdate wrote more than the output array holds");
		return 0;
	}
	return written;
}

JNIEXPORT jint JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1CipherFinal(JNIEnv *env, jclass clazz, jlong ctx, jbyteArray output, jint output_offset)
{
	unsigned char block[EVP_MAX_BLOCK_LENGTH];
	int written = 0;
	if (!EVP_CipherFinal_ex(_PTR(ctx), block, &written)) {
		/* as Conscrypt maps BoringSSL's CIPHER_R_* reasons */
		unsigned long error = ERR_peek_error();
		int lib = ERR_GET_LIB(error), reason = ERR_GET_REASON(error);
		if ((lib == ERR_LIB_PROV && reason == PROV_R_WRONG_FINAL_BLOCK_LENGTH) ||
		    (lib == ERR_LIB_EVP && (reason == EVP_R_WRONG_FINAL_BLOCK_LENGTH || reason == EVP_R_DATA_NOT_MULTIPLE_OF_BLOCK_LENGTH)))
			throw_openssl(env, "javax/crypto/IllegalBlockSizeException", "EVP_CipherFinal_ex");
		else
			throw_openssl(env, "javax/crypto/BadPaddingException", "EVP_CipherFinal_ex");
		return 0;
	}
	if (!range_ok(env, output, output_offset, written))
		return 0;
	(*env)->SetByteArrayRegion(env, output, output_offset, written, (jbyte *)block);
	return written;
}

/* ---- AEAD (one shot, like BoringSSL's EVP_AEAD that Conscrypt uses) ---- */

#define AEAD_AES_GCM 0
#define AEAD_CHACHA20_POLY1305 1
#define AEAD_AES_GCM_SIV 2

/* there is no function for it as for the others; fetched once and kept */
static const EVP_CIPHER *get_gcm_siv(jint key_len)
{
	static EVP_CIPHER *ciphers[2];
	if (key_len != 16 && key_len != 32)
		return NULL;
	EVP_CIPHER **slot = &ciphers[key_len == 32];
	EVP_CIPHER *cipher = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
	if (cipher)
		return cipher;
	cipher = EVP_CIPHER_fetch(NULL, key_len == 32 ? "AES-256-GCM-SIV" : "AES-128-GCM-SIV", NULL);
	EVP_CIPHER *expected = NULL;
	if (cipher && !__atomic_compare_exchange_n(slot, &expected, cipher, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
		EVP_CIPHER_free(cipher);
		cipher = expected;
	}
	return cipher;
}

static const EVP_CIPHER *get_aead(jint aead, jint key_len)
{
	switch (aead) {
		case AEAD_AES_GCM: return key_len == 16 ? EVP_aes_128_gcm() : key_len == 32 ? EVP_aes_256_gcm() : NULL;
		case AEAD_CHACHA20_POLY1305: return EVP_chacha20_poly1305();
		case AEAD_AES_GCM_SIV: return get_gcm_siv(key_len);
		default: return NULL;
	}
}

static jint aead(JNIEnv *env, jboolean seal, jint aead, jbyteArray key, jint tag_len, jbyteArray output, jint output_offset,
                 jbyteArray iv, jbyteArray input, jint input_offset, jint input_len, jbyteArray aad)
{
	jsize key_len = (*env)->GetArrayLength(env, key);
	const EVP_CIPHER *cipher = get_aead(aead, key_len);
	jint text_len = seal ? input_len : input_len - tag_len;
	jint output_len = seal ? input_len + tag_len : text_len;
	if (!cipher || key_len != EVP_CIPHER_get_key_length(cipher) || (*env)->GetArrayLength(env, iv) != 12 || tag_len < 1 || tag_len > 16) {
		throw(env, "java/lang/IllegalArgumentException", "key, IV or tag length");
		return 0;
	}
	if (text_len < 0) {
		throw(env, "javax/crypto/AEADBadTagException", "input shorter than the tag");
		return 0;
	}
	if (!range_ok(env, input, input_offset, input_len) || !range_ok(env, output, output_offset, output_len))
		return 0;

	unsigned char key_bytes[32], iv_bytes[12], tag[16];
	(*env)->GetByteArrayRegion(env, key, 0, key_len, (jbyte *)key_bytes);
	(*env)->GetByteArrayRegion(env, iv, 0, sizeof(iv_bytes), (jbyte *)iv_bytes);
	jsize aad_len = aad ? (*env)->GetArrayLength(env, aad) : 0;
	jbyte *aad_bytes = aad_len ? (*env)->GetByteArrayElements(env, aad, NULL) : NULL;
	if (!seal)
		(*env)->GetByteArrayRegion(env, input, input_offset + text_len, tag_len, (jbyte *)tag);

	EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
	int len = 0, ok = ctx &&
	                  EVP_CipherInit_ex(ctx, cipher, NULL, key_bytes, iv_bytes, seal) &&
	                  (!aad_len || EVP_CipherUpdate(ctx, NULL, &len, (unsigned char *)aad_bytes, aad_len)) &&
	                  (seal || EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_AEAD_SET_TAG, tag_len, tag));
	OPENSSL_cleanse(key_bytes, sizeof(key_bytes));
	if (aad_bytes)
		(*env)->ReleaseByteArrayElements(env, aad, aad_bytes, JNI_ABORT);

	int written = 0, final_len = 0;
	if (ok) {
		/* input and output may be the same array at the same offset (in place); the Java side copies overlapping input */
		jbyte *in = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
		jbyte *out = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
		ok = (!text_len || EVP_CipherUpdate(ctx, (unsigned char *)out + output_offset, &written, (unsigned char *)in + input_offset, text_len)) &&
		     EVP_CipherFinal_ex(ctx, (unsigned char *)out + output_offset + written, &final_len);
		if (!ok && !seal) // no plaintext from a message that failed authentication
			memset(out + output_offset, 0, text_len);
		(*env)->ReleasePrimitiveArrayCritical(env, output, out, 0);
		(*env)->ReleasePrimitiveArrayCritical(env, input, in, JNI_ABORT);
		written += final_len;
	}
	if (ok && seal) {
		ok = EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_AEAD_GET_TAG, tag_len, tag);
		if (ok)
			(*env)->SetByteArrayRegion(env, output, output_offset + written, tag_len, (jbyte *)tag);
		written += tag_len;
	}
	EVP_CIPHER_CTX_free(ctx);
	if (!ok) {
		if (seal)
			throw_openssl(env, "java/lang/RuntimeException", "AEAD seal");
		else
			throw_openssl(env, "javax/crypto/AEADBadTagException", "AEAD open");
		return 0;
	}
	return written;
}

JNIEXPORT jint JNICALL Java_android_atl_crypto_NativeCrypto_AEAD_1seal(JNIEnv *env, jclass clazz, jint aead_type, jbyteArray key, jint tag_len, jbyteArray output, jint output_offset, jbyteArray iv, jbyteArray input, jint input_offset, jint input_len, jbyteArray aad)
{
	return aead(env, JNI_TRUE, aead_type, key, tag_len, output, output_offset, iv, input, input_offset, input_len, aad);
}

JNIEXPORT jint JNICALL Java_android_atl_crypto_NativeCrypto_AEAD_1open(JNIEnv *env, jclass clazz, jint aead_type, jbyteArray key, jint tag_len, jbyteArray output, jint output_offset, jbyteArray iv, jbyteArray input, jint input_offset, jint input_len, jbyteArray aad)
{
	return aead(env, JNI_FALSE, aead_type, key, tag_len, output, output_offset, iv, input, input_offset, input_len, aad);
}

/* ---- X25519 and Ed25519 ---- */

static jbyteArray new_bytes(JNIEnv *env, const unsigned char *bytes, size_t len)
{
	jbyteArray array = (*env)->NewByteArray(env, len);
	if (array)
		(*env)->SetByteArrayRegion(env, array, 0, len, (const jbyte *)bytes);
	return array;
}

/* the key from its bare 32 bytes; NULL with an exception if it has another length */
static EVP_PKEY *raw_key(JNIEnv *env, int type, jboolean private, jbyteArray key)
{
	unsigned char bytes[32];
	if ((*env)->GetArrayLength(env, key) != sizeof(bytes)) {
		throw(env, "java/lang/IllegalArgumentException", "Invalid key size");
		return NULL;
	}
	(*env)->GetByteArrayRegion(env, key, 0, sizeof(bytes), (jbyte *)bytes);
	EVP_PKEY *pkey = private ? EVP_PKEY_new_raw_private_key(type, NULL, bytes, sizeof(bytes))
	                         : EVP_PKEY_new_raw_public_key(type, NULL, bytes, sizeof(bytes));
	OPENSSL_cleanse(bytes, sizeof(bytes));
	if (!pkey)
		throw_openssl(env, "java/lang/RuntimeException", "EVP_PKEY_new_raw_key");
	return pkey;
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1PKEY_1public_1from_1private(JNIEnv *env, jclass clazz, jboolean x25519, jbyteArray private_key)
{
	EVP_PKEY *key = raw_key(env, x25519 ? EVP_PKEY_X25519 : EVP_PKEY_ED25519, JNI_TRUE, private_key);
	if (!key)
		return NULL;
	unsigned char public_key[32];
	size_t len = sizeof(public_key);
	int ok = EVP_PKEY_get_raw_public_key(key, public_key, &len);
	EVP_PKEY_free(key);
	if (!ok) {
		throw_openssl(env, "java/lang/RuntimeException", "EVP_PKEY_get_raw_public_key");
		return NULL;
	}
	return new_bytes(env, public_key, len);
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_X25519(JNIEnv *env, jclass clazz, jbyteArray private_key, jbyteArray public_key)
{
	EVP_PKEY *own = raw_key(env, EVP_PKEY_X25519, JNI_TRUE, private_key);
	EVP_PKEY *peer = own ? raw_key(env, EVP_PKEY_X25519, JNI_FALSE, public_key) : NULL;
	jbyteArray result = NULL;
	if (peer) {
		unsigned char secret[32];
		size_t len = sizeof(secret);
		EVP_PKEY_CTX *ctx = EVP_PKEY_CTX_new(own, NULL);
		if (ctx && EVP_PKEY_derive_init(ctx) > 0 && EVP_PKEY_derive_set_peer(ctx, peer) > 0 && EVP_PKEY_derive(ctx, secret, &len) > 0)
			result = new_bytes(env, secret, len);
		else
			ERR_clear_error();
		OPENSSL_cleanse(secret, sizeof(secret));
		EVP_PKEY_CTX_free(ctx);
	}
	EVP_PKEY_free(peer);
	EVP_PKEY_free(own);
	return result;
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_ED25519_1sign(JNIEnv *env, jclass clazz, jbyteArray private_key, jbyteArray message)
{
	EVP_PKEY *key = raw_key(env, EVP_PKEY_ED25519, JNI_TRUE, private_key);
	if (!key)
		return NULL;
	unsigned char signature[64];
	size_t len = sizeof(signature);
	EVP_MD_CTX *ctx = EVP_MD_CTX_new();
	jbyte *bytes = (*env)->GetByteArrayElements(env, message, NULL);
	int ok = ctx && EVP_DigestSignInit(ctx, NULL, NULL, NULL, key) > 0 &&
	         EVP_DigestSign(ctx, signature, &len, (unsigned char *)bytes, (*env)->GetArrayLength(env, message)) > 0;
	(*env)->ReleaseByteArrayElements(env, message, bytes, JNI_ABORT);
	EVP_MD_CTX_free(ctx);
	EVP_PKEY_free(key);
	if (!ok) {
		throw_openssl(env, "java/lang/RuntimeException", "EVP_DigestSign");
		return NULL;
	}
	return new_bytes(env, signature, len);
}

JNIEXPORT jboolean JNICALL Java_android_atl_crypto_NativeCrypto_ED25519_1verify(JNIEnv *env, jclass clazz, jbyteArray public_key, jbyteArray message, jbyteArray signature)
{
	EVP_PKEY *key = raw_key(env, EVP_PKEY_ED25519, JNI_FALSE, public_key);
	if (!key)
		return JNI_FALSE;
	EVP_MD_CTX *ctx = EVP_MD_CTX_new();
	jbyte *bytes = (*env)->GetByteArrayElements(env, message, NULL);
	jbyte *signature_bytes = (*env)->GetByteArrayElements(env, signature, NULL);
	int ok = ctx && EVP_DigestVerifyInit(ctx, NULL, NULL, NULL, key) > 0 &&
	         EVP_DigestVerify(ctx, (unsigned char *)signature_bytes, (*env)->GetArrayLength(env, signature),
	                          (unsigned char *)bytes, (*env)->GetArrayLength(env, message)) == 1;
	(*env)->ReleaseByteArrayElements(env, signature, signature_bytes, JNI_ABORT);
	(*env)->ReleaseByteArrayElements(env, message, bytes, JNI_ABORT);
	EVP_MD_CTX_free(ctx);
	EVP_PKEY_free(key);
	ERR_clear_error();
	return ok;
}

/* ---- RSA and EC ---- */

/* the key from PKCS#8 (private) or X.509 (public); NULL without an exception if it is neither */
static EVP_PKEY *parse_key(JNIEnv *env, jboolean private, jbyteArray encoded)
{
	jsize len = (*env)->GetArrayLength(env, encoded);
	jbyte *bytes = (*env)->GetByteArrayElements(env, encoded, NULL);
	const unsigned char *p = (const unsigned char *)bytes;
	EVP_PKEY *key = NULL;
	if (private) {
		PKCS8_PRIV_KEY_INFO *info = d2i_PKCS8_PRIV_KEY_INFO(NULL, &p, len);
		if (info)
			key = EVP_PKCS82PKEY(info);
		PKCS8_PRIV_KEY_INFO_free(info);
	} else {
		key = d2i_PUBKEY(NULL, &p, len);
	}
	(*env)->ReleaseByteArrayElements(env, encoded, bytes, JNI_ABORT);
	return key;
}

/* {PKCS#8, X.509}; frees the key */
static jobjectArray marshal_key_pair(JNIEnv *env, EVP_PKEY *key)
{
	unsigned char *private = NULL, *public = NULL;
	PKCS8_PRIV_KEY_INFO *info = key ? EVP_PKEY2PKCS8(key) : NULL;
	int private_len = info ? i2d_PKCS8_PRIV_KEY_INFO(info, &private) : 0;
	int public_len = info ? i2d_PUBKEY(key, &public) : 0;
	jobjectArray result = NULL;
	if (private_len > 0 && public_len > 0) {
		result = (*env)->NewObjectArray(env, 2, (*env)->FindClass(env, "[B"), NULL);
		if (result) {
			(*env)->SetObjectArrayElement(env, result, 0, new_bytes(env, private, private_len));
			(*env)->SetObjectArrayElement(env, result, 1, new_bytes(env, public, public_len));
		}
	} else {
		throw_openssl(env, "java/lang/RuntimeException", "key generation");
	}
	if (private)
		OPENSSL_clear_free(private, private_len);
	OPENSSL_free(public);
	PKCS8_PRIV_KEY_INFO_free(info);
	EVP_PKEY_free(key);
	return result;
}

JNIEXPORT jobjectArray JNICALL Java_android_atl_crypto_NativeCrypto_RSA_1generate_1key(JNIEnv *env, jclass clazz, jint bits, jbyteArray public_exponent)
{
	jbyte *exponent_bytes = (*env)->GetByteArrayElements(env, public_exponent, NULL);
	BIGNUM *exponent = BN_bin2bn((unsigned char *)exponent_bytes, (*env)->GetArrayLength(env, public_exponent), NULL);
	(*env)->ReleaseByteArrayElements(env, public_exponent, exponent_bytes, JNI_ABORT);
	EVP_PKEY_CTX *ctx = EVP_PKEY_CTX_new_id(EVP_PKEY_RSA, NULL);
	EVP_PKEY *key = NULL;
	if (ctx && exponent && EVP_PKEY_keygen_init(ctx) > 0 && EVP_PKEY_CTX_set_rsa_keygen_bits(ctx, bits) > 0 &&
	    EVP_PKEY_CTX_set1_rsa_keygen_pubexp(ctx, exponent) > 0 && EVP_PKEY_generate(ctx, &key) <= 0)
		key = NULL;
	EVP_PKEY_CTX_free(ctx);
	BN_free(exponent);
	return marshal_key_pair(env, key);
}

/* by its name, NIST's name or its OID */
static int curve_nid(JNIEnv *env, jstring curve)
{
	const char *name = (*env)->GetStringUTFChars(env, curve, NULL);
	int nid = EC_curve_nist2nid(name);
	if (nid == NID_undef)
		nid = OBJ_txt2nid(name);
	(*env)->ReleaseStringUTFChars(env, curve, name);
	ERR_clear_error();
	return nid;
}

JNIEXPORT jboolean JNICALL Java_android_atl_crypto_NativeCrypto_EC_1curve_1exists(JNIEnv *env, jclass clazz, jstring curve)
{
	int nid = curve_nid(env, curve);
	EC_GROUP *group = nid != NID_undef ? EC_GROUP_new_by_curve_name(nid) : NULL;
	bool exists = group != NULL;
	EC_GROUP_free(group);
	ERR_clear_error();
	return exists;
}

JNIEXPORT jobjectArray JNICALL Java_android_atl_crypto_NativeCrypto_EC_1generate_1key(JNIEnv *env, jclass clazz, jstring curve)
{
	EVP_PKEY_CTX *ctx = EVP_PKEY_CTX_new_id(EVP_PKEY_EC, NULL);
	EVP_PKEY *key = NULL;
	if (ctx && EVP_PKEY_keygen_init(ctx) > 0 && EVP_PKEY_CTX_set_ec_paramgen_curve_nid(ctx, curve_nid(env, curve)) > 0 &&
	    EVP_PKEY_generate(ctx, &key) <= 0)
		key = NULL;
	EVP_PKEY_CTX_free(ctx);
	return marshal_key_pair(env, key);
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_ECDH(JNIEnv *env, jclass clazz, jbyteArray pkcs8, jbyteArray x509)
{
	EVP_PKEY *own = parse_key(env, JNI_TRUE, pkcs8);
	EVP_PKEY *peer = own ? parse_key(env, JNI_FALSE, x509) : NULL;
	EVP_PKEY_CTX *ctx = peer ? EVP_PKEY_CTX_new(own, NULL) : NULL;
	unsigned char secret[66 + 6]; // the largest curves have 571 bits
	size_t len = sizeof(secret);
	jbyteArray result = NULL;
	if (ctx && EVP_PKEY_derive_init(ctx) > 0 && EVP_PKEY_derive_set_peer(ctx, peer) > 0 && EVP_PKEY_derive(ctx, secret, &len) > 0)
		result = new_bytes(env, secret, len);
	ERR_clear_error();
	OPENSSL_cleanse(secret, sizeof(secret));
	EVP_PKEY_CTX_free(ctx);
	EVP_PKEY_free(peer);
	EVP_PKEY_free(own);
	return result;
}

/* a context for signing (private key as PKCS#8) or verifying (public key as X.509) a digest */
static EVP_PKEY_CTX *signature_context(JNIEnv *env, jboolean sign, jbyteArray encoded_key, jint md, jboolean pss, jint mgf_md, jint salt_length)
{
	EVP_PKEY *key = parse_key(env, sign, encoded_key);
	EVP_PKEY_CTX *ctx = key ? EVP_PKEY_CTX_new(key, NULL) : NULL;
	bool rsa = key && EVP_PKEY_get_base_id(key) == EVP_PKEY_RSA;
	EVP_PKEY_free(key); // the context keeps its own reference
	if (ctx && (sign ? EVP_PKEY_sign_init(ctx) : EVP_PKEY_verify_init(ctx)) > 0 &&
	    (!rsa || EVP_PKEY_CTX_set_rsa_padding(ctx, pss ? RSA_PKCS1_PSS_PADDING : RSA_PKCS1_PADDING) > 0) &&
	    EVP_PKEY_CTX_set_signature_md(ctx, get_md(md)) > 0 &&
	    (!pss || (EVP_PKEY_CTX_set_rsa_mgf1_md(ctx, get_md(mgf_md)) > 0 && EVP_PKEY_CTX_set_rsa_pss_saltlen(ctx, salt_length) > 0)))
		return ctx;
	EVP_PKEY_CTX_free(ctx);
	throw_openssl(env, "java/lang/RuntimeException", "signature key");
	return NULL;
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1PKEY_1sign(JNIEnv *env, jclass clazz, jbyteArray pkcs8, jint md, jboolean pss, jint mgf_md, jint salt_length, jbyteArray digest)
{
	EVP_PKEY_CTX *ctx = signature_context(env, JNI_TRUE, pkcs8, md, pss, mgf_md, salt_length);
	if (!ctx)
		return NULL;
	unsigned char digest_bytes[EVP_MAX_MD_SIZE];
	jsize digest_len = (*env)->GetArrayLength(env, digest);
	if (digest_len > (jsize)sizeof(digest_bytes))
		digest_len = sizeof(digest_bytes);
	(*env)->GetByteArrayRegion(env, digest, 0, digest_len, (jbyte *)digest_bytes);
	size_t len = EVP_PKEY_get_size(EVP_PKEY_CTX_get0_pkey(ctx));
	unsigned char *signature = malloc(len);
	jbyteArray result = NULL;
	if (signature && EVP_PKEY_sign(ctx, signature, &len, digest_bytes, digest_len) > 0)
		result = new_bytes(env, signature, len);
	else
		throw_openssl(env, "java/lang/RuntimeException", "EVP_PKEY_sign");
	free(signature);
	EVP_PKEY_CTX_free(ctx);
	return result;
}

JNIEXPORT jboolean JNICALL Java_android_atl_crypto_NativeCrypto_EVP_1PKEY_1verify(JNIEnv *env, jclass clazz, jbyteArray x509, jint md, jboolean pss, jint mgf_md, jint salt_length, jbyteArray digest, jbyteArray signature)
{
	EVP_PKEY_CTX *ctx = signature_context(env, JNI_FALSE, x509, md, pss, mgf_md, salt_length);
	if (!ctx)
		return JNI_FALSE;
	jbyte *digest_bytes = (*env)->GetByteArrayElements(env, digest, NULL);
	jbyte *signature_bytes = (*env)->GetByteArrayElements(env, signature, NULL);
	int ok = EVP_PKEY_verify(ctx, (unsigned char *)signature_bytes, (*env)->GetArrayLength(env, signature),
	                         (unsigned char *)digest_bytes, (*env)->GetArrayLength(env, digest)) == 1;
	(*env)->ReleaseByteArrayElements(env, signature, signature_bytes, JNI_ABORT);
	(*env)->ReleaseByteArrayElements(env, digest, digest_bytes, JNI_ABORT);
	EVP_PKEY_CTX_free(ctx);
	ERR_clear_error();
	return ok;
}

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_RSA_1crypt(JNIEnv *env, jclass clazz, jbyteArray encoded_key, jboolean private, jboolean encrypt, jint padding, jint md, jint mgf_md, jbyteArray label, jbyteArray input)
{
	static const int paddings[] = {RSA_PKCS1_PADDING, RSA_NO_PADDING, RSA_PKCS1_OAEP_PADDING}; // as NativeCrypto.RSA_*_PADDING
	EVP_PKEY *key = parse_key(env, private, encoded_key);
	size_t len = key ? EVP_PKEY_get_size(key) : 0;
	EVP_PKEY_CTX *ctx = key ? EVP_PKEY_CTX_new(key, NULL) : NULL;
	EVP_PKEY_free(key); // the context keeps its own reference
	/* the block of a signature is made with the private key and opened with the public one */
	int (*init)(EVP_PKEY_CTX *) = encrypt ? (private ? EVP_PKEY_sign_init : EVP_PKEY_encrypt_init)
	                                      : (private ? EVP_PKEY_decrypt_init : EVP_PKEY_verify_recover_init);
	int (*crypt)(EVP_PKEY_CTX *, unsigned char *, size_t *, const unsigned char *, size_t) =
	    encrypt ? (private ? EVP_PKEY_sign : EVP_PKEY_encrypt) : (private ? EVP_PKEY_decrypt : EVP_PKEY_verify_recover);
	int ok = ctx && init(ctx) > 0 && EVP_PKEY_CTX_set_rsa_padding(ctx, paddings[padding]) > 0;
	if (ok && padding == 2) {
		ok = EVP_PKEY_CTX_set_rsa_oaep_md(ctx, get_md(md)) > 0 && EVP_PKEY_CTX_set_rsa_mgf1_md(ctx, get_md(mgf_md)) > 0;
		jsize label_len = label ? (*env)->GetArrayLength(env, label) : 0;
		if (ok && label_len) {
			unsigned char *label_bytes = OPENSSL_malloc(label_len); // the context takes it
			(*env)->GetByteArrayRegion(env, label, 0, label_len, (jbyte *)label_bytes);
			ok = EVP_PKEY_CTX_set0_rsa_oaep_label(ctx, label_bytes, label_len) > 0;
		}
	}
	/* a wrong key is an error, as in BoringSSL; OpenSSL would make up a text instead */
	if (ok && padding == 0 && private && !encrypt)
		EVP_PKEY_CTX_ctrl_str(ctx, "rsa_pkcs1_implicit_rejection", "0");
	unsigned char *output = ok ? malloc(len) : NULL;
	jbyte *input_bytes = (*env)->GetByteArrayElements(env, input, NULL);
	if (output)
		ok = crypt(ctx, output, &len, (unsigned char *)input_bytes, (*env)->GetArrayLength(env, input)) > 0;
	(*env)->ReleaseByteArrayElements(env, input, input_bytes, JNI_ABORT);
	jbyteArray result = NULL;
	if (output && ok)
		result = new_bytes(env, output, len);
	else if (!ctx)
		throw_openssl(env, "java/lang/RuntimeException", "RSA key");
	else
		throw_openssl(env, encrypt ? "javax/crypto/IllegalBlockSizeException" : "javax/crypto/BadPaddingException", "RSA");
	free(output);
	EVP_PKEY_CTX_free(ctx);
	return result;
}

/* ---- scrypt ---- */

JNIEXPORT jbyteArray JNICALL Java_android_atl_crypto_NativeCrypto_Scrypt_1generate_1key(JNIEnv *env, jclass clazz, jbyteArray password, jbyteArray salt, jint n, jint r, jint p, jint length)
{
	unsigned char *key = malloc(length);
	jbyte *password_bytes = (*env)->GetByteArrayElements(env, password, NULL);
	jbyte *salt_bytes = (*env)->GetByteArrayElements(env, salt, NULL);
	/* the memory it may take, as BoringSSL's callers on Android have no other limit than their own memory */
	uint64_t memory = 256 * (uint64_t)r * ((uint64_t)n + p + 32);
	int ok = key && n > 0 && r > 0 && p > 0 &&
	         EVP_PBE_scrypt((char *)password_bytes, (*env)->GetArrayLength(env, password), (unsigned char *)salt_bytes,
	                        (*env)->GetArrayLength(env, salt), n, r, p, memory, key, length) > 0;
	(*env)->ReleaseByteArrayElements(env, salt, salt_bytes, JNI_ABORT);
	(*env)->ReleaseByteArrayElements(env, password, password_bytes, JNI_ABORT);
	jbyteArray result = ok ? new_bytes(env, key, length) : NULL;
	if (!ok)
		throw_openssl(env, "java/lang/IllegalArgumentException", "EVP_PBE_scrypt");
	free(key);
	return result;
}

/* ---- SecureRandom ---- */

JNIEXPORT void JNICALL Java_android_atl_crypto_NativeCrypto_getrandom(JNIEnv *env, jclass clazz, jbyteArray output)
{
	jsize len = (*env)->GetArrayLength(env, output);
	jbyte *bytes = (*env)->GetByteArrayElements(env, output, NULL);
	jsize done = 0;
	while (done < len) {
		ssize_t ret = getrandom(bytes + done, len - done, 0);
		if (ret < 0) {
			if (errno == EINTR)
				continue;
			(*env)->ReleaseByteArrayElements(env, output, bytes, JNI_ABORT);
			throw(env, "java/lang/RuntimeException", strerror(errno));
			return;
		}
		done += ret;
	}
	(*env)->ReleaseByteArrayElements(env, output, bytes, 0);
}
