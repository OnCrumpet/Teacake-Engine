#include <math.h>

#include <gtk/gtk.h>
#include <hb.h>

#include "../defines.h"
#include "../util.h"
#include "../graphics/AndroidPaint.h"

#include "AtlEdit.h"
#include "WrapperWidget.h"

#include "../generated_headers/android_widget_TextView.h"

static GtkLabel *box_get_label(JNIEnv *env, GtkWidget *box)
{
	/* an EditText's last child can be the label of its hint, not of the text */
	if (ATL_IS_EDIT(box))
		return NULL;
	GtkWidget *label = gtk_widget_get_last_child(GTK_WIDGET(box));
	if (label && !GTK_IS_LABEL(label))
		label = gtk_widget_get_prev_sibling(label);
	return GTK_IS_LABEL(label) ? GTK_LABEL(label) : NULL;
}

/* links in the markup stand for the ClickableSpans of the text, the TextView handles them */
static gboolean on_activate_link(GtkLabel *label, const char *uri, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(gtk_widget_get_parent(GTK_WIDGET(label))));
	jmethodID onLinkActivated = _METHOD((*env)->FindClass(env, "android/widget/TextView"), "onLinkActivated", "(Ljava/lang/String;)Z");
	jboolean ret = (*env)->CallBooleanMethod(env, wrapper->jobj, onLinkActivated, _JSTRING(uri));
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	return ret;
}

JNIEXPORT jlong JNICALL Java_android_widget_TextView_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	const char *text = attribute_set_get_string(env, attrs, "text", NULL);

	//	_SET_OBJ_FIELD(this, "text", "Ljava/lang/String;", _JSTRING(text)); //TODO: sadly this might be needed, but it's not atm

	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	GtkWidget *box = gtk_box_new(GTK_ORIENTATION_HORIZONTAL, 0);
	GtkWidget *label = gtk_label_new(text);
	gtk_label_set_wrap(GTK_LABEL(label), TRUE);
	gtk_label_set_wrap_mode(GTK_LABEL(label), PANGO_WRAP_WORD_CHAR); // Android breaks a word that is wider than the view
	gtk_label_set_xalign(GTK_LABEL(label), 0.f);
	gtk_label_set_yalign(GTK_LABEL(label), 0.f);
	gtk_widget_set_hexpand(label, TRUE);
	gtk_box_append(GTK_BOX(box), label);
	g_signal_connect(label, "activate-link", G_CALLBACK(on_activate_link), NULL);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), box);
	WRAPPER_WIDGET(wrapper)->text_slack = atl_text_slack();
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);

	PangoAttrList *pango_attrs = pango_attr_list_new();
	pango_attr_list_insert(pango_attrs, pango_attr_insert_hyphens_new(FALSE));
	gtk_label_set_attributes(GTK_LABEL(label), pango_attrs);
	pango_attr_list_unref(pango_attrs);

	return _INTPTR(box);
}

extern int snapshot_in_progress;

JNIEXPORT jboolean JNICALL Java_android_widget_TextView_native_1isDrawing(JNIEnv *env, jclass this)
{
	return snapshot_in_progress > 0;
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setText(JNIEnv *env, jobject this, jobject charseq)
{
	const char *text = charseq ? (*env)->GetStringUTFChars(env, charseq, NULL) : NULL;
	atl_safe_gtk_label_set_text(box_get_label(env, _PTR(_GET_LONG_FIELD(this, "widget"))), text ?: "");
	if (text)
		(*env)->ReleaseStringUTFChars(env, charseq, text);
}

/* we kinda need per-widget css */
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setTextColor(JNIEnv *env, jobject this, jint color)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(_GET_LONG_FIELD(this, "widget")));

	char *css = g_strdup_printf("color: #%06x%02x;", color & 0xFFFFFF, (color >> 24) & 0xFF);
	atl_widget_set_css(widget, "atl-css-color", css);
	g_free(css);
}

