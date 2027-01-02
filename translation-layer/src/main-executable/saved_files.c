/* What an app saves in Music/, Pictures/, Movies/, ... of the shared storage goes to a folder of its own that the user
 * sees (ATL_SAVE_DIR, in Downloads), and the user's own files in these directories stay as they are.
 *
 * In the app's external storage such a directory is a real one that holds links: to everything in the user's folder and
 * to everything the app saved before. An app that lists or reads it needs nothing more. Only what makes, renames or
 * deletes an entry in it is caught here, and realpath() and getcwd(), which would tell the app where the links lead: the
 * functions of glibc with the same names, which this program, as the first one in the search order, replaces for all
 * libraries in it. */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#undef _FORTIFY_SOURCE
#undef _FILE_OFFSET_BITS
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <glib.h>

#include "saved_files.h"

#define REAL(function) \
	static typeof(&function) real; \
	if (!real) \
		real = (typeof(&function))dlsym(RTLD_NEXT, #function)

/* Environment.STANDARD_DIRECTORIES without Download, which is a folder of the user's already */
static struct {
	const char *name;
	int user_dir; // GUserDirectory, or -1
	dev_t dev;
	ino_t ino;
} dirs[] = {
	{"Pictures", G_USER_DIRECTORY_PICTURES},
	{"Music", G_USER_DIRECTORY_MUSIC},
	{"Movies", G_USER_DIRECTORY_VIDEOS},
	{"Documents", G_USER_DIRECTORY_DOCUMENTS},
	{"DCIM", -1},
	{"Recordings", -1},
	{"Podcasts", -1},
	{"Audiobooks", -1},
	{"Ringtones", -1},
	{"Alarms", -1},
	{"Notifications", -1},
};
static const char *save_dir; // NULL: nothing is caught

/* folders and what the app knows them as, for realpath() and getcwd() */
#define STORAGE "/storage/emulated/0"
static struct {
	char *real;
	char *shown;
} shown_as[2 * G_N_ELEMENTS(dirs) + 2];
static int shown_count;
static char *private_name; // /data/user/0/<package>, NULL if that isn't there
static bool in_private_dir; // the current folder was entered by that name

static bool is_private(const char *name);

const char *saved_files_private_name(void)
{
	return private_name;
}

/* the user's folder; NULL if there is none of its own */
static const char *user_folder(int i)
{
	const char *dir = dirs[i].user_dir < 0 ? NULL : g_get_user_special_dir(dirs[i].user_dir);
	return dir && strcmp(dir, g_get_home_dir()) ? dir : NULL;
}

const char *saved_files_user_folder(const char *name)
{
	for (int i = 0; i < G_N_ELEMENTS(dirs); i++) {
		if (!strcmp(dirs[i].name, name))
			return user_folder(i);
	}
	return NULL;
}

/* link every entry of `folder` in `dir_fd`; what has the same name there stays */
static void link_entries(int dir_fd, const char *folder)
{
	DIR *entries = opendir(folder);
	if (!entries)
		return;
	for (struct dirent *entry; (entry = readdir(entries));) {
		if (entry->d_name[0] == '.' && strcmp(entry->d_name, ".nomedia"))
			continue;
		char *target = g_strdup_printf("%s/%s", folder, entry->d_name);
		if (symlinkat(target, dir_fd, entry->d_name) && errno != EEXIST)
			fprintf(stderr, "can't link %s (%s)\n", target, strerror(errno));
		g_free(target);
	}
	closedir(entries);
}

static bool readable(const char *folder)
{
	/* opendir(), since access() only asks for the file's mode and not for what the app is allowed (Landlock) */
	DIR *dir = opendir(folder);
	if (dir)
		closedir(dir);
	return dir;
}

/* remove the links whose file is gone, or in a folder that the app may not read (any more) */
static void drop_stale_links(int dir_fd)
{
	DIR *entries = fdopendir(dup(dir_fd));
	if (!entries)
		return;
	char target[PATH_MAX], *last = NULL;
	bool last_readable = false;
	for (struct dirent *entry; (entry = readdir(entries));) {
		ssize_t len = readlinkat(dir_fd, entry->d_name, target, sizeof(target) - 1);
		if (len <= 0)
			continue;
		target[len] = '\0';
		char *folder = g_path_get_dirname(target);
		if (g_strcmp0(folder, last)) {
			last_readable = readable(folder);
			g_free(last);
			last = g_strdup(folder);
		}
		g_free(folder);
		if (!last_readable || faccessat(dir_fd, entry->d_name, F_OK, 0))
			unlinkat(dir_fd, entry->d_name, 0);
	}
	g_free(last);
	rewinddir(entries); // the position belongs to dir_fd as well
	closedir(entries);
}

/* the state of a folder: changes with every entry made or removed in it */
static char *folder_state(const char *folder)
{
	struct stat st;
	DIR *dir = folder ? opendir(folder) : NULL;
	if (!dir || fstat(dirfd(dir), &st))
		st = (struct stat){0};
	if (dir)
		closedir(dir);
	return g_strdup_printf("%s %lld.%09ld\n", st.st_ino ? folder : "", (long long)st.st_mtim.tv_sec, (long)st.st_mtim.tv_nsec);
}
#define NOTHING " 0.000000000\n 0.000000000\n"

void saved_files_update(const char *app_data_dir)
{
	for (int i = 0; i < G_N_ELEMENTS(dirs); i++) {
		const char *user = user_folder(i);
		char *path = g_strdup_printf("%s/%s", app_data_dir, dirs[i].name);
		char *own = save_dir ? g_strdup_printf("%s/%s", save_dir, dirs[i].name) : NULL;
		char *stamp = g_strdup_printf("%s/.%s.links", app_data_dir, dirs[i].name);
		char *user_state = folder_state(user), *own_state = folder_state(own), *before = NULL;
		char *state = g_strconcat(user_state, own_state, NULL);
		struct stat st;
		if (!lstat(path, &st) && S_ISLNK(st.st_mode)) // of an older version: one link to the user's folder
			unlink(path);
		if ((user || own) && (!mkdir(path, 0777) || errno == EEXIST)) {
			int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
			if (fd >= 0 && !fstat(fd, &st)) {
				dirs[i].dev = st.st_dev;
				dirs[i].ino = st.st_ino;
				g_file_get_contents(stamp, &before, NULL, NULL);
				if (strcmp(before ? before : NOTHING, state)) {
					drop_stale_links(fd);
					if (user)
						link_entries(fd, user);
					if (own)
						link_entries(fd, own);
					g_file_set_contents(stamp, state, -1, NULL);
				}
			}
			if (fd >= 0)
				close(fd);
		}
		g_free(before);
		g_free(state);
		g_free(user_state);
		g_free(own_state);
		g_free(stamp);
		g_free(own);
		g_free(path);
	}
}

static void show_as(char *real, const char *name)
{
	if (!real)
		return;
	shown_as[shown_count].real = real;
	shown_as[shown_count++].shown = g_strconcat(STORAGE, name[0] ? "/" : "", name, NULL);
}

/* the name that the launcher made for the app's data folder */
static char *find_private_name(const struct stat *app)
{
	DIR *packages = opendir("/data/user/0");
	char *found = NULL;
	for (struct dirent *entry; packages && !found && (entry = readdir(packages));) {
		char *name = g_strconcat("/data/user/0/", entry->d_name, NULL);
		struct stat st;
		if (entry->d_name[0] != '.' && !stat(name, &st) && st.st_dev == app->st_dev && st.st_ino == app->st_ino)
			found = name;
		else
			g_free(name);
	}
	if (packages)
		closedir(packages);
	return found;
}

/* Apps compare the real paths of a file and of the folder it should be in (FileProvider refuses to share it otherwise),
 * and take a folder for hidden if there is a dot in its real path (the galleries of Simple Mobile Tools and Fossify) */
static void init_shown_paths(const char *app_data_dir)
{
	struct stat storage, st;
	if (stat(STORAGE, &storage) || stat(app_data_dir, &st) || storage.st_dev != st.st_dev || storage.st_ino != st.st_ino)
		return;
	/* all are resolved before the first show_as(), since realpath() is the one below */
	const char *download = g_get_user_special_dir(G_USER_DIRECTORY_DOWNLOAD);
	char *save = save_dir ? realpath(save_dir, NULL) : NULL; // not there yet if the app has all of Downloads
	char *save_parent = save_dir && !save ? g_path_get_dirname(save_dir) : NULL;
	char *resolved_parent = save_parent ? realpath(save_parent, NULL) : NULL;
	if (resolved_parent) {
		char *name = g_path_get_basename(save_dir);
		save = g_strdup_printf("%s/%s", resolved_parent, name);
		g_free(name);
	}
	char *app = realpath(app_data_dir, NULL), *users[G_N_ELEMENTS(dirs)] = {0};
	for (int i = 0; i < G_N_ELEMENTS(dirs); i++)
		users[i] = user_folder(i) ? realpath(user_folder(i), NULL) : NULL;
	char *downloads = download && strcmp(download, g_get_home_dir()) ? realpath(download, NULL) : NULL;
	/* the first one that fits is taken: what the app saved is in Downloads as well */
	for (int i = 0; save && i < G_N_ELEMENTS(dirs); i++)
		show_as(g_strdup_printf("%s/%s", save, dirs[i].name), dirs[i].name);
	for (int i = 0; i < G_N_ELEMENTS(dirs); i++)
		show_as(users[i], dirs[i].name);
	show_as(downloads, "Download");
	show_as(app, "");
	private_name = find_private_name(&st);
	free(save);
	free(resolved_parent);
	g_free(save_parent);
}

void saved_files_init(const char *app_data_dir)
{
	const char *dir = getenv("ATL_SAVE_DIR");
	if (dir && dir[0] == '/')
		save_dir = g_strdup(dir);
	saved_files_update(app_data_dir);
	init_shown_paths(app_data_dir);
}

/* where the entry `path` of one of the directories belongs: false if it is something else */
static bool own_path(const char *path, char own[PATH_MAX])
{
	if (!save_dir || !path)
		return false;
	size_t end = strlen(path);
	while (end > 1 && path[end - 1] == '/')
		end--;
	size_t name = end;
	while (name && path[name - 1] != '/')
		name--;
	size_t parent_end = name;
	while (parent_end && path[parent_end - 1] == '/')
		parent_end--;
	size_t parent = parent_end;
	while (parent && path[parent - 1] != '/')
		parent--;
	if (name == end || parent == parent_end || parent_end >= PATH_MAX || (end - name <= 2 && path[name] == '.'))
		return false;
	for (int i = 0; i < G_N_ELEMENTS(dirs); i++) {
		if (strlen(dirs[i].name) != parent_end - parent || strncmp(dirs[i].name, path + parent, parent_end - parent))
			continue;
		char dir[PATH_MAX];
		struct stat st;
		memcpy(dir, path, parent_end);
		dir[parent_end] = '\0';
		if (!dirs[i].ino || stat(dir, &st) || st.st_dev != dirs[i].dev || st.st_ino != dirs[i].ino)
			return false;
		return snprintf(own, PATH_MAX, "%s/%s/%.*s", save_dir, dirs[i].name, (int)(end - name), path + name) < PATH_MAX;
	}
	return false;
}

static void make_parent(const char *own)
{
	char *parent = g_path_get_dirname(own);
	g_mkdir_with_parents(parent, 0755);
	g_free(parent);
}

/* is `path` (one of own_path()'s) a link, and does it lead to what the app saved? */
static bool is_link(const char *path, const char *own, bool *ours)
{
	char target[PATH_MAX];
	ssize_t len = readlink(path, target, sizeof(target) - 1);
	if (len < 0)
		return false;
	target[len] = '\0';
	*ours = !strcmp(target, own);
	return true;
}

/* before a file is made: a link to where it belongs, if nothing is there. The kernel makes the file at its end */
static void link_new(const char *path)
{
	char own[PATH_MAX];
	struct stat st;
	int error = errno;
	if (own_path(path, own) && lstat(path, &st) && errno == ENOENT) {
		make_parent(own);
		symlink(own, path);
	}
	errno = error;
}

static int open_file(int (*real_open)(const char *, int, ...), const char *path, int flags, mode_t mode)
{
	char own[PATH_MAX];
	struct stat st;
	if (!(flags & O_CREAT))
		return real_open(path, flags, mode);
	if (!(flags & O_EXCL)) {
		link_new(path);
		return real_open(path, flags, mode);
	}
	/* O_EXCL doesn't follow links */
	if (!own_path(path, own) || !lstat(path, &st))
		return real_open(path, flags, mode);
	make_parent(own);
	int fd = real_open(own, flags, mode);
	int error = errno;
	if (fd >= 0 || errno == EEXIST)
		symlink(own, path);
	errno = error;
	return fd;
}

#define MODE_ARGUMENT \
	mode_t mode = 0; \
	if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) { \
		va_list args; \
		va_start(args, flags); \
		mode = va_arg(args, mode_t); \
		va_end(args); \
	}

