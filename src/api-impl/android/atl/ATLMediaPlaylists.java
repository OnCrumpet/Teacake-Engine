package android.atl;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/* The members of MediaStore's playlists (MediaStore.Audio.Playlists.Members), after MediaProvider's
 * resolvePlaylistMembers(), addPlaylistMembers(), movePlaylistMembers() and removePlaylistMembers() with
 * playlist/M3uPlaylistPersister: a playlist is an M3U file, and the table audio_playlists_map holds what it
 * lists of the audio files that the index knows. */
class ATLMediaPlaylists {
	private static final String TAG = "ATLMediaProvider";

	private static boolean isM3u(File file) {
		String name = file.getName().toLowerCase(Locale.ROOT);
		return name.endsWith(".m3u") || name.endsWith(".m3u8");
	}

	/* the file was read: its members, once all audio files are in the index */
	static void read(SQLiteDatabase db, long playlistId, File file) {
		if (!isM3u(file))
			return;
		List<Long> members = new ArrayList<>();
		try {
			byte[] bytes = Files.readAllBytes(file.toPath());
			String text = new String(bytes, StandardCharsets.UTF_8);
			if (text.indexOf('\ufffd') != -1) // the older form of the format
				text = new String(bytes, Charset.forName("ISO-8859-1"));
			for (String line : text.split("[\r\n]+")) {
				line = line.trim();
				if (line.isEmpty() || line.startsWith("#") || line.indexOf('\0') != -1)
					continue;
				line = line.replace('\\', '/');
				File member = line.startsWith("/") ? new File(line) : new File(file.getParentFile(), line);
				try (Cursor c = db.rawQuery("SELECT _id FROM audio WHERE _data=?", new String[] {member.toPath().normalize().toString()})) {
					if (c.moveToFirst())
						members.add(c.getLong(0));
				}
			}
		} catch (IOException | RuntimeException e) {
			Log.w(TAG, "playlist " + file + ": " + e);
			return;
		}
		store(db, playlistId, members);
	}

	private static List<Long> members(SQLiteDatabase db, long playlistId) {
		List<Long> members = new ArrayList<>();
		try (Cursor c = db.rawQuery("SELECT audio_id FROM audio_playlists_map WHERE playlist_id=" + playlistId + " ORDER BY play_order", null)) {
			while (c.moveToNext())
				members.add(c.getLong(0));
		}
		return members;
	}

	private static void store(SQLiteDatabase db, long playlistId, List<Long> members) {
		db.beginTransaction();
		try {
			db.delete("audio_playlists_map", "playlist_id=" + playlistId, null);
			for (int i = 0; i < members.size(); i++) {
				ContentValues values = new ContentValues();
				values.put("playlist_id", playlistId);
				values.put("audio_id", members.get(i));
				values.put("play_order", i + 1);
				db.insert("audio_playlists_map", null, values);
			}
			db.setTransactionSuccessful();
		} finally {
			db.endTransaction();
		}
	}

	/* the members as the file has them (relative to its folder) */
	private static void write(SQLiteDatabase db, long playlistId) {
		File file;
		try (Cursor c = db.rawQuery("SELECT _data FROM files WHERE _id=" + playlistId, null)) {
			if (!c.moveToFirst())
				return;
			file = new File(c.getString(0));
		}
		if (!isM3u(file))
			return;
		StringBuilder text = new StringBuilder("#EXTM3U\n");
		try (Cursor c = db.rawQuery("SELECT a._data FROM audio_playlists_map m JOIN audio a ON a._id=m.audio_id WHERE m.playlist_id="
		                                + playlistId + " ORDER BY m.play_order", null)) {
			while (c.moveToNext())
				text.append(file.getParentFile().toPath().relativize(new File(c.getString(0)).toPath())).append('\n');
		}
		try {
			Files.write(file.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			Log.w(TAG, "playlist " + file + ": " + e);
		}
		ContentValues values = new ContentValues();
		values.put("_size", file.length());
		values.put("date_modified", file.lastModified() / 1000);
		db.update("files", values, "_id=" + playlistId, null);
	}

	/* the place in the list that a PLAY_ORDER (from 1) means, the end for none */
	private static int index(Integer playOrder, int size) {
		return playOrder == null ? size : Math.max(0, Math.min(playOrder - 1, size));
	}

	/* the id of the new member in the map, -1 if there is no such audio file */
	static synchronized long add(SQLiteDatabase db, long playlistId, Long audioId, Integer playOrder) {
		if (audioId == null)
			return -1;
		try (Cursor c = db.rawQuery("SELECT _id FROM audio WHERE _id=" + audioId, null)) {
			if (!c.moveToFirst())
				return -1;
		}
		List<Long> members = members(db, playlistId);
		int index = index(playOrder, members.size());
		members.add(index, audioId);
		store(db, playlistId, members);
		write(db, playlistId);
		try (Cursor c = db.rawQuery("SELECT _id FROM audio_playlists_map WHERE playlist_id=" + playlistId + " AND play_order=" + (index + 1), null)) {
			return c.moveToFirst() ? c.getLong(0) : -1;
		}
	}

	/* from and to: positions from 0, see Playlists.Members.moveItem() */
	static synchronized int move(SQLiteDatabase db, long playlistId, int from, int to) {
		List<Long> members = members(db, playlistId);
		if (from < 0 || from >= members.size())
			return 0;
		long moved = members.remove(from);
		members.add(Math.max(0, Math.min(to, members.size())), moved);
		store(db, playlistId, members);
		write(db, playlistId);
		return 1;
	}

	/* playOrders: the PLAY_ORDER of the members to take out */
	static synchronized int remove(SQLiteDatabase db, long playlistId, List<Integer> playOrders) {
		List<Long> members = members(db, playlistId);
		List<Long> left = new ArrayList<>();
		for (int i = 0; i < members.size(); i++) {
			if (!playOrders.contains(i + 1))
				left.add(members.get(i));
		}
		if (left.size() == members.size())
			return 0;
		store(db, playlistId, left);
		write(db, playlistId);
		return members.size() - left.size();
	}
}
