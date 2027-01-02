#include <gtk/gtk.h>
#include <pango/pango.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_text_Layout.h"
#include "../graphics/AndroidPaint.h"

/* Up to Android 10 text had whole widths, so apps that round the place of a text on both sides (React Native, which
 * rounds widths up from Android 11 on) made it up to a pixel too narrow without a line break: an app that is told
 * such a version gets that pixel (Easy Ear's "Repeat"). */
int atl_text_slack(void)
{
	static int slack = -1;
	if (slack == -1) {
		JNIEnv *env = get_jni_env();
		jclass version = (*env)->FindClass(env, "android/os/Build$VERSION");
		slack = (*env)->GetStaticIntField(env, version, _STATIC_FIELD_ID(version, "SDK_INT", "I")) < 30;
		(*env)->DeleteLocalRef(env, version);
	}
	return slack;
}

/* Pango's width for a width in pixels */
static int line_width(float width)
{
	return width * PANGO_SCALE + (atl_text_slack() ? PANGO_SCALE - 1 : 0);
}

JNIEXPORT jlong JNICALL Java_android_text_Layout_native_1constructor(JNIEnv *env, jobject object, jstring text, jlong paint, jint width)
{
	struct AndroidPaint *android_paint = _PTR(paint);
	PangoLayout *layout = pango_layout_new(android_paint_pango_context(android_paint, android_paint->font));
	pango_layout_set_font_description(layout, android_paint->font);
	android_paint_apply_letter_spacing(layout, android_paint);
	/* real UTF-8: GetStringUTFChars would give surrogate pairs of emoji as two 3-byte sequences (CESU-8), which Pango rejects */
	const jchar *chars = (*env)->GetStringChars(env, text, NULL);
	gchar *str = g_utf16_to_utf8((const gunichar2 *)chars, (*env)->GetStringLength(env, text), NULL, NULL, NULL);
	(*env)->ReleaseStringChars(env, text, chars);
	pango_layout_set_text(layout, str ? str : "", -1);
	g_free(str);
	android_paint_apply_text_decoration(layout, android_paint);
	pango_layout_set_wrap(layout, PANGO_WRAP_WORD_CHAR); // Android breaks a word that is wider than the layout
	pango_layout_set_width(layout, width == -1 ? -1 : line_width(width));
	return _INTPTR(layout);
}

/* the byte offset in the UTF-8 text of an offset in UTF-16 units */
static guint utf16_to_byte_offset(const char *text, int offset)
{
	const char *p = text;
	while (*p && offset > 0) {
		offset -= g_utf8_get_char(p) > 0xFFFF ? 2 : 1;
		p = g_utf8_next_char(p);
	}
	return p - text;
}

/* the offset in UTF-16 units of a byte offset in the UTF-8 text (Pango indexes in bytes, Java in UTF-16 units) */
static jint byte_to_utf16_offset(const char *text, int byte_index)
{
	const char *p = text, *end = text + byte_index;
	jint offset = 0;
	while (*p && p < end) {
		offset += g_utf8_get_char(p) > 0xFFFF ? 2 : 1;
		p = g_utf8_next_char(p);
	}
	return offset;
}

