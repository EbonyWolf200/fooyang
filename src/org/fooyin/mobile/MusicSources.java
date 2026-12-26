package org.fooyin.mobile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/** Local volume and folder identities from the Android storage provider. */
final class MusicSources {
  static final String ONLY = "only_selected_music_folders";
  static final String SAVED = "selected_music_folders_v1";

  private MusicSources() {}

  static final class Root {
    final String volume, path;
    Root(String volume, String path) { this.volume = volume; this.path = path; }
    String key() { return volume + ":" + path; }
    String display() {
      String label = volume.equals("external_primary") ? "Internal" : "External (" + volume + ")";
      return label + " / " + (path.isEmpty() ? "Storage root" : path);
    }
  }

  static Root parse(String documentId) {
    if (documentId == null || documentId.length() > 4096) return null;
    int colon = documentId.indexOf(':');
    if (colon < 1) return null;
    String volume = documentId.substring(0, colon).toLowerCase(Locale.ROOT);
    if (!volume.matches("[a-z0-9_-]{1,64}")) return null;
    String path = documentId.substring(colon + 1);
    if (path.startsWith("/")) return null;
    while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
    if (!path.isEmpty()) {
      for (String part : path.split("/", -1))
        if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf('\0') >= 0) return null;
    }
    if (volume.equals("primary")) volume = "external_primary";
    else if (volume.equals("home")) {
      volume = "external_primary";
      path = path.isEmpty() ? "Documents" : "Documents/" + path;
    }
    return new Root(volume, path);
  }

  static boolean includesVolume(List<Root> roots, String volume) {
    for (Root root : roots) if (root.volume.equalsIgnoreCase(volume)) return true;
    return false;
  }

  static boolean includes(List<Root> roots, String volume, String relativePath) {
    for (Root root : roots) {
      if (!root.volume.equalsIgnoreCase(volume)) continue;
      if (root.path.isEmpty() || relativePath.equals(root.path)
          || relativePath.startsWith(root.path + "/")) return true;
    }
    return false;
  }

  static ArrayList<Root> read(String saved) {
    ArrayList<Root> result = new ArrayList<>();
    for (String item : saved.split("\\n")) {
      if (item.isEmpty() || item.length() > 8192) continue;
      try {
        Root root = parse(new String(Base64.getUrlDecoder().decode(item), StandardCharsets.UTF_8));
        if (root != null && result.stream().noneMatch(old -> old.key().equals(root.key()))) result.add(root);
      } catch (IllegalArgumentException invalid) {
        // Ignore an invalid saved entry, not the other selected folders.
      }
    }
    return result;
  }

  static String save(List<Root> roots) {
    ArrayList<String> entries = new ArrayList<>();
    for (Root root : roots)
      entries.add(Base64.getUrlEncoder().encodeToString(root.key().getBytes(StandardCharsets.UTF_8)));
    return String.join("\n", entries);
  }
}
