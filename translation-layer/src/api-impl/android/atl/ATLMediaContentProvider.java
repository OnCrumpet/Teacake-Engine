package android.atl;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteQueryBuilder;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.FileObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/* MediaStore's provider (authority "media") after AOSP 14's MediaProvider: a SQLite index of the shared storage
 * (the table files and the views of DatabaseHelper), which answers queries without any user interface. The
 * shared storage is the user's folders Pictures, Music, Videos and Download (Pictures/, Music/, Movies/ and
 * Download/ to the app; only Download is written to) and the standard directories of ATL's external storage
 * (the app data dir), where insert() puts new media. The index lives in the app data dir and is brought up to date (like
 * ModernMediaScanner) on the first use in a process. Picking a file is the file dialog of ACTION_OPEN_DOCUMENT,
 * GET_CONTENT and ACTION_PICK_IMAGES (Activity), not this provider. */
public class ATLMediaContentProvider extends ContentProvider {

	private static final String TAG = "ATLMediaProvider";

	/* ContentProvider.onCreate(): nothing to set up, the provider is ready */
	@Override
	public boolean onCreate() {
		return true;
	}

	private static ATLMediaContentProvider sInstance;

	public ATLMediaContentProvider() {
		sInstance = this;
	}

	/* On a phone the apps that write files tell MediaProvider, and it tells who observes its URIs. Here the folders of
	 * the list are watched once the app has an observer. */
	private static final int FOLDER_EVENTS = FileObserver.CLOSE_WRITE | FileObserver.CREATE | FileObserver.DELETE
	                                       | FileObserver.MOVED_FROM | FileObserver.MOVED_TO;
	/* more would take the watches of other programs (fs.inotify.max_user_watches) */
	private static final int MAX_FOLDERS = 4096;
	private static Handler sWatcher;
	private FileObserver folderObserver;
	private List<File> watchedFolders;
	private String toldState;
	private final Runnable folderChange = () -> {
		try {
			watchFolders();
		} catch (RuntimeException e) {
			Log.w(TAG, "trouble watching the shared storage", e);
		}
	};

	/** from ContentResolver.registerContentObserver() for a URI of MediaStore */
	public static synchronized void watch() {
		if (sWatcher != null || sInstance == null)
			return;
		HandlerThread thread = new HandlerThread("MediaProvider", android.os.Process.THREAD_PRIORITY_BACKGROUND);
		thread.start();
		sWatcher = new Handler(thread.getLooper());
		sWatcher.post(sInstance.folderChange);
	}

	private void watchFolders() {
		SQLiteDatabase db = getDatabase();
		List<File> folders = new ArrayList<>();
		if (folderObserver != null)
			scan(db, true, folders);
		else
			for (String[] root : getRoots())
				addFolders(new File(root[0]), folders);
		/* the directories of the storage hold links to what is in the user's folders, which change first */
		for (String name : Environment.STANDARD_DIRECTORIES) {
			String folder = native_user_folder(name);
			if (folder != null)
				folders.add(0, new File(folder));
		}
		if (folders.size() > MAX_FOLDERS)
			folders = folders.subList(0, MAX_FOLDERS);
		if (!folders.equals(watchedFolders)) {
			FileObserver old = folderObserver;
			folderObserver = new FileObserver(folders, FOLDER_EVENTS) {
				@Override
				public void onEvent(int event, String path) {
					/* an empty new file is of no interest before it is closed, a new folder is */
					if (path == null || path.startsWith(".") || (event & FileObserver.CREATE) != 0 && (event & IN_ISDIR) == 0)
						return;
					sWatcher.removeCallbacks(folderChange);
					sWatcher.postDelayed(folderChange, 500);
				}
			};
			folderObserver.startWatching();
			if (old != null)
				old.stopWatching();
			watchedFolders = folders;
		}
		String state;
		try (Cursor c = db.rawQuery("SELECT generation || ' ' || (SELECT COUNT(*) FROM files) FROM local_metadata", null)) {
			c.moveToFirst();
			state = c.getString(0);
		}
		if (toldState != null && !toldState.equals(state)) {
			List<Uri> uris = new ArrayList<>();
			for (String volume : new String[] {MediaStore.VOLUME_EXTERNAL, VOLUME}) {
				uris.add(MediaStore.Images.Media.getContentUri(volume));
				uris.add(MediaStore.Video.Media.getContentUri(volume));
				uris.add(MediaStore.Audio.Media.getContentUri(volume));
				uris.add(MediaStore.Files.getContentUri(volume));
			}
			ATLLoadedApp.getPrimaryApplication().getApplication().getContentResolver().notifyChange(uris, null, 0);
		}
		toldState = state;
	}

	private static final int IN_ISDIR = 0x40000000;

	private static void addFolders(File dir, List<File> folders) {
		File[] files = dir.listFiles();
		if (files == null || new File(dir, ".nomedia").exists())
			return;
		folders.add(dir);
		for (File file : files)
			if (!file.getName().startsWith(".") && file.isDirectory())
				addFolders(file, folders);
	}

	/* FileUtils.sAudioTypes */
	private static final String[][] AUDIO_TYPES = {
		{    "Ringtones",     "is_ringtone"},
		{"Notifications", "is_notification"},
		{       "Alarms",        "is_alarm"},
		{     "Podcasts",      "is_podcast"},
		{   "Audiobooks",    "is_audiobook"},
		{        "Music",        "is_music"},
		{   "Recordings",    "is_recording"}
	};

	private static final String VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY;
	private static final int DATABASE_VERSION = 2;

	/* LocalUriMatcher */
	private static final int IMAGES_MEDIA = 1;
	private static final int IMAGES_MEDIA_ID = 2;
	private static final int IMAGES_MEDIA_ID_THUMBNAIL = 3;
	private static final int IMAGES_THUMBNAILS = 4;
	private static final int IMAGES_THUMBNAILS_ID = 5;
	private static final int AUDIO_MEDIA = 100;
	private static final int AUDIO_MEDIA_ID = 101;
	private static final int AUDIO_MEDIA_ID_GENRES = 102;
	private static final int AUDIO_MEDIA_ID_GENRES_ID = 103;
	private static final int AUDIO_GENRES = 106;
	private static final int AUDIO_GENRES_ID = 107;
	private static final int AUDIO_GENRES_ID_MEMBERS = 108;
	private static final int AUDIO_GENRES_ALL_MEMBERS = 109;
	private static final int AUDIO_PLAYLISTS = 110;
	private static final int AUDIO_PLAYLISTS_ID = 111;
	private static final int AUDIO_PLAYLISTS_ID_MEMBERS = 112;
	private static final int AUDIO_PLAYLISTS_ID_MEMBERS_ID = 113;
	private static final int AUDIO_ARTISTS = 114;
	private static final int AUDIO_ARTISTS_ID = 115;
	private static final int AUDIO_ALBUMS = 116;
	private static final int AUDIO_ALBUMS_ID = 117;
	private static final int AUDIO_ARTISTS_ID_ALBUMS = 118;
	private static final int AUDIO_ALBUMART = 119;
	private static final int AUDIO_ALBUMART_ID = 120;
	private static final int AUDIO_ALBUMART_FILE_ID = 121;
	private static final int VIDEO_MEDIA = 200;
	private static final int VIDEO_MEDIA_ID = 201;
	private static final int VIDEO_MEDIA_ID_THUMBNAIL = 202;
	private static final int VIDEO_THUMBNAILS = 203;
	private static final int VIDEO_THUMBNAILS_ID = 204;
	private static final int MEDIA_SCANNER = 500;
	private static final int FS_ID = 600;
	private static final int VERSION = 601;
	private static final int FILES = 700;
	private static final int FILES_ID = 701;
	private static final int DOWNLOADS = 800;
	private static final int DOWNLOADS_ID = 801;

