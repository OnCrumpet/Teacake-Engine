#include <gtk/gtk.h>
#include <arpa/inet.h>
#include <dlfcn.h>
#include <string.h>
#include <turbojpeg.h>
#include <webp/decode.h>

#include "../defines.h"
#include "../util.h"
#include "NinePatchPaintable.h"

#include "../generated_headers/android_graphics_BitmapFactory.h"

struct _JavaInputStream {
	GInputStream parent_instance;

	jobject is;
	jbyteArray storage;
	int storage_size;
};

G_DECLARE_FINAL_TYPE(JavaInputStream, java_input_stream, ATL, JAVA_INPUT_STREAM, GInputStream);

static gssize java_input_stream_read(GInputStream *gstream, void *buffer, gsize count, GCancellable *cancellable, GError **error)
{
	JavaInputStream *stream = ATL_JAVA_INPUT_STREAM(gstream);
	JNIEnv *env = get_jni_env();

	count = MIN(count, stream->storage_size);

	jint n = J__InputStream__read(env, stream->is, stream->storage, 0, count);
	/* like AOSP's JavaInputStreamAdaptor: an exception thrown by the stream is logged and cleared (calling any
	 * further JNI function with it pending aborts the runtime) and the read fails, so decodeStream returns null */
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
		g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_FAILED, "InputStream.read threw an exception");
		return -1;
	}
	if (n < 0) { // end of stream
		return 0;
	}
	count = n;
	jbyte *storage_buf = (*env)->GetByteArrayElements(env, stream->storage, NULL);
	if (!storage_buf) {
		(*env)->ExceptionClear(env);
		g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_FAILED, "no access to the decode buffer");
		return -1;
	}
	memcpy(buffer, storage_buf, count);
	(*env)->ReleaseByteArrayElements(env, stream->storage, storage_buf, 0);

	return count;
}

static void java_input_stream_class_init(JavaInputStreamClass *klass)
{
	klass->parent_class.read_fn = java_input_stream_read;
}

static void java_input_stream_init(JavaInputStream *self)
{
}

G_DEFINE_TYPE(JavaInputStream, java_input_stream, G_TYPE_INPUT_STREAM)

static GInputStream *java_input_stream_new(JNIEnv *env, jobject is, jbyteArray storage)
{
	JavaInputStream *stream = g_object_new(java_input_stream_get_type(), NULL);
	stream->is = is;
	stream->storage = storage;
	stream->storage_size = (*env)->GetArrayLength(env, storage);
	return &stream->parent_instance;
}

/* Like AOSP's decoder (which hands the "npTc" chunk to the Bitmap, frameworks/base/libs/hwui/jni/
 * BitmapFactory.cpp), find the 9-patch chunk of a PNG. It comes before the image data, so the scan
 * stops at IDAT. The bytes can come from untrusted sources: every length is checked against the
 * data, and the chunk is limited to 1 MB. Returns a byte[] without the CRC, or NULL.
 * Like AOSP's NinePatchPeeker::readChunk() the chunk must have its serialized size, and the byte[] holds it
 * deserialized (wasDeserialized set, the offsets of the arrays filled in) and in device byte order
 * (Res_png_9patch::fileToDevice()): Bitmap.getNinePatchChunk() gives apps that form, e.g. Chrome's
 * ResourceManager reads padding and divs from it. */
