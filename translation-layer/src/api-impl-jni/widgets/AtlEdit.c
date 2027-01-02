#include <string.h>
#include <math.h>

#include "../util.h"
#include "AtlEdit.h"

/* A GtkTextView asks for the height its text had at the last width; the AtlEdit measures the text itself, and gives
 * the view what the app's layout grants, which may be less (the text scrolls then). */
G_DECLARE_FINAL_TYPE(AtlTextView, atl_text_view, ATL, TEXT_VIEW, GtkTextView)
struct _AtlTextView {
	GtkTextView parent_instance;
};
G_DEFINE_TYPE(AtlTextView, atl_text_view, GTK_TYPE_TEXT_VIEW)

static void atl_text_view_measure(GtkWidget *widget, GtkOrientation orientation, int for_size, int *minimum, int *natural, int *minimum_baseline, int *natural_baseline)
{
	*minimum = *natural = 0;
}

static void atl_text_view_class_init(AtlTextViewClass *class)
{
	GTK_WIDGET_CLASS(class)->measure = atl_text_view_measure;
}

static void atl_text_view_init(AtlTextView *view)
{
}

struct _AtlEdit {
	GtkWidget parent_instance;
	const struct atl_edit_callbacks *callbacks;

	GtkWidget *text; /* the GtkText of a single line, or NULL */

	/* the GtkTextView of several lines and what belongs to it, or NULL */
	GtkWidget *scroller;
	GtkWidget *view;
	GtkWidget *hint_label;
	GtkTextBuffer *buffer;
	guint scroll_policy_idle;
	PangoAttrList *span_attributes; /* of the spans, for measuring */
	GPtrArray *span_tags;
	gboolean composing;

	char *hint;
	guint32 hint_color;
	gboolean has_hint_color;
	float text_size;
	float xalign, yalign;
	int min_lines, max_lines;
	gboolean editable, filtered, password;
	gboolean replacing; /* in atl_edit_replace_text(), which reports the change when it is complete */

	/* the last measures of the text; the serial counts what changes them */
	guint serial;
	guint height_serial;
	int height_width, height, baseline, line_height;
	guint width_serial;
	int width;
	int given_height; /* at the last allocation */
};
G_DEFINE_TYPE(AtlEdit, atl_edit, GTK_TYPE_WIDGET)

GtkWidget *atl_edit_inner(GtkWidget *widget)
{
	if (!widget || !ATL_IS_EDIT(widget))
		return widget;
	AtlEdit *edit = ATL_EDIT(widget);
	return edit->text ? edit->text : edit->view;
}

gboolean atl_edit_get_multiline(AtlEdit *edit)
{
	return edit->view != NULL;
}

/* ---- measuring ---- */

/* the GtkTextView breaks its lines one pixel earlier than its width, to leave room for the cursor at a line's end
 * (gtktextview.c, SPACE_FOR_CURSOR) */
#define CURSOR_ROOM 1

static PangoLayout *make_layout(AtlEdit *edit, int width)
{
	char *text = atl_edit_get_text(edit);
	PangoLayout *layout = gtk_widget_create_pango_layout(edit->view, text);
	g_free(text);
	if (edit->span_attributes)
		pango_layout_set_attributes(layout, edit->span_attributes);
	pango_layout_set_wrap(layout, PANGO_WRAP_WORD_CHAR);
	pango_layout_set_width(layout, width < 0 ? -1 : MAX(width, 1) * PANGO_SCALE);
	return layout;
}

/* like GtkTextLayout: the sum of the paragraphs' heights in whole pixels. It wraps a line with the cursor at its end
 * like one without it. */
static void measure_height(AtlEdit *edit, int width)
{
	if (edit->height_serial == edit->serial && edit->height_width == width)
		return;
	PangoLayout *layout = make_layout(edit, width < 0 ? -1 : width - CURSOR_ROOM);
	PangoLayoutIter *iter = pango_layout_get_iter(layout);
	int height = 0, paragraph = 0;
	int line_height = 0;
	edit->baseline = PANGO_PIXELS(pango_layout_iter_get_baseline(iter));
	do {
		PangoRectangle line;
		pango_layout_iter_get_line_extents(iter, NULL, &line);
		if (pango_layout_iter_get_line_readonly(iter)->is_paragraph_start) {
			height += PANGO_PIXELS(paragraph);
			paragraph = 0;
		}
		if (!line_height)
			line_height = PANGO_PIXELS(line.height);
		paragraph += line.height;
	} while (pango_layout_iter_next_line(iter));
	height += PANGO_PIXELS(paragraph);
	pango_layout_iter_free(iter);
	g_object_unref(layout);
	edit->height = height;
	edit->line_height = line_height;
	edit->height_width = width;
	edit->height_serial = edit->serial;
}

static int measure_width(AtlEdit *edit)
{
	if (edit->width_serial != edit->serial) {
		PangoLayout *layout = make_layout(edit, -1);
		PangoRectangle extents;
		pango_layout_get_extents(layout, NULL, &extents);
		g_object_unref(layout);
		edit->width = PANGO_PIXELS_CEIL(extents.width) + CURSOR_ROOM;
		edit->width_serial = edit->serial;
	}
	return edit->width;
}

