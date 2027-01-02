#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <gio/gunixinputstream.h>
#include <gio/gunixsocketaddress.h>
#include <glib/gstdio.h>
#include <gtk/gtk.h>
#include <webkit/webkit.h>

#include <androidfw/androidfw_c_api.h>

#include "../defines.h"
#include "../util.h"

#include "../AssetInputStream.h"
#include "WrapperWidget.h"

#include "../generated_headers/android_view_View.h"
#include "../generated_headers/android_webkit_CookieManager.h"
#include "../generated_headers/android_webkit_WebView.h"

extern GThread *main_thread_id;

/* A local reference to the Java WebView, or NULL if it has been garbage collected: the WrapperWidget only
 * holds a weak reference, and WebKit can still deliver events for the page until the wrapper is released
 * on the main thread after View.finalize(). NULL too without a wrapper: a page that still loads after destroy()
 * has no parent any more (Celestia's side panel). */
static jobject webview_jobject(JNIEnv *env, WrapperWidget *wrapper)
{
	return wrapper ? (*env)->NewLocalRef(env, wrapper->jobj) : NULL;
}

/* the wrapper of the WebView a WebKitWebView belongs to: its parent, or while the page is shown in fullscreen
 * (native_enterFullscreen()) the WebView's wrapper it was taken from */
static GtkWidget *web_view_wrapper(GtkWidget *web_view)
{
	GtkWidget *wrapper = g_object_get_data(G_OBJECT(web_view), "atl-fullscreen-from");
	return wrapper ? wrapper : gtk_widget_get_parent(web_view);
}

/* What an android-asset: URL's path names; its length goes to *size. android-asset:/// stands in for file:/// (see
 * WebView.loadUrl()). Only file:///android_asset/ and file:///android_res/ are backed by the APK. Anything else, e.g. an absolute path resolved
 * against an asset base URL, is a local file, as on Android. A page names its assets with that absolute path too
 * (<link href="/android_asset/style.css">). */
static GInputStream *asset_open(JNIEnv *env, jobject this, const char *path, goffset *size, gboolean *is_asset, GError **error)
{
	g_autofree gchar *asset_path = g_str_has_prefix(path, "/android_asset/") ? g_strconcat("/assets/", path + strlen("/android_asset/"), NULL) : NULL;
	if (asset_path)
		path = asset_path;
	/* file:///android_res/raw/index.html (uapp) */
	g_autofree gchar *resource_path = NULL;
	if (g_str_has_prefix(path, "/android_res/")) {
		jstring name = _JSTRING(path + strlen("/android_res/"));
		jstring file = J__WebView__internalGetResourceFile(env, this, name);
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionClear(env);
		const char *chars = file ? (*env)->GetStringUTFChars(env, file, NULL) : NULL;
		if (chars) {
			resource_path = g_strconcat("/", chars, NULL);
			(*env)->ReleaseStringUTFChars(env, file, chars);
			(*env)->DeleteLocalRef(env, file);
		}
		(*env)->DeleteLocalRef(env, name);
		if (!resource_path) {
			g_set_error(error, G_IO_ERROR, G_IO_ERROR_NOT_FOUND, "resource not found: %s", path);
			return NULL;
		}
		path = resource_path;
	}
	*is_asset = resource_path || g_str_has_prefix(path, "/assets/");
	if (!*is_asset) {
		g_autofree gchar *file_uri = g_strconcat("file://", path, NULL);
		g_autoptr(GFile) file = g_file_new_for_uri(file_uri);
		g_autoptr(GFileInputStream) stream = g_file_read(file, NULL, error);
		g_autoptr(GFileInfo) info = stream ? g_file_input_stream_query_info(stream, G_FILE_ATTRIBUTE_STANDARD_SIZE, NULL, error) : NULL;
		if (!info)
			return NULL;
		*size = g_file_info_get_size(info);
		return G_INPUT_STREAM(g_steal_pointer(&stream));
	}
	path += 1; // remove the leading '/'
	jobject asset_manager_obj = J__WebView__internalGetAssetManager(env, this);
	struct AssetManager *asset_manager = _PTR(_GET_LONG_FIELD(asset_manager_obj, "mObject"));
	(*env)->DeleteLocalRef(env, asset_manager_obj);
	AssetManager_lock(asset_manager);
	struct Asset *asset = AssetManager_openNonAsset(asset_manager, path, ACCESS_STREAMING);
	AssetManager_unlock(asset_manager);
	if (asset == NULL) {
		// like the Android WebView: a missing asset is a failed load, not a crash
		android_log_printf(ANDROID_LOG_WARN, "WebView", "asset not found: %s\n", path);
		g_set_error(error, G_IO_ERROR, G_IO_ERROR_NOT_FOUND, "asset not found: %s", path);
		return NULL;
	}
	*size = Asset_getLength(asset);
	return asset_input_stream_new(asset);
}

static void asset_uri_scheme_request_cb(WebKitURISchemeRequest *request, gpointer user_data)
{
	const gchar *path = webkit_uri_scheme_request_get_path(request);
	if (path == NULL)
		return;
	GtkWidget *parent = web_view_wrapper(GTK_WIDGET(webkit_uri_scheme_request_get_web_view(request)));
	if (!WRAPPER_IS_WIDGET(parent)) { // the WebView was destroyed
		GError *error = g_error_new(G_IO_ERROR, G_IO_ERROR_CANCELLED, "WebView destroyed");
		webkit_uri_scheme_request_finish_error(request, error);
		g_error_free(error);
		return;
	}
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, WRAPPER_WIDGET(parent));
	if (!this) {
		GError *error = g_error_new(G_IO_ERROR, G_IO_ERROR_CANCELLED, "WebView garbage collected");
		webkit_uri_scheme_request_finish_error(request, error);
		g_error_free(error);
		return;
	}
	goffset size;
	gboolean is_asset;
	g_autoptr(GError) error = NULL;
	g_autoptr(GInputStream) stream = asset_open(env, this, path, &size, &is_asset, &error);
	(*env)->DeleteLocalRef(env, this);
	if (!stream) {
		webkit_uri_scheme_request_finish_error(request, error);
		return;
	}
	if (!is_asset) {
		webkit_uri_scheme_request_finish(request, stream, size, NULL);
		return;
	}
	/* A script may read the app's own assets. Android refuses that to file: pages by default, but these look at
	 * location.protocol and take another way then, which they do not for android-asset: (JClic). Files other than
	 * assets go without this header, so they keep to setAllowFileAccessFromFileURLs(). */
	g_autoptr(WebKitURISchemeResponse) response = webkit_uri_scheme_response_new(stream, size);
	SoupMessageHeaders *headers = soup_message_headers_new(SOUP_MESSAGE_HEADERS_RESPONSE);
	soup_message_headers_append(headers, "Access-Control-Allow-Origin", "*");
	webkit_uri_scheme_response_set_http_headers(response, headers);
	webkit_uri_scheme_request_finish_with_response(request, response);
}

/* The Java bridge (addJavascriptInterface()): a call from the page is a synchronous XMLHttpRequest to this
 * scheme, which is how a page can wait for a native answer in WebKitGTK (script message handlers only
 * reply with a promise). The WebView calls the Java method on a background thread (Chromium's bridge does
 * as well) and hands the answer back through native_finishJavaBridgeCall(), so the main loop keeps running
 * while the page waits. */
#define JAVA_BRIDGE_SCHEME "atl-javabridge" // also in atl_webext.c
#define JAVA_BRIDGE_SCRIPT "window.addEventListener('" JAVA_BRIDGE_SCHEME "-call',function(e){e.stopImmediatePropagation();" \
                           "var r=new XMLHttpRequest();r.open('POST','" JAVA_BRIDGE_SCHEME "://call',false);r.send(e.key);" \
                           "window.dispatchEvent(new StorageEvent('" JAVA_BRIDGE_SCHEME "-answer',{key:r.responseText}));},true);"

static void java_bridge_reply(WebKitURISchemeRequest *request, const char *answer)
{
	gsize length = strlen(answer);
	GInputStream *stream = g_memory_input_stream_new_from_data(g_strdup(answer), length, g_free);
	WebKitURISchemeResponse *response = webkit_uri_scheme_response_new(stream, length);
	SoupMessageHeaders *headers = soup_message_headers_new(SOUP_MESSAGE_HEADERS_RESPONSE);
	soup_message_headers_append(headers, "Access-Control-Allow-Origin", "*");
	webkit_uri_scheme_response_set_content_type(response, "text/plain; charset=utf-8");
	webkit_uri_scheme_response_set_http_headers(response, headers);
	webkit_uri_scheme_request_finish_with_response(request, response);
	g_object_unref(response);
	g_object_unref(stream);
}

static void java_bridge_request_cb(WebKitURISchemeRequest *request, gpointer user_data)
{
	WebKitWebView *web_view = webkit_uri_scheme_request_get_web_view(request);
	GtkWidget *parent = web_view ? web_view_wrapper(GTK_WIDGET(web_view)) : NULL;
	JNIEnv *env = get_jni_env();
	jobject this = WRAPPER_IS_WIDGET(parent) ? webview_jobject(env, WRAPPER_WIDGET(parent)) : NULL;
	GInputStream *body = webkit_uri_scheme_request_get_http_body(request);
	if (!this || !body) {
		java_bridge_reply(request, "eJava object is gone");
		return;
	}
	GString *message = g_string_new(NULL);
	char buffer[4096];
	gssize count;
	while ((count = g_input_stream_read(body, buffer, sizeof(buffer), NULL, NULL)) > 0)
		g_string_append_len(message, buffer, count);
	J__WebView__internalJavaBridgeCall(env, this, _INTPTR(g_object_ref(request)), _JSTRING(message->str));
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	g_string_free(message, TRUE);
}

struct java_bridge_answer {
	WebKitURISchemeRequest *request;
	char *answer;
};

static gboolean java_bridge_answer_cb(gpointer user_data)
{
	struct java_bridge_answer *answer = user_data;
	java_bridge_reply(answer->request, answer->answer);
	g_object_unref(answer->request);
	g_free(answer->answer);
	g_free(answer);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1finishJavaBridgeCall(JNIEnv *env, jobject this, jlong request, jstring answer)
{
	struct java_bridge_answer *data = g_new(struct java_bridge_answer, 1);
	const char *text = _CSTRING(answer);
	data->request = _PTR(request);
	data->answer = g_strdup(text);
	(*env)->ReleaseStringUTFChars(env, answer, text);
	g_idle_add(java_bridge_answer_cb, data); // the answer is given on the main thread
}

/* WebViewClient.shouldInterceptRequest(): ATL's web process extension (src/webext/atl_webext.c) asks over a socket
 * before each subresource request; the answer is WebView.internalShouldInterceptRequest(), called on the socket's
 * thread (Android calls shouldInterceptRequest() off the UI thread too). A response is kept until WebKit fetches
 * it from the atl-intercept: scheme, at the URL's counterpart there: <scheme>://<host>/<path> becomes
 * atl-intercept://<scheme>.<host>/<path>, so that what the response refers to relatively (a stylesheet's fonts, a
 * module's imports) resolves to atl-intercept: URLs of the same site, for which the scheme asks the app itself */
#define INTERCEPT_SCHEME "atl-intercept"
static GMutex intercept_lock;
static GHashTable *intercept_pages;     // page id -> weak global reference to the Java WebView
static GHashTable *intercept_responses; // atl-intercept: URL -> GBytes, as internalShouldInterceptRequest() returned it
static GHashTable *intercept_documents; // page id -> URL of the main frame document it is about to load
static GHashTable *intercept_main;      // atl-intercept: URLs in intercept_responses that are such a document
static char *intercept_socket_path;

// the atl-intercept: URL of an http(s) URL, and back (NULL for any other URL)
static char *intercept_uri(const char *uri)
{
	const char *rest = strstr(uri, "://");
	return rest ? g_strdup_printf(INTERCEPT_SCHEME "://%.*s.%s", (int)(rest - uri), uri, rest + 3) : NULL;
}

static char *intercept_original_uri(const char *uri)
{
	const char *host = g_str_has_prefix(uri, INTERCEPT_SCHEME "://") ? uri + strlen(INTERCEPT_SCHEME "://") : NULL;
	const char *dot = host ? strchr(host, '.') : NULL;
	if (!dot || !((dot - host == 4 && !strncmp(host, "http", 4)) || (dot - host == 5 && !strncmp(host, "https", 5))))
		return NULL;
	return g_strdup_printf("%.*s://%s", (int)(dot - host), host, dot + 1);
}

// the app's answer for a request of a page, NULL to load it from the network; the calling thread is attached to the VM
static GBytes *intercept_ask(JNIEnv *env, guint64 page_id, const char *uri, const char *method, const char *headers, gboolean main_frame)
{
	(*env)->PushLocalFrame(env, 16);
	g_mutex_lock(&intercept_lock);
	jweak weak = g_hash_table_lookup(intercept_pages, GUINT_TO_POINTER(page_id));
	jobject this = weak ? (*env)->NewLocalRef(env, weak) : NULL;
	g_mutex_unlock(&intercept_lock);
	jbyteArray response = this ? J__WebView__internalShouldInterceptRequest(env, this, _JSTRING(uri), _JSTRING(method), _JSTRING(headers), main_frame) : NULL;
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
		response = NULL;
	}
	GBytes *bytes = NULL;
	if (response) {
		jsize length = (*env)->GetArrayLength(env, response);
		jbyte *data = (*env)->GetByteArrayElements(env, response, NULL);
		bytes = g_bytes_new(data, length);
		(*env)->ReleaseByteArrayElements(env, response, data, JNI_ABORT);
	}
	(*env)->PopLocalFrame(env, NULL);
	return bytes;
}

static void intercept_set_page(JNIEnv *env, WebKitWebView *webview, jobject this)
{
	g_mutex_lock(&intercept_lock);
	jweak old = g_hash_table_lookup(intercept_pages, GUINT_TO_POINTER(webkit_web_view_get_page_id(webview)));
	if (old)
		(*env)->DeleteWeakGlobalRef(env, old);
	g_hash_table_insert(intercept_pages, GUINT_TO_POINTER(webkit_web_view_get_page_id(webview)), (*env)->NewWeakGlobalRef(env, this));
	g_mutex_unlock(&intercept_lock);
}

/* the main frame document the page itself navigates to (a link, location, history, reload()), NULL once there is one:
 * the web process extension asks for it with "M\t" before the line, and the app's answer is shown as for a load of the
 * app (main_frame_show()). For the app's own loads (ask is FALSE) the app was asked before (load_request()). */
static void intercept_set_document(WebKitWebView *webview, const char *uri, gboolean ask)
{
	// onPageStarted() gets this URL: WebKit's own is that of the page before until the new one commits
	g_object_set_data_full(G_OBJECT(webview), "atl-document", g_strdup(uri), g_free);
	if (!intercept_pages)
		return;
	gpointer page = GUINT_TO_POINTER(webkit_web_view_get_page_id(webview));
	g_mutex_lock(&intercept_lock);
	if (ask && (g_str_has_prefix(uri, "http:") || g_str_has_prefix(uri, "https:")))
		g_hash_table_insert(intercept_documents, page, g_strdup(uri));
	else
		g_hash_table_remove(intercept_documents, page);
	g_mutex_unlock(&intercept_lock);
}

/* is the request for the page's own URL such a document? Else the app was asked, or the page fetches itself: WebKit takes
 * a changed URL of that request for the page's, so it is left alone */
static gboolean intercept_take_document(guint64 page_id, const char *uri)
{
	g_mutex_lock(&intercept_lock);
	const char *document = g_hash_table_lookup(intercept_documents, GUINT_TO_POINTER(page_id));
	gboolean ask = !g_strcmp0(document, uri);
	if (ask)
		g_hash_table_remove(intercept_documents, GUINT_TO_POINTER(page_id));
	g_mutex_unlock(&intercept_lock);
	return ask;
}

// for the pages whose document the app answered, see there
static const char *worker_script(void)
{
	static GBytes *script = NULL;
	if (g_once_init_enter_pointer(&script))
		g_once_init_leave_pointer(&script, g_resources_lookup_data("/com/gitlab/android-translation-layer/android-translation-layer/web_worker.js", 0, NULL) ?: g_bytes_new_static("", 1));
	return g_bytes_get_data(script, NULL); // GLib ends a resource's data with a zero byte
}

static GHashTable *intercept_origins; // page id -> origin of the document the app answered; under intercept_lock

static char *uri_origin(const char *uri)
{
	const char *host = strstr(uri, "://");
	return host ? g_strndup(uri, host + 3 - uri + strcspn(host + 3, "/?#")) : NULL;
}

static gboolean frame_scripts_reply(JNIEnv *env, const char *request, GOutputStream *out)
{
	(*env)->PushLocalFrame(env, 16);
	char **field = g_strsplit(request, "\t", 3);
	jobjectArray scripts = NULL;
	gboolean answered = FALSE; // by the app: the page's document
	if (g_strv_length(field) == 3) {
		gpointer page = GUINT_TO_POINTER(g_ascii_strtoull(field[0], NULL, 10));
		g_mutex_lock(&intercept_lock);
		answered = intercept_origins && !g_strcmp0(g_hash_table_lookup(intercept_origins, page), field[1]);
		jweak weak = g_hash_table_lookup(intercept_pages, page);
		jobject this = weak ? (*env)->NewLocalRef(env, weak) : NULL;
		g_mutex_unlock(&intercept_lock);
		scripts = this ? J__WebView__internalFrameScripts(env, this, _JSTRING(field[1]), field[2][0] == '1') : NULL;
		if ((*env)->ExceptionCheck(env)) {
			(*env)->ExceptionDescribe(env);
			(*env)->ExceptionClear(env);
			scripts = NULL;
		}
	}
	g_strfreev(field);
	g_autoptr(GString) reply = g_string_new(NULL);
	jsize count = scripts ? (*env)->GetArrayLength(env, scripts) : 0;
	g_string_append_printf(reply, "%d\n", answered ? MAX(count, 1) + 1 : count);
	if (answered && !count) // no listener objects
		g_string_append_printf(reply, "0\n%zu\n%s", strlen(worker_script()), worker_script());
	for (jsize i = 0; i < count; i++) {
		jstring script = (*env)->GetObjectArrayElement(env, scripts, i);
		const char *chars = script ? (*env)->GetStringUTFChars(env, script, NULL) : NULL;
		g_string_append_printf(reply, "%zu\n%s", chars ? strlen(chars) : 0, chars ? chars : "");
		if (chars)
			(*env)->ReleaseStringUTFChars(env, script, chars);
		if (answered && !i)
			g_string_append_printf(reply, "%zu\n%s", strlen(worker_script()), worker_script());
	}
	(*env)->PopLocalFrame(env, NULL);
	return g_output_stream_write_all(out, reply->str, reply->len, NULL, NULL, NULL);
}

static gboolean media_reply(JNIEnv *env, const char *uri, GOutputStream *out);

static gboolean intercept_connection_cb(GThreadedSocketService *service, GSocketConnection *connection, GObject *source, gpointer user_data)
{
	JNIEnv *env;
	(*jvm)->AttachCurrentThread(jvm, (void **)&env, NULL);
	g_autoptr(GDataInputStream) in = g_data_input_stream_new(g_io_stream_get_input_stream(G_IO_STREAM(connection)));
	GOutputStream *out = g_io_stream_get_output_stream(G_IO_STREAM(connection));
	char *line;
	while ((line = g_data_input_stream_read_line(in, NULL, NULL, NULL))) {
		/* "S\t<page id>\t<origin>\t<1 main frame/0>": the frame's scripts (see internalFrameScripts()), answered by
		 * "<count>\n" and count times "<length>\n<bytes>" */
		if (g_str_has_prefix(line, "S\t")) {
			gboolean ok = frame_scripts_reply(env, line + 2, out);
			g_free(line);
			if (!ok)
				break;
			continue;
		}
		if (g_str_has_prefix(line, "A\t")) {
			gboolean ok = media_reply(env, line + 2, out);
			g_free(line);
			if (!ok)
				break;
			continue;
		}
		g_autofree char *reply = NULL; // the thread stays attached: intercept_ask() frees its local references
		gboolean document = g_str_has_prefix(line, "M\t"); // see intercept_set_document()
		char **field = g_strsplit(document ? line + 2 : line, "\t", 4);
		if (g_strv_length(field) == 4 && (!document || intercept_take_document(g_ascii_strtoull(field[0], NULL, 10), field[2]))) {
			GBytes *bytes = intercept_ask(env, g_ascii_strtoull(field[0], NULL, 10), field[2], field[1], field[3], document);
			if (bytes) {
				reply = intercept_uri(field[2]);
				g_mutex_lock(&intercept_lock);
				if (document)
					g_hash_table_add(intercept_main, g_strdup(reply));
				else
					g_hash_table_remove(intercept_main, reply);
				g_hash_table_replace(intercept_responses, g_strdup(reply), bytes);
				g_mutex_unlock(&intercept_lock);
			}
		}
		g_strfreev(field);
		g_free(line);
		g_autofree char *answer = g_strconcat(reply ? reply : "", "\n", NULL);
		if (!g_output_stream_write_all(out, answer, strlen(answer), NULL, NULL, NULL))
			break;
	}
	(*jvm)->DetachCurrentThread(jvm);
	return TRUE;
}

/* the response, as WebView.internalShouldInterceptRequest() wrote it: status code, reason phrase, content type
 * and "Name: value" header lines, an empty line, the data. Gives the lines of the head and the data. */
static char **intercept_parse(GBytes *bytes, GBytes **body)
{
	gsize size;
	const char *data = g_bytes_get_data(bytes, &size);
	// the end of the head: the empty line after the three fixed lines (whose third, the type, may be empty)
	const char *end = data;
	for (int i = 0; i < 3 && end; i++)
		end = memchr(end, '\n', size - (end - data)), end = end ? end + 1 : NULL;
	end = end ? g_strstr_len(end - 1, size - (end - 1 - data), "\n\n") : NULL;
	gsize head_length = end ? end - data : 0;
	g_autofree char *head = g_strndup(data, head_length);
	*body = g_bytes_new_from_bytes(bytes, end ? head_length + 2 : size, end ? size - head_length - 2 : 0);
	return g_strsplit(head, "\n", -1);
}

/* "A\t<URL>\n": a sound or video file of a page with an android-asset: or atl-intercept: URL (atl_gst_asset.c), answered
 * by "<length>\n<bytes>", or by "-1\n" */
static gboolean media_reply(JNIEnv *env, const char *uri, GOutputStream *out)
{
	goffset size = -1;
	g_autoptr(GInputStream) stream = NULL;
	g_autofree guint64 *pages = NULL;
	guint count = 0;
	g_mutex_lock(&intercept_lock);
	GBytes *bytes = NULL; // the answer that send_request_cb() of atl_webext.c just asked for
	g_autofree gpointer key = NULL;
	if (!g_hash_table_contains(intercept_main, uri))
		g_hash_table_steal_extended(intercept_responses, uri, &key, (gpointer *)&bytes);
	pages = g_new(guint64, g_hash_table_size(intercept_pages) + 1);
	GHashTableIter iter;
	gpointer id;
	g_hash_table_iter_init(&iter, intercept_pages);
	while (g_hash_table_iter_next(&iter, &id, NULL))
		pages[count++] = GPOINTER_TO_UINT(id);
	g_mutex_unlock(&intercept_lock);
	g_autofree char *original = intercept_original_uri(uri);
	if (original) {
		for (guint i = 0; !bytes && i < count; i++)
			bytes = intercept_ask(env, pages[i], original, "GET", "", FALSE);
		if (bytes) {
			g_autoptr(GBytes) body = NULL;
			g_auto(GStrv) head = intercept_parse(bytes, &body);
			if (head[0] && atoi(head[0]) < 400) {
				size = g_bytes_get_size(body);
				stream = g_memory_input_stream_new_from_bytes(body);
			}
		}
	} else {
		g_autoptr(GUri) parsed = g_uri_parse(uri, G_URI_FLAGS_NONE, NULL);
		(*env)->PushLocalFrame(env, 16);
		jobject this = NULL; // the app has one set of assets, so any of its WebViews will do
		g_mutex_lock(&intercept_lock);
		for (guint i = 0; !this && i < count; i++) {
			jweak weak = g_hash_table_lookup(intercept_pages, GUINT_TO_POINTER(pages[i]));
			this = weak ? (*env)->NewLocalRef(env, weak) : NULL;
		}
		g_mutex_unlock(&intercept_lock);
		gboolean is_asset;
		if (parsed && this)
			stream = asset_open(env, this, g_uri_get_path(parsed), &size, &is_asset, NULL);
		(*env)->PopLocalFrame(env, NULL);
	}
	g_clear_pointer(&bytes, g_bytes_unref);
	g_autofree char *length = g_strdup_printf("%" G_GOFFSET_FORMAT "\n", stream ? size : -1);
	if (!g_output_stream_write_all(out, length, strlen(length), NULL, NULL, NULL))
		return FALSE;
	return !stream || g_output_stream_splice(out, stream, G_OUTPUT_STREAM_SPLICE_CLOSE_SOURCE, NULL, NULL) == size;
}