static jbyteArray find_ninepatch_chunk(JNIEnv *env, GBytes *bytes)
{
	gsize size;
	const guint8 *data = g_bytes_get_data(bytes, &size);
	static const guint8 signature[8] = { 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };
	gsize pos = 8;

	if (size < 8 || memcmp(data, signature, 8))
		return NULL;
	while (size - pos >= 12) { // length, type, (data), crc
		guint32 length = ((guint32)data[pos] << 24) | ((guint32)data[pos + 1] << 16) | ((guint32)data[pos + 2] << 8) | data[pos + 3];
		const guint8 *type = data + pos + 4;

		if (!memcmp(type, "IDAT", 4) || !memcmp(type, "IEND", 4))
			return NULL;
		if (length > size - pos - 12)
			return NULL;
		if (!memcmp(type, "npTc", 4)) {
			if (length > 1024 * 1024)
				return NULL;
			if (length < sizeof(struct Res_png_9patch))
				return NULL;
			const struct Res_png_9patch *file = (const struct Res_png_9patch *)(data + pos + 8);
			guint32 serialized = sizeof(struct Res_png_9patch) + 4 * ((guint32)file->numXDivs + file->numYDivs + file->numColors);
			if (length != serialized)
				return NULL;
			struct Res_png_9patch *patch = g_memdup2(file, length);
			patch->wasDeserialized = 1; // Res_png_9patch::deserialize()
			patch->xDivsOffset = sizeof(struct Res_png_9patch);
			patch->yDivsOffset = patch->xDivsOffset + patch->numXDivs * sizeof(int32_t);
			patch->colorsOffset = patch->yDivsOffset + patch->numYDivs * sizeof(int32_t);
			uint32_t *values = (uint32_t *)(patch + 1); // fileToDevice(): xDivs, yDivs and colors follow each other
			for (guint32 i = 0; i < (guint32)patch->numXDivs + patch->numYDivs + patch->numColors; i++)
				values[i] = ntohl(values[i]);
			patch->paddingLeft = ntohl(patch->paddingLeft);
			patch->paddingRight = ntohl(patch->paddingRight);
			patch->paddingTop = ntohl(patch->paddingTop);
			patch->paddingBottom = ntohl(patch->paddingBottom);
			jbyteArray chunk = (*env)->NewByteArray(env, length);
			if (chunk)
				(*env)->SetByteArrayRegion(env, chunk, 0, length, (const jbyte *)patch);
			g_free(patch);
			return chunk;
		}
		pos += 12 + (gsize)length;
	}
	return NULL;
}

/* AOSP NinePatchPeeker::getPadding(): the padding of the 9-patch chunk (paddingLeft/Right/Top/Bottom, already in
 * device byte order, see find_ninepatch_chunk()) goes to the Rect, -1 for every side without a chunk. The chunk is not
 * scaled here, the NinePatchDrawable scales the padding to the density it is shown at. */
static void set_padding(JNIEnv *env, jobject rect, jbyteArray chunk)
{
	int32_t values[4] = { -1, -1, -1, -1 }; // left, top, right, bottom
	jbyte raw[sizeof(struct Res_png_9patch)];

	if (chunk && (*env)->GetArrayLength(env, chunk) >= (jsize)sizeof(raw)) {
		(*env)->GetByteArrayRegion(env, chunk, 0, sizeof(raw), raw);
		const struct Res_png_9patch *patch = (const struct Res_png_9patch *)raw;
		values[0] = patch->paddingLeft;
		values[1] = patch->paddingTop;
		values[2] = patch->paddingRight;
		values[3] = patch->paddingBottom;
	}
	jclass rect_class = (*env)->GetObjectClass(env, rect);
	(*env)->SetIntField(env, rect, (*env)->GetFieldID(env, rect_class, "left", "I"), values[0]);
	(*env)->SetIntField(env, rect, (*env)->GetFieldID(env, rect_class, "top", "I"), values[1]);
	(*env)->SetIntField(env, rect, (*env)->GetFieldID(env, rect_class, "right", "I"), values[2]);
	(*env)->SetIntField(env, rect, (*env)->GetFieldID(env, rect_class, "bottom", "I"), values[3]);
}

/* AOSP BitmapFactory.cpp doDecode(): a grayscale image (SkAndroidCodec::computeOutputColorType() gives kGray_8 for an
 * ALPHA_8 request) is decoded into an ALPHA_8 bitmap, its gray values become the alpha. A sample factor picks every
 * factor-th pixel from factor / 2 on, like Skia's sampled decode (SkSampler) */
static GdkTexture *gray_to_alpha(GdkTexture *gray, int factor)
{
	int src_width = gdk_texture_get_width(gray);
	int src_height = gdk_texture_get_height(gray);
	int width = MAX(src_width / factor, 1);
	int height = MAX(src_height / factor, 1);
	GdkTextureDownloader *downloader = gdk_texture_downloader_new(gray);
	gdk_texture_downloader_set_format(downloader, GDK_MEMORY_G8);
	gsize stride;
	GBytes *src = gdk_texture_downloader_download_bytes(downloader, &stride);
	gdk_texture_downloader_free(downloader);
	if (factor > 1) {
		const guchar *data = g_bytes_get_data(src, NULL);
		guchar *pixels = g_malloc(width * height);
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				pixels[y * width + x] = data[MIN(y * factor + factor / 2, src_height - 1) * stride + MIN(x * factor + factor / 2, src_width - 1)];
		g_bytes_unref(src);
		src = g_bytes_new_take(pixels, width * height);
		stride = width;
	}
	GdkTexture *alpha = gdk_memory_texture_new(width, height, GDK_MEMORY_A8, src, stride);
	g_bytes_unref(src);
	return alpha;
}