int atl_edit_get_content_height(AtlEdit *edit, int width)
{
	if (!edit->view)
		return 0;
	measure_height(edit, width);
	int height = edit->height;
	if (gtk_widget_get_child_visible(edit->hint_label)) {
		int hint_height, minimum_width;
		gtk_widget_measure(edit->hint_label, GTK_ORIENTATION_HORIZONTAL, -1, &minimum_width, NULL, NULL, NULL);
		gtk_widget_measure(edit->hint_label, GTK_ORIENTATION_VERTICAL, width < 0 ? -1 : MAX(width, minimum_width), NULL, &hint_height, NULL, NULL);
		height = MAX(height, hint_height);
	}
	return height;
}

static void atl_edit_measure(GtkWidget *widget, GtkOrientation orientation, int for_size, int *minimum, int *natural, int *minimum_baseline, int *natural_baseline)
{
	AtlEdit *edit = ATL_EDIT(widget);
	if (edit->text) {
		gtk_widget_measure(edit->text, orientation, for_size, minimum, natural, minimum_baseline, natural_baseline);
		return;
	}
	*minimum = 0;
	if (orientation == GTK_ORIENTATION_HORIZONTAL) {
		*natural = measure_width(edit);
		if (gtk_widget_get_child_visible(edit->hint_label)) {
			int hint_width;
			gtk_widget_measure(edit->hint_label, GTK_ORIENTATION_HORIZONTAL, -1, NULL, &hint_width, NULL, NULL);
			*natural = MAX(*natural, hint_width);
		}
		return;
	}
	int height = atl_edit_get_content_height(edit, for_size);
	if (edit->max_lines > 0)
		height = MIN(height, edit->max_lines * edit->line_height);
	if (edit->min_lines > 0)
		height = MAX(height, edit->min_lines * edit->line_height);
	*natural = height;
	*natural_baseline = edit->baseline;
	*minimum_baseline = 0; // as the minimum height
}

static GtkSizeRequestMode atl_edit_get_request_mode(GtkWidget *widget)
{
	return ATL_EDIT(widget)->text ? GTK_SIZE_REQUEST_CONSTANT_SIZE : GTK_SIZE_REQUEST_HEIGHT_FOR_WIDTH;
}

static void atl_edit_size_allocate(GtkWidget *widget, int width, int height, int baseline)
{
	AtlEdit *edit = ATL_EDIT(widget);
	if (edit->text) {
		gtk_widget_size_allocate(edit->text, &(GtkAllocation){0, 0, width, height}, baseline);
		return;
	}
	/* the vertical gravity, when the text leaves room */
	int y = 0;
	if (edit->yalign > 0)
		y = MAX(0, (int)((height - atl_edit_get_content_height(edit, width)) * edit->yalign));
	/* A new line first scrolls the view up, then the app gives it more room; the GtkTextView does not look at its scroll
	 * position while it still moves there, and would stay scrolled in a text that fits. */
	GtkAdjustment *adjustment = gtk_scrolled_window_get_vadjustment(GTK_SCROLLED_WINDOW(edit->scroller));
	if (gtk_adjustment_get_value(adjustment) != 0 && atl_edit_get_content_height(edit, width) <= height)
		gtk_adjustment_set_value(adjustment, 0);
	edit->given_height = height;
	gtk_widget_size_allocate(edit->scroller, &(GtkAllocation){0, y, width, height - y}, -1);
	if (gtk_widget_get_child_visible(edit->hint_label)) {
		int minimum_width, minimum_height;
		gtk_widget_measure(edit->hint_label, GTK_ORIENTATION_HORIZONTAL, -1, &minimum_width, NULL, NULL, NULL);
		int hint_width = MAX(width, minimum_width);
		gtk_widget_measure(edit->hint_label, GTK_ORIENTATION_VERTICAL, hint_width, &minimum_height, NULL, NULL, NULL);
		gtk_widget_size_allocate(edit->hint_label, &(GtkAllocation){0, y, hint_width, MAX(height - y, minimum_height)}, -1);
	}
}

static void content_changed(AtlEdit *edit)
{
	edit->serial++;
	gtk_widget_queue_resize(GTK_WIDGET(edit));
}

static void atl_edit_css_changed(GtkWidget *widget, GtkCssStyleChange *change)
{
	GTK_WIDGET_CLASS(atl_edit_parent_class)->css_changed(widget, change);
	ATL_EDIT(widget)->serial++; /* the font may be another one */
}

/* ---- focus: the AtlEdit stands for the widget in it ---- */

static gboolean atl_edit_grab_focus(GtkWidget *widget)
{
	return gtk_widget_grab_focus(atl_edit_inner(widget));
}

static gboolean atl_edit_focus(GtkWidget *widget, GtkDirectionType direction)
{
	GtkWidget *inner = atl_edit_inner(widget);
	if (gtk_widget_has_focus(inner) || !gtk_widget_get_can_focus(widget))
		return FALSE;
	return gtk_widget_grab_focus(inner);
}

static void on_has_focus(GObject *inner, GParamSpec *pspec, AtlEdit *edit)
{
	g_object_notify(G_OBJECT(edit), "has-focus");
}

/* ---- the hint of several lines ---- */

