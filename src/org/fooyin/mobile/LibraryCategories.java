package org.fooyin.mobile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class LibraryCategories {
  private static final List<String> DEFAULTS = Arrays.asList(
      "Tracks", "Albums", "Artists", "Album artists", "Folders", "Genres", "Playlists");

  private LibraryCategories() {}

  static ArrayList<String> restore(String saved) {
    ArrayList<String> tabs = new ArrayList<>();
    for (String entry : saved.split("\\|"))
      if (DEFAULTS.contains(entry) && !tabs.contains(entry)) tabs.add(entry);
    // Unknown and duplicate values are ignored; future categories still appear.
    for (String entry : DEFAULTS) if (!tabs.contains(entry)) tabs.add(entry);
    return tabs;
  }
}
