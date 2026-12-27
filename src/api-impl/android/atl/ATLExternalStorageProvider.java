package android.atl;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import com.android.internal.content.storage.FileSystemProvider;
import java.io.File;
import java.io.FileNotFoundException;

/* AOSP's ExternalStorageProvider (frameworks/base/packages/ExternalStorageProvider) with its primary root: the
 * documents of the app's shared storage, "primary:Music/song.mp3". Apps build their URIs themselves to get at a
 * folder they know the path of. */
public class ATLExternalStorageProvider extends FileSystemProvider {
	public static final String AUTHORITY = DocumentsContract.EXTERNAL_STORAGE_PROVIDER_AUTHORITY;

	private static final String PRIMARY = DocumentsContract.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID;
	private static final String PREFIX = PRIMARY + ":";

	private static final String[] DEFAULT_ROOT_PROJECTION = new String[] {
	    Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE,
	    Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_QUERY_ARGS};

	private static final String[] DEFAULT_DOCUMENT_PROJECTION = new String[] {
	    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
	    Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
	};

	public static ProviderInfo providerInfo() {
		ProviderInfo info = new ProviderInfo();
		info.authority = AUTHORITY;
		info.packageName = "com.android.externalstorage";
		info.name = "com.android.externalstorage.ExternalStorageProvider";
		info.exported = true;
		info.grantUriPermissions = true;
		info.readPermission = android.Manifest.permission.MANAGE_DOCUMENTS;
		info.writePermission = android.Manifest.permission.MANAGE_DOCUMENTS;
		return info;
	}

	public static ATLExternalStorageProvider create(Context context) {
		ATLExternalStorageProvider provider = new ATLExternalStorageProvider();
		provider.attachInfo(context, providerInfo());
		provider.onCreate();
		return provider;
	}

	/* the folder of a tree or document that the app named itself, null when there is none (or it is the whole storage,
	 * which Android 11 no longer hands out either) */
	public static File folderOf(Uri uri) {
		if (uri == null || !AUTHORITY.equals(uri.getAuthority()))
			return null;
		String docId;
		try {
			docId = DocumentsContract.isTreeUri(uri) && uri.getPathSegments().size() < 4
			    ? DocumentsContract.getTreeDocumentId(uri) : DocumentsContract.getDocumentId(uri);
		} catch (IllegalArgumentException e) {
			return null;
		}
		if (!docId.startsWith(PREFIX) || docId.length() == PREFIX.length())
			return null;
		try {
			File file = fileFor(docId);
			return file.isDirectory() ? file : null;
		} catch (FileNotFoundException e) {
			return null;
		}
	}

	public static Uri treeUri(File dir) throws FileNotFoundException {
		return DocumentsContract.buildTreeDocumentUri(AUTHORITY, docIdFor(dir));
	}

	private static File root() {
		return Environment.getExternalStorageDirectory();
	}

	private static File fileFor(String docId) throws FileNotFoundException {
		if (docId == null || !docId.startsWith(PREFIX))
			throw new FileNotFoundException("No root for " + docId);
		String path = docId.substring(PREFIX.length());
		if (("/" + path + "/").contains("/../"))
			throw new FileNotFoundException("Invalid document " + docId);
		return new File(root(), path);
	}

	private static String docIdFor(File file) throws FileNotFoundException {
		String path = file.getAbsolutePath();
		String root = root().getAbsolutePath();
		if (path.equals(root))
			return PREFIX;
		if (path.startsWith(root + "/"))
			return PREFIX + path.substring(root.length() + 1);
		throw new FileNotFoundException("Failed to find root that contains " + path);
	}

	@Override
	public boolean onCreate() {
		super.onCreate(DEFAULT_DOCUMENT_PROJECTION);
		return true;
	}

	@Override
	public Cursor queryRoots(String[] projection) throws FileNotFoundException {
		MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_ROOT_PROJECTION);
		result.newRow()
		    .add(Root.COLUMN_ROOT_ID, PRIMARY)
		    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD)
		    .add(Root.COLUMN_TITLE, android.os.Build.MODEL)
		    .add(Root.COLUMN_DOCUMENT_ID, PREFIX)
		    .add(Root.COLUMN_AVAILABLE_BYTES, root().getUsableSpace());
		return result;
	}

	@Override
	public DocumentsContract.Path findDocumentPath(String parentDocId, String docId) throws FileNotFoundException {
		File parent = parentDocId == null ? root() : fileFor(parentDocId);
		return new DocumentsContract.Path(parentDocId == null ? PRIMARY : null, findDocumentPath(parent, fileFor(docId)));
	}

	/* by name, not by where links lead: what is in Music/, Pictures/, ... is linked there (saved_files.c), and fileFor()
	 * lets no "../" through */
	@Override
	public boolean isChildDocument(String parentDocId, String docId) {
		try {
			String parent = docIdFor(fileFor(parentDocId));
			return docIdFor(fileFor(docId)).startsWith(parent.equals(PREFIX) ? parent : parent + "/");
		} catch (FileNotFoundException e) {
			throw new IllegalArgumentException("Failed to determine if " + docId + " is child of " + parentDocId + ": " + e);
		}
	}

	@Override
	protected File getFileForDocId(String docId, boolean visible) throws FileNotFoundException {
		File file = fileFor(docId);
		if (!file.exists())
			throw new FileNotFoundException("Missing file for " + docId + " at " + file);
		return file;
	}

	@Override
	protected String getDocIdForFile(File file) throws FileNotFoundException {
		return docIdFor(file);
	}

	@Override
	protected Uri buildNotificationUri(String docId) {
		return DocumentsContract.buildChildDocumentsUri(AUTHORITY, docId);
	}
}