static void update_hint(AtlEdit *edit)
{
	if (edit->text) {
		gtk_text_set_placeholder_text(GTK_TEXT(edit->text), edit->hint);
	} else {
		gboolean visible = edit->hint && *edit->hint && !edit->composing && gtk_text_buffer_get_char_count(edit->buffer) == 0;
		gtk_label_set_text(GTK_LABEL(edit->hint_label), edit->hint ? edit->hint : "");
		gboolean rtl = edit->hint && pango_find_base_dir(edit->hint, -1) == PANGO_DIRECTION_RTL;
		gtk_label_set_xalign(GTK_LABEL(edit->hint_label), rtl ? 1 - edit->xalign : edit->xalign);
		if (visible != gtk_widget_get_child_visible(edit->hint_label)) {
			gtk_widget_set_child_visible(edit->hint_label, visible);
			gtk_widget_queue_resize(GTK_WIDGET(edit));
		}
	}
	/* the placeholder is an internal label of the GtkText, which neither a style provider nor the attributes of the
	 * entry reach, so the hint color and the text's attributes go to the label */
	for (GtkWidget *child = edit->text ? gtk_widget_get_first_child(edit->text) : edit->hint_label; child; child = edit->text ? gtk_widget_get_next_sibling(child) : NULL) {
		if (!GTK_IS_LABEL(child))
			continue;
		if (edit->text && edit->hint && pango_find_base_dir(edit->hint, -1) == PANGO_DIRECTION_RTL)
			gtk_label_set_xalign(GTK_LABEL(child), 1 - edit->xalign);
		PangoAttrList *text_attributes = edit->text ? gtk_text_get_attributes(GTK_TEXT(edit->text)) : NULL;
		PangoAttrList *attributes = text_attributes ? pango_attr_list_copy(text_attributes) : pango_attr_list_new();
		if (edit->has_hint_color) {
			guint32 color = edit->hint_color;
			pango_attr_list_change(attributes, pango_attr_foreground_new(((color >> 16) & 0xff) * 257, ((color >> 8) & 0xff) * 257, (color & 0xff) * 257));
			pango_attr_list_change(attributes, pango_attr_foreground_alpha_new(MAX(1, ((color >> 24) & 0xff) * 257)));
		}
		gtk_label_set_attributes(GTK_LABEL(child), attributes);
		pango_attr_list_unref(attributes);
	}
}

void atl_edit_set_hint(AtlEdit *edit, const char *hint)
{
	g_free(edit->hint);
	edit->hint = g_strdup(hint);
	update_hint(edit);
}

const char *atl_edit_get_hint(AtlEdit *edit)
{
	return edit->hint;
}

void atl_edit_set_hint_color(AtlEdit *edit, guint32 argb)
{
	edit->hint_color = argb;
	edit->has_hint_color = TRUE;
	update_hint(edit);
}

/* ---- the text ---- */

static void on_text_changed(GtkEditable *text, AtlEdit *edit)
{
	if (!edit->replacing)
		edit->callbacks->changed(edit, gtk_editable_get_text(text));
}

static void on_text_selection(GObject *text, GParamSpec *pspec, AtlEdit *edit)
{
	if (!edit->replacing)
		edit->callbacks->selection_changed(edit);
}

static void on_text_activate(GtkText *text, AtlEdit *edit)
{
	edit->callbacks->enter(edit);
}

/* InputFilters: if they change what is about to be inserted, insert the filtered text instead (the pattern from the
 * GtkEditable documentation) */
static void on_text_insert(GtkEditable *text, const char *inserted, int length, int *position, AtlEdit *edit)
{
	if (!edit->filtered)
		return;
	char *filtered = edit->callbacks->filter(edit, inserted, length, *position);
	if (!filtered)
		return;
	g_signal_handlers_block_by_func(text, on_text_insert, edit);
	gtk_editable_insert_text(text, filtered, -1, position);
	g_signal_handlers_unblock_by_func(text, on_text_insert, edit);
	g_signal_stop_emission_by_name(text, "insert-text");
	g_free(filtered);
}

static void on_buffer_insert(GtkTextBuffer *buffer, GtkTextIter *location, char *inserted, int length, AtlEdit *edit)
{
	if (!edit->filtered)
		return;
	char *filtered = edit->callbacks->filter(edit, inserted, length, gtk_text_iter_get_offset(location));
	if (!filtered)
		return;
	g_signal_stop_emission_by_name(buffer, "insert-text");
	g_signal_handlers_block_by_func(buffer, on_buffer_insert, edit);
	gtk_text_buffer_insert(buffer, location, filtered, -1); // sets the location behind the text
	g_signal_handlers_unblock_by_func(buffer, on_buffer_insert, edit);
	g_free(filtered);
}

static void on_buffer_changed(GtkTextBuffer *buffer, AtlEdit *edit)
{
	content_changed(edit);
	update_hint(edit);
	if (edit->replacing)
		return;
	char *text = atl_edit_get_text(edit);
	edit->callbacks->changed(edit, text);
	g_free(text);
}

static void on_buffer_mark_set(GtkTextBuffer *buffer, GtkTextIter *location, GtkTextMark *mark, AtlEdit *edit)
{
	if (mark == gtk_text_buffer_get_insert(buffer) || mark == gtk_text_buffer_get_selection_bound(buffer))
		if (!edit->replacing)
			edit->callbacks->selection_changed(edit);
}

