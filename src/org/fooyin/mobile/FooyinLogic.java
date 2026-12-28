/* SPDX-License-Identifier: GPL-3.0-or-later
 * ReplayGain selection and shuffle order adapted from fooyin 0.16.2:
 * Copyright (c) 2026 Luke Taylor <luket@pm.me>.
 * Formatting functions adapted from fooyin, Copyright (c) 2023 Luke Taylor.
 * See upstream src/core/engine/output/postprocessor/replaygainprocessor.cpp,
 * src/core/playback/playbackorder.cpp and src/core/scripting/functions/stringfuncs.cpp.
 */
package org.fooyin.mobile;

import java.util.*;

final class FooyinLogic {
  static final class Gain {
    Double trackGain, albumGain, trackPeak, albumPeak;

    boolean trackPeakScannedTrue;
    boolean tagged() {
      return trackGain != null || albumGain != null;
    }

    void tag(String key, String value) {
      if (value == null) return;
      String k = key.toUpperCase(Locale.ROOT).replace("_", "").replace(" ", "");
      try {
        double v = Double.parseDouble(value.trim().replaceAll("(?i)\\s*dB$", ""));
        if (!Double.isFinite(v)) return;
        if (k.equals("REPLAYGAINTRACKGAIN")) trackGain = v;
        else if (k.equals("REPLAYGAINALBUMGAIN")) albumGain = v;
        else if (k.equals("REPLAYGAINTRACKPEAK") && v > 0) trackPeak = v;
        else if (k.equals("REPLAYGAINALBUMPEAK") && v > 0) albumPeak = v;
      } catch (NumberFormatException ignored) {
      }
    }
  }

  // Java port of ReplayGainProcessor::outputInfo/calculateGain.
  static double gain(
      Gain tags,
      String mode,
      boolean shuffle,
      boolean apply,
      boolean prevent,
      double rgPreamp,
      double nonRgPreamp) {
    return gain(tags, mode, shuffle, apply, prevent, rgPreamp, nonRgPreamp, true, false);
  }

  static double gain(
      Gain tags, String mode, boolean shuffle, boolean apply, boolean prevent,
      double rgPreamp, double nonRgPreamp, boolean boost, boolean truePeakMode) {
    if (mode.equals("Off") || (!apply && !prevent)) return 1;
    boolean preferTrack = mode.equals("Track") || (mode.equals("Playback order") && shuffle);
    // Keep the peak paired with the gain source. If album gain is missing
    // and we fall back to track gain, its measured peak is the primary cap.
    boolean track = preferTrack ? tags.trackGain != null || tags.albumGain == null
                                : tags.albumGain == null && tags.trackGain != null;
    Double source = track ? tags.trackGain : tags.albumGain;
    Double peak = track ? first(tags.trackPeak, tags.albumPeak) : first(tags.albumPeak, tags.trackPeak);
    // A measured true peak may exceed an embedded album sample peak.
    if (tags.trackPeakScannedTrue && tags.trackPeak != null)
      peak = peak == null ? tags.trackPeak : Double.valueOf(Math.max(peak, tags.trackPeak));
    double db = apply ? (source == null ? nonRgPreamp : source + rgPreamp) : 0;
    if (!Double.isFinite(db)) db = 0;
    // Limit absurd positive values from malformed or untrusted metadata.
    double scale = Math.pow(10, Math.max(-120, Math.min(boost ? 24 : 0, db)) / 20);
    if (prevent) {
      if (peak != null && Double.isFinite(peak) && peak > 0) {
        double ceiling = truePeakMode ? 0.8912509381337456 : 1; // −1 dB headroom
        scale = Math.min(scale, ceiling / peak);
      } else scale = Math.min(scale, 1);
    }
    return scale;
  }

  private static Double first(Double preferred, Double alternate) {
    return preferred != null ? preferred : alternate;
  }

  // Java port of shuffledTrackIndexes: move the anchor to the front after shuffle.
  static ArrayList<Integer> shuffle(int count, int anchor, Random rng) {
    ArrayList<Integer> order = new ArrayList<>();
    for (int i = 0; i < count; i++) order.add(i);
    Collections.shuffle(order, rng);
    if (anchor >= 0 && anchor < count) {
      order.remove(Integer.valueOf(anchor));
      order.add(0, anchor);
    }
    return order;
  }

  static String encodeOrder(List<Integer> order) {
    StringBuilder out = new StringBuilder();
    for (int row : order) {
      if (out.length() != 0) out.append(',');
      out.append(row);
    }
    return out.toString();
  }

