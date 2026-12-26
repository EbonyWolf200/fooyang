package org.fooyin.mobile;

import android.content.*;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.util.*;
import org.json.*;

final class LibraryStore {
  final Context ctx;
  final SharedPreferences prefs;

  LibraryStore(Context c) {
    ctx = c.getApplicationContext();
    prefs = ctx.getSharedPreferences("fooyin_mobile", Context.MODE_PRIVATE);
  }

  interface ScanProgress {
    void update(String volume, int checked, int total, int found);
    void unavailable();
  }

  ArrayList<Track> scan() { return scan(null, null); }

  String musicScopeKey() {
    return prefs.getBoolean("all_audio", false) + ":"
        + (prefs.getBoolean(MusicSources.ONLY, false) ? prefs.getString(MusicSources.SAVED, "") : "*");
  }

  ArrayList<Track> scan(CancellationSignal cancel, ScanProgress progress) {
    LinkedHashMap<String, Track> found = new LinkedHashMap<>();
    String where = prefs.getBoolean("all_audio", false) ? null : "is_music != 0";
    boolean limited = prefs.getBoolean(MusicSources.ONLY, false);
    List<MusicSources.Root> roots = limited ? MusicSources.read(prefs.getString(MusicSources.SAVED, "")) : null;
    for (String volume : MediaStore.getExternalVolumeNames(ctx)) {
      if (limited && !MusicSources.includesVolume(roots, volume)) continue;
      scanVolume(MediaStore.Audio.Media.getContentUri(volume), found, volume, where, roots, cancel, progress);
    }
    if (cancel != null) cancel.throwIfCanceled();
    if (!limited) {
      if (progress != null) progress.update("Checking imported files", 0, 0, found.size());
      for (Track t : readTracks("imports")) found.putIfAbsent(t.uri, t);
    }
    return new ArrayList<>(found.values());
  }

  private void scanVolume(Uri root, Map<String, Track> found, String volumeKey, String where,
      List<MusicSources.Root> roots, CancellationSignal cancel, ScanProgress progress) {
    String volume = "external_primary".equals(volumeKey) ? "Internal storage" : volumeKey;
    String progressVolume = "Internal storage".equals(volume) || "Storage".equals(volume)
        ? volume : "Removable storage";
    if (progress != null) progress.update(progressVolume, 0, 0, found.size());
    try (Cursor c = ctx.getContentResolver().query(root, null, where, null, null, cancel)) {
      if (c == null) {
        if (progress != null) progress.unavailable();
        return;
      }
      int count = progress == null ? 0 : c.getCount(), checked = 0;
      if (progress != null) progress.update(progressVolume, 0, count, found.size());
      while (c.moveToNext()) {
        if (progress != null) checked++;
        if (cancel != null && (checked & 31) == 1) cancel.throwIfCanceled();
        long id = num(c, "_id");
        String rel = str(c, "relative_path");
        if (rel.isEmpty()) {
          String path = str(c, "_data");
          int cut = path.lastIndexOf('/');
          if (cut >= 0) rel = path.substring(0, cut);
        }
        if (roots != null && !MusicSources.includes(roots, volumeKey, FolderLocation.relative(rel))) {
          if (progress != null) progress.update(progressVolume, checked, count, found.size());
          continue;
        }
        int tr = (int) num(c, "track"), disc = tr >= 1000 ? tr / 1000 : 0;
        int track = tr % 1000;
        Uri u = ContentUris.withAppendedId(root, id);
        Track t =
            new Track(
                u.toString(),
                str(c, "title"),
                str(c, "artist"),
                str(c, "album"),
                str(c, "album_artist"),
                str(c, "genre"),
                volume + " / " + rel,
                str(c, "_display_name"),
                str(c, "mime_type"),
                num(c, "duration"),
                disc,
                track,
                (int) num(c, "year"));
        found.put(t.uri, t);
        if (progress != null) progress.update(progressVolume, checked, count, found.size());
      }
    } catch (OperationCanceledException canceled) {
      if (progress != null) throw canceled;
    } catch (RuntimeException unavailable) {
      if (progress != null) progress.unavailable();
    }
  }

