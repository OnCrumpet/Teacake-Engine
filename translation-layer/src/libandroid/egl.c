#define _GNU_SOURCE // memfd_create()

#include <gdk/wayland/gdkwayland.h>
#include <gdk/x11/gdkx.h>
#include <gtk/gtk.h>

#include <wayland-egl.h>

#include <EGL/egl.h>
#include <EGL/eglext.h>

#include <GL/gl.h>
#include <GLES2/gl2.h>

#include <drm/drm_fourcc.h>
#include <dlfcn.h>
#include <errno.h>
#include <poll.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <unistd.h>

// FIXME: put the header in a common place
#include "../api-impl-jni/defines.h"
#include "../api-impl-jni/widgets/android_view_SurfaceView.h"

#include "../api-impl-jni/util.h"
#include "choreographer.h"
#include "frame_stream.h"
#include "hardware_buffer.h"
#include "native_window.h"
#include "ndk_jni.h"

void AHardwareBuffer_acquire(struct AHardwareBuffer *buffer);
void AHardwareBuffer_release(struct AHardwareBuffer *buffer);
int AHardwareBuffer_lock(struct AHardwareBuffer *buffer, uint64_t usage, int32_t fence, const ARect *rect, void **outVirtualAddress);
int AHardwareBuffer_unlock(struct AHardwareBuffer *buffer, int32_t *fence);
int AHardwareBuffer_allocate(const AHardwareBuffer_Desc *desc, struct AHardwareBuffer **out);

/* The tables below are used by every app thread with a GL context (EGL: any thread), so they go under one lock. */
static GMutex tables_lock;

static gpointer table_lookup(GHashTable **table, gconstpointer key)
{
	g_mutex_lock(&tables_lock);
	gpointer value = *table ? g_hash_table_lookup(*table, key) : NULL;
	g_mutex_unlock(&tables_lock);
	return value;
}

static void table_insert(GHashTable **table, gpointer key, gpointer value)
{
	g_mutex_lock(&tables_lock);
	if (!*table)
		*table = g_hash_table_new(NULL, NULL);
	g_hash_table_insert(*table, key, value);
	g_mutex_unlock(&tables_lock);
}

static void table_remove(GHashTable **table, gconstpointer key)
{
	g_mutex_lock(&tables_lock);
	if (*table)
		g_hash_table_remove(*table, key);
	g_mutex_unlock(&tables_lock);
}

static GHashTable *egl_surface_hashtable;

/* the ANativeWindow of an EGL window surface ATL made, or NULL (also before the first one: no table yet) */
static struct ANativeWindow *surface_native_window(EGLSurface surface)
{
	return table_lookup(&egl_surface_hashtable, surface);
}

