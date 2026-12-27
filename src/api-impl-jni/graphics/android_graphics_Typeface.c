#include <fontconfig/fontconfig.h>
#include <fontconfig/fcfreetype.h>
#include <gtk/gtk.h>
#include <pango/pangofc-fontmap.h>
#include <pthread.h>
#include <time.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_graphics_Typeface.h"

extern GtkWidget *window;
extern pthread_t atl_main_thread; // android_os_MessageQueue.c

/* fontconfig is not thread-safe for changes: the configuration is shared by every font map, and Pango
 * matches in threads of its own ("[pango] fontconfig") while the main thread prepares its work. An app font
 * is therefore added on the main thread only, once per file, and the main thread's font map told then; those of the
 * other threads look at the number of added fonts (atl_pango_context()). */
static GMutex app_fonts_lock;
static GCond app_fonts_cond;
static GHashTable *app_fonts; /* path of a font file -> whether it is added already */
int atl_app_fonts_added;

/* The desktop may have another version of the app's font with other widths (Inter, in Bold Wallet), and which of the
 * two a text gets is chance: the app's fonts go by family names of their own. */
#define APP_FAMILY "app "

static void name_app_font(const char *path)
{
	FcFontSet *fonts = FcConfigGetFonts(FcConfigGetCurrent(), FcSetApplication);
	for (int i = fonts ? fonts->nfont - 1 : -1; i >= 0; i--) {
		FcChar8 *file, *family;
		if (FcPatternGetString(fonts->fonts[i], FC_FILE, 0, &file) != FcResultMatch || strcmp((const char *)file, path)
		    || FcPatternGetString(fonts->fonts[i], FC_FAMILY, 0, &family) != FcResultMatch)
			continue;
		char *name = g_strconcat(APP_FAMILY, (const char *)family, NULL);
		FcPatternDel(fonts->fonts[i], FC_FAMILY);
		FcPatternDel(fonts->fonts[i], FC_FAMILYLANG);
		FcPatternAddString(fonts->fonts[i], FC_FAMILY, (const FcChar8 *)name);
		g_free(name);
	}
}

static gboolean add_app_font(gpointer path)
{
	FcConfigAppFontAddFile(FcConfigGetCurrent(), path);
	name_app_font(path);
	PangoFontMap *font_map = pango_cairo_font_map_get_default();
	if (PANGO_IS_FC_FONT_MAP(font_map))
		pango_fc_font_map_config_changed(PANGO_FC_FONT_MAP(font_map));
	g_atomic_int_inc(&atl_app_fonts_added);
	g_mutex_lock(&app_fonts_lock);
	g_hash_table_replace(app_fonts, path, GINT_TO_POINTER(TRUE));
	g_cond_broadcast(&app_fonts_cond);
	g_mutex_unlock(&app_fonts_lock);
	return G_SOURCE_REMOVE;
}

static gint64 cpu_time(clockid_t clock)
{
	struct timespec time;
	return clock_gettime(clock, &time) ? 0 : time.tv_sec * G_USEC_PER_SEC + time.tv_nsec / 1000;
}

/* Text that a worker thread lays out right after this (React Native) keeps the size of another font for good if the
 * font is not added yet. The main thread adds it as soon as it is through with what it does, which may take a while
 * when an app starts for the first time; but it may also be waiting for this very thread, and then it uses no
 * processor time. Called with the lock. */
static void wait_for_app_font(const char *path)
{
	clockid_t main_clock;
	gint64 end = g_get_monotonic_time() + 5 * G_TIME_SPAN_SECOND;
	gboolean known = atl_main_thread && !pthread_getcpuclockid(atl_main_thread, &main_clock);

	while (!g_hash_table_lookup(app_fonts, path) && g_get_monotonic_time() < end) {
		gint64 used = known ? cpu_time(main_clock) : 0;
		gint64 slice = g_get_monotonic_time() + 200 * G_TIME_SPAN_MILLISECOND;

		while (!g_hash_table_lookup(app_fonts, path) && g_cond_wait_until(&app_fonts_cond, &app_fonts_lock, slice))
			;
		if (!known || cpu_time(main_clock) - used < 5 * G_TIME_SPAN_MILLISECOND)
			return;
	}
}

/* Makes a font file of the app known to fontconfig, and so to Pango, and returns its family name.
 * style[0] gets the OpenType weight and style[1] 1 for an italic font. */
JNIEXPORT jstring JNICALL Java_android_graphics_Typeface_native_1register_1font(JNIEnv *env, jclass clazz, jstring path_jstr, jintArray style)
{
	const char *path = (*env)->GetStringUTFChars(env, path_jstr, NULL);
	int count = 0;
	FcPattern *pattern = FcFreeTypeQuery((const FcChar8 *)path, 0, NULL, &count);
	jstring family = NULL;
	if (pattern) {
		FcChar8 *name = NULL;
		int fc_weight = FC_WEIGHT_REGULAR;
		int fc_slant = FC_SLANT_ROMAN;
		FcPatternGetString(pattern, FC_FAMILY, 0, &name);
		FcPatternGetInteger(pattern, FC_WEIGHT, 0, &fc_weight);
		FcPatternGetInteger(pattern, FC_SLANT, 0, &fc_slant);
		jint values[2] = {FcWeightToOpenType(fc_weight), fc_slant != FC_SLANT_ROMAN};
		(*env)->SetIntArrayRegion(env, style, 0, 2, values);
		if (name) {
			char *app_name = g_strconcat(APP_FAMILY, (const char *)name, NULL);
			family = (*env)->NewStringUTF(env, app_name);
			g_free(app_name);
		}
		g_mutex_lock(&app_fonts_lock);
		if (!app_fonts)
			app_fonts = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, NULL);
		if (!g_hash_table_contains(app_fonts, path)) {
			g_hash_table_insert(app_fonts, g_strdup(path), GINT_TO_POINTER(FALSE));
			g_mutex_unlock(&app_fonts_lock);
			g_main_context_invoke(NULL, add_app_font, g_strdup(path));
			g_mutex_lock(&app_fonts_lock);
		}
		wait_for_app_font(path);
		g_mutex_unlock(&app_fonts_lock);
		FcPatternDestroy(pattern);
	}
	(*env)->ReleaseStringUTFChars(env, path_jstr, path);
	return family;
}