/* gdk-pixbuf's image loader (glycin) starts a process for each image, in a Flatpak through
 * org.freedesktop.portal.Flatpak. APK Starter keeps that portal from an app, since it starts processes outside of what the
 * app may do; there the loaders run with the rights of the app, like Android's decoders. These two stand before the
 * library's functions, for all that decodes images here: gdk-pixbuf chooses a sandbox for some images only.
 * GlySandboxSelector: 3 is GLY_SANDBOX_SELECTOR_NOT_SANDBOXED. */
__attribute__((visibility("default"))) void gly_loader_set_sandbox_selector(void *loader, int selector)
{
	static void (*original)(void *, int) = NULL;
	if (!original)
		original = dlsym(RTLD_NEXT, "gly_loader_set_sandbox_selector");
	if (original)
		original(loader, getenv("APK_STARTER_RELAY") ? 3 : selector);
}

__attribute__((visibility("default"))) void *gly_loader_new(GFile *file)
{
	static void *(*original)(GFile *) = NULL;
	if (!original)
		original = dlsym(RTLD_NEXT, "gly_loader_new");
	void *loader = original ? original(file) : NULL;
	if (loader && getenv("APK_STARTER_RELAY"))
		gly_loader_set_sandbox_selector(loader, 3);
	return loader;
}

/* Most images in today's apps are WebP. Decoded in process like PNG and JPEG, and to the sampled size at once.
 * NULL for anything else, also for an animation. */
static GdkTexture *decode_webp(GBytes *bytes, int sample)
{
	gsize size;
	const uint8_t *data = g_bytes_get_data(bytes, &size);
	WebPDecoderConfig config;
	if (!data || !WebPInitDecoderConfig(&config) || WebPGetFeatures(data, size, &config.input) != VP8_STATUS_OK || config.input.has_animation)
		return NULL;
	int factor = 1;
	while (factor * 2 <= sample) // round down to the nearest power of two, as AOSP's decoder does
		factor *= 2;
	int width = MAX(config.input.width / factor, 1), height = MAX(config.input.height / factor, 1);
	if (factor > 1) {
		config.options.use_scaling = 1;
		config.options.scaled_width = width;
		config.options.scaled_height = height;
	}
	gboolean alpha = config.input.has_alpha;
	gsize stride = (gsize)width * (alpha ? 4 : 3);
	guchar *pixels = g_try_malloc(stride * height);
	if (!pixels)
		return NULL;
	config.output.colorspace = alpha ? MODE_rgbA : MODE_RGB; // rgbA: premultiplied
	config.output.is_external_memory = 1;
	config.output.u.RGBA.rgba = pixels;
	config.output.u.RGBA.stride = stride;
	config.output.u.RGBA.size = stride * height;
	VP8StatusCode status = WebPDecode(data, size, &config);
	WebPFreeDecBuffer(&config.output);
	if (status != VP8_STATUS_OK) {
		g_free(pixels);
		return NULL;
	}
	GBytes *decoded = g_bytes_new_take(pixels, stride * height);
	GdkTexture *texture = gdk_memory_texture_new(width, height, alpha ? GDK_MEMORY_R8G8B8A8_PREMULTIPLIED : GDK_MEMORY_R8G8B8, decoded, stride);
	g_bytes_unref(decoded);
	return texture;
}

/* A small version of a photo: libjpeg-turbo leaves out what an eighth, a quarter or half of the size does not need, which
 * takes a fifth of the time of unpacking it all and scaling it down. NULL for anything else, also for CMYK. */