// temporary for debugging
static void PrintConfigAttributes(EGLDisplay display, EGLConfig config)
{
	EGLint value;
	printf("-------------------------------------------------------------------------------\n");
	eglGetConfigAttrib(display, config, EGL_CONFIG_ID, &value);
	printf("EGL_CONFIG_ID %d\n", value);

	eglGetConfigAttrib(display, config, EGL_BUFFER_SIZE, &value);
	printf("EGL_BUFFER_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_RED_SIZE, &value);
	printf("EGL_RED_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_GREEN_SIZE, &value);
	printf("EGL_GREEN_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_BLUE_SIZE, &value);
	printf("EGL_BLUE_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_ALPHA_SIZE, &value);
	printf("EGL_ALPHA_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_DEPTH_SIZE, &value);
	printf("EGL_DEPTH_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_STENCIL_SIZE, &value);
	printf("EGL_STENCIL_SIZE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_SAMPLE_BUFFERS, &value);
	printf("EGL_SAMPLE_BUFFERS %d\n", value);
	eglGetConfigAttrib(display, config, EGL_SAMPLES, &value);
	printf("EGL_SAMPLES %d\n", value);

	eglGetConfigAttrib(display, config, EGL_CONFIG_CAVEAT, &value);
	switch (value) {
		case EGL_NONE:
			printf("EGL_CONFIG_CAVEAT EGL_NONE\n");
			break;
		case EGL_SLOW_CONFIG:
			printf("EGL_CONFIG_CAVEAT EGL_SLOW_CONFIG\n");
			break;
	}

	eglGetConfigAttrib(display, config, EGL_MAX_PBUFFER_WIDTH, &value);
	printf("EGL_MAX_PBUFFER_WIDTH %d\n", value);
	eglGetConfigAttrib(display, config, EGL_MAX_PBUFFER_HEIGHT, &value);
	printf("EGL_MAX_PBUFFER_HEIGHT %d\n", value);
	eglGetConfigAttrib(display, config, EGL_MAX_PBUFFER_PIXELS, &value);
	printf("EGL_MAX_PBUFFER_PIXELS %d\n", value);
	eglGetConfigAttrib(display, config, EGL_NATIVE_RENDERABLE, &value);
	printf("EGL_NATIVE_RENDERABLE %s \n", (value ? "true" : "false"));
	eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &value);
	printf("EGL_NATIVE_VISUAL_ID %d\n", value);
	eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_TYPE, &value);
	printf("EGL_NATIVE_VISUAL_TYPE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_RENDERABLE_TYPE, &value);
	printf("EGL_RENDERABLE_TYPE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_SURFACE_TYPE, &value);
	printf("EGL_SURFACE_TYPE %d\n", value);
	eglGetConfigAttrib(display, config, EGL_TRANSPARENT_TYPE, &value);
	printf("EGL_TRANSPARENT_TYPE %d\n", value);
	printf("-------------------------------------------------------------------------------\n");
}

static bool set_presentation_time(EGLSurface surface, int64_t time);

/* EGL_ANDROID_presentation_time (eglPresentationTimeANDROIDImpl() -> native_window_set_buffers_timestamp()): the
 * timestamp of the next buffer queued by eglSwapBuffers(); only a consumer of the buffers (an ImageReader, an
 * encoder's input surface) sees it, a window on screen shows its frames when they come */
EGLBoolean bionic_eglPresentationTimeANDROID(EGLDisplay dpy, EGLSurface surface, EGLnsecsANDROID time)
{
	set_presentation_time(surface, time);
	return EGL_TRUE;
}

EGLBoolean bionic_eglSwapBuffers(EGLDisplay display, EGLSurface surface);
EGLSurface bionic_eglGetCurrentSurface(EGLint readdraw);
EGLImage bionic_eglCreateImage(EGLDisplay dpy, EGLContext ctx, EGLenum target, EGLClientBuffer buffer, const EGLAttrib *attrib_list);
EGLImage bionic_eglCreateImageKHR(EGLDisplay dpy, EGLContext ctx, EGLenum target, EGLClientBuffer buffer, const EGLint *attrib_list);
EGLBoolean bionic_eglDestroyImageKHR(EGLDisplay dpy, EGLImage image);
EGLSync bionic_eglCreateSync(EGLDisplay dpy, EGLenum type, const EGLAttrib *attrib_list);
EGLSync bionic_eglCreateSyncKHR(EGLDisplay dpy, EGLenum type, const EGLint *attrib_list);
EGLint bionic_eglDupNativeFenceFDANDROID(EGLDisplay dpy, EGLSync sync);

/* EGL_ANDROID_get_native_client_buffer (eglGetNativeClientBufferANDROIDImpl()): the EGLClientBuffer of an
 * AHardwareBuffer, for eglCreateImageKHR(EGL_NATIVE_BUFFER_ANDROID); AOSP gives NULL for a NULL buffer (with
 * EGL_BAD_PARAMETER, which the host's eglGetError() does not know about). */
EGLClientBuffer bionic_eglGetNativeClientBufferANDROID(const struct AHardwareBuffer *buffer)
{
	struct AHardwareBuffer *ahb = ahb_from_pointer(buffer);
	/* AOSP: the buffer's ANativeWindowBuffer (AHardwareBuffer_to_ANativeWindowBuffer()) */
	return ahb ? (EGLClientBuffer)&ahb->anwb : NULL;
}

/* EGL_KHR_partial_update: the damage region is a hint; a window surface of an ANativeWindow is ATL's own back
 * buffer, which the host EGL does not know, so it is only accepted there */
static EGLBoolean bionic_eglSetDamageRegionKHR(EGLDisplay display, EGLSurface surface, EGLint *rects, EGLint n_rects)
{
	if (surface_native_window(surface))
		return EGL_TRUE;
	EGLBoolean (*host)(EGLDisplay, EGLSurface, EGLint *, EGLint) = (void *)eglGetProcAddress("eglSetDamageRegionKHR");
	return host ? host(display, surface, rects, n_rects) : EGL_FALSE;
}

/* EGL_KHR/EXT_swap_buffers_with_damage: swaps the whole buffer, as eglSwapBuffers() (the damage is a hint) */
static EGLBoolean bionic_eglSwapBuffersWithDamage(EGLDisplay display, EGLSurface surface, const EGLint *rects, EGLint n_rects)
{
	return bionic_eglSwapBuffers(display, surface);
}

/* GL_KHR_debug entry points that OpenGL ES drivers export under their KHR names; Mesa exports only the core
 * names, so they are taken from the driver by name */
typedef void (*GLDEBUGPROCKHR_)(GLenum source, GLenum type, GLuint id, GLenum severity, GLsizei length, const GLchar *message, const void *userParam);

void bionic_glDebugMessageCallbackKHR(GLDEBUGPROCKHR_ callback, const void *userParam)
{
	void (*func)(GLDEBUGPROCKHR_, const void *) = (void *)eglGetProcAddress("glDebugMessageCallbackKHR");
	if (!func)
		func = (void *)eglGetProcAddress("glDebugMessageCallback");
	if (func)
		func(callback, userParam);
}

void bionic_glGetPointervKHR(GLenum pname, void **params)
{
	void (*func)(GLenum, void **) = (void *)eglGetProcAddress("glGetPointervKHR");
	if (!func)
		func = (void *)eglGetProcAddress("glGetPointerv");
	if (func)
		func(pname, params);
}

/* AOSP frameworks/native/opengl/libs/EGL/egl_platform_entries.cpp: what an app gets to see of the driver's extensions
 * (gExtensionString, without those that are always there). The others can do harm: ANGLE (Chromium) looks for the
 * functions of EGL_ANDROID_blob_cache and EGL_MESA_query_driver and ends where the translation of ARM code does not
 * know them. */
static const char *const app_extensions[] = {
	"EGL_ANDROID_native_fence_sync",
	"EGL_EXT_buffer_age", "EGL_EXT_create_context_robustness", "EGL_EXT_image_gl_colorspace",
	"EGL_EXT_pixel_format_float", "EGL_EXT_protected_content", "EGL_EXT_yuv_surface", "EGL_IMG_context_priority",
	"EGL_KHR_config_attribs", "EGL_KHR_create_context", "EGL_KHR_create_context_no_error", "EGL_KHR_fence_sync",
	"EGL_KHR_gl_colorspace", "EGL_KHR_gl_renderbuffer_image", "EGL_KHR_gl_texture_2D_image",
	"EGL_KHR_gl_texture_3D_image", "EGL_KHR_gl_texture_cubemap_image", "EGL_KHR_image", "EGL_KHR_image_base",
	"EGL_KHR_image_pixmap", "EGL_KHR_lock_surface", "EGL_KHR_mutable_render_buffer", "EGL_KHR_no_config_context",
	"EGL_KHR_partial_update", "EGL_KHR_reusable_sync", "EGL_KHR_stream", "EGL_KHR_stream_consumer_gltexture",
	"EGL_KHR_stream_cross_process_fd", "EGL_KHR_stream_fifo", "EGL_KHR_stream_producer_eglsurface",
	"EGL_KHR_surfaceless_context", "EGL_KHR_wait_sync", "EGL_NV_context_priority_realtime", "EGL_NV_system_time",
	NULL
};

const char *bionic_eglQueryString(EGLDisplay display, EGLint name)
{
	const char *all = eglQueryString(display, name);
	if (!all || name != EGL_EXTENSIONS || display == EGL_NO_DISPLAY)
		return all;
	/* made by the functions of this file, on every display (the first is mandatory on Android) */
	g_autoptr(GString) shown = g_string_new("EGL_ANDROID_image_native_buffer EGL_ANDROID_get_native_client_buffer "
	                                        "EGL_ANDROID_presentation_time EGL_ANDROID_recordable "
	                                        "EGL_KHR_get_all_proc_addresses EGL_KHR_swap_buffers_with_damage ");
	g_auto(GStrv) names = g_strsplit(all, " ", -1);
	for (char **n = names; *n; n++) {
		if (**n && g_strv_contains(app_extensions, *n))
			g_string_append_printf(shown, "%s ", *n);
	}
	return g_intern_string(shown->str); // the app keeps the address
}

static void *framebuffer_function(const char *name);

/* the version of an EGL function that this library has for apps, NULL without one */
static void *egl_function(const char *name)
{
	static void *self;
	if (g_once_init_enter_pointer(&self)) {
		Dl_info info;
		g_once_init_leave_pointer(&self, dladdr(egl_function, &info) ? dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD) : RTLD_DEFAULT);
	}
	char symbol[80];
	return g_snprintf(symbol, sizeof(symbol), "bionic_%s", name) < sizeof(symbol) ? dlsym(self, symbol) : NULL;
}

void (*bionic_eglGetProcAddress(char const *procname))(void)
{
	if (__unlikely__(!strcmp(procname, "eglPresentationTimeANDROID")))
		return (void (*)(void))bionic_eglPresentationTimeANDROID;
	if (!strcmp(procname, "eglGetNativeClientBufferANDROID"))
		return (void (*)(void))bionic_eglGetNativeClientBufferANDROID;
	if (!strcmp(procname, "eglCreateImageKHR"))
		return (void (*)(void))bionic_eglCreateImageKHR;
	if (!strcmp(procname, "eglCreateImage"))
		return (void (*)(void))bionic_eglCreateImage;
	if (!strcmp(procname, "eglDestroyImageKHR") || !strcmp(procname, "eglDestroyImage"))
		return (void (*)(void))bionic_eglDestroyImageKHR;
	if (!strcmp(procname, "eglCreateSyncKHR"))
		return (void (*)(void))bionic_eglCreateSyncKHR;
	if (!strcmp(procname, "eglCreateSync"))
		return (void (*)(void))bionic_eglCreateSync;
	if (!strcmp(procname, "eglDupNativeFenceFDANDROID"))
		return (void (*)(void))bionic_eglDupNativeFenceFDANDROID;
	if (!getenv("ATL_DIRECT_EGL")) {
		if (!strcmp(procname, "eglSetDamageRegionKHR"))
			return (void (*)(void))bionic_eglSetDamageRegionKHR;
		if (!strcmp(procname, "eglSwapBuffersWithDamageKHR") || !strcmp(procname, "eglSwapBuffersWithDamageEXT"))
			return (void (*)(void))bionic_eglSwapBuffersWithDamage;
		/* EGL_KHR_get_all_proc_addresses: the same functions as the exported ones, which know the back buffer of
		 * an ANativeWindow surface as framebuffer 0 (Flutter's Impeller loads all GL functions this way) */
		void *function = framebuffer_function(procname);
		/* and the functions of EGL itself (ANGLE loads them this way too), and those of gles1_draw_texture.c */
		if (!function && (!strncmp(procname, "egl", 3) || (!strncmp(procname, "glDrawTex", 9) && eglGetProcAddress(procname))))
			function = egl_function(procname);
		if (function)
			return (void (*)(void))function;
	}

	return eglGetProcAddress(procname);
}

EGLDisplay bionic_eglGetDisplay(EGLNativeDisplayType native_display)
{
	/*
	 * On android, at least SDL passes 0 (EGL_DISPLAY_DEFAULT) to eglGetDisplay and uses the resulting display.
	 * We obviously want to make the app use the correct display, which may happen to be a different one
	 * than the "default" display (especially on Wayland)
	 */
	/* any thread: GTK's display as taken on the main thread (atl_display_info) */
	if (atl_display_info.is_wayland) {
		return eglGetPlatformDisplay(EGL_PLATFORM_WAYLAND_KHR, atl_display_info.wl_display, NULL);
	} else if (atl_display_info.is_x11) {
		return eglGetPlatformDisplay(EGL_PLATFORM_X11_KHR, atl_display_info.x11_display, NULL);
	} else {
		return NULL;
	}
}

/* The display apps get is GTK's own (see above). On Android, eglTerminate() of a display only ends it when
 * every eglInitialize() is matched (egl_display_t::terminate() counts them). Here an app that terminates it
 * would take GTK's contexts with it, and the window would not be drawn any more (Firefox does that at its
 * first start). GTK keeps the display until the end, so it stays initialized. */
EGLBoolean bionic_eglTerminate(EGLDisplay display)
{
	if (display == bionic_eglGetDisplay(EGL_DEFAULT_DISPLAY))
		return EGL_TRUE;
	return eglTerminate(display);
}

/* EGL_ANDROID_recordable is mandatory and EGL_ANDROID_framebuffer_target present on every Android device (AOSP
 * frameworks/native/opengl/libs/EGL/egl_platform_entries.cpp), but desktop Mesa enables them only on its Android platform
 * and fails eglChooseConfig with EGL_BAD_ATTRIBUTE for them. ATL draws every window surface through its own buffers
 * (bionic_eglCreateWindowSurface), the same way for every config, so every config qualifies. */
static bool is_android_config_attrib(EGLint attribute)
{
	return attribute == EGL_RECORDABLE_ANDROID || attribute == EGL_FRAMEBUFFER_TARGET_ANDROID;
}

/* Every Android device has RGB_565 configs, and apps rely on it: libgdx's old GLSurfaceView20 takes exactly 5/6/5/0 and
 * has no fallback. A desktop (24 bit X11 visuals, many Wayland compositors) has none. Then the configs with 8 bits per
 * channel are offered a second time, as aliases that report 5/6/5/0; what is made from one gets the real config. */
static struct config_alias {
	EGLConfig real;
} rgb565_aliases[128];
static int rgb565_alias_count;

static bool is_config_alias(EGLConfig config)
{
	return (struct config_alias *)config >= rgb565_aliases && (struct config_alias *)config < rgb565_aliases + G_N_ELEMENTS(rgb565_aliases);
}

static EGLConfig real_config(EGLConfig config)
{
	return is_config_alias(config) ? ((struct config_alias *)config)->real : config;
}

static EGLConfig rgb565_alias_of(EGLConfig real)
{
	EGLConfig alias = NULL;
	g_mutex_lock(&tables_lock);
	for (int i = 0; i < rgb565_alias_count && !alias; i++) {
		if (rgb565_aliases[i].real == real)
			alias = &rgb565_aliases[i];
	}
	if (!alias && rgb565_alias_count < G_N_ELEMENTS(rgb565_aliases)) {
		rgb565_aliases[rgb565_alias_count].real = real;
		alias = &rgb565_aliases[rgb565_alias_count++];
	}
	g_mutex_unlock(&tables_lock);
	return alias;
}

static bool config_has_colors(EGLDisplay display, EGLConfig config, EGLint red, EGLint green, EGLint blue, EGLint alpha)
{
	EGLint r = 0, g = 0, b = 0, a = 0;
	eglGetConfigAttrib(display, config, EGL_RED_SIZE, &r);
	eglGetConfigAttrib(display, config, EGL_GREEN_SIZE, &g);
	eglGetConfigAttrib(display, config, EGL_BLUE_SIZE, &b);
	eglGetConfigAttrib(display, config, EGL_ALPHA_SIZE, &a);
	return r == red && g == green && b == blue && (a == alpha || alpha < 0);
}

/* whether a request matches a 5/6/5/0 config, as far as the colors go */
static bool wants_rgb565(const EGLint *attrib_list)
{
	for (; *attrib_list != EGL_NONE; attrib_list += 2) {
		EGLint value = attrib_list[1];
		if (value == EGL_DONT_CARE)
			continue;
		switch (attrib_list[0]) {
			case EGL_RED_SIZE:
			case EGL_BLUE_SIZE:
				if (value > 5)
					return false;
				break;
			case EGL_GREEN_SIZE:
				if (value > 6)
					return false;
				break;
			case EGL_ALPHA_SIZE:
				if (value > 0)
					return false;
				break;
			case EGL_BUFFER_SIZE:
				if (value > 16)
					return false;
				break;
			case EGL_CONFIG_ID:
				return false;
		}
	}
	return true;
}

/* eglChooseConfig(), with the aliases after the real configs */
static EGLBoolean choose_config(EGLDisplay display, const EGLint *attrib_list, EGLConfig *configs, EGLint config_size, EGLint *num_config)
{
	EGLint count = 0;
	if (!num_config || !wants_rgb565(attrib_list) || !eglChooseConfig(display, attrib_list, NULL, 0, &count) || count == 0)
		return eglChooseConfig(display, attrib_list, configs, config_size, num_config);
	EGLConfig *all = g_new0(EGLConfig, 2 * count);
	if (!eglChooseConfig(display, attrib_list, all, count, &count)) {
		g_free(all);
		return EGL_FALSE;
	}
	bool has_rgb565 = false, has_opaque = false;
	for (int i = 0; i < count; i++) {
		has_rgb565 |= config_has_colors(display, all[i], 5, 6, 5, 0);
		has_opaque |= config_has_colors(display, all[i], 8, 8, 8, 0);
	}
	EGLint total = count;
	for (int i = 0; i < count && !has_rgb565; i++) {
		if (!config_has_colors(display, all[i], 8, 8, 8, has_opaque ? 0 : -1))
			continue;
		EGLConfig alias = rgb565_alias_of(all[i]);
		if (alias)
			all[total++] = alias;
	}
	if (configs) {
		total = CLAMP(config_size, 0, total);
		memcpy(configs, all, total * sizeof(EGLConfig));
	}
	*num_config = total;
	g_free(all);
	return EGL_TRUE;
}

EGLBoolean bionic_eglChooseConfig(EGLDisplay display, EGLint *attrib_list, EGLConfig *configs, EGLint config_size, EGLint *num_config)
{
	if (!attrib_list)
		return eglChooseConfig(display, attrib_list, configs, config_size, num_config);
	int attrib_list_size = 0;
	while (attrib_list[attrib_list_size] != EGL_NONE)
		attrib_list_size += 2;
	/* copy the list in case it's mapped read-only */
	EGLint *new_attrib_list = malloc(sizeof(EGLint) * (attrib_list_size + 1));
	int n = 0;
	bool none_match = false;
	for (int i = 0; i < attrib_list_size; i += 2) {
		EGLint attribute = attrib_list[i], value = attrib_list[i + 1];
		if (is_android_config_attrib(attribute)) {
			/* exact match against EGL_TRUE: only EGL_FALSE excludes */
			none_match |= value == EGL_FALSE;
			continue;
		}
		/* Wayland has no pbuffers (bionic_eglCreatePbufferSurface makes them from window surfaces), X11 has */
		if (!atl_display_info.is_x11 && attribute == EGL_SURFACE_TYPE && value != EGL_DONT_CARE && (value & EGL_PBUFFER_BIT))
			value = (value & ~EGL_PBUFFER_BIT) | EGL_WINDOW_BIT;
		new_attrib_list[n++] = attribute;
		new_attrib_list[n++] = value;
	}
	new_attrib_list[n] = EGL_NONE;
	EGLBoolean ret = choose_config(display, new_attrib_list, configs, config_size, num_config);
	free(new_attrib_list);
	if (ret && none_match)
		*num_config = 0;
	return ret;
}

EGLBoolean bionic_eglGetConfigAttrib(EGLDisplay display, EGLConfig config, EGLint attribute, EGLint *value)
{
	if (is_config_alias(config)) {
		static const EGLint rgb565[][2] = {{EGL_RED_SIZE, 5}, {EGL_GREEN_SIZE, 6}, {EGL_BLUE_SIZE, 5}, {EGL_ALPHA_SIZE, 0}, {EGL_BUFFER_SIZE, 16}};
		for (int i = 0; i < G_N_ELEMENTS(rgb565); i++) {
			if (attribute == rgb565[i][0]) {
				*value = rgb565[i][1];
				return EGL_TRUE;
			}
		}
		config = real_config(config);
	}
	if (!is_android_config_attrib(attribute))
		return eglGetConfigAttrib(display, config, attribute, value);
	EGLint config_id;
	if (!eglGetConfigAttrib(display, config, EGL_CONFIG_ID, &config_id)) /* sets the error for a bad display or config */
		return EGL_FALSE;
	*value = EGL_TRUE;
	return EGL_TRUE;
}

/* the pbuffers that are wl_egl_window surfaces of an unmapped wl_surface (Wayland has none) */
static GHashTable *wayland_pbuffers = NULL;

/* The wl_surfaces of the pbuffers are made in the app's GL threads. GDK's main thread dispatches the default queue of
 * the wl_display, so they go to a queue of their own (nobody dispatches it: an unmapped surface gets no events). */
static struct wl_event_queue *pbuffer_queue;

EGLContext bionic_eglCreateContext(EGLDisplay display, EGLConfig config, EGLContext share_context, EGLint const *attrib_list)
{
	return eglCreateContext(display, real_config(config), share_context, attrib_list);
}

EGLSurface bionic_eglCreatePbufferSurface(EGLDisplay display, EGLConfig config, EGLint const *attrib_list)
{
	config = real_config(config);
	if (atl_display_info.is_x11) {
		/* X11 supports pbuffers just fine */
		return eglCreatePbufferSurface(display, config, attrib_list);
	} else {
		if (g_once_init_enter_pointer(&pbuffer_queue))
			g_once_init_leave_pointer(&pbuffer_queue, wl_display_create_queue(atl_display_info.wl_display));
		struct wl_compositor *wl_compositor = wl_proxy_create_wrapper(atl_display_info.wl_compositor);
		wl_proxy_set_queue((struct wl_proxy *)wl_compositor, pbuffer_queue);
		struct wl_surface *wayland_surface = wl_compositor_create_surface(wl_compositor);
		wl_proxy_wrapper_destroy(wl_compositor);
		EGLint width = 0;
		EGLint height = 0;
		EGLint *new_attrib_list = NULL;
		if (attrib_list) {
			size_t attrib_list_len = 0;
			for (EGLint *attr = (EGLint *)attrib_list; *attr != EGL_NONE; attr++)
				attrib_list_len++;
			new_attrib_list = malloc(sizeof(EGLint) * (attrib_list_len + 1));
			EGLint *new_attr_pos = new_attrib_list;
			for (EGLint *attr = (EGLint *)attrib_list; *attr != EGL_NONE; attr += 2) {
				if (*attr == EGL_WIDTH) {
					width = *(attr + 1);
				} else if (*attr == EGL_HEIGHT) {
					height = *(attr + 1);
				} else {
					*new_attr_pos = *attr;
					*(new_attr_pos + 1) = *(attr + 1);
					new_attr_pos += 2;
				}
			}
			*new_attr_pos = EGL_NONE;
		}
		struct wl_egl_window *egl_window = wl_egl_window_create(wayland_surface, width, height);
		EGLSurface surface = eglCreateWindowSurface(display, config, (EGLNativeWindowType)egl_window, new_attrib_list);
		if (surface)
			table_insert(&wayland_pbuffers, surface, surface);
		return surface;
	}
}

#define NUM_BUFFERS 6     /* at most */
#define INITIAL_BUFFERS 3 /* the others are made when none comes back in time: take_buffer() */
#define CONSUMER_SLOTS 4

struct _ATLSurface {
	GObject parent;
	int width;
	int height;
	SurfaceViewWidget *surface_view_widget;
	int32_t framebuffer_format;
	int32_t renderbuffer_format;
	unsigned int renderbuffer_attachment;
	uint32_t renderbuffer;
	struct atl_surface_buffer {
		struct _ATLSurface *surface;
		EGLImage egl_image;
		GdkGLTextureBuilder *texture_builder;
		uint32_t gl_texture;
		uint32_t gl_framebuffer;
		int width; /* the size the buffer was made in */
		int height;
		int fd; /* of a remote window: the dmabuf or memfd the other process shows */
		void *map; /* of a memfd */
		size_t size;
	} buffers[NUM_BUFFERS];
	struct atl_surface_buffer *back_buffer;
	struct atl_surface_buffer *front_buffer;
	GAsyncQueue *vsync;
	gboolean frame_early; /* eglSwapBuffers() did not wait for the last frame to be shown, wait_for_frame() */
	GAsyncQueue *unused_buffers;
	gboolean destroyed;
	/* the window of a Surface of another process (ANativeWindow.remote_fd): the buffers go there instead of to a
	 * widget of this process */
	struct ANativeWindow *remote;
	/* the window of an ImageReader's Surface (ANativeWindow.image_reader, also an encoder's input surface): the
	 * buffers are AHardwareBuffers that eglSwapBuffers() queues to the reader */
	struct ANativeWindow *consumer;
	uint32_t consumer_format; /* AHARDWAREBUFFER_FORMAT_* of the config, as AOSP's getNativePixelFormat() */
	uint64_t consumer_usage;
	int64_t presentation_time; /* eglPresentationTimeANDROID() for the next buffer, else -1 */
	/* the app draws into buffers[0]; eglSwapBuffers() copies it into the buffer of a slot and queues that */
	struct consumer_slot {
		struct AHardwareBuffer *ahb;
		uint32_t gl_texture;
		uint32_t gl_framebuffer;
		int width;
		int height;
	} slots[CONSUMER_SLOTS];
	int next_slot;
};
G_DECLARE_FINAL_TYPE(ATLSurface, atl_surface, ATL, SURFACE, GObject);
static void atl_surface_dispose(GObject *object)
{
	ATLSurface *atl_surface = ATL_SURFACE(object);
	if (atl_surface->consumer) {
		for (int i = 0; i < CONSUMER_SLOTS; i++)
			AHardwareBuffer_release(atl_surface->slots[i].ahb);
		if (atl_surface->unused_buffers)
			g_async_queue_unref(atl_surface->unused_buffers);
		if (atl_surface->vsync)
			g_async_queue_unref(atl_surface->vsync);
		return;
	}
	if (!atl_surface->remote && !atl_surface->surface_view_widget) /* refused by eglCreateWindowSurface() */
		return;
	if (atl_surface->remote) {
		for (int i = 0; i < NUM_BUFFERS; i++) {
			if (atl_surface->buffers[i].map)
				munmap(atl_surface->buffers[i].map, atl_surface->buffers[i].size);
			if (atl_surface->buffers[i].fd >= 0)
				close(atl_surface->buffers[i].fd);
		}
		if (atl_surface->unused_buffers)
			g_async_queue_unref(atl_surface->unused_buffers);
		if (atl_surface->vsync)
			g_async_queue_unref(atl_surface->vsync);
		return;
	}
	GdkGLContext *gtk_gl_context = gdk_surface_create_gl_context(gtk_native_get_surface(gtk_widget_get_native(GTK_WIDGET(atl_surface->surface_view_widget))), NULL);
	gdk_gl_context_make_current(gtk_gl_context);
	for (int i = 0; i < NUM_BUFFERS; i++) {
		if (atl_surface->buffers[i].texture_builder) {
			GLuint texture_id = gdk_gl_texture_builder_get_id(atl_surface->buffers[i].texture_builder);
			glDeleteTextures(1, &texture_id);
			g_object_unref(atl_surface->buffers[i].texture_builder);
		}
	}
	g_async_queue_unref(atl_surface->unused_buffers);
	g_async_queue_unref(atl_surface->vsync);
	g_object_unref(atl_surface->surface_view_widget);
}
static void atl_surface_class_init(ATLSurfaceClass *class)
{
	G_OBJECT_CLASS(class)->dispose = atl_surface_dispose;
}
static void atl_surface_init(ATLSurface *self) {}
G_DEFINE_TYPE(ATLSurface, atl_surface, G_TYPE_OBJECT)

/*
 * Android exports eglCreateImageKHR (with EGLAttrib) as a direct libEGL.so symbol,
 * while Mesa exports the core EGL 1.5 function eglCreateImage as its linkable entry
 * point instead. The wrappers bridge this ABI naming difference.
 */
/* EGL_NATIVE_BUFFER_ANDROID (an AHardwareBuffer, EGL_ANDROID_image_native_buffer) becomes the EGL_LINUX_DMA_BUF_EXT
 * image of its dma-buf; EGL_IMAGE_PRESERVED_KHR (the only attribute of a native buffer image) is passed on.
 * eglCreateImageKHR() takes EGLint attributes, eglCreateImage() EGLAttrib ones. */
#ifndef EGL_NATIVE_BUFFER_ANDROID
#define EGL_NATIVE_BUFFER_ANDROID 0x3140
#endif

/* the images that stand for a buffer (AHardwareBuffer.egl_image) and the number of their users */
struct shared_image {
	EGLDisplay display;
	int users;
};
static GHashTable *shared_images;
static GMutex shared_images_lock;

static EGLBoolean shared_image_unref(EGLImage image)
{
	EGLBoolean shared = EGL_FALSE;
	EGLDisplay display = EGL_NO_DISPLAY;
	g_mutex_lock(&shared_images_lock);
	struct shared_image *entry = shared_images ? g_hash_table_lookup(shared_images, image) : NULL;
	if (entry) {
		shared = EGL_TRUE;
		if (--entry->users == 0) {
			display = entry->display;
			g_hash_table_remove(shared_images, image);
		}
	}
	g_mutex_unlock(&shared_images_lock);
	if (display != EGL_NO_DISPLAY)
		eglDestroyImage(display, image);
	return shared;
}

void egl_image_unref(void *image)
{
	shared_image_unref(image);
}

/* The image of a buffer in the CPU's memory (no render node): a copy of its pixels in a texture of the current context.
 * A buffer that only the GPU uses is this texture, so all its images are the same one. */
static EGLImage image_of_pixels(EGLDisplay dpy, struct AHardwareBuffer *ahb)
{
	EGLContext context = eglGetCurrentContext();
	void *pixels = NULL;
	bool gpu_only = !(ahb->desc.usage & 0xff /* AHARDWAREBUFFER_USAGE_CPU_READ_MASK, _WRITE_MASK */);
	if (gpu_only) {
		g_mutex_lock(&shared_images_lock);
		EGLImage image = ahb->egl_image;
		if (image)
			((struct shared_image *)g_hash_table_lookup(shared_images, image))->users++;
		g_mutex_unlock(&shared_images_lock);
		if (image)
			return image;
	}
	if (context == EGL_NO_CONTEXT || (ahb->desc.format != 1 && ahb->desc.format != 2) /* RGBA, RGBX */ ||
	    (!gpu_only && AHardwareBuffer_lock(ahb, 3 /* AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN */, -1, NULL, &pixels)))
		return EGL_NO_IMAGE;
	GLuint texture;
	GLint bound, row_length, alignment, skip_pixels, skip_rows, unpack_buffer;
	glGetIntegerv(GL_TEXTURE_BINDING_2D, &bound);
	glGetIntegerv(GL_UNPACK_ROW_LENGTH, &row_length);
	glGetIntegerv(GL_UNPACK_ALIGNMENT, &alignment);
	glGetIntegerv(GL_UNPACK_SKIP_PIXELS, &skip_pixels);
	glGetIntegerv(GL_UNPACK_SKIP_ROWS, &skip_rows);
	glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack_buffer);
	glGenTextures(1, &texture);
	glBindTexture(GL_TEXTURE_2D, texture);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
	glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, ahb->strides[0] / 4);
	glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
	glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
	glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
	GLenum format = gpu_only && ahb->desc.format == 2 /* RGBX */ ? GL_RGB : GL_RGBA;
	glTexImage2D(GL_TEXTURE_2D, 0, format, ahb->desc.width, ahb->desc.height, 0, format, GL_UNSIGNED_BYTE, pixels);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, row_length);
	glPixelStorei(GL_UNPACK_ALIGNMENT, alignment);
	glPixelStorei(GL_UNPACK_SKIP_PIXELS, skip_pixels);
	glPixelStorei(GL_UNPACK_SKIP_ROWS, skip_rows);
	glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack_buffer);
	glBindTexture(GL_TEXTURE_2D, bound);
	if (!gpu_only)
		AHardwareBuffer_unlock(ahb, NULL);
	EGLImage image = eglCreateImage(dpy, context, EGL_GL_TEXTURE_2D, (EGLClientBuffer)(uintptr_t)texture, NULL);
	glDeleteTextures(1, &texture); /* the image keeps the pixels */
	if (gpu_only && image != EGL_NO_IMAGE) {
		struct shared_image *entry = g_new(struct shared_image, 1);
		entry->display = dpy;
		entry->users = 2; /* the buffer and the caller */
		g_mutex_lock(&shared_images_lock);
		if (!shared_images)
			shared_images = g_hash_table_new_full(NULL, NULL, NULL, g_free);
		g_hash_table_insert(shared_images, image, entry);
		ahb->egl_image = image;
		g_mutex_unlock(&shared_images_lock);
	}
	return image;
}

/* The drawing in a buffer that is a texture of this process goes into its memory, where another process can read it. In
 * a context of its own, so that nothing changes in the one the app uses. */
void egl_image_read_back(struct AHardwareBuffer *ahb)
{
	static GMutex context_lock;
	static EGLDisplay display = EGL_NO_DISPLAY;
	static EGLContext context;
	static PFNGLEGLIMAGETARGETTEXTURE2DOESPROC image_target_texture;
	EGLDisplay image_display = EGL_NO_DISPLAY;
	g_mutex_lock(&shared_images_lock);
	EGLImage image = ahb->egl_image;
	if (image)
		image_display = ((struct shared_image *)g_hash_table_lookup(shared_images, image))->display;
	g_mutex_unlock(&shared_images_lock);
	if (!image)
		return;

	EGLenum api = eglQueryAPI();
	EGLDisplay previous_display = eglGetCurrentDisplay();
	EGLContext previous_context = eglGetCurrentContext();
	EGLSurface draw = eglGetCurrentSurface(EGL_DRAW), read = eglGetCurrentSurface(EGL_READ);
	eglBindAPI(EGL_OPENGL_ES_API);
	g_mutex_lock(&context_lock);
	if (display != image_display) {
		display = image_display;
		context = eglCreateContext(display, EGL_NO_CONFIG_KHR, EGL_NO_CONTEXT, (EGLint[]){EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE});
		image_target_texture = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
	}
	if (!ahb->map) {
		ahb->map = mmap(NULL, ahb->size, PROT_READ | PROT_WRITE, MAP_SHARED, ahb->fd, 0);
		if (ahb->map == MAP_FAILED)
			ahb->map = NULL;
	}
	if (ahb->map && context != EGL_NO_CONTEXT && eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context)) {
		GLuint texture, framebuffer;
		glGenTextures(1, &texture);
		glBindTexture(GL_TEXTURE_2D, texture);
		image_target_texture(GL_TEXTURE_2D, image);
		glGenFramebuffers(1, &framebuffer);
		glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
		glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
		glPixelStorei(GL_PACK_ROW_LENGTH, ahb->strides[0] / 4);
		glReadPixels(0, 0, ahb->desc.width, ahb->desc.height, GL_RGBA, GL_UNSIGNED_BYTE, ahb->map);
		glDeleteFramebuffers(1, &framebuffer);
		glDeleteTextures(1, &texture);
		eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
	} else {
		fprintf(stderr, "ASurfaceTransaction: the picture of a buffer can't be read (EGL error 0x%x)\n", eglGetError());
	}
	g_mutex_unlock(&context_lock);
	eglBindAPI(api);
	if (previous_context != EGL_NO_CONTEXT)
		eglMakeCurrent(previous_display, draw, read, previous_context);
}

EGLImage bionic_eglCreateImage(EGLDisplay dpy, EGLContext ctx, EGLenum target, EGLClientBuffer buffer, const EGLAttrib *attrib_list)
{
	EGLAttrib attribs[64];
	int n = 0;
	bool native = target == EGL_NATIVE_BUFFER_ANDROID;
	if (native) {
		struct AHardwareBuffer *ahb = ahb_from_client_buffer(buffer);
		if (!ahb)
			return EGL_NO_IMAGE;
		if (!ahb->dmabuf)
			return image_of_pixels(dpy, ahb);
		static const EGLAttrib plane_attribs[3][5] = {
			{EGL_DMA_BUF_PLANE0_FD_EXT, EGL_DMA_BUF_PLANE0_OFFSET_EXT, EGL_DMA_BUF_PLANE0_PITCH_EXT, EGL_DMA_BUF_PLANE0_MODIFIER_LO_EXT, EGL_DMA_BUF_PLANE0_MODIFIER_HI_EXT},
			{EGL_DMA_BUF_PLANE1_FD_EXT, EGL_DMA_BUF_PLANE1_OFFSET_EXT, EGL_DMA_BUF_PLANE1_PITCH_EXT, EGL_DMA_BUF_PLANE1_MODIFIER_LO_EXT, EGL_DMA_BUF_PLANE1_MODIFIER_HI_EXT},
			{EGL_DMA_BUF_PLANE2_FD_EXT, EGL_DMA_BUF_PLANE2_OFFSET_EXT, EGL_DMA_BUF_PLANE2_PITCH_EXT, EGL_DMA_BUF_PLANE2_MODIFIER_LO_EXT, EGL_DMA_BUF_PLANE2_MODIFIER_HI_EXT},
		};
		attribs[n++] = EGL_WIDTH;
		attribs[n++] = ahb->desc.width;
		attribs[n++] = EGL_HEIGHT;
		attribs[n++] = ahb->desc.height;
		attribs[n++] = EGL_LINUX_DRM_FOURCC_EXT;
		attribs[n++] = ahb->drm_format;
		for (int i = 0; i < ahb->plane_count && i < 3; i++) {
			attribs[n++] = plane_attribs[i][0];
			attribs[n++] = ahb->fd;
			attribs[n++] = plane_attribs[i][1];
			attribs[n++] = ahb->offsets[i];
			attribs[n++] = plane_attribs[i][2];
			attribs[n++] = ahb->strides[i];
			if (ahb->modifier != DRM_FORMAT_MOD_INVALID) {
				attribs[n++] = plane_attribs[i][3];
				attribs[n++] = (EGLAttrib)(ahb->modifier & 0xffffffff);
				attribs[n++] = plane_attribs[i][4];
				attribs[n++] = (EGLAttrib)(ahb->modifier >> 32);
			}
		}
		target = EGL_LINUX_DMA_BUF_EXT;
		buffer = NULL;
		ctx = EGL_NO_CONTEXT;
	}
	for (; attrib_list && attrib_list[0] != EGL_NONE && n < 62; attrib_list += 2) {
		if (native && attrib_list[0] != EGL_IMAGE_PRESERVED_KHR)
			continue;
		attribs[n++] = attrib_list[0];
		attribs[n++] = attrib_list[1];
	}
	attribs[n] = EGL_NONE;
	return eglCreateImage(dpy, ctx, target, buffer, attribs);
}

EGLImage bionic_eglCreateImageKHR(EGLDisplay dpy, EGLContext ctx, EGLenum target, EGLClientBuffer buffer, const EGLint *attrib_list)
{
	EGLAttrib attribs[64];
	int n = 0;
	for (; attrib_list && attrib_list[0] != EGL_NONE && n < 62; attrib_list += 2) {
		attribs[n++] = attrib_list[0];
		attribs[n++] = attrib_list[1];
	}
	attribs[n] = EGL_NONE;
	return bionic_eglCreateImage(dpy, ctx, target, buffer, attribs);
}

EGLBoolean bionic_eglDestroyImageKHR(EGLDisplay dpy, EGLImage image)
{
	if (shared_image_unref(image))
		return EGL_TRUE;
	return eglDestroyImage(dpy, image);
}

/* EGL_ANDROID_native_fence_sync, which every Android device has and Chromium takes for granted, where the desktop's EGL
 * lacks it (Mesa's software OpenGL): the drawing is finished at once, so the fence is an ordinary one that has been
 * passed, and its file descriptor one that is always ready (an eventfd with a value; fences are waited for with poll()) */
static bool has_native_fences(EGLDisplay dpy)
{
	const char *extensions = eglQueryString(dpy, EGL_EXTENSIONS);
	return extensions && strstr(extensions, "EGL_ANDROID_native_fence_sync");
}

EGLSync bionic_eglCreateSync(EGLDisplay dpy, EGLenum type, const EGLAttrib *attrib_list)
{
	if (type != EGL_SYNC_NATIVE_FENCE_ANDROID || has_native_fences(dpy))
		return eglCreateSync(dpy, type, attrib_list);
	int fd = EGL_NO_NATIVE_FENCE_FD_ANDROID;
	for (const EGLAttrib *a = attrib_list; a && a[0] != EGL_NONE; a += 2)
		if (a[0] == EGL_SYNC_NATIVE_FENCE_FD_ANDROID)
			fd = a[1];
	if (fd == EGL_NO_NATIVE_FENCE_FD_ANDROID)
		glFinish();
	EGLSync sync = eglCreateSync(dpy, EGL_SYNC_FENCE, NULL);
	if (sync != EGL_NO_SYNC && fd != EGL_NO_NATIVE_FENCE_FD_ANDROID) {
		struct pollfd pfd = {.fd = fd, .events = POLLIN};
		while (poll(&pfd, 1, -1) < 0 && errno == EINTR)
			;
		close(fd); /* the sync takes it over */
	}
	return sync;
}

EGLSync bionic_eglCreateSyncKHR(EGLDisplay dpy, EGLenum type, const EGLint *attrib_list)
{
	EGLAttrib attribs[16];
	int n = 0;
	for (; attrib_list && attrib_list[0] != EGL_NONE && n < 14; attrib_list += 2) {
		attribs[n++] = attrib_list[0];
		attribs[n++] = attrib_list[1];
	}
	attribs[n] = EGL_NONE;
	return bionic_eglCreateSync(dpy, type, attribs);
}

EGLint bionic_eglDupNativeFenceFDANDROID(EGLDisplay dpy, EGLSync sync)
{
	if (!has_native_fences(dpy))
		return eventfd(1, EFD_CLOEXEC);
	PFNEGLDUPNATIVEFENCEFDANDROIDPROC host = (PFNEGLDUPNATIVEFENCEFDANDROIDPROC)eglGetProcAddress("eglDupNativeFenceFDANDROID");
	return host ? host(dpy, sync) : EGL_NO_NATIVE_FENCE_FD_ANDROID;
}

EGLBoolean bionic_eglDestroyImage(EGLDisplay dpy, EGLImage image)
{
	return bionic_eglDestroyImageKHR(dpy, image);
}

EGLSurface bionic_eglCreateWindowSurface(EGLDisplay display, EGLConfig config, struct ANativeWindow *native_window, EGLint const *attrib_list)
{
	// better than crashing (TODO: check if apps try to use the NULL value anyway)
	if (!native_window)
		return NULL;

	config = real_config(config);
	ANativeWindow_acquire(native_window);

	PrintConfigAttributes(display, config);
	EGLSurface surface;
	if (getenv("ATL_DIRECT_EGL")) {
		surface = eglCreateWindowSurface(display, config, native_window->egl_window, attrib_list);
	} else {
		ATLSurface *atl_surface = g_object_new(atl_surface_get_type(), NULL);
		/* a SurfaceView may have another size than when the app got its window */
		gboolean of_view = native_window->remote_fd < 0 && !native_window->image_reader && native_window->surface_view_widget;
		atl_surface->width = of_view ? ANativeWindow_getWidth(native_window) : native_window->width;
		atl_surface->height = of_view ? ANativeWindow_getHeight(native_window) : native_window->height;
		/* no buffer has a file descriptor yet; fit_back_buffer() closes it for every surface */
		for (int i = 0; i < NUM_BUFFERS; i++)
			atl_surface->buffers[i].fd = -1;
		EGLint alpha_size = 0;
		EGLint depth_size = 0;
		EGLint stencil_size = 0;
		eglGetConfigAttrib(display, config, EGL_ALPHA_SIZE, &alpha_size);
		eglGetConfigAttrib(display, config, EGL_DEPTH_SIZE, &depth_size);
		eglGetConfigAttrib(display, config, EGL_STENCIL_SIZE, &stencil_size);
		if (native_window->remote_fd >= 0) {
			atl_surface->remote = native_window;
		} else if (native_window->image_reader) {
			/* AOSP eglCreateWindowSurfaceTmpl(): the buffers get the config's format (RGBA_8888, or RGBX_8888
			 * without alpha) and the consumer's usage; the GPU renders into them */
			atl_surface->consumer = native_window;
			atl_surface->consumer_format = alpha_size > 0 ? 1 /* AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM */ : 2 /* R8G8B8X8 */;
			atl_surface->consumer_usage = native_window->image_reader_usage | 0x200 /* AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER */ | 0x100 /* GPU_SAMPLED_IMAGE */;
			atl_surface->presentation_time = -1;
		} else if (native_window->surface_view_widget) {
			atl_surface->surface_view_widget = SURFACE_VIEW_WIDGET(g_object_ref(native_window->surface_view_widget));
		} else {
			/* AOSP: EGL_BAD_NATIVE_WINDOW for a window nobody consumes (NATIVE_WINDOW_IS_VALID) */
			g_object_unref(atl_surface);
			ANativeWindow_release(native_window);
			return EGL_NO_SURFACE;
		}
		if (alpha_size > 0) {
			atl_surface->framebuffer_format = GL_RGBA;
		} else {
			atl_surface->framebuffer_format = GL_RGB;
		}
		if (depth_size > 0 && stencil_size > 0) {
			atl_surface->renderbuffer_format = GL_DEPTH24_STENCIL8;
			atl_surface->renderbuffer_attachment = GL_DEPTH_STENCIL_ATTACHMENT;
		} else if (depth_size > 0) {
			atl_surface->renderbuffer_format = GL_DEPTH_COMPONENT16;
			atl_surface->renderbuffer_attachment = GL_DEPTH_ATTACHMENT;
		} else if (stencil_size > 0) {
			atl_surface->renderbuffer_format = GL_STENCIL_INDEX8;
			atl_surface->renderbuffer_attachment = GL_STENCIL_ATTACHMENT;
		}
		surface = atl_surface;
	}

	printf("EGL::: native_window->egl_window: %p\n", native_window->egl_window);
	printf("EGL::: eglGetError: %d\n", eglGetError());

	printf("EGL::: ret: %p\n", surface);

	if (surface)
		table_insert(&egl_surface_hashtable, surface, native_window);
	else
		ANativeWindow_release(native_window);

	return surface;
}

/* queue_texture() takes the EGLImage of a buffer on the main thread; an app may destroy the surface at that moment */
static GMutex egl_image_lock;

EGLBoolean bionic_eglDestroySurface(EGLDisplay display, EGLSurface surface)
{
	table_remove(&wayland_pbuffers, surface);
	struct ANativeWindow *native_window = surface_native_window(surface);

	if (!native_window)
		return eglDestroySurface(display, surface);

	EGLBoolean ret = EGL_TRUE;
	if (getenv("ATL_DIRECT_EGL")) {
		ret = eglDestroySurface(display, surface);
	} else {
		ATLSurface *atl_surface = surface;
		if (atl_surface->remote)
			ANativeWindow_remoteSetHandler(atl_surface->remote, NULL, NULL);
		g_mutex_lock(&egl_image_lock);
		atl_surface->destroyed = TRUE;
		for (int i = 0; i < NUM_BUFFERS; i++) {
			if (atl_surface->buffers[i].egl_image)
				eglDestroyImage(display, atl_surface->buffers[i].egl_image);
			atl_surface->buffers[i].egl_image = 0;
			if (atl_surface->buffers[i].gl_framebuffer)
				glDeleteFramebuffers(1, &atl_surface->buffers[i].gl_framebuffer);
			if (atl_surface->buffers[i].gl_texture)
				glDeleteTextures(1, &atl_surface->buffers[i].gl_texture);
		}
		g_mutex_unlock(&egl_image_lock);
		g_idle_add_once((GSourceOnceFunc)(void *)atl_show_frames, NULL); /* lets go of it */
		for (int i = 0; i < CONSUMER_SLOTS; i++) {
			if (atl_surface->slots[i].gl_framebuffer)
				glDeleteFramebuffers(1, &atl_surface->slots[i].gl_framebuffer);
			if (atl_surface->slots[i].gl_texture)
				glDeleteTextures(1, &atl_surface->slots[i].gl_texture);
		}
		/* dispose deletes GTK's textures in a GdkGLContext of the widget: main thread only */
		atl_unref_on_main_thread(atl_surface);
	}
	if (ret) {
		table_remove(&egl_surface_hashtable, surface);
		ANativeWindow_release(native_window);
	}

	return ret;
}

static GHashTable *draw_surface_hashtable = NULL;
static GHashTable *read_surface_hashtable = NULL;

/* -- the window of a Surface of another process: a BufferQueue over a socket (android_view_SurfaceView.h) -- */

/* hands buffer i to the process showing the surface: as dmabuf if the driver exports one
 * (EGL_MESA_image_dma_buf_export), else as memfd that eglSwapBuffers() copies the frame into */
static void remote_buffer_share(ATLSurface *atl_surface, int i)
{
	struct atl_surface_buffer *buffer = &atl_surface->buffers[i];
	EGLDisplay display = eglGetCurrentDisplay();
	struct atl_surface_msg msg = {.type = ATL_SURFACE_MSG_BUFFER, .index = i, .width = atl_surface->width, .height = atl_surface->height};
	static PFNEGLEXPORTDMABUFIMAGEQUERYMESAPROC eglExportDMABUFImageQueryMESA;
	static PFNEGLEXPORTDMABUFIMAGEMESAPROC eglExportDMABUFImageMESA;
	static int has_export = -1;
	if (has_export < 0) {
		const char *extensions = eglQueryString(display, EGL_EXTENSIONS);
		has_export = extensions && strstr(extensions, "EGL_MESA_image_dma_buf_export");
		eglExportDMABUFImageQueryMESA = (PFNEGLEXPORTDMABUFIMAGEQUERYMESAPROC)eglGetProcAddress("eglExportDMABUFImageQueryMESA");
		eglExportDMABUFImageMESA = (PFNEGLEXPORTDMABUFIMAGEMESAPROC)eglGetProcAddress("eglExportDMABUFImageMESA");
	}
	int fourcc = 0;
	int n_planes = 0;
	EGLuint64KHR modifier = 0;
	EGLint stride = 0;
	EGLint offset = 0;
	if (has_export > 0 && buffer->egl_image && !getenv("ATL_SURFACE_NO_DMABUF") &&
	    eglExportDMABUFImageQueryMESA(display, buffer->egl_image, &fourcc, &n_planes, &modifier) && n_planes == 1 &&
	    eglExportDMABUFImageMESA(display, buffer->egl_image, &buffer->fd, &stride, &offset)) {
		msg.fourcc = fourcc;
		msg.modifier = modifier;
		msg.stride = stride;
		msg.offset = offset;
	} else {
		msg.stride = atl_surface->width * 4;
		buffer->size = (size_t)msg.stride * atl_surface->height;
		buffer->fd = memfd_create("atl-surface", MFD_CLOEXEC);
		if (buffer->fd < 0 || ftruncate(buffer->fd, buffer->size) < 0 ||
		    (buffer->map = mmap(NULL, buffer->size, PROT_READ | PROT_WRITE, MAP_SHARED, buffer->fd, 0)) == MAP_FAILED) {
			fprintf(stderr, "eglCreateWindowSurface: no buffer for a surface of another process: %m\n");
			buffer->map = NULL;
			return;
		}
	}
	fprintf(stderr, "EGL::: buffer %d of a surface of another process: %s, %dx%d\n", i, msg.fourcc ? "dmabuf" : "memfd", msg.width, msg.height);
	if (buffer->egl_image)
		eglDestroyImage(display, buffer->egl_image);
	buffer->egl_image = NULL;
	ANativeWindow_remoteSend(atl_surface->remote, &msg, buffer->fd);
}

/* ANativeWindow_remoteRead(), with remote_lock held */
static void remote_message(void *data, const struct atl_surface_msg *msg)
{
	ATLSurface *atl_surface = data;
	if (msg->type == ATL_SURFACE_MSG_RELEASE && msg->index < NUM_BUFFERS)
		g_async_queue_push(atl_surface->unused_buffers, &atl_surface->buffers[msg->index]);
	else if (msg->type == ATL_SURFACE_MSG_FRAME)
		g_async_queue_push(atl_surface->vsync, GINT_TO_POINTER(1));
}

/* g_async_queue_timeout_pop() for the queues filled by the messages of the other process */
static gpointer remote_pop(ATLSurface *atl_surface, GAsyncQueue *queue, int timeout_ms)
{
	gint64 end = g_get_monotonic_time() + timeout_ms * 1000;
	gpointer item;
	while (!(item = g_async_queue_try_pop(queue))) {
		int left = (end - g_get_monotonic_time()) / 1000;
		if (left <= 0 || !ANativeWindow_remoteRead(atl_surface->remote, left))
			return g_async_queue_try_pop(queue);
	}
	return item;
}

static void fit_back_buffer(ATLSurface *atl_surface, struct ANativeWindow *native_window);

/* eglSwapBuffers(): the back buffer goes to the other process (a memfd gets the frame copied in), like the frames
 * of a widget of this process paced by its frame callbacks */
static EGLBoolean remote_swap_buffers(ATLSurface *atl_surface)
{
	struct atl_surface_buffer *buffer = atl_surface->back_buffer;
	if (buffer && buffer->map) {
		/* the app's pack state must not change where the pixels go */
		GLint pack_buffer = 0, row_length = 0, skip_rows = 0, skip_pixels = 0, alignment = 4;
		const char *version = (const char *)glGetString(GL_VERSION);
		gboolean es3 = version && strncmp(version, "OpenGL ES ", 10) == 0 && version[10] >= '3';
		if (es3) {
			glGetIntegerv(0x88ED /* GL_PIXEL_PACK_BUFFER_BINDING */, &pack_buffer);
			glGetIntegerv(0x0D02 /* GL_PACK_ROW_LENGTH */, &row_length);
			glGetIntegerv(0x0D03 /* GL_PACK_SKIP_ROWS */, &skip_rows);
			glGetIntegerv(0x0D04 /* GL_PACK_SKIP_PIXELS */, &skip_pixels);
			glBindBuffer(0x88EB /* GL_PIXEL_PACK_BUFFER */, 0);
			glPixelStorei(0x0D02, 0);
			glPixelStorei(0x0D03, 0);
			glPixelStorei(0x0D04, 0);
		}
		glGetIntegerv(GL_PACK_ALIGNMENT, &alignment);
		glPixelStorei(GL_PACK_ALIGNMENT, 4);
		glBindFramebuffer(GL_FRAMEBUFFER, buffer->gl_framebuffer);
		glReadPixels(0, 0, buffer->width, buffer->height, GL_RGBA, GL_UNSIGNED_BYTE, buffer->map);
		glPixelStorei(GL_PACK_ALIGNMENT, alignment);
		if (es3) {
			glBindBuffer(0x88EB, pack_buffer);
			glPixelStorei(0x0D02, row_length);
			glPixelStorei(0x0D03, skip_rows);
			glPixelStorei(0x0D04, skip_pixels);
		}
	} else if (buffer) {
		glFinish(); // the dmabuf is read by the other process' GPU context: no fence crosses the processes here
	}
	if (buffer && buffer->fd >= 0) {
		remote_pop(atl_surface, atl_surface->vsync, 50);
		ANativeWindow_remoteSend(atl_surface->remote, &(struct atl_surface_msg){.type = ATL_SURFACE_MSG_PRESENT, .index = buffer - atl_surface->buffers}, -1);
		atl_surface->back_buffer = NULL;
	}
	/* a process that is gone gives no buffer back: draw into the same one again */
	if (!atl_surface->back_buffer)
		atl_surface->back_buffer = atl_surface->remote->remote_gone ? buffer : remote_pop(atl_surface, atl_surface->unused_buffers, 100);
	fit_back_buffer(atl_surface, atl_surface->remote);
	glBindFramebuffer(GL_FRAMEBUFFER, atl_surface->back_buffer ? atl_surface->back_buffer->gl_framebuffer : 0);
	return EGL_TRUE;
}

/* a buffer of the surface's current size: a GL_TEXTURE_2D with an EGLImage for GTK, as colour attachment of a
 * framebuffer (with the surface's depth/stencil renderbuffer) */
static void make_buffer(ATLSurface *atl_surface, struct atl_surface_buffer *buffer)
{
	glGenTextures(1, &buffer->gl_texture);
	glBindTexture(GL_TEXTURE_2D, buffer->gl_texture);
	glTexImage2D(GL_TEXTURE_2D, 0, atl_surface->framebuffer_format, atl_surface->width, atl_surface->height, 0, atl_surface->framebuffer_format, GL_UNSIGNED_BYTE, NULL);
	buffer->egl_image = eglCreateImage(eglGetCurrentDisplay(), eglGetCurrentContext(), EGL_GL_TEXTURE_2D,
	                                   (EGLClientBuffer)(uintptr_t)buffer->gl_texture, NULL);
	glGenFramebuffers(1, &buffer->gl_framebuffer);
	glBindFramebuffer(GL_FRAMEBUFFER, buffer->gl_framebuffer);
	glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, buffer->gl_texture, 0);
	if (atl_surface->renderbuffer)
		glFramebufferRenderbuffer(GL_FRAMEBUFFER, atl_surface->renderbuffer_attachment, GL_RENDERBUFFER, atl_surface->renderbuffer);
	buffer->width = atl_surface->width;
	buffer->height = atl_surface->height;
}

