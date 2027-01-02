#pragma once
#include "pango/pango-layout.h"
#include <gdk/gdk.h>
#include <gsk/gsk.h>
#include <gtk/gtk.h>
#include <jni.h>
#include <pango/pango.h>

/* of util.h, which needs a header that is made from the Java code; the text library is built without it */
gboolean atl_draws_with_cairo(void);

/* a color filter as the 4x5 matrix of an android.graphics.ColorMatrix (ColorFilter.toMatrix()), for GSK. graphene
 * multiplies a row vector from the left: the rows of the Android matrix are columns there. */
static inline void color_filter_from_matrix(const float m[20], graphene_matrix_t *color_matrix, graphene_vec4_t *color_offset)
{
	float values[16];
	for (int out = 0; out < 4; out++)
		for (int in = 0; in < 4; in++)
			values[in * 4 + out] = m[out * 5 + in];
	graphene_matrix_init_from_float(color_matrix, values);
	graphene_vec4_init(color_offset, m[4] / 255.f, m[9] / 255.f, m[14] / 255.f, m[19] / 255.f);
}

/* whether the filter gives everything one color and keeps its transparency, as tints do (PorterDuff SRC_IN) */
static inline bool color_filter_is_tint(const graphene_matrix_t *color_matrix, const graphene_vec4_t *color_offset, GdkRGBA *tint)
{
	for (int in = 0; in < 4; in++)
		for (int out = 0; out < 4; out++)
			if ((in != 3 || out != 3) && graphene_matrix_get_value(color_matrix, in, out) != 0)
				return false;
	if (graphene_vec4_get_w(color_offset) != 0)
		return false;
	*tint = (GdkRGBA){CLAMP(graphene_vec4_get_x(color_offset), 0, 1), CLAMP(graphene_vec4_get_y(color_offset), 0, 1),
	                  CLAMP(graphene_vec4_get_z(color_offset), 0, 1), CLAMP(graphene_matrix_get_value(color_matrix, 3, 3), 0, 1)};
	return true;
}

/* GTK's cairo renderer calculates a color matrix slowly, pixel by pixel: the tints of the icons and switches of a page
 * took a third of the time while it scrolled. Where it draws, a tint is a color behind the picture as its mask.
 * color_filter_push() gives what color_filter_pop() needs; bounds: around all that was drawn in between. */
static inline bool color_filter_push(GtkSnapshot *snapshot, const graphene_matrix_t *color_matrix, const graphene_vec4_t *color_offset)
{
	GdkRGBA tint;
	bool mask = atl_draws_with_cairo() && color_filter_is_tint(color_matrix, color_offset, &tint);
	if (mask)
		gtk_snapshot_push_mask(snapshot, GSK_MASK_MODE_ALPHA);
	else
		gtk_snapshot_push_color_matrix(snapshot, color_matrix, color_offset);
	return mask;
}

static inline void color_filter_pop(GtkSnapshot *snapshot, const graphene_matrix_t *color_matrix, const graphene_vec4_t *color_offset, bool mask, const graphene_rect_t *bounds)
{
	gtk_snapshot_pop(snapshot);
	if (!mask)
		return;
	GdkRGBA tint;
	color_filter_is_tint(color_matrix, color_offset, &tint);
	gtk_snapshot_append_color(snapshot, &tint, bounds);
	gtk_snapshot_pop(snapshot);
}

void atl_font_padding(PangoFont *font, float *top, float *bottom);

struct AndroidPaint {
	GdkRGBA color;
	GskStroke *gsk_stroke;
	PangoFontDescription *font;
	PangoAlignment alignment;
	graphene_matrix_t color_matrix;
	graphene_vec4_t color_offset;
	float letter_spacing; /* in em, Paint.setLetterSpacing */
	float word_spacing; /* in pixels, Paint.setWordSpacing */
	uint8_t start_hyphen_edit; /* Paint.setStartHyphenEdit, minikin::StartHyphenEdit */
	uint8_t end_hyphen_edit; /* Paint.setEndHyphenEdit, minikin::EndHyphenEdit */
	float text_skew_x; /* Paint.setTextSkewX */
	float shadow_radius; /* Paint.setShadowLayer, no shadow for <= 0 */
	float shadow_dx;
	float shadow_dy;
	GdkRGBA shadow_color;
	bool is_fill : 1;
	bool is_stroke : 1;
	bool use_color_filter : 1;
	bool underline : 1; /* Paint.UNDERLINE_TEXT_FLAG */
	bool strike_thru : 1; /* Paint.STRIKE_THRU_TEXT_FLAG */
	bool fake_bold : 1; /* Paint.FAKE_BOLD_TEXT_FLAG */
	bool hinting : 1; /* Paint.setHinting(), HINTING_ON by default */
	bool font_hinted : 1; /* android_paint_pango_context(): the font of hinted_font hints itself */
	bool hairline : 1; /* Paint.setStrokeWidth(0): one device pixel wide (gsk_stroke has width 1) */
	PangoFontDescription *hinted_font; /* the font description font_hinted was found for, NULL: none yet */
};

