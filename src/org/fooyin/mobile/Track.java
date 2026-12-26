package org.fooyin.mobile;

import android.net.Uri;
import java.util.Locale;
import org.json.JSONObject;

final class Track {
  final String uri, title, artist, album, albumArtist, genre, folder, name, mime;
  final long duration;
  final int disc, number, year;

  Track(
      String uri,
      String title,
      String artist,
      String album,
      String aa,
      String genre,
      String folder,
      String name,
      String mime,
      long duration,
      int disc,
      int number,
      int year) {
    this.uri = uri;
    this.name = clean(name, "Unknown file");
    this.title = clean(title, this.name);
    this.artist = clean(artist, "Unknown artist");
    this.album = clean(album, "Unknown album");
    this.albumArtist = clean(aa, this.artist);
    this.genre = clean(genre, "Unknown genre");
    this.folder = clean(folder, "Other");
    this.mime = clean(mime, "audio/*");
    this.duration = Math.max(0, duration);
    this.disc = disc;
    this.number = number;
    this.year = year;
  }

  static String clean(String s, String fallback) {
    return s == null || s.trim().isEmpty() || s.equalsIgnoreCase("<unknown>") ? fallback : s;
  }

  Uri contentUri() {
    return Uri.parse(uri);
  }

  String albumKey() {
    return albumArtist + "\u001f" + album;
  }

  String search() {
    return (title
            + " "
            + artist
            + " "
            + album
            + " "
            + albumArtist
            + " "
            + name
            + " "
            + folder
            + " "
            + genre
            + " "
            + year)
        .toLowerCase(Locale.ROOT);
  }

  static String time(long millis) {
    long s = Math.max(0, millis / 1000);
    return s >= 3600
        ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
  }

  JSONObject toJson() {
    JSONObject o = new JSONObject();
    try {
      o.put("uri", uri)
          .put("title", title)
          .put("artist", artist)
          .put("album", album)
          .put("aa", albumArtist)
          .put("genre", genre)
          .put("folder", folder)
          .put("name", name)
          .put("mime", mime)
          .put("duration", duration)
          .put("disc", disc)
          .put("number", number)
          .put("year", year);
    } catch (Exception ignored) {
    }
    return o;
  }

  static Track fromJson(JSONObject o) {
    return new Track(
        o.optString("uri"),
        o.optString("title"),
        o.optString("artist"),
        o.optString("album"),
        o.optString("aa"),
        o.optString("genre"),
        o.optString("folder"),
        o.optString("name"),
        o.optString("mime"),
        o.optLong("duration"),
        o.optInt("disc"),
        o.optInt("number"),
        o.optInt("year"));
  }
}
