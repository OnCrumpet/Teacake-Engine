#ifndef MINIKIN_PANGO_H
#define MINIKIN_PANGO_H

/* Android's text measuring and line breaking (external/minikin) on top of Pango's fonts and HarfBuzz */

#include <gtk/gtk.h>
#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

#include "../graphics/AndroidPaint.h"

/* Paint.BIDI_* */
enum {
	ATL_BIDI_LTR = 0,
	ATL_BIDI_RTL = 1,
	ATL_BIDI_DEFAULT_LTR = 2,
	ATL_BIDI_DEFAULT_RTL = 3,
	ATL_BIDI_FORCE_LTR = 4,
	ATL_BIDI_FORCE_RTL = 5,
};

/* text[start, end) in its context text[0, len), laid out with Android's bidi flag (Paint.BIDI_*): the advance of each
 * char into advances[0, end - start) if given, the glyphs (struct android_shaped_glyph) into glyphs if given; returns the
 * total advance */
float atl_minikin_shape(struct AndroidPaint *paint, const jchar *text, int len, int start, int end, int bidi,
                        float *advances, GArray *glyphs);

/* the same text drawn with its origin on the baseline at x, y (moved by the paint's alignment), on a snapshot or with
 * cairo; the caller takes care of the color filter, and with cairo of the shadow */
void atl_minikin_draw(GtkSnapshot *snapshot, cairo_t *cr, struct AndroidPaint *paint, const jchar *text, int len,
                      int start, int end, int bidi, float x, float y);

#ifdef __cplusplus
}

#include "minikin/Layout.h"
#include "minikin/MinikinPaint.h"

minikin::MinikinPaint atl_minikin_paint(struct AndroidPaint *paint);
#endif

#endif
