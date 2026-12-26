package org.fooyin.mobile;

import java.util.ArrayList;

/** BS.1770 K-weighted loudness for mono/stereo, with a ReplayGain -18 LUFS target. */
final class LoudnessMeter {
  private static final double ABSOLUTE = Math.pow(10, (-70 + .691) / 10);
  private final int hop;
  private final Biquad[] shelf, highpass;
  private final double[] hops = new double[4];
  private final ArrayList<Double> blocks = new ArrayList<>();
  private int count, hopIndex;
  private double sum;
  double peak;
  private final TruePeakMeter truePeak;

  LoudnessMeter(int rate, int channels) { this(rate, channels, false); }

  LoudnessMeter(int rate, int channels, boolean truePeakMode) {
    if (rate < 8000 || rate > 384000 || channels < 1 || channels > 2)
      throw new IllegalArgumentException("Unsupported PCM format");
    truePeak = truePeakMode ? new TruePeakMeter(rate, channels) : null;
    hop = (int) Math.round(rate / 10.0);
    shelf = new Biquad[channels];
    highpass = new Biquad[channels];
    double k = Math.tan(Math.PI * 1681.974450955533 / rate);
    double q = .7071752369554196, vh = Math.pow(10, 3.999843853973347 / 20),
        vb = Math.pow(vh, .4996667741545416), a = 1 + k / q + k * k;
    for (int ch = 0; ch < channels; ch++)
      shelf[ch] = new Biquad((vh + vb * k / q + k * k) / a,
          2 * (k * k - vh) / a, (vh - vb * k / q + k * k) / a,
          2 * (k * k - 1) / a, (1 - k / q + k * k) / a);
    k = Math.tan(Math.PI * 38.13547087602444 / rate);
    q = .5003270373238773;
    a = 1 + k / q + k * k;
    for (int ch = 0; ch < channels; ch++)
      highpass[ch] = new Biquad(1, -2, 1, 2 * (k * k - 1) / a, (1 - k / q + k * k) / a);
  }

  private double channel(double sample, int ch) {
    if (!Double.isFinite(sample)) sample = 0;
    peak = Math.max(peak, Math.abs(sample));
    double y = highpass[ch].filter(shelf[ch].filter(sample));
    return y * y;
  }

  void frame(double left, double right) {
    if (truePeak != null) truePeak.frame(left, right);
    sum += channel(left, 0);
    if (shelf.length == 2) sum += channel(right, 1);
    if (++count != hop) return;
    hops[hopIndex % 4] = sum;
    if (++hopIndex >= 4)
      blocks.add((hops[0] + hops[1] + hops[2] + hops[3]) / (4 * hop));
    count = 0;
    sum = 0;
  }

  double measuredPeak() { return truePeak == null ? peak : truePeak.finish(); }

  double lufs() {
    if (blocks.isEmpty()) {
      int frames = hopIndex * hop + count;
      if (frames == 0) return Double.NaN;
      double shortEnergy = (hops[0] + hops[1] + hops[2] + hops[3] + sum) / frames;
      return shortEnergy >= ABSOLUTE ? -.691 + 10 * Math.log10(shortEnergy) : Double.NaN;
    }
    double absoluteMean = average(ABSOLUTE);
    if (!Double.isFinite(absoluteMean)) return Double.NaN;
    return -.691 + 10 * Math.log10(average(Math.max(ABSOLUTE, absoluteMean * .1)));
  }

  private double average(double threshold) {
    double total = 0;
    int n = 0;
    for (double energy : blocks) if (energy >= threshold) { total += energy; n++; }
    return n == 0 ? Double.NaN : total / n;
  }

  private static final class Biquad {
    final double b0, b1, b2, a1, a2;
    double z1, z2;

    Biquad(double b0, double b1, double b2, double a1, double a2) {
      this.b0 = b0; this.b1 = b1; this.b2 = b2; this.a1 = a1; this.a2 = a2;
    }

    double filter(double x) {
      double y = b0 * x + z1;
      z1 = b1 * x - a1 * y + z2;
      z2 = b2 * x - a2 * y;
      return y;
    }
  }
}