/* typing moves the cursor without setting the mark */
static void on_buffer_cursor(GObject *buffer, GParamSpec *pspec, AtlEdit *edit)
{
	if (!edit->replacing)
		edit->callbacks->selection_changed(edit);
}

static void on_preedit_changed(GtkTextView *view, char *preedit, AtlEdit *edit)
{
	edit->composing = preedit && *preedit;
	update_hint(edit);
}

/* Enter goes to the EditText like in a single line: a listener may take it, otherwise it types the line break. The
 * input method comes first: Enter also ends a composition. */
static gboolean on_view_key(GtkEventControllerKey *controller, guint keyval, guint keycode, GdkModifierType state, AtlEdit *edit)
{
	if (keyval != GDK_KEY_Return && keyval != GDK_KEY_KP_Enter && keyval != GDK_KEY_ISO_Enter)
		return GDK_EVENT_PROPAGATE;
	if (!edit->editable)
		return GDK_EVENT_PROPAGATE;
	GdkEvent *event = gtk_event_controller_get_current_event(GTK_EVENT_CONTROLLER(controller));
	if (!gtk_text_view_im_context_filter_keypress(GTK_TEXT_VIEW(edit->view), event))
		edit->callbacks->enter(edit);
	return GDK_EVENT_STOP;
}

/* a GtkScrolledWindow without scrollbars takes the wheel even when there is nothing to scroll; a scrolling view
 * around the EditText should get it then */
static gboolean update_scroll_policy(gpointer user_data)
{
	AtlEdit *edit = ATL_EDIT(user_data);
	edit->scroll_policy_idle = 0;
	if (edit->scroller) {
		GtkAdjustment *adjustment = gtk_scrolled_window_get_vadjustment(GTK_SCROLLED_WINDOW(edit->scroller));
		gboolean scrolls = gtk_adjustment_get_upper(adjustment) > gtk_adjustment_get_page_size(adjustment);
		gtk_scrolled_window_set_policy(GTK_SCROLLED_WINDOW(edit->scroller), GTK_POLICY_EXTERNAL, scrolls ? GTK_POLICY_EXTERNAL : GTK_POLICY_NEVER);
	}
	return G_SOURCE_REMOVE;
}

static void on_scroll_range(GtkAdjustment *adjustment, AtlEdit *edit)
{
	GtkPolicyType policy;
	gtk_scrolled_window_get_policy(GTK_SCROLLED_WINDOW(edit->scroller), NULL, &policy);
	gboolean scrolls = gtk_adjustment_get_upper(adjustment) > gtk_adjustment_get_page_size(adjustment);
	if (scrolls != (policy == GTK_POLICY_EXTERNAL) && !edit->scroll_policy_idle)
		edit->scroll_policy_idle = g_idle_add(update_scroll_policy, edit);
}

/* the GtkTextView may scroll to the cursor only after the view got its room for a new line, and would leave the first
 * lines of a text that fits out of sight */
static void on_scrolled(GtkAdjustment *adjustment, AtlEdit *edit)
{
	if (gtk_adjustment_get_value(adjustment) != 0 && edit->given_height > 0 && atl_edit_get_content_height(edit, gtk_widget_get_width(GTK_WIDGET(edit))) <= edit->given_height)
		gtk_adjustment_set_value(adjustment, 0);
}

static void apply_text_size(AtlEdit *edit)
{
	if (edit->text_size <= 0)
		return;
	if (edit->text) {
		PangoAttrList *old_attributes = gtk_text_get_attributes(GTK_TEXT(edit->text));
		PangoAttrList *attributes = old_attributes ? pango_attr_list_copy(old_attributes) : pango_attr_list_new();
		pango_attr_list_change(attributes, pango_attr_size_new_absolute(edit->text_size * PANGO_SCALE));
		gtk_text_set_attributes(GTK_TEXT(edit->text), attributes);
		pango_attr_list_unref(attributes);
		return;
	}
	/* a text of several lines (also an empty one) and its hint inherit the size */
	char size[G_ASCII_DTOSTR_BUF_SIZE];
	g_ascii_formatd(size, sizeof(size), "%.3f", edit->text_size);
	char *css = g_strdup_printf("font-size: %spx;", size);
	atl_widget_set_css(GTK_WIDGET(edit), "atl-css-text-size", css);
	g_free(css);
	content_changed(edit);
}

void atl_edit_set_text_size(AtlEdit *edit, float size)
{
	edit->text_size = size;
	apply_text_size(edit);
}

static void apply_alignment(AtlEdit *edit)
{
	if (edit->text) {
		gtk_editable_set_alignment(GTK_EDITABLE(edit->text), edit->xalign);
		update_hint(edit);
		return;
	}
	gtk_text_view_set_justification(GTK_TEXT_VIEW(edit->view), edit->xalign == 0.5f ? GTK_JUSTIFY_CENTER : edit->xalign == 1.f ? GTK_JUSTIFY_RIGHT : GTK_JUSTIFY_LEFT);
	update_hint(edit);
	gtk_widget_queue_allocate(GTK_WIDGET(edit));
}