/* runs on the main thread: GTK's texture of a buffer that was made again in another size */
static gboolean delete_gtk_texture(gpointer data)
{
	GdkGLTextureBuilder *builder = data;
	gdk_gl_context_make_current(gdk_gl_texture_builder_get_context(builder));
	GLuint texture_id = gdk_gl_texture_builder_get_id(builder);
	glDeleteTextures(1, &texture_id);
	gdk_gl_context_clear_current();
	g_object_unref(builder);
	return G_SOURCE_REMOVE;
}

/* AOSP: the buffers of a window surface have the window's current size (Surface::dequeueBuffer() takes the size
 * of the window, eglSwapBuffers()/eglQuerySurface() follow it); the SurfaceView widget or the SurfaceTexture's
 * default size may have changed since the surface was made, so the back buffer is made again in the window's size
 * (for another process: and handed over again). Only on this context's thread; a buffer comes back only when its
 * consumer shows it no more */
static void fit_back_buffer(ATLSurface *atl_surface, struct ANativeWindow *native_window)
{
	struct atl_surface_buffer *buffer = atl_surface->back_buffer;
	if (!buffer || (atl_surface->remote && atl_surface->remote->remote_gone))
		return;
	int width = atl_native_window_buffer_width(native_window);
	int height = atl_native_window_buffer_height(native_window);
	if (width <= 0 || height <= 0 || (width == buffer->width && height == buffer->height))
		return;
	GLint previous_texture, previous_renderbuffer;
	glGetIntegerv(GL_TEXTURE_BINDING_2D, &previous_texture);
	if (width != atl_surface->width || height != atl_surface->height) {
		atl_surface->width = width;
		atl_surface->height = height;
		if (atl_surface->renderbuffer) {
			glGetIntegerv(GL_RENDERBUFFER_BINDING, &previous_renderbuffer);
			glBindRenderbuffer(GL_RENDERBUFFER, atl_surface->renderbuffer);
			glRenderbufferStorage(GL_RENDERBUFFER, atl_surface->renderbuffer_format, width, height);
			glBindRenderbuffer(GL_RENDERBUFFER, previous_renderbuffer);
		}
	}
	if (buffer->egl_image)
		eglDestroyImage(eglGetCurrentDisplay(), buffer->egl_image);
	buffer->egl_image = NULL;
	glDeleteFramebuffers(1, &buffer->gl_framebuffer);
	glDeleteTextures(1, &buffer->gl_texture);
	if (buffer->texture_builder) {
		g_idle_add(delete_gtk_texture, buffer->texture_builder);
		buffer->texture_builder = NULL;
	}
	if (buffer->map)
		munmap(buffer->map, buffer->size);
	buffer->map = NULL;
	if (buffer->fd >= 0)
		close(buffer->fd);
	buffer->fd = -1;
	make_buffer(atl_surface, buffer);
	if (atl_surface->remote)
		remote_buffer_share(atl_surface, buffer - atl_surface->buffers);
	glBindTexture(GL_TEXTURE_2D, previous_texture);
}

