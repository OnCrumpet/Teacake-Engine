#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"

#include "../views/AndroidLayout.h"
#include "../widgets/WrapperWidget.h"

#include "../generated_headers/android_view_View.h"
#include "../generated_headers/android_view_ViewGroup.h"

extern int snapshot_in_progress;

/* Compose adds the view of a ripple while the page is drawn. GTK then wants a layout first and would leave the page
 * out from there on: it is drawn as it was laid out, and laid out again for the next frame. */
static void children_changed(GtkWidget *parent)
{
	if (!snapshot_in_progress)
		return;
	atl_ensure_widget_snapshotability(parent);
	atl_safe_gtk_widget_queue_resize(parent);
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1addView(JNIEnv *env, jobject this, jlong widget, jlong child, jint index, jobject layout_params)
{
	if (layout_params) {
		/*
		GtkWidget *_child = gtk_widget_get_parent(GTK_WIDGET(_PTR(child)));
		jint child_width = -1;
		jint child_height = -1;

		jint child_width = _GET_INT_FIELD(layout_params, "width");
		jint child_height = _GET_INT_FIELD(layout_params, "height");

		jint child_gravity = _GET_INT_FIELD(layout_params, "gravity");

		if(child_width > 0)
			g_object_set(G_OBJECT(_child), "width-request", child_width, NULL);
		if(child_height > 0)
			g_object_set(G_OBJECT(_child), "height-request", child_height, NULL);

		if(child_gravity != -1) {
			printf(":::-: setting child gravity: %d", child_gravity);
			Java_android_view_View_setGravity(env, child, child_gravity);
		}*/
	}
	GtkWidget *parent = _PTR(widget);
	GtkWidget *child_wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(child)));
	/* the index counts the siblings below the child, which can be a child of this parent already (new z) */
	GtkWidget *iter = gtk_widget_get_first_child(parent);
	while (iter && (iter == child_wrapper || index > 0)) {
		if (iter != child_wrapper)
			index--;
		iter = gtk_widget_get_next_sibling(iter);
	}
	if (gtk_widget_get_parent(child_wrapper) == parent && gtk_widget_get_next_sibling(child_wrapper) == iter)
		return;
	gtk_widget_insert_before(child_wrapper, parent, iter);
	children_changed(parent);
	wrapper_widget_update_overflow(child_wrapper);
	/* GTK only adds the parent's INSENSITIVE state on reparenting, it never clears it. A view moved
	 * out of an insensitive (INVISIBLE) container would stay untouchable, so recompute the state. */
	if (gtk_widget_get_sensitive(child_wrapper) && gtk_widget_is_sensitive(parent) && !gtk_widget_is_sensitive(child_wrapper)) {
		gtk_widget_set_sensitive(child_wrapper, FALSE);
		gtk_widget_set_sensitive(child_wrapper, TRUE);
	}
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1removeView(JNIEnv *env, jobject this, jlong widget, jlong child)
{
	gtk_widget_unparent(gtk_widget_get_parent(GTK_WIDGET(_PTR(child))));
	children_changed(GTK_WIDGET(_PTR(widget)));
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1drawChildren(JNIEnv *env, jobject this, jlong widget_ptr, jlong snapshot_ptr)
{
	WrapperWidget *wrapper = view_drawn_wrapper(widget_ptr);
	GdkSnapshot *snapshot = GDK_SNAPSHOT(_PTR(snapshot_ptr));
	if (wrapper)
		gtk_widget_snapshot_child(&wrapper->parent_instance, wrapper->child, snapshot);
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1drawChildrenInJava(JNIEnv *env, jobject this, jlong widget_ptr)
{
	WrapperWidget *wrapper = view_drawn_wrapper(widget_ptr);
	if (wrapper && !wrapper->children_canvas)
		wrapper->children_canvas = _REF(J_new__GskCanvas(env, 0));
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1drawChild(JNIEnv *env, jobject this, jlong widget_ptr, jlong child_ptr, jlong snapshot_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *child = gtk_widget_get_parent(GTK_WIDGET(_PTR(child_ptr)));
	GdkSnapshot *snapshot = GDK_SNAPSHOT(_PTR(snapshot_ptr));
	if (drawing_child_of != widget)
		gtk_widget_queue_draw(child); // FIXME: why didn't compose UI invalidate the child?
	wrapper_widget_snapshot_shadow(widget, child, snapshot);
	gtk_widget_snapshot_child(widget, child, snapshot);
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1offsetRect(JNIEnv *env, jobject this, jlong from_widget_ptr, jlong to_widget_ptr, jobject rect)
{
	GtkWidget *from_widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(from_widget_ptr)));
	GtkWidget *to_widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(to_widget_ptr)));

	graphene_point_t point_in = {_GET_INT_FIELD(rect, "left"), _GET_INT_FIELD(rect, "top")};
	graphene_point_t point_out;
	if (gtk_widget_compute_point(from_widget, to_widget, &point_in, &point_out)) {
		_SET_INT_FIELD(rect, "left", point_out.x);
		_SET_INT_FIELD(rect, "top", point_out.y);
		_SET_INT_FIELD(rect, "right", _GET_INT_FIELD(rect, "right") + point_out.x - point_in.x);
		_SET_INT_FIELD(rect, "bottom", _GET_INT_FIELD(rect, "bottom") + point_out.y - point_in.y);
	}
}

/* FOCUS_BLOCK_DESCENDANTS: can-focus of the group's widget covers its descendants, while the group itself
 * takes the focus through its wrapper. FOCUS_AFTER_DESCENDANTS: see wrapper_widget_focus() */
JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1setBlockDescendantsFocus(JNIEnv *env, jobject this, jlong widget_ptr, jboolean block, jboolean after_descendants)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	if (WRAPPER_IS_WIDGET(wrapper))
		WRAPPER_WIDGET(wrapper)->focus_after_descendants = after_descendants;
	if (block == GPOINTER_TO_INT(g_object_get_data(G_OBJECT(widget), "atl-block-descendants")))
		return;
	g_object_set_data(G_OBJECT(widget), "atl-block-descendants", GINT_TO_POINTER(block));
	gtk_widget_set_can_focus(widget, !block && !g_object_get_data(G_OBJECT(widget), "atl-not-focusable"));
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1setClipToPadding(JNIEnv *env, jobject this, jlong widget_ptr, jboolean clip_to_padding)
{
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	WRAPPER_WIDGET(wrapper)->clip_to_padding = clip_to_padding;
	gtk_widget_queue_draw(GTK_WIDGET(_PTR(widget_ptr)));
}

JNIEXPORT void JNICALL Java_android_view_ViewGroup_native_1setClipChildren(JNIEnv *env, jobject this, jlong widget_ptr, jboolean clip_children)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	wrapper->clip_children = clip_children;
	for (GtkWidget *child = gtk_widget_get_first_child(GTK_WIDGET(_PTR(widget_ptr))); child; child = gtk_widget_get_next_sibling(child)) {
		if (WRAPPER_IS_WIDGET(child))
			wrapper_widget_update_overflow(child);
	}
	gtk_widget_queue_draw(GTK_WIDGET(wrapper));
}