void atl_edit_set_alignment(AtlEdit *edit, float xalign, float yalign)
{
	if (edit->xalign == xalign && edit->yalign == yalign)
		return;
	edit->xalign = xalign;
	edit->yalign = yalign;
	apply_alignment(edit);
}

float atl_edit_get_yalign(AtlEdit *edit)
{
	return edit->yalign;
}

void atl_edit_set_lines(AtlEdit *edit, int min_lines, int max_lines)
{
	edit->min_lines = min_lines;
	edit->max_lines = max_lines;
}

void atl_edit_set_filtered(AtlEdit *edit, gboolean filtered)
{
	edit->filtered = filtered;
}

void atl_edit_set_editable(AtlEdit *edit, gboolean editable)
{
	edit->editable = editable;
	if (edit->text) {
		gtk_editable_set_editable(GTK_EDITABLE(edit->text), editable);
	} else {
		gtk_text_view_set_editable(GTK_TEXT_VIEW(edit->view), editable);
		gtk_text_view_set_cursor_visible(GTK_TEXT_VIEW(edit->view), editable);
	}
}

void atl_edit_set_password(AtlEdit *edit, gboolean password)
{
	edit->password = password;
	if (!edit->text)
		return;
	gtk_text_set_visibility(GTK_TEXT(edit->text), !password);
	gtk_text_set_input_purpose(GTK_TEXT(edit->text), password ? GTK_INPUT_PURPOSE_PASSWORD : GTK_INPUT_PURPOSE_FREE_FORM);
}

char *atl_edit_get_text(AtlEdit *edit)
{
	if (edit->text)
		return g_strdup(gtk_entry_buffer_get_text(gtk_text_get_buffer(GTK_TEXT(edit->text))));
	GtkTextIter start, end;
	gtk_text_buffer_get_bounds(edit->buffer, &start, &end);
	return gtk_text_buffer_get_text(edit->buffer, &start, &end, TRUE);
}

void atl_edit_set_text(AtlEdit *edit, const char *text)
{
	if (edit->text) {
		gtk_entry_buffer_set_text(gtk_text_get_buffer(GTK_TEXT(edit->text)), text, -1);
		return;
	}
	char *valid = g_utf8_make_valid(text, -1);
	/* undo does not bring back the text from before the app's change */
	gtk_text_buffer_begin_irreversible_action(edit->buffer);
	gtk_text_buffer_set_text(edit->buffer, valid, -1);
	gtk_text_buffer_end_irreversible_action(edit->buffer);
	g_free(valid);
	GtkTextIter start; // as the new text of a GtkText and of AOSP's EditText: the cursor is at its start
	gtk_text_buffer_get_start_iter(edit->buffer, &start);
	gtk_text_buffer_place_cursor(edit->buffer, &start);
}

/* One change, as Editable.replace() is: the app hears of it when all is done, and may then set another text at once */
void atl_edit_replace_text(AtlEdit *edit, int start, int end, const char *text)
{
	char *before = atl_edit_get_text(edit);
	gboolean outer = edit->replacing;
	edit->replacing = TRUE;
	if (edit->text) {
		GtkEditable *editable = GTK_EDITABLE(edit->text);
		int position = start;
		gtk_editable_delete_text(editable, start, end);
		gtk_editable_insert_text(editable, text, -1, &position);
		gtk_editable_set_position(editable, position);
	} else {
		char *valid = g_utf8_make_valid(text, -1);
		GtkTextIter from, to;
		gtk_text_buffer_get_iter_at_offset(edit->buffer, &from, start);
		gtk_text_buffer_get_iter_at_offset(edit->buffer, &to, end);
		gtk_text_buffer_begin_user_action(edit->buffer);
		gtk_text_buffer_delete(edit->buffer, &from, &to);
		gtk_text_buffer_insert(edit->buffer, &from, valid, -1);
		gtk_text_buffer_place_cursor(edit->buffer, &from);
		gtk_text_buffer_end_user_action(edit->buffer);
		gtk_text_view_scroll_mark_onscreen(GTK_TEXT_VIEW(edit->view), gtk_text_buffer_get_insert(edit->buffer));
		g_free(valid);
	}
	edit->replacing = outer;
	if (!outer) {
		char *after = atl_edit_get_text(edit);
		g_object_ref(edit);
		if (strcmp(before, after))
			edit->callbacks->changed(edit, after);
		edit->callbacks->selection_changed(edit);
		g_object_unref(edit);
		g_free(after);
	}
	g_free(before);
}

void atl_edit_get_selection(AtlEdit *edit, int *start, int *end)
{
	if (edit->text) {
		GtkEditable *editable = GTK_EDITABLE(edit->text);
		if (!gtk_editable_get_selection_bounds(editable, start, end))
			*start = *end = gtk_editable_get_position(editable);
		return;
	}
	GtkTextIter from, to;
	gtk_text_buffer_get_selection_bounds(edit->buffer, &from, &to);
	*start = gtk_text_iter_get_offset(&from);
	*end = gtk_text_iter_get_offset(&to);
}