int open(const char *path, int flags, ...)
{
	REAL(open);
	MODE_ARGUMENT
	return open_file(real, path, flags, mode);
}

int open64(const char *path, int flags, ...)
{
	REAL(open64);
	MODE_ARGUMENT
	return open_file(real, path, flags, mode);
}

int openat(int dir_fd, const char *path, int flags, ...)
{
	REAL(openat);
	MODE_ARGUMENT
	if ((flags & O_CREAT) && (dir_fd == AT_FDCWD || path[0] == '/'))
		return open64(path, flags, mode);
	return real(dir_fd, path, flags, mode);
}

int openat64(int dir_fd, const char *path, int flags, ...)
{
	MODE_ARGUMENT
	return openat(dir_fd, path, flags, mode);
}

int creat(const char *path, mode_t mode)
{
	return open64(path, O_CREAT | O_WRONLY | O_TRUNC, mode);
}

int creat64(const char *path, mode_t mode)
{
	return creat(path, mode);
}

FILE *fopen(const char *path, const char *mode)
{
	REAL(fopen);
	if (mode[0] != 'r')
		link_new(path);
	return real(path, mode);
}

FILE *fopen64(const char *path, const char *mode)
{
	return fopen(path, mode);
}

int mkdir(const char *path, mode_t mode)
{
	REAL(mkdir);
	char own[PATH_MAX];
	struct stat st;
	if (!own_path(path, own) || !lstat(path, &st))
		return real(path, mode);
	make_parent(own);
	int ret = real(own, mode);
	int error = errno;
	if (!ret || errno == EEXIST) {
		/* readlink() and symlink() refuse the slash that mkdir() allows at the end */
		char *link = g_strdup(path);
		for (size_t len = strlen(link); len > 1 && link[len - 1] == '/';)
			link[--len] = '\0';
		symlink(own, link);
		g_free(link);
	}
	errno = error;
	return ret;
}

