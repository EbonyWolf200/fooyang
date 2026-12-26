package org.fooyin.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.List;
import java.util.concurrent.CancellationException;

public final class GainScanService extends Service {
  static final String OPEN = "org.fooyin.mobile.OPEN_GAIN_SCAN";
  private static final String STOP = "org.fooyin.mobile.STOP_GAIN_SCAN";
  private static final String CHANNEL = "gain_scan";
  private static final int NOTICE = 46;
  private static final int PENDING_FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;

  // Job ownership is on the main thread. Only the worker writes progress.
  static final class Job {
    final int id;
    final int total;
    final boolean truePeak;
    volatile int done, scanned, existing, failed;
    volatile String track = "", outcome = "";

    Job(int id, int total, boolean truePeak) {
      this.id = id;
      this.total = total;
      this.truePeak = truePeak;
    }

    boolean running() { return outcome.isEmpty(); }

    String report() {
      return done + " of " + total + " checked\n" + scanned + " scanned, "
          + existing + " already had gain, " + failed + " could not be measured.";
    }
  }

  private static int nextId;
  private static List<Track> pending;
  private static Job latest;
  private Job job;
  private Thread worker;
  private PowerManager.WakeLock wake;
  private final Handler handler = new Handler(Looper.getMainLooper());

  static Job latest() { return latest; }

  static Job begin(Context context, List<Track> tracks) {
    if (latest != null && latest.running()) return latest;
    if (tracks.isEmpty()) return null;
    latest = new Job(++nextId, tracks.size(), new GainScanner(context).truePeaks());
    // Hand off in-process, not via an Intent sized by the music library.
    pending = tracks;
    try {
      context.startForegroundService(new Intent(context, GainScanService.class));
      return latest;
    } catch (RuntimeException failure) {
      pending = null;
      latest.outcome = "Could not start ReplayGain scan";
      return latest;
    }
  }

  static void stop(Context context, Job target) {
    if (target == latest && target.running()) context.startService(stopIntent(context, target));
  }

  private static Intent stopIntent(Context context, Job target) {
    return new Intent(context, GainScanService.class).setAction(STOP).putExtra("job", target.id);
  }

  @Override public IBinder onBind(Intent intent) { return null; }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && STOP.equals(intent.getAction())) {
      if (job != null && job.running() && job.id == intent.getIntExtra("job", -1))
        finish("ReplayGain scan stopped");
      else if (job == null && pending == null) stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (pending == null || latest == null || !latest.running()) {
      if (job == null) stopSelf(startId);
      return START_NOT_STICKY;
    }
    List<Track> tracks = pending;
    pending = null;
    job = latest;
    getSystemService(NotificationManager.class).createNotificationChannel(
        new NotificationChannel(CHANNEL, "ReplayGain scans", NotificationManager.IMPORTANCE_LOW));
    try {
      startForeground(NOTICE, notification(job, false), Build.VERSION.SDK_INT >= 35
          ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
          : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
      wake = getSystemService(PowerManager.class)
          .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fooyang:ReplayGain");
      wake.acquire(6 * 60 * 60 * 1000L);
    } catch (RuntimeException failure) {
      // Not promoted: do not post an ordinary completion notification.
      job.outcome = "Could not start ReplayGain scan";
      stopSelf();
      return START_NOT_STICKY;
    }
    Job target = job;
    worker = new Thread(() -> measure(target, tracks), "ReplayGain library scan");
    worker.start();
    return START_NOT_STICKY;
  }

  private void measure(Job target, List<Track> tracks) {
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
    GainScanner scanner = new GainScanner(this);
    long lastNotice = 0;
    String outcome = "ReplayGain scan complete";
    try {
      for (Track track : tracks) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        target.track = track.title;
        if (scanner.measured(track, target.truePeak)) {
          target.existing++;
        } else {
          int result = scanner.scan(track, TagReader.read(this, track), target.truePeak);
          if (result == GainScanner.SCANNED) target.scanned++;
          else if (result == GainScanner.EXISTING) target.existing++;
          else target.failed++;
        }
        target.done++;
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotice > 900) {
          lastNotice = now;
          handler.post(() -> {
            if (job == target && target.running())
              getSystemService(NotificationManager.class).notify(NOTICE, notification(target, false));
          });
        }
      }
    } catch (CancellationException ignored) {
      return;
    } catch (RuntimeException failure) {
      outcome = "ReplayGain scan interrupted";
    }
    String result = outcome;
    handler.post(() -> { if (job == target && target.running()) finish(result); });
  }

  private Notification notification(Job target, boolean ended) {
    Intent open = new Intent(this, FooyangActivity.class).setAction(OPEN)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    Notification.Builder b = new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_popup_sync)
        .setContentTitle(ended ? target.outcome : (target.truePeak ? "Scanning ReplayGain true peaks" : "Scanning ReplayGain"))
        .setContentIntent(PendingIntent.getActivity(this, NOTICE, open, PENDING_FLAGS))
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOngoing(!ended);
    if (ended) return b.setAutoCancel(true).setContentText(target.done + " of " + target.total + " checked")
        .setStyle(new Notification.BigTextStyle().bigText(target.report())).build();
    return b.setProgress(target.total, target.done, false)
        .setContentText(target.done + " of " + target.total + " checked")
        .addAction(android.R.drawable.ic_delete, "Stop",
            PendingIntent.getService(this, target.id, stopIntent(this, target), PENDING_FLAGS))
        .build();
  }

  private void finish(String outcome) {
    if (worker != null) worker.interrupt();
    job.outcome = outcome;
    stopForeground(STOP_FOREGROUND_REMOVE);
    if (!"ReplayGain scan stopped".equals(outcome))
      getSystemService(NotificationManager.class).notify(NOTICE, notification(job, true));
    releaseWake();
    stopSelf();
  }

  private void releaseWake() {
    if (wake != null && wake.isHeld()) wake.release();
    wake = null;
  }

  @Override public void onTimeout(int startId, int fgsType) {
    if (job != null && job.running()) finish("Android paused the scan");
    else stopSelf();
  }

  @Override public void onDestroy() {
    if (job != null && job.running()) job.outcome = "ReplayGain scan interrupted";
    if (worker != null) worker.interrupt();
    handler.removeCallbacksAndMessages(null);
    releaseWake();
    super.onDestroy();
  }
}