/* -- the window of a consumer of buffers: an ImageReader's Surface (also an encoder's input surface) -- */

static bool set_presentation_time(EGLSurface surface, int64_t time)
{
	if (getenv("ATL_DIRECT_EGL") || !surface_native_window(surface))
		return false;
	ATLSurface *atl_surface = surface;
	if (atl_surface->consumer)
		atl_surface->presentation_time = time;
	return true;
}

/* AOSP Surface::dequeueBuffer(): a buffer of the window's size that the consumer does not hold (no reference
 * besides the surface's own); a slot whose buffer the consumer still holds gets a new one, the old one stays with
 * the consumer until it lets go */
static struct consumer_slot *consumer_dequeue(ATLSurface *atl_surface, int width, int height)
{
	static PFNGLEGLIMAGETARGETTEXTURE2DOESPROC glEGLImageTargetTexture2DOES;
	struct consumer_slot *slot = &atl_surface->slots[atl_surface->next_slot];
	atl_surface->next_slot = (atl_surface->next_slot + 1) % CONSUMER_SLOTS;
	if (slot->ahb && slot->ahb->refcount == 1 && slot->width == width && slot->height == height)
		return slot;
	if (slot->gl_framebuffer)
		glDeleteFramebuffers(1, &slot->gl_framebuffer);
	if (slot->gl_texture)
		glDeleteTextures(1, &slot->gl_texture);
	slot->gl_framebuffer = slot->gl_texture = 0;
	AHardwareBuffer_release(slot->ahb);
	slot->ahb = NULL;
	AHardwareBuffer_Desc desc = {.width = width, .height = height, .layers = 1, .format = atl_surface->consumer_format, .usage = atl_surface->consumer_usage};
	int error = AHardwareBuffer_allocate(&desc, &slot->ahb);
	if (!error && !slot->ahb->dmabuf) {
		AHardwareBuffer_release(slot->ahb);
		error = -1;
	}
	if (error && (desc.format == 1 || desc.format == 2) /* RGBA, RGBX */) {
		/* without a render node the consumer gets a buffer in the CPU's memory, see consumer_read_back() */
		desc.usage = 0x33; /* AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | CPU_WRITE_OFTEN */
		error = AHardwareBuffer_allocate(&desc, &slot->ahb);
		if (!error)
			slot->ahb->desc.usage |= atl_surface->consumer_usage;
	}
	if (error) {
		fprintf(stderr, "eglSwapBuffers: no %dx%d buffer for the consumer\n", width, height);
		slot->ahb = NULL;
		return NULL;
	}
	EGLImage image = bionic_eglCreateImage(eglGetCurrentDisplay(), EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, (EGLClientBuffer)&slot->ahb->anwb, NULL);
	if (image == EGL_NO_IMAGE) {
		fprintf(stderr, "eglSwapBuffers: the consumer's buffer can't be rendered to (EGL error 0x%x)\n", eglGetError());
		AHardwareBuffer_release(slot->ahb);
		slot->ahb = NULL;
		return NULL;
	}
	if (!glEGLImageTargetTexture2DOES)
		glEGLImageTargetTexture2DOES = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
	GLint previous_texture;
	glGetIntegerv(GL_TEXTURE_BINDING_2D, &previous_texture);
	glGenTextures(1, &slot->gl_texture);
	glBindTexture(GL_TEXTURE_2D, slot->gl_texture);
	glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, image);
	glBindTexture(GL_TEXTURE_2D, previous_texture);
	bionic_eglDestroyImageKHR(eglGetCurrentDisplay(), image); /* the texture keeps the buffer */
	glGenFramebuffers(1, &slot->gl_framebuffer);
	glBindFramebuffer(GL_FRAMEBUFFER, slot->gl_framebuffer);
	glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, slot->gl_texture, 0);
	slot->width = width;
	slot->height = height;
	return slot;
}

