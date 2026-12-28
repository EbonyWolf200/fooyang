package org.fooyin.mobile;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.*;
import android.media.audiofx.Equalizer;
import android.media.session.*;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;

public final class PlaybackService extends Service {
  static final String ACTION = "org.fooyin.mobile.PLAYBACK";
  private final IBinder binder = new LocalBinder();
  private static PlaybackService gainScanOwner; // Main-thread only.
  static volatile boolean scanPlaybackBusy;

  static void libraryGainScanChanged() {
    if (gainScanOwner != null) {
      try { gainScanOwner.refreshAutoScan(); }
      catch (RuntimeException ignored) { /* Don't let an optional scan disrupt playback. */ }
    }
  }

  class LocalBinder extends Binder {
    PlaybackService get() {
      return PlaybackService.this;
    }
  }

  LibraryStore store;
  ArrayList<Track> queue = new ArrayList<>();
  ArrayList<Integer> order = new ArrayList<>();
  int index = -1;
  boolean shuffle = true;
  final PlayNextOrder playNext = new PlayNextOrder();
  private final RandomOrder randomOrder = new RandomOrder(new Random());
  int repeat = 0;
  MediaPlayer player, preloaded;
  SessionBoost gainEffect = new SessionBoost(), preloadGainEffect = new SessionBoost();
  Equalizer preloadEq;
  boolean separatePreload, boostUnavailable;
  private HeldTransport heldTransport;

  static final class HeldTransport {
    final int direction;
    final boolean wasPlaying;
    final MediaPlayer player;
    final Track track;
    final int duration;
    int anchor, target, stepCursor, stepSeconds;
    long nextStepTime;
    boolean stepped, steppedBoundary;
    long anchorTime, lastReverseProgress;
    float speed;
    boolean nativeForward, forwardAtEnd;
    ReverseAudio reverse;

    HeldTransport(int direction, boolean wasPlaying, MediaPlayer player, Track track,
        int duration, int position) {
      this.direction = direction;
      this.wasPlaying = wasPlaying;
      this.player = player;
      this.track = track;
      this.duration = duration;
      this.anchor = this.target = position;
      this.anchorTime = this.lastReverseProgress = SystemClock.elapsedRealtime();
      this.speed = direction > 0 ? 2f : 1f;
    }
  }

  int preloadedIndex = -1;
  boolean prepared, loading, wasPlayingOnLoss, started, preloadReady;
  int resumePosition = 0;
  String error = "";
  MediaSession session;
  AudioManager audio;
  AudioFocusRequest focus;
  Equalizer eq;
  final Handler handler = new Handler(Looper.getMainLooper());
  GainScanner scanner;
  final ExecutorService autoWorker = Executors.newSingleThreadExecutor();
  final Set<String> autoFailed = new HashSet<>();
  Future<?> autoJob;
  String autoUri = "";
  int autoGeneration;
  final ExecutorService io = Executors.newSingleThreadExecutor();
  private static final int SYSTEM_ART_SIZE = 320;
  private final ExecutorService artworkWorker = Executors.newSingleThreadExecutor();
  private final ArtworkRequest artworkRequest = new ArtworkRequest();
  private Future<?> artworkTask;
  private Bitmap mediaArtwork;
  private boolean destroyed;

