/* ATL's WebKit web process extension: WebViewClient.shouldInterceptRequest()
 *
 * WebKitGTK lets no one but the web process see (and change) a subresource request before it is sent: here,
 * each http(s) request of a page is passed to the app process (android_webkit_WebView.c, intercept_*), which asks
 * the app's WebViewClient. When the app answers with a WebResourceResponse, the request goes to the
 * atl-intercept: scheme instead, whose handler in the app process serves that response.
 * The line protocol: "<page id>\t<method>\t<url>\t<header>: <value>\x1f...\n", answered by "\n" (load as usual)
 * or "<atl-intercept URI>\n". For the document of the main frame the line begins with "M\t".
 *
 * androidx.webkit's WebMessageListener objects and document-start scripts: when a frame's window object is set up,
 * before the page's scripts run, "S\t<page id>\t<origin>\t<1 main frame/0>\n" asks for what belongs into this
 * frame, answered by "<count>\n" and count times "<length>\n<bytes>": first a function expression that installs the
 * listener objects (it gets the function that posts a message and returns the one that delivers a reply), then the
 * scripts, each run as a script of its own. */

#define _GNU_SOURCE
#include <dlfcn.h>
#include <fcntl.h>
#include <string.h>
#include <unistd.h>
#include <fontconfig/fontconfig.h>
#include <gio/gio.h>
#include <gio/gunixsocketaddress.h>
#include <webkit/webkit-web-process-extension.h>

static GSocketConnection *connection; // to the app process; NULL if it is not (or no longer) reachable
static GDataInputStream *replies;

static void append_header(const char *name, const char *value, gpointer line)
{
	g_string_append_printf(line, "%s: %s\x1f", name, value);
}

static void lost_connection(GError *error)
{
	g_warning("ATL web process extension: no shouldInterceptRequest() any more: %s", error ? error->message : "connection closed");
	g_clear_object(&replies);
	g_clear_object(&connection);
}

static gboolean send_request_cb(WebKitWebPage *page, WebKitURIRequest *request, WebKitURIResponse *redirected_response, gpointer user_data)
{
	const char *uri = webkit_uri_request_get_uri(request);
	/* a page of the app's assets may name others with their whole URL on Android (Tor VPN's help) */
	if (g_str_has_prefix(uri, "file:///android_asset/")) {
		g_autofree char *asset = g_strconcat("android-asset:///assets/", uri + strlen("file:///android_asset/"), NULL);
		webkit_uri_request_set_uri(request, asset);
		return FALSE;
	}
	if (g_str_has_prefix(uri, "file:///android_res/")) {
		g_autofree char *resource = g_strconcat("android-asset://", uri + strlen("file://"), NULL);
		webkit_uri_request_set_uri(request, resource);
		return FALSE;
	}
	if (!connection || redirected_response || !(g_str_has_prefix(uri, "http:") || g_str_has_prefix(uri, "https:")))
		return FALSE;
	const char *method = webkit_uri_request_get_http_method(request);
	/* the page's own document: the app process knows whether it is one to ask for (intercept_set_document()) */
	gboolean document = g_strcmp0(uri, webkit_web_page_get_uri(page)) == 0;
	g_autoptr(GString) line = g_string_new(document ? "M\t" : NULL);
	g_string_append_printf(line, "%" G_GUINT64_FORMAT "\t%s\t%s\t", webkit_web_page_get_id(page), method ? method : "GET", uri);
	SoupMessageHeaders *headers = webkit_uri_request_get_http_headers(request);
	if (headers)
		soup_message_headers_foreach(headers, append_header, line);
	g_strdelimit(line->str, "\r\n", ' ');
	g_string_append_c(line, '\n');

	g_autoptr(GError) error = NULL;
	GOutputStream *out = g_io_stream_get_output_stream(G_IO_STREAM(connection));
	if (!g_output_stream_write_all(out, line->str, line->len, NULL, NULL, &error)) {
		lost_connection(error);
		return FALSE;
	}
	g_autofree char *reply = g_data_input_stream_read_line(replies, NULL, NULL, &error);
	if (!reply) {
		lost_connection(error);
		return FALSE;
	}
	if (reply[0])
		webkit_uri_request_set_uri(request, reply);
	return FALSE;
}