/* a buffer in the CPU's memory (consumer_dequeue()) was drawn as a texture: its pixels go into the buffer */
static void consumer_read_back(struct consumer_slot *slot)
{
	void *pixels;
	if (slot->ahb->dmabuf || AHardwareBuffer_lock(slot->ahb, 0x30 /* AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN */, -1, NULL, &pixels))
		return;
	GLint row_length, alignment, pack_buffer;
	glGetIntegerv(GL_PACK_ROW_LENGTH, &row_length);
	glGetIntegerv(GL_PACK_ALIGNMENT, &alignment);
	glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack_buffer);
	glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
	glPixelStorei(GL_PACK_ROW_LENGTH, slot->ahb->strides[0] / 4);
	glPixelStorei(GL_PACK_ALIGNMENT, 4);
	glBindFramebuffer(GL_FRAMEBUFFER, slot->gl_framebuffer);
	glReadPixels(0, 0, slot->width, slot->height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
	glPixelStorei(GL_PACK_ROW_LENGTH, row_length);
	glPixelStorei(GL_PACK_ALIGNMENT, alignment);
	glBindBuffer(GL_PIXEL_PACK_BUFFER, pack_buffer);
	AHardwareBuffer_unlock(slot->ahb, NULL);
}

/* eglSwapBuffers() on a consumer's window: the frame goes into a buffer of the consumer, top row first as in
 * Android's window buffers (GL's origin is the bottom), and is queued with its timestamp (AOSP: the one of
 * eglPresentationTimeANDROID(), else the time of the swap, CLOCK_MONOTONIC). The consumer reads it on the CPU or in
 * another context, so the copy is finished first (no fence goes with the buffer). */
