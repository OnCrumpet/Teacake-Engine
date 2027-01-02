#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"
#include "../views/AndroidLayout.h"

#include "AdapterView.h"
#include "WrapperWidget.h"

#include "../generated_headers/android_view_View.h"
#include "../generated_headers/android_widget_Spinner.h"

static void range_list_model_init(RangeListModel *list_model) {}
static void range_list_model_class_init(RangeListModelClass *class) {}

static guint range_list_model_get_n_items(GListModel *list_model)
{
	return (RANGE_LIST_MODEL(list_model))->n_items;
}

static gpointer range_list_model_get_item(GListModel *list_model, guint index)
{
	if (index >= RANGE_LIST_MODEL(list_model)->n_items)
		return NULL;
	RangeListItem *item = g_object_new(range_list_item_get_type(), NULL);
	item->model = RANGE_LIST_MODEL(list_model);
	return item;
}

static void range_list_model_model_init(GListModelInterface *iface)
{
	iface->get_n_items = range_list_model_get_n_items;
	iface->get_item_type = (GType (*)(GListModel *))range_list_item_get_type;
	iface->get_item = range_list_model_get_item;
}

G_DEFINE_TYPE_WITH_CODE(RangeListModel, range_list_model, G_TYPE_OBJECT,
                        G_IMPLEMENT_INTERFACE(G_TYPE_LIST_MODEL, range_list_model_model_init))

static void range_list_item_class_init(RangeListItemClass *cls) {}
static void range_list_item_init(RangeListItem *self) {}
G_DEFINE_TYPE(RangeListItem, range_list_item, G_TYPE_OBJECT)

static void bind_listitem_cb(GtkListItemFactory *factory, GtkListItem *list_item, WrapperWidget *spinner)
{
	JNIEnv *env = get_jni_env();
	jobject this = (*env)->NewLocalRef(env, spinner->jobj);
	if (!this)
		return;

	guint index = gtk_list_item_get_position(list_item);
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_list_item_get_child(list_item));
	RangeListModel *model = RANGE_LIST_ITEM(gtk_list_item_get_item(list_item))->model;
	int n_items = g_list_model_get_n_items(G_LIST_MODEL(model));
	if (index >= n_items) {
		printf("invalid index: %d >= %d\n", index, n_items);
		exit(0);
	}
	jobject view = _REF(J__SpinnerAdapter__getDropDownView(env, model->adapter, index, wrapper ? wrapper->jobj : NULL, model->jobject));
	GtkWidget *child = gtk_widget_get_parent(GTK_WIDGET(_PTR(_GET_LONG_FIELD(view, "widget"))));
	jobject background_drawable = _GET_OBJ_FIELD(this, "popupBackground", "Landroid/graphics/drawable/Drawable;");
	GdkPaintable *background_paintable = background_drawable && !_GET_BOOL_FIELD(this, "popupColored") ? GDK_PAINTABLE(_PTR(_GET_LONG_FIELD(background_drawable, "paintable"))) : NULL;
	wrapper_widget_set_background(WRAPPER_WIDGET(child), background_paintable);
	gtk_list_item_set_child(list_item, child);
	(*env)->DeleteLocalRef(env, this);
}

/* the item in the button is the spinner's selected view, in the list of the popup are the adapter's drop-down views */
static void bind_button_item_cb(GtkListItemFactory *factory, GtkListItem *list_item, WrapperWidget *spinner)
{
	JNIEnv *env = get_jni_env();
	jobject this = (*env)->NewLocalRef(env, spinner->jobj);
	if (!this)
		return;

	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_list_item_get_child(list_item));
	RangeListModel *model = RANGE_LIST_ITEM(gtk_list_item_get_item(list_item))->model;
	jobject view = (*env)->CallObjectMethod(env, this, _METHOD(_CLASS(this), "bindSelectedView", "(Landroid/widget/SpinnerAdapter;ILandroid/view/View;)Landroid/view/View;"),
	                                        model->adapter, gtk_list_item_get_position(list_item), wrapper ? wrapper->jobj : NULL);
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
	if (view) {
		GtkWidget *child = gtk_widget_get_parent(GTK_WIDGET(_PTR(_GET_LONG_FIELD(_REF(view), "widget"))));
		/* AOSP Spinner.setUpChild(): the item is centered in a spinner that is higher than it */
		jobject params = _GET_OBJ_FIELD(view, "layout_params", "Landroid/view/ViewGroup$LayoutParams;");
		bool fills = params && _GET_INT_FIELD(params, "height") == MATCH_PARENT;
		gtk_widget_set_valign(child, fills ? GTK_ALIGN_FILL : GTK_ALIGN_CENTER);
		static const GtkAlign aligns[] = {GTK_ALIGN_FILL, GTK_ALIGN_CENTER, GTK_ALIGN_END};
		gtk_widget_set_halign(child, aligns[(*env)->CallIntMethod(env, this, _METHOD(_CLASS(this), "selectedAlignment", "()I"))]);
		gtk_list_item_set_child(list_item, child);
	}
	(*env)->DeleteLocalRef(env, this);
}