/* The relative URLs in an intercepted response: WebKit would resolve them against the atl-intercept: URL the response
 * came from. They are replaced with the URLs they have on Android. */
static void absolute_specifier(const GMatchInfo *match, GString *result, const char *base)
{
	g_autofree char *before = g_match_info_fetch_named(match, "before");
	g_autofree char *specifier = g_match_info_fetch_named(match, "specifier");
	g_autofree char *url = specifier && *specifier ? g_uri_resolve_relative(base, specifier, G_URI_FLAGS_ENCODED, NULL) : NULL;
	if (url) {
		g_autofree char *quote = g_match_info_fetch_named(match, "quote");
		g_string_append_printf(result, "%s%s%s", before, url, quote);
	} else if (g_str_has_prefix(before, "import.meta")) {
		g_string_append_printf(result, "\"%s\"", base);
	} else {
		g_autofree char *all = g_match_info_fetch(match, 0);
		g_string_append(result, all);
	}
}

static GBytes *intercept_absolute_urls(GBytes *body, const char *url, GRegex *regex, const char *hint)
{
	gsize size;
	const char *data = g_bytes_get_data(body, &size);
	if (!size || size > G_MAXINT || !g_strstr_len(data, size, hint))
		return g_bytes_ref(body);
	GString *result = NULL;
	g_autoptr(GMatchInfo) match = NULL;
	gsize copied = 0;
	g_regex_match_full(regex, data, size, 0, 0, &match, NULL);
	while (g_match_info_matches(match)) {
		int start, end;
		g_match_info_fetch_pos(match, 0, &start, &end);
		if (!result)
			result = g_string_sized_new(size + 4096);
		g_string_append_len(result, data + copied, start - copied);
		absolute_specifier(match, result, url);
		copied = end;
		if (!g_match_info_next(match, NULL))
			break;
	}
	if (!result)
		return g_bytes_ref(body);
	g_string_append_len(result, data + copied, size - copied);
	return g_string_free_to_bytes(result);
}

/* WebKit resolves the imports of a module against the URL its response came from. The page asked for the first module
 * at its http(s) URL, so a chunk that imports it back ("./index.js", as Vite's do) would name it at its atl-intercept:
 * URL, and WebKit would load and run it a second time: two Reacts, where the hooks of one are not set up. So the
 * relative specifiers in the module, and import.meta.url, name the URLs the module has on Android. */
static GBytes *intercept_absolute_imports(GBytes *body, const char *url)
{
	static GRegex *regex = NULL;
	if (g_once_init_enter_pointer(&regex)) {
		g_once_init_leave_pointer(&regex, g_regex_new("(?<before>\\b(?:from|import)\\s*\\(?\\s*(?<quote>[\"'`]))(?<specifier>\\.{0,2}/[^\"'`\\s$]*)\\g{quote}"
		                                                "|(?<![.\\w$])(?<before>import\\.meta\\.url)\\b",
		                                                G_REGEX_RAW | G_REGEX_OPTIMIZE | G_REGEX_DUPNAMES, 0, NULL));
	}
	// a module may only pass on what another exports ("export{a}from'./b.js'", engender)
	g_autoptr(GBytes) changed = intercept_absolute_urls(body, url, regex, "import");
	return changed == body ? intercept_absolute_urls(body, url, regex, "from") : g_steal_pointer(&changed);
}

/* The fonts, pictures and style sheets a style sheet names: at an atl-intercept: URL the page's
 * Content-Security-Policy (such as "font-src * data:", where * stands for http and https only) would block them. */
static GBytes *intercept_absolute_style(GBytes *body, const char *url)
{
	static GRegex *regex = NULL;
	if (g_once_init_enter_pointer(&regex)) {
		g_once_init_leave_pointer(&regex, g_regex_new("(?<before>\\burl\\(\\s*(?<quote>[\"']?))(?<specifier>(?!#|[a-z][a-z0-9+.-]*:)[^\"'()\\s]+)\\g{quote}(?=\\s*\\))"
		                                                "|(?<before>@import\\s+(?<quote>[\"']))(?<specifier>(?![a-z][a-z0-9+.-]*:)[^\"'\\s]+)\\g{quote}",
		                                                G_REGEX_RAW | G_REGEX_CASELESS | G_REGEX_OPTIMIZE | G_REGEX_DUPNAMES, 0, NULL));
	}
	// a sheet that names both is changed by the first call already
	g_autoptr(GBytes) changed = intercept_absolute_urls(body, url, regex, "url(");
	return changed == body ? intercept_absolute_urls(body, url, regex, "@import") : g_steal_pointer(&changed);
}

/* A Content-Security-Policy that also lets the page load the app's answers: WebKit checks what a page preloads or a
 * style sheet names once more at the atl-intercept: URL, which "script-src 'self'" does not cover. That scheme only
 * ever serves what the app itself answers. */
static char *intercept_policy(const char *policy)
{
	g_auto(GStrv) directives = g_strsplit(policy, ";", -1);
	for (char **directive = directives; *directive; directive++) {
		const char *name = *directive + strspn(*directive, " \t\r\n");
		size_t length = strcspn(name, " \t\r\n");
		if (!g_strstr_len(name, length, "-src") || strstr(name + length, "'none'"))
			continue;
		char *extended = g_strdup_printf("%s " INTERCEPT_SCHEME ":", *directive);
		g_free(*directive);
		*directive = extended;
	}
	// workers start as blobs (web_worker.js): add that to worker-src, or to a copy of what stands in for it
	const char *stand_ins[] = {"worker-src", "child-src", "script-src", "default-src"};
	for (int i = 0; i < G_N_ELEMENTS(stand_ins); i++) {
		for (char **directive = directives; *directive; directive++) {
			const char *name = *directive + strspn(*directive, " \t\r\n");
			size_t length = strcspn(name, " \t\r\n");
			if (length != strlen(stand_ins[i]) || g_ascii_strncasecmp(name, stand_ins[i], length))
				continue;
			g_autofree char *others = g_strjoinv(";", directives);
			if (strstr(name + length, "'none'"))
				return g_steal_pointer(&others);
			// of two directives of one name the first counts
			return g_strdup_printf("worker-src%s blob:;%s", name + length, others);
		}
	}
	return g_strjoinv(";", directives);
}

static gboolean intercept_policy_meta(const GMatchInfo *match, GString *result, gpointer user_data)
{
	g_autofree char *before = g_match_info_fetch_named(match, "before");
	g_autofree char *policy = g_match_info_fetch_named(match, "policy");
	g_autofree char *quote = g_match_info_fetch_named(match, "quote");
	// 'self' may be written as &#39;self&#39; there, whose semicolons end no directive
	GString *plain = g_string_new(policy);
	const char *apostrophes[] = {"&#39;", "&#x27;", "&apos;"};
	for (int i = 0; i < G_N_ELEMENTS(apostrophes); i++)
		g_string_replace(plain, apostrophes[i], "'", 0);
	GString *extended = g_string_new_take(intercept_policy(plain->str));
	if (!strcmp(quote, "'"))
		g_string_replace(extended, "'", "&#39;", 0);
	g_string_append_printf(result, "%s%s%s", before, extended->str, quote);
	g_string_free(plain, TRUE);
	g_string_free(extended, TRUE);
	return FALSE;
}

// the same for the policies in an HTML document's <meta> elements
static GBytes *intercept_document(GBytes *body)
{
	static GRegex *regex = NULL;
	gsize size;
	const char *data = g_bytes_get_data(body, &size);
	if (g_once_init_enter_pointer(&regex)) {
		g_once_init_leave_pointer(&regex, g_regex_new("(?<before><meta\\b(?=[^>]*\\bcontent-security-policy\\b)[^>]*?\\bcontent\\s*=\\s*(?<quote>[\"']))(?<policy>.*?)\\g{quote}",
		                                                G_REGEX_RAW | G_REGEX_CASELESS | G_REGEX_DOTALL | G_REGEX_OPTIMIZE, 0, NULL));
	}
	if (!size || size > G_MAXINT || !g_regex_match_full(regex, data, size, 0, 0, NULL, NULL))
		return g_bytes_ref(body);
	char *document = g_regex_replace_eval(regex, data, size, 0, 0, intercept_policy_meta, NULL, NULL);
	return document ? g_bytes_new_take(document, strlen(document)) : g_bytes_ref(body);
}

/* A frame's document would have the atl-intercept: scheme's origin, so that the page around it, of the same site on
 * Android, could neither reach into it nor post messages to it with that site as the target (Minimal Primitives' games
 * never finished opening). Where the page around it is of the document's own site, this script stands at the
 * document's beginning, keeps the rest from being used and hands its text to that page, which writes it into the
 * frame under the document's http(s) URL (FRAMES_SCRIPT in atl_webext.c). The picture is never answered: the
 * frame's "load" event does not come before that. */
#define INTERCEPT_FRAME_SCRIPT \
	"<script>(function(){var o=location.ancestorOrigins;if(parent===window||!o||self.origin=='null')return;" \
	"var u=location.href.replace(/^atl-intercept:\\/\\/(https?)\\./,'$1://');if(new URL(u).origin!==o[0])return;" \
	"addEventListener('DOMContentLoaded',function(){var t=document.doctype;" \
	"parent.postMessage({'atl-frame':u,html:(t?new XMLSerializer().serializeToString(t):'')+document.querySelector('plaintext').textContent},o[0])});" \
	"document.write('<img hidden src=\"" INTERCEPT_SCHEME "://atl-files/wait\"><plaintext hidden>')})()</script>"

static GBytes *intercept_frame_document(GBytes *body)
{
	gsize size;
	const char *data = g_bytes_get_data(body, &size);
	gsize at = size >= 3 && !memcmp(data, "\xef\xbb\xbf", 3) ? 3 : 0;
	while (at < size && g_ascii_isspace(data[at]))
		at++;
	if (size - at > 9 && !g_ascii_strncasecmp(data + at, "<!doctype", 9)) {
		const char *end = memchr(data + at, '>', size - at);
		at = end ? end + 1 - data : at;
	}
	GByteArray *document = g_byte_array_sized_new(size + sizeof(INTERCEPT_FRAME_SCRIPT));
	g_byte_array_append(document, (const guint8 *)data, at);
	g_byte_array_append(document, (const guint8 *)INTERCEPT_FRAME_SCRIPT, strlen(INTERCEPT_FRAME_SCRIPT));
	g_byte_array_append(document, (const guint8 *)data + at, size - at);
	return g_byte_array_free_to_bytes(document);
}

// whether a page is opened with it: what a script fetches is asked for with "*/*"
static bool is_navigation(WebKitURISchemeRequest *request)
{
	SoupMessageHeaders *headers = webkit_uri_scheme_request_get_http_headers(request);
	const char *accept = headers ? soup_message_headers_get_list(headers, "Accept") : NULL;
	return accept && g_str_has_prefix(accept, "text/html,application/xhtml+xml");
}

static bool is_javascript(const char *type, const char *url)
{
	g_autofree char *path = NULL;
	return strstr(type, "javascript") || strstr(type, "ecmascript")
	    || (g_uri_split(url, G_URI_FLAGS_NONE, NULL, NULL, NULL, NULL, &path, NULL, NULL, NULL) && (g_str_has_suffix(path, ".js") || g_str_has_suffix(path, ".mjs")));
}

static bool is_style_sheet(const char *type, const char *url)
{
	g_autofree char *path = NULL;
	return strstr(type, "text/css")
	    || (g_uri_split(url, G_URI_FLAGS_NONE, NULL, NULL, NULL, NULL, &path, NULL, NULL, NULL) && g_str_has_suffix(path, ".css"));
}

static void intercept_respond(WebKitURISchemeRequest *request, GBytes *bytes)
{
	if (!bytes) {
		g_autoptr(GError) error = g_error_new(G_IO_ERROR, G_IO_ERROR_NOT_FOUND, "no intercepted response");
		webkit_uri_scheme_request_finish_error(request, error);
		return;
	}
	g_autoptr(GBytes) body = NULL;
	char **line = intercept_parse(bytes, &body);
	g_bytes_unref(bytes);
	g_autofree char *url = intercept_original_uri(webkit_uri_scheme_request_get_uri(request));
	if (url && g_strv_length(line) >= 3 && is_javascript(line[2], url)) {
		GBytes *script = intercept_absolute_imports(body, url);
		g_bytes_unref(body);
		body = script;
	} else if (url && g_strv_length(line) >= 3 && is_style_sheet(line[2], url)) {
		GBytes *style = intercept_absolute_style(body, url);
		g_bytes_unref(body);
		body = style;
	} else if (g_strv_length(line) >= 3 && strstr(line[2], "text/html")) {
		GBytes *document = intercept_document(body);
		g_bytes_unref(body);
		body = document;
		if (url && is_navigation(request)) {
			document = intercept_frame_document(body);
			g_bytes_unref(body);
			body = document;
		}
	}
	g_autoptr(GInputStream) stream = g_memory_input_stream_new_from_bytes(body);
	g_autoptr(WebKitURISchemeResponse) response = webkit_uri_scheme_response_new(stream, g_bytes_get_size(body));
	if (g_strv_length(line) >= 3) {
		webkit_uri_scheme_response_set_status(response, atoi(line[0]), line[1]);
		if (line[2][0])
			webkit_uri_scheme_response_set_content_type(response, line[2]);
		SoupMessageHeaders *headers = soup_message_headers_new(SOUP_MESSAGE_HEADERS_RESPONSE);
		for (char **header = line + 3; *header; header++) {
			char *colon = strchr(*header, ':');
			if (colon) {
				*colon = '\0';
				if (!g_ascii_strcasecmp(*header, "Content-Length")) // the stream has the length, and scripts are changed
					continue;
				g_autofree char *policy = g_ascii_strcasecmp(*header, "Content-Security-Policy") ? NULL : intercept_policy(colon + 1);
				soup_message_headers_append(headers, *header, g_strstrip(policy ? policy : colon + 1));
			}
		}
		/* like Chromium's WebView; "X-Content-Type-Options: nosniff" is checked against the header (Starling) */
		if (line[2][0])
			soup_message_headers_replace(headers, "Content-Type", line[2]);
		/* on Android the response belongs to the URL the page asked for; here the scheme is another origin, which
		 * the page's fetch() and XMLHttpRequest may read only with this */
		if (!soup_message_headers_get_one(headers, "Access-Control-Allow-Origin"))
			soup_message_headers_append(headers, "Access-Control-Allow-Origin", "*");
		webkit_uri_scheme_response_set_http_headers(response, headers);
	}
	g_strfreev(line);
	webkit_uri_scheme_request_finish_with_response(request, response);
}

static void append_request_header(const char *name, const char *value, gpointer headers)
{
	g_string_append_printf(headers, "%s: %s\x1f", name, value);
}

/* an atl-intercept: URL that no answer of the app is kept for, e.g. one resolved relative to an intercepted
 * response: the app is asked for its http(s) URL, on a thread of its own */
struct intercept_question {
	WebKitURISchemeRequest *request;
	guint64 page_id;
	char *uri;
	char *method;
	GString *headers;
};

static void intercept_question_free(struct intercept_question *question)
{
	g_object_unref(question->request);
	g_free(question->uri);
	g_free(question->method);
	g_string_free(question->headers, TRUE);
	g_free(question);
}

static void intercept_ask_thread(GTask *task, gpointer source, gpointer task_data, GCancellable *cancellable)
{
	struct intercept_question *question = task_data;
	JNIEnv *env;
	(*jvm)->AttachCurrentThread(jvm, (void **)&env, NULL);
	GBytes *bytes = intercept_ask(env, question->page_id, question->uri, question->method, question->headers->str, FALSE);
	(*jvm)->DetachCurrentThread(jvm);
	g_task_return_pointer(task, bytes, (GDestroyNotify)g_bytes_unref);
}

static void intercept_asked(GObject *source, GAsyncResult *result, gpointer user_data)
{
	struct intercept_question *question = g_task_get_task_data(G_TASK(result));
	intercept_respond(question->request, g_task_propagate_pointer(G_TASK(result), NULL));
}

static void main_frame_show(WebKitWebView *web_view, GBytes *response, const char *uri);

/* the files of an origin's private file system for web_worker.js: atl-intercept://atl-files/<operation>/<token>[/<path>].
 * "find" looks for the file named like the token in WebKit's storage and so learns the origin's folder; "read" gives a
 * file's bytes; "write" has the smallest size the file had since the last one, its new size, and each changed range as
 * position, length and bytes (numbers are 64 bits, little endian). */
struct private_file_question {
	WebKitURISchemeRequest *request;
	char *storage; // WebKit's folder with one folder for each origin
	GBytes *body;
};

static void private_file_question_free(struct private_file_question *question)
{
	g_object_unref(question->request);
	g_free(question->storage);
	g_bytes_unref(question->body);
	g_free(question);
}

static GHashTable *private_file_folders; // token -> the origin's folder; under intercept_lock

static gboolean private_file_find(const char *storage, const char *token)
{
	// <storage>/<top origin>/<origin>/FileSystem, both hashed
	g_autoptr(GDir) tops = g_dir_open(storage, 0, NULL);
	const char *top, *origin;
	while (tops && (top = g_dir_read_name(tops))) {
		g_autofree char *top_path = g_build_filename(storage, top, NULL);
		g_autoptr(GDir) origins = g_dir_open(top_path, 0, NULL);
		while (origins && (origin = g_dir_read_name(origins))) {
			g_autofree char *folder = g_build_filename(top_path, origin, "FileSystem", NULL);
			g_autofree char *file = g_build_filename(folder, token, NULL);
			if (!g_file_test(file, G_FILE_TEST_IS_REGULAR))
				continue;
			g_mutex_lock(&intercept_lock);
			if (!private_file_folders)
				private_file_folders = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, g_free);
			g_hash_table_insert(private_file_folders, g_strdup(token), g_steal_pointer(&folder));
			g_mutex_unlock(&intercept_lock);
			return TRUE;
		}
	}
	return FALSE;
}

// opens names[0]/names[1]/... below the folder of the token, never anything outside of it; -1 if there is no such file
static int private_file_open(const char *token, char **names)
{
	g_mutex_lock(&intercept_lock);
	g_autofree char *folder = private_file_folders ? g_strdup(g_hash_table_lookup(private_file_folders, token)) : NULL;
	g_mutex_unlock(&intercept_lock);
	int fd = folder && names[0] ? open(folder, O_PATH | O_DIRECTORY | O_CLOEXEC) : -1;
	for (char **name = names; fd >= 0 && *name; name++) {
		g_autofree char *plain = g_uri_unescape_string(*name, "/");
		int next = -1;
		if (plain && plain[0] && strcmp(plain, ".") && strcmp(plain, ".."))
			next = openat(fd, plain, O_NOFOLLOW | O_CLOEXEC | (name[1] ? O_PATH | O_DIRECTORY : O_RDWR));
		close(fd);
		fd = next;
	}
	return fd;
}

static gboolean private_file_write(int fd, const guint8 *data, gsize size)
{
	guint64 number[2];
	if (size < sizeof(number))
		return FALSE;
	memcpy(number, data, sizeof(number));
	if (ftruncate(fd, GUINT64_FROM_LE(number[0])))
		return FALSE;
	guint64 length = GUINT64_FROM_LE(number[1]);
	for (gsize offset = sizeof(number); offset < size;) {
		if (size - offset < sizeof(number))
			return FALSE;
		memcpy(number, data + offset, sizeof(number));
		offset += sizeof(number);
		guint64 position = GUINT64_FROM_LE(number[0]), count = GUINT64_FROM_LE(number[1]);
		if (count > size - offset)
			return FALSE;
		while (count) {
			ssize_t written = pwrite(fd, data + offset, count, position);
			if (written < 0 && errno == EINTR)
				continue;
			if (written <= 0)
				return FALSE;
			offset += written;
			position += written;
			count -= written;
		}
	}
	return !ftruncate(fd, length) && !fdatasync(fd);
}

static void private_file_thread(GTask *task, gpointer source, gpointer task_data, GCancellable *cancellable)
{
	struct private_file_question *question = task_data;
	// "atl-intercept:", "", "atl-files", operation, token, path...
	g_auto(GStrv) part = g_strsplit(webkit_uri_scheme_request_get_uri(question->request), "/", -1);
	GBytes *answer = NULL;
	// 24 random bytes
	if (g_strv_length(part) >= 5 && g_str_has_prefix(part[4], ".atl-") && strlen(part[4]) == 53 && strspn(part[4] + 5, "0123456789abcdef") == 48) {
		if (!strcmp(part[3], "find")) {
			if (private_file_find(question->storage, part[4]))
				answer = g_bytes_new(NULL, 0);
		} else {
			int fd = private_file_open(part[4], part + 5);
			struct stat info;
			if (fd < 0 || fstat(fd, &info) || !S_ISREG(info.st_mode)) {
				// no such file
			} else if (!strcmp(part[3], "write")) {
				gsize size;
				const guint8 *data = g_bytes_get_data(question->body, &size);
				if (private_file_write(fd, data, size))
					answer = g_bytes_new(NULL, 0);
			} else if (!strcmp(part[3], "read")) {
				guint8 *data = g_try_malloc(info.st_size + 1);
				gsize size = 0;
				ssize_t count = 0;
				while (data && size < info.st_size && ((count = read(fd, data + size, info.st_size - size)) > 0 || (count < 0 && errno == EINTR)))
					size += MAX(count, 0);
				if (data && count >= 0)
					answer = g_bytes_new_take(data, size);
				else
					g_free(data);
			}
			if (fd >= 0)
				close(fd);
		}
	}
	g_task_return_pointer(task, answer, (GDestroyNotify)g_bytes_unref);
}

static void private_file_answered(GObject *source, GAsyncResult *result, gpointer user_data)
{
	struct private_file_question *question = g_task_get_task_data(G_TASK(result));
	g_autoptr(GBytes) answer = g_task_propagate_pointer(G_TASK(result), NULL);
	g_autoptr(GInputStream) stream = answer ? g_memory_input_stream_new_from_bytes(answer) : g_memory_input_stream_new();
	g_autoptr(WebKitURISchemeResponse) response = webkit_uri_scheme_response_new(stream, answer ? g_bytes_get_size(answer) : 0);
	webkit_uri_scheme_response_set_content_type(response, "application/octet-stream");
	webkit_uri_scheme_response_set_status(response, answer ? 200 : 404, NULL);
	SoupMessageHeaders *headers = soup_message_headers_new(SOUP_MESSAGE_HEADERS_RESPONSE);
	soup_message_headers_append(headers, "Access-Control-Allow-Origin", "*"); // who knows the token may read
	webkit_uri_scheme_response_set_http_headers(response, headers);
	webkit_uri_scheme_request_finish_with_response(question->request, response);
}

static void private_file_request(WebKitURISchemeRequest *request)
{
	struct private_file_question *question = g_new0(struct private_file_question, 1);
	question->request = g_object_ref(request);
	WebKitNetworkSession *session = webkit_web_view_get_network_session(webkit_uri_scheme_request_get_web_view(request));
	question->storage = g_build_filename(webkit_website_data_manager_get_base_data_directory(webkit_network_session_get_website_data_manager(session)) ?: "/nonexistent", "storage", NULL);
	g_autoptr(GOutputStream) body = g_memory_output_stream_new_resizable();
	GInputStream *in = webkit_uri_scheme_request_get_http_body(request);
	if (in) {
		g_output_stream_splice(body, in, G_OUTPUT_STREAM_SPLICE_NONE, NULL, NULL);
		g_object_unref(in);
	}
	g_output_stream_close(body, NULL, NULL);
	question->body = g_memory_output_stream_steal_as_bytes(G_MEMORY_OUTPUT_STREAM(body));
	GTask *task = g_task_new(NULL, NULL, private_file_answered, NULL);
	g_task_set_task_data(task, question, (GDestroyNotify)private_file_question_free);
	g_task_run_in_thread(task, private_file_thread);
	g_object_unref(task);
}