static EGLBoolean consumer_swap_buffers(ATLSurface *atl_surface)
{
	static void (*glBlitFramebuffer_)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);
	struct atl_surface_buffer *buffer = atl_surface->back_buffer;
	struct consumer_slot *slot = buffer ? consumer_dequeue(atl_surface, buffer->width, buffer->height) : NULL;
	int64_t timestamp = atl_surface->presentation_time >= 0 ? atl_surface->presentation_time : g_get_monotonic_time() * 1000;
	atl_surface->presentation_time = -1;
	if (slot) {
		if (!glBlitFramebuffer_)
			glBlitFramebuffer_ = (void *)eglGetProcAddress("glBlitFramebuffer");
		GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
		glDisable(GL_SCISSOR_TEST);
		glBindFramebuffer(0x8CA8 /* GL_READ_FRAMEBUFFER */, buffer->gl_framebuffer);
		glBindFramebuffer(0x8CA9 /* GL_DRAW_FRAMEBUFFER */, slot->gl_framebuffer);
		glBlitFramebuffer_(0, 0, buffer->width, buffer->height, 0, buffer->height, buffer->width, 0, GL_COLOR_BUFFER_BIT, GL_NEAREST);
		if (scissor)
			glEnable(GL_SCISSOR_TEST);
		glFinish();
		consumer_read_back(slot);
		AHardwareBuffer_acquire(slot->ahb); /* the reader takes over this reference */
		JNIEnv *env = ndk_jni_env();
		jobject reader = atl_surface->consumer->image_reader;
		(*env)->CallBooleanMethod(env, reader, (*env)->GetMethodID(env, (*env)->GetObjectClass(env, reader), "queueHardwareBuffer", "(JJII)Z"),
		                          (jlong)timestamp, _INTPTR(slot->ahb), (jint)slot->width, (jint)slot->height);
		ndk_jni_threw(env, "eglSwapBuffers");
	}
	fit_back_buffer(atl_surface, atl_surface->consumer);
	glBindFramebuffer(GL_FRAMEBUFFER, atl_surface->back_buffer ? atl_surface->back_buffer->gl_framebuffer : 0);
	return EGL_TRUE;
}