static guint16 color_channel(jint argb, int shift)
{
	return ((argb >> shift) & 0xFF) * 0x101;
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1add_1attribute(JNIEnv *env, jclass class, jlong layout, jint type, jint start, jint end, jint color, jfloat value)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	const char *text = pango_layout_get_text(pango_layout);
	PangoAttrList *attrs = pango_layout_get_attributes(pango_layout);
	attrs = attrs ? pango_attr_list_ref(attrs) : pango_attr_list_new();
	PangoAttribute *attr = NULL, *alpha = NULL;
	switch (type) {
		case 0: // AbsoluteSizeSpan
			attr = pango_attr_size_new_absolute(value * PANGO_SCALE);
			break;
		case 1: // RelativeSizeSpan
			attr = pango_attr_scale_new(value);
			break;
		/* Pango takes the alpha 0 for "not set" and draws the color opaque */
		case 2: // ForegroundColorSpan
			attr = pango_attr_foreground_new(color_channel(color, 16), color_channel(color, 8), color_channel(color, 0));
			alpha = pango_attr_foreground_alpha_new(MAX(1, color_channel(color, 24)));
			break;
		case 3: // BackgroundColorSpan
			attr = pango_attr_background_new(color_channel(color, 16), color_channel(color, 8), color_channel(color, 0));
			alpha = pango_attr_background_alpha_new(MAX(1, color_channel(color, 24)));
			break;
		case 4: // StyleSpan BOLD
			attr = pango_attr_weight_new(PANGO_WEIGHT_BOLD);
			break;
		case 5: // StyleSpan ITALIC
			attr = pango_attr_style_new(PANGO_STYLE_ITALIC);
			break;
		case 6: // UnderlineSpan
			attr = pango_attr_underline_new(PANGO_UNDERLINE_SINGLE);
			break;
		case 7: // StrikethroughSpan
			attr = pango_attr_strikethrough_new(TRUE);
			break;
		case 8: // StaticLayout.Builder.setHyphenationFrequency(): a hyphen where a word is broken
			attr = pango_attr_insert_hyphens_new(value != 0);
			break;
		case 9: // the weight of a typeface
			attr = pango_attr_weight_new(CLAMP((int)value, 100, 1000));
			break;
		case 10: // TextPaint.baselineShift
			attr = pango_attr_rise_new(value * PANGO_SCALE);
			break;
		case 11: // Paint.setLetterSpacing() by a span, in pixels
			attr = pango_attr_letter_spacing_new(value * PANGO_SCALE);
			break;
	}
	guint start_index = utf16_to_byte_offset(text, start);
	guint end_index = start_index + utf16_to_byte_offset(text + start_index, end - start);
	for (PangoAttribute *a = attr; a; a = (a == attr ? alpha : NULL)) {
		a->start_index = start_index;
		a->end_index = end_index;
		pango_attr_list_insert(attrs, a);
	}
	pango_layout_set_attributes(pango_layout, attrs);
	pango_attr_list_unref(attrs);
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1add_1family(JNIEnv *env, jclass class, jlong layout, jint start, jint end, jstring family_jstr)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	const char *text = pango_layout_get_text(pango_layout);
	PangoAttrList *attrs = pango_layout_get_attributes(pango_layout);
	attrs = attrs ? pango_attr_list_ref(attrs) : pango_attr_list_new();
	const char *family = (*env)->GetStringUTFChars(env, family_jstr, NULL);
	PangoAttribute *attr = pango_attr_family_new(family);
	(*env)->ReleaseStringUTFChars(env, family_jstr, family);
	attr->start_index = utf16_to_byte_offset(text, start);
	attr->end_index = attr->start_index + utf16_to_byte_offset(text + attr->start_index, end - start);
	pango_attr_list_insert(attrs, attr);
	pango_layout_set_attributes(pango_layout, attrs);
	pango_attr_list_unref(attrs);
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1add_1features(JNIEnv *env, jclass class, jlong layout, jint start, jint end, jstring features_jstr)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	const char *text = pango_layout_get_text(pango_layout);
	PangoAttrList *attrs = pango_layout_get_attributes(pango_layout);
	attrs = attrs ? pango_attr_list_ref(attrs) : pango_attr_list_new();
	const char *features = (*env)->GetStringUTFChars(env, features_jstr, NULL);
	PangoAttribute *attr = pango_attr_font_features_new(features);
	(*env)->ReleaseStringUTFChars(env, features_jstr, features);
	attr->start_index = utf16_to_byte_offset(text, start);
	attr->end_index = attr->start_index + utf16_to_byte_offset(text + attr->start_index, end - start);
	pango_attr_list_insert(attrs, attr);
	pango_layout_set_attributes(pango_layout, attrs);
	pango_attr_list_unref(attrs);
}

/* the placeholder of a ReplacementSpan at offset (its U+FFFC): Pango leaves a gap of width and of the span's
 * ascent and descent for it (PangoAttrShape), Layout.draw() has the span draw there */
JNIEXPORT void JNICALL Java_android_text_Layout_native_1add_1placeholder(JNIEnv *env, jclass class, jlong layout, jint offset, jint width, jint ascent, jint descent)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	const char *text = pango_layout_get_text(pango_layout);
	guint index = utf16_to_byte_offset(text, offset);
	if (!text[index])
		return;
	PangoAttrList *attrs = pango_layout_get_attributes(pango_layout);
	attrs = attrs ? pango_attr_list_ref(attrs) : pango_attr_list_new();
	PangoRectangle rect = {0, ascent * PANGO_SCALE, width * PANGO_SCALE, (descent - ascent) * PANGO_SCALE};
	PangoAttribute *shape = pango_attr_shape_new(&rect, &rect);
	shape->start_index = index;
	shape->end_index = g_utf8_next_char(text + index) - text;
	pango_attr_list_insert(attrs, shape);
	pango_layout_set_attributes(pango_layout, attrs);
	pango_attr_list_unref(attrs);
}