static void on_selected_changed(GtkDropDown *dropdown, GParamSpec *pspec, WrapperWidget *spinner)
{
	JNIEnv *env = get_jni_env();
	guint index = gtk_drop_down_get_selected(dropdown);
	if (index == GTK_INVALID_LIST_POSITION)
		return;
	jobject this = (*env)->NewLocalRef(env, spinner->jobj);
	if (!this)
		return;
	(*env)->CallVoidMethod(env, this, _METHOD(_CLASS(this), "onItemChosen", "(I)V"), index);
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
	(*env)->DeleteLocalRef(env, this);
}

/* GTK writes "(None)" into a drop-down without items or selection; Android's spinner is empty then (Memetro) */
static void clear_empty_label(GtkWidget *widget)
{
	GtkWidget *empty = GTK_IS_STACK(widget) ? gtk_stack_get_child_by_name(GTK_STACK(widget), "empty") : NULL;
	if (GTK_IS_LABEL(empty)) {
		gtk_label_set_label(GTK_LABEL(empty), "");
		return;
	}
	for (GtkWidget *child = gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child))
		clear_empty_label(child);
}

/* the list in the drop-down's popup */
static GtkWidget *find_list_view(GtkWidget *widget)
{
	if (GTK_IS_LIST_VIEW(widget))
		return widget;
	for (GtkWidget *child = gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child)) {
		GtkWidget *found = find_list_view(child);
		if (found)
			return found;
	}
	return NULL;
}

/* the view's background is drawn by its WrapperWidget (the View natives work on the GtkDropDown, whose parent is
 * the wrapper); the GtkToggleButton inside the GtkDropDown would paint GTK's button background over it. The arrow and
 * the padding are the background's, too, and AbsSpinner.onMeasure() leaves no room for GTK's: a
 * spinner whose app takes the background away (Smart EggTimer) is the bare item */
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
static void clear_button_background(GtkWidget *dropdown)
{
	GtkWidget *button = gtk_widget_get_first_child(dropdown);
	gtk_drop_down_set_show_arrow(GTK_DROP_DOWN(dropdown), FALSE);
	atl_widget_set_css(button, "atl-css-background", "background-image: none; background-color: #00000000; padding: 0; min-width: 0; min-height: 0; border: none; box-shadow: none;");
}
#pragma GCC diagnostic pop

JNIEXPORT jlong JNICALL Java_android_widget_Spinner_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	WrapperWidget *wrapper = g_object_ref_sink(WRAPPER_WIDGET(wrapper_widget_new()));
	GtkListItemFactory *button_factory = gtk_signal_list_item_factory_new();
	g_signal_connect(button_factory, "bind", G_CALLBACK(bind_button_item_cb), wrapper);
	GtkListItemFactory *list_factory = gtk_signal_list_item_factory_new();
	g_signal_connect(list_factory, "bind", G_CALLBACK(bind_listitem_cb), wrapper);
	RangeListModel *model = g_object_new(range_list_model_get_type(), NULL);
	GtkWidget *dropdown = gtk_drop_down_new(G_LIST_MODEL(model), NULL);
	clear_empty_label(dropdown);
	gtk_drop_down_set_factory(GTK_DROP_DOWN(dropdown), button_factory);
	gtk_drop_down_set_list_factory(GTK_DROP_DOWN(dropdown), list_factory);
	g_object_unref(button_factory);
	g_object_unref(list_factory);
	g_signal_connect(dropdown, "notify::selected", G_CALLBACK(on_selected_changed), wrapper);
	model->list_view = dropdown;
	model->jobject = _WEAK_REF(this);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), dropdown);
	wrapper_widget_set_jobject(wrapper, env, this); // after the child, like every view: it may queue the child's allocation
	gtk_widget_set_name(dropdown, "Spinner");
	clear_button_background(dropdown);
	/* a row is as high as its view wants (AOSP's ListPopupWindow measures the drop-down views): with the
	 * default GTK_SCROLL_MINIMUM the list gives each row its minimum height, which is 0 for a view */
	GtkWidget *list_view = find_list_view(dropdown);
	if (list_view) {
		gtk_scrollable_set_vscroll_policy(GTK_SCROLLABLE(list_view), GTK_SCROLL_NATURAL);
		/* and the popup as wide as its widest row, also below a narrower spinner */
		GtkWidget *scroller = gtk_widget_get_ancestor(list_view, GTK_TYPE_SCROLLED_WINDOW);
		if (scroller)
			gtk_scrolled_window_set_propagate_natural_width(GTK_SCROLLED_WINDOW(scroller), TRUE);
	}
	return _INTPTR(dropdown);
}