// WebKit's handler of the atl-intercept: scheme
static void intercept_request_cb(WebKitURISchemeRequest *request, gpointer user_data)
{
	if (!strcmp(webkit_uri_scheme_request_get_uri(request), INTERCEPT_SCHEME "://atl-files/wait")) // INTERCEPT_FRAME_SCRIPT
		return;
	if (g_str_has_prefix(webkit_uri_scheme_request_get_uri(request), INTERCEPT_SCHEME "://atl-files/")) {
		private_file_request(request);
		return;
	}
	gpointer key, bytes = NULL;
	gboolean document = FALSE;
	g_mutex_lock(&intercept_lock);
	if (g_hash_table_steal_extended(intercept_responses, webkit_uri_scheme_request_get_uri(request), &key, &bytes))
		g_free(key);
	if (bytes)
		document = g_hash_table_remove(intercept_main, webkit_uri_scheme_request_get_uri(request));
	g_mutex_unlock(&intercept_lock);
	if (document) {
		/* a main frame document is to have its http(s) URL, not this scheme's: it is loaded in the place of this load,
		 * which the app doesn't hear of ("atl-replacing", see web_view_load_changed()) */
		WebKitWebView *web_view = webkit_uri_scheme_request_get_web_view(request);
		g_autofree char *url = intercept_original_uri(webkit_uri_scheme_request_get_uri(request));
		g_object_set_data(G_OBJECT(web_view), "atl-replacing", GINT_TO_POINTER(1));
		main_frame_show(web_view, bytes, url);
		g_bytes_unref(bytes);
		g_autoptr(GError) error = g_error_new(G_IO_ERROR, G_IO_ERROR_CANCELLED, "replaced");
		webkit_uri_scheme_request_finish_error(request, error);
		return;
	}
	if (bytes) {
		intercept_respond(request, bytes);
		return;
	}
	g_autofree char *uri = intercept_original_uri(webkit_uri_scheme_request_get_uri(request));
	if (!uri) {
		intercept_respond(request, NULL);
		return;
	}
	struct intercept_question *question = g_new0(struct intercept_question, 1);
	question->request = g_object_ref(request);
	question->page_id = webkit_web_view_get_page_id(webkit_uri_scheme_request_get_web_view(request));
	question->uri = g_steal_pointer(&uri);
	question->method = g_strdup(webkit_uri_scheme_request_get_http_method(request) ?: "GET");
	question->headers = g_string_new(NULL);
	if (webkit_uri_scheme_request_get_http_headers(request))
		soup_message_headers_foreach(webkit_uri_scheme_request_get_http_headers(request), append_request_header, question->headers);
	GTask *task = g_task_new(NULL, NULL, intercept_asked, NULL);
	g_task_set_task_data(task, question, (GDestroyNotify)intercept_question_free);
	g_task_run_in_thread(task, intercept_ask_thread);
	g_object_unref(task);
}

static void intercept_remove_socket(void)
{
	g_unlink(intercept_socket_path);
	g_autofree char *dir = g_path_get_dirname(intercept_socket_path);
	g_rmdir(dir);
}

/* before the web process starts: it loads the extension with the socket's path */
static void intercept_setup(WebKitWebContext *web_context)
{
	intercept_pages = g_hash_table_new(NULL, NULL);
	intercept_documents = g_hash_table_new_full(NULL, NULL, NULL, g_free);
	intercept_main = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, NULL);
	intercept_responses = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, (GDestroyNotify)g_bytes_unref);
	/* in the app's own cache directory: the Flatpak portal exposes only the app's directories to the web
	 * process's sandbox */
	g_autofree char *dir = g_strdup_printf("%s/atl-webext-%d", g_get_user_cache_dir(), getpid());
	g_mkdir_with_parents(dir, 0700);
	intercept_socket_path = g_build_filename(dir, "s", NULL);
	g_unlink(intercept_socket_path);
	/* a socket's path has room for 107 bytes and GLib cuts a longer one off, which the app's data folder with a long
	 * package or user name in it reaches: the folder is named by its file descriptor (as in atl_webext.c) */
	int dir_fd = open(dir, O_PATH | O_DIRECTORY | O_CLOEXEC);
	g_autofree char *short_path = g_strdup_printf("/proc/self/fd/%d/s", dir_fd);
	g_autoptr(GSocketAddress) address = g_unix_socket_address_new(short_path);
	GSocketService *service = g_threaded_socket_service_new(-1);
	g_autoptr(GError) error = NULL;
	gboolean listening = g_socket_listener_add_address(G_SOCKET_LISTENER(service), address, G_SOCKET_TYPE_STREAM, G_SOCKET_PROTOCOL_DEFAULT, NULL, NULL, &error);
	if (dir_fd >= 0)
		close(dir_fd);
	if (!listening) {
		g_warning("WebView: no shouldInterceptRequest(): %s", error->message);
		g_object_unref(service);
		return;
	}
	atexit(intercept_remove_socket);
	g_signal_connect(service, "run", G_CALLBACK(intercept_connection_cb), NULL);
	g_socket_service_start(service);
	webkit_web_context_add_path_to_sandbox(web_context, dir, FALSE);
	char *webext_dir = atl_install_path(ATL_WEBEXT_DIR);
	webkit_web_context_set_web_process_extensions_directory(web_context, webext_dir);
	g_free(webext_dir);
	webkit_web_context_set_web_process_extensions_initialization_user_data(web_context, g_variant_new_string(intercept_socket_path));
	webkit_web_context_register_uri_scheme(web_context, INTERCEPT_SCHEME, intercept_request_cb, NULL, NULL);
	webkit_security_manager_register_uri_scheme_as_cors_enabled(webkit_web_context_get_security_manager(web_context), INTERCEPT_SCHEME);
	webkit_security_manager_register_uri_scheme_as_secure(webkit_web_context_get_security_manager(web_context), INTERCEPT_SCHEME);
}

/* The part of WebKit's back-forward list that is this WebView's history (WebView.canGoBackOrForward()): a parked
 * WebKitWebView (park_web_view()) still has the pages of the View it served before, and WebKit can't remove entries
 * for WebView.clearHistory(). "atl-history-floor" is the oldest entry the View may go back to (with
 * "atl-history-floor-excl" set: the first one after it), "atl-history-ceiling" the newest one it may go forward to,
 * NULL for no limit. */
static void history_set_floor(WebKitWebView *web_view, WebKitBackForwardListItem *item, gboolean exclusive)
{
	g_object_set_data_full(G_OBJECT(web_view), "atl-history-floor", item ? g_object_ref(item) : NULL, item ? g_object_unref : NULL);
	g_object_set_data(G_OBJECT(web_view), "atl-history-floor-excl", GINT_TO_POINTER(exclusive));
}

static void history_set_ceiling(WebKitWebView *web_view, WebKitBackForwardListItem *item)
{
	g_object_set_data_full(G_OBJECT(web_view), "atl-history-ceiling", item ? g_object_ref(item) : NULL, item ? g_object_unref : NULL);
}

/* Going back to a page the app answered for loads that page anew, as a new entry at the end of WebKit's list: "atl-stands-for" of
 * the new item is the entry gone to, from which the next steps count. Returns that entry's place, seen from the
 * current one. */
static gint history_offset(WebKitBackForwardList *list)
{
	WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(list);
	WebKitBackForwardListItem *item = current ? g_object_get_data(G_OBJECT(current), "atl-stands-for") : NULL;
	for (gint i = -1; item && webkit_back_forward_list_get_nth_item(list, i); i--) {
		if (webkit_back_forward_list_get_nth_item(list, i) == item)
			return i;
	}
	return 0;
}

static gboolean history_can_go(WebKitWebView *web_view, gint steps)
{
	WebKitBackForwardList *list = webkit_web_view_get_back_forward_list(web_view);
	gint offset = steps ? history_offset(list) : 0;
	steps += offset;
	if (offset && steps >= 0) // the current entry stands for an earlier one: there is nothing after it but itself
		return FALSE;
	WebKitBackForwardListItem *target = webkit_back_forward_list_get_nth_item(list, steps);
	if (!target)
		return FALSE;
	WebKitBackForwardListItem *limit = g_object_get_data(G_OBJECT(web_view), steps < 0 ? "atl-history-floor" : "atl-history-ceiling");
	if (!limit)
		return TRUE;
	// the limit must not lie on the way to the target, the target itself may be it
	for (gint i = 0; i != steps; i += steps < 0 ? -1 : 1) {
		if (webkit_back_forward_list_get_nth_item(list, i) == limit)
			return FALSE;
	}
	return !(steps < 0 && target == limit && g_object_get_data(G_OBJECT(web_view), "atl-history-floor-excl"));
}

/* WebView.postUrl(): "atl-post" is how far the POST got, "atl-post-script" the script that submits the form */
enum { POST_NONE, POST_REQUESTED, POST_FORM_PAGE, POST_SUBMITTED };

static void post_set_stage(WebKitWebView *web_view, int stage)
{
	WebKitUserScript *script = g_object_get_data(G_OBJECT(web_view), "atl-post-script");
	if (stage != POST_REQUESTED && stage != POST_FORM_PAGE && script) {
		webkit_user_content_manager_remove_script(webkit_web_view_get_user_content_manager(web_view), script);
		g_object_set_data(G_OBJECT(web_view), "atl-post-script", NULL);
	}
	g_object_set_data(G_OBJECT(web_view), "atl-post", GINT_TO_POINTER(stage));
}

/* loadUrl("about:blank"): apps empty a WebView that way right before the load they want (react-native-webview does for
 * every new WebView). Chromium's second navigation then cancels the first, but WebKit has the empty page finish in
 * between, and what the app puts into the page from onPageFinished() is lost with it. So the empty page is loaded once the
 * app is done with its turn of the main loop, unless it started another load ("atl-blank-load", the source). As a view's
 * first page it waits longer, like for the renderer that a new view starts on Android: Joplin writes its page to a file
 * before it loads it, 15 to 40 ms after the empty one, and later than 150 ms on a busy computer. */
#define FIRST_BLANK_DELAY 600 /* ms */

static void blank_load_cancel(WebKitWebView *web_view)
{
	guint source = GPOINTER_TO_UINT(g_object_steal_data(G_OBJECT(web_view), "atl-blank-load"));
	if (source)
		g_source_remove(source);
}

/* A load of the app (loadUrl(), loadData*(), reload(), postUrl()): Chromium (AwContentBrowserClient::
 * ShouldOverrideUrlLoading()) does not offer application-initiated navigations to shouldOverrideUrlLoading()
 * unless they are a redirect. WebKit's navigation action does not say who started it, so the app's load is marked
 * until its own policy decision (or the end of its load, if WebKit asks none). WebKit asks for each of two loads right
 * after each other, also when the second has replaced the first (LibreCrate's preview: an empty page, then the note), so
 * "atl-app-load" counts them. "atl-app-load-new": begun since the last decision (1), since the last page (2) */
static void app_load_begin(WebKitWebView *web_view)
{
	blank_load_cancel(web_view);
	g_object_set_data(G_OBJECT(web_view), "atl-failure", NULL);
	int count = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-app-load"));
	g_object_set_data(G_OBJECT(web_view), "atl-app-load", GINT_TO_POINTER(count + 1));
	g_object_set_data(G_OBJECT(web_view), "atl-app-load-new", GINT_TO_POINTER(1 | 2));
	g_object_set_data(G_OBJECT(web_view), "atl-document", NULL);
	g_object_set_data(G_OBJECT(web_view), "atl-data-pending", NULL);
}

static gboolean app_load_take(WebKitWebView *web_view)
{
	int count = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-app-load"));
	int begun = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-app-load-new"));
	g_object_set_data(G_OBJECT(web_view), "atl-app-load", GINT_TO_POINTER(count ? count - 1 : 0));
	g_object_set_data(G_OBJECT(web_view), "atl-app-load-new", GINT_TO_POINTER(begun & ~1));
	return count > 0;
}

// marks of loads that got no decision of their own end here: later navigations are the page's
static void app_load_changed(WebKitWebView *web_view, WebKitLoadEvent load_event)
{
	int begun = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-app-load-new"));
	if (load_event == WEBKIT_LOAD_COMMITTED)
		g_object_set_data(G_OBJECT(web_view), "atl-app-load-new", GINT_TO_POINTER(begun &= ~2));
	if (!(begun & 1) || (load_event == WEBKIT_LOAD_FINISHED && !(begun & 2)))
		g_object_set_data(G_OBJECT(web_view), "atl-app-load", NULL);
}

static gboolean blank_load_start(gpointer user_data)
{
	WebKitWebView *web_view = user_data;
	g_object_steal_data(G_OBJECT(web_view), "atl-blank-load");
	app_load_begin(web_view);
	webkit_web_view_load_uri(web_view, "about:blank");
	return G_SOURCE_REMOVE;
}

/* The app's load of a main frame document: as Chromium does for any request, the app's WebViewClient is asked first
 * (shouldInterceptRequest() with isForMainFrame(), on a thread of its own) and its response is shown with the URL
 * as the document's own, so the page keeps the app's origin (e.g. https://localhost of Capacitor and
 * WebViewAssetLoader apps); without a response the URL is loaded as usual. WebKit takes the main document only as
 * data with a type and charset: the status and headers of the app's response are not the page's. */
struct main_frame_load {
	WebKitWebView *web_view;
	WebKitURIRequest *request;
	jobject this; // global reference
	char *method;
	char *headers;
	GBytes *response;
	guint serial;
};

static gboolean main_frame_load_free_idle(gpointer user_data)
{
	struct main_frame_load *load = user_data;
	JNIEnv *env = get_jni_env();
	(*env)->DeleteGlobalRef(env, load->this);
	g_object_unref(load->web_view);
	g_object_unref(load->request);
	g_free(load->method);
	g_free(load->headers);
	if (load->response)
		g_bytes_unref(load->response);
	g_free(load);
	return G_SOURCE_REMOVE;
}

/* whoever is done last with the task frees this, also its thread, which Java no longer knows then */
static void main_frame_load_free(struct main_frame_load *load)
{
	g_idle_add(main_frame_load_free_idle, load);
}

static void main_frame_ask(GTask *task, gpointer source, gpointer task_data, GCancellable *cancellable)
{
	struct main_frame_load *load = task_data;
	JNIEnv *env;
	(*jvm)->AttachCurrentThread(jvm, (void **)&env, NULL);
	(*env)->PushLocalFrame(env, 16);
	jbyteArray response = J__WebView__internalShouldInterceptRequest(env, load->this, _JSTRING(webkit_uri_request_get_uri(load->request)), _JSTRING(load->method), _JSTRING(load->headers), JNI_TRUE);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
		response = NULL;
	}
	if (response) {
		jsize length = (*env)->GetArrayLength(env, response);
		jbyte *bytes = (*env)->GetByteArrayElements(env, response, NULL);
		load->response = g_bytes_new(bytes, length);
		(*env)->ReleaseByteArrayElements(env, response, bytes, JNI_ABORT);
	}
	(*env)->PopLocalFrame(env, NULL);
	(*jvm)->DetachCurrentThread(jvm);
	g_task_return_boolean(task, TRUE);
}

/* shows the app's response as the document of uri. An alternate page of WebKit is its data under a URL with an entry in
 * the history, which the page's history.state and pushState() need (load_bytes() makes none); it is always UTF-8. Going
 * back to that entry or reloading it asks the app again (intercept_set_document()). */
static void main_frame_show(WebKitWebView *web_view, GBytes *response, const char *uri)
{
	g_autoptr(GBytes) body = NULL;
	char **line = intercept_parse(response, &body);
	// the type line is "<mime type>[; charset=<encoding>]", see internalShouldInterceptRequest()
	g_autofree char *mime_type = NULL;
	g_autofree char *charset = NULL;
	if (g_strv_length(line) >= 3 && line[2][0]) {
		char *parameters = strchr(line[2], ';');
		mime_type = g_strstrip(g_strndup(line[2], parameters ? parameters - line[2] : strlen(line[2])));
		char *charset_start = parameters ? strstr(parameters, "charset=") : NULL;
		if (charset_start)
			charset = g_strstrip(g_strdup(charset_start + strlen("charset=")));
	}
	g_strfreev(line);
	char *origin = uri_origin(uri);
	g_mutex_lock(&intercept_lock);
	if (!intercept_origins)
		intercept_origins = g_hash_table_new_full(NULL, NULL, NULL, g_free);
	g_hash_table_insert(intercept_origins, GUINT_TO_POINTER(webkit_web_view_get_page_id(web_view)), origin);
	g_mutex_unlock(&intercept_lock);
	if (!mime_type || !strcmp(mime_type, "text/html")) {
		GBytes *document = intercept_document(body);
		g_bytes_unref(body);
		body = document;
	}
	gsize size;
	const char *data = g_bytes_get_data(body, &size);
	if ((!mime_type || !strcmp(mime_type, "text/html")) && (!charset || !g_ascii_strcasecmp(charset, "utf-8")) && g_utf8_validate_len(data, size, NULL)) {
		g_autofree char *html = g_strndup(data ? data : "", size);
		webkit_web_view_load_alternate_html(web_view, html, uri, uri);
	} else if (!size) { // WebKit refuses to load nothing and stays at the page before
		webkit_web_view_load_plain_text(web_view, "");
	} else {
		webkit_web_view_load_bytes(web_view, body, mime_type ? mime_type : "text/html", charset, uri);
	}
}

static void main_frame_answered(GObject *source, GAsyncResult *result, gpointer user_data)
{
	struct main_frame_load *load = g_task_get_task_data(G_TASK(result));
	// a later load of the app replaced this one
	if (GPOINTER_TO_UINT(g_object_get_data(G_OBJECT(load->web_view), "atl-main-frame-load")) != load->serial)
		return;
	app_load_begin(load->web_view);
	if (!load->response) {
		webkit_web_view_load_request(load->web_view, load->request);
		return;
	}
	main_frame_show(load->web_view, load->response, webkit_uri_request_get_uri(load->request));
}

static void load_request(JNIEnv *env, jobject this, WebKitWebView *web_view, WebKitURIRequest *request)
{
	const char *uri = webkit_uri_request_get_uri(request);
	blank_load_cancel(web_view);
	if (strcmp(uri, "about:blank") == 0) {
		// a main frame load that still waits for the app's answer is replaced too
		g_object_set_data(G_OBJECT(web_view), "atl-main-frame-load", GUINT_TO_POINTER(GPOINTER_TO_UINT(g_object_get_data(G_OBJECT(web_view), "atl-main-frame-load")) + 1));
		gboolean first = !webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(web_view));
		guint source = g_timeout_add_full(G_PRIORITY_DEFAULT, first ? FIRST_BLANK_DELAY : 0, blank_load_start, g_object_ref(web_view), g_object_unref);
		g_object_set_data(G_OBJECT(web_view), "atl-blank-load", GUINT_TO_POINTER(source));
		return;
	}
	if (!intercept_pages || !(g_str_has_prefix(uri, "http:") || g_str_has_prefix(uri, "https:"))) {
		app_load_begin(web_view);
		webkit_web_view_load_request(web_view, request);
		return;
	}
	struct main_frame_load *load = g_new0(struct main_frame_load, 1);
	load->web_view = g_object_ref(web_view);
	load->request = g_object_ref(request);
	load->this = (*env)->NewGlobalRef(env, this);
	load->method = g_strdup(webkit_uri_request_get_http_method(request) ?: "GET");
	GString *headers = g_string_new(NULL);
	if (webkit_uri_request_get_http_headers(request))
		soup_message_headers_foreach(webkit_uri_request_get_http_headers(request), append_request_header, headers);
	load->headers = g_string_free(headers, FALSE);
	load->serial = GPOINTER_TO_UINT(g_object_get_data(G_OBJECT(web_view), "atl-main-frame-load")) + 1;
	g_object_set_data(G_OBJECT(web_view), "atl-main-frame-load", GUINT_TO_POINTER(load->serial));
	GTask *task = g_task_new(NULL, NULL, main_frame_answered, NULL);
	g_task_set_task_data(task, load, (GDestroyNotify)main_frame_load_free);
	g_task_run_in_thread(task, main_frame_ask);
	g_object_unref(task);
}

/* The page of WebView.loadDataWithBaseURL() (not a data: base URL): Chromium's history entry has the data (a data:
 * URL, NavigationEntry DataURLAsString), so reload() shows it again. WebKit's data load has no history entry
 * (WebPageProxy::loadData(): SessionHistoryVisibility::Hidden, DocumentLoader::urlForHistory()) and reload()
 * loads the base URL (FrameLoader::reload() has no substitute data). So the data of the page shown is kept with the
 * WebKitWebView ("atl-data", from the commit of its load to the commit of the next one); "atl-data-pending" is
 * the one of the app's load until it commits. */
struct data_load {
	GBytes *data;
	char *mime_type;
	char *base_url;
	char *history_url; // Chromium's virtual URL: WebView.getUrl()
	char *entry_url; // Chromium's NavigationEntry URL: WebView.getOriginalUrl()
	char *uri; // WebKit's URI of the page once committed
};

static void data_load_free(struct data_load *load)
{
	g_bytes_unref(load->data);
	g_free(load->mime_type);
	g_free(load->base_url);
	g_free(load->history_url);
	g_free(load->entry_url);
	g_free(load->uri);
	g_free(load);
}

static struct data_load *data_load_copy(struct data_load *load)
{
	struct data_load *copy = g_new(struct data_load, 1);
	*copy = (struct data_load){g_bytes_ref(load->data), g_strdup(load->mime_type), g_strdup(load->base_url), g_strdup(load->history_url), g_strdup(load->entry_url), NULL};
	return copy;
}

// the data of the page shown, NULL if it is not one of loadDataWithBaseURL()
static struct data_load *data_load_shown(WebKitWebView *web_view)
{
	return g_object_get_data(G_OBJECT(web_view), "atl-data");
}

// the app's load (app_load_begin()), and with a data load: its data until it commits
static void data_load_start(WebKitWebView *web_view, struct data_load *load)
{
	g_object_set_data_full(G_OBJECT(web_view), "atl-data-pending", load, load ? (GDestroyNotify)data_load_free : NULL);
	g_autoptr(GBytes) document = load && !g_strcmp0(load->mime_type, "text/html") ? intercept_document(load->data) : NULL;
	if (load)
		webkit_web_view_load_bytes(web_view, document ? document : load->data, load->mime_type, "utf-8", load->base_url);
}

// "atl-failure" of a web view
enum { FAILURE_REPORTED = 1, FAILURE_ERROR_PAGE };

static void web_view_load_changed(WebKitWebView *web_view, WebKitLoadEvent load_event, gpointer user_data)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(web_view_wrapper(GTK_WIDGET(web_view)));
	app_load_changed(web_view, load_event);
	/* the document of a main frame load took its place (intercept_request_cb()): the app hears of one load */
	int replacing = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-replacing"));
	if (load_event == WEBKIT_LOAD_COMMITTED) {
		g_object_set_data(G_OBJECT(web_view), "atl-replacing", NULL);
		intercept_set_document(web_view, NULL, FALSE);
		// the page gone back to is a new entry (see history_offset())
		g_autoptr(GObject) target = g_object_steal_data(G_OBJECT(web_view), "atl-history-target");
		WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(web_view));
		if (replacing && target && current && G_OBJECT(current) != target) {
			WebKitBackForwardListItem *first = g_object_get_data(target, "atl-stands-for");
			g_object_set_data_full(G_OBJECT(current), "atl-stands-for", g_object_ref(first ? (GObject *)first : target), g_object_unref);
		}
	} else if (replacing) {
		return;
	}
	// the page committed is the data load's, or another one (see struct data_load)
	if (load_event == WEBKIT_LOAD_COMMITTED) {
		struct data_load *pending = g_object_steal_data(G_OBJECT(web_view), "atl-data-pending");
		if (pending)
			pending->uri = g_strdup(webkit_web_view_get_uri(web_view));
		g_object_set_data_full(G_OBJECT(web_view), "atl-data", pending, pending ? (GDestroyNotify)data_load_free : NULL);
	}
	if (load_event == WEBKIT_LOAD_COMMITTED)
		g_object_set_data_full(G_OBJECT(web_view), "atl-shown-uri", g_strdup(webkit_web_view_get_uri(web_view)), g_free);
	/* after a failure (load_failed_cb()) WebKit ends the load with the address of the page before it and loads its error
	 * page, for the app one load that ends with the failed address */
	int failure = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-failure"));
	if (failure) {
		if (load_event == WEBKIT_LOAD_STARTED)
			g_object_set_data(G_OBJECT(web_view), "atl-failure", GINT_TO_POINTER(FAILURE_ERROR_PAGE));
		if (load_event == WEBKIT_LOAD_STARTED || failure == FAILURE_REPORTED)
			return;
		if (load_event == WEBKIT_LOAD_FINISHED)
			g_object_set_data(G_OBJECT(web_view), "atl-failure", NULL);
	}
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	// a new web process (process swap) may have given the page another id
	if (load_event == WEBKIT_LOAD_COMMITTED)
		intercept_set_page(env, web_view, this);
	/* a new entry replaced the forward entries that clearHistory() left in WebKit's list (NavigationController
	 * PruneAllButLastCommitted() drops them on Android) */
	if (load_event == WEBKIT_LOAD_COMMITTED && webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(web_view)) != g_object_get_data(G_OBJECT(web_view), "atl-history-ceiling"))
		history_set_ceiling(web_view, NULL);
	/* WebView.postUrl(): one load for the app (onPageStarted() of the form page, the rest from the POST) */
	int post = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-post"));
	gboolean hidden = (post == POST_REQUESTED || post == POST_FORM_PAGE) ? load_event != WEBKIT_LOAD_STARTED : post == POST_SUBMITTED;
	// the form page may still finish after the submission was decided; the POST's own load starts after that
	if (post == POST_SUBMITTED && load_event == WEBKIT_LOAD_STARTED)
		post_set_stage(web_view, POST_NONE);
	const char *document = load_event == WEBKIT_LOAD_STARTED ? g_object_get_data(G_OBJECT(web_view), "atl-document") : NULL;
	if (!hidden)
		J__WebView__internalLoadChanged(env, this, load_event, _JSTRING(document ? document : webkit_web_view_get_uri(web_view)));
	(*env)->DeleteLocalRef(env, this);
}