	private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
	static {
		final String auth = MediaStore.AUTHORITY;
		MATCHER.addURI(auth, "*/images/media", IMAGES_MEDIA);
		MATCHER.addURI(auth, "*/images/media/#", IMAGES_MEDIA_ID);
		MATCHER.addURI(auth, "*/images/media/#/thumbnail", IMAGES_MEDIA_ID_THUMBNAIL);
		MATCHER.addURI(auth, "*/images/thumbnails", IMAGES_THUMBNAILS);
		MATCHER.addURI(auth, "*/images/thumbnails/#", IMAGES_THUMBNAILS_ID);
		MATCHER.addURI(auth, "*/audio/media", AUDIO_MEDIA);
		MATCHER.addURI(auth, "*/audio/media/#", AUDIO_MEDIA_ID);
		MATCHER.addURI(auth, "*/audio/media/#/genres", AUDIO_MEDIA_ID_GENRES);
		MATCHER.addURI(auth, "*/audio/media/#/genres/#", AUDIO_MEDIA_ID_GENRES_ID);
		MATCHER.addURI(auth, "*/audio/genres", AUDIO_GENRES);
		MATCHER.addURI(auth, "*/audio/genres/#", AUDIO_GENRES_ID);
		MATCHER.addURI(auth, "*/audio/genres/#/members", AUDIO_GENRES_ID_MEMBERS);
		MATCHER.addURI(auth, "*/audio/genres/all/members", AUDIO_GENRES_ALL_MEMBERS);
		MATCHER.addURI(auth, "*/audio/playlists", AUDIO_PLAYLISTS);
		MATCHER.addURI(auth, "*/audio/playlists/#", AUDIO_PLAYLISTS_ID);
		MATCHER.addURI(auth, "*/audio/playlists/#/members", AUDIO_PLAYLISTS_ID_MEMBERS);
		MATCHER.addURI(auth, "*/audio/playlists/#/members/#", AUDIO_PLAYLISTS_ID_MEMBERS_ID);
		MATCHER.addURI(auth, "*/audio/artists", AUDIO_ARTISTS);
		MATCHER.addURI(auth, "*/audio/artists/#", AUDIO_ARTISTS_ID);
		MATCHER.addURI(auth, "*/audio/artists/#/albums", AUDIO_ARTISTS_ID_ALBUMS);
		MATCHER.addURI(auth, "*/audio/albums", AUDIO_ALBUMS);
		MATCHER.addURI(auth, "*/audio/albums/#", AUDIO_ALBUMS_ID);
		MATCHER.addURI(auth, "*/audio/albumart", AUDIO_ALBUMART);
		MATCHER.addURI(auth, "*/audio/albumart/#", AUDIO_ALBUMART_ID);
		MATCHER.addURI(auth, "*/audio/media/#/albumart", AUDIO_ALBUMART_FILE_ID);
		MATCHER.addURI(auth, "*/video/media", VIDEO_MEDIA);
		MATCHER.addURI(auth, "*/video/media/#", VIDEO_MEDIA_ID);
		MATCHER.addURI(auth, "*/video/media/#/thumbnail", VIDEO_MEDIA_ID_THUMBNAIL);
		MATCHER.addURI(auth, "*/video/thumbnails", VIDEO_THUMBNAILS);
		MATCHER.addURI(auth, "*/video/thumbnails/#", VIDEO_THUMBNAILS_ID);
		MATCHER.addURI(auth, "*/media_scanner", MEDIA_SCANNER);
		MATCHER.addURI(auth, "*/fs_id", FS_ID);
		MATCHER.addURI(auth, "*/version", VERSION);
		MATCHER.addURI(auth, "*/file", FILES);
		MATCHER.addURI(auth, "*/file/#", FILES_ID);
		MATCHER.addURI(auth, "*/downloads", DOWNLOADS);
		MATCHER.addURI(auth, "*/downloads/#", DOWNLOADS_ID);
	}

	private SQLiteDatabase db;

	private static String packageName() {
		return ATLLoadedApp.getPrimaryApplication().getApplication().getPackageName();
	}

	private synchronized SQLiteDatabase getDatabase() {
		if (db == null) {
			File dir = new File(ATLLoadedApp.getPrimaryApplication().getApplication().getDataDir(), "atl_media");
			dir.mkdirs();
			db = SQLiteDatabase.openOrCreateDatabase(new File(dir, "external.db"), null);
			if (db.getVersion() != DATABASE_VERSION) {
				if (db.getVersion() != 1)
					createSchema(db);
				createGenerations(db);
				db.setVersion(DATABASE_VERSION);
			}
			long start = System.currentTimeMillis();
			scan(db, false, new ArrayList<>());
			Log.i(TAG, "scanned the shared storage in " + (System.currentTimeMillis() - start) + " ms");
		}
		return db;
	}

	/* DatabaseHelper.createLatestSchema() and createLatestViews() for the external volume; the views of the media
	 * types have all columns of files */
	private static void createSchema(SQLiteDatabase db) {
		for (String table : new String[] {"files", "thumbnails", "videothumbnails", "album_art", "audio_playlists_map"})
			db.execSQL("DROP TABLE IF EXISTS " + table);
		for (String view : new String[] {"audio", "video", "images", "downloads", "audio_playlists", "audio_artists",
		                                 "audio_artists_albums", "audio_albums", "audio_genres"})
			db.execSQL("DROP VIEW IF EXISTS " + view);
		db.execSQL("CREATE TABLE thumbnails (_id INTEGER PRIMARY KEY,_data TEXT,image_id INTEGER,"
		           + "kind INTEGER,width INTEGER,height INTEGER)");
		db.execSQL("CREATE TABLE album_art (album_id INTEGER PRIMARY KEY,_data TEXT)");
		db.execSQL("CREATE TABLE videothumbnails (_id INTEGER PRIMARY KEY,_data TEXT,"
		           + "video_id INTEGER,kind INTEGER,width INTEGER,height INTEGER)");
		db.execSQL("CREATE TABLE files (_id INTEGER PRIMARY KEY AUTOINCREMENT,"
		           + "_data TEXT UNIQUE COLLATE NOCASE,_size INTEGER,format INTEGER,parent INTEGER,"
		           + "date_added INTEGER,date_modified INTEGER,mime_type TEXT,title TEXT,"
		           + "description TEXT,_display_name TEXT,picasa_id TEXT,orientation INTEGER,"
		           + "latitude DOUBLE,longitude DOUBLE,datetaken INTEGER,mini_thumb_magic INTEGER,"
		           + "bucket_id TEXT,bucket_display_name TEXT,isprivate INTEGER,title_key TEXT,"
		           + "artist_id INTEGER,album_id INTEGER,composer TEXT,track INTEGER,"
		           + "year INTEGER CHECK(year!=0),is_ringtone INTEGER,is_music INTEGER,"
		           + "is_alarm INTEGER,is_notification INTEGER,is_podcast INTEGER,album_artist TEXT,"
		           + "duration INTEGER,bookmark INTEGER,artist TEXT,album TEXT,resolution TEXT,"
		           + "tags TEXT,category TEXT,language TEXT,mini_thumb_data TEXT,name TEXT,"
		           + "media_type INTEGER,old_id INTEGER,is_drm INTEGER,"
		           + "width INTEGER, height INTEGER, title_resource_uri TEXT,"
		           + "owner_package_name TEXT DEFAULT NULL,"
		           + "color_standard INTEGER, color_transfer INTEGER, color_range INTEGER,"
		           + "_hash BLOB DEFAULT NULL, is_pending INTEGER DEFAULT 0,"
		           + "is_download INTEGER DEFAULT 0, download_uri TEXT DEFAULT NULL,"
		           + "referer_uri TEXT DEFAULT NULL, is_audiobook INTEGER DEFAULT 0,"
		           + "date_expires INTEGER DEFAULT NULL,is_trashed INTEGER DEFAULT 0,"
		           + "group_id INTEGER DEFAULT NULL,primary_directory TEXT DEFAULT NULL,"
		           + "secondary_directory TEXT DEFAULT NULL,document_id TEXT DEFAULT NULL,"
		           + "instance_id TEXT DEFAULT NULL,original_document_id TEXT DEFAULT NULL,"
		           + "relative_path TEXT DEFAULT NULL,volume_name TEXT DEFAULT NULL,"
		           + "artist_key TEXT DEFAULT NULL,album_key TEXT DEFAULT NULL,"
		           + "genre TEXT DEFAULT NULL,genre_key TEXT DEFAULT NULL,genre_id INTEGER,"
		           + "author TEXT DEFAULT NULL, bitrate INTEGER DEFAULT NULL,"
		           + "capture_framerate REAL DEFAULT NULL, cd_track_number TEXT DEFAULT NULL,"
		           + "compilation INTEGER DEFAULT NULL, disc_number TEXT DEFAULT NULL,"
		           + "is_favorite INTEGER DEFAULT 0, num_tracks INTEGER DEFAULT NULL,"
		           + "writer TEXT DEFAULT NULL, exposure_time TEXT DEFAULT NULL,"
		           + "f_number TEXT DEFAULT NULL, iso INTEGER DEFAULT NULL,"
		           + "scene_capture_type INTEGER DEFAULT NULL, generation_added INTEGER DEFAULT 0,"
		           + "generation_modified INTEGER DEFAULT 0, xmp BLOB DEFAULT NULL,"
		           + "_transcode_status INTEGER DEFAULT 0, _video_codec_type TEXT DEFAULT NULL,"
		           + "_modifier INTEGER DEFAULT 0, is_recording INTEGER DEFAULT 0,"
		           + "redacted_uri_id TEXT DEFAULT NULL, _user_id INTEGER DEFAULT 0,"
		           + " _special_format INTEGER DEFAULT NULL)");
		db.execSQL("CREATE TABLE audio_playlists_map (_id INTEGER PRIMARY KEY,"
		           + "audio_id INTEGER NOT NULL,playlist_id INTEGER NOT NULL,"
		           + "play_order INTEGER NOT NULL)");

		final String filterVolumeNames = "('" + VOLUME + "')";
		db.execSQL("CREATE VIEW audio_playlists AS SELECT * FROM files WHERE media_type=4");
		db.execSQL("CREATE VIEW audio AS SELECT * FROM files WHERE media_type=2");
		db.execSQL("CREATE VIEW video AS SELECT * FROM files WHERE media_type=3");
		db.execSQL("CREATE VIEW images AS SELECT * FROM files WHERE media_type=1");
		db.execSQL("CREATE VIEW downloads AS SELECT * FROM files WHERE is_download=1");
		db.execSQL("CREATE VIEW audio_artists AS SELECT "
		           + "  artist_id AS _id, MIN(artist) AS artist, artist_key AS artist_key"
		           + ", COUNT(DISTINCT album_id) AS number_of_albums, COUNT(DISTINCT _id) AS number_of_tracks"
		           + " FROM audio"
		           + " WHERE is_music=1 AND is_pending=0 AND is_trashed=0"
		           + " AND volume_name IN " + filterVolumeNames
		           + " GROUP BY artist_id");
		db.execSQL("CREATE VIEW audio_artists_albums AS SELECT "
		           + "  album_id AS _id, album_id AS album_id, MIN(album) AS album, album_key AS album_key"
		           + ", artist_id AS artist_id, artist AS artist, artist_key AS artist_key"
		           + ", (SELECT COUNT(*) FROM audio WHERE album_id = TEMP.album_id) AS numsongs"
		           + ", COUNT(DISTINCT _id) AS numsongs_by_artist, MIN(year) AS minyear, MAX(year) AS maxyear"
		           + ", NULL AS album_art"
		           + " FROM audio TEMP"
		           + " WHERE is_music=1 AND is_pending=0 AND is_trashed=0"
		           + " AND volume_name IN " + filterVolumeNames
		           + " GROUP BY album_id, artist_id");
		db.execSQL("CREATE VIEW audio_albums AS SELECT "
		           + "  album_id AS _id, album_id AS album_id, MIN(album) AS album, album_key AS album_key"
		           + ", artist_id AS artist_id, artist AS artist, artist_key AS artist_key"
		           + ", COUNT(DISTINCT _id) AS numsongs, COUNT(DISTINCT _id) AS numsongs_by_artist"
		           + ", MIN(year) AS minyear, MAX(year) AS maxyear, NULL AS album_art"
		           + " FROM audio"
		           + " WHERE is_music=1 AND is_pending=0 AND is_trashed=0"
		           + " AND volume_name IN " + filterVolumeNames
		           + " GROUP BY album_id");
		db.execSQL("CREATE VIEW audio_genres AS SELECT "
		           + "  genre_id AS _id, MIN(genre) AS name"
		           + " FROM audio"
		           + " WHERE is_pending=0 AND is_trashed=0 AND volume_name IN " + filterVolumeNames
		           + " GROUP BY genre_id");
	}