void atl_edit_select(AtlEdit *edit, int start, int end)
{
	if (edit->text) {
		if (start == end)
			gtk_editable_set_position(GTK_EDITABLE(edit->text), start);
		else
			gtk_editable_select_region(GTK_EDITABLE(edit->text), start, end);
		return;
	}
	GtkTextIter bound, insert;
	gtk_text_buffer_get_iter_at_offset(edit->buffer, &bound, start);
	gtk_text_buffer_get_iter_at_offset(edit->buffer, &insert, end);
	gtk_text_buffer_select_range(edit->buffer, &insert, &bound);
	gtk_text_view_scroll_mark_onscreen(GTK_TEXT_VIEW(edit->view), gtk_text_buffer_get_insert(edit->buffer));
}

gboolean atl_edit_get_cursor(AtlEdit *edit, graphene_rect_t *rect)
{
	if (!edit->view)
		return FALSE;
	GdkRectangle strong;
	int x, y;
	gtk_text_view_get_cursor_locations(GTK_TEXT_VIEW(edit->view), NULL, &strong, NULL);
	gtk_text_view_buffer_to_window_coords(GTK_TEXT_VIEW(edit->view), GTK_TEXT_WINDOW_WIDGET, strong.x, strong.y, &x, &y);
	return gtk_widget_compute_bounds(edit->view, GTK_WIDGET(edit), rect) && (graphene_rect_init(rect, rect->origin.x + x, rect->origin.y + y, 1, strong.height), TRUE);
}

int atl_edit_get_offset_at(AtlEdit *edit, float x, float y)
{
	GtkWidget *inner = atl_edit_inner(GTK_WIDGET(edit));
	graphene_point_t point;
	if (!gtk_widget_compute_point(GTK_WIDGET(edit), inner, &GRAPHENE_POINT_INIT(x, y), &point))
		return 0;
	if (edit->text) {
		/* a GtkText tells no one but the screen readers where its letters are */
		unsigned int offset;
		GtkAccessibleTextInterface *iface = GTK_ACCESSIBLE_TEXT_GET_IFACE(edit->text);
		return iface->get_offset && iface->get_offset(GTK_ACCESSIBLE_TEXT(edit->text), &point, &offset) ? offset : 0;
	}
	int buffer_x, buffer_y;
	GtkTextIter iter;
	gtk_text_view_window_to_buffer_coords(GTK_TEXT_VIEW(edit->view), GTK_TEXT_WINDOW_WIDGET, point.x, point.y, &buffer_x, &buffer_y);
	gtk_text_view_get_iter_at_position(GTK_TEXT_VIEW(edit->view), &iter, NULL, buffer_x, buffer_y);
	/* the letter under the point; its right half belongs to the next one's edge */
	GdkRectangle letter;
	gtk_text_view_get_iter_location(GTK_TEXT_VIEW(edit->view), &iter, &letter);
	if (!gtk_text_iter_ends_line(&iter) && letter.width > 0 && buffer_x > letter.x + letter.width / 2)
		gtk_text_iter_forward_cursor_position(&iter);
	return gtk_text_iter_get_offset(&iter);
}

/* ---- spans ---- */

void atl_edit_set_spans(AtlEdit *edit, const struct atl_edit_span *spans, int count)
{
	if (!edit->view || (!count && !edit->span_tags->len))
		return;
	GtkTextTagTable *table = gtk_text_buffer_get_tag_table(edit->buffer);
	for (guint i = 0; i < edit->span_tags->len; i++)
		gtk_text_tag_table_remove(table, edit->span_tags->pdata[i]);
	g_ptr_array_set_size(edit->span_tags, 0);
	g_clear_pointer(&edit->span_attributes, pango_attr_list_unref);
	if (count)
		edit->span_attributes = pango_attr_list_new();
	char *text = atl_edit_get_text(edit);
	int length = gtk_text_buffer_get_char_count(edit->buffer);
	/* one tag for all spans of the same look: an editor's syntax colours are few, its spans many */
	GHashTable *tags = g_hash_table_new_full(g_int64_hash, g_int64_equal, g_free, NULL);
	int last_offset = 0;
	const char *last = text;
	for (int i = 0; i < count; i++) {
		const struct atl_edit_span *span = &spans[i];
		int start = CLAMP(span->start, 0, length), end = CLAMP(span->end, 0, length);
		if (start >= end)
			continue;
		gint64 look = (gint64)span->style << 32 | (guint32)span->value;
		GtkTextTag *tag = g_hash_table_lookup(tags, &look);
		if (!tag) {
			GdkRGBA rgba = {((span->value >> 16) & 0xff) / 255.f, ((span->value >> 8) & 0xff) / 255.f, (span->value & 0xff) / 255.f, ((span->value >> 24) & 0xff) / 255.f};
			switch (span->style) {
				case ATL_EDIT_FOREGROUND:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "foreground-rgba", &rgba, NULL);
					break;
				case ATL_EDIT_BACKGROUND:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "background-rgba", &rgba, NULL);
					break;
				case ATL_EDIT_WEIGHT:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "weight", span->value, NULL);
					break;
				case ATL_EDIT_ITALIC:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "style", PANGO_STYLE_ITALIC, NULL);
					break;
				case ATL_EDIT_UNDERLINE:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "underline", PANGO_UNDERLINE_SINGLE, NULL);
					break;
				case ATL_EDIT_STRIKETHROUGH:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "strikethrough", TRUE, NULL);
					break;
				case ATL_EDIT_SCALE:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "scale", span->value / 1000., NULL);
					break;
				case ATL_EDIT_MONOSPACE:
					tag = gtk_text_buffer_create_tag(edit->buffer, NULL, "family", "monospace", NULL);
					break;
				default:
					continue;
			}
			g_ptr_array_add(edit->span_tags, g_object_ref(tag));
			g_hash_table_insert(tags, g_memdup2(&look, sizeof(look)), tag);
		}
		GtkTextIter from, to;
		gtk_text_buffer_get_iter_at_offset(edit->buffer, &from, start);
		gtk_text_buffer_get_iter_at_offset(edit->buffer, &to, end);
		gtk_text_buffer_apply_tag(edit->buffer, tag, &from, &to);

		/* the same for measuring, where the look changes the size */
		PangoAttribute *attribute = NULL;
		if (span->style == ATL_EDIT_WEIGHT)
			attribute = pango_attr_weight_new(span->value);
		else if (span->style == ATL_EDIT_ITALIC)
			attribute = pango_attr_style_new(PANGO_STYLE_ITALIC);
		else if (span->style == ATL_EDIT_SCALE)
			attribute = pango_attr_scale_new(span->value / 1000.);
		else if (span->style == ATL_EDIT_MONOSPACE)
			attribute = pango_attr_family_new("monospace");
		if (attribute) {
			last = g_utf8_offset_to_pointer(last, start - last_offset);
			last_offset = start;
			attribute->start_index = last - text;
			attribute->end_index = g_utf8_offset_to_pointer(last, end - start) - text;
			pango_attr_list_insert(edit->span_attributes, attribute);
		}
	}
	g_hash_table_destroy(tags);
	g_free(text);
	content_changed(edit);
}

