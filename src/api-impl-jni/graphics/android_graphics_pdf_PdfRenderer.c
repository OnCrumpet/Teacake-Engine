#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cairo.h>
#include <glib.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_graphics_pdf_PdfRenderer.h"

/* PdfRenderer with pdfium, the library that AOSP uses too (libpdfium.so of the bblanchon/pypdfium2 builds, plain C
 * API). It is loaded when the first document is opened. pdfium may only be used by one thread at a time: PdfRenderer
 * calls everything here with its static lock held. The declarations are those of pdfium's public headers fpdfview.h,
 * fpdf_ext.h and fpdf_formfill.h, which are a stable interface. */

typedef struct {
	unsigned long length;
	int (*get_block)(void *param, unsigned long position, unsigned char *buffer, unsigned long size);
	void *param;
} FPDF_FILEACCESS;

typedef struct {
	float a, b, c, d, e, f;
} FS_MATRIX;

typedef struct {
	float left, top, right, bottom;
} FS_RECTF;

/* what a form asks of its viewer; version 1 without a single callback, since nobody types into these forms */
typedef struct {
	int version;
	void *callbacks[32];
} FPDF_FORMFILLINFO;

#define FPDF_ERR_PASSWORD 4
#define FPDF_ERR_SECURITY 5

#define FPDF_ANNOT 0x01
#define FPDF_PRINTING 0x800

#define FPDFBITMAP_BGRA 4

static struct {
	void (*FPDF_InitLibrary)(void);
	void *(*FPDF_LoadCustomDocument)(FPDF_FILEACCESS *access, const char *password);
	void (*FPDF_CloseDocument)(void *document);
	unsigned long (*FPDF_GetLastError)(void);
	int (*FPDF_GetPageCount)(void *document);
	int (*FPDF_GetFormType)(void *document);
	int (*FPDF_VIEWERREF_GetPrintScaling)(void *document);
	void *(*FPDF_LoadPage)(void *document, int index);
	void (*FPDF_ClosePage)(void *page);
	double (*FPDF_GetPageWidth)(void *page);
	double (*FPDF_GetPageHeight)(void *page);
	void *(*FPDFBitmap_CreateEx)(int width, int height, int format, void *data, int stride);
	void (*FPDFBitmap_Destroy)(void *bitmap);
	void (*FPDF_RenderPageBitmapWithMatrix)(void *bitmap, void *page, const FS_MATRIX *matrix, const FS_RECTF *clip, int flags);
	void *(*FPDFDOC_InitFormFillEnvironment)(void *document, FPDF_FORMFILLINFO *info);
	void (*FPDFDOC_ExitFormFillEnvironment)(void *form);
	void (*FPDF_SetFormFieldHighlightAlpha)(void *form, unsigned char alpha);
	void (*FORM_OnBeforeClosePage)(void *page, void *form);
	void (*FPDF_FFLDraw)(void *form, void *bitmap, void *page, int start_x, int start_y, int size_x, int size_y, int rotate, int flags);
} pdfium;

struct document {
	void *pdf;
	FPDF_FILEACCESS access; // pdfium reads the file through it as long as the document is open
	int fd;
	void *form; // draws the fields of a form, NULL if the document has none
	FPDF_FORMFILLINFO form_info;
};

