package org.fooyin.mobile;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Size;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Resolves local artwork consistently in the activity and the playback service. */
final class CoverArt {
  private static final int MAX_ALBUM_TRIES = 5;
  private CoverArt() {}

  static String key(Track track) {
    // Tracks without an album must not accidentally share a custom cover.
    return track.album.equals("Unknown album") ? track.uri : track.albumKey();
  }

  static File file(Context context, String key) {
    String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    return new File(context.getFilesDir(), "cover-" + id + ".jpg");
  }

  static Bitmap single(Context context, Track track, int target) {
    try {
      File override = file(context, key(track));
      if (override.isFile()) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(override.getPath(), options);
        sampleFor(options, target);
        Bitmap decoded = BitmapFactory.decodeFile(override.getPath(), options);
        if (decoded != null) return decoded;
      }
    } catch (RuntimeException ignored) {}
    return automatic(context, track.contentUri(), target);
  }

  static Bitmap automatic(Context context, Uri uri, int target) {
    if (Thread.currentThread().isInterrupted()) return null;
    try (MediaMetadataRetriever reader = new MediaMetadataRetriever()) {
      reader.setDataSource(context, uri);
      byte[] picture = reader.getEmbeddedPicture();
      if (picture != null) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        sampleFor(options, target);
        Bitmap decoded = BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        if (decoded != null) return decoded;
      }
    } catch (Exception ignored) {}
    if (!Thread.currentThread().isInterrupted() && "media".equals(uri.getAuthority())) {
      try { return context.getContentResolver().loadThumbnail(uri, new Size(target, target), null); }
      catch (Exception ignored) {}
    }
    return null;
  }

  // Background playback may not have an Activity library snapshot. Try the system's album
  // neighbors on the same volume, without searching the whole library or bundling any media.
  static Bitmap mediaAlbum(Context context, Track track, int target) {
    if (Thread.currentThread().isInterrupted() || track.album.equals("Unknown album")) return null;
    Uri trackUri = track.contentUri();
    List<String> parts = trackUri.getPathSegments();
    if (!"media".equals(trackUri.getAuthority()) || parts.size() != 4
        || !"audio".equals(parts.get(1)) || !"media".equals(parts.get(2))) return null;
    String albumId;
    try (Cursor item = context.getContentResolver().query(trackUri,
        new String[]{MediaStore.Audio.Media.ALBUM_ID}, null, null, null)) {
      if (item == null || !item.moveToFirst() || item.isNull(0)) return null;
      albumId = item.getString(0);
    } catch (Exception e) { return null; }
    if (albumId == null || albumId.isEmpty() || albumId.equals("0")) return null;
    Uri volume;
    try { volume = MediaStore.Audio.Media.getContentUri(parts.get(0)); }
    catch (RuntimeException e) { return null; }
    try (Cursor rows = context.getContentResolver().query(volume,
        new String[]{MediaStore.Audio.Media._ID}, MediaStore.Audio.Media.ALBUM_ID + " = ?",
        new String[]{albumId}, MediaStore.Audio.Media.TRACK + " ASC")) {
      if (rows == null) return null;
      int tries = 0;
      while (tries < MAX_ALBUM_TRIES && !Thread.currentThread().isInterrupted() && rows.moveToNext()) {
        Uri other = ContentUris.withAppendedId(volume, rows.getLong(0));
        if (other.equals(trackUri)) continue;
        tries++;
        Bitmap cover = automatic(context, other, target);
        if (cover != null) return cover;
      }
    } catch (Exception ignored) {}
    return null;
  }

  static Bitmap bounded(Bitmap bitmap, int limit) {
    if (bitmap == null) return null;
    int w = bitmap.getWidth(), h = bitmap.getHeight();
    int longest = Math.max(w, h);
    if (longest > limit) {
      bitmap = Bitmap.createScaledBitmap(bitmap, ArtworkRequest.scaleEdge(w, longest, limit),
          ArtworkRequest.scaleEdge(h, longest, limit), true);
    }
    if (bitmap.getConfig() != Bitmap.Config.ARGB_8888)
      bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false);
    return bitmap;
  }

  private static void sampleFor(BitmapFactory.Options options, int target) {
    int divisor = 1;
    // Limit decoded memory even for extremely wide/tall embedded covers.
    while (Math.min(options.outHeight, options.outWidth) / 2 / divisor >= target
        || Math.max(options.outHeight, options.outWidth) / divisor > target * 3) divisor *= 2;
    options.inSampleSize = divisor;
    options.inJustDecodeBounds = false;
  }
}
