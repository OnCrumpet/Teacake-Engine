/* Android's navigation bar under the window (ATL_TITLEBAR=system-navigation), for a title bar of the desktop
 * that has no back button: ◁ is back (as the Escape key), ○ is Home inside the app (the task back to its root:
 * the start activity anew, the open ones finish; Activity.navigateToStart()), □ lists the open activities
 * of the app, the shown one first, and brings the chosen one to the front (the others stay, as with
 * FLAG_ACTIVITY_REORDER_TO_FRONT). The bar is small (about 32 px) and takes the colors of the GTK theme; the
 * tooltips come from ATL_NAVIGATION_TOOLTIPS (three lines: back, home, open pages; e.g. in the desktop's
 * language from the launcher), else English. */

#include "navigation_bar.h"

#include "../api-impl-jni/app/android_app_Activity.h"

static const char navigation_bar_css[] =
	/* the window of an app that draws its own background has none (ATL-no-background): the bar takes the
	 * theme's window color (GTK's own and Breeze both name it theme_bg_color) */
	"actionbar.atl-navigation-bar > revealer > box { min-height: 32px; padding: 0; background-color: @theme_bg_color;"
	" border-top: 1px solid alpha(currentColor, 0.15); }\n"
	".atl-navigation-bar button { min-height: 28px; min-width: 72px; padding: 0; margin: 2px 0; }\n"
	".atl-navigation-bar button label { font-size: 16px; }\n"
	/* larger for fingers */
	"actionbar.atl-navigation-bar.atl-phone > revealer > box { min-height: 40px; }\n"
	".atl-navigation-bar.atl-phone button { min-height: 38px; min-width: 80px; margin: 1px 0; }\n"
	".atl-activity-list { padding: 4px; }\n";

static void on_back(GtkButton *button, gpointer user_data)
{
	current_activity_back_pressed();
}

static void on_home(GtkButton *button, gpointer user_data)
{
	activity_go_to_start();
}

static void on_activity_chosen(GtkButton *button, GtkPopover *popover)
{
	int index = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(button), "atl-index"));
	gtk_popover_popdown(popover);
	activity_bring_to_front(index);
}

/* the list is made anew each time it opens; an activity is listed once, and activities with the same title
 * (apps often title all of them with the app's name) get the name of their class */
static void on_list_show(GtkPopover *popover, gpointer user_data)
{
	GtkWidget *list = gtk_box_new(GTK_ORIENTATION_VERTICAL, 2);
	gtk_widget_add_css_class(list, "atl-activity-list");
	int count = activity_count();
	char **titles = g_new0(char *, count + 1);
	for (int i = 0; i < count; i++)
		titles[i] = activity_title(i);
	for (int i = 0; i < count; i++) {
		gboolean listed = FALSE, same_title = FALSE;
		for (int j = 0; j < count; j++) {
			if (j < i && activity_same(i, j))
				listed = TRUE;
			else if (j != i && !activity_same(i, j) && g_strcmp0(titles[i], titles[j]) == 0)
				same_title = TRUE;
		}
		if (listed)
			continue;
		char *class_name = same_title ? activity_class_name(i) : NULL;
		char *label = class_name ? g_strdup_printf("%s – %s", titles[i] ? titles[i] : "?", class_name) : g_strdup(titles[i] ? titles[i] : "?");
		g_free(class_name);
		GtkWidget *item = gtk_button_new_with_label(label);
		g_free(label);
		gtk_widget_add_css_class(item, "flat");
		gtk_label_set_xalign(GTK_LABEL(gtk_button_get_child(GTK_BUTTON(item))), 0);
		g_object_set_data(G_OBJECT(item), "atl-index", GINT_TO_POINTER(i));
		g_signal_connect(item, "clicked", G_CALLBACK(on_activity_chosen), popover);
		gtk_box_append(GTK_BOX(list), item);
	}
	for (int i = 0; i < count; i++)
		g_free(titles[i]);
	g_free(titles);
	gtk_popover_set_child(popover, list);
}

static GtkWidget *bar_button(const char *symbol, const char *tooltip)
{
	GtkWidget *button = gtk_button_new_with_label(symbol);
	gtk_widget_add_css_class(button, "flat");
	gtk_widget_set_tooltip_text(button, tooltip);
	return button;
}