static char *read_record(GError **error)
{
	g_autofree char *length_line = g_data_input_stream_read_line(replies, NULL, NULL, error);
	if (!length_line)
		return NULL;
	gsize length = g_ascii_strtoull(length_line, NULL, 10);
	char *bytes = g_malloc(length + 1);
	if (length && !g_input_stream_read_all(G_INPUT_STREAM(replies), bytes, length, NULL, NULL, error)) {
		g_free(bytes);
		return NULL;
	}
	bytes[length] = '\0';
	return bytes;
}

static GHashTable *frames; // frame id -> WebKitFrame (not referenced, removed when it goes)
static guint64 next_document;

static void frame_gone(gpointer id, GObject *frame)
{
	g_hash_table_remove(frames, id);
}

struct post_target {
	WebKitWebPage *page;
	char *origin;
	gboolean main_frame;
	guint64 frame, document;
};

static void post_target_free(struct post_target *target)
{
	g_free(target->origin);
	g_free(target);
}

// a listener object's postMessage(): the origin is the frame's own, read before the page could run anything
static void post_message_cb(const char *name, const char *data, struct post_target *target)
{
	webkit_web_page_send_message_to_view(target->page, webkit_user_message_new("atl-wml", g_variant_new("(sssbtt)", name ? name : "", data ? data : "", target->origin, target->main_frame, target->frame, target->document)), NULL, NULL, NULL);
}

/* The other half of INTERCEPT_FRAME_SCRIPT (android_webkit_WebView.c): a frame whose document the app answered sends
 * that document's text and URL. The frame gets an empty page, which has this page's origin, and the document is
 * written into it. The page sees only the last of the "load" events. */
#define FRAMES_SCRIPT \
	"(function(){var waiting=new WeakMap();function install(w){" \
	"var own=w.location.origin.replace('://','.');" \
	"w.addEventListener('message',function(e){var d=e.data;" \
	"if(e.origin!=='atl-intercept://'+own||!d||typeof d!='object'||typeof d['atl-frame']!='string')return;" \
	"e.stopImmediatePropagation();" \
	"var all=w.document.querySelectorAll('iframe,frame');for(var i=0;i<all.length;i++)if(all[i].contentWindow===e.source){" \
	"waiting.set(all[i],d);e.source.location.replace('about:blank');return}},true);" \
	"w.document.addEventListener('load',function(e){var f=e.target,d=waiting.get(f);if(!d)return;" \
	"waiting.delete(f);var p=f.contentDocument;if(!p)return;e.stopImmediatePropagation();" \
	"p.open();f.contentWindow.history.replaceState(null,'',d['atl-frame']);install(f.contentWindow);p.write(d.html);p.close()},true)}" \
	"install(window)})()"