/* the link of something that is gone, and the folder it was in if that is empty now */
static void unlink_quietly(const char *path, const char *own)
{
	int error = errno;
	char *folder = g_path_get_dirname(own);
	unlinkat(AT_FDCWD, path, 0);
	unlinkat(AT_FDCWD, folder, AT_REMOVEDIR);
	g_free(folder);
	errno = error;
}

/* delete what a link leads to, and the link. Only the app's own: the user's files are for reading */
static int delete_entry(int (*real)(const char *), const char *path)
{
	char own[PATH_MAX];
	bool ours;
	if (!own_path(path, own) || !is_link(path, own, &ours))
		return real(path);
	if (!ours) {
		errno = EROFS;
		return -1;
	}
	int ret = real(own);
	if (ret && errno != ENOENT)
		return ret;
	unlink_quietly(path, own);
	return 0;
}

int unlink(const char *path)
{
	REAL(unlink);
	return delete_entry(real, path);
}

int rmdir(const char *path)
{
	REAL(rmdir);
	return delete_entry(real, path);
}

int remove(const char *path)
{
	REAL(remove);
	return delete_entry(real, path);
}

static bool copy_file(const char *from, const char *to)
{
	struct stat st;
	char *buffer = NULL;
	ssize_t len = -1;
	int in = open(from, O_RDONLY | O_CLOEXEC | O_NOFOLLOW), out = -1;
	if (in >= 0 && !fstat(in, &st) && S_ISREG(st.st_mode))
		out = open(to, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, st.st_mode & 0777);
	if (out >= 0) {
		const size_t size = 1 << 16;
		buffer = g_malloc(size);
		while ((len = read(in, buffer, size)) > 0) {
			for (ssize_t done = 0, n; done < len; done += n) {
				if ((n = write(out, buffer + done, len - done)) < 0) {
					len = -1;
					break;
				}
			}
			if (len < 0)
				break;
		}
		if (close(out))
			len = -1;
	}
	if (in >= 0)
		close(in);
	g_free(buffer);
	return len == 0;
}