/* x of the left edge of the placeholder at offset, top, baseline and bottom of its line; FALSE when an
 * ellipsis has taken its place */
JNIEXPORT jboolean JNICALL Java_android_text_Layout_native_1get_1placeholder(JNIEnv *env, jclass class, jlong layout, jint offset, jfloatArray place_array)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	float place[4];
	if (!atl_pango_layout_placeholder(pango_layout, utf16_to_byte_offset(pango_layout_get_text(pango_layout), offset), place))
		return JNI_FALSE;
	(*env)->SetFloatArrayRegion(env, place_array, 0, 4, place);
	return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1set_1alignment(JNIEnv *env, jclass class, jlong layout, jint alignment)
{
	static const PangoAlignment pango_alignments[] = {PANGO_ALIGN_LEFT, PANGO_ALIGN_CENTER, PANGO_ALIGN_RIGHT};
	pango_layout_set_alignment(PANGO_LAYOUT(_PTR(layout)), pango_alignments[alignment]);
}

/* the extents of a line in layout coordinates, which include the offset from the alignment
 * (pango_layout_line_get_extents() is relative to the line's own origin) */
static void line_extents(PangoLayout *pango_layout, int line, PangoRectangle *logical_rect)
{
	PangoLayoutIter *pango_iter = pango_layout_get_iter(pango_layout);
	for (int i = 0; i < line && pango_layout_iter_next_line(pango_iter); i++)
		;
	pango_layout_iter_get_line_extents(pango_iter, NULL, logical_rect);
	pango_layout_iter_free(pango_iter);
}

/* AOSP adds (mult - 1) * line height + add between lines, not after the last one; Pango's spacing
 * does the same (with one line height for the whole layout). Indents: Pango knows a first-line
 * indent and a hanging indent of all other lines, not both at once. */
JNIEXPORT void JNICALL Java_android_text_Layout_native_1set_1paragraph_1style(JNIEnv *env, jclass class, jlong layout, jfloat spacing_mult, jfloat spacing_add, jboolean justify, jint first_indent, jint rest_indent)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	float spacing = spacing_add * PANGO_SCALE;
	if (spacing_mult != 1.0f) {
		PangoRectangle logical_rect;
		line_extents(pango_layout, 0, &logical_rect);
		spacing += logical_rect.height * (spacing_mult - 1.0f);
	}
	pango_layout_set_spacing(pango_layout, spacing);
	pango_layout_set_justify(pango_layout, justify);
	if (rest_indent == 0)
		pango_layout_set_indent(pango_layout, first_indent * PANGO_SCALE);
	else if (first_indent == 0)
		pango_layout_set_indent(pango_layout, -rest_indent * PANGO_SCALE);
}

/* AOSP's StaticLayout stops after max_lines lines and ellipsizes the last; a positive height makes
 * Pango do the same (a negative one would count lines per paragraph) */