static void window_object_cleared_cb(WebKitScriptWorld *world, WebKitWebPage *page, WebKitFrame *frame, gpointer user_data)
{
	// a new document: what the frame's last one had is gone
	g_object_set_data(G_OBJECT(frame), "atl-deliver", NULL);
	if (!connection)
		return;
	g_autoptr(JSCContext) context = webkit_frame_get_js_context_for_script_world(frame, world);
	g_autoptr(JSCValue) origin_value = jsc_context_evaluate(context, "location.origin", -1);
	g_autofree char *origin = jsc_value_to_string(origin_value);
	gboolean main_frame = webkit_frame_is_main_frame(frame);
	if (origin && g_str_has_prefix(origin, "http"))
		g_object_unref(jsc_context_evaluate(context, FRAMES_SCRIPT, -1));
	g_autofree char *line = g_strdup_printf("S\t%" G_GUINT64_FORMAT "\t%s\t%d\n", webkit_web_page_get_id(page), origin ? origin : "null", main_frame);
	g_strdelimit(line + 2, "\r", ' ');
	g_autoptr(GError) error = NULL;
	GOutputStream *out = g_io_stream_get_output_stream(G_IO_STREAM(connection));
	if (!g_output_stream_write_all(out, line, strlen(line), NULL, NULL, &error)) {
		lost_connection(error);
		return;
	}
	g_autofree char *count_line = g_data_input_stream_read_line(replies, NULL, NULL, &error);
	if (!count_line) {
		lost_connection(error);
		return;
	}
	guint count = g_ascii_strtoull(count_line, NULL, 10);
	// all of them first: a script's own requests use the same connection
	g_autoptr(GPtrArray) scripts = g_ptr_array_new_with_free_func(g_free);
	for (guint i = 0; i < count; i++) {
		char *script = read_record(&error);
		if (!script) {
			lost_connection(error);
			return;
		}
		g_ptr_array_add(scripts, script);
	}
	for (guint i = 0; i < count; i++) {
		const char *script = scripts->pdata[i];
		if (!script[0])
			continue;
		if (g_str_has_prefix(script, "/*atl-javabridge*/")) { // JAVA_BRIDGE_SCRIPT: in a world where the page's security policy does not hold
			static WebKitScriptWorld *bridge_world;
			if (!bridge_world)
				bridge_world = webkit_script_world_new_with_name("atl-javabridge");
			g_autoptr(JSCContext) bridge = webkit_frame_get_js_context_for_script_world(frame, bridge_world);
			g_autoptr(JSCValue) done = jsc_context_evaluate(bridge, script, -1);
			continue;
		}
		g_autoptr(JSCValue) result = jsc_context_evaluate(context, script, -1);
		g_autoptr(JSCException) exception = jsc_context_get_exception(context);
		if (exception) {
			g_autofree char *report = jsc_exception_report(exception);
			g_message("ATL web process extension: %s", report);
			jsc_context_clear_exception(context);
			continue;
		}
		if (i == 0 && jsc_value_is_function(result)) {
			guint64 id = webkit_frame_get_id(frame);
			struct post_target *target = g_new0(struct post_target, 1);
			target->page = page;
			target->origin = g_strdup(origin ? origin : "null");
			target->main_frame = main_frame;
			target->frame = id;
			target->document = ++next_document;
			g_autoptr(JSCValue) post = jsc_value_new_function(context, NULL, G_CALLBACK(post_message_cb), target, (GDestroyNotify)post_target_free, G_TYPE_NONE, 2, G_TYPE_STRING, G_TYPE_STRING);
			JSCValue *deliver = jsc_value_function_call(result, JSC_TYPE_VALUE, post, G_TYPE_NONE);
			g_object_set_data_full(G_OBJECT(frame), "atl-deliver", deliver, g_object_unref);
			g_object_set_data(G_OBJECT(frame), "atl-document", GUINT_TO_POINTER((guint)target->document));
			if (!g_hash_table_contains(frames, GSIZE_TO_POINTER(id))) {
				g_hash_table_insert(frames, GSIZE_TO_POINTER(id), frame);
				g_object_weak_ref(G_OBJECT(frame), frame_gone, GSIZE_TO_POINTER(id));
			}
		}
	}
}

// JavaScriptReplyProxy.postMessage(): to the frame, if it still shows the document whose object posted
static gboolean user_message_received_cb(WebKitWebPage *page, WebKitUserMessage *message, gpointer user_data)
{
	if (g_strcmp0(webkit_user_message_get_name(message), "atl-wml-reply"))
		return FALSE;
	GVariant *parameters = webkit_user_message_get_parameters(message);
	if (!parameters || !g_variant_is_of_type(parameters, G_VARIANT_TYPE("(ttss)")))
		return TRUE;
	guint64 frame_id, document;
	const char *name, *data;
	g_variant_get(parameters, "(tt&s&s)", &frame_id, &document, &name, &data);
	WebKitFrame *frame = g_hash_table_lookup(frames, GSIZE_TO_POINTER(frame_id));
	JSCValue *deliver = frame ? g_object_get_data(G_OBJECT(frame), "atl-deliver") : NULL;
	if (!deliver || GPOINTER_TO_UINT(g_object_get_data(G_OBJECT(frame), "atl-document")) != (guint)document)
		return TRUE;
	g_autoptr(JSCValue) result = jsc_value_function_call(deliver, G_TYPE_STRING, name, G_TYPE_STRING, data, G_TYPE_NONE);
	return TRUE;
}