/* A buffer to draw the next frame into, NULL if there is none. The buffers come back when GTK lets go of their textures,
 * on the main thread, and it can keep more of them than the one on screen: the last frame, what a parent has recorded.
 * An app that draws only when something changes would then draw into nothing and never show what changed (Tux Paint). So
 * there are more buffers when needed. Only wait for a while: the main thread may be waiting for this one (GeckoView
 * pausing its compositor). */
static struct atl_surface_buffer *take_buffer(ATLSurface *atl_surface)
{
	struct atl_surface_buffer *buffer = g_async_queue_timeout_pop(atl_surface->unused_buffers, 50000); // 50ms
	for (int i = INITIAL_BUFFERS; i < NUM_BUFFERS && !buffer; i++) {
		if (atl_surface->buffers[i].gl_framebuffer)
			continue;
		GLint previous_texture;
		glGetIntegerv(GL_TEXTURE_BINDING_2D, &previous_texture);
		buffer = &atl_surface->buffers[i];
		buffer->surface = atl_surface;
		make_buffer(atl_surface, buffer);
		glBindTexture(GL_TEXTURE_2D, previous_texture);
	}
	return buffer ? buffer : g_async_queue_timeout_pop(atl_surface->unused_buffers, 50000);
}

EGLBoolean bionic_eglMakeCurrent(EGLDisplay display, EGLSurface draw, EGLSurface read, EGLContext context)
{
	if (getenv("ATL_DIRECT_EGL"))
		return eglMakeCurrent(display, draw, read, context);
	struct ANativeWindow *native_window = surface_native_window(draw);
	if (!native_window) {
		return eglMakeCurrent(display, draw, read, context);
	}
	EGLBoolean ret = eglMakeCurrent(display, NULL, NULL, context);
	/* Refused while the context is current in another thread, whose surface this one must not touch: it would take
	 * the buffers away from it until none is left (Tux Paint shows its progress from two threads) */
	if (!ret)
		return ret;
	table_insert(&draw_surface_hashtable, context, draw);
	table_insert(&read_surface_hashtable, context, read);
	ATLSurface *atl_surface = draw;
	if (!atl_surface->unused_buffers) {
		atl_surface->vsync = g_async_queue_new();
		g_async_queue_push(atl_surface->vsync, GINT_TO_POINTER(1));
		atl_surface->unused_buffers = g_async_queue_new();
		GLint previousTexture;
		glGetIntegerv(GL_TEXTURE_BINDING_2D, &previousTexture); // Save current binding
		if (atl_surface->renderbuffer_format) {
			GLint previous_renderbuffer;
			glGetIntegerv(GL_RENDERBUFFER_BINDING, &previous_renderbuffer);
			glGenRenderbuffers(1, &atl_surface->renderbuffer);
			glBindRenderbuffer(GL_RENDERBUFFER, atl_surface->renderbuffer);
			glRenderbufferStorage(GL_RENDERBUFFER, atl_surface->renderbuffer_format, atl_surface->width, atl_surface->height);
			glBindRenderbuffer(GL_RENDERBUFFER, previous_renderbuffer);
		}

		/* a consumer's window draws into one buffer, which eglSwapBuffers() copies into the consumer's buffers */
		for (int i = 0; i < (atl_surface->consumer ? 1 : INITIAL_BUFFERS); i++) {
			atl_surface->buffers[i].surface = atl_surface;
			make_buffer(atl_surface, &atl_surface->buffers[i]);
			if (atl_surface->remote)
				remote_buffer_share(atl_surface, i);
			if (atl_surface->consumer)
				atl_surface->back_buffer = &atl_surface->buffers[i];
			else
				g_async_queue_push(atl_surface->unused_buffers, &atl_surface->buffers[i]);
		}
		glBindTexture(GL_TEXTURE_2D, previousTexture);
		if (atl_surface->remote)
			ANativeWindow_remoteSetHandler(atl_surface->remote, remote_message, atl_surface);
	}
	if (!atl_surface->back_buffer && atl_surface->remote)
		atl_surface->back_buffer = remote_pop(atl_surface, atl_surface->unused_buffers, 100);
	else if (!atl_surface->back_buffer)
		atl_surface->back_buffer = take_buffer(atl_surface);
	fit_back_buffer(atl_surface, native_window);
	glBindFramebuffer(GL_FRAMEBUFFER, atl_surface->back_buffer ? atl_surface->back_buffer->gl_framebuffer : 0);
	/* GL: a context that is made current for the first time gets the size of its surface as viewport and scissor
	 * box. The host saw no surface and set them to nothing; Telegram's first page draws without setting its own */
	GLint box[4];
	glGetIntegerv(GL_VIEWPORT, box);
	if (!box[2] && !box[3])
		glViewport(0, 0, atl_surface->width, atl_surface->height);
	glGetIntegerv(GL_SCISSOR_BOX, box);
	if (!box[2] && !box[3])
		glScissor(0, 0, atl_surface->width, atl_surface->height);
	return ret;
}

/* runs on main thread */
static void destroy_texture(void *data)
{
	struct atl_surface_buffer *buffer = data;
	g_async_queue_push(buffer->surface->unused_buffers, buffer);
	g_object_unref(buffer->surface);
}

#define FRAME_SHOWN GINT_TO_POINTER(1) /* in ATLSurface.vsync */
static void frame_callback(SurfaceViewWidget *surface_view_widget)
{
	g_async_queue_push(surface_view_widget->frame_callback_data, FRAME_SHOWN);
}

/* eglSwapBuffers() waits until the main thread draws the last frame. On Android the wait is for the display, which goes
 * on without the app's main thread, and apps count on that: SDL2 holds a lock during eglSwapBuffers() that its main
 * thread takes for each touch, so that both would stand still until the wait gives up, in every frame in which the
 * pointer moves. So a main thread that has been in the app's code for input or for its surface for a while is no longer
 * waited for. Not one that is just busy: with software rendering it always is, and the game would draw for nothing.
 * The next wait makes up for the frame that was not waited for, so that there are no more frames than are shown. */
#define MAIN_THREAD_STUCK       500 /* us */
#define MAIN_THREAD_STUCK_AGAIN 2000
#define MAIN_THREAD_IN_APP GINT_TO_POINTER(2)
static _Atomic gint64 main_in_app_since; /* the main thread is in atl_main_thread_in_app() since then, or 0 */
static GMutex frame_waiters_lock;
static GSList *frame_waiters; /* the vsync queues */
static GSList *shown_surfaces; /* the main thread's: those that have shown a frame */
static gboolean queue_texture(gpointer data);

/* A frame goes to its widget in an idle callback. When input comes first, or the window's next frame begins, it goes
 * there right away, or the next one would replace it. */
void atl_show_frames(void)
{
	for (GSList *item = shown_surfaces, *next; item; item = next) {
		ATLSurface *atl_surface = item->data;
		next = item->next;
		if (atl_surface->destroyed) {
			shown_surfaces = g_slist_delete_link(shown_surfaces, item);
			g_object_unref(atl_surface);
		} else if (g_atomic_pointer_get(&atl_surface->front_buffer) && !atl_surface->surface_view_widget->frame_callback) {
			queue_texture(g_object_ref(atl_surface));
		}
	}
}

void atl_main_thread_in_app(bool in_app)
{
	static int depth; /* the main thread's only */
	if (in_app ? depth++ : --depth)
		return;
	if (!in_app) {
		atomic_store(&main_in_app_since, 0);
		return;
	}
	atl_show_frames();
	atomic_store(&main_in_app_since, g_get_monotonic_time());
	g_mutex_lock(&frame_waiters_lock);
	for (GSList *waiter = frame_waiters; waiter; waiter = waiter->next)
		g_async_queue_push(waiter->data, MAIN_THREAD_IN_APP);
	g_mutex_unlock(&frame_waiters_lock);
	frame_stream_main_thread_in_app();
}

int64_t atl_main_thread_in_app_since(void)
{
	return atomic_load(&main_in_app_since);
}

static void wait_for_frame(ATLSurface *atl_surface)
{
	GAsyncQueue *queue = atl_surface->vsync;
	const gint64 end = g_get_monotonic_time() + 50000;
	g_mutex_lock(&frame_waiters_lock);
	frame_waiters = g_slist_prepend(frame_waiters, queue);
	g_mutex_unlock(&frame_waiters_lock);
	for (;;) {
		gint64 in_app_since = atomic_load(&main_in_app_since), now = g_get_monotonic_time();
		gint64 until = in_app_since ? MIN(end, in_app_since + (atl_surface->frame_early ? MAIN_THREAD_STUCK_AGAIN : MAIN_THREAD_STUCK)) : end;
		gpointer item = until > now ? g_async_queue_timeout_pop(queue, until - now) : g_async_queue_try_pop(queue);
		if (item == FRAME_SHOWN) {
			if (!atl_surface->frame_early)
				break;
			atl_surface->frame_early = FALSE; /* that was the one not waited for */
		} else if (!item && g_get_monotonic_time() >= end) {
			atl_surface->frame_early = FALSE;
			break;
		} else if (!item && in_app_since && in_app_since == atomic_load(&main_in_app_since)) {
			atl_surface->frame_early = TRUE;
			break;
		}
	}
	g_mutex_lock(&frame_waiters_lock);
	frame_waiters = g_slist_remove(frame_waiters, queue);
	g_mutex_unlock(&frame_waiters_lock);
}

static gboolean queue_texture(gpointer data)
{
	static PFNGLEGLIMAGETARGETTEXTURE2DOESPROC glEGLImageTargetTexture2DOES = NULL;
	ATLSurface *atl_surface = data;
	g_mutex_lock(&egl_image_lock);
	if (atl_surface->destroyed) {
		g_mutex_unlock(&egl_image_lock);
		g_object_unref(atl_surface);
		return G_SOURCE_REMOVE;
	}
	struct atl_surface_buffer *buffer = g_atomic_pointer_exchange(&atl_surface->front_buffer, NULL);
	if (!buffer) { // an earlier call already showed it (see bionic_eglSwapBuffers())
		g_mutex_unlock(&egl_image_lock);
		g_object_unref(atl_surface);
		return G_SOURCE_REMOVE;
	}
	if (!buffer->texture_builder) {
		GLuint texture_id;
		GdkGLContext *gtk_gl_context = gdk_surface_create_gl_context(gtk_native_get_surface(gtk_widget_get_native(GTK_WIDGET(atl_surface->surface_view_widget))), NULL);
		gdk_gl_context_make_current(gtk_gl_context);
		glGenTextures(1, &texture_id);
		glBindTexture(GL_TEXTURE_2D, texture_id);
		if (!glEGLImageTargetTexture2DOES)
			glEGLImageTargetTexture2DOES = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
		glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, buffer->egl_image);
		glBindTexture(GL_TEXTURE_2D, 0);
		eglDestroyImage(eglGetCurrentDisplay(), buffer->egl_image);
		buffer->egl_image = NULL;
		buffer->texture_builder = gdk_gl_texture_builder_new();
		gdk_gl_texture_builder_set_context(buffer->texture_builder, gtk_gl_context);
		gdk_gl_texture_builder_set_id(buffer->texture_builder, texture_id);
		gdk_gl_texture_builder_set_format(buffer->texture_builder, GDK_MEMORY_R8G8B8A8_PREMULTIPLIED);
		gdk_gl_texture_builder_set_width(buffer->texture_builder, buffer->width);
		gdk_gl_texture_builder_set_height(buffer->texture_builder, buffer->height);
		gdk_gl_context_clear_current();
	}
	g_mutex_unlock(&egl_image_lock);
	if (!g_slist_find(shown_surfaces, atl_surface))
		shown_surfaces = g_slist_prepend(shown_surfaces, g_object_ref(atl_surface));
	/* the frame that this one replaces is not shown any more. Not in general: a window that is not drawn at all, as a
	 * minimized one, is to slow the app down */
	if (atl_surface->frame_early && atl_surface->surface_view_widget->frame_callback == frame_callback && atl_surface->surface_view_widget->frame_callback_data == atl_surface->vsync)
		frame_callback(atl_surface->surface_view_widget);
	atl_surface->surface_view_widget->frame_callback_data = atl_surface->vsync;
	atl_surface->surface_view_widget->frame_callback = frame_callback;
	surface_view_widget_set_texture(atl_surface->surface_view_widget, gdk_gl_texture_builder_build(buffer->texture_builder, destroy_texture, buffer), TRUE);
	// atl_surface reference will be dropped in destroy_texture
	return G_SOURCE_REMOVE;
}