/* ---- one line or several ---- */

static void remove_children(AtlEdit *edit)
{
	g_clear_handle_id(&edit->scroll_policy_idle, g_source_remove);
	if (edit->text) {
		g_signal_handlers_disconnect_by_data(edit->text, edit);
		g_clear_pointer(&edit->text, gtk_widget_unparent);
	}
	if (edit->view) {
		g_signal_handlers_disconnect_by_data(edit->view, edit);
		g_signal_handlers_disconnect_by_data(edit->buffer, edit);
		g_signal_handlers_disconnect_by_data(gtk_scrolled_window_get_vadjustment(GTK_SCROLLED_WINDOW(edit->scroller)), edit);
		g_clear_pointer(&edit->hint_label, gtk_widget_unparent);
		g_clear_pointer(&edit->scroller, gtk_widget_unparent);
		edit->view = NULL;
		edit->buffer = NULL;
		edit->composing = FALSE;
		g_ptr_array_set_size(edit->span_tags, 0);
		g_clear_pointer(&edit->span_attributes, pango_attr_list_unref);
	}
}

static void make_text(AtlEdit *edit)
{
	edit->text = gtk_text_new();
	/* GTK selects the whole text when the keyboard focuses a GtkText; AOSP's Editor keeps the selection (only
	 * setSelectAllOnFocus() selects all, ArrowKeyMovementMethod.onTakeFocus() leaves it for Tab and Down) */
	g_object_set(gtk_widget_get_settings(edit->text), "gtk-entry-select-on-focus", FALSE, NULL);
	gtk_widget_set_parent(edit->text, GTK_WIDGET(edit));
}

static void connect_text(AtlEdit *edit)
{
	g_signal_connect(edit->text, "changed", G_CALLBACK(on_text_changed), edit);
	g_signal_connect(edit->text, "notify::cursor-position", G_CALLBACK(on_text_selection), edit);
	g_signal_connect(edit->text, "notify::selection-bound", G_CALLBACK(on_text_selection), edit);
	g_signal_connect(edit->text, "activate", G_CALLBACK(on_text_activate), edit);
	g_signal_connect(edit->text, "insert-text", G_CALLBACK(on_text_insert), edit);
	g_signal_connect(edit->text, "notify::has-focus", G_CALLBACK(on_has_focus), edit);
}

static void make_view(AtlEdit *edit)
{
	edit->view = g_object_new(atl_text_view_get_type(), "wrap-mode", GTK_WRAP_WORD_CHAR, NULL);
	edit->buffer = gtk_text_view_get_buffer(GTK_TEXT_VIEW(edit->view));
	edit->scroller = gtk_scrolled_window_new();
	gtk_scrolled_window_set_policy(GTK_SCROLLED_WINDOW(edit->scroller), GTK_POLICY_EXTERNAL, GTK_POLICY_NEVER);
	gtk_scrolled_window_set_child(GTK_SCROLLED_WINDOW(edit->scroller), edit->view);
	gtk_widget_set_parent(edit->scroller, GTK_WIDGET(edit));
	edit->hint_label = gtk_label_new(NULL);
	gtk_label_set_wrap(GTK_LABEL(edit->hint_label), TRUE);
	gtk_label_set_wrap_mode(GTK_LABEL(edit->hint_label), PANGO_WRAP_WORD_CHAR);
	gtk_label_set_yalign(GTK_LABEL(edit->hint_label), 0);
	gtk_widget_set_can_target(edit->hint_label, FALSE);
	gtk_widget_set_child_visible(edit->hint_label, FALSE);
	gtk_widget_set_parent(edit->hint_label, GTK_WIDGET(edit));
}