	/* DatabaseHelper's local_metadata and the triggers of createLatestTriggers(): every change gets the next generation,
	 * so that an app finds what came since its last look (MJ Gallery). The uuid is a part of MediaStore.getVersion():
	 * a database that was made anew is another one. */
	private static void createGenerations(SQLiteDatabase db) {
		db.execSQL("DROP TABLE IF EXISTS local_metadata");
		db.execSQL("CREATE TABLE local_metadata (generation INTEGER DEFAULT 0, uuid TEXT)");
		db.execSQL("INSERT INTO local_metadata VALUES (1, '" + java.util.UUID.randomUUID() + "')");
		db.execSQL("UPDATE files SET generation_added=1, generation_modified=1");
		db.execSQL("DROP TRIGGER IF EXISTS generation_insert");
		db.execSQL("DROP TRIGGER IF EXISTS generation_update");
		db.execSQL("CREATE TRIGGER generation_insert AFTER INSERT ON files BEGIN"
		           + " UPDATE local_metadata SET generation=generation+1;"
		           + " UPDATE files SET generation_added=(SELECT generation FROM local_metadata),"
		           + " generation_modified=(SELECT generation FROM local_metadata) WHERE _id=new._id; END");
		db.execSQL("CREATE TRIGGER generation_update AFTER UPDATE ON files"
		           + " WHEN new.generation_modified=old.generation_modified BEGIN"
		           + " UPDATE local_metadata SET generation=generation+1;"
		           + " UPDATE files SET generation_modified=(SELECT generation FROM local_metadata) WHERE _id=new._id; END");
	}

	private String getMetadata(String column) {
		try (Cursor c = getDatabase().query("local_metadata", new String[] {column}, null, null, null, null, null)) {
			c.moveToFirst();
			return c.getString(0);
		}
	}

	/* the standard directories of the external storage and their relative path. They hold the user's files as well:
	 * Download is a link to the user's folder, the others hold links to what is in it (saved_files.c) */
	private static List<String[]> getRoots() {
		native_update_links();
		List<String[]> roots = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		File external = Environment.getExternalStorageDirectory();
		for (String name : android.os.Environment.STANDARD_DIRECTORIES)
			addRoot(roots, seen, new File(external, name), name + "/");
		return roots;
	}

	private static void addRoot(List<String[]> roots, Set<String> seen, File dir, String relativePath) {
		try {
			if (dir.isDirectory() && seen.add(dir.getCanonicalPath()))
				roots.add(new String[] {dir.getAbsolutePath(), relativePath});
		} catch (IOException e) {
		}
	}

	/* What an app saves in Pictures or Recordings lies in Downloads/<app>, and its folder has a link to it. Android
	 * lists such a file once, so the one in Download is left out: these are the files and folders with a link. */
	private static Set<Object> getLinked(List<String[]> roots) {
		Set<Object> linked = new HashSet<>();
		for (String[] root : roots) {
			File[] files = root[1].equals("Download/") ? null : new File(root[0]).listFiles();
			if (files == null)
				continue;
			for (File file : files) {
				try {
					linked.add(Files.readAttributes(file.toPath(), BasicFileAttributes.class).fileKey());
				} catch (IOException e) {
					/* gone, or a link to nothing */
				}
			}
		}
		return linked;
	}

	/* ModernMediaScanner.scanDirectory(): new and changed files are (re)read, rows of files that are gone are
	 * deleted; hidden files and directories with .nomedia are left out */
	private static synchronized void scan(SQLiteDatabase db, boolean again, List<File> folders) {
		Set<String> present = new HashSet<>();
		List<String> playlists = new ArrayList<>();
		db.beginTransaction();
		try {
			List<String[]> roots = getRoots();
			Set<Object> linked = getLinked(roots);
			for (String[] root : roots)
				scanDirectory(db, new File(root[0]), root[1], present, playlists, again, folders, linked);
			scanSystemSounds(db, present);
			List<Long> gone = new ArrayList<>();
			try (Cursor c = db.query("files", new String[] {"_id", "_data"}, null, null, null, null, null)) {
				while (c.moveToNext()) {
					if (!present.contains(c.getString(1)))
						gone.add(c.getLong(0));
				}
			}
			for (long id : gone) {
				db.delete("files", "_id=" + id, null);
				db.delete("audio_playlists_map", "playlist_id=" + id + " OR audio_id=" + id, null);
			}
			for (String path : playlists) {
				try (Cursor c = db.query("files", new String[] {"_id"}, "_data=?", new String[] {path}, null, null, null)) {
					if (c.moveToFirst())
						ATLMediaPlaylists.read(db, c.getLong(0), new File(path));
				}
			}
			db.setTransactionSuccessful();
		} finally {
			db.endTransaction();
		}
	}

	/* the internal volume: the alarm, notification and ringing sounds in /system/media/audio, here ATL's own */
	private static void scanSystemSounds(SQLiteDatabase db, Set<String> present) {
		for (String[] type : new String[][] {{"alarms", "is_alarm"}, {"notifications", "is_notification"}, {"ringtones", "is_ringtone"}}) {
			File[] files = new File(native_system_dir(), "media/audio/" + type[0]).listFiles();
			if (files == null)
				continue;
			for (File file : files) {
				String path = file.getAbsolutePath();
				present.add(path);
				try (Cursor c = db.query("files", new String[] {"_id"}, "_data=? AND _size=" + file.length(), new String[] {path}, null, null, null)) {
					if (c.moveToFirst())
						continue;
				}
				db.delete("files", "_data=?", new String[] {path});
				ContentValues values = new ContentValues();
				values.put("_data", path);
				values.put("_size", file.length());
				values.put("mime_type", "audio/x-wav");
				values.put("media_type", 2);
				values.put("title", extractFileName(file.getName()));
				values.put("artist", MediaStore.UNKNOWN_STRING);
				values.put("album", type[0]);
				values.put("duration", (file.length() - 44) * 1000 / (2 * 22050)); // make_sounds.py
				putPathValues(values, file, "media/audio/" + type[0] + "/");
				values.put("volume_name", MediaStore.VOLUME_INTERNAL);
				values.put(type[1], 1);
				computeAudioKeyValues(values);
				db.insert("files", null, values);
			}
		}
	}

	private static void scanDirectory(SQLiteDatabase db, File dir, String relativePath, Set<String> present, List<String> playlists, boolean again, List<File> folders, Set<Object> linked) {
		File[] files = dir.listFiles();
		if (files == null || new File(dir, ".nomedia").exists())
			return;
		folders.add(dir);
		boolean download = relativePath.startsWith("Download/");
		for (File file : files) {
			if (file.getName().startsWith("."))
				continue;
			if (file.isDirectory()) {
				try {
					if (download && linked.contains(Files.readAttributes(file.toPath(), BasicFileAttributes.class).fileKey()))
						continue;
				} catch (IOException e) {
					continue;
				}
				scanDirectory(db, file, relativePath + file.getName() + "/", present, playlists, again, folders, linked);
				continue;
			}
			BasicFileAttributes attrs;
			try {
				attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
			} catch (IOException e) {
				continue;
			}
			if (!attrs.isRegularFile() || download && linked.contains(attrs.fileKey()))
				continue;
			String path = file.getAbsolutePath();
			present.add(path);
			long dateModified = attrs.lastModifiedTime().toMillis() / 1000;
			try (Cursor c = db.query("files", new String[] {"_id", "_size", "date_modified", "relative_path", "is_pending"}, "_data=?", new String[] {path}, null, null, null)) {
				if (c.moveToFirst()) {
					if (c.getLong(1) == attrs.size() && c.getLong(2) == dateModified && relativePath.equals(c.getString(3)))
						continue;
					if (again && c.getInt(4) != 0) // the app is still writing it
						continue;
					ContentValues values = scanFile(file, relativePath, attrs);
					db.update("files", values, "_id=" + c.getLong(0), null);
					if (values.getAsInteger("media_type") == 4)
						playlists.add(path);
					continue;
				}
			}
			ContentValues values = scanFile(file, relativePath, attrs);
			/* MediaProvider sets it when the scanner first inserts the file; the time the file came is the
			 * nearest to that */
			values.put("date_added", attrs.creationTime().toMillis() / 1000);
			db.insert("files", null, values);
			if (values.getAsInteger("media_type") == 4)
				playlists.add(path);
		}
	}