/* A small page is loaded before WebKit has told its title, while Chromium tells it first: apps ask for getTitle() in
 * onPageFinished() and would note the URL down as the page's name. So onPageFinished() waits a moment for it. */
#define TITLE_TIMEOUT_MS 20

struct waiting_finish {
	guint source;
};

static void waiting_finish_free(struct waiting_finish *finish)
{
	g_source_remove(finish->source);
	g_free(finish);
}

static void finish_page(WebKitWebView *web_view)
{
	struct waiting_finish *finish = g_object_steal_data(G_OBJECT(web_view), "atl-waiting-finish");
	if (!finish)
		return;
	waiting_finish_free(finish);
	web_view_load_changed(web_view, WEBKIT_LOAD_FINISHED, NULL);
}

static gboolean title_timeout(gpointer web_view)
{
	finish_page(web_view);
	return G_SOURCE_CONTINUE; // it is removed already
}

static void load_changed_cb(WebKitWebView *web_view, WebKitLoadEvent load_event, gpointer user_data)
{
	finish_page(web_view);
	const char *title = webkit_web_view_get_title(web_view);
	const char *uri = webkit_web_view_get_uri(web_view);
	if (load_event != WEBKIT_LOAD_FINISHED || (title && *title) || g_object_get_data(G_OBJECT(web_view), "atl-failure") || !g_strcmp0(uri, "about:blank")) {
		web_view_load_changed(web_view, load_event, user_data);
		return;
	}
	struct waiting_finish *finish = g_new0(struct waiting_finish, 1);
	finish->source = g_timeout_add(TITLE_TIMEOUT_MS, title_timeout, web_view);
	g_object_set_data_full(G_OBJECT(web_view), "atl-waiting-finish", finish, (GDestroyNotify)waiting_finish_free);
}

/* same-document navigations (e.g. only the fragment changed) don't emit load-changed, but Android still calls onPageFinished */
static void web_view_uri_changed(WebKitWebView *web_view, GParamSpec *pspec, gpointer user_data)
{
	// the URI of a load that the app just asked for is not a page that finished
	if (g_object_get_data(G_OBJECT(web_view), "atl-app-load"))
		return;
	// a load that failed or was stopped: the URI is the shown page's again
	const char *uri = webkit_web_view_get_uri(web_view);
	if (!webkit_web_view_is_loading(web_view) && !g_strcmp0(uri, g_object_get_data(G_OBJECT(web_view), "atl-shown-uri")))
		return;
	if (!webkit_web_view_is_loading(web_view))
		g_object_set_data_full(G_OBJECT(web_view), "atl-shown-uri", g_strdup(uri), g_free);
	if (!webkit_web_view_is_loading(web_view))
		web_view_load_changed(web_view, WEBKIT_LOAD_FINISHED, user_data);
}

/* Android's WebView has no context menu of its own: a right click only reaches the page (contextmenu
 * event). Keep WebKit's menu where Android shows its text actions instead (editable text, a selection). */
static gboolean context_menu_cb(WebKitWebView *web_view, WebKitContextMenu *context_menu, WebKitHitTestResult *hit_test_result, gpointer user_data)
{
	return !webkit_hit_test_result_context_is_editable(hit_test_result) && !webkit_hit_test_result_context_is_selection(hit_test_result);
}

/* WebView.getHitTestResult(): Chromium keeps the data of the last hit test (AwContents.mPossiblyStaleHitTestData),
 * here that is the element under the pointer */
static void mouse_target_changed_cb(WebKitWebView *web_view, WebKitHitTestResult *hit_test_result, guint modifiers, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	const char *link = webkit_hit_test_result_context_is_link(hit_test_result) ? webkit_hit_test_result_get_link_uri(hit_test_result) : NULL;
	const char *label = link ? webkit_hit_test_result_get_link_label(hit_test_result) : NULL;
	const char *image = webkit_hit_test_result_context_is_image(hit_test_result) ? webkit_hit_test_result_get_image_uri(hit_test_result) : NULL;
	jstring jlink = link ? _JSTRING(link) : NULL;
	jstring jlabel = label ? _JSTRING(label) : NULL;
	jstring jimage = image ? _JSTRING(image) : NULL;
	J__WebView__internalHitTest(env, this, jlink, jlabel, jimage, !!webkit_hit_test_result_context_is_editable(hit_test_result));
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	if (jlink)
		(*env)->DeleteLocalRef(env, jlink);
	if (jlabel)
		(*env)->DeleteLocalRef(env, jlabel);
	if (jimage)
		(*env)->DeleteLocalRef(env, jimage);
	(*env)->DeleteLocalRef(env, this);
}

// WebView.FindListener: the result of findAllAsync()/findNext()
static void find_result(WrapperWidget *wrapper, guint match_count)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	J__WebView__internalFindResult(env, this, match_count);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
}

static void found_text_cb(WebKitFindController *find_controller, guint match_count, WrapperWidget *wrapper)
{
	find_result(wrapper, match_count);
}

static void failed_to_find_text_cb(WebKitFindController *find_controller, WrapperWidget *wrapper)
{
	find_result(wrapper, 0);
}

static void title_changed_cb(WebKitWebView *web_view, GParamSpec *pspec, WrapperWidget *wrapper)
{
	const char *title = webkit_web_view_get_title(web_view);
	JNIEnv *env = get_jni_env();
	jobject this = title && *title ? webview_jobject(env, wrapper) : NULL;
	if (!this)
		return;
	J__WebView__internalTitle(env, this, _JSTRING(title));
	(*env)->DeleteLocalRef(env, this);
	finish_page(web_view);
}

static void favicon_changed_cb(WebKitWebView *web_view, GParamSpec *pspec, WrapperWidget *wrapper)
{
	GdkTexture *icon = webkit_web_view_get_favicon(web_view);
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	J__WebView__internalFavicon(env, this, _INTPTR(icon ? g_object_ref(icon) : NULL));
	(*env)->DeleteLocalRef(env, this);
}

static void load_progress_cb(WebKitWebView *web_view, GParamSpec *pspec, WrapperWidget *wrapper)
{
	int percent = webkit_web_view_get_estimated_load_progress(web_view) * 100;
	// in steps of 5, the app hears of the start (10) and the end (100) with load-changed
	if (percent <= 10 || percent >= 100 || percent / 5 == GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-progress")))
		return;
	g_object_set_data(G_OBJECT(web_view), "atl-progress", GINT_TO_POINTER(percent / 5));
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	J__WebView__internalProgress(env, this, percent);
	(*env)->DeleteLocalRef(env, this);
}

static void close_cb(WebKitWebView *web_view, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	J__WebView__internalClose(env, this);
	(*env)->DeleteLocalRef(env, this);
}

/* WebViewClient.ERROR_* of a failed load, as Chromium maps its own errors (ErrorCodeConversionHelper) */
static int web_error_code(const GError *error)
{
	if (error->domain == G_RESOLVER_ERROR)
		return -2; // ERROR_HOST_LOOKUP
	if (error->domain == G_TLS_ERROR)
		return -11; // ERROR_FAILED_SSL_HANDSHAKE
	if (error->domain == G_IO_ERROR) {
		switch (error->code) {
		case G_IO_ERROR_CONNECTION_REFUSED:
		case G_IO_ERROR_HOST_UNREACHABLE:
		case G_IO_ERROR_NETWORK_UNREACHABLE:
		case G_IO_ERROR_PROXY_FAILED:
			return -6; // ERROR_CONNECT
		case G_IO_ERROR_TIMED_OUT:
			return -8; // ERROR_TIMEOUT
		case G_IO_ERROR_NOT_FOUND:
			return -14; // ERROR_FILE_NOT_FOUND
		default:
			return -7; // ERROR_IO
		}
	}
	if (error->domain == WEBKIT_NETWORK_ERROR) {
		if (error->code == WEBKIT_NETWORK_ERROR_UNKNOWN_PROTOCOL)
			return -10; // ERROR_UNSUPPORTED_SCHEME
		if (error->code == WEBKIT_NETWORK_ERROR_FILE_DOES_NOT_EXIST)
			return -14;
	}
	return -1; // ERROR_UNKNOWN
}

static gboolean load_failed_cb(WebKitWebView *web_view, WebKitLoadEvent event, const char *uri, GError *error, WrapperWidget *wrapper)
{
	/* a load that another one, the app, a download or a player ended is no error on Android either (and WebKit shows no
	 * error page: webkitWebViewLoadFail()) */
	if (g_error_matches(error, WEBKIT_NETWORK_ERROR, WEBKIT_NETWORK_ERROR_CANCELLED) ||
	    g_error_matches(error, WEBKIT_POLICY_ERROR, WEBKIT_POLICY_ERROR_FRAME_LOAD_INTERRUPTED_BY_POLICY_CHANGE) ||
	    g_error_matches(error, WEBKIT_MEDIA_ERROR, WEBKIT_MEDIA_ERROR_WILL_HANDLE_LOAD))
		return FALSE;
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return FALSE;
	g_object_set_data(G_OBJECT(web_view), "atl-failure", GINT_TO_POINTER(FAILURE_REPORTED));
	g_object_set_data(G_OBJECT(web_view), "atl-app-load", NULL);
	J__WebView__internalLoadFailed(env, this, _JSTRING(uri), web_error_code(error), _JSTRING(error->message));
	(*env)->DeleteLocalRef(env, this);
	// the app loads something itself, as an own error page: not WebKit's
	if (!g_object_get_data(G_OBJECT(web_view), "atl-app-load"))
		return FALSE;
	g_object_set_data(G_OBJECT(web_view), "atl-failure", NULL);
	return TRUE;
}

static gboolean tls_failed_cb(WebKitWebView *web_view, const char *uri, GTlsCertificate *certificate, GTlsCertificateFlags errors, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return FALSE;
	// android.net.http.SslError
	int error = errors & G_TLS_CERTIFICATE_UNKNOWN_CA ? 3 : errors & G_TLS_CERTIFICATE_BAD_IDENTITY ? 2 :
	            errors & G_TLS_CERTIFICATE_EXPIRED ? 1 : errors & G_TLS_CERTIFICATE_NOT_ACTIVATED ? 0 : 5;
	g_autofree char *pem = NULL;
	g_object_get(certificate, "certificate-pem", &pem, NULL);
	J__WebView__internalSslError(env, this, _JSTRING(uri), _JSTRING(pem ? pem : ""), error);
	(*env)->DeleteLocalRef(env, this);
	return TRUE;
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1allowCertificate(JNIEnv *env, jobject this, jlong widget_ptr, jstring pem_jstr, jstring host_jstr)
{
	if (!host_jstr)
		return;
	const char *pem = (*env)->GetStringUTFChars(env, pem_jstr, NULL);
	const char *host = (*env)->GetStringUTFChars(env, host_jstr, NULL);
	g_autoptr(GTlsCertificate) certificate = g_tls_certificate_new_from_pem(pem, -1, NULL);
	if (certificate)
		webkit_network_session_allow_tls_certificate_for_host(webkit_web_view_get_network_session(WEBKIT_WEB_VIEW(_PTR(widget_ptr))), certificate, host);
	(*env)->ReleaseStringUTFChars(env, host_jstr, host);
	(*env)->ReleaseStringUTFChars(env, pem_jstr, pem);
}

static gboolean authenticate_cb(WebKitWebView *web_view, WebKitAuthenticationRequest *request, WrapperWidget *wrapper)
{
	WebKitAuthenticationScheme scheme = webkit_authentication_request_get_scheme(request);
	if (scheme == WEBKIT_AUTHENTICATION_SCHEME_CLIENT_CERTIFICATE_REQUESTED || scheme == WEBKIT_AUTHENTICATION_SCHEME_CLIENT_CERTIFICATE_PIN_REQUESTED)
		return FALSE;
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return FALSE;
	const char *realm = webkit_authentication_request_get_realm(request);
	g_object_ref(request); // until native_authenticate()
	jboolean taken = J__WebView__internalAuthenticate(env, this, _INTPTR(request), _JSTRING(webkit_authentication_request_get_host(request)),
	                                                  _JSTRING(realm ? realm : ""), webkit_authentication_request_is_retry(request));
	if (!taken)
		g_object_unref(request);
	(*env)->DeleteLocalRef(env, this);
	return taken;
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1authenticate(JNIEnv *env, jclass class, jlong request_ptr, jstring user_jstr, jstring password_jstr)
{
	g_autoptr(WebKitAuthenticationRequest) request = _PTR(request_ptr);
	if (!user_jstr) {
		webkit_authentication_request_authenticate(request, NULL);
		return;
	}
	const char *user = (*env)->GetStringUTFChars(env, user_jstr, NULL);
	const char *password = (*env)->GetStringUTFChars(env, password_jstr, NULL);
	WebKitCredential *credential = webkit_credential_new(user, password, WEBKIT_CREDENTIAL_PERSISTENCE_FOR_SESSION);
	webkit_authentication_request_authenticate(request, credential);
	webkit_credential_free(credential);
	(*env)->ReleaseStringUTFChars(env, password_jstr, password);
	(*env)->ReleaseStringUTFChars(env, user_jstr, user);
}

static void web_process_terminated_cb(WebKitWebView *web_view, WebKitWebProcessTerminationReason reason, WrapperWidget *wrapper)
{
	if (reason == WEBKIT_WEB_PROCESS_TERMINATED_BY_API)
		return;
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	J__WebView__internalRenderProcessGone(env, this, reason == WEBKIT_WEB_PROCESS_CRASHED);
	(*env)->DeleteLocalRef(env, this);
}

static void resource_response_cb(WebKitWebResource *resource, GParamSpec *pspec, WebKitWebView *web_view)
{
	WebKitURIResponse *response = webkit_web_resource_get_response(resource);
	guint status = response ? webkit_uri_response_get_status_code(response) : 0;
	if (status < 400)
		return;
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, WRAPPER_WIDGET(web_view_wrapper(GTK_WIDGET(web_view))));
	if (!this)
		return;
	const char *method = g_object_get_data(G_OBJECT(resource), "atl-method"), *type = webkit_uri_response_get_mime_type(response);
	J__WebView__internalHttpError(env, this, _JSTRING(webkit_web_resource_get_uri(resource)), _JSTRING(method ? method : "GET"),
	                              resource == webkit_web_view_get_main_resource(web_view), status, type ? _JSTRING(type) : NULL);
	(*env)->DeleteLocalRef(env, this);
}

static void resource_load_started_cb(WebKitWebView *web_view, WebKitWebResource *resource, WebKitURIRequest *request, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, WRAPPER_WIDGET(web_view_wrapper(GTK_WIDGET(web_view))));
	if (!this || g_object_get_data(G_OBJECT(web_view), "atl-failure"))
		return;
	g_object_set_data_full(G_OBJECT(resource), "atl-method", g_strdup(webkit_uri_request_get_http_method(request)), g_free);
	g_signal_connect_object(resource, "notify::response", G_CALLBACK(resource_response_cb), web_view, 0);
	J__WebView__internalLoadResource(env, this, _JSTRING(webkit_uri_request_get_uri(request)));
	(*env)->DeleteLocalRef(env, this);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1watchResources(JNIEnv *env, jobject this, jlong widget_ptr, jboolean watch)
{
	GObject *web_view = G_OBJECT(_PTR(widget_ptr));
	g_signal_handlers_disconnect_by_func(web_view, resource_load_started_cb, NULL);
	if (watch)
		g_signal_connect(web_view, "resource-load-started", G_CALLBACK(resource_load_started_cb), NULL);
}

static GdkRGBA web_view_accent_color(GtkWidget *web_view);
static void drop_new_window(WebKitWebView *view);

static WebKitWebView *new_web_view(WebKitWebView *related, WebKitSettings *settings)
{
	WebKitUserContentManager *own_content_manager = webkit_user_content_manager_new();
	GtkWidget *webview = g_object_new(WEBKIT_TYPE_WEB_VIEW, "related-view", related, "user-content-manager", own_content_manager, "settings", settings, NULL);
	g_object_unref(own_content_manager);
	// the page gets this color when it is created, see web_view_css_changed()
	GdkRGBA accent_color = web_view_accent_color(webview);
	g_object_set_data_full(G_OBJECT(webview), "atl-accent-color", gdk_rgba_copy(&accent_color), (GDestroyNotify)gdk_rgba_free);
	// never finalized, see park_web_view()
	return g_object_ref(WEBKIT_WEB_VIEW(webview));
}

/* A window that a page opens (window.open(), a link with a target): the page may go on using it at once
 * (postMessage(), w.document), so WebKit wants its view now, while the app hands over its WebView in a message
 * (WebChromeClient.onCreateWindow()). The view for the window is made here, and the next WebView that the app
 * creates gets it (native_constructor()); an app that hands over one it had before loads the URL there. */
static WebKitWebView *new_window_view = NULL;

static GtkWidget *create_cb(WebKitWebView *web_view, WebKitNavigationAction *action, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return NULL;
	jboolean gesture = webkit_navigation_action_is_user_gesture(action);
	jstring uri = _JSTRING(webkit_uri_request_get_uri(webkit_navigation_action_get_request(action)));
	WebKitWebView *view = NULL;
	if (!J__WebView__internalOpensWindows(env, this, gesture)) {
		J__WebView__internalNewWindow(env, this, uri, gesture);
	} else if (!new_window_view) {
		new_window_view = view = new_web_view(web_view, webkit_web_view_get_settings(web_view));
		if (!J__WebView__internalCreateWindow(env, this, uri, gesture, _INTPTR(view))) {
			drop_new_window(view);
			view = NULL;
		}
	}
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	return view ? GTK_WIDGET(view) : NULL;
}

/* the app has answered: without a WebView that took the view, the window is gone */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1windowCreated(JNIEnv *env, jclass class, jlong view_ptr)
{
	WebKitWebView *view = _PTR(view_ptr);
	drop_new_window(view);
}

/* asks the app's WebViewClient.shouldOverrideUrlLoading() */
static void override_url_loading(WebKitWebView *web_view, WebKitPolicyDecision *decision, const char *uri, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	// a page without its WebView doesn't navigate anywhere
	jboolean overridden = this ? J__WebView__internalShouldOverrideUrlLoading(env, this, _JSTRING(uri)) : JNI_TRUE;
	if (this)
		(*env)->DeleteLocalRef(env, this);
	if (overridden) {
		post_set_stage(web_view, POST_NONE);
		webkit_policy_decision_ignore(decision);
	} else {
		intercept_set_document(web_view, uri, TRUE);
		webkit_policy_decision_use(decision);
	}
}

struct frame_question {
	WebKitPolicyDecision *decision;
	WrapperWidget *wrapper;
	char *uri;
};

static void frame_question_answered(GObject *source, GAsyncResult *result, gpointer user_data)
{
	struct frame_question *question = user_data;
	WebKitWebView *web_view = WEBKIT_WEB_VIEW(source);
	JSCValue *value = webkit_web_view_call_async_javascript_function_finish(web_view, result, NULL);
	if (value && jsc_value_to_boolean(value))
		webkit_policy_decision_use(question->decision);
	else
		override_url_loading(web_view, question->decision, question->uri, question->wrapper);
	g_clear_object(&value);
	g_object_unref(question->decision);
	g_object_unref(question->wrapper);
	g_free(question->uri);
	g_free(question);
}

static gboolean decide_policy(WebKitWebView *web_view, WebKitPolicyDecision *decision, WebKitPolicyDecisionType type, WrapperWidget *wrapper)
{
	if (type == WEBKIT_POLICY_DECISION_TYPE_NEW_WINDOW_ACTION) {
		webkit_policy_decision_use(decision); // goes on in create_cb()
		return TRUE;
	}
	if (type == WEBKIT_POLICY_DECISION_TYPE_NAVIGATION_ACTION) {
		WebKitNavigationPolicyDecision *nav = WEBKIT_NAVIGATION_POLICY_DECISION(decision);
		WebKitNavigationAction *action = webkit_navigation_policy_decision_get_navigation_action(nav);
		WebKitURIRequest *request = webkit_navigation_action_get_request(action);
		const gchar *uri = webkit_uri_request_get_uri(request);
		/* goBack()/goForward() of the app: Chromium does not ask shouldOverrideUrlLoading() for history
		 * navigations (PAGE_TRANSITION_FORWARD_BACK) */
		if (webkit_navigation_action_get_navigation_type(action) == WEBKIT_NAVIGATION_TYPE_BACK_FORWARD) {
			intercept_set_document(web_view, uri, TRUE);
			if (!g_object_get_data(G_OBJECT(web_view), "atl-history-target")) { // the page's history.back()
				WebKitBackForwardList *list = webkit_web_view_get_back_forward_list(web_view);
				for (gint i = 1; webkit_back_forward_list_get_nth_item(list, -i) || webkit_back_forward_list_get_nth_item(list, i); i++) {
					WebKitBackForwardListItem *back = webkit_back_forward_list_get_nth_item(list, -i);
					WebKitBackForwardListItem *item = back && !g_strcmp0(webkit_back_forward_list_item_get_uri(back), uri) ? back : webkit_back_forward_list_get_nth_item(list, i);
					if (item && !g_strcmp0(webkit_back_forward_list_item_get_uri(item), uri)) {
						g_object_set_data_full(G_OBJECT(web_view), "atl-history-target", g_object_ref(item), g_object_unref);
						break;
					}
				}
			}
			webkit_policy_decision_use(decision);
			return TRUE;
		}
		/* WebView.postUrl(): the form page was the app's load, its submission is the POST of that same load; any
		 * other navigation ends the postUrl() */
		int post = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(web_view), "atl-post"));
		if (post && webkit_navigation_action_get_navigation_type(action) == WEBKIT_NAVIGATION_TYPE_FORM_SUBMITTED) {
			post_set_stage(web_view, POST_SUBMITTED);
			webkit_policy_decision_use(decision);
			return TRUE;
		}
		post_set_stage(web_view, post == POST_REQUESTED ? POST_FORM_PAGE : POST_NONE);

		/* AwContentBrowserClient::ShouldOverrideUrlLoading(): only GETs can be overridden, and the app's own
		 * navigations only when they are a redirect */
		gboolean redirect = webkit_navigation_action_is_redirect(action);
		gboolean app_load = !redirect && app_load_take(web_view);
		const gchar *method = webkit_uri_request_get_http_method(request);
		if (app_load || (method && strcmp(method, "GET") != 0)) {
			intercept_set_document(web_view, uri, webkit_navigation_action_get_navigation_type(action) == WEBKIT_NAVIGATION_TYPE_RELOAD);
			webkit_policy_decision_use(decision);
			return TRUE;
		}

		/* AwContentBrowserClient::ShouldOverrideUrlLoading(): with http(s) and about: only the navigations of the main
		 * frame can be overridden. WebKitGTK does not tell which frame navigates. about:blank is practically always a
		 * new frame; for http(s), one that no user started may be a frame of the page: the page is asked first. */
		if (g_ascii_strncasecmp(uri, "about:", strlen("about:")) == 0) {
			webkit_policy_decision_use(decision);
			return TRUE;
		}
		if (!redirect && webkit_navigation_action_get_navigation_type(action) == WEBKIT_NAVIGATION_TYPE_OTHER &&
		    !webkit_navigation_action_is_user_gesture(action) && g_str_has_prefix(uri, "http")) {
			struct frame_question *question = g_new0(struct frame_question, 1);
			question->decision = g_object_ref(decision);
			question->wrapper = g_object_ref(wrapper);
			question->uri = g_strdup(uri);
			GVariantDict arguments;
			g_variant_dict_init(&arguments, NULL);
			g_variant_dict_insert(&arguments, "uri", "s", uri);
			webkit_web_view_call_async_javascript_function(web_view,
			    "for(const f of document.querySelectorAll('iframe,frame,object,embed'))if((f.src||f.data)===uri)return true;return false;", -1,
			    g_variant_dict_end(&arguments), NULL, NULL, NULL, frame_question_answered, question);
			return TRUE;
		}
		override_url_loading(web_view, decision, uri, wrapper);
		return TRUE;
	}
	/* a response WebKit can't show, or one to be saved (Content-Disposition: attachment), is a download: as in
	 * Chromium it goes to the app's DownloadListener (WebView.setDownloadListener()) and isn't loaded */
	if (type == WEBKIT_POLICY_DECISION_TYPE_RESPONSE) {
		WebKitResponsePolicyDecision *response_decision = WEBKIT_RESPONSE_POLICY_DECISION(decision);
		WebKitURIResponse *response = webkit_response_policy_decision_get_response(response_decision);
		SoupMessageHeaders *headers = webkit_uri_response_get_http_headers(response);
		const char *disposition = headers ? soup_message_headers_get_one(headers, "Content-Disposition") : NULL;
		if (webkit_response_policy_decision_is_mime_type_supported(response_decision) && !(disposition && g_ascii_strncasecmp(disposition, "attachment", strlen("attachment")) == 0))
			return FALSE;
		JNIEnv *env = get_jni_env();
		jobject this = webview_jobject(env, wrapper);
		if (this) {
			J__WebView__internalDownloadStart(env, this, _JSTRING(webkit_uri_response_get_uri(response)), disposition ? _JSTRING(disposition) : NULL, _JSTRING(webkit_uri_response_get_mime_type(response)), webkit_uri_response_get_content_length(response));
			(*env)->DeleteLocalRef(env, this);
		}
		webkit_policy_decision_ignore(decision);
		return TRUE;
	}
	return FALSE;
}