/* AOSP's Paint shadow: none for a radius of 0; its blur has a standard deviation of 0.57735 * radius + 0.5, GTK's of
 * half the CSS radius. The numbers are written with a dot in every locale. */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setShadow(JNIEnv *env, jobject this, jfloat radius, jfloat dx, jfloat dy, jint color)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(_GET_LONG_FIELD(this, "widget")));
	char x[G_ASCII_DTOSTR_BUF_SIZE], y[G_ASCII_DTOSTR_BUF_SIZE], blur[G_ASCII_DTOSTR_BUF_SIZE];

	if (!(radius > 0) || !isfinite(radius) || !isfinite(dx) || !isfinite(dy)) {
		atl_widget_set_css(widget, "atl-css-text-shadow", NULL);
		return;
	}
	g_ascii_formatd(x, sizeof(x), "%.2f", dx);
	g_ascii_formatd(y, sizeof(y), "%.2f", dy);
	g_ascii_formatd(blur, sizeof(blur), "%.2f", 2 * (0.57735 * radius + 0.5));
	char *css = g_strdup_printf("text-shadow: %spx %spx %spx #%06x%02x;", x, y, blur, color & 0xFFFFFF, (color >> 24) & 0xFF);
	atl_widget_set_css(widget, "atl-css-text-shadow", css);
	g_free(css);
}

/* family, weight and slant of the typeface as per-widget CSS, which also reaches the
 * label of buttons and the text of entries; the family is only known for app fonts */
/* A label that was measured before learns its new font from CSS only in the next frame; the view measures it again
 * sooner and would keep the width of the old font. */
static void change_font_now(GtkLabel *label, const char *family, int weight, gboolean italic)
{
	PangoContext *context = gtk_widget_get_pango_context(GTK_WIDGET(label));
	PangoFontDescription *font = pango_font_description_copy(pango_context_get_font_description(context));
	if (family)
		pango_font_description_set_family(font, family);
	pango_font_description_set_weight(font, weight);
	pango_font_description_set_style(font, italic ? PANGO_STYLE_ITALIC : PANGO_STYLE_NORMAL);
	pango_context_set_font_description(context, font);
	pango_font_description_free(font);
	/* new attributes drop the layout of the label */
	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	PangoAttrList *attrs = old_attrs ? pango_attr_list_copy(old_attrs) : pango_attr_list_new();
	gtk_label_set_attributes(label, attrs);
	pango_attr_list_unref(attrs);
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setTypeface(JNIEnv *env, jobject this, jlong widget_ptr, jobject typeface, jboolean measured)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	if (!typeface) {
		atl_widget_set_css(widget, "atl-css-typeface", NULL);
		return;
	}

	jstring family = _GET_OBJ_FIELD(typeface, "family", "Ljava/lang/String;");
	const char *family_str = family ? (*env)->GetStringUTFChars(env, family, NULL) : NULL;
	GtkLabel *label = measured ? box_get_label(env, widget) : NULL;
	if (label)
		change_font_now(label, family_str, _GET_INT_FIELD(typeface, "weight"), _GET_BOOL_FIELD(typeface, "italic"));
	char *family_css = family_str ? g_markup_printf_escaped("font-family: \"%s\";", family_str) : g_strdup("");
	if (family_str)
		(*env)->ReleaseStringUTFChars(env, family, family_str);

	char *css = g_strdup_printf("%s font-weight: %d; font-style: %s;", family_css,
	                            _GET_INT_FIELD(typeface, "weight"), _GET_BOOL_FIELD(typeface, "italic") ? "italic" : "normal");
	atl_widget_set_css(widget, "atl-css-typeface", css);
	g_free(css);
	g_free(family_css);
}
#pragma GCC diagnostic pop

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setTextSize(JNIEnv *env, jobject this, jfloat size)
{
	GtkLabel *label = box_get_label(env, _PTR(_GET_LONG_FIELD(this, "widget")));
	PangoAttrList *attrs;

	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	if (old_attrs)
		attrs = pango_attr_list_copy(old_attrs);
	else
		attrs = pango_attr_list_new();

	PangoAttribute *size_attr = pango_attr_size_new_absolute(size * PANGO_SCALE);
	pango_attr_list_change(attrs, size_attr);
	gtk_label_set_attributes(label, attrs);

	pango_attr_list_unref(attrs);
}

