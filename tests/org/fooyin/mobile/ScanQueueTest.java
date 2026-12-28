package org.fooyin.mobile;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

public final class ScanQueueTest {
  private static void await(CountDownLatch signal) {
    try {
      if (!signal.await(4, TimeUnit.SECONDS)) throw new AssertionError("Timed out");
    } catch (InterruptedException e) {
      throw new CancellationException();
    }
  }

  private static void check(boolean ok, String problem) {
    if (!ok) throw new AssertionError(problem);
  }

  private static void playbackFallback() throws Exception {
    CountDownLatch firstWave = new CountDownLatch(3), releaseFirst = new CountDownLatch(1),
        extrasStopped = new CountDownLatch(2);
    AtomicInteger limit = new AtomicInteger(3), live = new AtomicInteger();
    AtomicIntegerArray attempts = new AtomicIntegerArray(5);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    HashSet<Integer> saved = new HashSet<>();
    Thread coordinator = new Thread(() -> {
      try {
        GainScanQueue.run(Arrays.asList(0, 1, 2, 3, 4), limit::get, track -> {
          int n = attempts.getAndIncrement(track);
          if (live.incrementAndGet() > limit.get() && !(n == 0 && track < 3))
            throw new AssertionError("Started work over the playback cap");
          try {
            if (n == 0 && track < 3) {
              firstWave.countDown();
              if (track == 0) await(releaseFirst);
              else {
                try { new CountDownLatch(1).await(); }
                catch (InterruptedException expected) {
                  extrasStopped.countDown();
                  throw new CancellationException();
                }
              }
            }
            return track;
          } finally { live.decrementAndGet(); }
        }, track -> {}, (track, result) -> {
          check(result != null && result.equals(track) && saved.add(track), "Accepted duplicate or wrong result");
        }, () -> {});
      } catch (Throwable e) { failure.set(e); }
    });
    coordinator.start();
    try {
      await(firstWave);
      limit.set(1);
      await(extrasStopped);
      releaseFirst.countDown();
      coordinator.join(6000);
      check(!coordinator.isAlive() && failure.get() == null, "Playback fallback failed: " + failure);
      check(saved.size() == 5 && attempts.get(1) == 2 && attempts.get(2) == 2,
          "Cancelled extra reads were not retried exactly once");
    } finally {
      releaseFirst.countDown();
      coordinator.interrupt();
    }
  }

  private static void retryAndStop() throws Exception {
    AtomicIntegerArray attempts = new AtomicIntegerArray(6);
    AtomicInteger active = new AtomicInteger();
    HashSet<Integer> saved = new HashSet<>();
    GainScanQueue.run(Arrays.asList(0, 1, 2, 3, 4, 5), () -> 3, track -> {
      int simultaneous = active.incrementAndGet();
      try {
        int n = attempts.incrementAndGet(track);
        if (track == 0 && n == 2) check(simultaneous == 1, "Retry must have its own decoder slot");
        return (track == 0 && n == 1) || track == 1 ? null : track;
      } finally { active.decrementAndGet(); }
    }, track -> {}, (track, value) -> {
      check(saved.add(track), "Retry must not inflate progress");
      check(track == 1 ? value == null : track.equals(value), "Wrong retry result");
    }, () -> {});
    check(saved.size() == 6 && attempts.get(0) == 2 && attempts.get(1) == 2, "Retry count");

    CountDownLatch reading = new CountDownLatch(1), stopped = new CountDownLatch(1);
    AtomicInteger commits = new AtomicInteger();
    Thread stoppedCoordinator = new Thread(() -> {
      try {
        GainScanQueue.run(Collections.singletonList(0), () -> 3, t -> {
          reading.countDown();
          try { await(new CountDownLatch(1)); }
          finally { stopped.countDown(); }
          return 0;
        }, t -> {}, (t, value) -> commits.incrementAndGet(), () -> {});
      } catch (InterruptedException expected) {}
    });
    stoppedCoordinator.start();
    try {
      await(reading);
      stoppedCoordinator.interrupt();
      await(stopped);
      stoppedCoordinator.join(3000);
      check(!stoppedCoordinator.isAlive() && commits.get() == 0, "Stopped scan accepted a cancelled read");
    } finally { stoppedCoordinator.interrupt(); }
  }

  public static void main(String[] args) throws Exception {
    playbackFallback();
    retryAndStop();
    System.out.println("ReplayGain worker limits, retries, and cancellation passed");
  }
}