  static ArrayList<Integer> restoreOrder(String saved, int size) {
    ArrayList<Integer> items = new ArrayList<>();
    if (size == 0 || saved.isEmpty()) return items;
    String[] fields = saved.split(",", -1);
    if (fields.length != size) return items;
    boolean[] seen = new boolean[size];
    for (String field : fields) {
      int i;
      try { i = Integer.parseInt(field); }
      catch (NumberFormatException e) { return new ArrayList<>(); }
      if (i < 0 || i >= size || seen[i]) return new ArrayList<>();
      seen[i] = true;
      items.add(i);
    }
    return items;
  }

  static void removeFromOrder(List<Integer> order, int removed) {
    order.remove(Integer.valueOf(removed));
    for (int p = 0; p < order.size(); p++)
      if (order.get(p) > removed) order.set(p, order.get(p) - 1);
  }

  static int landscapeCoverSize(int width, int height, int max) {
    return Math.max(0, Math.min(max, Math.min(width, height)));
  }

  static int coverFit(int viewport, int controls, int width, int minimum, int maximum) {
    return Math.min(width, Math.min(maximum, Math.max(minimum, viewport - controls)));
  }

  // Deliberately small FooScript-compatible display-formatting subset.
  static String format(String script, Track track) {
    if (script == null || script.length() > 512) return track.title;
    try {
      return parse(script, track, 0);
    } catch (RuntimeException ex) {
      return track.title;
    }
  }

  private static String parse(String script, Track t, int depth) {
    if (depth > 15) return "";
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < script.length(); ) {
      char c = script.charAt(i);
      if (c == '%') {
        int end = script.indexOf('%', i + 1);
        if (end > i) {
          out.append(field(script.substring(i + 1, end), t));
          i = end + 1;
          continue;
        }
      }
      if (c == '\'') {
        int end = script.indexOf('\'', i + 1);
        if (end > i) {
          out.append(script.substring(i + 1, end));
          i = end + 1;
          continue;
        }
      }
      if (c == '$') {
        int open = script.indexOf('(', i + 1);
        if (open > i && script.substring(i + 1, open).matches("[a-zA-Z0-9_]+")) {
          int level = 1, end = open + 1;
          boolean quote = false;
          for (; end < script.length(); end++) {
            char ch = script.charAt(end);
            if (ch == '\'') quote = !quote;
            if (quote) continue;
            if (ch == '(') level++;
            if (ch == ')') {
              level--;
              if (level == 0) break;
            }
          }
          if (end < script.length()) {
            String f = script.substring(i + 1, open).toLowerCase(Locale.ROOT);
            ArrayList<String> args = new ArrayList<>();
            String body = script.substring(open + 1, end);
            int from = 0, l = 0;
            boolean q = false;
            for (int pos = 0; pos < body.length(); pos++) {
              char ch = body.charAt(pos);
              if (ch == '\'') q = !q;
              if (q) continue;
              if (ch == '(') l++;
              if (ch == ')') l--;
              if (ch == ',' && l == 0) {
                args.add(parse(body.substring(from, pos), t, depth + 1));
                from = pos + 1;
              }
            }
            args.add(parse(body.substring(from), t, depth + 1));
            out.append(call(f, args));
            i = end + 1;
            continue;
          }
        }
      }
      out.append(c);
      i++;
    }
    return out.toString();
  }

  private static String field(String field, Track t) {
    switch (field.toLowerCase(Locale.ROOT)) {
      case "title":
        return t.title;
      case "artist":
        return t.artist;
      case "album":
        return t.album;
      case "album artist":
      case "albumartist":
        return t.albumArtist;
      case "genre":
        return t.genre;
      case "tracknumber":
      case "track":
        return t.number > 0 ? String.valueOf(t.number) : "";
      case "discnumber":
        return t.disc > 0 ? String.valueOf(t.disc) : "";
      case "date":
      case "year":
        return t.year > 0 ? String.valueOf(t.year) : "";
      case "filename":
        return t.name;
      case "path":
        return t.folder;
      case "length":
        return Track.time(t.duration);
      default:
        return "";
    }
  }

  private static String call(String f, List<String> a) {
    String x = a.get(0), y = a.size() > 1 ? a.get(1) : "", z = a.size() > 2 ? a.get(2) : "";
    switch (f) {
      case "upper":
        return x.toUpperCase(Locale.ROOT);
      case "lower":
        return x.toLowerCase(Locale.ROOT);
      case "trim":
        return x.trim();
      case "len":
        return String.valueOf(x.length());
      case "if":
        return x.isEmpty() ? z : y;
      case "if2":
        return x.isEmpty() ? y : x;
      case "replace":
        return y.isEmpty() ? x : x.replace(y, z);
      case "num":
        try {
          int n = Integer.parseInt(x), width = Math.max(1, Math.min(20, Integer.parseInt(y)));
          return String.format(Locale.ROOT, "%0" + width + "d", n);
        } catch (Exception e) {
          return x;
        }
      default:
        return "";
    }
  }
}