EGLBoolean bionic_eglSwapBuffers(EGLDisplay display, EGLSurface surface)
{
	/* EGL: on a pbuffer eglSwapBuffers has no effect. The window surface standing in for it would wait
	 * forever for a frame callback of its never shown wl_surface (OsmAnd's GLThread drew one frame) */
	if (table_lookup(&wayland_pbuffers, surface))
		return EGL_TRUE;
	if (getenv("ATL_DIRECT_EGL"))
		return eglSwapBuffers(display, surface);
	struct ANativeWindow *native_window = surface_native_window(surface);
	if (!native_window) {
		return eglSwapBuffers(display, surface);
	}
	ATLSurface *atl_surface = surface;
	/* EGL_BAD_SURFACE when the surface is not the one this thread draws into */
	if (bionic_eglGetCurrentSurface(EGL_DRAW) != surface)
		return eglSwapBuffers(display, EGL_NO_SURFACE);

	if (atl_surface->remote)
		return remote_swap_buffers(atl_surface);
	if (atl_surface->consumer)
		return consumer_swap_buffers(atl_surface);

	glFlush();
	if (atl_surface->back_buffer) {
		wait_for_frame(atl_surface);
		/* A frame that the main thread did not get to show yet is replaced, and its buffer is free again. Each buffer
		 * is shown once: one that came back twice would be drawn into, or made again, while GTK reads it */
		struct atl_surface_buffer *skipped = g_atomic_pointer_exchange(&atl_surface->front_buffer, atl_surface->back_buffer);
		if (skipped) {
			g_async_queue_push(atl_surface->unused_buffers, skipped);
			atl_surface->frame_early = FALSE; /* nothing to make up for, it is never shown */
		}
		atl_surface->back_buffer = NULL;
		g_idle_add_full(G_PRIORITY_HIGH_IDLE + 20, queue_texture, g_object_ref(atl_surface), NULL);
	}
	atl_surface->back_buffer = take_buffer(atl_surface);
	fit_back_buffer(atl_surface, native_window);
	if (atl_surface->back_buffer)
		glBindFramebuffer(GL_FRAMEBUFFER, atl_surface->back_buffer->gl_framebuffer);
	else
		glBindFramebuffer(GL_FRAMEBUFFER, 0);

	return EGL_TRUE;
}

EGLBoolean bionic_eglQuerySurface(EGLDisplay display, EGLSurface surface, EGLint attribute, EGLint *value)
{
	if (getenv("ATL_DIRECT_EGL"))
		return eglQuerySurface(display, surface, attribute, value);
	struct ANativeWindow *native_window = surface_native_window(surface);
	if (!native_window)
		return eglQuerySurface(display, surface, attribute, value);
	if (attribute == EGL_WIDTH) {
		*value = ((ATLSurface *)surface)->width; // the size of its buffers, as on the window of another process
	} else if (attribute == EGL_HEIGHT) {
		*value = ((ATLSurface *)surface)->height;
	} else if (attribute == 0x313D /* EGL_BUFFER_AGE_EXT */) {
		/* the back buffer's contents are not kept for the app: it redraws everything */
		*value = 0;
	} else {
		printf("bionic_eglQuerySurface(%p, %p, %d, %p): attribute not implemented\n", display, surface, attribute, value);
		return eglQuerySurface(display, surface, attribute, value);
	}
	return EGL_TRUE;
}

EGLSurface bionic_eglGetCurrentSurface(EGLint readdraw)
{
	if (getenv("ATL_DIRECT_EGL"))
		return eglGetCurrentSurface(readdraw);
	EGLContext current_context = eglGetCurrentContext();
	if (readdraw == EGL_READ)
		return table_lookup(&read_surface_hashtable, current_context);
	else if (readdraw == EGL_DRAW)
		return table_lookup(&draw_surface_hashtable, current_context);

	return NULL;
}

void bionic_glBindFramebuffer(GLenum target, GLuint framebuffer)
{
	if (getenv("ATL_DIRECT_EGL") || framebuffer != 0)
		return glBindFramebuffer(target, framebuffer);
	ATLSurface *atl_surface = table_lookup(&draw_surface_hashtable, eglGetCurrentContext());
	return glBindFramebuffer(target, atl_surface && atl_surface->back_buffer ? atl_surface->back_buffer->gl_framebuffer : 0);
}

/* The framebuffer 0 of the app is the back buffer's framebuffer object (bionic_glBindFramebuffer()). The app must
 * not get to know that one's name: SuperTuxKart asks for the bound one at its start and binds it for each frame, but
 * the buffers change with each eglSwapBuffers(). It also may name parts of framebuffer 0 (GL_BACK, GL_COLOR), which
 * GL refuses for an object. */
#ifndef GL_DRAW_FRAMEBUFFER
	#define GL_READ_FRAMEBUFFER 0x8CA8
	#define GL_DRAW_FRAMEBUFFER 0x8CA9
#endif
#define DRAW_FRAMEBUFFER_BINDING 0x8CA6 /* also GL_FRAMEBUFFER_BINDING */
#define READ_FRAMEBUFFER_BINDING 0x8CAA

/* the name of the object that stands for framebuffer 0 in the current context, 0 without one */
static GLuint default_framebuffer(void)
{
	if (getenv("ATL_DIRECT_EGL"))
		return 0;
	ATLSurface *atl_surface = table_lookup(&draw_surface_hashtable, eglGetCurrentContext());
	return atl_surface && atl_surface->back_buffer ? atl_surface->back_buffer->gl_framebuffer : 0;
}

void bionic_glGetIntegerv(GLenum pname, GLint *data)
{
	glGetIntegerv(pname, data);
	if ((pname == DRAW_FRAMEBUFFER_BINDING || pname == READ_FRAMEBUFFER_BINDING) && *data && *data == default_framebuffer())
		*data = 0;
}

/* Reading the pixel below in a shader (GL_EXT_shader_framebuffer_fetch) gave Flutter a black one on Mesa's software
 * renderer, though the same shader is right in a program of its own; the cause is not known. Apps have to do without it
 * on many phones, and then copy the picture. */
#define FETCH "GL_EXT_shader_framebuffer_fetch"

const GLubyte *bionic_glGetString(GLenum name)
{
	const char *all = (const char *)glGetString(name);
	if (!all || name != GL_EXTENSIONS || !strstr(all, FETCH))
		return (const GLubyte *)all;
	g_autoptr(GString) shown = g_string_new(NULL);
	g_auto(GStrv) names = g_strsplit(all, " ", -1);
	for (char **n = names; *n; n++) {
		if (**n && !g_str_has_prefix(*n, FETCH))
			g_string_append_printf(shown, "%s ", *n);
	}
	return (const GLubyte *)g_intern_string(shown->str); // the app keeps the address
}

const GLubyte *bionic_glGetStringi(GLenum name, GLuint index)
{
	static const GLubyte *(*real)(GLenum, GLuint);
	if (!real)
		real = (__typeof__(real))eglGetProcAddress("glGetStringi");
	const GLubyte *one = real(name, index);
	/* the number of extensions stays: another name, which every driver here has, stands in its place */
	return one && name == GL_EXTENSIONS && g_str_has_prefix((const char *)one, FETCH) ? (const GLubyte *)"GL_OES_element_index_uint" : one;
}

static bool default_framebuffer_bound(GLenum target)
{
	GLint bound = 0;
	glGetIntegerv(target == GL_READ_FRAMEBUFFER ? READ_FRAMEBUFFER_BINDING : DRAW_FRAMEBUFFER_BINDING, &bound);
	return bound && bound == default_framebuffer();
}

static GLenum attachment_of(GLenum part)
{
	switch (part) {
		case GL_BACK:
		case GL_COLOR:
			return GL_COLOR_ATTACHMENT0;
		case GL_DEPTH:
			return GL_DEPTH_ATTACHMENT;
		case GL_STENCIL:
			return GL_STENCIL_ATTACHMENT;
		default:
			return part;
	}
}

#define MAX_PARTS 8
#define PARTS(target, count, parts) \
	GLenum changed[MAX_PARTS]; \
	if (count > 0 && count <= MAX_PARTS && default_framebuffer_bound(target)) { \
		for (int i = 0; i < count; i++) \
			changed[i] = attachment_of(parts[i]); \
		parts = changed; \
	}
#define REAL(name) \
	static __typeof__(&bionic_##name) real; \
	if (!real) \
		real = (__typeof__(&bionic_##name))eglGetProcAddress(#name);

void bionic_glDrawBuffers(GLsizei n, const GLenum *buffers)
{
	REAL(glDrawBuffers)
	PARTS(GL_DRAW_FRAMEBUFFER, n, buffers)
	real(n, buffers);
}

void bionic_glDrawBuffersEXT(GLsizei n, const GLenum *buffers)
{
	REAL(glDrawBuffersEXT)
	PARTS(GL_DRAW_FRAMEBUFFER, n, buffers)
	real(n, buffers);
}

void bionic_glReadBuffer(GLenum source)
{
	REAL(glReadBuffer)
	real(source == GL_BACK && default_framebuffer_bound(GL_READ_FRAMEBUFFER) ? GL_COLOR_ATTACHMENT0 : source);
}

void bionic_glInvalidateFramebuffer(GLenum target, GLsizei n, const GLenum *attachments)
{
	REAL(glInvalidateFramebuffer)
	PARTS(target, n, attachments)
	real(target, n, attachments);
}

void bionic_glInvalidateSubFramebuffer(GLenum target, GLsizei n, const GLenum *attachments, GLint x, GLint y, GLsizei width, GLsizei height)
{
	REAL(glInvalidateSubFramebuffer)
	PARTS(target, n, attachments)
	real(target, n, attachments, x, y, width, height);
}

void bionic_glDiscardFramebufferEXT(GLenum target, GLsizei n, const GLenum *attachments)
{
	REAL(glDiscardFramebufferEXT)
	PARTS(target, n, attachments)
	real(target, n, attachments);
}

void bionic_glGetFramebufferAttachmentParameteriv(GLenum target, GLenum attachment, GLenum pname, GLint *params)
{
	glGetFramebufferAttachmentParameteriv(target, default_framebuffer_bound(target) ? attachment_of(attachment) : attachment, pname, params);
}

static void *framebuffer_function(const char *name)
{
	static const struct {
		const char *name;
		void *function;
	} functions[] = {
		{"glBindFramebuffer", bionic_glBindFramebuffer},
		{"glGetIntegerv", bionic_glGetIntegerv},
		{"glGetString", bionic_glGetString},
		{"glGetStringi", bionic_glGetStringi},
		{"glDrawBuffers", bionic_glDrawBuffers},
		{"glDrawBuffersEXT", bionic_glDrawBuffersEXT},
		{"glReadBuffer", bionic_glReadBuffer},
		{"glInvalidateFramebuffer", bionic_glInvalidateFramebuffer},
		{"glInvalidateSubFramebuffer", bionic_glInvalidateSubFramebuffer},
		{"glDiscardFramebufferEXT", bionic_glDiscardFramebufferEXT},
		{"glGetFramebufferAttachmentParameteriv", bionic_glGetFramebufferAttachmentParameteriv},
	};
	for (int i = 0; i < G_N_ELEMENTS(functions); i++)
		if (!strcmp(name, functions[i].name) && eglGetProcAddress(name))
			return functions[i].function;
	return NULL;
}