int rename(const char *from, const char *to)
{
	REAL(rename);
	char own_from[PATH_MAX], own_to[PATH_MAX];
	struct stat st;
	bool from_link = false, to_link = false, from_ours = false, to_ours = false;
	bool to_dir = own_path(to, own_to);
	if (own_path(from, own_from))
		from_link = is_link(from, own_from, &from_ours);
	if (to_dir)
		to_link = is_link(to, own_to, &to_ours);
	if (!from_link && !to_dir)
		return real(from, to);
	if ((from_link && !from_ours) || (to_link && !to_ours)) { // a file of the user's
		errno = EROFS;
		return -1;
	}
	if (to_dir && !to_link && !lstat(to, &st)) // from before there were links
		return real(from, to);
	if (to_dir)
		make_parent(own_to);
	if (from_link || !to_dir) { // the app saved it: move the file, then the link
		const char *target = to_dir ? own_to : to;
		if (real(own_from, target)) {
			if (errno != EXDEV)
				return -1;
			if (!copy_file(own_from, target)) {
				errno = EXDEV;
				return -1;
			}
			unlinkat(AT_FDCWD, own_from, 0);
		}
		unlink_quietly(from, own_from);
	} else if (real(from, own_to)) { // from the app's private files, which are elsewhere for the kernel
		if (errno != EXDEV)
			return -1;
		if (!copy_file(from, own_to)) {
			errno = EXDEV; // a folder: the app copies it, as Android's answer is for two file systems
			return -1;
		}
		unlinkat(AT_FDCWD, from, 0);
	}
	if (to_dir && !to_link)
		symlink(own_to, to);
	return 0;
}