/* android_graphics_Paint.c */
void android_paint_apply_text_decoration(PangoLayout *layout, struct AndroidPaint *paint);
PangoContext *android_paint_pango_context(struct AndroidPaint *paint, const PangoFontDescription *desc);
bool android_paint_push_shadow(GtkSnapshot *snapshot, struct AndroidPaint *paint);
void android_paint_append_layout(GtkSnapshot *snapshot, PangoLayout *layout, struct AndroidPaint *paint);
void android_paint_append_glyphs(GtkSnapshot *snapshot, PangoFont *font, PangoGlyphString *glyphs, const graphene_point_t *origin, struct AndroidPaint *paint);
void android_paint_add_layout_outline(GskPathBuilder *builder, PangoLayout *layout, float x, float y);
void android_paint_add_glyphs_outline(GskPathBuilder *builder, PangoFont *font, PangoGlyphString *glyphs, float x, float y);
/* the same with cairo (CairoCanvas): the layout's top left corner at the origin, the glyphs' origin at x, y */
void android_paint_draw_layout_cairo(cairo_t *cr, PangoLayout *layout, struct AndroidPaint *paint);
void android_paint_draw_glyphs_cairo(cairo_t *cr, PangoFont *font, PangoGlyphString *glyphs, float x, float y, struct AndroidPaint *paint);

/* android_graphics_Path.c: adds the outline of the stroke of src (width 0: only the dashes of src) to dst, and src
 * itself for add_fill (Paint.getFillPath) */
void android_path_add_stroke(GskPathBuilder *dst, GskPath *src, const GskStroke *stroke, float width, float miter_limit, bool add_fill);

/* one glyph of a shaped run: its id in font (a reference the caller drops), its origin relative to the run's */
struct android_shaped_glyph {
	PangoGlyph id;
	float x;
	float y;
	PangoFont *font;
};
/* shapes text[0, len) (the context) and lays out the chars [start, end) of it in visual order: the advance of every
 * char of [start, end) into advances (may be NULL), the glyphs of [start, end) into glyphs_out (may be
 * NULL), the total advance of [start, end) into total */
void android_paint_shape_run(struct AndroidPaint *paint, const jchar *text, int len, int start, int end, bool rtl,
                             float *advances, GArray *glyphs_out, float *total);

/* a line of text (Java's UTF-16) laid out with the paint's font, letter spacing and, for decorated, its underline and
 * strike through, for Canvas.drawText(). It can come from a cache: a new reference, not to be changed. */
PangoLayout *android_paint_text_layout(struct AndroidPaint *paint, PangoContext *context, JNIEnv *env, jstring text, bool decorated);

/* Paint.setLetterSpacing as a Pango attribute over the whole text (Pango wants absolute units) */
static inline void android_paint_apply_letter_spacing(PangoLayout *layout, struct AndroidPaint *paint)
{
	if (paint->letter_spacing == 0.f)
		return;
	PangoAttrList *attrs = pango_attr_list_new();
	pango_attr_list_insert(attrs, pango_attr_letter_spacing_new(paint->letter_spacing * pango_font_description_get_size(paint->font)));
	pango_layout_set_attributes(layout, attrs);
	pango_attr_list_unref(attrs);
}

/* android_atl_CairoCanvas.c: the pattern of a RadialGradient from the start circle to the end circle */
cairo_pattern_t *android_radial_pattern(JNIEnv *env, float start_x, float start_y, float start_radius, float end_x, float end_y, float end_radius, jintArray colors, jfloatArray positions, int tile_mode);
/* transparent stops of a gradient with the color of their neighbors; takes stops, returns new ones */
GskColorStop *android_transparent_stops(GskColorStop *stops, int *n_stops);