static bool load_pdfium(void)
{
	static enum { UNKNOWN, LOADED, MISSING } state = UNKNOWN;
	if (state != UNKNOWN)
		return state == LOADED;
	state = MISSING;
	void *lib = dlopen("libpdfium.so", RTLD_NOW | RTLD_LOCAL);
	if (!lib) {
		fprintf(stderr, "PdfRenderer: no PDF library: %s\n", dlerror());
		return false;
	}
#define LOAD(name) \
	if (!(pdfium.name = dlsym(lib, #name))) { \
		fprintf(stderr, "PdfRenderer: the PDF library has no %s\n", #name); \
		dlclose(lib); \
		return false; \
	}
	LOAD(FPDF_InitLibrary)
	LOAD(FPDF_LoadCustomDocument)
	LOAD(FPDF_CloseDocument)
	LOAD(FPDF_GetLastError)
	LOAD(FPDF_GetPageCount)
	LOAD(FPDF_GetFormType)
	LOAD(FPDF_VIEWERREF_GetPrintScaling)
	LOAD(FPDF_LoadPage)
	LOAD(FPDF_ClosePage)
	LOAD(FPDF_GetPageWidth)
	LOAD(FPDF_GetPageHeight)
	LOAD(FPDFBitmap_CreateEx)
	LOAD(FPDFBitmap_Destroy)
	LOAD(FPDF_RenderPageBitmapWithMatrix)
	LOAD(FPDFDOC_InitFormFillEnvironment)
	LOAD(FPDFDOC_ExitFormFillEnvironment)
	LOAD(FPDF_SetFormFieldHighlightAlpha)
	LOAD(FORM_OnBeforeClosePage)
	LOAD(FPDF_FFLDraw)
#undef LOAD
	pdfium.FPDF_InitLibrary();
	state = LOADED;
	return true;
}

static int get_block(void *param, unsigned long position, unsigned char *buffer, unsigned long size)
{
	struct document *document = param;
	while (size > 0) {
		ssize_t count = pread(document->fd, buffer, size, position);
		if (count < 0 && errno == EINTR)
			continue;
		if (count <= 0)
			return 0;
		position += count;
		buffer += count;
		size -= count;
	}
	return 1;
}

/* 0 with a Java exception if the document cannot be opened (AOSP: SecurityException for a missing or wrong password) */
JNIEXPORT jlong JNICALL Java_android_graphics_pdf_PdfRenderer_nativeCreate(JNIEnv *env, jclass class, jint fd, jstring password_jstr)
{
	if (!load_pdfium()) {
		(*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), "cannot create document: no PDF library");
		return 0;
	}
	struct stat st;
	int own_fd = fcntl(fd, F_DUPFD_CLOEXEC, 0); // the app may close its own at any time
	if (own_fd < 0 || fstat(own_fd, &st) < 0) {
		if (own_fd >= 0)
			close(own_fd);
		(*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), "cannot create document: file not readable");
		return 0;
	}
	struct document *document = g_new0(struct document, 1);
	document->fd = own_fd;
	document->access.length = st.st_size;
	document->access.get_block = get_block;
	document->access.param = document;
	const char *password = password_jstr ? (*env)->GetStringUTFChars(env, password_jstr, NULL) : NULL;
	document->pdf = pdfium.FPDF_LoadCustomDocument(&document->access, password);
	unsigned long error = document->pdf ? 0 : pdfium.FPDF_GetLastError();
	if (password)
		(*env)->ReleaseStringUTFChars(env, password_jstr, password);
	if (document->pdf) {
		if (pdfium.FPDF_GetFormType(document->pdf) != 0) {
			document->form_info.version = 1;
			document->form = pdfium.FPDFDOC_InitFormFillEnvironment(document->pdf, &document->form_info);
			if (document->form)
				pdfium.FPDF_SetFormFieldHighlightAlpha(document->form, 0);
		}
		return _INTPTR(document);
	}
	close(own_fd);
	g_free(document);
	if (error == FPDF_ERR_PASSWORD || error == FPDF_ERR_SECURITY)
		(*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/SecurityException"),
		                 error == FPDF_ERR_PASSWORD ? "password required or incorrect password" : "unsupported security scheme");
	else
		(*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), "file not in PDF format or corrupted");
	return 0;
}

JNIEXPORT void JNICALL Java_android_graphics_pdf_PdfRenderer_nativeClose(JNIEnv *env, jclass class, jlong document_ptr)
{
	struct document *document = _PTR(document_ptr);
	if (document->form)
		pdfium.FPDFDOC_ExitFormFillEnvironment(document->form);
	pdfium.FPDF_CloseDocument(document->pdf);
	close(document->fd);
	g_free(document);
}

JNIEXPORT jint JNICALL Java_android_graphics_pdf_PdfRenderer_nativeGetPageCount(JNIEnv *env, jclass class, jlong document_ptr)
{
	return pdfium.FPDF_GetPageCount(((struct document *)_PTR(document_ptr))->pdf);
}

JNIEXPORT jint JNICALL Java_android_graphics_pdf_PdfRenderer_nativeGetFormType(JNIEnv *env, jclass class, jlong document_ptr)
{
	return pdfium.FPDF_GetFormType(((struct document *)_PTR(document_ptr))->pdf);
}

JNIEXPORT jboolean JNICALL Java_android_graphics_pdf_PdfRenderer_nativeScaleForPrinting(JNIEnv *env, jclass class, jlong document_ptr)
{
	return pdfium.FPDF_VIEWERREF_GetPrintScaling(((struct document *)_PTR(document_ptr))->pdf) ? JNI_TRUE : JNI_FALSE;
}

/* the page, or 0 if it is broken; size receives its width and height in points */
JNIEXPORT jlong JNICALL Java_android_graphics_pdf_PdfRenderer_nativeOpenPage(JNIEnv *env, jclass class, jlong document_ptr, jint index, jintArray size_arr)
{
	void *page = pdfium.FPDF_LoadPage(((struct document *)_PTR(document_ptr))->pdf, index);
	if (!page)
		return 0;
	jint size[2] = {pdfium.FPDF_GetPageWidth(page), pdfium.FPDF_GetPageHeight(page)};
	(*env)->SetIntArrayRegion(env, size_arr, 0, 2, size);
	return _INTPTR(page);
}