static GdkTexture *decode_sampled_jpeg(GBytes *bytes, int factor)
{
	gsize size;
	const guchar *data = g_bytes_get_data(bytes, &size);
	if (size < 3 || data[0] != 0xFF || data[1] != 0xD8)
		return NULL;
	tjhandle handle = tjInitDecompress();
	if (!handle)
		return NULL;
	GdkTexture *texture = NULL;
	guchar *pixels = NULL;
	int width, height, subsampling, colorspace;
	int step = MIN(factor, 8);
	tjscalingfactor scale = {1, step};
	if (tjDecompressHeader3(handle, data, size, &width, &height, &subsampling, &colorspace) != 0 || colorspace == TJCS_CMYK || colorspace == TJCS_YCCK)
		goto out;
	width = TJSCALED(width, scale);
	height = TJSCALED(height, scale);
	gsize stride = (gsize)width * 3;
	pixels = g_try_malloc(stride * height);
	/* a cut-off file is a warning: what there is of it shows, as on Android */
	if (!pixels || (tjDecompress2(handle, data, size, pixels, width, stride, height, TJPF_RGB, 0) != 0 && tjGetErrorCode(handle) != TJERR_WARNING))
		goto out;
	GBytes *decoded = g_bytes_new_take(g_steal_pointer(&pixels), stride * height);
	if (factor > step) {
		GdkPixbuf *pixbuf = gdk_pixbuf_new_from_bytes(decoded, GDK_COLORSPACE_RGB, FALSE, 8, width, height, stride);
		GdkPixbuf *scaled = gdk_pixbuf_scale_simple(pixbuf, MAX(width * step / factor, 1), MAX(height * step / factor, 1), GDK_INTERP_BILINEAR);
		if (scaled) {
			texture = gdk_texture_new_for_pixbuf(scaled);
			g_object_unref(scaled);
		}
		g_object_unref(pixbuf);
	} else {
		texture = gdk_memory_texture_new(width, height, GDK_MEMORY_R8G8B8, decoded, stride);
	}
	g_bytes_unref(decoded);
out:
	g_free(pixels);
	tjDestroy(handle);
	return texture;
}

/* Options.outMimeType */
static const char *image_type(GBytes *bytes)
{
	gsize size;
	const char *data = g_bytes_get_data(bytes, &size);
	if (size < 12)
		return NULL;
	if (!memcmp(data, "\x89PNG", 4))
		return "image/png";
	if (!memcmp(data, "\xFF\xD8", 2))
		return "image/jpeg";
	if (!memcmp(data, "RIFF", 4) && !memcmp(data + 8, "WEBP", 4))
		return "image/webp";
	if (!memcmp(data, "GIF8", 4))
		return "image/gif";
	if (!memcmp(data, "BM", 2))
		return "image/bmp";
	if (!memcmp(data, "\0\0\1\0", 4))
		return "image/x-ico";
	if (!memcmp(data + 4, "ftypavif", 8) || !memcmp(data + 4, "ftypavis", 8))
		return "image/avif";
	if (!memcmp(data + 4, "ftyp", 4))
		return "image/heif";
	return NULL;
}

