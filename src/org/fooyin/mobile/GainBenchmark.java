package org.fooyin.mobile;

import android.content.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/** Read-only, foreground speed comparison. Never uses the scan result cache. */
final class GainBenchmark {
  interface Measure {
    Timing read(Track track) throws Exception;
  }

  static final class Timing {
    final GainScanner.Reading reading;
    final long total, pcm;
    Timing(GainScanner.Reading reading, long total, long pcm) {
      this.reading = reading;
      this.total = total;
      this.pcm = pcm;
    }
  }

  static List<Track> batch(List<Track> library) { return batch(library, 4); }

  static List<Track> batch(List<Track> library, int count) {
    ArrayList<Track> candidates = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    for (Track t : library)
      if (t.duration >= 60000 && t.duration <= 360000 && seen.add(t.uri))
        candidates.add(t);
    if (candidates.size() < count) return Collections.emptyList();
    candidates.sort((a, b) -> a.uri.compareTo(b.uri));
    Collections.shuffle(candidates, new Random(4520));
    return new ArrayList<>(candidates.subList(0, count));
  }

  static final class Result {
    final long serialWall, pairWall, pcm, other;
    final int matching, unreadable, different;
    Result(long serialWall, long pairWall, long pcm, long other,
        int matching, int unreadable, int different) {
      this.serialWall = serialWall;
      this.pairWall = pairWall;
      this.pcm = pcm;
      this.other = other;
      this.matching = matching;
      this.unreadable = unreadable;
      this.different = different;
    }

    String report() {
      return String.format(Locale.getDefault(),
          "One at a time: %.1f s\nTwo at a time: %.1f s\n"
              + "Single-worker time: %.1f s measuring PCM, %.1f s opening/reading/decoding and other work\n"
              + "Gain and peak: %d matched, %d unreadable, %d differed.",
          serialWall / 1e9, pairWall / 1e9, pcm / 1e9, other / 1e9,
          matching, unreadable, different)
          + (unreadable + different > 0 ? "\nSome results didn’t match. Don’t use these times to pick a scan mode." : "");
    }
  }

  private static Measure androidMeasure(Context context, boolean truePeak) {
    GainScanner scanner = new GainScanner(context);
    return track -> {
      long start = System.nanoTime();
      GainScanner.Profile profile = new GainScanner.Profile();
      GainScanner.Reading reading = scanner.read(track, truePeak, profile);
      return new Timing(reading, System.nanoTime() - start, profile.pcmNanos);
    };
  }

  private static void backgroundPriority() {
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
  }

  static String run(Context context, List<Track> batch, boolean truePeak, AtomicInteger progress,
      boolean extended) throws InterruptedException {
    Measure measure = androidMeasure(context, truePeak);
    return extended
        ? sweep(batch, measure, progress, GainBenchmark::backgroundPriority).report()
        : compare(batch, measure, progress, GainBenchmark::backgroundPriority).report();
  }

  static final class Sweep {
    final long[] elapsed;
    final int matching, unreadable, different;
    Sweep(long[] elapsed, int matching, int unreadable, int different) {
      this.elapsed = elapsed;
      this.matching = matching;
      this.unreadable = unreadable;
      this.different = different;
    }

    String report() {
      return String.format(Locale.getDefault(),
          "Two at a time: %.1f s\nThree at a time: %.1f s\nFour at a time: %.1f s\n\n"
              + "Gain and peak across all runs: %d matched, %d unreadable, %d differed.",
          elapsed[0]/1e9, elapsed[1]/1e9, elapsed[2]/1e9, matching, unreadable, different)
          + (unreadable + different > 0 ? "\nSome readings failed or differed. Don’t use these times to pick a worker count." : "");
    }
  }