static void connect_view(AtlEdit *edit)
{
	g_signal_connect(edit->buffer, "changed", G_CALLBACK(on_buffer_changed), edit);
	g_signal_connect(edit->buffer, "mark-set", G_CALLBACK(on_buffer_mark_set), edit);
	g_signal_connect(edit->buffer, "notify::cursor-position", G_CALLBACK(on_buffer_cursor), edit);
	g_signal_connect(edit->buffer, "insert-text", G_CALLBACK(on_buffer_insert), edit);
	g_signal_connect(edit->view, "preedit-changed", G_CALLBACK(on_preedit_changed), edit);
	g_signal_connect(edit->view, "notify::has-focus", G_CALLBACK(on_has_focus), edit);
	g_signal_connect(gtk_scrolled_window_get_vadjustment(GTK_SCROLLED_WINDOW(edit->scroller)), "changed", G_CALLBACK(on_scroll_range), edit);
	g_signal_connect(gtk_scrolled_window_get_vadjustment(GTK_SCROLLED_WINDOW(edit->scroller)), "value-changed", G_CALLBACK(on_scrolled), edit);
	GtkEventController *key = gtk_event_controller_key_new();
	gtk_event_controller_set_propagation_phase(key, GTK_PHASE_CAPTURE);
	g_signal_connect(key, "key-pressed", G_CALLBACK(on_view_key), edit);
	gtk_widget_add_controller(edit->view, key);
}

void atl_edit_set_multiline(AtlEdit *edit, gboolean multiline)
{
	if (multiline == (edit->view != NULL))
		return;
	char *text = atl_edit_get_text(edit);
	int start, end;
	atl_edit_get_selection(edit, &start, &end);
	gboolean focused = gtk_widget_has_focus(atl_edit_inner(GTK_WIDGET(edit)));
	gboolean filtered = edit->filtered;
	edit->filtered = FALSE; // the text has been through the filters
	remove_children(edit);
	if (multiline)
		make_view(edit);
	else
		make_text(edit);
	/* nothing changes for the EditText: the signals are connected afterwards */
	atl_edit_set_text(edit, text);
	g_free(text);
	atl_edit_select(edit, start, end);
	if (multiline)
		connect_view(edit);
	else
		connect_text(edit);
	edit->filtered = filtered;
	atl_edit_set_editable(edit, edit->editable);
	atl_edit_set_password(edit, edit->password);
	apply_text_size(edit);
	apply_alignment(edit);
	update_hint(edit);
	content_changed(edit);
	if (focused)
		gtk_widget_grab_focus(atl_edit_inner(GTK_WIDGET(edit)));
}

/* a press beside the lines of a text that its gravity moves down */
static void on_pressed(GtkGestureClick *gesture, int n_press, double x, double y, AtlEdit *edit)
{
	if (edit->view)
		gtk_widget_grab_focus(edit->view);
}

GtkWidget *atl_edit_new(const struct atl_edit_callbacks *callbacks)
{
	AtlEdit *edit = g_object_new(atl_edit_get_type(), "focusable", TRUE, NULL);
	edit->callbacks = callbacks;
	make_text(edit);
	connect_text(edit);
	GtkGesture *click = gtk_gesture_click_new();
	g_signal_connect(click, "pressed", G_CALLBACK(on_pressed), edit);
	gtk_widget_add_controller(GTK_WIDGET(edit), GTK_EVENT_CONTROLLER(click));
	return GTK_WIDGET(edit);
}

static void atl_edit_dispose(GObject *object)
{
	remove_children(ATL_EDIT(object));
	G_OBJECT_CLASS(atl_edit_parent_class)->dispose(object);
}

static void atl_edit_finalize(GObject *object)
{
	AtlEdit *edit = ATL_EDIT(object);
	g_ptr_array_unref(edit->span_tags);
	g_free(edit->hint);
	G_OBJECT_CLASS(atl_edit_parent_class)->finalize(object);
}

static void atl_edit_class_init(AtlEditClass *class)
{
	GObjectClass *object_class = G_OBJECT_CLASS(class);
	GtkWidgetClass *widget_class = GTK_WIDGET_CLASS(class);
	object_class->dispose = atl_edit_dispose;
	object_class->finalize = atl_edit_finalize;
	widget_class->measure = atl_edit_measure;
	widget_class->get_request_mode = atl_edit_get_request_mode;
	widget_class->size_allocate = atl_edit_size_allocate;
	widget_class->css_changed = atl_edit_css_changed;
	widget_class->grab_focus = atl_edit_grab_focus;
	widget_class->focus = atl_edit_focus;
	gtk_widget_class_set_css_name(widget_class, "atl-edit");
}

static void atl_edit_init(AtlEdit *edit)
{
	edit->span_tags = g_ptr_array_new_with_free_func(g_object_unref);
	edit->editable = TRUE;
	edit->min_lines = edit->max_lines = -1;
	edit->serial = 1;
}
