#ifndef SAVED_FILES_H
#define SAVED_FILES_H

/* make Music/, Pictures/, ... of the app's external storage; before the app runs */
void saved_files_init(const char *app_data_dir);
/* bring their links up to date with the user's folders */
void saved_files_update(const char *app_data_dir);
/* the user's own folder for one of Environment.STANDARD_DIRECTORIES ("Music"), NULL when there is none */
const char *saved_files_user_folder(const char *name);
/* /data/user/0/<package> if the launcher made it, else NULL; for what is in there, realpath() answers by this name */
const char *saved_files_private_name(void);

#endif