  final Map<String, FooyinLogic.Gain> tagCache = new HashMap<>();
  FooyinLogic.Gain currentTags = new FooyinLogic.Gain();
  double gainScale = 1;
  long sleepEnds = 0;
  final Runnable sleepAction =
      () -> {
        sleepEnds = 0;
        pause();
      };
  final BroadcastReceiver noisy =
      new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
          pause();
        }
      };
  final Runnable persistTick =
      new Runnable() {
        public void run() {
          if (isPlaying()) savePosition();
          handler.postDelayed(this, 5000);
        }
      };

  private final android.content.SharedPreferences.OnSharedPreferenceChangeListener scanSaved =
      (prefs, key) -> {
        Track playing = current();
        boolean affectsCurrent = playing != null && scanner.key(playing).equals(key);
        boolean affectsNext = preloadedIndex >= 0 && preloadedIndex < queue.size()
            && scanner.key(queue.get(preloadedIndex)).equals(key);
        if (!destroyed && affectsCurrent) {
          applyGain();
          changed();
        } else if (!destroyed && affectsNext) {
          applyPreloadGain();
        }
      };

  @Override
  public void onCreate() {
    super.onCreate();
    store = new LibraryStore(this);
    scanner = new GainScanner(this);
    scanner.watch(scanSaved);
    gainScanOwner = this;
    queue = store.readTracks("queue");
    index = store.prefs.getInt("queue_index", -1);
    if (index < 0 || index >= queue.size()) index = queue.isEmpty() ? -1 : 0;
    playNext.restore(store.prefs.getString("queue_play_next", ""), queue.size(), index);
    resumePosition = store.prefs.getInt("queue_pos", 0);
    shuffle = store.prefs.getBoolean("shuffle", true);
    repeat = store.prefs.getInt("repeat", 0);
    order = shuffle && !randomActive() ? FooyinLogic.restoreOrder(store.prefs.getString("queue_order", ""), queue.size())
                    : new ArrayList<Integer>();
    if (order.isEmpty()) reorder();
    audio = (AudioManager) getSystemService(AUDIO_SERVICE);
    focus =
        new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs())
            .setOnAudioFocusChangeListener(this::focusChanged, handler)
            .setWillPauseWhenDucked(false)
            .build();
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(
        new NotificationChannel("playback", "Music playback", NotificationManager.IMPORTANCE_LOW));
    session = new MediaSession(this, "Fooyang");
    session.setFlags(
        MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
    session.setCallback(
        new MediaSession.Callback() {
          public void onPlay() {
            play();
          }

          public void onPause() {
            pause();
          }

          public void onStop() {
            stopPlayback();
          }

          public void onSkipToNext() {
            next(true);
          }

          public void onSkipToPrevious() {
            previous();
          }

          public void onSeekTo(long pos) {
            seek((int) pos);
          }
        });
    session.setActive(true);
    IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, f, Context.RECEIVER_NOT_EXPORTED);
    else registerReceiver(noisy, f);
    handler.post(persistTick);
    updateSession();
  }

  static AudioAttributes attrs() {
    return new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build();
  }

  @Override
  public IBinder onBind(Intent i) {
    return binder;
  }

  @Override
  public int onStartCommand(Intent i, int flags, int startId) {
    started = true;
    if (i != null) {
      String a = i.getAction();
      if ("play".equals(a)) play();
      else if ("pause".equals(a)) pause();
      else if ("next".equals(a)) next(true);
      else if ("prev".equals(a)) previous();
      else if ("stop".equals(a)) stopPlayback();
    }
    return START_NOT_STICKY;
  }

  Track current() {
    return index >= 0 && index < queue.size() ? queue.get(index) : null;
  }

  boolean isPlaying() {
    try {
      return player != null && prepared && player.isPlaying();
    } catch (Exception e) {
      return false;
    }
  }

  boolean reportsPlaying() {
    return heldTransport != null ? heldTransport.wasPlaying : isPlaying();
  }

  int position() {
    HeldTransport held = heldTransport;
    if (held != null && (!held.nativeForward || held.forwardAtEnd)) return held.target;
    return rawPosition();
  }

  private int rawPosition() {
    try {
      return prepared && player != null ? player.getCurrentPosition() : resumePosition;
    } catch (Exception e) {
      return resumePosition;
    }
  }

  HeldTransport startHeldTransport(int direction) {
    if (heldTransport != null || current() == null || loading) return null;
    int length = duration();
    if (length <= 0) return null;
    boolean playing = isPlaying();
    HeldTransport held = new HeldTransport(direction, playing, player, current(), length,
        Math.max(0, Math.min(length, rawPosition())));
    heldTransport = held;
    detachPreload();
    held.stepped = store.prefs.getBoolean("hold_seek_stepped", false);
    held.stepSeconds = HoldSeek.stepSeconds(store.prefs.getInt("hold_seek_seconds", 5));
    if (held.stepped) {
      held.stepCursor = held.target;
      held.speed = 1f; // In stepped mode, normal audio continues between jumps.
      held.nextStepTime = held.anchorTime;
      changed();
      return held;
    }
    float rateScale = HoldSeek.durationScale(store.prefs.getInt("hold_seek_profile", 1));
    held.speed *= rateScale;
    if (direction > 0 && playing && prepared && player != null) {
      double normalSpeed = store.prefs.getFloat("speed", 1f);
      float speed = (float) Math.min(3f, Math.max(normalSpeed + .25f, Math.max(2f, 1.5 * normalSpeed) * rateScale));
      try {
        player.setPlaybackParams(new PlaybackParams().setSpeed(speed)
            .setPitch(store.prefs.getFloat("pitch", 1f))
            .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL));
        held.speed = speed;
        held.nativeForward = true;
        changed();
        return held;
      } catch (RuntimeException ignored) {
        // Some devices reject variable speed for a particular decoder.
      }
    }
    if (playing && player != null) {
      try {
        player.pause();
      } catch (RuntimeException e) {
        heldTransport = null;
        applySpeed();
        rebuildPreload();
        return null;
      }
      if (direction < 0 && held.target > 0) {
        cancelAutoScan();
        try {
          held.reverse = new ReverseAudio(this, held.track, held.target, (float) gainScale, held.speed);
          held.reverse.start();
        } catch (RuntimeException e) {
          if (held.reverse != null) held.reverse.stop();
          held.reverse = null;
        }
      }
    }
    changed();
    return held;
  }

  boolean tickHeldTransport(HeldTransport held) {
    if (held == null || heldTransport != held || held.player != player || held.track != current()) return false;
    if (held.stepped) {
      long now = SystemClock.elapsedRealtime();
      if (!held.steppedBoundary && now >= held.nextStepTime) {
        held.nextStepTime = now + HoldSeek.STEP_REPEAT_MS;
        int target = HoldSeek.stepPosition(held.stepCursor, held.duration, held.direction,
            held.stepSeconds, held.wasPlaying);
        boolean atBoundary = held.direction < 0 ? target == 0
            : target >= Math.max(held.stepCursor, held.duration - (held.wasPlaying ? HoldSeek.STEP_TAIL_MS : 0));
        if (player != null && prepared) {
          try {
            if (atBoundary && player.isPlaying()) player.pause();
            if (target != held.stepCursor) player.seekTo(target, MediaPlayer.SEEK_CLOSEST);
          } catch (RuntimeException ignored) {}
        }
        held.target = held.stepCursor = target;
        held.steppedBoundary = atBoundary;
      }
      return true;
    }
    if (held.nativeForward) {
      if (!held.forwardAtEnd) {
        held.target = Math.max(0, Math.min(held.duration, rawPosition()));
        if (held.target >= held.duration - HoldSeek.END_MARGIN_MS) {
          try { if (player.isPlaying()) player.pause(); } catch (RuntimeException ignored) {}
          held.forwardAtEnd = true;
        }
      }
      return true;
    }
    long now = SystemClock.elapsedRealtime();
    if (held.reverse != null) {
      int present = Math.min(held.target, Math.max(0, held.reverse.positionMs()));
      if (present < held.target) held.lastReverseProgress = now;
      held.target = present;
      if (!held.reverse.failed() && (held.reverse.finished()
          || (held.reverse.started() ? now - held.lastReverseProgress < 1000
                                     : now - held.anchorTime < 1600))) return true;
      // If the decoder is unsupported or too slow to prime, continue silently from
      // the last presented frame instead of restarting or leaving the button stuck.
      held.reverse.stop();
      held.reverse = null;
      held.anchor = held.target;
      held.anchorTime = now;
    }
    held.target = HoldSeek.position(held.anchor, held.duration, now - held.anchorTime,
        held.direction, held.speed, held.wasPlaying);
    return true;
  }

  void finishHeldTransport(HeldTransport held, boolean resume) {
    if (held == null || heldTransport != held) return;
    if (!held.stepped) tickHeldTransport(held); // Releasing a stepped hold never adds another jump.
    heldTransport = null;
    if (held.reverse != null) {
      held.reverse.stop();
      held.target = Math.min(held.target, Math.max(0, held.reverse.positionMs()));
    }
    if (held.player != player || held.track != current()) return;
    int target = held.target;
    if (held.stepped && !held.steppedBoundary && held.wasPlaying && player != null) {
      // Within the inter-step interval the real player can be slightly ahead of
      // the last seek; only trust it once it is near the last requested position.
      int actual = rawPosition();
      if (Math.abs((long) actual - target) < 650) target = actual;
    }
    if (held.forwardAtEnd) target = Math.min(target, Math.max(0, held.duration - HoldSeek.END_MARGIN_MS));
    resumePosition = Math.max(0, Math.min(target, held.duration));
    boolean shouldPlay = held.wasPlaying && resume;
    if (player != null && prepared) {
      try {
        if (!held.stepped && (!held.nativeForward || held.forwardAtEnd)
            || held.stepped && held.forwardAtEnd)
          player.seekTo(resumePosition, MediaPlayer.SEEK_CLOSEST);
        if (!held.stepped)
          player.setPlaybackParams(new PlaybackParams()
              .setSpeed(store.prefs.getFloat("speed", 1f)).setPitch(store.prefs.getFloat("pitch", 1f)));
      } catch (RuntimeException ignored) {}
      try {
        // Applying playback params can start a paused MediaPlayer.
        if (shouldPlay && !player.isPlaying()) player.start();
        else if (!shouldPlay && player.isPlaying()) player.pause();
      } catch (RuntimeException ignored) {}
    }
    store.prefs.edit().putInt("queue_index", index).putInt("queue_pos", resumePosition).apply();
    if (shouldPlay) refreshAutoScan();
    rebuildPreload();
    changed();
  }

  int duration() {
    try {
      if (prepared && player != null) return player.getDuration();
    } catch (Exception ignored) {
    }
    Track t = current();
    return t == null ? 0 : (int) Math.min(Integer.MAX_VALUE, t.duration);
  }

  void replaceQueue(List<Track> list, int selected) {
    if (list.isEmpty() || selected < 0 || selected >= list.size()) return;
    playNext.clear();
    queue = new ArrayList<>(list);
    index = selected;
    reorder();
    load(index, 0, true);
    saveQueue();
  }

  void enqueue(Track t, boolean playNext) {
    int where = playNext && index >= 0 ? index + 1 : queue.size();
    queue.add(where, t);
    this.playNext.inserted(where, playNext && index >= 0);
    randomOrder.reset();
    if (index < 0) {
      index = 0;
      resumePosition = 0;
      reorder();
    } else if (shuffle && !randomActive()) {
      for (int j = 0; j < order.size(); j++)
        if (order.get(j) >= where) order.set(j, order.get(j) + 1);
      if (playNext) order.add(order.indexOf(index) + 1, where);
      else order.add(where);
    } else reorder();
    saveQueue();
    rebuildPreload();
    changed();
  }

  void remove(int at) {
    if (at < 0 || at >= queue.size()) return;
    int replacement = at == index ? nextIndex(true) : index;
    if (replacement == index && at == index) replacement = -1;
    int oldPosition = order.indexOf(at);
    if (at == index && replacement < 0 && oldPosition > 0)
      replacement = order.get(oldPosition - 1);
    boolean currentRemoved = at == index;
    boolean active = reportsPlaying() || loading;
    queue.remove(at);
    playNext.removed(at);
    randomOrder.reset();
    FooyinLogic.removeFromOrder(order, at);
    index = replacement > at ? replacement - 1 : replacement;
    if (queue.isEmpty()) {
      index = -1;
      stopPlayback();
    } else if (currentRemoved) {
      if (index < 0) index = order.get(0);
      load(index, 0, active);
    } else rebuildPreload();
    saveQueue();
    changed();
  }

  void clearQueue() {
    randomOrder.reset();
    queue.clear();
    playNext.clear();
    index = -1;
    order.clear();
    stopPlayback();
    saveQueue();
    changed();
  }

  boolean randomActive() {
    return shuffle && store.prefs.getBoolean("random_instead_of_shuffle", false);
  }

  void reorder() {
    randomOrder.reset();
    order.clear();
    if (shuffle && !randomActive()) order = FooyinLogic.shuffle(queue.size(), index, new Random());
    else for (int i = 0; i < queue.size(); i++) order.add(i);
  }

  void shuffleControlChanged() {
    reorder();
    saveQueue();
    applyGain();
    rebuildPreload();
    changed();
  }

  void toggleShuffle() {
    shuffle = !shuffle;
    shuffleControlChanged();
  }

  void cycleRepeat() {
    randomOrder.reset();
    repeat = (repeat + 1) % 3;
    store.prefs.edit().putInt("repeat", repeat).apply();
    rebuildPreload();
    changed();
  }

  int nextIndex(boolean manual) {
    int priority = playNext.peek(manual, repeat);
    if (priority >= 0 && priority < queue.size() && priority != index) return priority;
    if (randomActive()) return randomOrder.next(queue, index, manual, repeat);
    if (queue.isEmpty() || index < 0) return -1;
    if (repeat == 2 && !manual) return index;
    int at = order.indexOf(index);
    if (at >= 0 && at + 1 < order.size()) return order.get(at + 1);
    return repeat == 1 || (manual && repeat == 2) ? order.get(0) : -1;
  }

  void next(boolean manual) {
    int n = nextIndex(manual);
    if (n < 0) {
      if (!manual) {
        pause();
        resumePosition = 0;
        seek(0);
        savePosition();
      }
      return;
    }
    load(n, 0, true);
    saveQueue();
  }

  void previous() {
    finishHeldTransport(heldTransport, true);
    if (randomActive()) {
      int previous = randomOrder.next(queue, index, true, repeat);
      if (previous >= 0) {
        load(previous, 0, true);
        saveQueue();
      }
      return;
    }
    if (position() > 3000) {
      seek(0);
      return;
    }
    int at = order.indexOf(index);
    if (at > 0) {
      load(order.get(at - 1), 0, true);
      saveQueue();
    } else seek(0);
  }

  void select(int i) {
    if (i >= 0 && i < queue.size()) {
      load(i, 0, true);
      saveQueue();
    }
  }

  void play() {
    finishHeldTransport(heldTransport, false);
    if (current() == null) return;
    error = "";
    if (loading) return;
    if (player == null || !prepared) {
      load(index, resumePosition, true);
      return;
    }
    if (!ensureForeground()) return;
    if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
      error = "Audio focus unavailable";
      changed();
      return;
    }
    scanPlaybackBusy = true;
    try {
      player.start();
      refreshAutoScan();
      rebuildPreload();
    } catch (Exception e) {
      error = "Unable to start playback";
    }
    changed();
  }

  void pause() {
    finishHeldTransport(heldTransport, false);
    wasPlayingOnLoss = false;
    if (loading) {
      releasePlayer();
      loading = false;
    }
    try {
      if (player != null && prepared && player.isPlaying()) player.pause();
    } catch (Exception ignored) {
    }
    savePosition();
    audio.abandonAudioFocusRequest(focus);
    changed();
  }

  void toggle() {
    if (reportsPlaying() || loading) pause();
    else play();
  }

  void stopPlayback() {
    cancelAutoScan();
    releasePlayer();
    prepared = false;
    loading = false;
    resumePosition = 0;
    audio.abandonAudioFocusRequest(focus);
    savePosition();
    stopForeground(STOP_FOREGROUND_REMOVE);
    started = false;
    stopSelf();
    scanPlaybackBusy = false;
    updateSession();
    broadcast();
  }

  void seek(int pos) {
    finishHeldTransport(heldTransport, true);
    resumePosition = Math.max(0, Math.min(duration(), pos));
    try {
      if (prepared && player != null) player.seekTo(resumePosition, MediaPlayer.SEEK_CLOSEST);
    } catch (Exception ignored) {
    }
    savePosition();
    changed();
  }

  private void load(int i, int pos, boolean auto) {
    randomOrder.reset();
    cancelAutoScan();
    releasePlayer();
    index = i;
    playNext.started(i);
    resumePosition = Math.max(0, pos);
    error = "";
    currentTags = new FooyinLogic.Gain();
    gainScale = 1;
    Track t = current();
    if (t == null) {
      changed();
      return;
    }
    if (!auto) {
      changed();
      return;
    }
    if (!ensureForeground()) {
      changed();
      return;
    }
    loading = true;
    scanPlaybackBusy = true;
    prepared = false;
    MediaPlayer mp = new MediaPlayer();
    player = mp;
    try {
      mp.setAudioAttributes(attrs());
      mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
      mp.setDataSource(this, t.contentUri());
      mp.setOnPreparedListener(
          p -> {
            if (player != p) return;
            prepared = true;
            loading = false;
            setupEq();
            applyGain();
            if (resumePosition > 0)
              p.seekTo(Math.min(resumePosition, p.getDuration()), MediaPlayer.SEEK_CLOSEST);
            if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
              p.start();
              refreshAutoScan();
              applySpeed();
              store.played(t);
            } else error = "Audio focus unavailable";
            rebuildPreload();
            changed();
          });
      mp.setOnCompletionListener(this::completed);
      mp.setOnErrorListener(
          (p, w, x) -> {
            if (p == player) {
              error = "Cannot play this file (" + w + "/" + x + ")";
              releasePlayer();
              loading = false;
              changed();
            }
            return true;
          });
      mp.prepareAsync();
      fetchTags(t, mp);
    } catch (Exception e) {
      error = "Cannot open: " + t.name;
      releasePlayer();
      loading = false;
      changed();
    }
    changed();
  }

  private void fetchTags(Track t, MediaPlayer mp) {
    FooyinLogic.Gain cached = tagCache.get(t.uri);
    if (cached != null) {
      if (player == mp) {
        currentTags = cached;
        applyGain();
        refreshAutoScan();
      }
      return;
    }
    io.execute(
        () -> {
          FooyinLogic.Gain g = TagReader.read(this, t);
          handler.post(
              () -> {
                tagCache.put(t.uri, g);
                if (player == mp) {
                  currentTags = g;
                  applyGain();
                  refreshAutoScan();
                  changed();
                }
              });
        });
  }

  private void completed(MediaPlayer p) {
    if (p != player) return;
    if (heldTransport != null && heldTransport.player == p) {
      if (heldTransport.nativeForward || heldTransport.stepped) {
        heldTransport.target = Math.max(0, heldTransport.duration - HoldSeek.END_MARGIN_MS);
        heldTransport.forwardAtEnd = true;
        heldTransport.steppedBoundary = true;
      }
      return;
    }
    int n = nextIndex(false);
    if (n >= 0 && preloaded != null && preloadReady && preloadedIndex == n) {
      MediaPlayer old = player;
      player = preloaded;
      preloaded = null;
      if (separatePreload) {
        gainEffect.release();
        gainEffect = preloadGainEffect;
        preloadGainEffect = new SessionBoost();
        if (eq != null) eq.release();
        eq = preloadEq;
        preloadEq = null;
      }
      separatePreload = false;
      preloadedIndex = -1;
      preloadReady = false;
      old.release();
      randomOrder.reset();
      index = n;
      playNext.started(n);
      resumePosition = 0;
      prepared = true;
      loading = false;
      currentTags = tagCache.getOrDefault(current().uri, new FooyinLogic.Gain());
      applyGain();
      player.setOnCompletionListener(this::completed);
      MediaPlayer now = player;
      now.setOnErrorListener(
          (q, w, x) -> {
            if (q == player) {
              error = "Playback error";
              releasePlayer();
              changed();
            }
            return true;
          });
      if (!isPlaying())
        try {
          player.start();
        } catch (Exception ignored) {
        }
      applySpeed();
      store.played(current());
      refreshAutoScan();
      saveQueue();
      rebuildPreload();
      changed();
    } else next(false);
  }

  private void detachPreload() {
    if (player != null && prepared)
      try {
        player.setNextMediaPlayer(null);
      } catch (Exception ignored) {
      }
    preloadGainEffect.release();
    preloadGainEffect = new SessionBoost();
    if (preloadEq != null) {
      try { preloadEq.release(); } catch (RuntimeException ignored) {}
      preloadEq = null;
    }
    separatePreload = false;
    if (preloaded != null) {
      try {
        preloaded.release();
      } catch (Exception ignored) {
      }
      preloaded = null;
    }
    preloadedIndex = -1;
    preloadReady = false;
  }

  void rebuildPreload() {
    if (heldTransport != null) return;
    detachPreload();
    if (player == null
        || !prepared
        || !store.prefs.getBoolean("preload", true)
        || store.prefs.getFloat("speed", 1f) != 1f
        || store.prefs.getFloat("pitch", 1f) != 1f) return;
    int n = nextIndex(false);
    if (n < 0 || n == index) return;
    Track t = queue.get(n);
    try {
      MediaPlayer p = new MediaPlayer();
      preloaded = p;
      preloadedIndex = n;
      p.setAudioAttributes(attrs());
      separatePreload = wantsBoostSession();
      // A positive-gain insert affects the entire audio session. Do not let
      // a preloaded song's gain reach the current player or vice versa.
      if (!separatePreload) p.setAudioSessionId(player.getAudioSessionId());
      p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
      p.setDataSource(this, t.contentUri());
      p.setOnPreparedListener(
          q -> {
            if (preloaded != q || player == null || !prepared) return;
            preloadReady = true;
            if (separatePreload) {
              preloadEq = createEq(q);
            }
            applyPreloadGain();
            try {
              player.setNextMediaPlayer(q);
            } catch (Exception ignored) {
              detachPreload();
            }
          });
      p.setOnErrorListener(
          (q, w, x) -> {
            if (q == preloaded) detachPreload();
            return true;
          });
      p.prepareAsync();
      if (!tagCache.containsKey(t.uri))
        io.execute(
            () -> {
              FooyinLogic.Gain g = TagReader.read(this, t);
              handler.post(
                  () -> {
                    tagCache.put(t.uri, g);
                    if (current() != null && current().uri.equals(t.uri)) {
                      currentTags = g;
                      applyGain();
                      refreshAutoScan();
                      changed();
                    } else applyPreloadGain();
                  });
            });
    } catch (Exception e) {
      detachPreload();
    }
  }

  void applyPreloadGain() {
    if (preloaded != null && preloadReady && preloadedIndex >= 0 && preloadedIndex < queue.size()) {
      Track t = queue.get(preloadedIndex);
      double target = scale(scanner.effective(t, tagCache.getOrDefault(t.uri, new FooyinLogic.Gain())));
      try {
        if (separatePreload) {
          preloadGainEffect.apply(preloaded.getAudioSessionId(), target, store.prefs, preloadEq);
          setEqBands(preloadEq, !preloadGainEffect.fullEqActive());
        }
        float vol = (float) Math.min(1, target);
        preloaded.setVolume(vol, vol);
      } catch (Exception ignored) {
      }
    }
  }

  private void releasePlayer() {
    HeldTransport held = heldTransport;
    heldTransport = null;
    if (held != null && held.reverse != null) held.reverse.stop();
    detachPreload();
    gainEffect.release();
    gainEffect = new SessionBoost();
    boostUnavailable = false;
    if (eq != null) {
      try {
        eq.release();
      } catch (Exception ignored) {
      }
      eq = null;
    }
    if (player != null) {
      try {
        player.release();
      } catch (Exception ignored) {
      }
      player = null;
    }
    prepared = false;
    loading = false;
  }

  void cancelAutoScan() {
    autoGeneration++;
    if (autoJob != null) autoJob.cancel(true);
    autoJob = null;
    autoUri = "";
  }

  void refreshAutoScan() {
    Track t = current();
    if (GainScanService.active() || !store.prefs.getBoolean("rg_auto", false) || t == null) {
      cancelAutoScan();
      return;
    }
    boolean truePeak = scanner.truePeaks();
    String scanKey = t.uri + "\u001f" + truePeak;
    if (autoUri.equals(scanKey)) return;
    if (autoJob != null) cancelAutoScan();
    if (!isPlaying() || autoWorker.isShutdown() || autoFailed.contains(scanKey)) return;
    FooyinLogic.Gain embedded = tagCache.get(t.uri);
    if (embedded == null || !scanner.needsScan(t, embedded, truePeak)) return;
    int generation = ++autoGeneration;
    autoUri = scanKey;
    autoJob = autoWorker.submit(() -> {
      android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
      int result;
      try { result = scanner.scan(t, embedded, truePeak); }
      catch (CancellationException e) { return; }
      handler.post(() -> {
        if (generation != autoGeneration) return;
        autoJob = null;
        autoUri = "";
        if (result == GainScanner.UNAVAILABLE) autoFailed.add(scanKey);
        applyGain();
        changed();
      });
    });
  }

  FooyinLogic.Gain effectiveTags() {
    return scanner.effective(current(), currentTags);
  }

  void applyGain() {
    double requested = scale(effectiveTags());
    gainScale = Math.min(1, requested);
    boostUnavailable = false;
    if (preloaded != null && separatePreload != wantsBoostSession()) rebuildPreload();
    try {
      if (player != null) {
        if (prepared) {
          boolean supported = gainEffect.apply(player.getAudioSessionId(), requested, store.prefs, eq);
          setEqBands(eq, !gainEffect.fullEqActive());
          boostUnavailable = requested > 1 && !supported;
          if (supported) gainScale = requested;
        }
        float volume = (float) Math.min(1, requested);
        player.setVolume(volume, volume);
      }
    } catch (RuntimeException ignored) {}
    HeldTransport held = heldTransport;
    if (held != null && held.reverse != null) held.reverse.setVolume((float) gainScale);
    applyPreloadGain();
  }

  private boolean wantsBoostSession() {
    return !store.prefs.getString("rg_mode", "Off").equals("Off")
        && store.prefs.getBoolean("rg_apply", true)
        && store.prefs.getBoolean("rg_boost", true);
  }

  private double scale(FooyinLogic.Gain tags) {
    return FooyinLogic.gain(
        tags,
        store.prefs.getString("rg_mode", "Off"),
        shuffle,
        store.prefs.getBoolean("rg_apply", true),
        store.prefs.getBoolean("rg_clip", true),
        store.prefs.getFloat("rg_preamp", 0),
        store.prefs.getFloat("rg_untagged", 0),
        store.prefs.getBoolean("rg_boost", true),
        scanner.truePeaks());
  }

  private Equalizer createEq(MediaPlayer source) {
    try { return new Equalizer(0, source.getAudioSessionId()); }
    catch (RuntimeException unavailable) { return null; }
  }

  private void setupEq() {
    if (eq != null) eq.release();
    eq = createEq(player);
  }

  void setSleep(int minutes) {
    handler.removeCallbacks(sleepAction);
    sleepEnds = minutes == 0 ? 0 : SystemClock.elapsedRealtime() + minutes * 60000L;
    if (minutes > 0) handler.postDelayed(sleepAction, minutes * 60000L);
    changed();
  }

  void applySpeed() {
    if (heldTransport != null) return;
    try {
      if (player != null && prepared) {
        boolean playing = isPlaying();
        player.setPlaybackParams(
            new PlaybackParams()
                .setSpeed(store.prefs.getFloat("speed", 1f))
                .setPitch(store.prefs.getFloat("pitch", 1f)));
        if (!playing) player.pause();
      }
    } catch (Exception ignored) {
    }
  }

  void applyEq() { applyGain(); }

  boolean fullEqFallback() { return gainEffect.fullEqUnavailable(); }

  private void setEqBands(Equalizer effect, boolean useDevice) {
    try {
      if (effect != null) {
        if (!useDevice || !store.prefs.getBoolean("eq_enabled", false)) {
          if (effect.getEnabled()) effect.setEnabled(false);
          return;
        }
        short[] range = effect.getBandLevelRange();
        for (short i = 0; i < effect.getNumberOfBands(); i++) {
          int level = store.prefs.getInt("eq_" + i, 0);
          effect.setBandLevel(i, (short) Math.max(range[0], Math.min(range[1], level)));
        }
        if (!effect.getEnabled()) effect.setEnabled(true);
      }
    } catch (Exception ignored) {}
  }

  private void focusChanged(int change) {
    if (change == AudioManager.AUDIOFOCUS_LOSS) {
      pause();
    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
      wasPlayingOnLoss = reportsPlaying();
      finishHeldTransport(heldTransport, false);
      if (wasPlayingOnLoss) {
        try {
          player.pause();
        } catch (Exception ignored) {
        }
        changed();
      }
    } else if (change == AudioManager.AUDIOFOCUS_GAIN && wasPlayingOnLoss) {
      wasPlayingOnLoss = false;
      play();
    }
  }

  void saveQueue() {
    store.prefs.edit()
        .putString("queue", LibraryStore.encodeTracks(queue))
        .putString("queue_order", shuffle && !randomActive() ? FooyinLogic.encodeOrder(order) : "")
        .putString("queue_play_next", playNext.save())
        .putBoolean("shuffle", shuffle)
        .putInt("queue_index", index)
        .putInt("queue_pos", position())
        .apply();
  }

  void savePosition() {
    store.prefs.edit().putInt("queue_index", index).putInt("queue_pos", position()).apply();
  }

  private PendingIntent action(String a) {
    return PendingIntent.getService(
        this,
        a.hashCode(),
        new Intent(this, PlaybackService.class).setAction(a),
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private PendingIntent open() {
    return PendingIntent.getActivity(
        this,
        10,
        new Intent(this, FooyangActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  Bitmap currentArtwork() {
    Track t = current();
    return t == null || artworkRequest.needsLoad(t.uri) ? null : mediaArtwork;
  }

  void refreshArtworkForAlbum(String key) {
    Track item = current();
    if (item != null && CoverArt.key(item).equals(key)) {
      synchronizeArtwork(item, true);
      changed();
    }
  }

  private void synchronizeArtwork(Track item, boolean force) {
    String uri = item == null ? null : item.uri;
    if (!force && !artworkRequest.needsLoad(uri)) return;
    final long request = artworkRequest.begin(uri);
    if (artworkTask != null) artworkTask.cancel(true);
    mediaArtwork = null;
    if (item == null || destroyed) return;

    ArrayList<Track> candidates = new ArrayList<>();
    if (!item.album.equals("Unknown album")) {
      HashSet<String> seen = new HashSet<>();
      seen.add(item.uri);
      for (Track queued : queue) {
        if (candidates.size() >= 4) break;
        if (queued.albumKey().equals(item.albumKey()) && seen.add(queued.uri)) candidates.add(queued);
      }
    }
    artworkTask = artworkWorker.submit(() -> {
      Bitmap cover = CoverArt.single(this, item, SYSTEM_ART_SIZE);
      for (Track other : candidates) {
        if (cover != null || Thread.currentThread().isInterrupted()) break;
        cover = CoverArt.single(this, other, SYSTEM_ART_SIZE);
      }
      if (cover == null && !Thread.currentThread().isInterrupted())
        cover = CoverArt.mediaAlbum(this, item, SYSTEM_ART_SIZE);
      if (Thread.currentThread().isInterrupted()) return;
      final Bitmap result;
      try { result = CoverArt.bounded(cover, SYSTEM_ART_SIZE); }
      catch (RuntimeException e) { return; }
      if (result == null) return;
      handler.post(() -> {
        Track now = current();
        if (!destroyed && now != null && now.uri.equals(uri) && artworkRequest.accepts(uri, request)) {
          mediaArtwork = result;
          changed();
        }
      });
    });
  }

  Notification notification() {
    Track t = current();
    synchronizeArtwork(t, false);
    return new Notification.Builder(this, "playback")
        .setSmallIcon(EmblemChoice.fromId(
            store.prefs.getInt(EmblemChoice.KEY, EmblemChoice.DRAGON.id)).smallIcon)
        .setLargeIcon(mediaArtwork)
        .setContentTitle(t == null ? "Fooyang" : t.title)
        .setContentText(t == null ? "Nothing playing" : t.artist)
        .setContentIntent(open())
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setOngoing(reportsPlaying() || loading)
        .setOnlyAlertOnce(true)
        .addAction(
            new Notification.Action.Builder(
                    android.R.drawable.ic_media_previous, "Previous", action("prev"))
                .build())
        .addAction(
            new Notification.Action.Builder(
                    reportsPlaying() || loading
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play,
                    reportsPlaying() || loading ? "Pause" : "Play",
                    action(reportsPlaying() || loading ? "pause" : "play"))
                .build())
        .addAction(
            new Notification.Action.Builder(
                    android.R.drawable.ic_media_next, "Next", action("next"))
                .build())
        .addAction(
            new Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel, "Stop", action("stop"))
                .build())
        .setStyle(
            new Notification.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2))
        .build();
  }

  private boolean ensureForeground() {
    try {
      startForeground(44, notification());
      started = true;
      return true;
    } catch (Exception e) {
      error = "Android blocked the playback service. Open the app and try again.";
      return false;
    }
  }

  private void updateSession() {
    Track t = current();
    synchronizeArtwork(t, false);
    MediaMetadata.Builder metadata = new MediaMetadata.Builder();
    if (t != null)
      metadata
          .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
          .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
          .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
          .putLong(MediaMetadata.METADATA_KEY_DURATION, duration());
    if (t != null && mediaArtwork != null) {
      metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, mediaArtwork);
      metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, mediaArtwork);
    }
    session.setMetadata(metadata.build());
    int state =
        loading
            ? PlaybackState.STATE_BUFFERING
            : reportsPlaying()
                ? PlaybackState.STATE_PLAYING
                : t == null ? PlaybackState.STATE_NONE : PlaybackState.STATE_PAUSED;
    session.setPlaybackState(
        new PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY
                    | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_SEEK_TO)
            .setState(state, position(), heldTransport != null && heldTransport.wasPlaying
                ? (heldTransport.stepped ? 1f : heldTransport.direction * heldTransport.speed)
                : isPlaying() ? 1f : 0f)
            .build());
    session.setSessionActivity(open());
  }

  private void broadcast() {
    sendBroadcast(new Intent(ACTION).setPackage(getPackageName()));
  }

  private void changed() {
    scanPlaybackBusy = loading || reportsPlaying();
    updateSession();
    if (started && current() != null)
      try {
        getSystemService(NotificationManager.class).notify(44, notification());
      } catch (Exception ignored) {
      }
    broadcast();
  }

  @Override
  public void onDestroy() {
    destroyed = true;
    if (gainScanOwner == this) {
      gainScanOwner = null;
      scanPlaybackBusy = false;
    }
    scanner.unwatch(scanSaved);
    if (artworkTask != null) artworkTask.cancel(true);
    artworkWorker.shutdownNow();
    mediaArtwork = null;
    savePosition();
    handler.removeCallbacksAndMessages(null);
    cancelAutoScan();
    autoWorker.shutdownNow();
    io.shutdownNow();
    try {
      unregisterReceiver(noisy);
    } catch (Exception ignored) {
    }
    releasePlayer();
    audio.abandonAudioFocusRequest(focus);
    session.release();
    super.onDestroy();
  }
}
