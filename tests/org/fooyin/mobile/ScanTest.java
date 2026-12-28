package org.fooyin.mobile;

import android.media.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ScanTest {
  private static void exact(double a, double b, String context) {
    if (Double.doubleToLongBits(a) != Double.doubleToLongBits(b))
      throw new AssertionError(context + ": " + a + " != " + b);
  }

  private static double signal(int shape, int i, Random random) {
    switch (shape) {
      case 0: return 0;
      case 1: return i % 1237 == 0 ? 1 : (random.nextDouble() - .5) * .08;
      case 2: return .99 * Math.sin(i * Math.PI / 2 + Math.PI / 4);
      case 3: return random.nextDouble() * 2 - 1;
      case 4: return i < 15 ? Double.NaN : (i % 65 >= 62 ? -.97 : .08);
      default: return Math.scalb(random.nextDouble() - .5, -1021);
    }
  }

  private static void peaks() {
    for (int rate : new int[] { 44100, 48000, 96000, 192000 }) {
      for (int channels : new int[] { 1, 2 }) {
        for (int length : new int[] { 0, 1, 31, 32, 33, 1023, 1024, 1025 }) {
          for (int shape = 0; shape < 6; shape++) {
            Random random = new Random(3 + length);
            TruePeakMeter actual = new TruePeakMeter(rate, channels);
            ReferenceTruePeakMeter expected = new ReferenceTruePeakMeter(rate, channels);
            for (int i = 0; i < length; i++) {
              double l = signal(shape, i, random);
              double r = signal(shape, i + 11, random) * (i < length / 3 ? .12 : 1);
              actual.frame(l, r);
              expected.frame(l, r);
            }
            exact(actual.finish(), expected.finish(), "true peak parity");
            exact(actual.finish(), expected.finish(), "true peak repeated EOF");
          }
        }
      }
    }
  }

  private static void pcm() {
    for (int channels : new int[] { 1, 2 }) {
      for (boolean truePeak : new boolean[] { false, true }) {
        GainScanner.Pcm actual = new GainScanner.Pcm(44100, channels,
            AudioFormat.ENCODING_PCM_16BIT, truePeak);
        LoudnessMeter expected = new LoudnessMeter(44100, channels, truePeak);
        Random random = new Random(123);
        ByteBuffer pcm = ByteBuffer.allocateDirect(8192).order(ByteOrder.LITTLE_ENDIAN);
        for (int block = 0; block < 21; block++) {
          pcm.clear();
          pcm.putShort((short) 123); // Simulate a decoder buffer's nonzero offset.
          for (int i = 0; i < 1001; i++) {
            short left = (short) random.nextInt(), right = (short) random.nextInt();
            pcm.putShort(left);
            if (channels == 2) pcm.putShort(right);
            expected.frame(left / 32768.0, channels == 2 ? right / 32768.0 : 0);
          }
          pcm.put((byte) 123); // Ignore an incomplete frame, as v1.0.0 did.
          pcm.flip();
          pcm.position(2);
          actual.read(pcm);
          if (pcm.remaining() != 1) throw new AssertionError("PCM frame boundary");
        }
        exact(actual.meter.lufs(), expected.lufs(), "PCM loudness parity");
        exact(actual.meter.measuredPeak(), expected.measuredPeak(), "PCM peak parity");
      }
    }
  }

  private static void benchmark() {
    for (int rate : new int[] {44100, 48000, 96000}) {
      for (boolean varying : new boolean[] {true, false}) {
        double[] left = new double[rate * 12], right = new double[left.length];
        Random random = new Random(24);
        for (int i = 0; i < left.length; i++) {
          double level = varying && i % rate < rate * 3 / 4 ? .18 : .95;
          left[i] = level * signal(varying ? 3 : 2, i, random);
          right[i] = level * signal(varying ? 3 : 2, i + 1, random);
        }
        long before = 0, after = 0;
        for (int run = 0; run < 6; run++) {
          ReferenceTruePeakMeter baseline = new ReferenceTruePeakMeter(rate, 2);
          TruePeakMeter optimized = new TruePeakMeter(rate, 2);
          long start = System.nanoTime();
          for (int i = 0; i < left.length; i++) baseline.frame(left[i], right[i]);
          long middle = System.nanoTime();
          for (int i = 0; i < left.length; i++) optimized.frame(left[i], right[i]);
          long end = System.nanoTime();
          exact(baseline.finish(), optimized.finish(), "benchmark parity");
          if (run >= 2) { before += middle - start; after += end - middle; }
        }
        System.out.printf("%d Hz / %s: %.1f -> %.1f ms (%.2fx)%n", rate,
            varying ? "varying level" : "steady loud tone", before / 4e6, after / 4e6,
            before / (double) after);
      }
    }
  }

  private static void speedComparison() throws Exception {
    List<Track> library = new ArrayList<>();
    for (int i = 0; i < 6; i++)
      library.add(new Track("test:" + i, null, null, null, null, null, null, null,
          null, i < 4 ? 120000 : 400000, 0, 0, 0));
    library.add(library.get(0));
    List<Track> batch = GainBenchmark.batch(library);
    if (batch.size() != 4 || !batch.equals(GainBenchmark.batch(library)))
      throw new AssertionError("Speed test must select a repeatable unique batch");
    CountDownLatch pair = new CountDownLatch(2);
    AtomicInteger calls = new AtomicInteger(), done = new AtomicInteger();
    GainBenchmark.Result result = GainBenchmark.compare(batch, track -> {
      int n = calls.getAndIncrement();
      if (n == 2 || n == 3) {
        pair.countDown();
        if (!pair.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("No overlap");
      }
      return new GainBenchmark.Timing(new GainScanner.Reading(-2, .52), 100, 65);
    }, done, () -> {});
    if (done.get() != 8 || result.matching != 4 || result.different != 0 || result.unreadable != 0
        || result.pcm != 260 || result.other != 140)
      throw new AssertionError("Speed test must measure both ways and compare exact readings");
    calls.set(0);
    GainBenchmark.Result failures = GainBenchmark.compare(batch, track -> {
      double x = calls.getAndIncrement() == 0 ? .53 : .52;
      return new GainBenchmark.Timing(track == batch.get(2) ? null
          : new GainScanner.Reading(-2, x), 100, 65);
    }, new AtomicInteger(), () -> {});
    if (failures.unreadable != 1 || failures.different != 1 || failures.matching != 2)
      throw new AssertionError("Speed test must flag unreadable or different results");
    CountDownLatch started = new CountDownLatch(1), workerStopped = new CountDownLatch(1);
    AtomicInteger canceled = new AtomicInteger();
    Thread coordinator = new Thread(() -> {
      try {
        GainBenchmark.compare(batch, track -> {
          started.countDown();
          try { new CountDownLatch(1).await(); }
          finally { workerStopped.countDown(); }
          return null;
        }, canceled, () -> {});
      } catch (InterruptedException expected) {
        // Canceling the coordinator interrupts the scanner pool, too.
      }
    });
    coordinator.start();
    boolean didStart = started.await(2, TimeUnit.SECONDS);
    coordinator.interrupt();
    coordinator.join(2000);
    if (!didStart || coordinator.isAlive() || !workerStopped.await(2, TimeUnit.SECONDS)
        || canceled.get() != 0)
      throw new AssertionError("Speed test cancellation must stop workers without recording progress");
  }

  private static void workerSweep() throws Exception {
    List<Track> library = new ArrayList<>();
    for (int i = 0; i < 12; i++)
      library.add(new Track("test:" + i, null, null, null, null, null, null, null,
          null, 100000, 0, 0, 0));
    List<Track> batch = GainBenchmark.batch(library, 12);
    if (batch.size() != 12 || !batch.equals(GainBenchmark.batch(library, 12))
        || !GainBenchmark.batch(library, 13).isEmpty())
      throw new AssertionError("The extended test needs a deterministic 12-track batch");
    CountDownLatch[] gates = {new CountDownLatch(2), new CountDownLatch(3), new CountDownLatch(4)};
    AtomicInteger[] active = {new AtomicInteger(), new AtomicInteger(), new AtomicInteger()};
    AtomicInteger[] max = {new AtomicInteger(), new AtomicInteger(), new AtomicInteger()};
    AtomicInteger calls = new AtomicInteger(), done = new AtomicInteger();
    GainBenchmark.Sweep result = GainBenchmark.sweep(batch, track -> {
      int n = calls.getAndIncrement(), stage = n / 12;
      int now = active[stage].incrementAndGet();
      max[stage].accumulateAndGet(now, Math::max);
      try {
        if (n % 12 < stage + 2) {
          gates[stage].countDown();
          if (!gates[stage].await(2, TimeUnit.SECONDS)) throw new IllegalStateException("No overlap");
        }
        return new GainBenchmark.Timing(new GainScanner.Reading(-2, .52), 100, 65);
      } finally {
        active[stage].decrementAndGet();
      }
    }, done, () -> {});
    if (done.get() != 36 || result.matching != 12 || result.unreadable != 0
        || result.different != 0)
      throw new AssertionError("Every track must be read and compared in all worker passes");
    for (int i = 0; i < 3; i++)
      if (max[i].get() != i + 2 || result.elapsed[i] <= 0)
        throw new AssertionError("Wrong concurrent worker cap");
    calls.set(0);
    GainBenchmark.Sweep mismatch = GainBenchmark.sweep(batch, track -> {
      int pass = calls.getAndIncrement() / 12;
      if (pass == 1 && track == batch.get(0)) return new GainBenchmark.Timing(null, 100, 0);
      return new GainBenchmark.Timing(new GainScanner.Reading(-2,
          pass == 2 && track == batch.get(1) ? .53 : .52), 100, 65);
    }, new AtomicInteger(), () -> {});
    if (mismatch.matching != 10 || mismatch.unreadable != 1 || mismatch.different != 1)
      throw new AssertionError("Do not disguise unreadable or mismatched results");
  }

  public static void main(String[] args) throws Exception {
    peaks();
    pcm();
    speedComparison();
    workerSweep();
    System.out.println("ReplayGain scanner parity tests passed");
    if (args.length > 0 && "--benchmark".equals(args[0])) benchmark();
  }
}