/* Web APIs that Chromium's WebView has and that WebKitGTK contains, switched off by default */
static void enable_chromium_features(WebKitSettings *settings)
{
	if (getenv("ATL_WEB_CONSOLE")) // for debugging: all messages of the pages, also those of workers
		webkit_settings_set_enable_write_console_messages_to_stdout(settings, TRUE);
	static const char *const names[] = {
		"ScreenOrientationAPI",
		"RequestIdleCallback",
		"StorageAPI", "StorageAPIEstimate",                        // navigator.storage
		"FileSystem", "AccessHandle", "FileSystemWritableStream", // navigator.storage.getDirectory()
		"EnterKeyHint",
		NULL,
	};
	WebKitFeatureList *features = webkit_settings_get_all_features();
	for (gsize i = 0; i < webkit_feature_list_get_length(features); i++) {
		WebKitFeature *feature = webkit_feature_list_get(features, i);
		if (g_strv_contains(names, webkit_feature_get_identifier(feature)))
			webkit_settings_set_feature_enabled(settings, feature, TRUE);
	}
	webkit_feature_list_unref(features);
}

/* messages from the JavaScript side of addJavascriptInterface() and from the console forwarding script */
static void script_message_cb(WebKitUserContentManager *manager, JSCValue *value, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return;
	char *message = jsc_value_to_string(value);
	J__WebView__internalJsMessage(env, this, _JSTRING(message));
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	g_free(message);
}

struct evaluate_js_data {
	WrapperWidget *wrapper;
	jobject callback;
};

static void evaluate_js_cb(GObject *source, GAsyncResult *result, gpointer user_data)
{
	struct evaluate_js_data *data = user_data;
	GError *error = NULL;
	char *json = NULL;
	JSCValue *value = webkit_web_view_evaluate_javascript_finish(WEBKIT_WEB_VIEW(source), result, &error);
	if (error) {
		fprintf(stderr, "WebView.evaluateJavascript(): %s\n", error->message);
		g_error_free(error);
	} else if (value) {
		json = jsc_value_to_json(value, 0);
		g_object_unref(value);
	}
	if (data->callback) {
		JNIEnv *env = get_jni_env();
		// the WebView was destroyed meanwhile: like on Android, the callback is dropped
		jobject this = webview_jobject(env, data->wrapper);
		if (this && web_view_wrapper(GTK_WIDGET(source)) == GTK_WIDGET(data->wrapper)) {
			J__WebView__internalJsResult(env, this, data->callback, _JSTRING(json ? json : "null"));
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionDescribe(env);
				(*env)->ExceptionClear(env);
			}
		}
		if (this)
			(*env)->DeleteLocalRef(env, this);
		(*env)->DeleteGlobalRef(env, data->callback);
	}
	g_free(json);
	g_object_unref(data->wrapper);
	g_free(data);
}

/* A WebView that is destroyed or garbage collected gives up its page, but WebKit does not close it: WebKitGTK
 * 2.54 aborts the web process when it closes a page whose compositing thread stops before it has dropped its
 * buffer release timer (AcceleratedSurface::willDestroyCompositingRunLoop(), fixed in WebKit main), and with
 * it every page of the app goes blank. So the WebKitWebView stays alive, here, and its page is emptied: the
 * document, its style rules and scripts go, which is what made every page an app has shown cost time and
 * memory. Nothing calls back into the View any more, and a new WebView takes it over. */
static void park_web_view(WebKitWebView *webview, gpointer wrapper)
{
	if (g_object_get_data(G_OBJECT(webview), "atl-parked"))
		return;
	g_object_set_data(G_OBJECT(webview), "atl-parked", GINT_TO_POINTER(1));
	blank_load_cancel(webview);
	webkit_web_view_stop_loading(webview);
	WebKitUserContentManager *content_manager = webkit_web_view_get_user_content_manager(webview);
	g_signal_handlers_disconnect_by_data(content_manager, wrapper);
	webkit_user_content_manager_unregister_script_message_handler(content_manager, "atlbridge", NULL);
	webkit_user_content_manager_remove_all_scripts(content_manager);
	webkit_user_content_manager_remove_all_style_sheets(content_manager);
	g_signal_handlers_disconnect_by_func(webview, load_changed_cb, NULL);
	g_object_set_data(G_OBJECT(webview), "atl-waiting-finish", NULL);
	g_object_set_data(G_OBJECT(webview), "atl-app-load", NULL);
	g_object_set_data(G_OBJECT(webview), "atl-data-pending", NULL);
	g_object_set_data(G_OBJECT(webview), "atl-data", NULL);
	g_signal_handlers_disconnect_by_func(webview, web_view_uri_changed, NULL);
	g_signal_handlers_disconnect_by_func(webview, context_menu_cb, NULL);
	g_signal_handlers_disconnect_by_data(webview, wrapper);
	g_signal_handlers_disconnect_by_data(webkit_web_view_get_find_controller(webview), wrapper);
	webkit_find_controller_search_finish(webkit_web_view_get_find_controller(webview));
	history_set_floor(webview, NULL, FALSE);
	history_set_ceiling(webview, NULL);
	// own settings without the page cache, which would keep the old document
	WebKitSettings *settings = webkit_settings_new();
	webkit_settings_set_enable_page_cache(settings, FALSE);
	webkit_web_view_set_settings(webview, settings);
	g_object_unref(settings);
	webkit_web_view_load_uri(webview, "about:blank");
}

/* Parked WebKitWebViews, for the next WebViews of the app: a new WebKitWebView makes the web process create a
 * page, and that rebuilds the style of every page the process shows (WebPage::WebPage() sets the accent color,
 * see web_view_css_changed()), which got slower with each page the app keeps. */
static GQueue parked_web_views = G_QUEUE_INIT;

// the wrapper goes when the WebView is garbage collected, and has let go of the WebKitWebView by now
static void wrapper_finalized(gpointer webview, GObject *wrapper)
{
	park_web_view(webview, wrapper);
	g_queue_push_tail(&parked_web_views, webview);
}

static void drop_new_window(WebKitWebView *view)
{
	if (new_window_view != view)
		return;
	new_window_view = NULL;
	if (gtk_widget_get_parent(GTK_WIDGET(view)))
		return;
	park_web_view(view, NULL);
	g_queue_push_tail(&parked_web_views, view);
}

// a parked WebKitWebView that is done loading about:blank, or NULL
static WebKitWebView *take_parked_web_view(void)
{
	for (GList *l = parked_web_views.head; l; l = l->next) {
		WebKitWebView *webview = l->data;
		if (!webkit_web_view_is_loading(webview) && !gtk_widget_get_parent(GTK_WIDGET(webview))) {
			g_queue_delete_link(&parked_web_views, l);
			g_object_set_data(G_OBJECT(webview), "atl-parked", NULL);
			return webview;
		}
	}
	return NULL;
}

/* the theme's accent color, looked up like WebKitGTK does (PageClientImpl::accentColor()) */
static GdkRGBA web_view_accent_color(GtkWidget *webview)
{
	static const char *const names[] = {"accent_bg_color", "accent_color", "accentColor", "theme_selected_bg_color"};
	GdkRGBA color = {52 / 255.f, 132 / 255.f, 228 / 255.f, 1.f};
	G_GNUC_BEGIN_IGNORE_DEPRECATIONS
	GtkStyleContext *context = gtk_widget_get_style_context(webview);
	for (int i = 0; i < G_N_ELEMENTS(names); i++)
		if (gtk_style_context_lookup_color(context, names[i], &color))
			break;
	G_GNUC_END_IGNORE_DEPRECATIONS
	return color;
}

static void (*webkit_css_changed)(GtkWidget *widget, GtkCssStyleChange *change);

/* WebKitGTK hands the accent color to the web process whenever the CSS of a WebKitWebView changes, e.g. when the
 * view is added to or removed from a window, and the web process then rebuilds the style of every page it shows
 * (RenderThemeAdwaita::setAccentColor() does not check whether the color changed). With the WebViews an app keeps,
 * that made each new page cost more. Only pass real changes on. */
static void web_view_css_changed(GtkWidget *webview, GtkCssStyleChange *change)
{
	GdkRGBA color = web_view_accent_color(webview);
	GdkRGBA *sent = g_object_get_data(G_OBJECT(webview), "atl-accent-color");
	if (sent && gdk_rgba_equal(sent, &color)) {
		GTK_WIDGET_CLASS(g_type_class_peek(GTK_TYPE_WIDGET))->css_changed(webview, change);
		return;
	}
	g_object_set_data_full(G_OBJECT(webview), "atl-accent-color", gdk_rgba_copy(&color), (GDestroyNotify)gdk_rgba_free);
	webkit_css_changed(webview, change);
}

/* An Android WebView scales its content by the display density alone: a CSS px is a dp. ATL's dp is GTK's
 * logical pixel, which GTK already draws at the monitor scale. WebKitGTK additionally zooms every page by
 * the font resolution, gtk-xft-dpi / 96 (refreshInternalScaling() in WebKitWebViewBase.cpp, which leaves
 * out changes of up to 2 %), so a desktop text scaling such as 144 dpi with a 150 % monitor would scale
 * web content twice. Undo that zoom; this follows WebKit when gtk-xft-dpi changes, whichever handler runs
 * first. An unset gtk-xft-dpi is 96 dpi, see font_dpi_for_web_kit(). */
struct web_zoom {
	double page, text;	/* WebView.zoomBy() and WebSettings.setTextZoom() */
};

static void undo_font_dpi_zoom(GtkSettings *settings, GParamSpec *pspec, WebKitWebView *webview)
{
	int xft_dpi;
	g_object_get(settings, "gtk-xft-dpi", &xft_dpi, NULL);
	double page_scale = xft_dpi > 0 ? xft_dpi / (96 * 1024.0) : 1;
	/* WebKit has one zoom, of the page or of its text alone: a zoomed page takes the text's zoom along */
	struct web_zoom *zoom = g_object_get_data(G_OBJECT(webview), "atl-zoom");
	double level = zoom ? zoom->page * zoom->text : 1;
	webkit_settings_set_zoom_text_only(webkit_web_view_get_settings(webview), zoom && zoom->page == 1 && zoom->text != 1);
	webkit_web_view_set_zoom_level(webview, fabs(page_scale - 1) > 0.02 ? level / page_scale : level);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setZoom(JNIEnv *env, jobject this, jlong widget_ptr, jfloat page, jfloat text)
{
	GObject *webview = G_OBJECT(_PTR(widget_ptr));
	struct web_zoom *zoom = g_object_get_data(webview, "atl-zoom");
	if (!zoom)
		g_object_set_data_full(webview, "atl-zoom", zoom = g_new0(struct web_zoom, 1), g_free);
	zoom->page = page;
	zoom->text = text > 0 ? text : 1;
	undo_font_dpi_zoom(gtk_settings_get_default(), NULL, WEBKIT_WEB_VIEW(webview));
}

/* While gtk-xft-dpi is unset (-1), GTK draws text at 96 dpi (gtkcssinitialvalue.c), but WebKitGTK zooms pages by
 * the physical resolution of the primary monitor instead (WebCore::fontDPI(), ScreenManagerGtk.cpp), and only
 * WebViews created after it has looked at the screens: a monitor without a physical size (-1 mm, a headless
 * compositor's) gave a later WebView devicePixelRatio 311 and a 1x2 CSS px viewport. Give WebKit the 96 dpi GTK
 * uses, before the first WebKitWebView. */
static void font_dpi_for_web_kit(void)
{
	GtkSettings *settings = gtk_settings_get_default();
	int xft_dpi;
	g_object_get(settings, "gtk-xft-dpi", &xft_dpi, NULL);
	if (xft_dpi <= 0)
		g_object_set(settings, "gtk-xft-dpi", 96 * 1024, NULL);
}

/* ---- WebChromeClient requests (Chromium: AwWebContentsDelegate / AwContentsClientBridge) ---- */

/* WebKit's own handling (a GTK dialog, permission dialogs) does not exist on Android: the WebChromeClient decides,
 * and without one the request is turned down, as by WebViewContentsClientAdapter */

// <input type=file>: WebChromeClient.onShowFileChooser() (AwWebContentsDelegate.runFileChooser())
static gboolean run_file_chooser_cb(WebKitWebView *web_view, WebKitFileChooserRequest *request, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this) {
		webkit_file_chooser_request_cancel(request);
		return TRUE;
	}
	const gchar *const *mime_types = webkit_file_chooser_request_get_mime_types(request);
	guint count = mime_types ? g_strv_length((gchar **)mime_types) : 0;
	jobjectArray types = (*env)->NewObjectArray(env, count, (*env)->FindClass(env, "java/lang/String"), NULL);
	for (guint i = 0; i < count; i++)
		(*env)->SetObjectArrayElement(env, types, i, _JSTRING(mime_types[i]));
	J__WebView__internalShowFileChooser(env, this, _INTPTR(g_object_ref(request)), !!webkit_file_chooser_request_get_select_multiple(request), types);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	return TRUE;
}

struct file_chooser_result {
	WebKitFileChooserRequest *request;
	char **files; // NULL: cancelled
};

static gboolean file_chooser_finish_cb(gpointer user_data)
{
	struct file_chooser_result *result = user_data;
	if (result->files && result->files[0])
		webkit_file_chooser_request_select_files(result->request, (const gchar *const *)result->files);
	else
		webkit_file_chooser_request_cancel(result->request);
	g_object_unref(result->request);
	g_strfreev(result->files);
	g_free(result);
	return G_SOURCE_REMOVE;
}

/* the ValueCallback of onShowFileChooser(): local paths of the chosen files, or null; on any thread */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1finishFileChooser(JNIEnv *env, jclass class, jlong request, jobjectArray paths)
{
	struct file_chooser_result *result = g_new0(struct file_chooser_result, 1);
	result->request = _PTR(request);
	if (paths) {
		jsize count = (*env)->GetArrayLength(env, paths);
		result->files = g_new0(char *, count + 1);
		for (jsize i = 0; i < count; i++) {
			jstring path = (*env)->GetObjectArrayElement(env, paths, i);
			const char *chars = (*env)->GetStringUTFChars(env, path, NULL);
			result->files[i] = g_strdup(chars);
			(*env)->ReleaseStringUTFChars(env, path, chars);
			(*env)->DeleteLocalRef(env, path);
		}
	}
	g_main_context_invoke(NULL, file_chooser_finish_cb, result);
}

/* alert(), confirm(), prompt() and leaving a page: WebChromeClient.onJsAlert() and the like. The script waits until
 * the dialog is closed; the types are those of android.webkit.JsDialogHelper */
static gboolean script_dialog_cb(WebKitWebView *web_view, WebKitScriptDialog *dialog, WrapperWidget *wrapper)
{
	int type;
	switch (webkit_script_dialog_get_dialog_type(dialog)) {
		case WEBKIT_SCRIPT_DIALOG_ALERT:
			type = 1;
			break;
		case WEBKIT_SCRIPT_DIALOG_CONFIRM:
			type = 2;
			break;
		case WEBKIT_SCRIPT_DIALOG_PROMPT:
			type = 3;
			break;
		case WEBKIT_SCRIPT_DIALOG_BEFORE_UNLOAD_CONFIRM:
			type = 4;
			break;
		default:
			return FALSE;
	}
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return FALSE;
	const char *uri = webkit_web_view_get_uri(web_view);
	const char *text = type == 3 ? webkit_script_dialog_prompt_get_default_text(dialog) : NULL;
	jstring uri_string = _JSTRING(uri ? uri : "");
	jstring message = _JSTRING(webkit_script_dialog_get_message(dialog) ?: "");
	jstring default_text = text ? _JSTRING(text) : NULL;
	J__WebView__internalScriptDialog(env, this, _INTPTR(webkit_script_dialog_ref(dialog)), type, uri_string, message, default_text);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, uri_string);
	(*env)->DeleteLocalRef(env, message);
	if (default_text)
		(*env)->DeleteLocalRef(env, default_text);
	(*env)->DeleteLocalRef(env, this);
	return TRUE;
}

struct script_dialog_result {
	WebKitScriptDialog *dialog;
	gboolean confirmed;
	char *text;
};

static gboolean script_dialog_finish_cb(gpointer user_data)
{
	struct script_dialog_result *result = user_data;
	WebKitScriptDialogType type = webkit_script_dialog_get_dialog_type(result->dialog);
	if (type == WEBKIT_SCRIPT_DIALOG_CONFIRM || type == WEBKIT_SCRIPT_DIALOG_BEFORE_UNLOAD_CONFIRM)
		webkit_script_dialog_confirm_set_confirmed(result->dialog, result->confirmed);
	else if (type == WEBKIT_SCRIPT_DIALOG_PROMPT && result->confirmed)
		webkit_script_dialog_prompt_set_text(result->dialog, result->text ? result->text : "");
	webkit_script_dialog_close(result->dialog);
	webkit_script_dialog_unref(result->dialog);
	g_free(result->text);
	g_free(result);
	return G_SOURCE_REMOVE;
}

/* the answer to a script dialog, on any thread */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1finishScriptDialog(JNIEnv *env, jclass class, jlong dialog, jboolean confirmed, jstring text)
{
	struct script_dialog_result *result = g_new0(struct script_dialog_result, 1);
	result->dialog = _PTR(dialog);
	result->confirmed = confirmed;
	if (text) {
		const char *chars = (*env)->GetStringUTFChars(env, text, NULL);
		result->text = g_strdup(chars);
		(*env)->ReleaseStringUTFChars(env, text, chars);
	}
	/* never inside the signal: WebKit still uses the dialog after its handler */
	g_idle_add_full(G_PRIORITY_DEFAULT, script_dialog_finish_cb, result, NULL);
}

/* the origin of the page that asks, as Chromium reports it (GURL::GetOrigin().spec(): "scheme://host[:port]/");
 * WebKitGTK's permission requests do not name the frame, so this is the main frame's */
static char *page_origin(WebKitWebView *web_view)
{
	const char *uri = webkit_web_view_get_uri(web_view);
	g_autoptr(GUri) parsed = uri ? g_uri_parse(uri, G_URI_FLAGS_ENCODED, NULL) : NULL;
	if (!parsed || !g_uri_get_host(parsed))
		return g_strdup("");
	int port = g_uri_get_port(parsed);
	const char *scheme = g_uri_get_scheme(parsed);
	gboolean default_port = port < 0 || (port == 80 && !g_ascii_strcasecmp(scheme, "http")) || (port == 443 && !g_ascii_strcasecmp(scheme, "https"));
	return default_port ? g_strdup_printf("%s://%s/", scheme, g_uri_get_host(parsed)) : g_strdup_printf("%s://%s:%d/", scheme, g_uri_get_host(parsed), port);
}

/* geolocation: onGeolocationPermissionsShowPrompt(); camera/microphone: onPermissionRequest(); everything
 * else Android's WebView does not offer to pages (notifications, pointer lock, ...) is denied, as is device
 * information beyond what getUserMedia() grants (Chromium shows device labels only then) */
static gboolean permission_request_cb(WebKitWebView *web_view, WebKitPermissionRequest *request, WrapperWidget *wrapper)
{
	gboolean geolocation = WEBKIT_IS_GEOLOCATION_PERMISSION_REQUEST(request);
	gboolean media = WEBKIT_IS_USER_MEDIA_PERMISSION_REQUEST(request);
	JNIEnv *env = get_jni_env();
	jobject this = (geolocation || media) ? webview_jobject(env, wrapper) : NULL;
	if (!this) {
		webkit_permission_request_deny(request);
		return TRUE;
	}
	g_autofree char *origin = page_origin(web_view);
	if (geolocation) {
		J__WebView__internalGeolocationPrompt(env, this, _INTPTR(g_object_ref(request)), _JSTRING(origin));
	} else {
		WebKitUserMediaPermissionRequest *media_request = WEBKIT_USER_MEDIA_PERMISSION_REQUEST(request);
		J__WebView__internalPermissionRequest(env, this, _INTPTR(g_object_ref(request)), _JSTRING(origin),
		                                      !!webkit_user_media_permission_is_for_video_device(media_request),
		                                      !!webkit_user_media_permission_is_for_audio_device(media_request));
	}
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	return TRUE;
}

static gboolean permission_finish_cb(gpointer user_data)
{
	WebKitPermissionRequest *request = WEBKIT_PERMISSION_REQUEST(((gpointer *)user_data)[0]);
	if (GPOINTER_TO_INT(((gpointer *)user_data)[1]))
		webkit_permission_request_allow(request);
	else
		webkit_permission_request_deny(request);
	g_object_unref(request);
	g_free(user_data);
	return G_SOURCE_REMOVE;
}

/* the app's answer to a permission request (GeolocationPermissions.Callback, PermissionRequest); on any thread */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1finishPermission(JNIEnv *env, jclass class, jlong request, jboolean allow)
{
	gpointer *data = g_new(gpointer, 2);
	data[0] = _PTR(request);
	data[1] = GINT_TO_POINTER(allow);
	g_main_context_invoke(NULL, permission_finish_cb, data);
}

static gboolean release_request_cb(gpointer request)
{
	g_object_unref(request);
	return G_SOURCE_REMOVE;
}

/* a request the app never answered: WebKit turns it down when its last reference goes (permission requests) */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1releaseRequest(JNIEnv *env, jclass class, jlong request)
{
	g_main_context_invoke(NULL, release_request_cb, _PTR(request));
}

/* Chromium feeds the Geolocation API from Android's LocationManager (LocationProviderAndroid), WebKitGTK from
 * GeoClue; here WebKit's geolocation manager asks the app's LocationManager instead (WebView.GeolocationProvider) */
static jobject geolocation_provider; // global reference, set once

static gboolean geolocation_start_cb(WebKitGeolocationManager *manager, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	jclass class = (*env)->GetObjectClass(env, geolocation_provider);
	(*env)->CallVoidMethod(env, geolocation_provider, (*env)->GetMethodID(env, class, "start", "(JZ)V"), _INTPTR(manager),
	                       webkit_geolocation_manager_get_enable_high_accuracy(manager) ? JNI_TRUE : JNI_FALSE);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, class);
	return TRUE;
}

