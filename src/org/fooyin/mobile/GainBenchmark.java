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

  static List<Track> batch(List<Track> library) {
    ArrayList<Track> candidates = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    for (Track t : library)
      if (t.duration >= 60000 && t.duration <= 360000 && seen.add(t.uri))
        candidates.add(t);
    if (candidates.size() < 4) return Collections.emptyList();
    candidates.sort((a, b) -> a.uri.compareTo(b.uri));
    Collections.shuffle(candidates, new Random(4520));
    return new ArrayList<>(candidates.subList(0, 4));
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

  static Result run(Context context, List<Track> batch, boolean truePeak, AtomicInteger progress)
      throws InterruptedException {
    GainScanner scanner = new GainScanner(context);
    return compare(batch, track -> {
      long start = System.nanoTime();
      GainScanner.Profile profile = new GainScanner.Profile();
      GainScanner.Reading reading = scanner.read(track, truePeak, profile);
      return new Timing(reading, System.nanoTime() - start, profile.pcmNanos);
    }, progress, () -> android.os.Process.setThreadPriority(
        android.os.Process.THREAD_PRIORITY_BACKGROUND));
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
          else if (Double.doubleToLongBits(one.gain) == Double.doubleToLongBits(two.gain)
              && Double.doubleToLongBits(one.peak) == Double.doubleToLongBits(two.peak)) matching++;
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

  private static Timing await(Future<Timing> task) throws InterruptedException {
    try {
      return task.get();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof InterruptedException) throw new InterruptedException();
      throw new IllegalStateException("Speed test failed", failure.getCause());
    }
  }

  private GainBenchmark() {}
}