	/* the values of ModernMediaScanner.scanItemImage/Audio/Video/File() and FileUtils.computeValuesFromData() */
	private static ContentValues scanFile(File file, String relativePath, BasicFileAttributes attrs) {
		ContentValues values = new ContentValues();
		String mimeType = resolveMimeType(file.getName());
		int mediaType = resolveMediaType(mimeType);
		values.put("_data", file.getAbsolutePath());
		values.put("_size", attrs.size());
		values.put("date_modified", attrs.lastModifiedTime().toMillis() / 1000);
		values.put("mime_type", mimeType);
		values.put("media_type", mediaType);
		values.put("is_drm", 0);
		values.put("title", extractFileName(file.getName()));
		putPathValues(values, file, relativePath);
		try {
			switch (mediaType) {
				case 1:
					putImageValues(values, file, attrs);
					break;
				case 2:
					values.put("artist", MediaStore.UNKNOWN_STRING);
					values.put("album", file.getParentFile().getName());
					putAudioTypeValues(values, "/" + relativePath + file.getName());
					putRetrieverValues(values, file, false);
					computeAudioKeyValues(values);
					break;
				case 4:
					values.put("name", extractFileName(file.getName()));
					break;
				case 3:
					values.put("artist", MediaStore.UNKNOWN_STRING);
					values.put("album", file.getParentFile().getName());
					putRetrieverValues(values, file, true);
					break;
			}
		} catch (Exception e) {
			Log.w(TAG, "trouble scanning " + file + ": " + e);
		}
		return values;
	}

	/* MediaProvider scans an item of an app again when the app has closed its file or said that it is complete
	 * (IS_PENDING 0): only then the length of a recording or the size of a picture can be read */
	private void readAgain(long id) {
		SQLiteDatabase db = getDatabase();
		File file;
		String relativePath;
		try (Cursor c = db.query("files", new String[] {"_data", "relative_path"}, "is_pending=0 AND _id=" + id, null, null, null, null)) {
			if (!c.moveToFirst() || c.getString(1) == null)
				return;
			file = new File(c.getString(0));
			relativePath = c.getString(1);
		}
		try {
			ContentValues values = scanFile(file, relativePath, Files.readAttributes(file.toPath(), BasicFileAttributes.class));
			values.remove("is_trashed");
			db.update("files", values, "_id=" + id, null);
			if (values.getAsInteger("media_type") == 4)
				ATLMediaPlaylists.read(db, id, file);
		} catch (IOException e) {
			Log.w(TAG, "trouble reading " + file, e);
		}
	}

	/* who observes the list hears of the app's own changes, too */
	private void changed() {
		Handler watcher = sWatcher;
		if (watcher != null) {
			watcher.removeCallbacks(folderChange);
			watcher.postDelayed(folderChange, 100);
		}
	}

	/* FileUtils.computeValuesFromData() for a file at relativePath of the shared storage */
	private static void putPathValues(ContentValues values, File file, String relativePath) {
		values.put("volume_name", VOLUME);
		values.put("relative_path", relativePath);
		values.put("_display_name", file.getName());
		values.put("is_pending", 0);
		values.put("is_trashed", 0);
		values.put("bucket_id", file.getAbsoluteFile().getParent().toLowerCase(Locale.ROOT).hashCode());
		values.put("bucket_display_name", file.getParentFile().getName());
		/* MediaProvider: isDownload() */
		values.put("is_download", relativePath.startsWith("Download/") ? 1 : 0);
	}

