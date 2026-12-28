package org.fooyin.mobile;

/** Full-range graphic EQ frequency layout and curve migration math. */
final class FullEqBands {
  static final int[] CENTER_HZ = {31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
  static final int MIN_MB = -1200, MAX_MB = 1200;

  private FullEqBands() {}

  static float cutoffHz(int band) {
    return band == CENTER_HZ.length - 1 ? 20000
        : (float) Math.sqrt((double) CENTER_HZ[band] * CENTER_HZ[band + 1]);
  }

  static int clamp(int level) { return Math.max(MIN_MB, Math.min(MAX_MB, level)); }

  /** Map the old device-centric curve across octaves without changing device preferences. */
  static int interpolate(int[] frequencies, int[] values, int targetHz) {
    if (frequencies.length == 0 || frequencies.length != values.length) return 0;
    if (targetHz <= frequencies[0]) return clamp(values[0]);
    for (int i = 1; i < frequencies.length; i++) {
      if (targetHz <= frequencies[i]) {
        int a = Math.max(1, frequencies[i - 1]), b = Math.max(a + 1, frequencies[i]);
        double t = Math.log(targetHz / (double) a) / Math.log(b / (double) a);
        return clamp((int) Math.round(values[i - 1] + (values[i] - values[i - 1]) * t));
      }
    }
    return clamp(values[values.length - 1]);
  }
}