static void geolocation_stop_cb(WebKitGeolocationManager *manager, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	jclass class = (*env)->GetObjectClass(env, geolocation_provider);
	(*env)->CallVoidMethod(env, geolocation_provider, (*env)->GetMethodID(env, class, "stop", "()V"));
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, class);
}

/* WebKit belongs to the main thread; the provider is set up wherever the app first asks for the WebView provider
 * (CookieManager.getInstance() is used from other threads too) */
static gboolean connect_geolocation_on_main(gpointer user_data)
{
	WebKitGeolocationManager *manager = webkit_web_context_get_geolocation_manager(webkit_web_context_get_default());
	g_signal_connect(manager, "start", G_CALLBACK(geolocation_start_cb), NULL);
	g_signal_connect(manager, "stop", G_CALLBACK(geolocation_stop_cb), NULL);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setGeolocationProvider(JNIEnv *env, jclass class, jobject provider)
{
	if (geolocation_provider)
		return;
	geolocation_provider = (*env)->NewGlobalRef(env, provider);
	g_main_context_invoke(NULL, connect_geolocation_on_main, NULL);
}

// a fix from LocationManager (on the main thread, the provider listens on the main looper); NaN: not known
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1geolocationUpdate(JNIEnv *env, jclass class, jlong manager_ptr, jlong time_ms, jdouble latitude, jdouble longitude, jdouble accuracy, jdouble altitude, jdouble altitude_accuracy, jdouble heading, jdouble speed)
{
	WebKitGeolocationPosition *position = webkit_geolocation_position_new(latitude, longitude, accuracy);
	webkit_geolocation_position_set_timestamp(position, time_ms / 1000);
	if (!isnan(altitude))
		webkit_geolocation_position_set_altitude(position, altitude);
	if (!isnan(altitude_accuracy))
		webkit_geolocation_position_set_altitude_accuracy(position, altitude_accuracy);
	if (!isnan(heading))
		webkit_geolocation_position_set_heading(position, heading);
	if (!isnan(speed))
		webkit_geolocation_position_set_speed(position, speed);
	webkit_geolocation_manager_update_position(_PTR(manager_ptr), position);
	webkit_geolocation_position_free(position);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1geolocationFailed(JNIEnv *env, jclass class, jlong manager_ptr, jstring message)
{
	const char *text = (*env)->GetStringUTFChars(env, message, NULL);
	webkit_geolocation_manager_failed(_PTR(manager_ptr), text);
	(*env)->ReleaseStringUTFChars(env, message, text);
}

/* the WebView's data directory (Chromium: <data dir>/app_webview[_suffix]); its cookies are kept there, as Chromium
 * keeps them in Default/Cookies, so they last across restarts (WebKit's default session keeps them in memory) */
static gboolean set_cookie_storage_on_main(gpointer path)
{
	WebKitCookieManager *cookie_manager = webkit_network_session_get_cookie_manager(webkit_network_session_get_default());
	webkit_cookie_manager_set_persistent_storage(cookie_manager, path, WEBKIT_COOKIE_PERSISTENT_STORAGE_SQLITE);
	g_free(path);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setDataDirectory(JNIEnv *env, jclass class, jstring directory)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;
	const char *dir = (*env)->GetStringUTFChars(env, directory, NULL);
	g_autofree char *profile = g_build_filename(dir, "Default", NULL);
	(*env)->ReleaseStringUTFChars(env, directory, dir);
	g_mkdir_with_parents(profile, 0700);
	g_main_context_invoke(NULL, set_cookie_storage_on_main, g_build_filename(profile, "Cookies", NULL));
}

/* ---- androidx.webkit WebViewCompat.addWebMessageListener() / addDocumentStartJavaScript() ---- */

/* Chromium installs the listeners' JavaScript objects and runs the document-start scripts in each frame whose origin
 * the rules allow (js_java_interaction), the origin as the browser knows it. Here ATL's web process extension asks
 * for them over the shouldInterceptRequest() socket when a frame's window object is set up (before the page's own
 * scripts), with the origin it reads from that frame itself (WebView.internalFrameScripts()). A listener object's
 * postMessage() comes back as the user message "atl-wml"; the JavaScriptReplyProxy answers with "atl-wml-reply" to
 * the same frame and document. */
static gboolean user_message_received_cb(WebKitWebView *web_view, WebKitUserMessage *message, WrapperWidget *wrapper)
{
	if (g_strcmp0(webkit_user_message_get_name(message), "atl-wml"))
		return FALSE;
	GVariant *parameters = webkit_user_message_get_parameters(message);
	if (!parameters || !g_variant_is_of_type(parameters, G_VARIANT_TYPE("(sssbtt)")))
		return TRUE;
	const char *name, *data, *origin;
	gboolean main_frame;
	guint64 frame, document;
	g_variant_get(parameters, "(&s&s&sbtt)", &name, &data, &origin, &main_frame, &frame, &document);
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (!this)
		return TRUE;
	J__WebView__internalWebMessage(env, this, _JSTRING(name), _JSTRING(data), _JSTRING(origin), main_frame ? JNI_TRUE : JNI_FALSE, (jlong)frame, (jlong)document);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, this);
	return TRUE;
}

struct frame_reply {
	WebKitWebView *web_view;
	char *name, *data;
	guint64 frame, document;
};

static gboolean frame_reply_cb(gpointer user_data)
{
	struct frame_reply *reply = user_data;
	webkit_web_view_send_message_to_page(reply->web_view, webkit_user_message_new("atl-wml-reply", g_variant_new("(ttss)", reply->frame, reply->document, reply->name, reply->data)), NULL, NULL, NULL);
	g_object_unref(reply->web_view);
	g_free(reply->name);
	g_free(reply->data);
	g_free(reply);
	return G_SOURCE_REMOVE;
}

// JavaScriptReplyProxy.postMessage(): a "message" event at the listener's object in that frame; on any thread
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1postToFrame(JNIEnv *env, jobject this, jlong widget_ptr, jlong frame, jlong document, jstring name, jstring data)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return;
	struct frame_reply *reply = g_new(struct frame_reply, 1);
	reply->web_view = g_object_ref(WEBKIT_WEB_VIEW(webview));
	const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
	reply->name = g_strdup(chars);
	(*env)->ReleaseStringUTFChars(env, name, chars);
	chars = (*env)->GetStringUTFChars(env, data, NULL);
	reply->data = g_strdup(chars);
	(*env)->ReleaseStringUTFChars(env, data, chars);
	reply->frame = frame;
	reply->document = document;
	g_main_context_invoke(NULL, frame_reply_cb, reply);
}

// androidx WebViewCompat.setAudioMuted() (Chromium AwContents.setAudioMuted())
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setAudioMuted(JNIEnv *env, jobject this, jlong widget_ptr, jboolean muted)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (WEBKIT_IS_WEB_VIEW(webview))
		webkit_web_view_set_is_muted(WEBKIT_WEB_VIEW(webview), muted);
}

JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1isAudioMuted(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	return WEBKIT_IS_WEB_VIEW(webview) && webkit_web_view_get_is_muted(WEBKIT_WEB_VIEW(webview));
}

/* ---- fullscreen (Chromium: AwWebContentsDelegateAdapter.enterFullscreen()/exitFullscreen(), AwContents'
 * FullScreenState): the page leaves the WebView for a FullScreenView that the app shows with onShowCustomView().
 * WebKit's request to make the window fullscreen is declined (TRUE): on Android the app decides about the window. */
static gboolean enter_fullscreen_cb(WebKitWebView *web_view, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (this) {
		J__WebView__internalFullscreen(env, this, JNI_TRUE);
		if ((*env)->ExceptionCheck(env)) {
			(*env)->ExceptionDescribe(env);
			(*env)->ExceptionClear(env);
		}
		(*env)->DeleteLocalRef(env, this);
	}
	return TRUE;
}

static gboolean leave_fullscreen_cb(WebKitWebView *web_view, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	jobject this = webview_jobject(env, wrapper);
	if (this) {
		J__WebView__internalFullscreen(env, this, JNI_FALSE);
		if ((*env)->ExceptionCheck(env)) {
			(*env)->ExceptionDescribe(env);
			(*env)->ExceptionClear(env);
		}
		(*env)->DeleteLocalRef(env, this);
	}
	return TRUE;
}

/* the WebKitWebView moves from the WebView's wrapper into the full screen view's (whose placeholder goes); the
 * WebView keeps a placeholder, which is returned */
JNIEXPORT jlong JNICALL Java_android_webkit_WebView_native_1enterFullscreen(JNIEnv *env, jobject this, jlong widget_ptr, jlong fullscreen_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	GtkWidget *fullscreen_placeholder = _PTR(fullscreen_ptr);
	GtkWidget *wrapper = gtk_widget_get_parent(webview);
	GtkWidget *fullscreen_wrapper = gtk_widget_get_parent(fullscreen_placeholder);
	GtkWidget *placeholder = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
	g_object_ref(webview);
	gtk_widget_unparent(webview);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), placeholder);
	gtk_widget_unparent(fullscreen_placeholder);
	wrapper_widget_set_child(WRAPPER_WIDGET(fullscreen_wrapper), webview);
	g_object_unref(webview);
	g_object_set_data(G_OBJECT(webview), "atl-fullscreen-from", wrapper);
	return _INTPTR(placeholder);
}

/* back into the WebView's wrapper; the full screen view gets a placeholder, which is returned */
JNIEXPORT jlong JNICALL Java_android_webkit_WebView_native_1exitFullscreen(JNIEnv *env, jobject this, jlong widget_ptr, jlong placeholder_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	GtkWidget *placeholder = _PTR(placeholder_ptr);
	GtkWidget *wrapper = gtk_widget_get_parent(placeholder);
	GtkWidget *fullscreen_wrapper = gtk_widget_get_parent(webview);
	GtkWidget *fullscreen_placeholder = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
	g_object_set_data(G_OBJECT(webview), "atl-fullscreen-from", NULL);
	g_object_ref(webview);
	gtk_widget_unparent(webview);
	wrapper_widget_set_child(WRAPPER_WIDGET(fullscreen_wrapper), fullscreen_placeholder);
	gtk_widget_unparent(placeholder);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), webview);
	g_object_unref(webview);
	return _INTPTR(fullscreen_placeholder);
}

/* the View of AtlFullScreenView: a wrapper with a placeholder until it holds the page */
JNIEXPORT jlong JNICALL Java_android_webkit_AtlFullScreenView_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	GtkWidget *placeholder = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), placeholder);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);
	return _INTPTR(placeholder);
}

/* see select_script in the constructor */
static void add_select_style(WebKitUserContentManager *content_manager)
{
	WebKitUserStyleSheet *select_style = webkit_user_style_sheet_new(
	    ":where(select[data-atl-select]){box-sizing:border-box;font:13.333px sans-serif;color:FieldText;background-color:Field;"
	    "border:1px solid light-dark(#767676,#858585);border-radius:0;padding:1px 20px 1px 4px}"
	    ":where(select[data-atl-select=rtl]){padding:1px 4px 1px 20px}"
	    ":where(select[data-atl-select]:disabled){opacity:.7;color:light-dark(#6d6d6d,#aaa)}"
	    "select[data-atl-select]{appearance:none!important;line-height:normal!important;background-image:linear-gradient(45deg,transparent 50%,currentColor 50%),"
	    "linear-gradient(-45deg,transparent 50%,currentColor 50%)!important;background-size:4px 4px!important;"
	    "background-repeat:no-repeat!important;background-origin:border-box!important;"
	    "background-position:right 9px center,right 5px center!important}"
	    "select[data-atl-select=rtl]{background-position:left 5px center,left 9px center!important}",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_STYLE_LEVEL_USER, NULL, NULL);
	webkit_user_content_manager_add_style_sheet(content_manager, select_style);
	webkit_user_style_sheet_unref(select_style);
}

JNIEXPORT jlong JNICALL Java_android_webkit_WebView_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	/*
	 * many apps use webview just for fingerprinting or displaying ads, which seems like
	 * a waste of resources even if we deal with fingerprinting and ads in some other way
	 * in the future.
	 */
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return Java_android_view_View_native_1constructor(env, this, context, attrs);

	if (!webkit_css_changed) {
		font_dpi_for_web_kit();
		GtkWidgetClass *web_view_class = g_type_class_ref(WEBKIT_TYPE_WEB_VIEW);
		webkit_css_changed = web_view_class->css_changed;
		web_view_class->css_changed = web_view_css_changed;
	}

	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	/* Like Android, which renders the WebViews of an app in one renderer process, the WebViews share
	 * one web process (as related views); WebKitGTK would start one per view (~150 MB each), and those
	 * of an activity that the app leaks would stay. Each view keeps its own user content manager: the
	 * atlbridge handler below belongs to the view. */
	static GWeakRef related_view;
	/* WebKit animates each mouse wheel step with an ease-out curve that starts over at every further
	 * step, so a spinning wheel scrolls in lurches; the page animates the steps like Chromium instead
	 * (wheel_script below), and WebKit's animation stays off. The setting has to be
	 * there when the view is created: the page may set up its threaded scrolling tree right away, and
	 * that keeps the value it saw (WebKitGTK 2.54 ThreadedScrollingTree::m_scrollAnimatorEnabled). */
	static gboolean intercept_set_up = FALSE;
	if (!intercept_set_up) {
		intercept_setup(webkit_web_context_get_default());
		intercept_set_up = TRUE;
	}
	WebKitSettings *settings = webkit_settings_new();
	webkit_settings_set_enable_smooth_scrolling(settings, FALSE);
	/* AOSP WebSettings.getDefaultTextEncodingName(): pages that name no encoding are UTF-8 (WebKit: ISO-8859-1) */
	webkit_settings_set_default_charset(settings, "utf-8");
	// Android's fonts; atl_webext.c brings Roboto to the web process
	webkit_settings_set_default_font_family(settings, "Roboto");
	webkit_settings_set_sans_serif_font_family(settings, "Roboto");
	// getUserMedia() is there in Android's WebView (the page asks, onPermissionRequest() decides)
	webkit_settings_set_enable_media_stream(settings, TRUE);
	enable_chromium_features(settings);
	GtkWidget *webview = new_window_view && !gtk_widget_get_parent(GTK_WIDGET(new_window_view)) ? GTK_WIDGET(new_window_view) : NULL;
	if (webview) {
		// the window a page is opening right now, see create_cb()
		webkit_web_view_set_settings(WEBKIT_WEB_VIEW(webview), settings);
	} else if ((webview = GTK_WIDGET(take_parked_web_view()))) {
		// what a new WebKitWebView has: default settings and background
		webkit_web_view_set_settings(WEBKIT_WEB_VIEW(webview), settings);
		webkit_web_view_set_background_color(WEBKIT_WEB_VIEW(webview), &(GdkRGBA){1.f, 1.f, 1.f, 1.f});
		// what a new WebKitWebView has: no history, the about:blank of parking is not part of it
		history_set_floor(WEBKIT_WEB_VIEW(webview), webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview))), TRUE);
	} else {
		WebKitWebView *related = g_weak_ref_get(&related_view);
		webview = GTK_WIDGET(new_web_view(related, settings));
		view_watch_web_view_touches(WEBKIT_TYPE_WEB_VIEW);
		if (related)
			g_object_unref(related);
		g_weak_ref_set(&related_view, webview);
	}
	g_object_unref(settings);
	/* a WebView that follows its page (wrap_content in a scrolling list) is laid out with height 0 until the page
	 * reports its size, and WebKitGTK (2.54) did not draw a page whose view was first allocated a height of 0, also not
	 * after it grew; the wrapper allocates the view at least its minimum, the View keeps the size from the layout */
	gtk_widget_set_size_request(webview, 1, 1);
	g_object_weak_ref(G_OBJECT(wrapper), wrapper_finalized, webview);
	undo_font_dpi_zoom(gtk_settings_get_default(), NULL, WEBKIT_WEB_VIEW(webview));
	g_signal_connect_object(gtk_settings_get_default(), "notify::gtk-xft-dpi", G_CALLBACK(undo_font_dpi_zoom), webview, 0);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), webview);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);
	intercept_set_page(env, WEBKIT_WEB_VIEW(webview), this);
	wrapper_widget_register_invalidation_listener(WRAPPER_WIDGET(wrapper));
	// all WebViews share the default web context, and registering a scheme twice is an error
	static gboolean asset_scheme_registered = FALSE;
	if (!asset_scheme_registered) {
		webkit_web_context_register_uri_scheme(webkit_web_view_get_context(WEBKIT_WEB_VIEW(webview)), "android-asset", asset_uri_scheme_request_cb, NULL, NULL);
		webkit_security_manager_register_uri_scheme_as_local(webkit_web_context_get_security_manager(webkit_web_view_get_context(WEBKIT_WEB_VIEW(webview))), "android-asset");
		WebKitWebContext *web_context = webkit_web_view_get_context(WEBKIT_WEB_VIEW(webview));
		webkit_security_manager_register_uri_scheme_as_cors_enabled(webkit_web_context_get_security_manager(web_context), "android-asset");
		webkit_web_context_register_uri_scheme(web_context, JAVA_BRIDGE_SCHEME, java_bridge_request_cb, NULL, NULL);
		webkit_security_manager_register_uri_scheme_as_cors_enabled(webkit_web_context_get_security_manager(web_context), JAVA_BRIDGE_SCHEME);
		webkit_security_manager_register_uri_scheme_as_secure(webkit_web_context_get_security_manager(web_context), JAVA_BRIDGE_SCHEME);
		/* Chromium takes ws: to this computer for secure, WebKit does not, so that a page with an https: URL cannot
		 * reach the app's own server (Dioxus sends its pages that way). WebKit only knows whole schemes; the script
		 * below refuses the others as Chromium does. */
		webkit_security_manager_register_uri_scheme_as_secure(webkit_web_context_get_security_manager(web_context), "ws");
		asset_scheme_registered = TRUE;
	}
	WebKitUserContentManager *content_manager = webkit_web_view_get_user_content_manager(WEBKIT_WEB_VIEW(webview));
	webkit_user_content_manager_register_script_message_handler(content_manager, "atlbridge", NULL);
	g_signal_connect(content_manager, "script-message-received::atlbridge", G_CALLBACK(script_message_cb), wrapper);
	/* forward console messages to WebChromeClient.onConsoleMessage(), as Chromium does also for uncaught errors */
	WebKitUserScript *console_script = webkit_user_script_new(
	    "(function(){['log','info','warn','error','debug'].forEach(function(level){var orig=console[level];"
	    "console[level]=function(){var msg=Array.prototype.map.call(arguments,String).join(' ');"
	    "try{window.webkit.messageHandlers.atlbridge.postMessage('\001console\001'+level+'\001'+msg);}catch(e){}"
	    "if(orig)orig.apply(console,arguments);};});"
	    "function uncaught(msg){try{window.webkit.messageHandlers.atlbridge.postMessage('\001console\001error\001Uncaught '+msg);}catch(e){}}"
	    "addEventListener('error',function(e){if(e instanceof ErrorEvent)uncaught(e.message+' ('+e.filename+':'+e.lineno+':'+e.colno+')');});"
	    "addEventListener('unhandledrejection',function(e){uncaught('(in promise) '+e.reason);});})();",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, console_script);
	webkit_user_script_unref(console_script);
	/* what Chromium's WebView has and WebKitGTK lacks, also with enable_chromium_features(); the pages of an app are
	 * written for that one WebView and do not check first */
	WebKitUserScript *chromium_script = webkit_user_script_new(
	    "(function(){"
	    "function add(object,name,value){if(object&&!(name in object))Object.defineProperty(object,name,{value:value,configurable:true,writable:true});}"
	    "function target(values){var t=new EventTarget();for(var k in values)t[k]=values[k];return t;}"
	    "if(window.ScreenOrientation){"
	    /* Chromium's answer where the screen cannot be locked */
	    "add(ScreenOrientation.prototype,'lock',function(){return Promise.reject(new DOMException("
	    "'screen.orientation.lock() is not available on this device.','NotSupportedError'));});"
	    "add(ScreenOrientation.prototype,'unlock',function(){});}"
	    "add(navigator,'vibrate',function(){return true;});"
	    "add(navigator,'deviceMemory',8);"
	    "add(navigator,'connection',target({type:'wifi',effectiveType:'4g',downlink:10,downlinkMax:Infinity,rtt:50,saveData:false,"
	    "onchange:null,ontypechange:null}));"
	    "add(navigator,'getBattery',function(){return Promise.resolve(target({charging:true,chargingTime:0,"
	    "dischargingTime:Infinity,level:1}));});"
	    "add(window,'webkitAudioContext',window.AudioContext);"
	    "if(location.protocol==='https:')window.WebSocket=new Proxy(WebSocket,{construct:function(target,args,newTarget){"
	    "var url;try{url=new URL(args[0],location.href);}catch(e){}"
	    "if(url&&(url.protocol==='ws:'||url.protocol==='http:')&&!/^(127\\.[0-9.]+|\\[::1\\]|(.+\\.)?localhost)$/.test(url.hostname))"
	    "throw new DOMException(\"Failed to construct 'WebSocket': An insecure WebSocket connection may not be initiated from "
	    "a page loaded over HTTPS.\",'SecurityError');"
	    "return Reflect.construct(target,args,newTarget);}});"
	    "})();",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, chromium_script);
	webkit_user_script_unref(chromium_script);
	/* Chromium paints only the arrow of a drop-down field that a page gives a background or border of its own;
	 * WebKitGTK paints its whole white button over the page's background, so light text on a dark field was gone
	 * (LiveTempo). Here fields that the page leaves their system look (appearance) get Chromium's look from a style
	 * sheet with the lowest priority and an arrow in the color of the text. Looked at again when style sheets come. */
	WebKitUserScript *select_script = webkit_user_script_new_for_world(
	    "(function(){var A='data-atl-select',seen=new WeakSet(),all=document.getElementsByTagName('select');"
	    "function look(again){for(var i=0;i<all.length;i++){var s=all[i];if(seen.has(s)&&!again)continue;seen.add(s);"
	    "s.removeAttribute(A);if(s.multiple||s.size>1)continue;var c=getComputedStyle(s);"
	    "if(c.appearance!=='none'&&c.appearance!=='base-select')s.setAttribute(A,c.direction);}}"
	    "function again(){if(all.length)look(true);}"
	    "new MutationObserver(function(){if(all.length)look(false);}).observe(document,{childList:true,subtree:true});"
	    "addEventListener('DOMContentLoaded',again);addEventListener('load',function(e){"
	    "if(e.target===document||e.target.localName==='link'||e.target.localName==='style')again();},true);})();",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, "atl-select", NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, select_script);
	webkit_user_script_unref(select_script);
	add_select_style(content_manager);
	/* With WebKitGTK's document.startViewTransition(), React Router pages (Karasu) lose every second navigation: the
	 * transition finishes and the page stays the old one. Pages have to work without view transitions, which are
	 * only there for the looks. WebKitGTK has a setting for those between documents only. */
	WebKitUserScript *view_transition_script = webkit_user_script_new("delete Document.prototype.startViewTransition;",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, view_transition_script);
	webkit_user_script_unref(view_transition_script);
	/* see native_firePointerCancel(): fire the pointercancel that Android's WebView fires on ACTION_CANCEL. Mouse input
	 * keeps its pointerType "mouse", as on Android with a mouse: the MotionEvents are mouse events too. */
	WebKitUserScript *pointer_script = webkit_user_script_new(
	    "(function(){var down=null;addEventListener('pointerdown',function(e){down=e;},true);"
	    "addEventListener('pointerup',function(){down=null;},true);addEventListener('pointercancel',function(){down=null;},true);"
	    "Object.defineProperty(window,'__atl_pointercancel',{configurable:true,value:function(){var e=down;down=null;if(e)"
	    "e.target.dispatchEvent(new PointerEvent('pointercancel',{bubbles:true,pointerId:e.pointerId,pointerType:e.pointerType,"
	    "isPrimary:e.isPrimary,clientX:e.clientX,clientY:e.clientY,screenX:e.screenX,screenY:e.screenY}));}});})();",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, pointer_script);
	webkit_user_script_unref(pointer_script);
	/* Chromium's WebView mirrors the page's scroll offset in View.getScrollX/Y() (AwScrollOffsetManager), apps
	 * follow it with onScrollChanged() and read getContentHeight(). Report the offset and the size of the page
	 * when it scrolls or changes its size; WebView.internalScrollChanged() takes them. */
	WebKitUserScript *scroll_script = webkit_user_script_new(
	    "(function(){var last='';function report(){var e=document.scrollingElement||document.documentElement;if(!e)return;"
	    "var m='\001scroll\001'+scrollX+'\001'+scrollY+'\001'+e.scrollWidth+'\001'+e.scrollHeight;"
	    "if(m===last)return;last=m;try{window.webkit.messageHandlers.atlbridge.postMessage(m);}catch(x){}}"
	    "addEventListener('scroll',report,{passive:true});addEventListener('resize',report);"
	    "addEventListener('DOMContentLoaded',function(){report();new ResizeObserver(report).observe(document.documentElement);});})();",
	    WEBKIT_USER_CONTENT_INJECT_TOP_FRAME, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, scroll_script);
	webkit_user_script_unref(scroll_script);
	/* Android's WebView animates a mouse wheel step (Chromium: enable_scroll_animator is on where
	 * gfx::Animation::ScrollAnimationsEnabledBySystem(), always on Android), and a further step changes the
	 * target of the running animation and keeps its speed. WebKit's own animation starts over at every step
	 * and scrolls in lurches (see above), so the page scrolls with Chromium's curve instead:
	 * cc/animation/scroll_offset_animation_curve.cc, kEaseInOut with DurationBehavior::kInverseDelta
	 * (EaseInOutSegmentDuration()), UpdateTarget() with EaseInOutWithInitialSlope() and
	 * VelocityBasedDurationBound(). A step the page cancels, or none of its boxes can take, stays WebKit's. */
	WebKitUserScript *wheel_script = webkit_user_script_new(
	    "(function(){var E=0.01,act=new Map();"
	    "function bez(x1,y1,x2,y2){var cx=3*x1,bx=3*(x2-x1)-cx,ax=1-cx-bx,cy=3*y1,by=3*(y2-y1)-cy,ay=1-cy-by;"
	    "function sx(t){return((ax*t+bx)*t+cx)*t;}function dx(t){return(3*ax*t+2*bx)*t+cx;}"
	    "function sy(t){return((ay*t+by)*t+cy)*t;}function dy(t){return(3*ay*t+2*by)*t+cy;}"
	    "function solve(x){var t=x,i,e,d,lo=0,hi=1;for(i=0;i<8;i++){e=sx(t)-x;if(Math.abs(e)<1e-7)return t;d=dx(t);"
	    "if(Math.abs(d)<1e-6)break;t-=e/d;}t=x;for(i=0;i<60;i++){e=sx(t);if(Math.abs(e-x)<1e-7)break;if(x>e)lo=t;else hi=t;t=(lo+hi)/2;}return t;}"
	    "return{y:function(x){return sy(solve(x));},v:function(x){var t=solve(x),d=dx(t);return d?dy(t)/d:0;}};}"
	    "function md(x,y){return Math.abs(x)>Math.abs(y)?x:y;}"
	    /* EaseInOutSegmentDuration(), kInverseDelta: (14 - |delta|/60) frames of 1/60 s, between 6 and 12 */
	    "function segdur(x,y){return Math.min(12,Math.max(6,14-Math.abs(md(x,y))/60))/60;}"
	    "function at(a,now){var x=(now-a.t0)/1000/a.d;if(x>=1)return[a.tx,a.ty,1];var p=a.f.y(x);"
	    "return[a.ix+(a.tx-a.ix)*p,a.iy+(a.ty-a.iy)*p,0];}"
	    "function vel(a,now){var x=Math.min(1,(now-a.t0)/1000/a.d);return a.f.v(x)*md(a.tx-a.ix,a.ty-a.iy)/a.d;}"
	    "function retarget(a,now,tx,ty){if(Math.abs(md(a.tx-tx,a.ty-ty))<E)return;var c=at(a,now),nx=tx-c[0],ny=ty-c[1],m=md(nx,ny);"
	    "a.tx=tx;a.ty=ty;if(Math.abs(m)<E){a.d=0;return;}var v=vel(a,now),d=segdur(nx,ny);"
	    "if(Math.abs(v)>=E){var b=m/v*2.5;if(b>=0)d=Math.min(d,b);}if(d<E){a.d=0;return;}"
	    "var s=Math.max(-1000,Math.min(1000,v*d/m));a.f=bez(0.42,0.42*s,0.58,1);a.ix=c[0];a.iy=c[1];a.t0=now;a.d=d;}"
	    "function root(){return document.scrollingElement||document.documentElement;}"
	    "function room(el,x,y){var a=act.get(el),l=a?a.tx:el.scrollLeft,t=a?a.ty:el.scrollTop;"
	    "return(y>0&&t<el.scrollHeight-el.clientHeight-0.5)||(y<0&&t>0.5)||(x>0&&l<el.scrollWidth-el.clientWidth-0.5)||(x<0&&l>0.5);}"
	    "function box(n,x,y){for(var el=n&&n.nodeType===1?n:n&&n.parentElement;el&&el!==root();el=el.parentElement||(el.getRootNode().host||null)){"
	    "var s=getComputedStyle(el);if(/(auto|scroll|overlay)/.test(s.overflowX+s.overflowY)&&room(el,x,y))return el;}"
	    "var r=root();return r&&room(r,x,y)?r:null;}"
	    "function step(now){act.forEach(function(a,el){var p=a.d?at(a,now):[a.tx,a.ty,1];"
	    "el.scrollTo({left:p[0],top:p[1],behavior:'instant'});if(p[2])act.delete(el);});if(act.size)requestAnimationFrame(step);}"
	    "addEventListener('wheel',function(e){if(e.defaultPrevented||!e.cancelable||e.ctrlKey||e.deltaMode!==0||(!e.deltaX&&!e.deltaY))return;"
	    "var el=box(e.target,e.deltaX,e.deltaY);if(!el)return;e.preventDefault();var now=performance.now(),a=act.get(el);"
	    "function cl(v,m){return Math.max(0,Math.min(m,v));}var mx=el.scrollWidth-el.clientWidth,my=el.scrollHeight-el.clientHeight;"
	    "if(a){retarget(a,now,cl(a.tx+e.deltaX,mx),cl(a.ty+e.deltaY,my));return;}"
	    "a={ix:el.scrollLeft,iy:el.scrollTop,t0:now,f:bez(0.42,0,0.58,1)};a.tx=cl(a.ix+e.deltaX,mx);a.ty=cl(a.iy+e.deltaY,my);"
	    "a.d=segdur(a.tx-a.ix,a.ty-a.iy);act.set(el,a);if(act.size===1)requestAnimationFrame(step);},{passive:false});})();",
	    WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	webkit_user_content_manager_add_script(content_manager, wheel_script);
	webkit_user_script_unref(wheel_script);
	g_signal_connect(G_OBJECT(webview), "load-changed", G_CALLBACK(load_changed_cb), NULL);
	g_signal_connect(G_OBJECT(webview), "notify::uri", G_CALLBACK(web_view_uri_changed), NULL);
	g_signal_connect(webview, "notify::title", G_CALLBACK(title_changed_cb), wrapper);
	webkit_website_data_manager_set_favicons_enabled(webkit_network_session_get_website_data_manager(webkit_web_view_get_network_session(WEBKIT_WEB_VIEW(webview))), TRUE);
	g_signal_connect(webview, "notify::favicon", G_CALLBACK(favicon_changed_cb), wrapper);
	g_signal_connect(webview, "notify::estimated-load-progress", G_CALLBACK(load_progress_cb), wrapper);
	g_signal_connect(webview, "create", G_CALLBACK(create_cb), wrapper);
	g_signal_connect(webview, "close", G_CALLBACK(close_cb), wrapper);
	g_signal_connect(webview, "load-failed", G_CALLBACK(load_failed_cb), wrapper);
	g_signal_connect(webview, "load-failed-with-tls-errors", G_CALLBACK(tls_failed_cb), wrapper);
	g_signal_connect(webview, "authenticate", G_CALLBACK(authenticate_cb), wrapper);
	g_signal_connect(webview, "web-process-terminated", G_CALLBACK(web_process_terminated_cb), wrapper);
	g_signal_connect(webview, "decide-policy", G_CALLBACK(decide_policy), wrapper);
	g_signal_connect(webview, "context-menu", G_CALLBACK(context_menu_cb), NULL);
	g_signal_connect(webview, "mouse-target-changed", G_CALLBACK(mouse_target_changed_cb), wrapper);
	g_signal_connect(webview, "run-file-chooser", G_CALLBACK(run_file_chooser_cb), wrapper);
	g_signal_connect(webview, "script-dialog", G_CALLBACK(script_dialog_cb), wrapper);
	g_signal_connect(webview, "permission-request", G_CALLBACK(permission_request_cb), wrapper);
	g_signal_connect(webview, "user-message-received", G_CALLBACK(user_message_received_cb), wrapper);
	g_signal_connect(webview, "enter-fullscreen", G_CALLBACK(enter_fullscreen_cb), wrapper);
	g_signal_connect(webview, "leave-fullscreen", G_CALLBACK(leave_fullscreen_cb), wrapper);
	WebKitFindController *find_controller = webkit_web_view_get_find_controller(WEBKIT_WEB_VIEW(webview));
	g_signal_connect(find_controller, "found-text", G_CALLBACK(found_text_cb), wrapper);
	g_signal_connect(find_controller, "failed-to-find-text", G_CALLBACK(failed_to_find_text_cb), wrapper);
	return _INTPTR(webview);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1loadUrl(JNIEnv *env, jobject this, jlong widget_ptr, jstring url)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	const char *uri = _CSTRING(url);
	WebKitURIRequest *request = webkit_uri_request_new(uri);
	(*env)->ReleaseStringUTFChars(env, url, uri);
	load_request(env, this, webview, request);
	g_object_unref(request);
}

