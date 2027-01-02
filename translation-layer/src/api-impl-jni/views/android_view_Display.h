#ifndef ANDROID_VIEW_DISPLAY_H
#define ANDROID_VIEW_DISPLAY_H

#include <gtk/gtk.h>

void display_track_rotation(GtkWindow *window);
void display_track_vsync(GtkWindow *window);
void display_page_changed(GtkWidget *widget);

#endif
