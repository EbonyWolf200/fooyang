package org.fooyin.mobile;

/** Gesture timing, bounds, and continuous fallback seek math. */
final class HoldSeek {
  static final int HOLD_MS = 400;
  static final int FRAME_MS = 50;
  static final int END_MARGIN_MS = 120;
  static final int STEP_REPEAT_MS = 400;
  static final int STEP_TAIL_MS = 750;

  private HoldSeek() {}

  static boolean isTap(long elapsedMs) { return elapsedMs < HOLD_MS; }

  static int stepSeconds(int setting) {
    switch (setting) {
      case 2: case 5: case 10: case 15: case 30: return setting;
      default: return 5;
    }
  }

  static float durationScale(int profile) {
    return profile == 0 ? .75f : profile == 2 ? 1.5f : 1f;
  }

  static int stepPosition(int origin, int duration, int direction, int seconds, boolean keepTail) {
    int end = Math.max(0, duration);
    int start = Math.max(0, Math.min(origin, end));
    int limit = direction > 0 && keepTail ? Math.max(start, end - STEP_TAIL_MS) : end;
    long target = start + (direction < 0 ? -1L : 1L) * 1000L * stepSeconds(seconds);
    return (int) Math.max(0, Math.min(limit, target));
  }

  static int position(int origin, int duration, long elapsed, int direction, double speed, boolean keepTail) {
    int end = Math.max(0, duration);
    int start = Math.max(0, Math.min(origin, end));
    int limit = direction > 0 && keepTail ? Math.max(start, end - END_MARGIN_MS) : end;
    double delta = Math.max(0, elapsed) * Math.max(0, speed);
    double target = start + (direction < 0 ? -delta : delta);
    return (int) Math.max(0, Math.min(limit, target));
  }
}
