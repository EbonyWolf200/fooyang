package org.fooyin.mobile;

/** A display/filter layer only; original folder keys remain unchanged. */
final class FolderLocation {
  static final String BOTH = "Both", INTERNAL = "Internal", EXTERNAL = "External";
  private static final String MEDIA = "content://media/";
  private FolderLocation() {}

  static String selection(String saved) {
    return INTERNAL.equals(saved) || EXTERNAL.equals(saved) ? saved : BOTH;
  }

  static String storage(Track track) {
    if ("Imported files".equals(track.folder)) return "Imported files";
    if (track.uri.startsWith(MEDIA + "external_primary/") || track.folder.startsWith("Internal storage / "))
      return INTERNAL;
    if (track.uri.startsWith(MEDIA)) {
      int slash = track.uri.indexOf('/', MEDIA.length());
      if (slash > MEDIA.length()) {
        String volume = track.uri.substring(MEDIA.length(), slash);
        if (!"internal".equals(volume) && !"external".equals(volume)) return EXTERNAL;
      }
    }
    return "Other storage";
  }

  static boolean matches(Track track, String selected) {
    return BOTH.equals(selection(selected)) || selected.equals(storage(track));
  }

  static String display(String folder) {
    int marker = folder.indexOf(" / ");
    if (marker < 0) return folder;
    String path = relative(folder.substring(marker + 3));
    return path.isEmpty() ? "Storage root" : path;
  }

  static String relative(String path) {
    // Older MediaStore entries may have only an absolute _data path.
    if (path.startsWith("/storage/emulated/")) path = afterVolume(path, "/storage/emulated/".length());
    else if (path.startsWith("/mnt/media_rw/")) path = afterVolume(path, "/mnt/media_rw/".length());
    else if (path.startsWith("/storage/self/primary/")) path = path.substring("/storage/self/primary/".length());
    else if (path.startsWith("/storage/")) path = afterVolume(path, "/storage/".length());
    else if (path.startsWith("/sdcard/")) path = path.substring("/sdcard/".length());
    while (path.startsWith("/")) path = path.substring(1);
    while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
    return path;
  }

  private static String afterVolume(String path, int start) {
    int slash = path.indexOf('/', start);
    return slash < 0 ? "" : path.substring(slash + 1);
  }
}
