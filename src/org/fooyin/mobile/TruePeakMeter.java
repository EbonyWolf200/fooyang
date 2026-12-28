package org.fooyin.mobile;

/**
 * Estimates inter-sample peaks by fractional-delay FIR interpolation, as in
 * ITU-R BS.1770 Annex 2. Uses a normalized Blackman-windowed sinc, and keeps
 * the largest actual sample too. Not a certified broadcast meter.
 */
final class TruePeakMeter {
  static final int TAPS = 32;
  private static final Kernel HALF = new Kernel(2), QUARTER = new Kernel(4),
      EIGHTH = new Kernel(8);
  private final Kernel kernel;
  private final double[][] history;
  private final double[] previousMax, currentMax;
  private int cursor;
  private double peak;
  private boolean ended;

  TruePeakMeter(int rate, int channels) {
    kernel = rate >= 96000 ? HALF : rate >= 48000 ? QUARTER : EIGHTH;
    history = new double[channels][TAPS * 2];
    previousMax = new double[channels];
    currentMax = new double[channels];
  }

  private static final class Kernel {
    final double[][] phases;
    final double bound;
    Kernel(int oversample) {
      phases = new double[oversample - 1][TAPS];
      double maxNorm = 0;
      for (int p = 1; p < oversample; p++) {
        double frac = p / (double) oversample;
        double sum = 0;
        for (int j = 0; j < TAPS; j++) {
          double x = j - (TAPS / 2 - 1) - frac;
          double sinc = Math.sin(Math.PI * x) / (Math.PI * x);
          double angle = 2 * Math.PI * j / (TAPS - 1);
          double window = .42 - .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
          phases[p - 1][j] = sinc * window;
          sum += phases[p - 1][j];
        }
        double norm = 0;
        for (int j = 0; j < TAPS; j++) {
          phases[p - 1][j] /= sum;
          norm += Math.abs(phases[p - 1][j]);
        }
        maxNorm = Math.max(maxNorm, norm);
      }
      // Round conservatively above all phase L1 norms, including dot-product rounding.
      bound = maxNorm * (1 + 1e-12);
    }
  }

  void frame(double left, double right) {
    sample(0, left);
    if (history.length > 1) sample(1, right);
    if (++cursor == TAPS) cursor = 0;
  }

  private void sample(int channel, double input) {
    double x = Double.isFinite(input) ? input : 0;
    double[] buffer = history[channel];
    buffer[cursor] = buffer[cursor + TAPS] = x;
    double magnitude = Math.abs(x);
    peak = Math.max(peak, magnitude);
    double max = Math.max(currentMax[channel], magnitude);
    double windowBound = Math.max(previousMax[channel], max) * kernel.bound;
    if (cursor == TAPS - 1) {
      previousMax[channel] = max;
      currentMax[channel] = 0;
    } else {
      currentMax[channel] = max;
    }
    // The 32-sample window is contained in these two blocks. No interpolated
    // value can exceed max(abs(samples)) * sum(abs(taps)). Keep the same
    // filter and summation order whenever an interpolation could raise peak.
    if (windowBound == 0 || (windowBound >= Double.MIN_NORMAL && windowBound < peak))
      return;
    int oldest = cursor + 1;
    for (double[] phase : kernel.phases) {
      double y = 0;
      for (int j = 0; j < TAPS; j += 4) {
        y += buffer[oldest + j] * phase[j];
        y += buffer[oldest + j + 1] * phase[j + 1];
        y += buffer[oldest + j + 2] * phase[j + 2];
        y += buffer[oldest + j + 3] * phase[j + 3];
      }
      peak = Math.max(peak, Math.abs(y));
    }
  }

  double finish() {
    if (!ended) {
      // Flush the delayed interpolation at EOF, without changing loudness.
      for (int i = 0; i < TAPS / 2; i++) frame(0, 0);
      ended = true;
    }
    return peak;
  }
}