  static String str(Cursor c, String col) {
    int i = c.getColumnIndex(col);
    return i < 0 || c.isNull(i) ? "" : c.getString(i);
  }

  static long num(Cursor c, String col) {
    int i = c.getColumnIndex(col);
    if (i < 0 || c.isNull(i)) return 0;
    try {
      return c.getLong(i);
    } catch (Exception e) {
      return 0;
    }
  }

  Track importTrack(Uri uri) {
    String name = "Audio file";
    try (Cursor q =
        ctx.getContentResolver()
            .query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (q != null && q.moveToFirst()) name = q.getString(0);
    } catch (Exception ignored) {
    }
    String mime = ctx.getContentResolver().getType(uri);
    try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
      r.setDataSource(ctx, uri);
      return new Track(
          uri.toString(),
          r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
          r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
          r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
          r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
          r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE),
          "Imported files",
          name,
          mime,
          parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)),
          (int) parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)),
          (int) parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)),
          (int) parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)));
    } catch (Exception e) {
      return new Track(
          uri.toString(), null, null, null, null, null, "Imported files", name, mime, 0, 0, 0, 0);
    }
  }

  static long parse(String s) {
    try {
      return Long.parseLong(s.split("/")[0]);
    } catch (Exception e) {
      return 0;
    }
  }

  ArrayList<Track> readTracks(String key) {
    ArrayList<Track> a = new ArrayList<>();
    try {
      JSONArray arr = new JSONArray(prefs.getString(key, "[]"));
      for (int i = 0; i < arr.length(); i++) {
        Track t = Track.fromJson(arr.getJSONObject(i));
        if (!t.uri.isEmpty()) a.add(t);
      }
    } catch (Exception ignored) {
    }
    return a;
  }

  void writeTracks(String key, List<Track> list) {
    prefs.edit().putString(key, encodeTracks(list)).apply();
  }

  static String encodeTracks(List<Track> list) {
    JSONArray arr = new JSONArray();
    for (Track t : list) arr.put(t.toJson());
    return arr.toString();
  }

  TreeMap<String, ArrayList<Track>> playlists() {
    TreeMap<String, ArrayList<Track>> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    try {
      JSONObject json = new JSONObject(prefs.getString("playlists", "{}"));
      Iterator<String> keys = json.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        JSONArray arr = json.getJSONArray(key);
        ArrayList<Track> tracks = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) tracks.add(Track.fromJson(arr.getJSONObject(i)));
        map.put(key, tracks);
      }
    } catch (Exception ignored) {
    }
    return map;
  }

  void savePlaylists(Map<String, ArrayList<Track>> map) {
    JSONObject obj = new JSONObject();
    try {
      for (String s : map.keySet()) {
        JSONArray a = new JSONArray();
        for (Track t : map.get(s)) a.put(t.toJson());
        obj.put(s, a);
      }
    } catch (Exception ignored) {
    }
    prefs.edit().putString("playlists", obj.toString()).apply();
  }

  boolean fav(Track t) {
    return prefs.getStringSet("favorites", Collections.emptySet()).contains(t.uri);
  }

  void toggleFav(Track t) {
    Set<String> s = new HashSet<>(prefs.getStringSet("favorites", Collections.emptySet()));
    if (!s.add(t.uri)) s.remove(t.uri);
    prefs.edit().putStringSet("favorites", s).apply();
  }

  int count(Track t) {
    return prefs.getInt("plays:" + t.uri, 0);
  }

  void played(Track t) {
    prefs
        .edit()
        .putInt("plays:" + t.uri, count(t) + 1)
        .putLong("recent:" + t.uri, System.currentTimeMillis())
        .apply();
  }

  int rating(Track t) {
    return prefs.getInt("rating:" + t.uri, 0);
  }

  void rate(Track t, int rating) {
    prefs.edit().putInt("rating:" + t.uri, rating).apply();
  }
}
