package android.atl;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.util.Slog;
import java.io.File;

/* "Open the app's folder": apps (Aer, Dolphin and other emulators, for games and saves) show the files of their own
 * DocumentsProvider in Android's file manager (DocumentsUI), with ACTION_VIEW or ACTION_BROWSE for a root or a directory.
 * Here the desktop's file manager shows the real directory. */
public final class ATLAppFolder {
	private static final String TAG = "ATLAppFolder";
	private static final int MAX_DEPTH = 4;

	/* the directory to show, or null if the intent is for something else */
	public static File find(Context context, Intent intent) {
		Uri uri = intent.getData();
		String action = intent.getAction();
		if (uri == null || !"content".equals(uri.getScheme()) || !(Intent.ACTION_VIEW.equals(action) || "android.provider.action.BROWSE".equals(action)))
			return null;
		ContentProvider provider = ContentProvider.atl_get_local_content_provider(uri.getAuthority());
		if (!(provider instanceof DocumentsProvider))
			return null;
		try {
			String id = documentId(context, uri);
			if (id == null)
				return null;
			File dir = directory(context, uri.getAuthority(), id, 0);
			if (dir != null)
				return dir;
			dir = emptyDirectory(context, uri.getAuthority(), id);
			if (dir != null)
				return dir;
			/* its name may be a path; else what such providers show as a rule */
			Slog.i(TAG, "guessing the directory of " + uri);
			if (id.startsWith("/") && new File(id).isDirectory())
				return new File(id);
			File external = context.getExternalFilesDir(null);
			return external != null && external.isDirectory() ? external : context.getFilesDir();
		} catch (Exception e) {
			Slog.w(TAG, "no directory for " + uri + ": " + e);
			return null;
		}
	}

	/* the id of the directory a root or document URI names; null for a file */
	private static String documentId(Context context, Uri uri) throws Exception {
		boolean all = uri.getPathSegments().size() == 1 && "root".equals(uri.getPathSegments().get(0)); // buildRootsUri()
		if (all || DocumentsContract.isRootUri(context, uri)) {
			String rootId = all ? "" : DocumentsContract.getRootId(uri), first = null;
			try (Cursor c = context.getContentResolver().query(DocumentsContract.buildRootsUri(uri.getAuthority()), null, null, null, null)) {
				while (c != null && c.moveToNext()) {
					String id = c.getString(c.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID));
					if (rootId.equals(c.getString(c.getColumnIndexOrThrow(Root.COLUMN_ROOT_ID))))
						return id;
					if (first == null)
						first = id;
				}
			}
			return first;
		}
		String id = DocumentsContract.isTreeUri(uri) && uri.getPathSegments().size() == 2 ? DocumentsContract.getTreeDocumentId(uri) : DocumentsContract.getDocumentId(uri);
		try (Cursor c = context.getContentResolver().query(DocumentsContract.buildDocumentUri(uri.getAuthority(), id), null, null, null, null)) {
			if (c == null || !c.moveToFirst() || !Document.MIME_TYPE_DIR.equals(c.getString(c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE))))
				return null;
		}
		return id;
	}

	/* a provider tells no paths, but an open file has one: the real directory is where a file in it is */
	private static File directory(Context context, String authority, String id, int depth) throws Exception {
		try (Cursor c = context.getContentResolver().query(DocumentsContract.buildChildDocumentsUri(authority, id), null, null, null, null)) {
			while (c != null && c.moveToNext()) {
				String child = c.getString(c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID));
				File file = null;
				if (!Document.MIME_TYPE_DIR.equals(c.getString(c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)))) {
					try {
						file = path(context, DocumentsContract.buildDocumentUri(authority, child));
					} catch (java.io.FileNotFoundException e) {
						continue;
					}
				} else if (depth < MAX_DEPTH) {
					file = directory(context, authority, child, depth + 1);
				}
				if (file != null && file.getParentFile() != null && file.getParentFile().isDirectory())
					return file.getParentFile();
			}
		}
		return null;
	}

	/* an empty directory has no file to ask: the provider makes one, which goes again at once */
	private static File emptyDirectory(Context context, String authority, String id) {
		ContentResolver resolver = context.getContentResolver();
		try {
			Uri made = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUri(authority, id), "application/octet-stream", "folder.tmp");
			if (made == null)
				return null;
			File file = path(context, made);
			try {
				DocumentsContract.deleteDocument(resolver, made);
			} catch (Exception e) {
				Slog.w(TAG, "cannot delete " + made + ": " + e);
			}
			if (file == null)
				return null;
			if (file.length() == 0)
				file.delete();
			return file.getParentFile();
		} catch (Exception e) {
			Slog.i(TAG, "no file in " + authority + " " + id + ": " + e); // a provider that only reads
			return null;
		}
	}

	private static File path(Context context, Uri document) throws Exception {
		try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(document, "r")) {
			return fd == null ? null : new File("/proc/self/fd/" + fd.getFd()).getCanonicalFile();
		}
	}

	private ATLAppFolder() {}
}
