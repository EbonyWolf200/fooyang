package org.fooyin.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import java.util.ArrayList;

/** User-initiated MediaStore refresh, independent of the active player screen. */
public final class LibraryScanService extends Service {
  static final String OPEN = "org.fooyin.mobile.OPEN_LIBRARY_SCAN";
  static final String CHANGED = "org.fooyin.mobile.LIBRARY_SCAN_CHANGED";
  private static final String STOP = "org.fooyin.mobile.STOP_LIBRARY_SCAN";
  private static final String CHANNEL = "library_scan";
  private static final int NOTICE = 47;
  private static final int FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;

  static final class Job {
    final int id;
    final String scope;
    final CancellationSignal cancel = new CancellationSignal();
    volatile String volume = "Finding indexed music…";
    volatile int checked, total, found, errors;
    // Result and outcome are published together on the main thread.
    ArrayList<Track> result;
    String outcome = "";
    Job(int id, String scope) { this.id = id; this.scope = scope; }
    boolean running() { return outcome.isEmpty(); }
    String progress() {
      int n = checked, max = total;
      return volume + (max > 0 ? " • " + Math.min(n, max) + " of " + max + " checked" : "")
          + "\n" + found + " tracks found";
    }
    String report() {
      if (result == null) return "Your previous library is unchanged."
          + (errors > 0 ? "\nCould not read " + errors + " storage location(s)." : "");
      return result.size() + " tracks in your library.";
    }
  }

  private static Job latest;
  private static int sequence;
  private Job active;
  private Thread worker;
  private final Handler main = new Handler(Looper.getMainLooper());

  static Job latest() { return latest; }

  static Job begin(Context context) {
    if (latest != null && latest.running()) return latest;
    latest = new Job(++sequence, new LibraryStore(context).musicScopeKey());
    try {
      context.startForegroundService(new Intent(context, LibraryScanService.class)
          .putExtra("job", latest.id));
    } catch (RuntimeException failure) {
      latest.outcome = "Could not start library scan";
    }
    return latest;
  }

  static void stop(Context context, Job job) {
    if (latest == job && job.running()) context.startService(stopIntent(context, job));
  }

  private static Intent stopIntent(Context context, Job job) {
    return new Intent(context, LibraryScanService.class).setAction(STOP).putExtra("job", job.id);
  }

  @Override public IBinder onBind(Intent intent) { return null; }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && STOP.equals(intent.getAction())) {
      if (active != null && active.running() && active.id == intent.getIntExtra("job", -1))
        finish(active, "Library scan stopped", null, false);
      else if (active == null) stopSelf(startId);
      return START_NOT_STICKY;
    }
    Job job = latest;
    if (job == null || !job.running() || intent == null || job.id != intent.getIntExtra("job", -1)) {
      if (active == null) stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (active == job) return START_NOT_STICKY;
    active = job;
    try {
      notifications().createNotificationChannel(new NotificationChannel(
          CHANNEL, "Library rescans", NotificationManager.IMPORTANCE_LOW));
      startForeground(NOTICE, notice(job), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    } catch (RuntimeException blocked) {
      job.outcome = "Could not start library scan";
      announce();
      stopSelf();
      return START_NOT_STICKY;
    }
    worker = new Thread(() -> runScan(job), "Fooyang library rescan");
    worker.start();
    return START_NOT_STICKY;
  }

  private void runScan(Job job) {
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
    try {
      ArrayList<Track> tracks = new LibraryStore(this).scan(job.cancel, new LibraryStore.ScanProgress() {
        long lastPost;
        @Override public void update(String volume, int checked, int total, int found) {
          job.volume = volume;
          job.checked = checked;
          job.total = total;
          job.found = found;
          if ((checked & 31) != 0 && checked != total) return;
          long now = SystemClock.elapsedRealtime();
          if (now - lastPost < 500) return;
          lastPost = now;
          main.post(() -> {
            if (active == job && job.running()) notifications().notify(NOTICE, notice(job));
          });
        }
        @Override public void unavailable() { job.errors++; }
      });
      job.cancel.throwIfCanceled();
      main.post(() -> finish(job, job.errors > 0 ? "Some storage could not be scanned"
          : "Library scan complete", job.errors > 0 ? null : tracks, true));
    } catch (OperationCanceledException canceled) {
      // The stop path posts the outcome before canceling.
    } catch (RuntimeException failure) {
      main.post(() -> finish(job, "Could not scan the music library", null, true));
    }
  }

  private NotificationManager notifications() { return getSystemService(NotificationManager.class); }

  private Notification notice(Job job) {
    Intent open = new Intent(this, FooyangActivity.class).setAction(OPEN)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    Notification.Builder builder = new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_popup_sync)
        .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(PendingIntent.getActivity(this, NOTICE, open, FLAGS))
        .setContentTitle(job.running() ? "Rescanning music library" : job.outcome);
    if (!job.running())
      return builder.setAutoCancel(true).setContentText(job.report())
          .setStyle(new Notification.BigTextStyle().bigText(job.report())).build();
    int total = job.total;
    return builder.setOngoing(true).setProgress(total, Math.min(total, job.checked), total <= 0)
        .setContentText(job.progress().replace('\n', ' ')).setStyle(new Notification.BigTextStyle().bigText(job.progress()))
        .addAction(android.R.drawable.ic_delete, "Stop",
            PendingIntent.getService(this, job.id, stopIntent(this, job), FLAGS)).build();
  }

  private void announce() { sendBroadcast(new Intent(CHANGED).setPackage(getPackageName())); }

  private void finish(Job job, String outcome, ArrayList<Track> result, boolean notify) {
    if (active != job || !job.running()) return;
    job.result = result;
    job.outcome = outcome;
    if (result == null && worker != null) {
      Thread stopping = new Thread(job.cancel::cancel, "Cancel library query");
      stopping.start();
      worker.interrupt();
    }
    stopForeground(STOP_FOREGROUND_REMOVE);
    if (notify) notifications().notify(NOTICE, notice(job));
    announce();
    stopSelf();
  }

  @Override public void onTimeout(int startId, int fgsType) {
    if (active != null && active.running()) finish(active, "Android paused the library scan", null, true);
    else stopSelf();
  }

  @Override public void onDestroy() {
    if (active != null && active.running()) {
      Job job = active;
      job.outcome = "Library scan interrupted";
      new Thread(job.cancel::cancel, "Cancel library query").start();
      if (worker != null) worker.interrupt();
      announce();
    }
    main.removeCallbacksAndMessages(null);
    super.onDestroy();
  }
}