JNIEXPORT void JNICALL Java_android_graphics_pdf_PdfRenderer_nativeClosePage(JNIEnv *env, jclass class, jlong document_ptr, jlong page_ptr)
{
	struct document *document = _PTR(document_ptr);
	if (document->form)
		pdfium.FORM_OnBeforeClosePage(_PTR(page_ptr), document->form);
	pdfium.FPDF_ClosePage(_PTR(page_ptr));
}

static uint32_t unpremultiply(uint32_t pixel)
{
	uint32_t alpha = pixel >> 24;
	if (alpha == 0 || alpha == 255)
		return pixel;
	uint32_t result = alpha << 24;
	for (int shift = 0; shift < 24; shift += 8) {
		uint32_t value = (((pixel >> shift) & 0xff) * 255 + alpha / 2) / alpha;
		result |= MIN(value, 255) << shift;
	}
	return result;
}

static uint32_t premultiply(uint32_t pixel)
{
	uint32_t alpha = pixel >> 24;
	if (alpha == 255)
		return pixel;
	uint32_t result = alpha << 24;
	for (int shift = 0; shift < 24; shift += 8)
		result |= ((((pixel >> shift) & 0xff) * alpha + 127) / 255) << shift;
	return result;
}

/* Draws straight into the bitmap's cairo surface, which has pdfium's own byte order (BGRA). pdfium's colors are not
 * multiplied by their alpha and cairo's are; the two only differ where the bitmap is not opaque, and most apps fill
 * it with white first. */
JNIEXPORT void JNICALL Java_android_graphics_pdf_PdfRenderer_nativeRenderPage(JNIEnv *env, jclass class, jlong document_ptr, jlong page_ptr, jlong surface_ptr,
                                                                               jint left, jint top, jint right, jint bottom, jfloatArray matrix_arr, jboolean print)
{
	struct document *document = _PTR(document_ptr);
	void *page = _PTR(page_ptr);
	cairo_surface_t *surface = _PTR(surface_ptr);
	int width = cairo_image_surface_get_width(surface), height = cairo_image_surface_get_height(surface);
	int stride = cairo_image_surface_get_stride(surface);
	left = CLAMP(left, 0, width);
	right = CLAMP(right, 0, width);
	top = CLAMP(top, 0, height);
	bottom = CLAMP(bottom, 0, height);
	if (left >= right || top >= bottom)
		return;
	cairo_surface_flush(surface);
	unsigned char *data = cairo_image_surface_get_data(surface);

	bool opaque = true;
	for (int y = top; y < bottom && opaque; y++) {
		const uint32_t *row = (const uint32_t *)(data + (size_t)y * stride);
		uint32_t all = 0xff000000;
		for (int x = left; x < right; x++)
			all &= row[x];
		opaque = all >> 24 == 255;
	}
	if (!opaque) {
		for (int y = top; y < bottom; y++) {
			uint32_t *row = (uint32_t *)(data + (size_t)y * stride);
			for (int x = left; x < right; x++)
				row[x] = unpremultiply(row[x]);
		}
	}

	jfloat values[9]; // android.graphics.Matrix.getValues()
	(*env)->GetFloatArrayRegion(env, matrix_arr, 0, 9, values);
	FS_MATRIX matrix = {values[0], values[3], values[1], values[4], values[2], values[5]};
	FS_RECTF clip = {left, top, right, bottom};
	int flags = FPDF_ANNOT | (print ? FPDF_PRINTING : 0);
	void *bitmap = pdfium.FPDFBitmap_CreateEx(width, height, FPDFBITMAP_BGRA, data, stride);
	if (bitmap) {
		pdfium.FPDF_RenderPageBitmapWithMatrix(bitmap, page, &matrix, &clip, flags);
		pdfium.FPDFBitmap_Destroy(bitmap);
	}
	/* form fields are drawn by a call of their own, which knows no matrix: only upright pages have them. It knows no
	 * clip either, so it gets just that part of the bitmap. */
	if (document->form && matrix.b == 0 && matrix.c == 0 && matrix.a > 0 && matrix.d > 0) {
		bitmap = pdfium.FPDFBitmap_CreateEx(right - left, bottom - top, FPDFBITMAP_BGRA, data + (size_t)top * stride + (size_t)left * 4, stride);
		if (bitmap) {
			pdfium.FPDF_FFLDraw(document->form, bitmap, page, lroundf(matrix.e) - left, lroundf(matrix.f) - top,
			                    lround(pdfium.FPDF_GetPageWidth(page) * matrix.a), lround(pdfium.FPDF_GetPageHeight(page) * matrix.d), 0, flags);
			pdfium.FPDFBitmap_Destroy(bitmap);
		}
	}

	if (!opaque) {
		for (int y = top; y < bottom; y++) {
			uint32_t *row = (uint32_t *)(data + (size_t)y * stride);
			for (int x = left; x < right; x++)
				row[x] = premultiply(row[x]);
		}
	}
	cairo_surface_mark_dirty_rectangle(surface, left, top, right - left, bottom - top);
}
