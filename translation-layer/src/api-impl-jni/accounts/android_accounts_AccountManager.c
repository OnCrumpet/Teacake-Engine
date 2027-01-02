#define _GNU_SOURCE
#include <gio/gio.h>
#include <gio/gunixfdlist.h>
#include <glib/gstdio.h>
#include <libsecret/secret.h>

#include <fcntl.h>
#include <stdlib.h>
#include <unistd.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_accounts_AccountManager.h"

static const SecretSchema account_schema = {
	"android.accounts.Account",
	SECRET_SCHEMA_NONE,
	{{"type", SECRET_SCHEMA_ATTRIBUTE_STRING},
          {"name", SECRET_SCHEMA_ATTRIBUTE_STRING},
          {"key", SECRET_SCHEMA_ATTRIBUTE_STRING},
          {NULL, 0}}
};

static void on_response(GDBusConnection *bus, const gchar *sender, const gchar *path, const gchar *interface, const gchar *signal, GVariant *parameters, gpointer answer)
{
	guint32 response = 2;
	g_variant_get(parameters, "(ua{sv})", &response, NULL);
	*(int *)answer = response;
}

/* whether the desktop hands out a key, as libsecret will ask for it. Some have the portal and it fails: GNOME makes the
 * keyring at the first login with a password, which desktops that log in by themselves never see. The desktop may ask the
 * user to unlock the keyring, and libsecret would wait for that too. */
static gboolean has_secret_portal(void)
{
	g_autoptr(GDBusConnection) bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, NULL);
	int fds[2], answer = -1;
	if (!bus || pipe2(fds, O_CLOEXEC))
		return FALSE;
	g_autoptr(GMainContext) context = g_main_context_new();
	g_main_context_push_thread_default(context);
	g_autofree char *token = g_strdup_printf("teacake%u", g_random_int());
	g_autofree char *sender = g_strdelimit(g_strdup(g_dbus_connection_get_unique_name(bus) + 1), ".", '_');
	g_autofree char *path = g_strdup_printf("/org/freedesktop/portal/desktop/request/%s/%s", sender, token);
	guint subscription = g_dbus_connection_signal_subscribe(bus, "org.freedesktop.portal.Desktop", "org.freedesktop.portal.Request", "Response", path,
	                                                        NULL, G_DBUS_SIGNAL_FLAGS_NONE, on_response, &answer, NULL);
	g_autoptr(GUnixFDList) list = g_unix_fd_list_new();
	g_unix_fd_list_append(list, fds[1], NULL);
	close(fds[1]);
	GVariantBuilder options;
	g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
	g_variant_builder_add(&options, "{sv}", "handle_token", g_variant_new_string(token));
	g_autoptr(GVariant) request = g_dbus_connection_call_with_unix_fd_list_sync(bus, "org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
	                                                                           "org.freedesktop.portal.Secret", "RetrieveSecret",
	                                                                           g_variant_new("(ha{sv})", 0, &options), NULL,
	                                                                           G_DBUS_CALL_FLAGS_NONE, 5000, list, NULL, NULL, NULL);
	g_clear_object(&list); // the portal alone has the writing end now
	while (request && answer < 0 && !g_dbus_connection_is_closed(bus))
		g_main_context_iteration(context, TRUE);
	g_dbus_connection_signal_unsubscribe(bus, subscription);
	g_main_context_pop_thread_default(context);
	char byte;
	gboolean given = answer == 0 && read(fds[0], &byte, 1) == 1;
	close(fds[0]);
	return given;
}

/* In a Flatpak libsecret keeps the app's secrets in a file of the app whose key comes from the Secret portal. Many desktops
 * have no such portal (Sway, several phones) or one that fails, and libsecret then takes the desktop's own secret store, where every app
 * would see the passwords of all programs. There the app gets a file of its own too, with the key beside it: no other app
 * may read its folder, which is what protects it on Android as well. ATLSecrets.java knows both files. */
static gpointer choose_store(gpointer user_data)
{
	g_autofree char *dir = NULL, *store = NULL, *portal_store = NULL, *key_file = NULL, *key = NULL;
	if (!g_file_test("/.flatpak-info", G_FILE_TEST_EXISTS) || g_getenv("SECRET_BACKEND"))
		return NULL;
	dir = g_build_filename(g_get_user_data_dir(), "keyrings", NULL);
	store = g_build_filename(dir, "own.keyring", NULL);
	portal_store = g_build_filename(dir, "default.keyring", NULL);
	if (!g_file_test(store, G_FILE_TEST_EXISTS) && (g_file_test(portal_store, G_FILE_TEST_EXISTS) || has_secret_portal()))
		return NULL;
	key_file = g_build_filename(dir, "own.key", NULL);
	if (!g_file_get_contents(key_file, &key, NULL, NULL) || !*key) {
		g_autoptr(GError) error = NULL;
		guint32 random[8];
		GString *hex = g_string_new(NULL);
		if (getentropy(random, sizeof(random)))
			abort();
		for (guint i = 0; i < G_N_ELEMENTS(random); i++)
			g_string_append_printf(hex, "%08x", random[i]);
		g_free(key);
		key = g_string_free(hex, FALSE);
		g_mkdir_with_parents(dir, 0700);
		if (!g_file_set_contents_full(key_file, key, -1, G_FILE_SET_CONTENTS_CONSISTENT, 0600, &error))
			g_printerr("AccountManager: no key for the app's secrets: %s\n", error->message);
	}
	g_setenv("SECRET_BACKEND", "file", TRUE);
	g_setenv("SECRET_FILE_TEST_PATH", store, TRUE);
	g_setenv("SECRET_FILE_TEST_PASSWORD", key, TRUE);
	return NULL;
}