	private static void putImageValues(ContentValues values, File file, BasicFileAttributes attrs) throws IOException {
		ExifInterface exif = new ExifInterface(file.getAbsolutePath());
		int width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0);
		int height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0);
		if (width <= 0 || height <= 0) {
			BitmapFactory.Options options = new BitmapFactory.Options();
			options.inJustDecodeBounds = true;
			BitmapFactory.decodeFile(file.getAbsolutePath(), options);
			width = options.outWidth;
			height = options.outHeight;
		}
		if (width > 0 && height > 0) {
			values.put("width", width);
			values.put("height", height);
			values.put("resolution", width + "×" + height);
		}
		Long dateTaken = parseDateTaken(exif, attrs.lastModifiedTime().toMillis());
		if (dateTaken != null)
			values.put("datetaken", dateTaken);
		switch (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
			case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
			case ExifInterface.ORIENTATION_NORMAL:
				values.put("orientation", 0);
				break;
			case ExifInterface.ORIENTATION_TRANSPOSE:
			case ExifInterface.ORIENTATION_ROTATE_90:
				values.put("orientation", 90);
				break;
			case ExifInterface.ORIENTATION_FLIP_VERTICAL:
			case ExifInterface.ORIENTATION_ROTATE_180:
				values.put("orientation", 180);
				break;
			case ExifInterface.ORIENTATION_TRANSVERSE:
			case ExifInterface.ORIENTATION_ROTATE_270:
				values.put("orientation", 270);
				break;
		}
		putOptional(values, "description", exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION));
	}

	/* ModernMediaScanner.parseOptionalDateTaken() */
	private static Long parseDateTaken(ExifInterface exif, long lastModifiedTime) {
		final long originalTime = exif.getDateTimeOriginal();
		if (originalTime <= 0)
			return null;
		if (exif.hasAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
			return originalTime;
		final long smallestZone = 15 * 60 * 1000;
		final long gpsTime = exif.getGpsDateTime();
		for (long time : new long[] {gpsTime, lastModifiedTime}) {
			if (time > 0) {
				final long offset = time - originalTime;
				if (Math.abs(offset) < 24 * 60 * 60 * 1000) {
					final long rounded = Math.round((float)offset / smallestZone) * smallestZone;
					return originalTime + rounded;
				}
			}
		}
		return null;
	}

	private static final Pattern PATTERN_YEAR = Pattern.compile("([1-9][0-9][0-9][0-9])");

	/* ModernMediaScanner.withRetrieverValues(), parseOptionalTrack() and the video values */
	private static void putRetrieverValues(ContentValues values, File file, boolean video) throws IOException {
		try (MediaMetadataRetriever mmr = new MediaMetadataRetriever()) {
			mmr.setDataSource(file.getAbsolutePath());
			String date = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);
			if (date != null) {
				SimpleDateFormat format = new SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.US);
				format.setTimeZone(TimeZone.getTimeZone("UTC"));
				try {
					long time = format.parse(date).getTime();
					if (time > 0)
						values.put("datetaken", time);
				} catch (ParseException e) {
				}
			}
			putOptional(values, "cd_track_number", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
			putOptional(values, "album", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
			String artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
			putOptional(values, "artist", isPresent(artist) ? artist : mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
			putOptional(values, "author", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR));
			putOptional(values, "composer", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER));
			putOptional(values, "genre", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE));
			putOptional(values, "title", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
			String year = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR);
			Matcher m = year != null ? PATTERN_YEAR.matcher(year) : null;
			if (m != null && m.find())
				values.put("year", Integer.parseInt(m.group(1)));
			putOptional(values, "duration", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
			putOptional(values, "num_tracks", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS));
			putOptional(values, "writer", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_WRITER));
			putOptional(values, "album_artist", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
			putOptional(values, "disc_number", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER));
			putOptional(values, "compilation", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPILATION));
			putOptional(values, "bitrate", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE));
			if (video) {
				String width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
				String height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
				putOptional(values, "width", width);
				putOptional(values, "height", height);
				if (isPresent(width) && isPresent(height))
					values.put("resolution", width + "×" + height);
				putOptional(values, "orientation", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
			} else {
				Integer disc = parseNumerator(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER));
				Integer track = parseNumerator(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
				if (track != null)
					values.put("track", disc != null ? disc * 1000 + track : track);
			}
		}
	}

	/* ModernMediaScanner.parseOptional() */
	private static boolean isPresent(String value) {
		return value != null && value.trim().length() > 0 && !value.equals("-1");
	}

	private static void putOptional(ContentValues values, String column, String value) {
		if (isPresent(value))
			values.put(column, value);
	}

	/* ModernMediaScanner.parseOptionalNumerator() */
	private static Integer parseNumerator(String value) {
		if (!isPresent(value))
			return null;
		int fractionIndex = value.indexOf('/');
		try {
			return Integer.parseInt(fractionIndex != -1 ? value.substring(0, fractionIndex) : value);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/* FileUtils.computeAudioTypeValuesFromData() on the path in the shared storage */
	private static void putAudioTypeValues(ContentValues values, String path) {
		String lowPath = path.toLowerCase(Locale.ROOT);
		boolean anyMatch = false;
		for (String[] type : AUDIO_TYPES) {
			boolean match = lowPath.contains('/' + type[0].toLowerCase(Locale.ROOT) + '/');
			values.put(type[1], match ? 1 : 0);
			anyMatch |= match;
		}
		if (!anyMatch)
			values.put("is_music", 1);
	}

	/* MediaProvider.computeAudioKeyValues(); the IDs hash the key with FNV-1a instead of FarmHash */
	private static void computeAudioKeyValues(ContentValues values) {
		computeAudioKeyValue(values, "title", "title_key", null, 0);
		computeAudioKeyValue(values, "artist", "artist_key", "artist_id", 0);
		computeAudioKeyValue(values, "genre", "genre_key", "genre_id", 0);
		int hashCode = 0;
		String albumArtist = values.getAsString("album_artist");
		if (!TextUtils.isEmpty(albumArtist)) {
			hashCode = albumArtist.hashCode();
		} else {
			String path = values.getAsString("_data");
			if (!TextUtils.isEmpty(path))
				hashCode = path.substring(0, path.lastIndexOf('/')).hashCode();
		}
		computeAudioKeyValue(values, "album", "album_key", "album_id", hashCode);
	}

	private static void computeAudioKeyValue(ContentValues values, String focus, String focusKey, String focusId, int hashValue) {
		values.remove(focusKey);
		if (focusId != null)
			values.remove(focusId);
		String value = values.getAsString(focus);
		if (TextUtils.isEmpty(value))
			return;
		String key = MediaStore.Audio.keyFor(value);
		values.put(focusKey, key);
		if (focusId != null) {
			long hash = 0xcbf29ce484222325L;
			for (byte b : (key + hashValue).getBytes(StandardCharsets.UTF_8)) {
				hash ^= b & 0xff;
				hash *= 0x100000001b3L;
			}
			// Many apps break if we generate negative IDs, so trim off the
			// highest bit to ensure we're always unsigned
			values.put(focusId, hash & ~(1L << 63));
		}
	}

	/* FileUtils.extractFileName(): the display name without extension */
	private static String extractFileName(String name) {
		int lastDot = name.lastIndexOf('.');
		return lastDot != -1 ? name.substring(0, lastDot) : name;
	}

	/* MimeUtils.resolveMimeType() */
	private static String resolveMimeType(String name) {
		int lastDot = name.lastIndexOf('.');
		String mimeType = lastDot != -1 ? MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(lastDot + 1).toLowerCase(Locale.ROOT)) : null;
		return mimeType != null ? mimeType : "application/octet-stream";
	}

	/* MimeUtils.resolveMediaType() */
	private static int resolveMediaType(String mimeType) {
		String type = mimeType.toLowerCase(Locale.ROOT);
		switch (type) {
			case "application/vnd.apple.mpegurl":
			case "application/vnd.ms-wpl":
			case "application/x-extension-smpl":
			case "application/x-mpegurl":
			case "application/xspf+xml":
			case "audio/mpegurl":
			case "audio/x-mpegurl":
			case "audio/x-scpls":
				return 4;
			case "application/lrc":
			case "application/smil+xml":
			case "application/ttml+xml":
			case "application/x-extension-cap":
			case "application/x-extension-srt":
			case "application/x-extension-sub":
			case "application/x-extension-vtt":
			case "application/x-subrip":
			case "text/vtt":
				return 5;
		}
		if (type.startsWith("audio/"))
			return 2;
		if (type.startsWith("video/"))
			return 3;
		if (type.startsWith("image/"))
			return 1;
		/* MimeUtils.isDocumentMimeType(): text, PDF, EPUB and the office formats */
		if (type.startsWith("text/") || type.equals("application/pdf") || type.equals("application/epub+zip")
		    || type.equals("application/msword") || type.equals("application/rtf") || type.startsWith("application/vnd.ms-")
		    || type.startsWith("application/vnd.oasis.opendocument.") || type.startsWith("application/vnd.openxmlformats-officedocument."))
			return 6;
		return 0;
	}

	/* the query of MediaProvider.queryInternal() and getQueryBuilder(): the table or view of the URI with its
	 * standard filters, then the app's selection, grouping, sorting and limit straight on SQLite */
	private static final int STARTUP_TIMEOUT_MILLIS = 300;
	private static boolean sStarted;

	/* On Android the first answer of the media store comes from a process that may have to start first, and a thread of
	 * background priority gets little done while the app starts. Here the answer takes 2 ms; Vanilla Music's scanner
	 * then reports to a service that is not complete yet. So such a thread waits until the main thread is through. */
	private static void letAppStart() {
		if (sStarted || Process.getThreadPriority(Process.myTid()) < Process.THREAD_PRIORITY_BACKGROUND || Looper.myLooper() == Looper.getMainLooper())
			return;
		CountDownLatch idle = new CountDownLatch(1);
		Looper.getMainLooper().getQueue().addIdleHandler(() -> {
			idle.countDown();
			return false;
		});
		new Handler(Looper.getMainLooper()).post(() -> {}); // wakes it if it is idle already
		try {
			idle.await(STARTUP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		sStarted = true;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, Bundle queryArgs, CancellationSignal signal) {
		letAppStart();
		queryArgs = queryArgs != null ? queryArgs : Bundle.EMPTY;
		final int match = MATCHER.match(uri);
		switch (match) {
			case MEDIA_SCANNER: {
				MatrixCursor c = new MatrixCursor(new String[] {"volume"});
				c.addRow(new String[] {null});
				return c;
			}
			case FS_ID: {
				MatrixCursor c = new MatrixCursor(new String[] {"fsid"});
				c.addRow(new Integer[] {-1});
				return c;
			}
			case VERSION: {
				MatrixCursor c = new MatrixCursor(new String[] {"version"});
				c.addRow(new Integer[] {DATABASE_VERSION});
				return c;
			}
		}
		SQLiteQueryBuilder qb = getQueryBuilder(match, uri, queryArgs);
		String sortOrder = queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER);
		if (sortOrder == null && queryArgs.containsKey(ContentResolver.QUERY_ARG_SORT_COLUMNS))
			sortOrder = ContentResolver.createSqlSortClause(queryArgs);
		String groupBy = queryArgs.getString(ContentResolver.QUERY_ARG_SQL_GROUP_BY);
		String[] groupColumns = queryArgs.getStringArray(ContentResolver.QUERY_ARG_GROUP_COLUMNS);
		if (groupColumns != null && groupColumns.length > 0)
			groupBy = TextUtils.join(", ", groupColumns);
		/* DatabaseUtils.resolveLimit() and recoverAbusiveLimit(); "offset, limit" is SQLite's form of LIMIT n OFFSET m
		 * that SQLiteQueryBuilder accepts */
		String limit = queryArgs.getString(ContentResolver.QUERY_ARG_SQL_LIMIT);
		if (queryArgs.containsKey(ContentResolver.QUERY_ARG_LIMIT)) {
			limit = Integer.toString(queryArgs.getInt(ContentResolver.QUERY_ARG_LIMIT));
			if (queryArgs.containsKey(ContentResolver.QUERY_ARG_OFFSET))
				limit = queryArgs.getInt(ContentResolver.QUERY_ARG_OFFSET) + ", " + limit;
		} else if (limit == null) {
			limit = uri.getQueryParameter(MediaStore.PARAM_LIMIT);
		}
		return qb.query(getDatabase(), projection, queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
		                queryArgs.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS), groupBy,
		                queryArgs.getString(ContentResolver.QUERY_ARG_SQL_HAVING), sortOrder, limit, signal);
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
		Bundle queryArgs = new Bundle();
		if (selection != null)
			queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
		if (selectionArgs != null)
			queryArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs);
		if (sortOrder != null)
			queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder);
		return query(uri, projection, queryArgs, null);
	}

	/* MediaProvider.getQueryBuilder() for a query; for writing, the rows of this app only */
	/* the columns of the audio files and of the map; _id is the one of the map, as in AOSP's projection map */
	private String getPlaylistMembersTable() {
		StringBuilder columns = new StringBuilder("m._id AS _id,m.audio_id AS audio_id,m.playlist_id AS playlist_id,m.play_order AS play_order");
		try (Cursor c = getDatabase().rawQuery("SELECT * FROM audio LIMIT 0", null)) {
			for (String name : c.getColumnNames()) {
				if (!name.equals("_id"))
					columns.append(",a.").append(name).append(" AS ").append(name);
			}
		}
		return "(SELECT " + columns + " FROM audio_playlists_map m JOIN audio a ON a._id=m.audio_id)";
	}

	private SQLiteQueryBuilder getQueryBuilder(int match, Uri uri, Bundle queryArgs) {
		SQLiteQueryBuilder qb = new SQLiteQueryBuilder();
		if (uri.getBooleanQueryParameter("distinct", false))
			qb.setDistinct(true);
		int matchPending = queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_DEFAULT);
		int matchTrashed = queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_DEFAULT);
		int matchFavorite = queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_FAVORITE, MediaStore.MATCH_DEFAULT);
		if (MediaStore.getIncludePending(uri))
			matchPending = MediaStore.MATCH_INCLUDE;
		if (matchPending == MediaStore.MATCH_DEFAULT)
			matchPending = MediaStore.MATCH_EXCLUDE;
		if (matchTrashed == MediaStore.MATCH_DEFAULT)
			matchTrashed = MediaStore.MATCH_EXCLUDE;
		if (matchFavorite == MediaStore.MATCH_DEFAULT)
			matchFavorite = MediaStore.MATCH_INCLUDE;
		List<String> segments = uri.getPathSegments();
		String volumeName = segments.isEmpty() ? VOLUME : segments.get(0);
		String includeVolumes = DatabaseUtils.sqlEscapeString(MediaStore.VOLUME_EXTERNAL.equals(volumeName) ? VOLUME : volumeName);
		boolean media = true;
		/* the parts of the WHERE clause, as appendWhereStandalone() puts them */
		List<String> wheres = new ArrayList<>();
		switch (match) {
			case IMAGES_MEDIA_ID:
			case AUDIO_MEDIA_ID:
			case VIDEO_MEDIA_ID:
			case DOWNLOADS_ID:
			case FILES_ID:
				wheres.add("_id=" + Long.parseLong(segments.get(match == FILES_ID || match == DOWNLOADS_ID ? 2 : 3)));
				matchPending = MediaStore.MATCH_INCLUDE;
				matchTrashed = MediaStore.MATCH_INCLUDE;
				break;
		}
		switch (match) {
			case IMAGES_MEDIA_ID:
			case IMAGES_MEDIA:
				qb.setTables("images");
				break;
			case AUDIO_MEDIA_ID:
			case AUDIO_MEDIA:
				qb.setTables("audio");
				break;
			case VIDEO_MEDIA_ID:
			case VIDEO_MEDIA:
				qb.setTables("video");
				break;
			case DOWNLOADS_ID:
			case DOWNLOADS:
				qb.setTables("downloads");
				break;
			case FILES_ID:
			case FILES:
				qb.setTables("files");
				break;
			case AUDIO_GENRES_ID_MEMBERS:
				wheres.add("genre_id=" + Long.parseLong(segments.get(3)));
				// fall-through
			case AUDIO_GENRES_ALL_MEMBERS:
				/* AOSP maps the column AUDIO_ID of the members to _id */
				qb.setTables("(SELECT *, _id AS audio_id FROM audio)");
				break;
			default:
				media = false;
				switch (match) {
					case IMAGES_THUMBNAILS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case IMAGES_THUMBNAILS:
						qb.setTables("thumbnails");
						break;
					case VIDEO_THUMBNAILS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case VIDEO_THUMBNAILS:
						qb.setTables("videothumbnails");
						break;
					case AUDIO_MEDIA_ID_GENRES_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(5)));
						// fall-through
					case AUDIO_MEDIA_ID_GENRES:
						wheres.add("_id IN (SELECT genre_id FROM audio WHERE _id=" + Long.parseLong(segments.get(3)) + ")");
						qb.setTables("audio_genres");
						break;
					case AUDIO_GENRES_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case AUDIO_GENRES:
						qb.setTables("audio_genres");
						break;
					case AUDIO_PLAYLISTS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case AUDIO_PLAYLISTS:
						qb.setTables("audio_playlists");
						wheres.add("volume_name IN (" + includeVolumes + ")");
						break;
					case AUDIO_PLAYLISTS_ID_MEMBERS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(5)));
						// fall-through
					case AUDIO_PLAYLISTS_ID_MEMBERS:
						wheres.add("playlist_id=" + Long.parseLong(segments.get(3)));
						qb.setTables(getPlaylistMembersTable());
						break;
					case AUDIO_ARTISTS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case AUDIO_ARTISTS:
						qb.setTables("audio_artists");
						break;
					case AUDIO_ARTISTS_ID_ALBUMS:
						wheres.add("artist_id=" + Long.parseLong(segments.get(3)));
						qb.setTables("audio_artists_albums");
						break;
					case AUDIO_ALBUMART_ID:
						wheres.add("album_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case AUDIO_ALBUMART:
						qb.setTables("album_art");
						break;
					case AUDIO_ALBUMS_ID:
						wheres.add("_id=" + Long.parseLong(segments.get(3)));
						// fall-through
					case AUDIO_ALBUMS:
						qb.setTables("audio_albums");
						break;
					default:
						throw new UnsupportedOperationException("Unknown or unsupported URL: " + uri.toString());
				}
		}
		if (media) {
			appendMatch(wheres, "is_pending", matchPending);
			appendMatch(wheres, "is_trashed", matchTrashed);
			appendMatch(wheres, "is_favorite", matchFavorite);
			wheres.add("volume_name IN (" + includeVolumes + ")");
		}
		if (!wheres.isEmpty())
			qb.appendWhere("(" + TextUtils.join(") AND (", wheres) + ")");
		return qb;
	}

	/* MediaProvider.appendWhereStandaloneMatch() */
	private static void appendMatch(List<String> wheres, String column, int match) {
		switch (match) {
			case MediaStore.MATCH_EXCLUDE:
				wheres.add(column + "=0");
				break;
			case MediaStore.MATCH_ONLY:
				wheres.add(column + "=1");
				break;
		}
	}

	/* the row of an item URI, or null */
	private Cursor queryItem(Uri uri, String[] projection) {
		Bundle args = new Bundle();
		args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
		args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
		Cursor c = query(uri, projection, args, null);
		if (c.moveToFirst())
			return c;
		c.close();
		return null;
	}

	@Override
	public String getType(Uri uri) {
		final int match = MATCHER.match(uri);
		switch (match) {
			case IMAGES_MEDIA_ID:
			case AUDIO_MEDIA_ID:
			case VIDEO_MEDIA_ID:
			case DOWNLOADS_ID:
			case FILES_ID:
				try (Cursor c = queryItem(uri, new String[] {"mime_type"})) {
					return c != null ? c.getString(0) : null;
				}
			case AUDIO_ALBUMART_ID:
			case AUDIO_ALBUMART_FILE_ID:
				return "image/jpeg";
			case IMAGES_MEDIA:
				return MediaStore.Images.Media.CONTENT_TYPE;
			case AUDIO_MEDIA:
				return MediaStore.Audio.Media.CONTENT_TYPE;
			case VIDEO_MEDIA:
				return MediaStore.Video.Media.CONTENT_TYPE;
			case DOWNLOADS:
				return MediaStore.Downloads.CONTENT_TYPE;
			case AUDIO_ARTISTS:
				return MediaStore.Audio.Artists.CONTENT_TYPE;
			case AUDIO_ARTISTS_ID:
				return MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE;
			case AUDIO_ALBUMS:
				return MediaStore.Audio.Albums.CONTENT_TYPE;
			case AUDIO_ALBUMS_ID:
				return MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE;
			case AUDIO_GENRES:
				return MediaStore.Audio.Genres.CONTENT_TYPE;
			case AUDIO_GENRES_ID:
				return MediaStore.Audio.Genres.ENTRY_CONTENT_TYPE;
			case AUDIO_PLAYLISTS:
				return MediaStore.Audio.Playlists.CONTENT_TYPE;
			case AUDIO_PLAYLISTS_ID:
				return MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE;
		}
		return null;
	}

	/* the file of an item; writing only to the items this app inserted, which are read again when the file is
	 * closed (MediaProvider's onOpenFileClose() scans it); album art as the picture embedded in a song */
	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		final int match = MATCHER.match(uri);
		if (match == AUDIO_ALBUMART_ID || match == AUDIO_ALBUMART_FILE_ID)
			return openAlbumArt(uri, match);
		if (match != IMAGES_MEDIA_ID && match != AUDIO_MEDIA_ID && match != VIDEO_MEDIA_ID && match != DOWNLOADS_ID && match != FILES_ID)
			throw new FileNotFoundException("No file for " + uri);
		String path;
		String owner;
		long id;
		try (Cursor c = queryItem(uri, new String[] {"_data", "owner_package_name", "_id"})) {
			if (c == null)
				throw new FileNotFoundException("No item at " + uri);
			path = c.getString(0);
			owner = c.getString(1);
			id = c.getLong(2);
		}
		int modeBits = ParcelFileDescriptor.parseMode(mode);
		if ((modeBits & ParcelFileDescriptor.MODE_READ_ONLY) == modeBits)
			return ParcelFileDescriptor.open(new File(path), modeBits);
		if (!packageName().equals(owner))
			throw new SecurityException(packageName() + " has no access to " + uri);
		final File file = new File(path);
		try {
			return ParcelFileDescriptor.open(file, modeBits, getHandler(), e -> {
				ContentValues values = new ContentValues();
				values.put("_size", file.length());
				values.put("date_modified", file.lastModified() / 1000);
				getDatabase().update("files", values, "_id=" + id, null);
				readAgain(id);
				changed();
			});
		} catch (FileNotFoundException e) {
			throw e;
		} catch (IOException e) {
			throw new FileNotFoundException(e.toString());
		}
	}

	/* AOSP MediaProvider: a picture of videos and audio files for ContentResolver.loadThumbnail(). Kept in the app's
	 * cache folder until the file changes. Images are opened as they are; loadThumbnail() makes them smaller */
	@Override
	public android.content.res.AssetFileDescriptor openTypedAssetFile(Uri uri, String mimeTypeFilter, Bundle opts, CancellationSignal signal) throws FileNotFoundException {
		final int match = MATCHER.match(uri);
		final boolean wantsThumbnail = opts != null && opts.containsKey(ContentResolver.EXTRA_SIZE) && mimeTypeFilter != null && mimeTypeFilter.startsWith("image/");
		if (!wantsThumbnail || (match != VIDEO_MEDIA_ID && match != AUDIO_MEDIA_ID && match != DOWNLOADS_ID && match != FILES_ID))
			return super.openTypedAssetFile(uri, mimeTypeFilter, opts, signal);
		final String type = getType(uri);
		final boolean video = type != null && type.startsWith("video/");
		if (!video && (type == null || !type.startsWith("audio/")))
			return super.openTypedAssetFile(uri, mimeTypeFilter, opts, signal);
		File file;
		long id;
		try (Cursor c = queryItem(uri, new String[] {"_data", "_id"})) {
			if (c == null)
				throw new FileNotFoundException("No item at " + uri);
			file = new File(c.getString(0));
			id = c.getLong(1);
		}
		final android.graphics.Point point = opts.getParcelable(ContentResolver.EXTRA_SIZE);
		final android.util.Size size = new android.util.Size(point.x, point.y);
		final File dir = new File(getContext().getCacheDir(), "atl_thumbnails");
		final File thumbnail = new File(dir, id + "-" + file.lastModified() + "-" + file.length() + "-" + size + ".jpg");
		try {
			if (!thumbnail.exists()) {
				android.graphics.Bitmap bitmap = video ? android.media.ThumbnailUtils.createVideoThumbnail(file, size, signal)
				                                       : android.media.ThumbnailUtils.createAudioThumbnail(file, size, signal);
				dir.mkdirs();
				File part = File.createTempFile("part", null, dir);
				try (FileOutputStream out = new FileOutputStream(part)) {
					bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out);
				}
				if (!part.renameTo(thumbnail))
					throw new IOException("Cannot store " + thumbnail);
			}
			ParcelFileDescriptor fd = ParcelFileDescriptor.open(thumbnail, ParcelFileDescriptor.MODE_READ_ONLY);
			return new android.content.res.AssetFileDescriptor(fd, 0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH);
		} catch (IOException e) {
			FileNotFoundException notFound = new FileNotFoundException(e.toString());
			notFound.initCause(e);
			throw notFound;
		}
	}

	private static Handler handler;

	private static synchronized Handler getHandler() {
		if (handler == null) {
			HandlerThread thread = new HandlerThread(TAG);
			thread.start();
			handler = new Handler(thread.getLooper());
		}
		return handler;
	}

	private ParcelFileDescriptor openAlbumArt(Uri uri, int match) throws FileNotFoundException {
		long id = Long.parseLong(uri.getPathSegments().get(3));
		String where = match == AUDIO_ALBUMART_ID ? "album_id=" + id : "_id=" + id;
		List<String> paths = new ArrayList<>();
		try (Cursor c = getDatabase().query("audio", new String[] {"_data"}, where + " AND is_pending=0 AND is_trashed=0", null, null, null, "_id")) {
			while (c.moveToNext())
				paths.add(c.getString(0));
		}
		for (String path : paths) {
			byte[] picture;
			try (MediaMetadataRetriever mmr = new MediaMetadataRetriever()) {
				mmr.setDataSource(path);
				picture = mmr.getEmbeddedPicture();
			} catch (Exception e) {
				continue;
			}
			if (picture == null)
				continue;
			try {
				File file = File.createTempFile("albumart", null, new File(ATLLoadedApp.getPrimaryApplication().getApplication().getDataDir(), "atl_media"));
				try (FileOutputStream out = new FileOutputStream(file)) {
					out.write(picture);
				}
				ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
				file.delete();
				return fd;
			} catch (IOException e) {
				throw new FileNotFoundException(e.toString());
			}
		}
		throw new FileNotFoundException("No album art found for " + uri);
	}

	/* MediaProvider.insertFile() for a new item: the file is created in the standard directory of ATL's external
	 * storage, from where it goes to the app's folder in the user's Download folder (saved_files.c). A folder of the
	 * user's in Music, Pictures, ... is not written to: the file is put beside it */
	@Override
	public Uri insert(Uri uri, ContentValues initialValues) {
		final int match = MATCHER.match(uri);
		String defaultDir;
		if (match == AUDIO_PLAYLISTS_ID_MEMBERS) {
			long id = isOwnPlaylist(uri) ? ATLMediaPlaylists.add(getDatabase(), Long.parseLong(uri.getPathSegments().get(3)), initialValues.getAsLong("audio_id"),
			                                                     initialValues.getAsInteger("play_order"))
			                             : -1;
			return id != -1 ? ContentUris.withAppendedId(uri, id) : null;
		}
		switch (match) {
			case IMAGES_MEDIA:
				defaultDir = "Pictures";
				break;
			case AUDIO_MEDIA:
				defaultDir = "Music";
				break;
			case AUDIO_PLAYLISTS:
				defaultDir = "Music";
				break;
			case VIDEO_MEDIA:
				defaultDir = "Movies";
				break;
			case DOWNLOADS:
				defaultDir = "Download";
				break;
			case FILES:
				defaultDir = null;
				break;
			default:
				throw new UnsupportedOperationException("Invalid URI " + uri);
		}
		ContentValues values = new ContentValues(initialValues);
		for (String column : new String[] {"_id", "_data", "volume_name", "owner_package_name", "media_type", "bucket_id",
		                                   "bucket_display_name", "is_download", "date_added", "date_modified", "_size"})
			values.remove(column);
		String displayName = values.getAsString("_display_name");
		String mimeType = values.getAsString("mime_type");
		if (match == AUDIO_PLAYLISTS) {
			/* the name of a playlist is the one of its file; others than M3U are not written here */
			if (!TextUtils.isEmpty(values.getAsString("name")))
				displayName = values.getAsString("name").replace('/', '_');
			displayName = (TextUtils.isEmpty(displayName) ? String.valueOf(System.currentTimeMillis()) : displayName) + ".m3u";
			mimeType = "audio/x-mpegurl";
		}
		if (TextUtils.isEmpty(displayName))
			displayName = String.valueOf(System.currentTimeMillis());
		/* MediaProvider.ensureFileColumns(): the extension of the MIME type, else the type of the extension */
		if (mimeType == null) {
			mimeType = resolveMimeType(displayName);
		} else if (match == AUDIO_PLAYLISTS) {
			// has its extension
		} else if (displayName.indexOf('.') == -1 || !mimeType.equalsIgnoreCase(resolveMimeType(displayName))) {
			String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
			if (extension != null)
				displayName = displayName + "." + extension;
		}
		int mediaType = resolveMediaType(mimeType);
		if (defaultDir == null)
			defaultDir = mediaType == 1 ? "Pictures" : mediaType == 2 ? "Music"
			                                     : mediaType == 3     ? "Movies"
			                                                          : "Download";
		String relativePath = values.getAsString("relative_path");
		if (TextUtils.isEmpty(relativePath))
			relativePath = defaultDir + "/";
		if (!relativePath.endsWith("/"))
			relativePath += "/";

		File external = Environment.getExternalStorageDirectory();
		File dir = new File(external, relativePath);
		File file;
		try {
			/* one of the user's folders, e.g. Pictures/Screenshots */
			if (dir.exists() && !dir.canWrite())
				relativePath = relativePath.substring(0, relativePath.indexOf('/') + 1);
			dir = new File(external, relativePath);
			/* where the links to the user's folders lead is not seen here: saved_files.c, realpath() */
			if (!(dir.getCanonicalPath() + "/").startsWith(external.getCanonicalPath() + "/") || relativePath.contains("../")) {
				Log.w(TAG, "insert " + uri + ": " + relativePath + " is not in the app's storage, not written");
				return null;
			}
			dir.mkdirs();
			file = new File(dir, displayName);
			/* FileUtils.buildUniqueFile() */
			String name = extractFileName(displayName);
			String extension = displayName.substring(name.length());
			for (int n = 1; !file.createNewFile(); n++)
				file = new File(dir, name + " (" + n + ")" + extension);
		} catch (IOException e) {
			Log.w(TAG, "insert " + uri + ": " + e);
			return null;
		}

		long now = System.currentTimeMillis() / 1000;
		values.put("_data", file.getAbsolutePath());
		values.put("_size", 0);
		values.put("date_added", now);
		values.put("date_modified", now);
		values.put("mime_type", mimeType);
		values.put("media_type", mediaType);
		values.put("owner_package_name", packageName());
		if (!values.containsKey("title"))
			values.put("title", extractFileName(file.getName()));
		Integer pending = values.getAsInteger("is_pending");
		putPathValues(values, file, relativePath);
		values.put("is_pending", pending != null ? pending : 0);
		if (mediaType == 4)
			values.put("name", extractFileName(file.getName()));
		if (mediaType == 2) {
			putAudioTypeValues(values, "/" + relativePath + file.getName());
			computeAudioKeyValues(values);
		}
		/* the index may have found the new file already */
		long id = getDatabase().insertWithOnConflict("files", null, values, SQLiteDatabase.CONFLICT_REPLACE);
		changed();
		String volumeName = uri.getPathSegments().get(0);
		switch (match) {
			case FILES:
				return MediaStore.Files.getContentUri(volumeName, id);
			default:
				return ContentUris.withAppendedId(uri, id);
		}
	}

	/* the playlist of a URI of its members was made by this app */
	private boolean isOwnPlaylist(Uri uri) {
		try (Cursor c = getDatabase().query("audio_playlists", new String[] {"_id"}, "_id=" + Long.parseLong(uri.getPathSegments().get(3)) + " AND owner_package_name=?",
		                                    new String[] {packageName()}, null, null, null)) {
			return c.moveToFirst();
		}
	}

	/* the rows of this app that the URI and selection name (MediaProvider's write access: other items are not
	 * matched) */
	private Cursor queryOwn(Uri uri, String selection, String[] selectionArgs) {
		Bundle args = new Bundle();
		args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
		args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
		String own = "owner_package_name=" + DatabaseUtils.sqlEscapeString(packageName());
		args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection != null ? "(" + selection + ") AND " + own : own);
		args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs);
		return query(uri, new String[] {"_id", "_data"}, args, null);
	}

	/* the app's own items; the file is read again for its size and time (as the scan after IS_PENDING=0),
	 * moving it by _display_name or relative_path is not supported */
	@Override
	public int update(Uri uri, ContentValues initialValues, String selection, String[] selectionArgs) {
		int match = MATCHER.match(uri);
		if (match == AUDIO_PLAYLISTS_ID_MEMBERS || match == AUDIO_PLAYLISTS_ID_MEMBERS_ID) {
			/* Members.moveItem() names the place in the list instead of the member's id */
			Integer to = initialValues.getAsInteger("play_order");
			if (to == null || !isOwnPlaylist(uri))
				return 0;
			long playlistId = Long.parseLong(uri.getPathSegments().get(3));
			if (uri.getBooleanQueryParameter("move", false))
				return ATLMediaPlaylists.move(getDatabase(), playlistId, Integer.parseInt(uri.getPathSegments().get(5)), to);
			int from;
			try (Cursor c = query(uri, new String[] {"play_order"}, selection, selectionArgs, null)) {
				if (!c.moveToFirst())
					return 0;
				from = c.getInt(0);
			}
			return ATLMediaPlaylists.move(getDatabase(), playlistId, from - 1, to - 1);
		}
		ContentValues values = new ContentValues(initialValues);
		for (String column : new String[] {"_id", "_data", "volume_name", "owner_package_name", "media_type", "_display_name",
		                                   "relative_path", "bucket_id", "bucket_display_name", "is_download", "_size"})
			values.remove(column);
		int count = 0;
		try (Cursor c = queryOwn(uri, selection, selectionArgs)) {
			while (c.moveToNext()) {
				File file = new File(c.getString(1));
				String name = values.getAsString("name");
				if ((match == AUDIO_PLAYLISTS || match == AUDIO_PLAYLISTS_ID) && !TextUtils.isEmpty(name)) {
					/* a playlist's name is the one of its file */
					String old = file.getName();
					File renamed = new File(file.getParentFile(), name.replace('/', '_') + old.substring(extractFileName(old).length()));
					if (!renamed.exists() && file.renameTo(renamed)) {
						file = renamed;
						values.put("_data", file.getAbsolutePath());
						values.put("_display_name", file.getName());
						values.put("title", extractFileName(file.getName()));
					}
				}
				values.put("_size", file.length());
				values.put("date_modified", file.lastModified() / 1000);
				count += getDatabase().update("files", values, "_id=" + c.getLong(0), null);
				Integer pending = values.getAsInteger("is_pending");
				if (pending != null && pending == 0)
					readAgain(c.getLong(0));
			}
		}
		if (count > 0)
			changed();
		return count;
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		int count = 0;
		int match = MATCHER.match(uri);
		if (match == AUDIO_PLAYLISTS_ID_MEMBERS || match == AUDIO_PLAYLISTS_ID_MEMBERS_ID) {
			if (!isOwnPlaylist(uri))
				return 0;
			List<Integer> playOrders = new ArrayList<>();
			try (Cursor c = query(uri, new String[] {"play_order"}, selection, selectionArgs, null)) {
				while (c.moveToNext())
					playOrders.add(c.getInt(0));
			}
			return ATLMediaPlaylists.remove(getDatabase(), Long.parseLong(uri.getPathSegments().get(3)), playOrders);
		}
		try (Cursor c = queryOwn(uri, selection, selectionArgs)) {
			while (c.moveToNext()) {
				new File(c.getString(1)).delete();
				count += getDatabase().delete("files", "_id=" + c.getLong(0), null);
				getDatabase().delete("audio_playlists_map", "playlist_id=" + c.getLong(0) + " OR audio_id=" + c.getLong(0), null);
			}
		}
		if (count > 0)
			changed();
		return count;
	}

	private static native void native_update_links();
	private static native String native_system_dir();
	private static native String native_user_folder(String name);

	/* ModernMediaScanner.scanFile(): the file's item, in the collection of its type; null if it has none, as a hidden one */
	private Uri scanFile(File file) {
		SQLiteDatabase db = getDatabase();
		scan(db, true, new ArrayList<>());
		String path = file.getPath();
		try { // the paths of the index are those that the app sees: /sdcard is a link to them
			String external = Environment.getExternalStorageDirectory().getPath();
			String root = new File(external).getCanonicalPath() + "/", real = file.getCanonicalPath();
			if (real.startsWith(root))
				path = external + "/" + real.substring(root.length());
		} catch (IOException e) {
		}
		try (Cursor c = db.query("files", new String[] {"_id", "media_type"}, "_data=? OR _data=?", new String[] {file.getPath(), path}, null, null, null)) {
			if (!c.moveToFirst())
				return null;
			Uri collection;
			switch (c.getInt(1)) {
				case 1:
					collection = MediaStore.Images.Media.getContentUri(VOLUME);
					break;
				case 2:
					collection = MediaStore.Audio.Media.getContentUri(VOLUME);
					break;
				case 3:
					collection = MediaStore.Video.Media.getContentUri(VOLUME);
					break;
				default:
					collection = MediaStore.Files.getContentUri(VOLUME);
			}
			return android.content.ContentUris.withAppendedId(collection, c.getLong(0));
		}
	}

	/* AOSP MediaProvider.call() */
	@Override
	public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
		android.os.Bundle result = new android.os.Bundle();
		switch (method) {
			case android.provider.MediaStore.GET_VERSION_CALL:
				result.putString(android.content.Intent.EXTRA_TEXT, DATABASE_VERSION + ":" + getMetadata("uuid"));
				return result;
			case android.provider.MediaStore.GET_GENERATION_CALL:
				result.putLong(android.content.Intent.EXTRA_INDEX, Long.parseLong(getMetadata("generation")));
				return result;
			case android.provider.MediaStore.SCAN_FILE_CALL:
				result.putParcelable(android.content.Intent.EXTRA_STREAM, scanFile(new File(arg)));
				return result;
			case android.provider.MediaStore.CREATE_WRITE_REQUEST_CALL:
			case android.provider.MediaStore.CREATE_DELETE_REQUEST_CALL:
			case android.provider.MediaStore.CREATE_TRASH_REQUEST_CALL:
			case android.provider.MediaStore.CREATE_FAVORITE_REQUEST_CALL:
				result.putParcelable(android.provider.MediaStore.EXTRA_RESULT, createRequest(method, extras));
				return result;
			default:
				return super.call(method, arg, extras);
		}
	}

	/* AOSP MediaProvider.createRequest() and PermissionActivity: the user is asked before the app's change. An app can
	 * change what it made itself; the user's other files are read-only for apps here, and the question says so */
	private android.app.PendingIntent createRequest(String method, android.os.Bundle extras) {
		final android.content.ClipData items = extras.getParcelable(android.provider.MediaStore.EXTRA_CLIP_DATA);
		final ContentValues values = extras.getParcelable(android.provider.MediaStore.EXTRA_CONTENT_VALUES);
		return android.app.PendingIntent.forPrompt((activity, result) -> {
			List<Long> ids = new ArrayList<>();
			StringBuilder names = new StringBuilder(), others = new StringBuilder();
			List<File> files = new ArrayList<>();
			for (int i = 0; i < items.getItemCount(); i++) {
				try (Cursor c = queryItem(items.getItemAt(i).getUri(), new String[] {"_id", "_data", "owner_package_name", "_display_name"})) {
					if (c == null) // gone already
						continue;
					ids.add(c.getLong(0));
					files.add(new File(c.getString(1)));
					(packageName().equals(c.getString(2)) ? names : others).append(c.getString(3)).append('\n');
				}
			}
			android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(activity)
			                                             .setTitle(getContext().getApplicationInfo().loadLabel(getContext().getPackageManager()))
			                                             .setOnCancelListener(d -> result.onResult(android.app.Activity.RESULT_CANCELED, null));
			/* a mark in the index alone, the files stay as they are */
			boolean favorite = method.equals(android.provider.MediaStore.CREATE_FAVORITE_REQUEST_CALL);
			if (others.length() > 0 && !favorite) {
				dialog.setMessage("This app can read these files of yours, but not change or delete them:\n\n" + others)
				    .setPositiveButton(android.R.string.ok, (d, which) -> d.cancel())
				    .show();
				return;
			}
			if (favorite || method.equals(android.provider.MediaStore.CREATE_WRITE_REQUEST_CALL)) {
				if (favorite)
					for (long id : ids)
						getDatabase().update("files", values, "_id=" + id, null);
				result.onResult(android.app.Activity.RESULT_OK, null);
				return;
			}
			boolean trash = method.equals(android.provider.MediaStore.CREATE_TRASH_REQUEST_CALL);
			boolean restore = trash && values.getAsInteger("is_trashed") == 0;
			dialog.setMessage((restore ? "Restore?" : trash ? "Move to the trash?" : "Delete?") + "\n\n" + names)
			    .setNegativeButton(android.R.string.cancel, (d, which) -> d.cancel())
			    .setPositiveButton(android.R.string.ok, (d, which) -> {
				    for (int i = 0; i < ids.size(); i++) {
					    if (trash) {
						    getDatabase().update("files", values, "_id=" + ids.get(i), null);
					    } else {
						    files.get(i).delete();
						    getDatabase().delete("files", "_id=" + ids.get(i), null);
					    }
				    }
				    result.onResult(android.app.Activity.RESULT_OK, null);
			    })
			    .show();
		});
	}
}