/* WebView.postUrl(): the form page (from Java) is loaded with the URL as its own; a script in a world of its own
 * (so it also runs with the page's scripts turned off, enable-javascript-markup) submits the form while the page
 * loads, WebKit's navigation then replaces the form page's history entry */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1postUrl(JNIEnv *env, jobject this, jlong widget_ptr, jstring url, jbyteArray form, jstring form_id)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	post_set_stage(webview, POST_NONE);
	const char *id = _CSTRING(form_id);
	g_autofree char *source = g_strdup_printf("var form = document.getElementById('%s'); if (form) form.submit();", id);
	(*env)->ReleaseStringUTFChars(env, form_id, id);
	WebKitUserScript *script = webkit_user_script_new_for_world(source, WEBKIT_USER_CONTENT_INJECT_TOP_FRAME, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_END, "atl-post", NULL, NULL);
	webkit_user_content_manager_add_script(webkit_web_view_get_user_content_manager(webview), script);
	g_object_set_data_full(G_OBJECT(webview), "atl-post-script", script, (GDestroyNotify)webkit_user_script_unref);
	post_set_stage(webview, POST_REQUESTED);
	jsize length = (*env)->GetArrayLength(env, form);
	jbyte *bytes = (*env)->GetByteArrayElements(env, form, NULL);
	g_autoptr(GBytes) data = g_bytes_new(bytes, length);
	(*env)->ReleaseByteArrayElements(env, form, bytes, JNI_ABORT);
	const char *uri = _CSTRING(url);
	app_load_begin(webview);
	webkit_web_view_load_bytes(webview, data, "text/html", "UTF-8", uri);
	(*env)->ReleaseStringUTFChars(env, url, uri);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1reload(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;
	WebKitWebView *webview = _PTR(widget_ptr);
	app_load_begin(webview);
	// Chromium reloads the entry, for a data load its data: the same load again (see struct data_load)
	struct data_load *load = data_load_shown(webview);
	if (load)
		data_load_start(webview, data_load_copy(load));
	else
		webkit_web_view_reload(webview);
}

/* WebView.loadUrl(String, Map): the additional headers go with the request of the page */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1loadUrlWithHeaders(JNIEnv *env, jobject this, jlong widget_ptr, jstring url, jobjectArray headers)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // WebViews are disabled, this is a plain View
		return;
	const char *uri = (*env)->GetStringUTFChars(env, url, NULL);
	WebKitURIRequest *request = webkit_uri_request_new(uri);
	(*env)->ReleaseStringUTFChars(env, url, uri);
	SoupMessageHeaders *http_headers = webkit_uri_request_get_http_headers(request); // NULL if not HTTP
	jsize count = headers ? (*env)->GetArrayLength(env, headers) : 0;
	for (jsize i = 0; http_headers && i + 1 < count; i += 2) {
		jstring jname = (*env)->GetObjectArrayElement(env, headers, i);
		jstring jvalue = (*env)->GetObjectArrayElement(env, headers, i + 1);
		if (jname && jvalue) {
			const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
			const char *value = (*env)->GetStringUTFChars(env, jvalue, NULL);
			soup_message_headers_replace(http_headers, name, value);
			(*env)->ReleaseStringUTFChars(env, jname, name);
			(*env)->ReleaseStringUTFChars(env, jvalue, value);
		}
		if (jname)
			(*env)->DeleteLocalRef(env, jname);
		if (jvalue)
			(*env)->DeleteLocalRef(env, jvalue);
	}
	load_request(env, this, WEBKIT_WEB_VIEW(webview), request);
	g_object_unref(request);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1stopLoading(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (WEBKIT_IS_WEB_VIEW(webview)) {
		blank_load_cancel(WEBKIT_WEB_VIEW(webview));
		webkit_web_view_stop_loading(WEBKIT_WEB_VIEW(webview));
	}
}

JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1canGoBackOrForward(JNIEnv *env, jobject this, jlong widget_ptr, jint steps)
{
	GtkWidget *webview = _PTR(widget_ptr);
	return WEBKIT_IS_WEB_VIEW(webview) && history_can_go(WEBKIT_WEB_VIEW(webview), steps);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1goBackOrForward(JNIEnv *env, jobject this, jlong widget_ptr, jint steps)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview) || !history_can_go(WEBKIT_WEB_VIEW(webview), steps))
		return;
	WebKitBackForwardList *list = webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview));
	WebKitBackForwardListItem *item = webkit_back_forward_list_get_nth_item(list, steps + history_offset(list));
	g_object_set_data_full(G_OBJECT(webview), "atl-history-target", g_object_ref(item), g_object_unref);
	webkit_web_view_go_to_back_forward_list_item(WEBKIT_WEB_VIEW(webview), item);
}

JNIEXPORT jbyteArray JNICALL Java_android_webkit_WebView_native_1saveState(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return NULL;
	WebKitWebViewSessionState *state = webkit_web_view_get_session_state(WEBKIT_WEB_VIEW(webview));
	GBytes *bytes = state ? webkit_web_view_session_state_serialize(state) : NULL;
	jbyteArray array = NULL;
	if (bytes) {
		gsize size;
		const jbyte *data = g_bytes_get_data(bytes, &size);
		array = (*env)->NewByteArray(env, size);
		if (array)
			(*env)->SetByteArrayRegion(env, array, 0, size, data);
		g_bytes_unref(bytes);
	}
	g_clear_pointer(&state, webkit_web_view_session_state_unref);
	return array;
}

JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1restoreState(JNIEnv *env, jobject this, jlong widget_ptr, jbyteArray array)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return FALSE;
	jsize size = (*env)->GetArrayLength(env, array);
	jbyte *data = g_malloc(size);
	(*env)->GetByteArrayRegion(env, array, 0, size, data);
	GBytes *bytes = g_bytes_new_take(data, size);
	WebKitWebViewSessionState *state = webkit_web_view_session_state_new(bytes);
	g_bytes_unref(bytes);
	if (!state)
		return FALSE;
	blank_load_cancel(WEBKIT_WEB_VIEW(webview));
	webkit_web_view_restore_session_state(WEBKIT_WEB_VIEW(webview), state);
	webkit_web_view_session_state_unref(state);
	WebKitBackForwardListItem *item = webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview)));
	if (!item)
		return FALSE;
	// restoring brings the list only, the page has to be gone to
	g_object_set_data_full(G_OBJECT(webview), "atl-history-target", g_object_ref(item), g_object_unref);
	webkit_web_view_go_to_back_forward_list_item(WEBKIT_WEB_VIEW(webview), item);
	return TRUE;
}

/* AwContents.clearHistory() keeps only the current entry (NavigationController PruneAllButLastCommitted()) */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1clearHistory(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return;
	WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview)));
	if (!current)
		return;
	history_set_floor(WEBKIT_WEB_VIEW(webview), current, FALSE);
	history_set_ceiling(WEBKIT_WEB_VIEW(webview), current);
}

/* Chromium (AwContents.getTitle() -> WebContentsImpl::GetTitle(), NavigationEntryImpl::GetTitleForDisplay()): the
 * title of the last committed page, the URL of a page without one (Chromium formats it for display with
 * url_formatter, not done here), and an empty string before a page has committed (the initial entry has an empty
 * URL); never null */
JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getTitle(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return _JSTRING("");
	const char *title = webkit_web_view_get_title(WEBKIT_WEB_VIEW(webview));
	if (title && *title)
		return _JSTRING(title);
	WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview)));
	struct data_load *load = data_load_shown(WEBKIT_WEB_VIEW(webview)); // its virtual URL
	const char *uri = load ? load->history_url : current ? webkit_back_forward_list_item_get_uri(current) : NULL;
	return _JSTRING(uri ? uri : "");
}

// the active URI: the requested one as soon as a load is started, NULL before the first load
JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getUrl(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return NULL;
	const char *uri = g_object_get_data(G_OBJECT(webview), "atl-blank-load") ? "about:blank" : webkit_web_view_get_uri(WEBKIT_WEB_VIEW(webview));
	return uri ? _JSTRING(uri) : NULL;
}

// the URL first asked for the current entry, before redirects
JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getOriginalUrl(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return NULL;
	WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(webkit_web_view_get_back_forward_list(WEBKIT_WEB_VIEW(webview)));
	struct data_load *load = data_load_shown(WEBKIT_WEB_VIEW(webview));
	const char *uri = load ? load->entry_url : current ? webkit_back_forward_list_item_get_original_uri(current) : NULL;
	return uri ? _JSTRING(uri) : NULL;
}

// the DER form of the page's server certificate, NULL without one (not loaded over TLS)
JNIEXPORT jbyteArray JNICALL Java_android_webkit_WebView_native_1getCertificate(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	GTlsCertificate *certificate = NULL;
	if (!WEBKIT_IS_WEB_VIEW(webview) || !webkit_web_view_get_tls_info(WEBKIT_WEB_VIEW(webview), &certificate, NULL) || !certificate)
		return NULL;
	GByteArray *der = NULL;
	g_object_get(certificate, "certificate", &der, NULL);
	if (!der)
		return NULL;
	jbyteArray result = (*env)->NewByteArray(env, der->len);
	(*env)->SetByteArrayRegion(env, result, 0, der->len, (const jbyte *)der->data);
	g_byte_array_unref(der);
	return result;
}

/* capturePicture(): the page's visible part as WebKit last drew it (the widget's render node) is drawn into the
 * Bitmap's surface (Bitmap.getSurfaceForWrite()) with cairo; false when there is no such drawing */
JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1capturePicture(JNIEnv *env, jobject this, jlong widget_ptr, jobject bitmap)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return JNI_FALSE;
	int width = gtk_widget_get_width(webview);
	int height = gtk_widget_get_height(webview);
	if (width <= 0 || height <= 0)
		return JNI_FALSE;
	GdkPaintable *paintable = gtk_widget_paintable_new(webview);
	GtkSnapshot *snapshot = gtk_snapshot_new();
	gdk_paintable_snapshot(paintable, snapshot, width, height);
	g_object_unref(paintable);
	GskRenderNode *node = gtk_snapshot_free_to_node(snapshot);
	if (!node)
		return JNI_FALSE;
	jclass bitmap_class = (*env)->GetObjectClass(env, bitmap);
	(*env)->MonitorEnter(env, bitmap);
	cairo_t *cr = cairo_create(_PTR((*env)->CallLongMethod(env, bitmap, (*env)->GetMethodID(env, bitmap_class, "getSurfaceForWrite", "()J"))));
	gsk_render_node_draw(node, cr);
	cairo_destroy(cr);
	(*env)->MonitorExit(env, bitmap);
	gsk_render_node_unref(node);
	return JNI_TRUE;
}

/* findAllAsync(): Chromium's find in page is case insensitive and wraps around; the result comes to
 * internalFindResult() */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1findAll(JNIEnv *env, jobject this, jlong widget_ptr, jstring text)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return;
	WebKitFindController *find_controller = webkit_web_view_get_find_controller(WEBKIT_WEB_VIEW(webview));
	const char *search_text = (*env)->GetStringUTFChars(env, text, NULL);
	if (search_text[0])
		webkit_find_controller_search(find_controller, search_text, WEBKIT_FIND_OPTIONS_CASE_INSENSITIVE | WEBKIT_FIND_OPTIONS_WRAP_AROUND, G_MAXUINT);
	else
		webkit_find_controller_search_finish(find_controller);
	(*env)->ReleaseStringUTFChars(env, text, search_text);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1findNext(JNIEnv *env, jobject this, jlong widget_ptr, jboolean forward)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return;
	WebKitFindController *find_controller = webkit_web_view_get_find_controller(WEBKIT_WEB_VIEW(webview));
	if (forward)
		webkit_find_controller_search_next(find_controller);
	else
		webkit_find_controller_search_previous(find_controller);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1clearMatches(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (WEBKIT_IS_WEB_VIEW(webview))
		webkit_find_controller_search_finish(webkit_web_view_get_find_controller(WEBKIT_WEB_VIEW(webview)));
}

/* AwContents.clearCache(): the memory cache, and with includeDiskFiles the disk cache, of all WebViews */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1clearCache(JNIEnv *env, jobject this, jlong widget_ptr, jboolean include_disk_files)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return;
	WebKitWebsiteDataManager *manager = webkit_network_session_get_website_data_manager(webkit_web_view_get_network_session(WEBKIT_WEB_VIEW(webview)));
	WebKitWebsiteDataTypes types = WEBKIT_WEBSITE_DATA_MEMORY_CACHE | (include_disk_files ? WEBKIT_WEBSITE_DATA_DISK_CACHE : 0);
	webkit_website_data_manager_clear(manager, types, 0, NULL, NULL, NULL);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1loadDataWithBaseURL(JNIEnv *env, jobject this, jlong widget_ptr, jstring base_url, jbyteArray data, jstring mime_type, jstring history_url, jstring entry_url)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	struct data_load *load = g_new0(struct data_load, 1);
	jsize length = (*env)->GetArrayLength(env, data);
	jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
	load->data = g_bytes_new(bytes, length);
	(*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
	jstring strings[] = {mime_type, base_url, history_url, entry_url};
	char **copies[] = {&load->mime_type, &load->base_url, &load->history_url, &load->entry_url};
	for (uint32_t i = 0; i < 4; i++) {
		const char *string = (*env)->GetStringUTFChars(env, strings[i], NULL);
		*copies[i] = g_strdup(string);
		(*env)->ReleaseStringUTFChars(env, strings[i], string);
	}
	app_load_begin(webview);
	data_load_start(webview, load);
}

/* WebView.getUrl(): the history URL while the page of a data load is shown (no other load has started), NULL
 * otherwise */
JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getDataHistoryUrl(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview))
		return NULL;
	struct data_load *load = data_load_shown(WEBKIT_WEB_VIEW(webview));
	if (!load || g_strcmp0(webkit_web_view_get_uri(WEBKIT_WEB_VIEW(webview)), load->uri))
		return NULL;
	return _JSTRING(load->history_url);
}

/* WebView.copyBackForwardList(): URL, original URL and title of each entry of this WebView's history
 * (history_can_go(), so the list agrees with canGoBack()/canGoForward()), the index of the current one in
 * current_index[0]; none before the first page. A page of loadDataWithBaseURL() has no entry (see struct data_load) */
