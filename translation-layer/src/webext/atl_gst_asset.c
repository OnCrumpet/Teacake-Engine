/* GStreamer source for android-asset: and atl-intercept: URLs, in WebKit's web process: the sound and video files that
 * the pages of an app name relatively (<audio src="click.mp3"> in file:///android_asset/index.html, or in a page that
 * the app itself answers in shouldInterceptRequest(), as Capacitor's do).
 *
 * WebKit fetches only http(s): and blob: media itself and hands every other URL to GStreamer. The app process reads the
 * file, as it does for pictures and scripts (media_reply() in android_webkit_WebView.c): "A\t<URL>\n" on a connection of
 * its own to the socket of atl_webext.c, answered by "<length>\n<bytes>", or by "-1\n" if there is no such file. */

#define _GNU_SOURCE
#include <fcntl.h>
#include <string.h>
#include <unistd.h>
#include <gio/gio.h>
#include <gio/gunixsocketaddress.h>
#include <gst/base/gstbasesrc.h>
#include <gst/gst.h>

struct _AtlAssetSrc {
	GstBaseSrc parent;
	char *uri;
	GBytes *bytes; // the whole file, between start() and stop()
};

G_DECLARE_FINAL_TYPE(AtlAssetSrc, atl_asset_src, ATL, ASSET_SRC, GstBaseSrc)

static GstStaticPadTemplate src_template = GST_STATIC_PAD_TEMPLATE("src", GST_PAD_SRC, GST_PAD_ALWAYS, GST_STATIC_CAPS_ANY);

static GBytes *fetch(const char *uri, GError **error)
{
	const char *socket = g_getenv("ATL_WEBEXT_SOCKET");
	if (!socket) {
		g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_NOT_CONNECTED, "no connection to the app");
		return NULL;
	}
	g_autoptr(GSocketClient) client = g_socket_client_new();
	// named by the file descriptor of its folder, as in atl_webext.c
	g_autofree char *dir = g_path_get_dirname(socket);
	g_autofree char *name = g_path_get_basename(socket);
	int dir_fd = open(dir, O_PATH | O_DIRECTORY | O_CLOEXEC);
	g_autofree char *short_path = g_strdup_printf("/proc/self/fd/%d/%s", dir_fd, name);
	g_autoptr(GSocketAddress) address = g_unix_socket_address_new(short_path);
	g_autoptr(GSocketConnection) connection = g_socket_client_connect(client, G_SOCKET_CONNECTABLE(address), NULL, error);
	if (dir_fd >= 0)
		close(dir_fd);
	if (!connection)
		return NULL;
	g_socket_set_timeout(g_socket_connection_get_socket(connection), 10);
	g_autofree char *line = g_strconcat("A\t", uri, "\n", NULL);
	if (!g_output_stream_write_all(g_io_stream_get_output_stream(G_IO_STREAM(connection)), line, strlen(line), NULL, NULL, error))
		return NULL;
	g_autoptr(GDataInputStream) in = g_data_input_stream_new(g_io_stream_get_input_stream(G_IO_STREAM(connection)));
	g_autofree char *length_line = g_data_input_stream_read_line(in, NULL, NULL, error);
	if (!length_line)
		return NULL;
	gint64 length = g_ascii_strtoll(length_line, NULL, 10);
	if (length < 0) {
		g_set_error(error, G_IO_ERROR, G_IO_ERROR_NOT_FOUND, "%s not found", uri);
		return NULL;
	}
	char *data = g_try_malloc(length + 1);
	gsize got = 0;
	if (!data) {
		g_set_error(error, G_IO_ERROR, G_IO_ERROR_NO_SPACE, "%s is too large", uri);
		return NULL;
	}
	if (!g_input_stream_read_all(G_INPUT_STREAM(in), data, length, &got, NULL, error)) {
		g_free(data);
		return NULL;
	}
	return g_bytes_new_take(data, got);
}

static gboolean atl_asset_src_start(GstBaseSrc *base)
{
	AtlAssetSrc *self = ATL_ASSET_SRC(base);
	g_autoptr(GError) error = NULL;
	if (self->uri && !strpbrk(self->uri, "\r\n"))
		self->bytes = fetch(self->uri, &error);
	if (!self->bytes) {
		GST_ELEMENT_ERROR(self, RESOURCE, NOT_FOUND, (NULL), ("%s", error ? error->message : "no URI"));
		return FALSE;
	}
	return TRUE;
}

static gboolean atl_asset_src_stop(GstBaseSrc *base)
{
	g_clear_pointer(&ATL_ASSET_SRC(base)->bytes, g_bytes_unref);
	return TRUE;
}