/* whether the app means its private folder: /data/data/<package> or /data/user/0/<package>, or what is in it */
static bool by_private_name(const char *path)
{
	if (!private_name)
		return false;
	const char *package = strrchr(private_name, '/');
	const char *const users[] = {"/data/user/0", "/data/data"};
	for (int i = 0; i < G_N_ELEMENTS(users); i++) {
		size_t user = strlen(users[i]), len = strlen(package);
		if (!strncmp(path, users[i], user) && !strncmp(path + user, package, len) && (!path[user + len] || path[user + len] == '/'))
			return true;
	}
	return false;
}

/* Write what the app knows `path` as to `shown`, which has room for PATH_MAX bytes; false: it knows the path itself.
 * The app's folder is both its private one and the storage; `private` says which of them the app asked for. Apps refuse
 * to share or open what is in their private folder (Ringdroid: every song, when both had the storage's path) */
static bool show_path(const char *path, bool private, char *shown)
{
	for (int i = 0; i < shown_count; i++) {
		size_t len = strlen(shown_as[i].real);
		if (strncmp(path, shown_as[i].real, len) || (path[len] && path[len] != '/'))
			continue;
		const char *as = shown_as[i].shown, *rest = path + len;
		if (private_name && !strcmp(as, STORAGE)) {
			char first[NAME_MAX + 1] = "";
			if (rest[0])
				g_strlcpy(first, rest + 1, MIN(sizeof(first), strcspn(rest + 1, "/") + 1));
			if (private || is_private(first) || !strcmp(first, "lib"))
				as = private_name;
		}
		return snprintf(shown, PATH_MAX, "%s%s", as, rest) < PATH_MAX;
	}
	return false;
}

char *realpath(const char *path, char *resolved)
{
	REAL(realpath);
	char *result = real(path, resolved), shown[PATH_MAX];
	if (!result || !show_path(result, path[0] == '/' ? by_private_name(path) : in_private_dir, shown))
		return result;
	if (resolved)
		return strcpy(resolved, shown);
	free(result);
	return strdup(shown); // the caller frees it
}

