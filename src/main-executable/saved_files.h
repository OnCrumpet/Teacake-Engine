#ifndef SAVED_FILES_H
#define SAVED_FILES_H

/* make Music/, Pictures/, ... of the app's external storage; before the app runs */
void saved_files_init(const char *app_data_dir);
/* bring their links up to date with the user's folders */
void saved_files_update(const char *app_data_dir);

#endif
