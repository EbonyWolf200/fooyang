package org.fooyin.mobile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;

/** Runs independent reads in parallel; only the coordinator accepts completed results. */
final class GainScanQueue {
  private static final class Task<T, R> extends FutureTask<R> {
    final T track;
    final boolean parallel;
    volatile boolean exited;
    final Semaphore exitedSignal;

    Task(T track, boolean parallel, Function<T, R> read, Semaphore exitedSignal) {
      super(() -> read.apply(track));
      this.track = track;
      this.parallel = parallel;
      this.exitedSignal = exitedSignal;
    }

    @Override public void run() {
      try { super.run(); }
      finally { exited = true; exitedSignal.release(); }
    }
  }

  static <T, R> void run(List<T> tracks, IntSupplier limit, Function<T, R> read,
      Consumer<T> started, BiConsumer<T, R> complete, Runnable threadInit)
      throws InterruptedException {
    final int max = 3;
    ExecutorService pool = Executors.newFixedThreadPool(max,
        job -> new Thread(() -> { threadInit.run(); job.run(); }, "ReplayGain measurement"));
    ArrayDeque<T> waiting = new ArrayDeque<>(tracks), retry = new ArrayDeque<>();
    List<Task<T, R>> active = new ArrayList<>(max);
    Semaphore exitedSignal = new Semaphore(0);
    try {
      while (!waiting.isEmpty() || !active.isEmpty() || !retry.isEmpty()) {
        if (Thread.interrupted()) throw new InterruptedException();
        exitedSignal.drainPermits();
        boolean retryOnly = waiting.isEmpty() && active.isEmpty() && !retry.isEmpty();
        // Only enter serial retry mode when all first attempts have drained.
        if (retryOnly) {
          T track = retry.removeFirst();
          submit(active, pool, track, false, read, started, exitedSignal);
        }
        boolean didWork = retryOnly;
        for (Iterator<Task<T, R>> it = active.iterator(); it.hasNext();) {
          Task<T, R> task = it.next();
          if (!task.exited) continue;
          it.remove();
          didWork = true;
          if (task.isCancelled()) {
            waiting.addFirst(task.track);
          } else {
            R value = result(task);
            if (value == null && task.parallel) retry.addLast(task.track);
            else complete.accept(task.track, value);
          }
        }
        int desired = Math.max(1, Math.min(max, limit.getAsInt()));
        // Stop extra work promptly when playback starts or the device heats up.
        // A cancelled slot is still occupied until its decoder actually exits.
        for (int i = desired; i < active.size(); i++) active.get(i).cancel(true);
        while (active.size() < desired && !waiting.isEmpty()) {
          if (Thread.interrupted()) throw new InterruptedException();
          if (active.size() >= Math.max(1, limit.getAsInt())) break;
          T track = waiting.removeFirst();
          submit(active, pool, track, desired > 1, read, started, exitedSignal);
          didWork = true;
        }
        if (!didWork && !active.isEmpty()) exitedSignal.tryAcquire(30, TimeUnit.MILLISECONDS);
      }
    } finally {
      for (Task<T, R> task : active) task.cancel(true);
      pool.shutdownNow();
    }
  }

  private static <T, R> void submit(List<Task<T, R>> active, ExecutorService pool, T track,
      boolean parallel, Function<T, R> read, Consumer<T> started, Semaphore exitedSignal) {
    Task<T, R> task = new Task<>(track, parallel, read, exitedSignal);
    started.accept(track);
    active.add(task);
    pool.execute(task);
  }

  private static <R> R result(FutureTask<R> task) throws InterruptedException {
    try { return task.get(); }
    catch (ExecutionException e) {
      if (e.getCause() instanceof CancellationException) throw new InterruptedException();
      if (e.getCause() instanceof Error) throw (Error)e.getCause();
      throw new IllegalStateException("ReplayGain worker failed", e.getCause());
    }
  }

  private GainScanQueue() {}
}
