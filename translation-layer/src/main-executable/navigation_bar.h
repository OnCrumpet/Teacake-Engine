#ifndef NAVIGATION_BAR_H
#define NAVIGATION_BAR_H

#include <gtk/gtk.h>

GtkWidget *navigation_bar_new(void);
/* the pages with the bar below them, as on a phone; returns what the window shows */
GtkWidget *navigation_bar_around(GtkWindow *window, GtkWidget *pages, GtkWidget **bar);

#endif