static gboolean atl_asset_src_get_size(GstBaseSrc *base, guint64 *size)
{
	AtlAssetSrc *self = ATL_ASSET_SRC(base);
	if (!self->bytes)
		return FALSE;
	*size = g_bytes_get_size(self->bytes);
	return TRUE;
}

static gboolean atl_asset_src_is_seekable(GstBaseSrc *base)
{
	return TRUE;
}

static GstFlowReturn atl_asset_src_create(GstBaseSrc *base, guint64 offset, guint length, GstBuffer **buffer)
{
	AtlAssetSrc *self = ATL_ASSET_SRC(base);
	gsize size = g_bytes_get_size(self->bytes);
	if (offset >= size)
		return GST_FLOW_EOS;
	length = MIN(length, size - offset);
	g_autoptr(GBytes) part = g_bytes_new_from_bytes(self->bytes, offset, length);
	GstBuffer *result = gst_buffer_new_wrapped_bytes(part);
	GST_BUFFER_OFFSET(result) = offset;
	GST_BUFFER_OFFSET_END(result) = offset + length;
	if (*buffer) { // the caller's own memory, in pull mode
		gst_buffer_fill(*buffer, 0, g_bytes_get_data(part, NULL), length);
		gst_buffer_set_size(*buffer, length);
		gst_buffer_unref(result);
	} else {
		*buffer = result;
	}
	return GST_FLOW_OK;
}

static GstURIType uri_get_type(GType type)
{
	return GST_URI_SRC;
}

static const gchar *const *uri_get_protocols(GType type)
{
	static const gchar *const protocols[] = { "android-asset", "atl-intercept", NULL };
	return protocols;
}

static gchar *uri_get_uri(GstURIHandler *handler)
{
	return g_strdup(ATL_ASSET_SRC(handler)->uri);
}

static gboolean uri_set_uri(GstURIHandler *handler, const gchar *uri, GError **error)
{
	AtlAssetSrc *self = ATL_ASSET_SRC(handler);
	if (GST_STATE(self) > GST_STATE_READY) {
		g_set_error_literal(error, GST_URI_ERROR, GST_URI_ERROR_BAD_STATE, "the file is open");
		return FALSE;
	}
	g_free(self->uri);
	self->uri = g_strdup(uri);
	return TRUE;
}

static void uri_handler_init(gpointer interface, gpointer data)
{
	GstURIHandlerInterface *handler = interface;
	handler->get_type = uri_get_type;
	handler->get_protocols = uri_get_protocols;
	handler->get_uri = uri_get_uri;
	handler->set_uri = uri_set_uri;
}

G_DEFINE_FINAL_TYPE_WITH_CODE(AtlAssetSrc, atl_asset_src, GST_TYPE_BASE_SRC, G_IMPLEMENT_INTERFACE(GST_TYPE_URI_HANDLER, uri_handler_init))

static void atl_asset_src_finalize(GObject *object)
{
	g_free(ATL_ASSET_SRC(object)->uri);
	G_OBJECT_CLASS(atl_asset_src_parent_class)->finalize(object);
}

static void atl_asset_src_class_init(AtlAssetSrcClass *class)
{
	GstBaseSrcClass *base = GST_BASE_SRC_CLASS(class);
	G_OBJECT_CLASS(class)->finalize = atl_asset_src_finalize;
	base->start = atl_asset_src_start;
	base->stop = atl_asset_src_stop;
	base->get_size = atl_asset_src_get_size;
	base->is_seekable = atl_asset_src_is_seekable;
	base->create = atl_asset_src_create;
	gst_element_class_add_static_pad_template(GST_ELEMENT_CLASS(class), &src_template);
	gst_element_class_set_static_metadata(GST_ELEMENT_CLASS(class), "Android asset source", "Source/File", "Reads the files of an Android app for its web pages", "Android Translation Layer");
}

static void atl_asset_src_init(AtlAssetSrc *self)
{
}

static gboolean plugin_init(GstPlugin *plugin)
{
	return gst_element_register(plugin, "atlassetsrc", GST_RANK_PRIMARY, atl_asset_src_get_type());
}

#define PACKAGE "android_translation_layer"
GST_PLUGIN_DEFINE(GST_VERSION_MAJOR, GST_VERSION_MINOR, atlasset, "Files of Android apps for their web pages", plugin_init, "1.0", "GPL", "Android Translation Layer", "https://gitlab.com/android_translation_layer/android_translation_layer")
