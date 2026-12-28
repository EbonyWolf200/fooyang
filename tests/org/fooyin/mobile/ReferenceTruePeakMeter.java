package org.fooyin.mobile;

/**
 * Estimates inter-sample peaks by fractional-delay FIR interpolation, as in
 * ITU-R BS.1770 Annex 2. Uses a normalized Blackman-windowed sinc, and keeps
 * the largest actual sample too. Not a certified broadcast meter.
 */
// Unoptimized v1.0.0 implementation, kept as a regression oracle.
final class ReferenceTruePeakMeter {
  static final int TAPS = 32;
  private final double[][] phases, history;
  private int cursor;
  private double peak;
  private boolean ended;

  ReferenceTruePeakMeter(int rate, int channels) {
    int oversample = rate >= 96000 ? 2 : rate >= 48000 ? 4 : 8;
    phases = new double[oversample - 1][TAPS];
    history = new double[channels][TAPS * 2];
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
      for (int j = 0; j < TAPS; j++) phases[p - 1][j] /= sum;
    }
  }

  void frame(double left, double right) {
    sample(history[0], left);
    if (history.length > 1) sample(history[1], right);
    if (++cursor == TAPS) cursor = 0;
  }

  private void sample(double[] buffer, double input) {
    double x = Double.isFinite(input) ? input : 0;
    buffer[cursor] = buffer[cursor + TAPS] = x;
    peak = Math.max(peak, Math.abs(x));
    int oldest = cursor + 1;
    for (double[] phase : phases) {
      double y = 0;
      for (int j = 0; j < TAPS; j++) y += buffer[oldest + j] * phase[j];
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