int chdir(const char *path)
{
	REAL(chdir);
	int ret = real(path);
	if (!ret && path[0] == '/')
		in_private_dir = by_private_name(path);
	return ret;
}

/* the same path as realpath(): SuperTuxKart takes the one for the start of the other */
char *getcwd(char *buf, size_t size)
{
	REAL(getcwd);
	char path[PATH_MAX], shown[PATH_MAX];
	if (!shown_count || !real(path, sizeof(path)) || !show_path(path, in_private_dir, shown))
		return real(buf, size);
	size_t needed = strlen(shown) + 1;
	if ((buf || size) && size < needed) {
		errno = buf && !size ? EINVAL : ERANGE;
		return NULL;
	}
	if (!buf && !(buf = malloc(size ? size : needed)))
		return NULL;
	return memcpy(buf, shown, needed);
}

/* The external storage is the app's data folder, so file managers listed the app's own folders (cache, databases, lib)
 * beside the user's Music and Pictures. They are left out where the folder is listed under its name as the storage; as
 * /data/data/<package> it is listed whole. */
static DIR *storage_listings[16];

static bool is_storage(const char *path)
{
	static const char *const names[] = {STORAGE, "/sdcard", "/storage/self/primary", "/mnt/sdcard"};
	for (int i = 0; path && i < G_N_ELEMENTS(names); i++) {
		size_t len = strlen(names[i]);
		if (!strncmp(path, names[i], len) && path[len + strspn(path + len, "/")] == '\0')
			return true;
	}
	return false;
}

static bool is_private(const char *name)
{
	static const char *const names[] = {"cache", "code_cache", "databases", "files", "keystore", "no_backup", "res",
	                                    "shared_prefs", "user_de"};
	for (int i = 0; i < G_N_ELEMENTS(names); i++) {
		if (!strcmp(name, names[i]))
			return true;
	}
	return g_str_has_prefix(name, "app_") || g_str_has_prefix(name, "atl_") || g_str_has_prefix(name, "atl-") ||
	       g_str_has_prefix(name, ".atl-") || (name[0] == '.' && g_str_has_suffix(name, ".links"));
}

DIR *opendir(const char *path)
{
	REAL(opendir);
	DIR *dir = real(path);
	if (dir && shown_count && is_storage(path)) {
		for (int i = 0; i < G_N_ELEMENTS(storage_listings); i++) {
			DIR *none = NULL;
			if (__atomic_compare_exchange_n(&storage_listings[i], &none, dir, false, __ATOMIC_RELEASE, __ATOMIC_RELAXED))
				break;
		}
	}
	return dir;
}

static DIR **storage_listing(DIR *dir)
{
	for (int i = 0; i < G_N_ELEMENTS(storage_listings); i++) {
		if (__atomic_load_n(&storage_listings[i], __ATOMIC_ACQUIRE) == dir)
			return &storage_listings[i];
	}
	return NULL;
}

int closedir(DIR *dir)
{
	REAL(closedir);
	DIR **listing = dir ? storage_listing(dir) : NULL;
	if (listing)
		__atomic_store_n(listing, NULL, __ATOMIC_RELEASE);
	return real(dir);
}

/* For native code "lib" stays: Qt asks for the real path of the app's folder, and Krita finds its plugins by going
 * through that folder */
struct dirent *readdir(DIR *dir)
{
	REAL(readdir);
	struct dirent *entry = real(dir);
	if (entry && storage_listing(dir)) {
		while (entry && is_private(entry->d_name))
			entry = real(dir);
	}
	return entry;
}

struct dirent64 *readdir64(DIR *dir)
{
	REAL(readdir64);
	struct dirent64 *entry = real(dir);
	if (entry && storage_listing(dir)) {
		while (entry && is_private(entry->d_name))
			entry = real(dir);
	}
	return entry;
}

/* java.io.File.list() */
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
int readdir64_r(DIR *dir, struct dirent64 *buffer, struct dirent64 **result)
{
	REAL(readdir64_r);
	int error = real(dir, buffer, result);
	if (!error && *result && storage_listing(dir)) {
		while (!error && *result && (is_private((*result)->d_name) || !strcmp((*result)->d_name, "lib")))
			error = real(dir, buffer, result);
	}
	return error;
}
#pragma GCC diagnostic pop