JNIEXPORT jobjectArray JNICALL Java_android_webkit_WebView_native_1getHistory(JNIEnv *env, jobject this, jlong widget_ptr, jintArray current_index)
{
	GtkWidget *webview = _PTR(widget_ptr);
	GPtrArray *entries = g_ptr_array_new();
	jint index = -1;
	if (WEBKIT_IS_WEB_VIEW(webview)) {
		WebKitWebView *web_view = WEBKIT_WEB_VIEW(webview);
		WebKitBackForwardList *list = webkit_web_view_get_back_forward_list(web_view);
		WebKitBackForwardListItem *current = webkit_back_forward_list_get_current_item(list);
		// the entry before the floor (exclusive) is not this WebView's: a parked view's about:blank
		gboolean own = current && !(current == g_object_get_data(G_OBJECT(web_view), "atl-history-floor") && g_object_get_data(G_OBJECT(web_view), "atl-history-floor-excl"));
		g_autoptr(GList) back_list = own ? webkit_back_forward_list_get_back_list(list) : NULL;
		g_autoptr(GList) forward_list = own ? webkit_back_forward_list_get_forward_list(list) : NULL;
		int32_t back = g_list_length(back_list);
		int32_t forward = g_list_length(forward_list);
		gint shown = history_offset(list); // the entry the current page is
		for (int32_t i = -back; own && i <= (shown ? shown : forward); i++) {
			if (i != shown && !history_can_go(web_view, i - shown))
				continue;
			if (i == shown)
				index = entries->len / 3;
			WebKitBackForwardListItem *item = webkit_back_forward_list_get_nth_item(list, i);
			const char *title = webkit_back_forward_list_item_get_title(item);
			g_ptr_array_add(entries, (gpointer)webkit_back_forward_list_item_get_uri(item));
			g_ptr_array_add(entries, (gpointer)webkit_back_forward_list_item_get_original_uri(item));
			g_ptr_array_add(entries, (gpointer)(title ? title : ""));
		}
	}
	jobjectArray array = (*env)->NewObjectArray(env, entries->len, (*env)->FindClass(env, "java/lang/String"), NULL);
	for (uint32_t i = 0; i < entries->len; i++) {
		jstring string = _JSTRING(g_ptr_array_index(entries, i));
		(*env)->SetObjectArrayElement(env, array, i, string);
		(*env)->DeleteLocalRef(env, string);
	}
	g_ptr_array_free(entries, TRUE);
	(*env)->SetIntArrayRegion(env, current_index, 0, 1, &index);
	return array;
}

/* WebKit answers for its cookie store on the main thread only, while Android's CookieManager answers at once on
 * any thread; HTTP libraries ask it on their own threads for the cookies of a login in a WebView */
struct cookie_list {
	gint refs; // the asking thread and the request
	char *uri; // NULL: the cookies of all sites
	GMutex lock;
	GCond cond;
	gboolean done;
	GList *cookies;
};

static void cookie_list_unref(struct cookie_list *list)
{
	if (!g_atomic_int_dec_and_test(&list->refs))
		return;
	g_list_free_full(list->cookies, (GDestroyNotify)soup_cookie_free);
	g_mutex_clear(&list->lock);
	g_cond_clear(&list->cond);
	g_free(list->uri);
	g_free(list);
}

static void cookie_list_cb(GObject *source, GAsyncResult *res, gpointer user_data)
{
	struct cookie_list *list = user_data;
	WebKitCookieManager *manager = WEBKIT_COOKIE_MANAGER(source);
	g_mutex_lock(&list->lock);
	list->cookies = list->uri ? webkit_cookie_manager_get_cookies_finish(manager, res, NULL) : webkit_cookie_manager_get_all_cookies_finish(manager, res, NULL);
	list->done = TRUE;
	g_cond_signal(&list->cond);
	g_mutex_unlock(&list->lock);
	cookie_list_unref(list);
}

static gboolean cookie_list_on_main(gpointer user_data)
{
	struct cookie_list *list = user_data;
	WebKitCookieManager *manager = webkit_network_session_get_cookie_manager(webkit_network_session_get_default());
	if (list->uri)
		webkit_cookie_manager_get_cookies(manager, list->uri, NULL, cookie_list_cb, list);
	else
		webkit_cookie_manager_get_all_cookies(manager, NULL, cookie_list_cb, list);
	return G_SOURCE_REMOVE;
}

/* the caller drops its reference; list->done stays FALSE without an answer */
static struct cookie_list *cookie_list_get(const char *uri)
{
	struct cookie_list *list = g_new0(struct cookie_list, 1);
	list->refs = 2;
	list->uri = g_strdup(uri);
	g_mutex_init(&list->lock);
	g_cond_init(&list->cond);
	if (g_thread_self() == main_thread_id) {
		cookie_list_on_main(list);
		while (!list->done)
			g_main_context_iteration(g_main_context_default(), TRUE);
		return list;
	}
	g_main_context_invoke(NULL, cookie_list_on_main, list);
	/* the main thread may itself be waiting for this one, which is no deadlock on Android */
	gint64 end = g_get_monotonic_time() + 5 * G_TIME_SPAN_SECOND;
	g_mutex_lock(&list->lock);
	while (!list->done && g_cond_wait_until(&list->cond, &list->lock, end))
		;
	if (!list->done)
		fprintf(stderr, "CookieManager: no answer from the main thread\n");
	g_mutex_unlock(&list->lock);
	return list;
}

/* CookieManager.getCookie(): the value of a Cookie header, null without any cookie */
JNIEXPORT jstring JNICALL Java_android_webkit_CookieManager_native_1getCookie(JNIEnv *env, jobject this, jstring url)
{
	if (!url || !getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return NULL;

	const char *uri = _CSTRING(url);
	struct cookie_list *list = cookie_list_get(uri);
	(*env)->ReleaseStringUTFChars(env, url, uri);
	g_mutex_lock(&list->lock);
	jstring ret = NULL;
	if (list->cookies) {
		GString *header = g_string_new(NULL);
		for (GList *l = list->cookies; l; l = l->next)
			g_string_append_printf(header, "%s%s=%s", l == list->cookies ? "" : "; ", soup_cookie_get_name(l->data), soup_cookie_get_value(l->data));
		ret = _JSTRING(header->str);
		g_string_free(header, TRUE);
	}
	g_mutex_unlock(&list->lock);
	cookie_list_unref(list);
	return ret;
}

/* CookieManager.hasCookies(): whether the cookie store holds any cookie; synchronous like getCookie() */
JNIEXPORT jboolean JNICALL Java_android_webkit_CookieManager_native_1hasCookies(JNIEnv *env, jclass class)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return JNI_FALSE;

	struct cookie_list *list = cookie_list_get(NULL);
	g_mutex_lock(&list->lock);
	jboolean ret = list->cookies != NULL;
	g_mutex_unlock(&list->lock);
	cookie_list_unref(list);
	return ret;
}

/* WebKit's cookie store belongs to the main thread; CookieManager may be used from any thread, so the change
 * runs there (at once when called on it) */
static gboolean add_cookie_on_main(gpointer cookie)
{
	WebKitCookieManager *cookie_manager = webkit_network_session_get_cookie_manager(webkit_network_session_get_default());
	webkit_cookie_manager_add_cookie(cookie_manager, cookie, NULL, NULL, NULL);
	soup_cookie_free(cookie);
	return G_SOURCE_REMOVE;
}

/* CookieManager.setCookie(): the value is a Set-Cookie header for the URL; FALSE if it is not a valid cookie
 * for it (e.g. a Domain the URL's host is not in) */
JNIEXPORT jboolean JNICALL Java_android_webkit_CookieManager_native_1setCookie(JNIEnv *env, jclass class, jstring url, jstring value)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return JNI_FALSE;
	const char *uri = (*env)->GetStringUTFChars(env, url, NULL);
	GUri *origin = g_uri_parse(uri, G_URI_FLAGS_ENCODED, NULL);
	(*env)->ReleaseStringUTFChars(env, url, uri);
	if (!origin)
		return JNI_FALSE;
	const char *header = (*env)->GetStringUTFChars(env, value, NULL);
	SoupCookie *cookie = soup_cookie_parse(header, origin);
	(*env)->ReleaseStringUTFChars(env, value, header);
	g_uri_unref(origin);
	if (!cookie)
		return JNI_FALSE;
	g_main_context_invoke(NULL, add_cookie_on_main, cookie);
	return JNI_TRUE;
}

static gboolean remove_all_cookies_on_main(gpointer user_data)
{
	WebKitWebsiteDataManager *manager = webkit_network_session_get_website_data_manager(webkit_network_session_get_default());
	webkit_website_data_manager_clear(manager, WEBKIT_WEBSITE_DATA_COOKIES, 0, NULL, NULL, NULL);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_webkit_CookieManager_native_1removeAllCookies(JNIEnv *env, jclass class)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;
	g_main_context_invoke(NULL, remove_all_cookies_on_main, NULL);
}

/* CookieManager.removeSessionCookies(): the cookies without an expiry date go, on the main thread; the calling
 * thread waits for the result */
struct remove_session_cookies {
	GMutex lock;
	GCond cond;
	guint pending; // cookie list + deletions not yet answered
	gboolean removed;
};

static void remove_session_cookies_step(struct remove_session_cookies *data)
{
	g_mutex_lock(&data->lock);
	data->pending--;
	g_cond_signal(&data->cond);
	g_mutex_unlock(&data->lock);
}

static void session_cookie_deleted_cb(GObject *cookie_manager, GAsyncResult *res, gpointer user_data)
{
	webkit_cookie_manager_delete_cookie_finish(WEBKIT_COOKIE_MANAGER(cookie_manager), res, NULL);
	remove_session_cookies_step(user_data);
}

static void session_cookies_listed_cb(GObject *cookie_manager, GAsyncResult *res, gpointer user_data)
{
	struct remove_session_cookies *data = user_data;
	GList *cookies = webkit_cookie_manager_get_all_cookies_finish(WEBKIT_COOKIE_MANAGER(cookie_manager), res, NULL);
	for (GList *l = cookies; l; l = l->next) {
		if (soup_cookie_get_expires(l->data))
			continue;
		g_mutex_lock(&data->lock);
		data->pending++;
		data->removed = TRUE;
		g_mutex_unlock(&data->lock);
		webkit_cookie_manager_delete_cookie(WEBKIT_COOKIE_MANAGER(cookie_manager), l->data, NULL, session_cookie_deleted_cb, data);
	}
	g_list_free_full(cookies, (GDestroyNotify)soup_cookie_free);
	remove_session_cookies_step(data);
}

static gboolean remove_session_cookies_on_main(gpointer data)
{
	webkit_cookie_manager_get_all_cookies(webkit_network_session_get_cookie_manager(webkit_network_session_get_default()), NULL, session_cookies_listed_cb, data);
	return G_SOURCE_REMOVE;
}

JNIEXPORT jboolean JNICALL Java_android_webkit_CookieManager_native_1removeSessionCookies(JNIEnv *env, jclass class)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return JNI_FALSE;
	struct remove_session_cookies data = {.pending = 1};
	g_mutex_init(&data.lock);
	g_cond_init(&data.cond);
	gboolean main_thread = g_thread_self() == main_thread_id;
	if (main_thread)
		remove_session_cookies_on_main(&data);
	else
		g_main_context_invoke(NULL, remove_session_cookies_on_main, &data);
	g_mutex_lock(&data.lock);
	while (data.pending) {
		if (main_thread) {
			g_mutex_unlock(&data.lock);
			g_main_context_iteration(g_main_context_default(), TRUE);
			g_mutex_lock(&data.lock);
		} else
			g_cond_wait(&data.cond, &data.lock);
	}
	g_mutex_unlock(&data.lock);
	g_mutex_clear(&data.lock);
	g_cond_clear(&data.cond);
	return data.removed;
}

/* CookieManager.flush(): AOSP (Chromium AwCookieManager.flushCookieStore()) writes the cookies to the persistent
 * store and blocks the caller until it is done. WebKit's store (SQLite in the WebView's data directory, see
 * set_cookie_storage_on_main()) writes each change by itself once the network process has it; changes are
 * pending only while their requests are on the way. The requests run in order on the main thread and in the
 * network process, so a cookie list asked for after them answers when they are done. */
static void flush_cookies_cb(GObject *cookie_manager, GAsyncResult *res, gpointer user_data)
{
	GList *cookies = webkit_cookie_manager_get_all_cookies_finish(WEBKIT_COOKIE_MANAGER(cookie_manager), res, NULL);
	g_list_free_full(cookies, (GDestroyNotify)soup_cookie_free);
	remove_session_cookies_step(user_data);
}

static gboolean flush_cookies_on_main(gpointer data)
{
	webkit_cookie_manager_get_all_cookies(webkit_network_session_get_cookie_manager(webkit_network_session_get_default()), NULL, flush_cookies_cb, data);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_webkit_CookieManager_native_1flush(JNIEnv *env, jclass class)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;
	struct remove_session_cookies data = {.pending = 1};
	g_mutex_init(&data.lock);
	g_cond_init(&data.cond);
	gboolean main_thread = g_thread_self() == main_thread_id;
	if (main_thread)
		flush_cookies_on_main(&data);
	else
		g_main_context_invoke(NULL, flush_cookies_on_main, &data);
	g_mutex_lock(&data.lock);
	while (data.pending) {
		if (main_thread) {
			g_mutex_unlock(&data.lock);
			g_main_context_iteration(g_main_context_default(), TRUE);
			g_mutex_lock(&data.lock);
		} else
			g_cond_wait(&data.cond, &data.lock);
	}
	g_mutex_unlock(&data.lock);
	g_mutex_clear(&data.lock);
	g_cond_clear(&data.cond);
}

static gboolean set_accept_policy_on_main(gpointer policy)
{
	WebKitCookieManager *cookie_manager = webkit_network_session_get_cookie_manager(webkit_network_session_get_default());
	webkit_cookie_manager_set_accept_policy(cookie_manager, GPOINTER_TO_INT(policy));
	return G_SOURCE_REMOVE;
}

// policy: 0 accept always, 1 never, 2 not from third parties (WebKitCookieAcceptPolicy)
JNIEXPORT void JNICALL Java_android_webkit_CookieManager_native_1setAcceptPolicy(JNIEnv *env, jclass class, jint policy)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;
	g_main_context_invoke(NULL, set_accept_policy_on_main, GINT_TO_POINTER(policy));
}

/* Puts window.<name> into the page. As a user script it runs after the app's document-start scripts, which may use the object
 * already (Tauri's do), so those get it from WebView.internalFrameScripts(); the second run then leaves it as it is. */
static char *java_object_script(JNIEnv *env, jstring name, jstring method_names)
{
	return g_strdup_printf(
	    "(function(){var o={},k=Symbol.for('atl-objects'),d=window[k],i='%s\\n%s';"
	    "if(!d)Object.defineProperty(window,k,{value:d={}});if(d[i])return;d[i]=1;"
	    "'%s'.split(',').forEach(function(m){o[m]=function(){"
	    "var a=['%s',m];for(var i=0;i<arguments.length;i++){var x=arguments[i],t=typeof x;"
	    "a.push(x===null?'null:':t+':'+(t==='number'||t==='boolean'||t==='string'?String(x):''));}"
	    "var t='',h=function(e){t=e.key;e.stopImmediatePropagation();};"
	    "window.addEventListener('" JAVA_BRIDGE_SCHEME "-answer',h,true);"
	    "try{window.dispatchEvent(new StorageEvent('" JAVA_BRIDGE_SCHEME "-call',{key:a.join('\\u0001')}));}"
	    "finally{window.removeEventListener('" JAVA_BRIDGE_SCHEME "-answer',h,true);}"
	    "var v=t.substring(1);"
	    "switch(t.charAt(0)){case 'e':throw new Error('Error invoking '+m+': '+v);case 'b':return v==='true';"
	    "case 'd':return Number(v);case 's':return v;case 'n':return null;}};});"
	    "window['%s']=o;})();",
	    _CSTRING(name), _CSTRING(method_names), _CSTRING(method_names), _CSTRING(name), _CSTRING(name));
}

// the next documents do not get window.<name> any more
static void remove_java_object(JNIEnv *env, WebKitWebView *webview, jstring name)
{
	const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
	g_autofree char *key = g_strconcat("atl-java-object-", chars, NULL);
	(*env)->ReleaseStringUTFChars(env, name, chars);
	WebKitUserScript *script = g_object_get_data(G_OBJECT(webview), key);
	if (!script)
		return;
	webkit_user_content_manager_remove_script(webkit_web_view_get_user_content_manager(webview), script);
	g_object_set_data(G_OBJECT(webview), key, NULL);
}

// the scripts of addJavascriptInterface() for WebView.internalFrameScripts()
JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1javaObjectScript(JNIEnv *env, jclass class, jstring name, jstring method_names)
{
	g_autofree char *source = java_object_script(env, name, method_names);
	return _JSTRING(source);
}

JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1javaBridgeScript(JNIEnv *env, jclass class)
{
	return _JSTRING("/*" JAVA_BRIDGE_SCHEME "*/" JAVA_BRIDGE_SCRIPT); // the web process extension runs it in the world of that name
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1addJavascriptInterface(JNIEnv *env, jobject this, jlong widget_ptr, jstring name, jstring method_names)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	/* window.<name>.<method>(args...) asks the Java bridge (see java_bridge_request_cb()) with a synchronous request:
	 * "<name>\1<method>\1<typeof>:<value>..." (null as "null:"), answered by "u" (undefined), "n" (null), "b<bool>",
	 * "d<number>", "s<string>" or "e<error>", which throws like Chromium's bridge does. The request is made by a
	 * script in a world of its own: the page's Content-Security-Policy does not hold there, so its connect-src cannot
	 * block the bridge. The two talk with events, which reach the listeners of every world before dispatchEvent()
	 * returns. */
	if (!g_object_get_data(G_OBJECT(webview), "atl-java-bridge")) {
		WebKitUserScript *bridge_script = webkit_user_script_new_for_world(JAVA_BRIDGE_SCRIPT, WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, JAVA_BRIDGE_SCHEME, NULL, NULL);
		webkit_user_content_manager_add_script(webkit_web_view_get_user_content_manager(webview), bridge_script);
		webkit_user_script_unref(bridge_script);
		g_object_set_data(G_OBJECT(webview), "atl-java-bridge", GINT_TO_POINTER(1));
	}
	char *source = java_object_script(env, name, method_names);
	WebKitUserScript *script = webkit_user_script_new(source, WEBKIT_USER_CONTENT_INJECT_ALL_FRAMES, WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START, NULL, NULL);
	g_free(source);
	remove_java_object(env, webview, name);
	webkit_user_content_manager_add_script(webkit_web_view_get_user_content_manager(webview), script);
	const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
	g_autofree char *key = g_strconcat("atl-java-object-", chars, NULL);
	(*env)->ReleaseStringUTFChars(env, name, chars);
	g_object_set_data_full(G_OBJECT(webview), key, script, (GDestroyNotify)webkit_user_script_unref);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1removeJavascriptInterface(JNIEnv *env, jobject this, jlong widget_ptr, jstring name)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (WEBKIT_IS_WEB_VIEW(webview))
		remove_java_object(env, WEBKIT_WEB_VIEW(webview), name);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1evaluateJavascript(JNIEnv *env, jobject this, jlong widget_ptr, jstring script, jobject callback)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW"))
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	struct evaluate_js_data *data = g_new(struct evaluate_js_data, 1);
	data->wrapper = g_object_ref(WRAPPER_WIDGET(web_view_wrapper(GTK_WIDGET(webview))));
	data->callback = callback ? (*env)->NewGlobalRef(env, callback) : NULL;
	webkit_web_view_evaluate_javascript(webview, _CSTRING(script), -1, NULL, NULL, NULL, evaluate_js_cb, data);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setBackgroundColor(JNIEnv *env, jobject this, jlong widget_ptr, jint color)
{
	WebKitWebView *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // destroyed, or WebViews are disabled
		return;
	GdkRGBA rgba = {
		.red = ((color >> 16) & 0xFF) / 255.f,
		.green = ((color >> 8) & 0xFF) / 255.f,
		.blue = (color & 0xFF) / 255.f,
		.alpha = ((color >> 24) & 0xFF) / 255.f,
	};
	webkit_web_view_set_background_color(webview, &rgba);
}

/* WebView.onTouchEvent() got ACTION_CANCEL: an ancestor ViewGroup intercepted the touch sequence. Android's
 * WebView passes the cancel on to the page (pointercancel). WebKitGTK only knows GDK events and gets none for
 * the rest of the sequence, so gesture code in the page would wait for a pointerup that never comes. */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1firePointerCancel(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // destroyed, or WebViews are disabled
		return;

	webkit_web_view_evaluate_javascript(WEBKIT_WEB_VIEW(webview), "window.__atl_pointercancel&&__atl_pointercancel()", -1, NULL, NULL, NULL, NULL, NULL);
}

/* WebView.onScrollChanged(): the app scrolled the WebView, scroll the page (AwScrollOffsetManager.scrollNativeTo()) */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1scrollTo(JNIEnv *env, jobject this, jlong widget_ptr, jfloat x, jfloat y)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // destroyed, or WebViews are disabled
		return;

	char x_str[G_ASCII_DTOSTR_BUF_SIZE], y_str[G_ASCII_DTOSTR_BUF_SIZE];
	char *script = g_strdup_printf("scrollTo(%s,%s)", g_ascii_dtostr(x_str, sizeof(x_str), x), g_ascii_dtostr(y_str, sizeof(y_str), y));
	webkit_web_view_evaluate_javascript(WEBKIT_WEB_VIEW(webview), script, -1, NULL, NULL, NULL, NULL, NULL);
	g_free(script);
}

/* WebView.setVerticalScrollBarEnabled(): Android's WebView then draws no vertical scrollbar for the page.
 * WebKitGTK has no setting for its own scrollbars, and its ::-webkit-scrollbar:vertical does not hide one axis
 * alone (tested with 2.54), so a user style sheet hides both; pages rarely scroll sideways. The sheet belongs to
 * this view's own user content manager, so only its page restyles, and apps turn the scrollbar off before they
 * load the page. */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setVerticalScrollBarEnabled(JNIEnv *env, jobject this, jlong widget_ptr, jboolean enabled)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // destroyed, or WebViews are disabled
		return;

	WebKitUserContentManager *content_manager = webkit_web_view_get_user_content_manager(WEBKIT_WEB_VIEW(webview));
	webkit_user_content_manager_remove_all_style_sheets(content_manager);
	add_select_style(content_manager);
	if (enabled)
		return;
	WebKitUserStyleSheet *style_sheet = webkit_user_style_sheet_new("html{scrollbar-width:none!important}",
	    WEBKIT_USER_CONTENT_INJECT_TOP_FRAME, WEBKIT_USER_STYLE_LEVEL_USER, NULL, NULL);
	webkit_user_content_manager_add_style_sheet(content_manager, style_sheet);
	webkit_user_style_sheet_unref(style_sheet);
}

/* WebView.destroy(): release the page in the (shared) web process (see park_web_view()). Until then every page an
 * app has shown stays loaded and keeps working (styles, scripts, timers). The Java object stays a View that the
 * app may still remove from its parent, so an empty widget takes the WebKitWebView's place in the wrapper; the
 * WebView methods ignore further calls, like on Android. */
JNIEXPORT jlong JNICALL Java_android_webkit_WebView_native_1destroy(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // WebViews are disabled, this is a plain View
		return widget_ptr;

	GtkWidget *wrapper = gtk_widget_get_parent(webview);
	park_web_view(WEBKIT_WEB_VIEW(webview), wrapper);
	gtk_widget_unparent(webview);
	g_object_weak_unref(G_OBJECT(wrapper), wrapper_finalized, webview);
	g_queue_push_tail(&parked_web_views, webview);

	GtkWidget *placeholder = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), placeholder);
	return _INTPTR(placeholder);
}

/* WebSettings: a property of the view's WebKitSettings */
JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setBooleanSetting(JNIEnv *env, jobject this, jlong widget_ptr, jstring name, jboolean value)
{
	WebKitWebView *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview)) // destroyed, or WebViews are disabled
		return;
	const char *name_str = (*env)->GetStringUTFChars(env, name, NULL);
	g_object_set(webkit_web_view_get_settings(webview), name_str, (gboolean)value, NULL);
	(*env)->ReleaseStringUTFChars(env, name, name_str);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setStringSetting(JNIEnv *env, jobject this, jlong widget_ptr, jstring name, jstring value)
{
	WebKitWebView *webview = _PTR(widget_ptr);
	if (!WEBKIT_IS_WEB_VIEW(webview) || !value)
		return;
	const char *name_str = (*env)->GetStringUTFChars(env, name, NULL);
	const char *value_str = (*env)->GetStringUTFChars(env, value, NULL);
	g_object_set(webkit_web_view_get_settings(webview), name_str, value_str, NULL);
	(*env)->ReleaseStringUTFChars(env, value, value_str);
	(*env)->ReleaseStringUTFChars(env, name, name_str);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1setPreferredLanguage(JNIEnv *env, jclass class, jstring language)
{
	if (!getenv("ATL_UGLY_ENABLE_WEBVIEW")) // no WebKit, see native_constructor()
		return;
	const char *language_str = (*env)->GetStringUTFChars(env, language, NULL);
	const char *languages[] = {language_str, NULL};
	webkit_web_context_set_preferred_languages(webkit_web_context_get_default(), languages);
	(*env)->ReleaseStringUTFChars(env, language, language_str);
}
