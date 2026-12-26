package org.fooyin.mobile;

/** Timeline/copy operations shared by the Android decoder and desktop JVM tests. */
final class ReversePcm {
  private ReversePcm() {}

  static long windowFrame(long us, int rate) {
    return (us * rate + 999_999L) / 1_000_000L;
  }

  static long presentedFrame(long us, int rate) {
    return Math.round((double) us * rate / 1_000_000.0);
  }

  static int clampOffset(long want, long base, int frames) {
    return (int) Math.max(0L, Math.min(frames, want - base));
  }

  static void reverseFrames(short[] pcm, int channels) {
    for (int a = 0, b = pcm.length - channels; a < b; a += channels, b -= channels) {
      for (int channel = 0; channel < channels; channel++) {
        short sample = pcm[a + channel];
        pcm[a + channel] = pcm[b + channel];
        pcm[b + channel] = sample;
      }
    }
  }

  static int positionMs(int startMs, long framesPlayed, int rate) {
    return (int) Math.max(0L, startMs - framesPlayed * 1000L / rate);
  }

  static short floatToShort(float value) {
    if (Float.isNaN(value)) return 0;
    return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value * 32768f)));
  }
}
