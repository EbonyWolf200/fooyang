package org.fooyin.mobile;

import java.util.List;
import java.util.Random;

/** Draws with replacement, except the currently playing track. */
final class RandomOrder {
  private final Random random;
  private int automatic = -1;

  RandomOrder(Random random) { this.random = random; }

  void reset() { automatic = -1; }

  int next(List<Track> pool, int current, boolean manual, int repeat) {
    if (current < 0 || current >= pool.size()) return -1;
    if (repeat == 2 && !manual) return current;
    if (pool.size() == 1) return manual || repeat == 1 ? current : -1;
    if (manual) return draw(pool, current);
    // Rebuilding a preload or observing completion must not redraw the
    // automatic choice. Reset when the current track or pool changes.
    if (automatic < 0) automatic = draw(pool, current);
    return automatic;
  }

  private int draw(List<Track> pool, int current) {
    String uri = pool.get(current).uri;
    int count = 0;
    for (Track t : pool) if (!uri.equals(t.uri)) count++;
    if (count == 0) {
      int offset = random.nextInt(pool.size() - 1);
      return offset < current ? offset : offset + 1;
    }
    int drawn = random.nextInt(count);
    for (int i = 0; i < pool.size(); i++)
      if (!uri.equals(pool.get(i).uri) && drawn-- == 0) return i;
    return -1;
  }
}