JNIEXPORT jlong JNICALL Java_android_graphics_BitmapFactory_nativeDecodeStream(JNIEnv *env, jclass, jobject is, jbyteArray storage, jobject outPadding, jobject opts, jobjectArray outNinePatchChunk)
{
	GInputStream *stream = java_input_stream_new(env, is, storage);
	GOutputStream *memory = g_memory_output_stream_new_resizable();
	gssize spliced = g_output_stream_splice(memory, stream, G_OUTPUT_STREAM_SPLICE_CLOSE_SOURCE | G_OUTPUT_STREAM_SPLICE_CLOSE_TARGET, NULL, NULL);
	g_object_unref(stream);
	if (spliced < 0) { // the stream failed (AOSP: the decoder fails, decodeStream returns null)
		g_object_unref(memory);
		return 0;
	}
	GBytes *bytes = g_memory_output_stream_steal_as_bytes(G_MEMORY_OUTPUT_STREAM(memory));
	g_object_unref(memory);

	jbyteArray chunk = NULL;
	if (outNinePatchChunk || outPadding) {
		chunk = find_ninepatch_chunk(env, bytes);
		if (chunk && outNinePatchChunk)
			(*env)->SetObjectArrayElement(env, outNinePatchChunk, 0, chunk);
	}

	/* honour Options.inSampleSize like AOSP: subsample the image by a power of two so an image
	 * loader (Coil/Glide) gets the smaller bitmap it asked for and does not keep the full-size one.
	 * inJustDecodeBounds only wants the full dimensions, so it is left unscaled. */
	int sample = 1;
	jboolean bounds_only = JNI_FALSE;
	jboolean want_alpha = JNI_FALSE;
	if (opts) {
		jclass opts_class = (*env)->GetObjectClass(env, opts);
		bounds_only = (*env)->GetBooleanField(env, opts, (*env)->GetFieldID(env, opts_class, "inJustDecodeBounds", "Z"));
		if (!bounds_only)
			sample = (*env)->GetIntField(env, opts, (*env)->GetFieldID(env, opts_class, "inSampleSize", "I"));
		jclass config_class = (*env)->FindClass(env, "android/graphics/Bitmap$Config");
		jobject alpha_8 = (*env)->GetStaticObjectField(env, config_class, (*env)->GetStaticFieldID(env, config_class, "ALPHA_8", "Landroid/graphics/Bitmap$Config;"));
		jobject config = (*env)->GetObjectField(env, opts, (*env)->GetFieldID(env, opts_class, "inPreferredConfig", "Landroid/graphics/Bitmap$Config;"));
		want_alpha = (*env)->IsSameObject(env, config, alpha_8);
		const char *type = image_type(bytes);
		(*env)->SetObjectField(env, opts, (*env)->GetFieldID(env, opts_class, "outMimeType", "Ljava/lang/String;"), type ? _JSTRING(type) : NULL);
	}

	if (outPadding && !bounds_only) // like AOSP, a decode of the bounds leaves the padding alone
		set_padding(env, outPadding, chunk);

	GdkTexture *webp = decode_webp(bytes, sample);
	if (webp) {
		g_bytes_unref(bytes);
		return _INTPTR(atl_texture_for_renderer(webp));
	}

	int factor = 1;
	while (factor * 2 <= sample) // round down to the nearest power of two, as AOSP's decoder does
		factor *= 2;
	if (factor > 1 && !want_alpha) {
		GdkTexture *jpeg = decode_sampled_jpeg(bytes, factor);
		if (jpeg) {
			g_bytes_unref(bytes);
			return _INTPTR(atl_texture_for_renderer(jpeg));
		}
	}

	/* GTK decodes PNG, JPEG and TIFF itself, in process. gdk-pixbuf may hand every image to a sandboxed
	 * loader process (glycin), which costs about a millisecond even for a small icon, and apps decode
	 * many of those while they inflate a layout. */
	GdkPixbuf *pixbuf = NULL;
	GdkTexture *whole = gdk_texture_new_from_bytes(bytes, NULL);
	if (whole && want_alpha && gdk_texture_get_format(whole) == GDK_MEMORY_G8) {
		GdkTexture *alpha = gray_to_alpha(whole, factor);
		g_object_unref(whole);
		g_bytes_unref(bytes);
		return _INTPTR(alpha);
	}
	if (whole && factor == 1) {
		g_bytes_unref(bytes);
		return _INTPTR(atl_texture_for_renderer(whole));
	}
	if (whole) {
		G_GNUC_BEGIN_IGNORE_DEPRECATIONS
		pixbuf = gdk_pixbuf_get_from_texture(whole);
		G_GNUC_END_IGNORE_DEPRECATIONS
		g_object_unref(whole);
	}

	if (!pixbuf) {
		GInputStream *memory_stream = g_memory_input_stream_new_from_bytes(bytes);
		GError *error = NULL;
		pixbuf = gdk_pixbuf_new_from_stream(memory_stream, NULL, &error);
		g_object_unref(memory_stream);

		/* like AOSP's decoder (nullObjectReturn() in BitmapFactory.cpp): data that cannot be decoded
		 * logs a line and gives no bitmap, so decodeStream() returns null */
		if (!pixbuf) {
			fprintf(stderr, "--- BitmapFactory: failed to decode image: %s\n", error ? error->message : "unknown error");
			g_clear_error(&error);
			g_bytes_unref(bytes);
			return 0;
		}
	}
	g_bytes_unref(bytes);

	if (factor > 1) {
		int width = gdk_pixbuf_get_width(pixbuf) / factor;
		int height = gdk_pixbuf_get_height(pixbuf) / factor;
		GdkPixbuf *scaled = gdk_pixbuf_scale_simple(pixbuf, width < 1 ? 1 : width, height < 1 ? 1 : height, GDK_INTERP_BILINEAR);
		if (scaled) {
			g_object_unref(pixbuf);
			pixbuf = scaled;
		}
	}

	GdkTexture *texture = gdk_texture_new_for_pixbuf(pixbuf);
	g_object_unref(pixbuf);
	return _INTPTR(atl_texture_for_renderer(texture));
}

JNIEXPORT jboolean JNICALL Java_android_graphics_BitmapFactory_nativeIsAlpha8(JNIEnv *env, jclass, jlong texture_ptr)
{
	return gdk_texture_get_format(GDK_TEXTURE(_PTR(texture_ptr))) == GDK_MEMORY_A8;
}