JNIEXPORT void JNICALL Java_android_widget_Spinner_native_1setAdapter(JNIEnv *env, jobject this, jlong widget_ptr, jobject adapter)
{
	GtkDropDown *dropdown = GTK_DROP_DOWN(_PTR(widget_ptr));
	RangeListModel *model = RANGE_LIST_MODEL(gtk_drop_down_get_model(dropdown));

	if (model->adapter)
		_UNREF(model->adapter);
	model->adapter = adapter ? _REF(adapter) : NULL;
	guint old_n_items = model->n_items;
	model->n_items = adapter ? J__Adapter__getCount(env, adapter) : 0;
	g_list_model_items_changed(G_LIST_MODEL(model), 0, old_n_items, model->n_items);
}

JNIEXPORT void JNICALL Java_android_widget_Spinner_native_1setSelection(JNIEnv *env, jobject this, jlong widget_ptr, jint position)
{
	gtk_drop_down_set_selected(GTK_DROP_DOWN(_PTR(widget_ptr)), position < 0 ? GTK_INVALID_LIST_POSITION : position);
}

JNIEXPORT void JNICALL Java_android_widget_Spinner_native_1setBackgroundDrawable(JNIEnv *env, jobject this, jlong widget_ptr, jlong paintable_ptr)
{
	Java_android_view_View_native_1setBackgroundDrawable(env, this, widget_ptr, paintable_ptr);
}

JNIEXPORT void JNICALL Java_android_widget_Spinner_native_1setBackgroundColor(JNIEnv *env, jobject this, jlong widget_ptr, jint color)
{
	Java_android_view_View_native_1setBackgroundColor(env, this, widget_ptr, color);
}

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
static void set_widget_css(GtkWidget *widget, const char *css)
{
	GtkStyleContext *context = gtk_widget_get_style_context(widget);
	GtkStyleProvider *old_provider = g_object_get_data(G_OBJECT(widget), "popup_style_provider");
	if (old_provider)
		gtk_style_context_remove_provider(context, old_provider);
	GtkCssProvider *provider = NULL;
	if (css) {
		provider = gtk_css_provider_new();
		gtk_css_provider_load_from_string(provider, css);
		gtk_style_context_add_provider(context, GTK_STYLE_PROVIDER(provider), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
	}
	g_object_set_data_full(G_OBJECT(widget), "popup_style_provider", provider, g_object_unref);
}
#pragma GCC diagnostic pop

JNIEXPORT void JNICALL Java_android_widget_Spinner_native_1setPopupColor(JNIEnv *env, jobject this, jlong widget_ptr, jint color, jboolean dark)
{
	GtkWidget *list_view = find_list_view(GTK_WIDGET(_PTR(widget_ptr)));
	GtkWidget *popover = list_view ? gtk_widget_get_ancestor(list_view, GTK_TYPE_POPOVER) : NULL;
	if (!popover)
		return;
	g_autofree char *contents_css = color ? g_strdup_printf("* { background: #%06x; }", color & 0xFFFFFF) : NULL;
	/* the color of the rows' text is the app's; GTK marks the chosen row and the one under the pointer with this one */
	g_autofree char *list_css = color ? g_strdup_printf("* { background: none; color: %s; }", dark ? "white" : "black") : NULL;
	/* the chosen row's color is the desktop theme's, a light one below the app's light text */
	static GtkCssProvider *rows = NULL;
	if (!rows) {
		rows = gtk_css_provider_new();
		gtk_css_provider_load_from_string(rows, ".atl-popup-colored row:selected { background: alpha(currentColor, 0.12); color: inherit; }"
		                                        ".atl-popup-colored row:hover { background: alpha(currentColor, 0.08); color: inherit; }");
		gtk_style_context_add_provider_for_display(gtk_widget_get_display(popover), GTK_STYLE_PROVIDER(rows), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
	}
	if (color)
		gtk_widget_add_css_class(popover, "atl-popup-colored");
	else
		gtk_widget_remove_css_class(popover, "atl-popup-colored");
	set_widget_css(gtk_widget_get_first_child(popover), contents_css);
	set_widget_css(list_view, list_css);
}