GtkWidget *navigation_bar_new(void)
{
	GtkCssProvider *css = gtk_css_provider_new();
	gtk_css_provider_load_from_string(css, navigation_bar_css);
	gtk_style_context_add_provider_for_display(gdk_display_get_default(), GTK_STYLE_PROVIDER(css), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
	g_object_unref(css);

	/* an action bar: every GTK theme gives it the colors of a bar at the bottom of a window */
	GtkWidget *bar = gtk_action_bar_new();
	gtk_widget_add_css_class(bar, "atl-navigation-bar");
	gtk_widget_set_can_focus(bar, FALSE); // the keyboard stays with the app
	GtkWidget *buttons = gtk_box_new(GTK_ORIENTATION_HORIZONTAL, 40);

	const char *tooltips[3] = {"Back", "Start page of the app", "Open pages of the app"};
	char **given = g_strsplit(g_getenv("ATL_NAVIGATION_TOOLTIPS") ? g_getenv("ATL_NAVIGATION_TOOLTIPS") : "", "\n", 3);
	for (int i = 0; i < 3 && given[i]; i++)
		if (*given[i])
			tooltips[i] = given[i];

	GtkWidget *back = bar_button("◁", tooltips[0]);
	g_signal_connect(back, "clicked", G_CALLBACK(on_back), NULL);
	GtkWidget *home = bar_button("○", tooltips[1]);
	g_signal_connect(home, "clicked", G_CALLBACK(on_home), NULL);
	GtkWidget *recents = gtk_menu_button_new();
	gtk_menu_button_set_child(GTK_MENU_BUTTON(recents), gtk_label_new("□")); // a label of the button's own has an arrow
	gtk_widget_set_tooltip_text(recents, tooltips[2]);
	g_strfreev(given);
	gtk_menu_button_set_has_frame(GTK_MENU_BUTTON(recents), FALSE);
	GtkWidget *popover = gtk_popover_new();
	g_signal_connect(popover, "show", G_CALLBACK(on_list_show), NULL);
	gtk_menu_button_set_popover(GTK_MENU_BUTTON(recents), popover);

	gtk_box_append(GTK_BOX(buttons), back);
	gtk_box_append(GTK_BOX(buttons), home);
	gtk_box_append(GTK_BOX(buttons), recents);
	gtk_action_bar_set_center_widget(GTK_ACTION_BAR(bar), buttons);
	return bar;
}

/* On a phone: the bar takes its place below the app, and is gone while the app fills the screen (games, videos).
 * As with Android's immersive mode, a swipe from the left or right edge then shows it over the app for a moment; the
 * app gets that touch as well. */

#define EDGE            24
#define SWIPE           40
#define SHOWN_SECONDS   3

static GtkWidget *passing_bar; /* over the app */
static guint passing_timeout;
static GdkEventSequence *edge_sequence;
static double edge_x;

static void hide_passing_bar(void)
{
	g_clear_handle_id(&passing_timeout, g_source_remove);
	gtk_widget_set_visible(passing_bar, FALSE);
}

static gboolean on_passed(gpointer user_data)
{
	passing_timeout = 0;
	gtk_widget_set_visible(passing_bar, FALSE);
	return G_SOURCE_REMOVE;
}

static void on_fullscreened(GtkWindow *window, GParamSpec *pspec, GtkWidget *bar)
{
	gtk_widget_set_visible(bar, !gtk_window_is_fullscreen(window));
	hide_passing_bar();
}

static gboolean on_edge_event(GtkEventControllerLegacy *controller, GdkEvent *event, gpointer user_data)
{
	GtkWidget *window = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(controller));
	GdkEventType type = gdk_event_get_event_type(event);
	double x, y;
	if (type == GDK_TOUCH_BEGIN) {
		int width = gtk_widget_get_width(window);
		if (!edge_sequence && gtk_window_is_fullscreen(GTK_WINDOW(window)) && gdk_event_get_position(event, &x, &y) && (x < EDGE || x >= width - EDGE)) {
			edge_sequence = gdk_event_get_event_sequence(event);
			edge_x = x;
		}
	} else if (edge_sequence && gdk_event_get_event_sequence(event) == edge_sequence) {
		if (type == GDK_TOUCH_UPDATE && gdk_event_get_position(event, &x, &y) && ABS(x - edge_x) >= SWIPE) {
			hide_passing_bar();
			gtk_widget_set_visible(passing_bar, TRUE);
			passing_timeout = g_timeout_add_seconds(SHOWN_SECONDS, on_passed, NULL);
			edge_sequence = NULL;
		} else if (type == GDK_TOUCH_END || type == GDK_TOUCH_CANCEL) {
			edge_sequence = NULL;
		}
	}
	return FALSE;
}

GtkWidget *navigation_bar_around(GtkWindow *window, GtkWidget *pages, GtkWidget **bar)
{
	*bar = navigation_bar_new();
	passing_bar = navigation_bar_new();
	gtk_widget_add_css_class(*bar, "atl-phone");
	gtk_widget_add_css_class(passing_bar, "atl-phone");

	GtkWidget *box = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
	gtk_widget_set_vexpand(pages, TRUE);
	gtk_box_append(GTK_BOX(box), pages);
	gtk_box_append(GTK_BOX(box), *bar);

	GtkWidget *overlay = gtk_overlay_new();
	gtk_overlay_set_child(GTK_OVERLAY(overlay), box);
	gtk_widget_set_valign(passing_bar, GTK_ALIGN_END);
	gtk_widget_set_visible(passing_bar, FALSE);
	gtk_overlay_add_overlay(GTK_OVERLAY(overlay), passing_bar);

	g_signal_connect(window, "notify::fullscreened", G_CALLBACK(on_fullscreened), *bar);
	GtkEventController *controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_signal_connect(controller, "event", G_CALLBACK(on_edge_event), NULL);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);
	return overlay;
}