/* Paint.UNDERLINE_TEXT_FLAG and STRIKE_THRU_TEXT_FLAG of the TextView's paint: Skia draws them for the whole
 * text, here they are Pango attributes of the whole label */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setPaintFlags(JNIEnv *env, jobject this, jint flags)
{
	GtkWidget *box = _PTR(_GET_LONG_FIELD(this, "widget"));
	if (!GTK_IS_BOX(box)) // EditText (GtkText) has a widget of its own
		return;
	GtkLabel *label = box_get_label(env, box);
	if (!label)
		return;
	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	PangoAttrList *attrs = old_attrs ? pango_attr_list_copy(old_attrs) : pango_attr_list_new();
	pango_attr_list_change(attrs, pango_attr_underline_new((flags & 0x08) ? PANGO_UNDERLINE_SINGLE : PANGO_UNDERLINE_NONE));
	pango_attr_list_change(attrs, pango_attr_strikethrough_new((flags & 0x10) != 0));
	gtk_label_set_attributes(label, attrs);
	pango_attr_list_unref(attrs);
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setWrap(JNIEnv *env, jobject this, jboolean wrap)
{
	GtkWidget *box = _PTR(_GET_LONG_FIELD(this, "widget"));
	if (!GTK_IS_BOX(box)) // EditText (GtkText) has a widget of its own
		return;
	GtkLabel *label = box_get_label(env, box);
	if (label)
		gtk_label_set_wrap(label, wrap);
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setLines(JNIEnv *env, jobject this, jint lines, jint ellipsize_mode)
{
	GtkWidget *widget = _PTR(_GET_LONG_FIELD(this, "widget"));
	GtkLabel *label = box_get_label(env, widget);
	if (!label)
		return;
	gtk_label_set_lines(label, lines);
	gtk_label_set_ellipsize(label, ellipsize_mode);
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setAlignment(JNIEnv *env, jobject this, jfloat xalign, jfloat yalign, jfloat start)
{
	GtkWidget *widget = _PTR(_GET_LONG_FIELD(this, "widget"));
	GtkLabel *label = box_get_label(env, widget);
	if (!label)
		return;
	gtk_label_set_xalign(label, xalign);
	gtk_label_set_yalign(label, yalign);
	/* Pango's left is the side where the text of a paragraph starts; 2 is JUSTIFIED */
	gtk_label_set_justify(label, start == 2.f ? GTK_JUSTIFY_FILL : start == 0.5f ? GTK_JUSTIFY_CENTER : start == 1.f ? GTK_JUSTIFY_RIGHT : GTK_JUSTIFY_LEFT);
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setLabelOpacity(JNIEnv *env, jobject this, jfloat opacity)
{
	GtkLabel *label = box_get_label(env, _PTR(_GET_LONG_FIELD(this, "widget")));
	if (label)
		gtk_widget_set_opacity(GTK_WIDGET(label), opacity);
}

/* AOSP's TextView includes the font padding by default (includeFontPadding): its first line starts
 * at the top of the font's bounding box (yMax of the head table, Skia's FontMetrics.top) instead of
 * its ascent, and its last line ends at the bottom (yMin) instead of the descent. The difference
 * goes to the label as a margin. */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setFontPadding(JNIEnv *env, jobject this, jlong widget_ptr, jboolean include)
{
	GtkLabel *label = box_get_label(env, _PTR(widget_ptr));
	if (!label)
		return;
	int top = 0, bottom = 0;
	PangoLayoutLine *line = include ? pango_layout_get_line_readonly(gtk_label_get_layout(label), 0) : NULL;
	if (line && line->runs) {
		PangoFont *font = ((PangoGlyphItem *)line->runs->data)->item->analysis.font;
		float above, below;
		atl_font_padding(font, &above, &below);
		top = (int)roundf(above);
		bottom = (int)roundf(below);
	}
	int padding = top << 16 | bottom;
	if (GPOINTER_TO_INT(g_object_get_data(G_OBJECT(label), "font_padding")) == padding)
		return;
	g_object_set_data(G_OBJECT(label), "font_padding", GINT_TO_POINTER(padding));
	char *css = g_strdup_printf("margin-top: %dpx; margin-bottom: %dpx;", top, bottom);
	atl_widget_set_css(GTK_WIDGET(label), "atl-css-font-padding", css);
	g_free(css);
}

/* the letter spacing of the label in pixels (TextView.setLetterSpacing() in ems times the text size) */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setLetterSpacing(JNIEnv *env, jobject this, jlong widget_ptr, jfloat spacing)
{
	GtkWidget *widget = _PTR(widget_ptr);
	GtkLabel *label = box_get_label(env, widget);
	if (!label)
		return;
	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	PangoAttrList *attrs = old_attrs ? pango_attr_list_copy(old_attrs) : pango_attr_list_new();
	pango_attr_list_change(attrs, pango_attr_letter_spacing_new(spacing * PANGO_SCALE));
	gtk_label_set_attributes(label, attrs);
	pango_attr_list_unref(attrs);
}

/* TextView.setFontFeatureSettings(); Pango reads the settings of CSS as Android does */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setFontFeatures(JNIEnv *env, jobject this, jlong widget_ptr, jstring features_jstr)
{
	GtkWidget *widget = _PTR(widget_ptr);
	GtkLabel *label = GTK_IS_BOX(widget) ? box_get_label(env, widget) : NULL; // EditText has a widget of its own
	if (!label)
		return;
	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	PangoAttrList *attrs = old_attrs ? pango_attr_list_copy(old_attrs) : pango_attr_list_new();
	const char *features = features_jstr ? (*env)->GetStringUTFChars(env, features_jstr, NULL) : NULL;
	pango_attr_list_change(attrs, pango_attr_font_features_new(features ? features : ""));
	if (features)
		(*env)->ReleaseStringUTFChars(env, features_jstr, features);
	gtk_label_set_attributes(label, attrs);
	pango_attr_list_unref(attrs);
}

/* the baseline of the first line of the label at the given width, moved by the label's vertical
 * alignment within the given height */
JNIEXPORT jint JNICALL Java_android_widget_TextView_native_1getBaseline(JNIEnv *env, jobject this, jlong widget_ptr, jint width, jint height)
{
	GtkWidget *widget = _PTR(widget_ptr);
	if (ATL_IS_EDIT(widget)) {
		int minimum = 0, natural = 0, minimum_baseline = -1, baseline = -1;
		gboolean multiline = atl_edit_get_multiline(ATL_EDIT(widget));
		/* without the padding of the widget, which gtk_widget_measure() adds; the caller adds it too */
		GTK_WIDGET_GET_CLASS(widget)->measure(widget, GTK_ORIENTATION_VERTICAL, multiline && width > 0 ? width : -1, &minimum, &natural, &minimum_baseline, &baseline);
		/* GtkText centers its line vertically */
		return baseline < 0 ? -1 : baseline + MAX(height - natural, 0) * (multiline ? atl_edit_get_yalign(ATL_EDIT(widget)) : 0.5f);
	}
	GtkLabel *label = box_get_label(env, widget);
	if (!label)
		return -1;
	int natural, baseline, minimum_width;
	/* the width comes from the layout and may be below the label's minimum; GTK would warn and measure for the minimum */
	gtk_widget_measure(GTK_WIDGET(label), GTK_ORIENTATION_HORIZONTAL, -1, &minimum_width, NULL, NULL, NULL);
	gtk_widget_measure(GTK_WIDGET(label), GTK_ORIENTATION_VERTICAL, width > 0 ? MAX(width, minimum_width) : -1, NULL, &natural, NULL, &baseline);
	if (baseline < 0)
		return -1;
	return baseline + MAX(height - natural, 0) * gtk_label_get_yalign(label);
}

/* the markup, with the placeholders of its ReplacementSpans: places is (UTF-16 index of the placeholder character in
 * the text of the markup, width, height, y relative to the baseline) per span, in pixels. Pango leaves a gap of that
 * size (PangoAttrShape); GtkLabel does not draw a shape, the TextView has the span draw there (native_getPlaceholderPosition) */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setMarkup(JNIEnv *env, jobject this, jstring markup_jstr, jintArray places_array)
{
	GtkLabel *label = box_get_label(env, _PTR(_GET_LONG_FIELD(this, "widget")));
	if (!label)
		return;
	const char *markup = (*env)->GetStringUTFChars(env, markup_jstr, NULL);
	gtk_label_set_markup(label, markup);
	(*env)->ReleaseStringUTFChars(env, markup_jstr, markup);

	PangoAttrList *pango_attrs = pango_attr_list_new();
	pango_attr_list_insert(pango_attrs, pango_attr_insert_hyphens_new(FALSE));
	/* the list replaces the one of the label, which carries the size of the text (native_setTextSize);
	 * the size spans of the markup are percentages of it. Without it every styled text had the default size. */
	PangoAttrList *old_attrs = gtk_label_get_attributes(label);
	if (old_attrs) {
		GSList *old = pango_attr_list_get_attributes(old_attrs);
		for (GSList *l = old; l; l = l->next) {
			PangoAttribute *attr = l->data;
			if (attr->klass->type == PANGO_ATTR_ABSOLUTE_SIZE || attr->klass->type == PANGO_ATTR_SIZE || attr->klass->type == PANGO_ATTR_LETTER_SPACING
			    || attr->klass->type == PANGO_ATTR_FONT_FEATURES)
				pango_attr_list_insert(pango_attrs, attr);
			else
				pango_attribute_destroy(attr);
		}
		g_slist_free(old);
	}
	jsize count = places_array ? (*env)->GetArrayLength(env, places_array) / 4 : 0;
	GArray *bytes = g_array_new(FALSE, FALSE, sizeof(guint));
	if (count > 0) {
		jint *places = (*env)->GetIntArrayElements(env, places_array, NULL);
		const char *text = gtk_label_get_text(label);
		for (jsize i = 0; i < count; i++) {
			/* UTF-16 index to byte index */
			const char *p = text;
			jint units = 0;
			while (*p && units < places[i * 4]) {
				units += g_utf8_get_char(p) > 0xFFFF ? 2 : 1;
				p = g_utf8_next_char(p);
			}
			guint index = *p ? p - text : G_MAXUINT; /* G_MAXUINT: the text has no such place */
			g_array_append_val(bytes, index);
			if (!*p)
				continue;
			PangoRectangle rect = {0, places[i * 4 + 3] * PANGO_SCALE, places[i * 4 + 1] * PANGO_SCALE, places[i * 4 + 2] * PANGO_SCALE};
			PangoAttribute *shape = pango_attr_shape_new(&rect, &rect);
			shape->start_index = index;
			shape->end_index = g_utf8_next_char(p) - text;
			pango_attr_list_insert(pango_attrs, shape);
		}
		(*env)->ReleaseIntArrayElements(env, places_array, places, JNI_ABORT);
	}
	g_object_set_data_full(G_OBJECT(label), "atl-image-bytes", bytes, (GDestroyNotify)g_array_unref);
	gtk_label_set_attributes(label, pango_attrs);
	pango_attr_list_unref(pango_attrs);
}

/* where the label has put the placeholder of a ReplacementSpan: x of its left edge, top, baseline and bottom of its
 * line, in the view (the arguments of AOSP ReplacementSpan.draw()); none when an ellipsis has taken its place */
JNIEXPORT jboolean JNICALL Java_android_widget_TextView_native_1getPlaceholderPosition(JNIEnv *env, jobject this, jlong widget_ptr, jint index, jfloatArray place_array)
{
	GtkLabel *label = box_get_label(env, _PTR(widget_ptr));
	GArray *bytes = label ? g_object_get_data(G_OBJECT(label), "atl-image-bytes") : NULL;
	if (!bytes || index < 0 || (guint)index >= bytes->len || g_array_index(bytes, guint, index) == G_MAXUINT)
		return JNI_FALSE;
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	graphene_point_t origin;
	if (!gtk_widget_compute_point(GTK_WIDGET(label), wrapper, &GRAPHENE_POINT_INIT(0, 0), &origin))
		return JNI_FALSE;
	float pos[4];
	if (!atl_pango_layout_placeholder(gtk_label_get_layout(label), g_array_index(bytes, guint, index), pos))
		return JNI_FALSE;
	int offset_x, offset_y;
	gtk_label_get_layout_offsets(label, &offset_x, &offset_y);
	float x = origin.x + offset_x, y = origin.y + offset_y;
	jfloat place[4] = {x + pos[0], y + pos[1], y + pos[2], y + pos[3]};
	(*env)->SetFloatArrayRegion(env, place_array, 0, 4, place);
	return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setCompoundDrawablePadding(JNIEnv *env, jobject this, jlong widget_ptr, jint pad)
{
	GtkWidget *box = GTK_WIDGET(_PTR(widget_ptr));
	if (GTK_IS_BOX(box))
		gtk_box_set_spacing(GTK_BOX(box), pad);
}

/* A compound drawable, drawn as AOSP's TextView.onDraw() does: it takes the size of the drawable's bounds
 * at the time it is set (AOSP mDrawableSizeLeft/mDrawableHeightLeft ...), is centered across the box
 * (left and right vertically, top and bottom horizontally) and is drawn by Drawable.draw(), which moves
 * it by the bounds it has then (MaterialButton moves its icon next to the centered text in onLayout()). */
#define ATL_TYPE_COMPOUND_DRAWABLE (atl_compound_drawable_get_type())
G_DECLARE_FINAL_TYPE(AtlCompoundDrawable, atl_compound_drawable, ATL, COMPOUND_DRAWABLE, GtkWidget)

struct _AtlCompoundDrawable {
	GtkWidget parent_instance;
	GdkPaintable *paintable; // of the drawable, for its invalidations
	jobject drawable; // global reference to the android.graphics.drawable.Drawable
	int width;
	int height;
};

G_DEFINE_TYPE(AtlCompoundDrawable, atl_compound_drawable, GTK_TYPE_WIDGET)

static void atl_compound_drawable_measure(GtkWidget *widget, GtkOrientation orientation, int for_size, int *minimum, int *natural, int *minimum_baseline, int *natural_baseline)
{
	AtlCompoundDrawable *self = ATL_COMPOUND_DRAWABLE(widget);
	*minimum = *natural = orientation == GTK_ORIENTATION_HORIZONTAL ? self->width : self->height;
}

static void atl_compound_drawable_snapshot(GtkWidget *widget, GtkSnapshot *snapshot)
{
	AtlCompoundDrawable *self = ATL_COMPOUND_DRAWABLE(widget);
	if (!self->drawable)
		return;
	JNIEnv *env = get_jni_env();
	(*env)->PushLocalFrame(env, 8); // called from GTK, which never returns to Java to free them
	GtkOrientation orientation = gtk_orientable_get_orientation(GTK_ORIENTABLE(gtk_widget_get_parent(widget)));
	gtk_snapshot_save(snapshot);
	if (orientation == GTK_ORIENTATION_HORIZONTAL)
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(0, (gtk_widget_get_height(widget) - self->height) / 2));
	else
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT((gtk_widget_get_width(widget) - self->width) / 2, 0));
	jobject canvas = J_new__GskCanvas(env, _INTPTR(snapshot));
	J__Drawable__draw(env, self->drawable, canvas);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	J__GskCanvas__finishRecording(env, canvas, self->drawable);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	gtk_snapshot_restore(snapshot);
	(*env)->PopLocalFrame(env, NULL);
}

static void compound_drawable_set(AtlCompoundDrawable *self, jobject drawable);

static void atl_compound_drawable_dispose(GObject *object)
{
	compound_drawable_set(ATL_COMPOUND_DRAWABLE(object), NULL);
	G_OBJECT_CLASS(atl_compound_drawable_parent_class)->dispose(object);
}

static void atl_compound_drawable_class_init(AtlCompoundDrawableClass *class)
{
	G_OBJECT_CLASS(class)->dispose = atl_compound_drawable_dispose;
	GTK_WIDGET_CLASS(class)->measure = atl_compound_drawable_measure;
	GTK_WIDGET_CLASS(class)->snapshot = atl_compound_drawable_snapshot;
}

static void atl_compound_drawable_init(AtlCompoundDrawable *self)
{
}

static void invalidate_contents_cb(GdkPaintable *paintable, GtkWidget *widget)
{
	gtk_widget_queue_draw(widget);
}

static void compound_drawable_set(AtlCompoundDrawable *self, jobject drawable)
{
	JNIEnv *env = get_jni_env();
	if (self->paintable)
		g_signal_handlers_disconnect_by_func(self->paintable, invalidate_contents_cb, self);
	g_clear_object(&self->paintable);
	if (self->drawable)
		(*env)->DeleteGlobalRef(env, self->drawable);
	self->drawable = NULL;
	self->width = self->height = 0;
	if (!drawable)
		return;
	self->drawable = (*env)->NewGlobalRef(env, drawable);
	GdkPaintable *paintable = _PTR(_GET_LONG_FIELD(drawable, "paintable"));
	if (paintable) {
		self->paintable = g_object_ref(paintable);
		g_signal_connect_object(paintable, "invalidate-contents", G_CALLBACK(invalidate_contents_cb), self, 0);
	}
	jobject bounds = _GET_OBJ_FIELD(drawable, "mBounds", "Landroid/graphics/Rect;");
	self->width = MAX(0, _GET_INT_FIELD(bounds, "right") - _GET_INT_FIELD(bounds, "left"));
	self->height = MAX(0, _GET_INT_FIELD(bounds, "bottom") - _GET_INT_FIELD(bounds, "top"));
	(*env)->DeleteLocalRef(env, bounds);
}

/* the compound drawable before (first == TRUE) or after the label in the box */
static void box_set_compound_drawable(GtkWidget *box, gboolean first, jobject drawable)
{
	GtkWidget *child = first ? gtk_widget_get_first_child(box) : gtk_widget_get_last_child(box);
	if (!ATL_IS_COMPOUND_DRAWABLE(child)) {
		if (!drawable)
			return;
		child = g_object_new(ATL_TYPE_COMPOUND_DRAWABLE, NULL);
		if (first)
			gtk_widget_insert_after(child, box, NULL);
		else
			gtk_widget_insert_before(child, box, NULL);
	}
	compound_drawable_set(ATL_COMPOUND_DRAWABLE(child), drawable);
	gtk_widget_set_visible(child, drawable != NULL);
	gtk_widget_queue_resize(child);
}

/* the box holds the label with at most one drawable before and one after it: left and right side by side,
 * else top and bottom above each other */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setCompoundDrawables(JNIEnv *env, jobject this, jlong widget_ptr, jobject left, jobject top, jobject right, jobject bottom)
{
	GtkWidget *box = GTK_WIDGET(_PTR(widget_ptr));
	/* without drawables side by side too, where the text has the whole height for its gravity */
	gboolean vertical = !left && !right && (top || bottom);
	gtk_orientable_set_orientation(GTK_ORIENTABLE(box), vertical ? GTK_ORIENTATION_VERTICAL : GTK_ORIENTATION_HORIZONTAL);
	/* AOSP: the text has the space between the paddings of the drawables, the gravity places it there */
	GtkLabel *label = box_get_label(env, box);
	if (label)
		gtk_widget_set_vexpand(GTK_WIDGET(label), vertical);
	box_set_compound_drawable(box, TRUE, left ?: top);
	box_set_compound_drawable(box, FALSE, right ?: bottom);
}

/* TextView.setTextIsSelectable(): the GtkLabel lets the user select (and copy) its text */
JNIEXPORT void JNICALL Java_android_widget_TextView_native_1setSelectable(JNIEnv *env, jobject this, jlong widget_ptr, jboolean selectable)
{
	GtkWidget *widget = _PTR(widget_ptr);
	GtkLabel *label = box_get_label(env, widget);
	if (!label)
		return;
	gtk_label_set_selectable(label, selectable);
}
