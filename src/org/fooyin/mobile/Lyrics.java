package org.fooyin.mobile;

import java.util.*;
import java.util.regex.*;

final class Lyrics {
  static class Line {
    final long millis;
    final String words;

    Line(long m, String w) {
      millis = m;
      words = w;
    }
  }

  static List<Line> parse(String source) {
    ArrayList<Line> lines = new ArrayList<>();
    long offset = 0;
    Matcher off = Pattern.compile("(?im)^\\[offset:([+-]?\\d+)\\]").matcher(source);
    if (off.find())
      try {
        offset = Long.parseLong(off.group(1));
      } catch (Exception ignored) {
      }
    Pattern p = Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    for (String row : source.split("\\r?\\n")) {
      Matcher matcher = p.matcher(row);
      ArrayList<Long> times = new ArrayList<>();
      int end = 0;
      while (matcher.find()) {
        long ms =
            Long.parseLong(matcher.group(1)) * 60000 + Long.parseLong(matcher.group(2)) * 1000;
        String frac = matcher.group(3);
        if (frac != null)
          ms += Long.parseLong(frac) * (frac.length() == 1 ? 100 : frac.length() == 2 ? 10 : 1);
        times.add(ms + offset);
        end = matcher.end();
      }
      if (end > 0) {
        String text = row.substring(end).trim();
        for (Long time : times) lines.add(new Line(time, text));
      }
    }
    lines.sort(Comparator.comparingLong(l -> l.millis));
    return lines;
  }

  static int current(List<Line> lines, long ms) {
    int l = 0, r = lines.size();
    while (l < r) {
      int m = (l + r) / 2;
      if (lines.get(m).millis <= ms) l = m + 1;
      else r = m;
    }
    return l - 1;
  }
}