JNIEXPORT void JNICALL Java_android_text_Layout_native_1set_1max_1lines(JNIEnv *env, jclass class, jlong layout, jint max_lines, jint ellipsize_mode)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	if (max_lines < 1 || pango_layout_get_line_count(pango_layout) <= max_lines)
		return;
	PangoRectangle logical_rect;
	line_extents(pango_layout, max_lines - 1, &logical_rect);
	pango_layout_set_ellipsize(pango_layout, (PangoEllipsizeMode)ellipsize_mode);
	pango_layout_set_height(pango_layout, logical_rect.y + logical_rect.height);
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1set_1width(JNIEnv *env, jobject object, jlong layout, jint width)
{
	PangoLayout *pango_layout = _PTR(layout);
	pango_layout_set_width(pango_layout, width < 0 ? -1 : line_width(width));
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1width(JNIEnv *env, jobject object, jlong layout)
{
	PangoLayout *pango_layout = _PTR(layout);
	return pango_layout_get_width(pango_layout) / PANGO_SCALE;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1height(JNIEnv *env, jobject object, jlong layout)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoRectangle logical_rect;
	pango_layout_get_extents(pango_layout, NULL, &logical_rect);
	return logical_rect.height / PANGO_SCALE;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1count(JNIEnv *env, jobject object, jlong layout)
{
	PangoLayout *pango_layout = _PTR(layout);
	return pango_layout_get_line_count(pango_layout);
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1start(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	int byte_index = pango_layout_line_get_start_index(pango_line);
	return byte_to_utf16_offset(pango_layout_get_text(pango_layout), byte_index);
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1end(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	int byte_index = pango_layout_line_get_start_index(pango_line) + pango_layout_line_get_length(pango_line);
	return byte_to_utf16_offset(pango_layout_get_text(pango_layout), byte_index);
}

static void get_line_metrics(PangoLayout *pango_layout, jint line, int *baseline, PangoRectangle *logical_rect)
{
	PangoLayoutIter *pango_iter = pango_layout_get_iter(pango_layout);
	while (line--)
		pango_layout_iter_next_line(pango_iter);
	*baseline = pango_layout_iter_get_baseline(pango_iter) / PANGO_SCALE;
	pango_layout_line_get_extents(pango_layout_iter_get_line_readonly(pango_iter), NULL, logical_rect);
	pango_layout_iter_free(pango_iter);
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1top(JNIEnv *env, jobject object, jlong layout, jint line)
{
	int baseline;
	PangoRectangle logical_rect;
	get_line_metrics(_PTR(layout), line, &baseline, &logical_rect);
	return baseline - PANGO_ASCENT(logical_rect) / PANGO_SCALE;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1bottom(JNIEnv *env, jobject object, jlong layout, jint line)
{
	int baseline;
	PangoRectangle logical_rect;
	get_line_metrics(_PTR(layout), line, &baseline, &logical_rect);
	return baseline + PANGO_DESCENT(logical_rect) / PANGO_SCALE;
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1line_1left(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoRectangle logical_rect;
	line_extents(PANGO_LAYOUT(_PTR(layout)), line, &logical_rect);
	return (jfloat)logical_rect.x / PANGO_SCALE;
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1line_1right(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoRectangle logical_rect;
	line_extents(PANGO_LAYOUT(_PTR(layout)), line, &logical_rect);
	return (jfloat)(logical_rect.x + logical_rect.width) / PANGO_SCALE;
}

/* Layout.getLineWidth() is a float: callers that make a layout as wide as its line (Compose rounds it up) wrap
 * the line when the width was cut down to whole pixels */
/* Pango leaves the letter spacing at the ends of a line out of its width, but counts it when it breaks lines.
 * Without it a text would not fit into its own width; AOSP counts it as well */
static int letter_spacing_of(PangoLayout *layout)
{
	int spacing = 0;
	PangoAttrList *attrs = pango_layout_get_attributes(layout);
	if (!attrs)
		return 0;
	PangoAttrIterator *iter = pango_attr_list_get_iterator(attrs);
	do {
		PangoAttribute *attr = pango_attr_iterator_get(iter, PANGO_ATTR_LETTER_SPACING);
		if (attr)
			spacing = MAX(spacing, ((PangoAttrInt *)attr)->value);
	} while (pango_attr_iterator_next(iter));
	pango_attr_iterator_destroy(iter);
	return spacing;
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1line_1width(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(PANGO_LAYOUT(_PTR(layout)), line);
	PangoRectangle logical_rect;
	pango_layout_line_get_extents(pango_line, NULL, &logical_rect);
	if (logical_rect.width == 0)
		return 0;
	int width = logical_rect.width + letter_spacing_of(PANGO_LAYOUT(_PTR(layout)));
	int available = pango_layout_get_width(PANGO_LAYOUT(_PTR(layout)));
	if (available >= 0 && width > available)
		width = MAX(logical_rect.width, available);
	return (jfloat)width / PANGO_SCALE;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1baseline(JNIEnv *env, jobject object, jlong layout, jint line)
{
	int baseline;
	PangoRectangle logical_rect;
	get_line_metrics(_PTR(layout), line, &baseline, &logical_rect);
	return baseline;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1ascent(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	PangoRectangle logical_rect;
	pango_layout_line_get_extents(pango_line, NULL, &logical_rect);
	return -PANGO_ASCENT(logical_rect) / PANGO_SCALE;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1descent(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	PangoRectangle logical_rect;
	pango_layout_line_get_extents(pango_line, NULL, &logical_rect);
	return PANGO_DESCENT(logical_rect) / PANGO_SCALE;
}

/* for the line table of Layout's paragraph mode: the ascent (negative) and the descent of the line rounded outwards,
 * as AOSP's Paint.FontMetricsInt (Skia floors the ascent and ceils the descent), and the baseline Pango gives it */
JNIEXPORT void JNICALL Java_android_text_Layout_native_1get_1line_1metrics(JNIEnv *env, jclass class, jlong layout, jint line, jintArray metrics_array)
{
	int baseline;
	PangoRectangle logical_rect;
	get_line_metrics(_PTR(layout), line, &baseline, &logical_rect);
	jint metrics[3] = {-PANGO_PIXELS_CEIL(PANGO_ASCENT(logical_rect)), PANGO_PIXELS_CEIL(PANGO_DESCENT(logical_rect)), baseline};
	(*env)->SetIntArrayRegion(env, metrics_array, 0, 3, metrics);
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1for_1vertical(JNIEnv *env, jobject object, jlong layout, jint y)
{
	PangoLayout *pango_layout = _PTR(layout);
	int index_, trailing;
	pango_layout_xy_to_index(pango_layout, 0, y * PANGO_SCALE, &index_, &trailing);
	int line, x_pos;
	pango_layout_index_to_line_x(pango_layout, index_, trailing, &line, &x_pos);
	return line;
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1set_1ellipsize(JNIEnv *env, jobject object, jlong layout, jint ellipsize_mode, jfloat ellipsize_width)
{
	PangoLayout *pango_layout = _PTR(layout);
	pango_layout_set_ellipsize(pango_layout, (PangoEllipsizeMode)ellipsize_mode);
	pango_layout_set_width(pango_layout, line_width(ellipsize_width));
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1ellipsis_1count(JNIEnv *env, jobject object, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	return pango_layout_is_ellipsized(pango_layout);
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1draw(JNIEnv *env, jobject object, jlong layout, jlong snapshot_ptr, jlong paint_ptr)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	GtkSnapshot *snapshot = GTK_SNAPSHOT(_PTR(snapshot_ptr));
	struct AndroidPaint *android_paint = _PTR(paint_ptr);

	if (android_paint->alignment == PANGO_ALIGN_LEFT) {
		android_paint_append_layout(snapshot, pango_layout, android_paint);
		return;
	}

	/* AOSP Layout.drawText() hands each line to Canvas.drawText(), where the paint's own alignment
	 * (Paint.setTextAlign()) moves it by half or all of its width */
	PangoLayoutIter *pango_iter = pango_layout_get_iter(pango_layout);
	bool first = true, last;
	do {
		PangoRectangle line;
		pango_layout_iter_get_line_extents(pango_iter, NULL, &line);
		last = pango_layout_iter_at_last_line(pango_iter);
		float top = first ? -1e5f : (float)line.y / PANGO_SCALE;
		float bottom = last ? 1e5f : (float)(line.y + line.height) / PANGO_SCALE;
		float width = (float)line.width / PANGO_SCALE;
		gtk_snapshot_save(snapshot);
		gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(-1e5f, top, 2e5f, bottom - top));
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(android_paint->alignment == PANGO_ALIGN_CENTER ? -width / 2 : -width, 0));
		android_paint_append_layout(snapshot, pango_layout, android_paint);
		gtk_snapshot_pop(snapshot);
		gtk_snapshot_restore(snapshot);
		first = false;
	} while (!last && pango_layout_iter_next_line(pango_iter));
	pango_layout_iter_free(pango_iter);
}

/* The first lines of the layout, each moved down by its shift (NULL: none) and with its baseline on a row of pixels,
 * as in AOSP: Pango's line heights have fractions, and letters between two rows are blurred. Lines may overlap, as
 * AOSP draws them where the line height is small. */
static void append_lines(GtkSnapshot *snapshot, PangoLayout *layout, struct AndroidPaint *paint, int lines, const jint *shifts)
{
	GtkSnapshot *text = gtk_snapshot_new();
	android_paint_append_layout(text, layout, paint);
	GskRenderNode *node = gtk_snapshot_free_to_node(text);
	if (!node)
		return;
	/* one node or more per run of glyphs, underline or background; text effects make one of the whole layout */
	bool split = gsk_render_node_get_node_type(node) == GSK_CONTAINER_NODE;
	guint n = split ? gsk_container_node_get_n_children(node) : 1;
	PangoLayoutIter *iter = pango_layout_get_iter(layout);
	bool more = true;
	guint i = 0;
	for (int line = 0; line < lines && more && i < n; line++) {
		int baseline = pango_layout_iter_get_baseline(iter), bottom;
		pango_layout_iter_get_line_yrange(iter, NULL, &bottom);
		more = pango_layout_iter_next_line(iter);
		gtk_snapshot_save(snapshot);
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(0, (shifts ? shifts[line] : 0) + baseline / PANGO_SCALE - (float)baseline / PANGO_SCALE));
		for (; i < n; i++) {
			GskRenderNode *child = split ? gsk_container_node_get_child(node, i) : node;
			float y;
			if (gsk_render_node_get_node_type(child) == GSK_TEXT_NODE) {
				y = gsk_text_node_get_offset(child)->y;
			} else {
				graphene_rect_t bounds;
				gsk_render_node_get_bounds(child, &bounds);
				y = bounds.origin.y + bounds.size.height / 2;
			}
			if (more && y * PANGO_SCALE >= bottom)
				break;
			gtk_snapshot_append_node(snapshot, child);
		}
		gtk_snapshot_restore(snapshot);
	}
	pango_layout_iter_free(iter);
	gsk_render_node_unref(node);
}

/* false if the lines cannot be told apart: a paint with a shadow, slant, outline or alignment of its own */
JNIEXPORT jboolean JNICALL Java_android_text_Layout_native_1draw_1lines(JNIEnv *env, jclass class, jlong layout, jlong snapshot_ptr, jlong paint_ptr, jint lines, jintArray shifts_ref, jint first_shift)
{
	struct AndroidPaint *paint = _PTR(paint_ptr);
	if (paint->alignment != PANGO_ALIGN_LEFT || !paint->is_fill || paint->is_stroke || paint->fake_bold || paint->text_skew_x != 0.f || paint->shadow_radius > 0)
		return false;
	jint *shifts = shifts_ref ? (*env)->GetIntArrayElements(env, shifts_ref, NULL) : NULL;
	append_lines(GTK_SNAPSHOT(_PTR(snapshot_ptr)), _PTR(layout), paint, lines, shifts ? shifts + first_shift : NULL);
	if (shifts)
		(*env)->ReleaseIntArrayElements(env, shifts_ref, shifts, JNI_ABORT);
	return true;
}

/* the layout with its lines far apart, so that a clip around one of them cuts off nothing of its letters */
#define SPACED_LAYOUT_GAP (200 * PANGO_SCALE)
static PangoLayout *spaced_layout(PangoLayout *layout)
{
	PangoLayout *spaced = g_object_get_data(G_OBJECT(layout), "atl-spaced");
	guint serial = pango_layout_get_serial(layout);
	if (spaced && GPOINTER_TO_UINT(g_object_get_data(G_OBJECT(layout), "atl-spaced-serial")) == serial)
		return spaced;
	spaced = pango_layout_copy(layout);
	pango_layout_set_line_spacing(spaced, 0);
	pango_layout_set_spacing(spaced, SPACED_LAYOUT_GAP);
	g_object_set_data_full(G_OBJECT(layout), "atl-spaced", spaced, g_object_unref);
	g_object_set_data(G_OBJECT(layout), "atl-spaced-serial", GUINT_TO_POINTER(serial));
	return spaced;
}

/* one line, at its place in the layout. The line table of a text with a small line height puts the lines closer
 * together than their letters are high: AOSP then draws them over each other's bands, nothing is cut. */
JNIEXPORT void JNICALL Java_android_text_Layout_native_1draw_1line(JNIEnv *env, jobject object, jlong layout, jlong snapshot_ptr, jlong paint_ptr, jint line)
{
	PangoLayout *spaced = spaced_layout(_PTR(layout));
	GtkSnapshot *snapshot = GTK_SNAPSHOT(_PTR(snapshot_ptr));
	struct AndroidPaint *android_paint = _PTR(paint_ptr);
	PangoRectangle to, from;
	PangoLayoutIter *iter = pango_layout_get_iter(_PTR(layout));
	PangoLayoutIter *spaced_iter = pango_layout_get_iter(spaced);
	for (int i = 0; i < line; i++) {
		pango_layout_iter_next_line(iter);
		pango_layout_iter_next_line(spaced_iter);
	}
	int baseline = pango_layout_iter_get_baseline(iter), spaced_baseline = pango_layout_iter_get_baseline(spaced_iter);
	pango_layout_iter_get_line_extents(iter, NULL, &to);
	pango_layout_iter_get_line_extents(spaced_iter, NULL, &from);
	pango_layout_iter_free(iter);
	pango_layout_iter_free(spaced_iter);

	float x = android_paint->alignment == PANGO_ALIGN_LEFT ? 0 : (float)to.width / PANGO_SCALE;
	if (android_paint->alignment == PANGO_ALIGN_CENTER)
		x /= 2;
	gtk_snapshot_save(snapshot);
	gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(-x, baseline / PANGO_SCALE - (float)spaced_baseline / PANGO_SCALE));
	gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(-1e5f, (float)(from.y - SPACED_LAYOUT_GAP / 2) / PANGO_SCALE, 2e5f, (float)(from.height + SPACED_LAYOUT_GAP) / PANGO_SCALE));
	android_paint_append_layout(snapshot, spaced, android_paint);
	gtk_snapshot_pop(snapshot);
	gtk_snapshot_restore(snapshot);
}

/* the runs of a line from left to right, each of one font and one set of attributes: its range in UTF-16 units, its
 * left edge and its width */
JNIEXPORT jfloatArray JNICALL Java_android_text_Layout_native_1get_1line_1runs(JNIEnv *env, jclass class, jlong layout, jint line)
{
	PangoLayout *pango_layout = _PTR(layout);
	const char *text = pango_layout_get_text(pango_layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	int n = pango_line ? g_slist_length(pango_line->runs) : 0;
	jfloatArray array = (*env)->NewFloatArray(env, 4 * n);
	PangoRectangle logical_rect;
	if (n > 0)
		line_extents(pango_layout, line, &logical_rect);
	int x = n > 0 ? logical_rect.x : 0, i = 0;
	for (GSList *l = n > 0 ? pango_line->runs : NULL; l; l = l->next) {
		PangoGlyphItem *run = l->data;
		int width = pango_glyph_string_get_width(run->glyphs);
		jfloat values[4] = {
			byte_to_utf16_offset(text, run->item->offset), byte_to_utf16_offset(text, run->item->offset + run->item->length),
			(float)x / PANGO_SCALE, (float)width / PANGO_SCALE
		};
		if (run->item->analysis.flags & PANGO_ANALYSIS_FLAG_IS_ELLIPSIS)
			values[1] = -1; // stands for all the text that is left out
		(*env)->SetFloatArrayRegion(env, array, 4 * i++, 4, values);
		x += width;
	}
	return array;
}

// only_line: -1 for all lines
JNIEXPORT void JNICALL Java_android_text_Layout_native_1draw_1custom_1canvas(JNIEnv *env, jobject object, jlong layout, jobject canvas, jobject paint, jint only_line, jstring whole, jint base, jint dx, jint dy)
{
	PangoLayout *pango_layout = PANGO_LAYOUT(_PTR(layout));
	int line = 0;

	const gchar *text = pango_layout_get_text(pango_layout);
	int counted = 0; // bytes of the text, which are
	jint offset = base; // this many UTF-16 units
	PangoLayoutIter *pango_iter = pango_layout_get_iter(pango_layout);
	do {
		if (only_line >= 0 && line++ != only_line)
			continue;
		PangoLayoutLine *pango_line = pango_layout_iter_get_line_readonly(pango_iter);

		/* as TextLine does: the whole text and the line's place in it, by which a canvas of the app's own learns which
		 * characters are where (Turn the Page) */
		offset += byte_to_utf16_offset(text + counted, pango_line->start_index - counted);
		jint start = offset;
		jint end = start + byte_to_utf16_offset(text + pango_line->start_index, pango_line->length);
		jstring text_jstr = NULL;
		offset = end;
		counted = pango_line->start_index + pango_line->length;
		for (GSList *l = pango_line->runs; l; l = l->next) {
			PangoItem *item = ((PangoGlyphItem *)l->data)->item;
			if (!(item->analysis.flags & PANGO_ANALYSIS_FLAG_IS_ELLIPSIS))
				continue;
			/* the ellipsis stands for all the text that is left out */
			const gchar *left_out = text + pango_line->start_index;
			int before = CLAMP(item->offset - pango_line->start_index, 0, pango_line->length);
			int after = MIN(before + item->length, pango_line->length);
			gchar *line_text = g_strdup_printf("%.*s\xe2\x80\xa6%.*s", before, left_out, pango_line->length - after, left_out + after);
			text_jstr = _JSTRING(line_text);
			g_free(line_text);
			start = 0;
			end = (*env)->GetStringLength(env, text_jstr);
			break;
		}
		jfloat y = pango_layout_iter_get_baseline(pango_iter) / PANGO_SCALE; // a whole row, as getLineBaseline()
		PangoRectangle logical_rect;
		pango_layout_iter_get_line_extents(pango_iter, NULL, &logical_rect);
		jfloat x = (float)logical_rect.x / PANGO_SCALE;
		J__Canvas__drawText(env, canvas, text_jstr ?: whole, start, end, x + dx, y + dy, paint);
		if (text_jstr)
			(*env)->DeleteLocalRef(env, text_jstr);
	} while (pango_layout_iter_next_line(pango_iter));

	pango_layout_iter_free(pango_iter);
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1line_1for_1offset(JNIEnv *env, jclass class, jlong layout, jint offset)
{
	PangoLayout *pango_layout = _PTR(layout);
	int line;
	pango_layout_index_to_line_x(pango_layout, utf16_to_byte_offset(pango_layout_get_text(pango_layout), offset), FALSE, &line, NULL);
	return line;
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1primary_1horizontal(JNIEnv *env, jclass class, jlong layout, jint offset)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoRectangle cursor_rect;
	pango_layout_get_cursor_pos(pango_layout, utf16_to_byte_offset(pango_layout_get_text(pango_layout), offset), &cursor_rect, NULL);
	return (jfloat)cursor_rect.x / PANGO_SCALE;
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1secondary_1horizontal(JNIEnv *env, jclass class, jlong layout, jint offset)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoRectangle cursor_rect;
	pango_layout_get_cursor_pos(pango_layout, utf16_to_byte_offset(pango_layout_get_text(pango_layout), offset), NULL, &cursor_rect);
	return (jfloat)cursor_rect.x / PANGO_SCALE;
}

JNIEXPORT jboolean JNICALL Java_android_text_Layout_native_1is_1rtl_1at(JNIEnv *env, jclass class, jlong layout, jint offset)
{
	PangoLayout *pango_layout = _PTR(layout);
	return pango_layout_get_direction(pango_layout, utf16_to_byte_offset(pango_layout_get_text(pango_layout), offset)) == PANGO_DIRECTION_RTL;
}

JNIEXPORT jboolean JNICALL Java_android_text_Layout_native_1is_1rtl_1line(JNIEnv *env, jclass class, jlong layout, jint line)
{
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(_PTR(layout), line);
	return pango_line && pango_layout_line_get_resolved_direction(pango_line) == PANGO_DIRECTION_RTL;
}

/* left and right edges in layout coordinates */
JNIEXPORT jfloatArray JNICALL Java_android_text_Layout_native_1get_1x_1ranges(JNIEnv *env, jclass class, jlong layout, jint line, jint start, jint end)
{
	PangoLayout *pango_layout = _PTR(layout);
	const char *text = pango_layout_get_text(pango_layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	int *ranges = NULL, n_ranges = 0;
	if (pango_line && start < end)
		pango_layout_line_get_x_ranges(pango_line, utf16_to_byte_offset(text, start), utf16_to_byte_offset(text, end), &ranges, &n_ranges);
	jfloatArray array = (*env)->NewFloatArray(env, 2 * n_ranges);
	for (int i = 0; i < 2 * n_ranges; i++) {
		jfloat x = (jfloat)ranges[i] / PANGO_SCALE;
		(*env)->SetFloatArrayRegion(env, array, i, 1, &x);
	}
	g_free(ranges);
	return array;
}

JNIEXPORT jint JNICALL Java_android_text_Layout_native_1get_1offset_1for_1horizontal(JNIEnv *env, jclass class, jlong layout, jint line, jfloat x)
{
	PangoLayout *pango_layout = _PTR(layout);
	PangoLayoutLine *pango_line = pango_layout_get_line_readonly(pango_layout, line);
	const char *text = pango_layout_get_text(pango_layout);
	int index, trailing;
	pango_layout_line_x_to_index(pango_line, x * PANGO_SCALE, &index, &trailing);
	/* as on AOSP the place between two letters that is closest to x: behind the letter when x is on its farther half or
	 * behind the line, but not behind the last one of a line that goes on below, as that place is on the next line */
	int behind = g_utf8_offset_to_pointer(text + index, trailing) - text;
	PangoLayoutLine *next = pango_layout_get_line_readonly(pango_layout, line + 1);
	if (!next || behind < pango_layout_line_get_start_index(next))
		index = behind;
	/* a byte index of Pango is not an offset in UTF-16 units */
	return byte_to_utf16_offset(text, index);
}

JNIEXPORT jfloat JNICALL Java_android_text_Layout_native_1get_1desired_1width(JNIEnv *env, jclass class, jlong layout)
{
	PangoLayout *pango_layout = _PTR(layout);
	int width;
	pango_layout_get_size(pango_layout, &width, NULL);
	return (jfloat)(width + letter_spacing_of(pango_layout)) / PANGO_SCALE;
}

JNIEXPORT void JNICALL Java_android_text_Layout_native_1free(JNIEnv *env, jclass class, jlong layout)
{
	PangoLayout *pango_layout = _PTR(layout);
	g_object_unref(pango_layout);
}