static void page_created_cb(WebKitWebProcessExtension *extension, WebKitWebPage *page, gpointer user_data)
{
	g_signal_connect(page, "send-request", G_CALLBACK(send_request_cb), NULL);
	g_signal_connect(page, "user-message-received", G_CALLBACK(user_message_received_cb), NULL);
}

/* Roboto for the pages, as add_android_fonts() does it for the app: pages name it, and it is Android's sans-serif */
static void add_roboto(void)
{
	Dl_info info;
	if (!dladdr(add_roboto, &info) || !info.dli_fname)
		return;
	g_autofree char *dir = g_path_get_dirname(info.dli_fname);
	g_autofree char *path = g_build_filename(dir, ATL_FONTS_DIR, "Roboto-Regular.ttf", NULL);
	if (!FcConfigAppFontAddFile(FcConfigGetCurrent(), (const FcChar8 *)path))
		return;
	/* the names that fonts.xml of AOSP's frameworks/base gives sans-serif too */
	static const char *const names[] = {"Arial", "Helvetica", "Tahoma", "Verdana"};
	g_autoptr(GString) rules = g_string_new("<?xml version=\"1.0\"?><!DOCTYPE fontconfig SYSTEM \"urn:fontconfig:fonts.dtd\"><fontconfig>");
	for (int i = 0; i < G_N_ELEMENTS(names); i++)
		g_string_append_printf(rules, "<match target=\"pattern\"><test name=\"family\" qual=\"first\"><string>%s</string></test>"
		                       "<edit name=\"family\" mode=\"assign\" binding=\"same\"><string>Roboto</string></edit></match>", names[i]);
	g_string_append(rules, "</fontconfig>");
	FcConfigParseAndLoadFromMemory(FcConfigGetCurrent(), (const FcChar8 *)rules->str, FcTrue);
	FcConfigSetRescanInterval(FcConfigGetCurrent(), 0); // a new look at the font folders after 30 s would forget it (LibreCrate)
}

G_MODULE_EXPORT void webkit_web_process_extension_initialize_with_user_data(WebKitWebProcessExtension *extension, GVariant *user_data)
{
	add_roboto();
	g_autoptr(GSocketClient) client = g_socket_client_new();
	/* the path can be longer than the 107 bytes a socket's address has room for (see intercept_setup()) */
	g_autofree char *dir = g_path_get_dirname(g_variant_get_string(user_data, NULL));
	g_autofree char *name = g_path_get_basename(g_variant_get_string(user_data, NULL));
	int dir_fd = open(dir, O_PATH | O_DIRECTORY | O_CLOEXEC);
	g_autofree char *short_path = g_strdup_printf("/proc/self/fd/%d/%s", dir_fd, name);
	g_autoptr(GSocketAddress) address = g_unix_socket_address_new(short_path);
	g_autoptr(GError) error = NULL;
	connection = g_socket_client_connect(client, G_SOCKET_CONNECTABLE(address), NULL, &error);
	if (dir_fd >= 0)
		close(dir_fd);
	if (!connection) {
		lost_connection(error);
		return;
	}
	// for atl_gst_asset.c, and WebKit's permission to give these URLs to GStreamer
	g_setenv("ATL_WEBEXT_SOCKET", g_variant_get_string(user_data, NULL), TRUE);
	g_setenv("WEBKIT_GST_ALLOWED_URI_PROTOCOLS", "android-asset,atl-intercept", TRUE);
	/* a page waits for each answer: an app that does not answer at all costs it this long once */
	g_socket_set_timeout(g_socket_connection_get_socket(connection), 10);
	replies = g_data_input_stream_new(g_io_stream_get_input_stream(G_IO_STREAM(connection)));
	g_signal_connect(extension, "page-created", G_CALLBACK(page_created_cb), NULL);
	frames = g_hash_table_new(NULL, NULL);
	g_signal_connect(webkit_script_world_get_default(), "window-object-cleared", G_CALLBACK(window_object_cleared_cb), NULL);
}