/* before every use of libsecret, which chooses its store once */
void atl_prepare_secret_store(void)
{
	static GOnce once = G_ONCE_INIT;
	g_once(&once, choose_store, NULL);
}

/* returns true on success, otherwise logs the error (e.g. no Secret Service running) */
static gboolean check_error(const char *action, GError *error)
{
	if (!error)
		return TRUE;
	g_printerr("AccountManager: failed to %s account data in the keyring: %s\n", action, error->message);
	g_error_free(error);
	return FALSE;
}

JNIEXPORT jstring JNICALL Java_android_accounts_AccountManager_nativeGet(JNIEnv *env, jclass clazz, jstring type_jstr, jstring name_jstr, jstring key_jstr)
{
	const char *type = (*env)->GetStringUTFChars(env, type_jstr, NULL);
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	const char *key = (*env)->GetStringUTFChars(env, key_jstr, NULL);
	GError *error = NULL;
	atl_prepare_secret_store();
	gchar *value = secret_password_lookup_sync(&account_schema, NULL, &error, "type", type, "name", name, "key", key, NULL);
	check_error("read", error);
	(*env)->ReleaseStringUTFChars(env, type_jstr, type);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
	(*env)->ReleaseStringUTFChars(env, key_jstr, key);

	jstring ret = value ? _JSTRING(value) : NULL;
	secret_password_free(value);
	return ret;
}

JNIEXPORT jboolean JNICALL Java_android_accounts_AccountManager_nativeSet(JNIEnv *env, jclass clazz, jstring type_jstr, jstring name_jstr, jstring key_jstr, jstring value_jstr)
{
	GError *error = NULL;
	atl_prepare_secret_store();
	const char *type = (*env)->GetStringUTFChars(env, type_jstr, NULL);
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	const char *key = (*env)->GetStringUTFChars(env, key_jstr, NULL);
	if (value_jstr) {
		const char *value = (*env)->GetStringUTFChars(env, value_jstr, NULL);
		gchar *label = g_strdup_printf("Android account %s (%s): %s", name, type, key);
		secret_password_store_sync(&account_schema, SECRET_COLLECTION_DEFAULT, label, value, NULL, &error, "type", type, "name", name, "key", key, NULL);
		g_free(label);
		(*env)->ReleaseStringUTFChars(env, value_jstr, value);
	} else {
		secret_password_clear_sync(&account_schema, NULL, &error, "type", type, "name", name, "key", key, NULL);
	}
	(*env)->ReleaseStringUTFChars(env, type_jstr, type);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
	(*env)->ReleaseStringUTFChars(env, key_jstr, key);
	return check_error("store", error);
}

JNIEXPORT jboolean JNICALL Java_android_accounts_AccountManager_nativeRemove(JNIEnv *env, jclass clazz, jstring type_jstr, jstring name_jstr)
{
	const char *type = (*env)->GetStringUTFChars(env, type_jstr, NULL);
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	// clears every entry (password, auth tokens, user data) belonging to the account
	GError *error = NULL;
	atl_prepare_secret_store();
	gboolean removed = secret_password_clear_sync(&account_schema, NULL, &error, "type", type, "name", name, NULL);
	(*env)->ReleaseStringUTFChars(env, type_jstr, type);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
	// secret_password_clear_sync returns FALSE if nothing matched, i.e. the account didn't exist
	return check_error("remove", error) && removed;
}

JNIEXPORT jstring JNICALL Java_android_accounts_AccountManager_nativeListAccounts(JNIEnv *env, jclass clazz)
{
	GString *list = g_string_new(NULL);
	GError *error = NULL;
	atl_prepare_secret_store();
	GList *items = secret_password_search_sync(&account_schema, SECRET_SEARCH_ALL, NULL, &error, "key", "account", NULL);
	check_error("list", error);
	for (GList *l = items; l; l = l->next) {
		GHashTable *attributes = secret_retrievable_get_attributes(l->data);
		g_string_append_printf(list, "%s\n%s\n", (char *)g_hash_table_lookup(attributes, "type"), (char *)g_hash_table_lookup(attributes, "name"));
		g_hash_table_unref(attributes);
	}
	g_list_free_full(items, g_object_unref);

	jstring ret = _JSTRING(list->str);
	g_string_free(list, TRUE);
	return ret;
}
