#ifndef ATL_EDIT_H
#define ATL_EDIT_H

#include <gtk/gtk.h>

/** AtlEdit:
 * The widget of an EditText. A single line (or a password) is edited in a GtkText, a text of several lines in a
 * GtkTextView, because a GtkText cannot show a line break. The one in use is made when the EditText says which it
 * needs; text, selection, size and hint go along when that changes. Offsets are in characters. */
G_DECLARE_FINAL_TYPE(AtlEdit, atl_edit, ATL, EDIT, GtkWidget)

struct atl_edit_callbacks {
	void (*changed)(AtlEdit *edit, const char *text);
	void (*selection_changed)(AtlEdit *edit);
	/* the text to insert instead of the given one (to be freed), or NULL to insert that */
	char *(*filter)(AtlEdit *edit, const char *text, int length, int position);
	void (*enter)(AtlEdit *edit);
};

GtkWidget *atl_edit_new(const struct atl_edit_callbacks *callbacks);

/* the GtkText or the GtkTextView, which has the keyboard focus and the gestures; any other widget is returned as it is */
GtkWidget *atl_edit_inner(GtkWidget *widget);

gboolean atl_edit_get_multiline(AtlEdit *edit);
void atl_edit_set_multiline(AtlEdit *edit, gboolean multiline);
char *atl_edit_get_text(AtlEdit *edit);
void atl_edit_set_text(AtlEdit *edit, const char *text);
void atl_edit_replace_text(AtlEdit *edit, int start, int end, const char *text);
void atl_edit_get_selection(AtlEdit *edit, int *start, int *end);
void atl_edit_select(AtlEdit *edit, int start, int end);
void atl_edit_set_filtered(AtlEdit *edit, gboolean filtered);
void atl_edit_set_editable(AtlEdit *edit, gboolean editable);
void atl_edit_set_password(AtlEdit *edit, gboolean password);
void atl_edit_set_hint(AtlEdit *edit, const char *hint);
const char *atl_edit_get_hint(AtlEdit *edit);
void atl_edit_set_hint_color(AtlEdit *edit, guint32 argb);
void atl_edit_set_text_size(AtlEdit *edit, float size);
void atl_edit_set_alignment(AtlEdit *edit, float xalign, float yalign);
float atl_edit_get_yalign(AtlEdit *edit);
/* the height limits in lines of a text of several lines, -1 for none */
void atl_edit_set_lines(AtlEdit *edit, int min_lines, int max_lines);
/* the height the text needs at the given width */
int atl_edit_get_content_height(AtlEdit *edit, int width);
/* the cursor's rectangle in the edit's coordinates */
gboolean atl_edit_get_cursor(AtlEdit *edit, graphene_rect_t *rect);

/* the offset closest to a point in the edit's coordinates */
int atl_edit_get_offset_at(AtlEdit *edit, float x, float y);

/* the look of a part of a text of several lines (the character spans); they replace the ones from before */
enum atl_edit_style {
	ATL_EDIT_FOREGROUND, /* value: ARGB */
	ATL_EDIT_BACKGROUND, /* value: ARGB */
	ATL_EDIT_WEIGHT,     /* value: the weight */
	ATL_EDIT_ITALIC,
	ATL_EDIT_UNDERLINE,
	ATL_EDIT_STRIKETHROUGH,
	ATL_EDIT_SCALE, /* value: thousandths */
	ATL_EDIT_MONOSPACE,
};
struct atl_edit_span {
	int style, start, end, value;
};
void atl_edit_set_spans(AtlEdit *edit, const struct atl_edit_span *spans, int count);

#endif