  static Sweep sweep(List<Track> batch, Measure worker, AtomicInteger progress,
      Runnable initThread) throws InterruptedException {
    if (batch.size() != 12) throw new IllegalArgumentException("Expected twelve tracks");
    ExecutorService pool = Executors.newFixedThreadPool(4, task ->
        new Thread(() -> { initThread.run(); task.run(); }, "ReplayGain worker test"));
    long[] elapsed = new long[3];
    Timing[][] readings = new Timing[3][batch.size()];
    try {
      java.util.concurrent.CountDownLatch warm = new java.util.concurrent.CountDownLatch(4);
      for (int i = 0; i < 4; i++) pool.submit(() -> { warm.countDown(); return null; });
      if (!warm.await(5, java.util.concurrent.TimeUnit.SECONDS))
        throw new IllegalStateException("Speed test workers did not start");
      // Read the same files in each pass. Twelve is divisible by 2, 3 and 4,
      // so every setting has enough tracks to use all its workers.
      for (int concurrency : new int[]{2, 3, 4}) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        Timing[] pass = readings[concurrency - 2];
        AtomicInteger next = new AtomicInteger();
        List<Future<Void>> jobs = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < concurrency; i++) {
          jobs.add(pool.submit(() -> {
            for (int j; (j = next.getAndIncrement()) < batch.size();) {
              if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
              pass[j] = readOne(worker, batch.get(j), progress);
            }
            return null;
          }));
        }
        for (Future<Void> job : jobs) await(job);
        elapsed[concurrency - 2] = System.nanoTime() - start;
      }
      int matching = 0, unreadable = 0, different = 0;
      for (int i = 0; i < batch.size(); i++) {
        GainScanner.Reading two = readings[0][i].reading, three = readings[1][i].reading,
            four = readings[2][i].reading;
        if (two == null || three == null || four == null) unreadable++;
        else if (same(two, three) && same(two, four)) matching++;
        else different++;
      }
      return new Sweep(elapsed, matching, unreadable, different);
    } finally {
      pool.shutdownNow();
    }
  }

  private static boolean same(GainScanner.Reading a, GainScanner.Reading b) {
    return Double.doubleToLongBits(a.gain) == Double.doubleToLongBits(b.gain)
        && Double.doubleToLongBits(a.peak) == Double.doubleToLongBits(b.peak);
  }

  static Result compare(List<Track> batch, Measure worker, AtomicInteger progress,
      Runnable initThread) throws InterruptedException {
    if (batch.size() != 4) throw new IllegalArgumentException("Expected four tracks");
    ExecutorService pool = Executors.newFixedThreadPool(2, task -> {
      return new Thread(() -> { initThread.run(); task.run(); }, "ReplayGain speed test");
    });
    // Start both workers before timing so thread creation isn't counted.
    java.util.concurrent.CountDownLatch warm = new java.util.concurrent.CountDownLatch(2);
    long serial = 0, pair = 0, pcm = 0, other = 0;
    int matching = 0, unreadable = 0, different = 0;
    try {
      for (int i = 0; i < 2; i++) pool.submit(() -> { warm.countDown(); return null; });
      if (!warm.await(5, java.util.concurrent.TimeUnit.SECONDS))
        throw new IllegalStateException("Speed test workers did not start");
      // Each track runs both ways; swap which method goes first for the
      // second pair to reduce cache and warmup bias.
      for (int p = 0; p < 2; p++) {
        Track a = batch.get(p * 2), b = batch.get(p * 2 + 1);
        Timing[] s = null, d = null;
        for (int pass = 0; pass < 2; pass++) {
          if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
          boolean two = (pass + p) % 2 != 0;
          long start = System.nanoTime();
          Future<Timing> first = pool.submit(() -> readOne(worker, a, progress));
          Future<Timing> second = two ? pool.submit(() -> readOne(worker, b, progress)) : null;
          Timing t1 = await(first);
          if (second == null) second = pool.submit(() -> readOne(worker, b, progress));
          Timing t2 = await(second);
          if (two) { pair += System.nanoTime() - start; d = new Timing[]{t1, t2}; }
          else { serial += System.nanoTime() - start; s = new Timing[]{t1, t2}; }
        }
        for (int i = 0; i < 2; i++) {
          pcm += s[i].pcm;
          other += Math.max(0, s[i].total - s[i].pcm);
          GainScanner.Reading one = s[i].reading, two = d[i].reading;
          if (one == null || two == null) unreadable++;
          else if (same(one, two)) matching++;
          else different++;
        }
      }
      return new Result(serial, pair, pcm, other, matching, unreadable, different);
    } finally {
      pool.shutdownNow();
    }
  }

  private static Timing readOne(Measure worker, Track t, AtomicInteger progress)
      throws InterruptedException {
    long start = System.nanoTime();
    try {
      Timing result = worker.read(t);
      if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
      progress.incrementAndGet();
      return result;
    } catch (InterruptedException | CancellationException stopped) {
      throw new InterruptedException();
    } catch (Exception failure) {
      progress.incrementAndGet();
      return new Timing(null, System.nanoTime() - start, 0);
    }
  }

  private static <T> T await(Future<T> task) throws InterruptedException {
    try {
      return task.get();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof InterruptedException) throw new InterruptedException();
      throw new IllegalStateException("Speed test failed", failure.getCause());
    }
  }

  private GainBenchmark() {}
}
