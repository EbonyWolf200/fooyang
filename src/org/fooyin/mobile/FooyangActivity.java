package org.fooyin.mobile;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.text.*;
import android.util.AtomicFile;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class FooyangActivity extends Activity {
  int bg = 0xff101318,
      panel = 0xff1b222b,
      line = 0xff323b47,
      fg = 0xffeef3f6,
      muted = 0xffa6b3bf,
      accent = 0xffa3d8ce;
  LibraryStore store;
  PlaybackService playback;
  boolean bound = false, closing = false, binding = false;
  ArrayList<Track> library = new ArrayList<>();
  final ThreadPoolExecutor thumbWorker = new ThreadPoolExecutor(
      2, 2, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
  final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(5 * 1024 * 1024) {
    @Override protected int sizeOf(String key, Bitmap image) { return image.getByteCount(); }
  };
  final LruCache<String, Boolean> missingThumbnails = new LruCache<>(700);
  final Map<String, ArrayList<Track>> artByAlbum = new HashMap<>();
  int thumbGeneration;
  int libraryTabsScrollX;
  private static final int ALLOW_UPDATE_INSTALL = 40;
  final ExecutorService updateWorker = Executors.newSingleThreadExecutor();
  boolean updateBusy, updateVisible;
  String pendingUpdate;
  AlertDialog gainProgress, libraryProgress;
  LibraryScanService.Job appliedLibraryJob;
  boolean deferredLibraryRefresh;
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  final Handler handler = new Handler(Looper.getMainLooper());
  LinearLayout root, mini;
  TextView miniTitle,
      miniSub,
      miniPlay,
      miniTime,
      status,
      nowTitle,
      nowArtist,
      nowTime,
      nowRemain,
      nowPlay,
      shuffleBtn,
      repeatBtn,
      lyricsText;
  ImageView art, miniPicture;
  TextView miniArtFallback;
  Bitmap miniArtworkShown;
  SeekBar seek;
  boolean dragging = false;
  private SeekPress seekPress;
  String category = "Tracks",
      group = null,
      screen = "library",
      sort = "Title",
      search = "",
      loadedArt = "";
  ListView list;
  Rows adapter;
  EditText searchBox;
  String coverPickKey;
  TextView queueShuffle;
  int artRequest;
  int scanGeneration = 0;
  boolean scanning = false;
  static final int AUDIO = 31, IMPORT = 32, LYRICS = 33, COVER = 34, AUDIO_RESCAN = 42,
      PICK_MUSIC_FOLDER = 43;
  String lyricsFor = "";
  final Runnable tick =
      new Runnable() {
        public void run() {
          updatePlayer();
          handler.postDelayed(this, 500);
        }
      };
  final BroadcastReceiver changed =
      new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
          if (LibraryScanService.CHANGED.equals(i.getAction())) {
            acceptManualScan();
            return;
          }
          updatePlayer();
          if (screen.equals("queue")) refreshRows();
        }
      };
  final ServiceConnection connection =
      new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
          binding = false;
          bound = true;
          playback = ((PlaybackService.LocalBinder) b).get();
          updatePlayer();
          if (screen.equals("queue")) refreshRows();
        }

        public void onServiceDisconnected(ComponentName n) {
          bound = false;
          playback = null;
        }
      };

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    coverPickKey = b == null ? null : b.getString("coverPickKey");
    pendingUpdate = b == null ? null : b.getString("pendingUpdate");
    store = new LibraryStore(this);
    reconcileEmblem();
    String oldUpdateRepo = store.prefs.getString("update_repo", null);
    if (oldUpdateRepo != null) {
      SharedPreferences.Editor edit = store.prefs.edit().remove("update_repo");
      if (!UpdateSpec.OFFICIAL_REPOSITORY.equalsIgnoreCase(oldUpdateRepo))
        edit.remove("update_checked");
      edit.apply();
    }
    sort = store.prefs.getString("sort", "Title");
    applyTheme();
    if (b != null && b.getBoolean("restoreNowPlaying")) showNow();
    else showLibrary();
    requestAudio();
  }

  @Override
  public void onStart() {
    super.onStart();
    closing = false;
    updateVisible = true;
    refreshDynamicTheme();
    IntentFilter f = new IntentFilter(PlaybackService.ACTION);
    f.addAction(LibraryScanService.CHANGED);
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(changed, f, Context.RECEIVER_NOT_EXPORTED);
    else registerReceiver(changed, f);
    binding = bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
    handler.post(tick);
    boolean applied = acceptManualScan();
    if (!applied && !scanning && !manualScanRunning()) scan();
    showScanFromIntent(getIntent());
    checkOnLaunch();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    showScanFromIntent(intent);
  }

  private void showScanFromIntent(Intent intent) {
    if (intent == null) return;
    if (LibraryScanService.OPEN.equals(intent.getAction())) {
      intent.setAction(null);
      LibraryScanService.Job libraryJob = LibraryScanService.latest();
      if (libraryJob != null) {
        acceptManualScan();
        showLibraryScanProgress(libraryJob);
      }
      return;
    }
    if (!GainScanService.OPEN.equals(intent.getAction())) return;
    intent.setAction(null);
    GainScanService.Job job = GainScanService.latest();
    if (job != null) showGainProgress(job);
    else toast("No ReplayGain scan running. Completed tracks stay saved.");
  }

  @Override
  public void onStop() {
    cancelSeekPress();
    updateVisible = false;
    super.onStop();
    handler.removeCallbacks(tick);
    try {
      unregisterReceiver(changed);
    } catch (Exception ignored) {
    }
    if (bound || binding) {
      unbindService(connection);
      bound = false;
      binding = false;
      playback = null;
    }
  }

  @Override
  public void onDestroy() {
    closing = true;
    updateWorker.shutdownNow();
    thumbWorker.shutdownNow();
    if (gainProgress != null) gainProgress.dismiss();
    if (libraryProgress != null) libraryProgress.dismiss();
    worker.shutdownNow();
    super.onDestroy();
  }

  private boolean materialYou() {
    return Build.VERSION.SDK_INT >= 31
        && "Material You".equals(store.prefs.getString("theme", "Graphite"));
  }

  private boolean systemDark() {
    int mode = getResources().getConfiguration().uiMode;
    return (mode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
  }

  private void refreshDynamicTheme() {
    if (!materialYou()) return;
    int oldBg = bg, oldPanel = panel, oldLine = line, oldFg = fg, oldMuted = muted, oldAccent = accent;
    applyTheme();
    if (bg == oldBg && panel == oldPanel && line == oldLine
        && fg == oldFg && muted == oldMuted && accent == oldAccent) return;
    switch (screen) {
      case "settings": showSettings(); break;
      case "queue": showQueue(); break;
      case "now": showNow(); break;
      default: showLibrary();
    }
  }

  void applyTheme() {
    String theme = store.prefs.getString("theme", "Graphite");
    boolean lightBars = theme.equals("Light");
    if (materialYou()) {
      boolean dark = systemDark();
      bg = getColor(dark ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_10);
      panel = getColor(dark ? android.R.color.system_neutral1_800 : android.R.color.system_neutral1_50);
      line = getColor(dark ? android.R.color.system_neutral2_700 : android.R.color.system_neutral2_200);
      fg = getColor(dark ? android.R.color.system_neutral1_50 : android.R.color.system_neutral1_900);
      muted = getColor(dark ? android.R.color.system_neutral2_200 : android.R.color.system_neutral2_700);
      accent = getColor(dark ? android.R.color.system_accent1_200 : android.R.color.system_accent1_700);
      lightBars = !dark;
    } else if (theme.equals("AMOLED Violet")) {
      bg = 0xff000000;
      panel = 0xff16121d;
      line = 0xff36274b;
      fg = 0xfff4effa;
      muted = 0xffb9aac9;
      accent = 0xffbd90ff;
    } else if (theme.equals("AMOLED")) {
      bg = 0xff000000;
      panel = 0xff111418;
      line = 0xff2a3036;
      fg = 0xfff1f4f6;
      muted = 0xffa6b0b9;
      accent = 0xffa3d8ce;
    } else if (theme.equals("Light")) {
      bg = 0xfff0f4f4;
      panel = 0xffffffff;
      line = 0xffc7d4d5;
      fg = 0xff152224;
      muted = 0xff576a6d;
      accent = 0xff226d60;
    } else {
      bg = 0xff101318;
      panel = 0xff1b222b;
      line = 0xff323b47;
      fg = 0xffeef3f6;
      muted = 0xffa6b3bf;
      accent = 0xffa3d8ce;
    }
    getWindow().setStatusBarColor(bg);
    getWindow().setNavigationBarColor(bg);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            lightBars
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                : 0);
  }

  String audioPermission() {
    return Build.VERSION.SDK_INT >= 33
        ? Manifest.permission.READ_MEDIA_AUDIO
        : Manifest.permission.READ_EXTERNAL_STORAGE;
  }

  boolean hasAudioPermission() {
    return checkSelfPermission(audioPermission()) == PackageManager.PERMISSION_GRANTED;
  }

  void requestAudio() {
    if (!hasAudioPermission()) requestPermissions(new String[] {audioPermission()}, AUDIO);
  }

  void audioPermissionAction() {
    if (hasAudioPermission()) {
      dialogBuilder().setTitle("Audio permission")
          .setMessage("Permission is already granted. Fooyang can access your local music.")
          .setPositiveButton("OK", null).show();
    } else requestAudio();
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(request, permissions, results);
    if (request == AUDIO || request == AUDIO_RESCAN) {
      boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
      if (request == AUDIO_RESCAN && granted) rescanLibrary();
      else scan();
      if (!granted && results.length > 0)
        toast("You can still add files using the file picker.");
    }
  }

  boolean manualScanRunning() {
    LibraryScanService.Job job = LibraryScanService.latest();
    return job != null && job.running();
  }

  private void applyLibrary(ArrayList<Track> result) {
    library = result;
    artByAlbum.clear();
    for (Track t : library) {
      if (t.album.equals("Unknown album")) continue;
      ArrayList<Track> group = artByAlbum.computeIfAbsent(t.albumKey(), ignored -> new ArrayList<>());
      if (group.size() < 5) group.add(t);
    }
    invalidateThumbs();
    if (screen.equals("library") || screen.equals("queue")) refreshRows();
  }

  boolean acceptManualScan() {
    LibraryScanService.Job job = LibraryScanService.latest();
    if (job == null || job.running() || job == appliedLibraryJob) return false;
    appliedLibraryJob = job;
    boolean matchesScope = job.scope.equals(store.musicScopeKey());
    boolean applyResult = job.result != null && matchesScope && !deferredLibraryRefresh;
    if (applyResult) {
      scanning = false;
      applyLibrary(job.result);
    }
    if (deferredLibraryRefresh || !matchesScope) {
      deferredLibraryRefresh = false;
      scan();
    } else if (screen.equals("library") || screen.equals("queue")) refreshRows();
    return applyResult || scanning;
  }

  void scan() {
    if (worker.isShutdown()) return;
    if (manualScanRunning()) {
      deferredLibraryRefresh = true;
      return;
    }
    int gen = ++scanGeneration;
    scanning = true;
    if (status != null && screen.equals("library")) status.setText("Scanning music…");
    worker.execute(
        () -> {
          ArrayList<Track> scanned;
          try {
            scanned = store.scan();
          } catch (Exception ex) {
            scanned = store.prefs.getBoolean(MusicSources.ONLY, false)
                ? new ArrayList<>() : store.readTracks("imports");
          }
          final ArrayList<Track> result = scanned;
          runOnUiThread(() -> {
            if (closing || gen != scanGeneration) return;
            scanning = false;
            applyLibrary(result);
          });
        });
  }

  void rescanLibrary() {
    if (!hasAudioPermission()) {
      requestPermissions(new String[] {audioPermission()}, AUDIO_RESCAN);
      return;
    }
    LibraryScanService.Job job = LibraryScanService.begin(this);
    if (job.running()) {
      scanGeneration++;
      scanning = false;
      if (screen.equals("library")) refreshRows();
    }
    showLibraryScanProgress(job);
    requestScanNotifications();
  }

  private void requestScanNotifications() {
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        && !store.prefs.getBoolean("rg_notification_asked", false)) {
      store.prefs.edit().putBoolean("rg_notification_asked", true).apply();
      requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
    }
  }

  private void showLibraryScanProgress(LibraryScanService.Job job) {
    if (libraryProgress != null) libraryProgress.dismiss();
    LinearLayout pane = column();
    pane.setPadding(dp(20), dp(12), dp(20), dp(8));
    TextView label = txt("", 14, fg);
    add(pane, label, -1, -2);
    ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    add(pane, bar, -1, 24);
    TextView hint = txt("You can hide this window and keep browsing.", 12, muted);
    add(pane, hint, -1, -2);
    AlertDialog dialog = dialogBuilder().setTitle("Rescanning music library").setView(pane)
        .setNegativeButton("Hide", null).setPositiveButton("Stop", null).create();
    dialog.show();
    libraryProgress = dialog;
    Runnable refresh = new Runnable() {
      @Override public void run() {
        if (closing || !dialog.isShowing()) return;
        boolean running = job.running();
        label.setText(running ? job.progress() : job.report());
        int total = job.total;
        bar.setIndeterminate(total <= 0);
        if (total > 0) {
          bar.setMax(total);
          bar.setProgress(Math.min(total, job.checked));
        }
        bar.setVisibility(running ? View.VISIBLE : View.GONE);
        hint.setVisibility(running ? View.VISIBLE : View.GONE);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(running ? "Hide" : "Close");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) handler.postDelayed(this, 260);
        else {
          dialog.setTitle(job.outcome);
          acceptManualScan();
        }
      }
    };
    dialog.setOnDismissListener(d -> {
      handler.removeCallbacks(refresh);
      if (libraryProgress == dialog) libraryProgress = null;
    });
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v ->
        LibraryScanService.stop(this, job));
    refresh.run();
  }

  int dp(float n) {
    return (int) (n * getResources().getDisplayMetrics().density + .5f);
  }

  GradientDrawable round(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  LinearLayout column() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  LinearLayout row() {
    LinearLayout v = new LinearLayout(this);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  TextView txt(String s, int size, int color) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.CENTER_VERTICAL);
    t.setIncludeFontPadding(true);
    return t;
  }

  TextView button(String s, Runnable callback) {
    TextView t = txt(s, 13, accent);
    t.setGravity(Gravity.CENTER);
    t.setPadding(dp(12), dp(9), dp(12), dp(9));
    t.setMinHeight(dp(44));
    t.setBackground(round(panel, 12));
    t.setOnClickListener(v -> callback.run());
    return t;
  }

  void add(LinearLayout l, View v, int width, int height) {
    l.addView(
        v,
        new LinearLayout.LayoutParams(
            width < 0 ? width : dp(width), height < 0 ? height : dp(height)));
  }

  void space(LinearLayout l, int size) {
    View v = new View(this);
    if (l.getOrientation() == LinearLayout.VERTICAL) add(l, v, -1, size);
    else add(l, v, size, 1);
  }

  void weight(LinearLayout l, View v) {
    if (l.getOrientation() == LinearLayout.VERTICAL)
      l.addView(v, new LinearLayout.LayoutParams(-1, 0, 1));
    else l.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    state.putString("coverPickKey", coverPickKey);
    state.putString("pendingUpdate", pendingUpdate);
    state.putBoolean("restoreNowPlaying", "now".equals(screen));
  }

  void base(String page) {
    cancelSeekPress();
    screen = page;
    thumbWorker.getQueue().clear();
    miniTitle =
        miniSub =
            miniPlay =
                miniTime =
                    nowTitle =
                        nowArtist =
                            nowTime =
                                nowRemain = nowPlay = shuffleBtn = repeatBtn = lyricsText = null;
    art = miniPicture = null;
    miniArtFallback = null;
    miniArtworkShown = null;
    seek = null;
    loadedArt = "";
    artRequest++;
    queueShuffle = null;
    dragging = false;
    list = null;
    adapter = null;
    status = null;
    root = column();
    root.setBackgroundColor(bg);
    root.setPadding(dp(16), dp(8), dp(16), dp(10));
    setContentView(root);
    if (Build.VERSION.SDK_INT >= 30)
      root.setOnApplyWindowInsetsListener(
          (v, insets) -> {
            android.graphics.Insets b =
                insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(dp(16) + b.left, dp(8) + b.top, dp(16) + b.right, dp(10) + b.bottom);
            return insets;
          });
    root.requestApplyInsets();
  }

  void header(String name, boolean back) {
    LinearLayout h = row();
    if (back) {
      add(h, button("‹", () -> showLibrary()), 44, 44);
      space(h, 10);
    }
    LinearLayout titles = column();
    TextView a = txt(name, 26, fg);
    a.setTypeface(null, Typeface.BOLD);
    add(titles, a, -1, -2);
    if (name.equals("Fooyang")) add(titles, txt("MOBILE", 10, muted), -1, -2);
    weight(h, titles);
    if (name.equals("Fooyang")) {
      add(h, button("⚙", this::showSettings), 48, 44);
    }
    add(root, h, -1, -2);
    space(root, 10);
  }

  private FrameLayout libraryTabScroller(HorizontalScrollView scroller, LinearLayout tabs) {
    FrameLayout strip = new FrameLayout(this);
    strip.addView(scroller, -1, -1);
    TextView left = tabScrollChevron(scroller, -1);
    TextView right = tabScrollChevron(scroller, 1);
    strip.addView(left, new FrameLayout.LayoutParams(dp(32), dp(44), Gravity.LEFT | Gravity.CENTER_VERTICAL));
    strip.addView(right, new FrameLayout.LayoutParams(dp(32), dp(44), Gravity.RIGHT | Gravity.CENTER_VERTICAL));
    Runnable sync = () -> {
      left.setVisibility(scroller.canScrollHorizontally(-1) ? View.VISIBLE : View.INVISIBLE);
      right.setVisibility(scroller.canScrollHorizontally(1) ? View.VISIBLE : View.INVISIBLE);
    };
    left.setVisibility(View.INVISIBLE);
    right.setVisibility(View.INVISIBLE);
    scroller.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
      if (scroller.isAttachedToWindow()) libraryTabsScrollX = x;
      sync.run();
    });
    final int savedX = libraryTabsScrollX;
    scroller.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> sync.run());
    tabs.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> sync.run());
    scroller.post(() -> {
      if (!scroller.isAttachedToWindow()) return;
      if (savedX > 0) scroller.scrollTo(savedX, 0);
      sync.run();
    });
    return strip;
  }

  private TextView tabScrollChevron(HorizontalScrollView scroller, int direction) {
    TextView arrow = txt(direction < 0 ? "‹" : "›", 21, accent);
    arrow.setGravity(Gravity.CENTER);
    GradientDrawable pill = round(bg, 11);
    pill.setStroke(dp(1), line);
    arrow.setBackground(pill);
    arrow.setContentDescription(direction < 0
        ? "Show more library categories to the left" : "Show more library categories to the right");
    arrow.setFocusable(true);
    arrow.setOnClickListener(v ->
        scroller.smoothScrollBy(direction * Math.max(dp(80), scroller.getWidth() / 2), 0));
    arrow.setAccessibilityDelegate(new View.AccessibilityDelegate() {
      @Override public void onInitializeAccessibilityNodeInfo(View host,
          android.view.accessibility.AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(host, info);
        info.setClassName(Button.class.getName());
      }
    });
    return arrow;
  }

  void showLibrary() {
    base("library");
    header("Fooyang", false);
    HorizontalScrollView h = new HorizontalScrollView(this);
    h.setHorizontalScrollBarEnabled(false);
    LinearLayout tabs = row();
    for (String cat : LibraryCategories.restore(store.prefs.getString("library_category_order", ""))) {
      TextView b =
          button(
              cat,
              () -> {
                category = cat;
                group = null;
                search = "";
                showLibrary();
              });
      if (cat.equals(category)) {
        b.setBackground(round(accent, 12));
        b.setTextColor(bg);
      }
      add(tabs, b, -2, 44);
      space(tabs, 6);
    }
    h.addView(tabs);
    add(root, libraryTabScroller(h, tabs), -1, 46);
    space(root, 6);
    if (category.equals("Folders")) addStorageDropdown();
    LinearLayout searchRow = row();
    searchBox = new EditText(this);
    searchBox.setSingleLine();
    searchBox.setTextColor(fg);
    searchBox.setHintTextColor(muted);
    searchBox.setTextSize(15);
    searchBox.setHint("Search music");
    searchBox.setText(search);
    searchBox.setPadding(dp(12), dp(7), dp(12), dp(7));
    searchBox.setBackground(round(panel, 12));
    searchBox.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
    weight(searchRow, searchBox);
    space(searchRow, 8);
    add(searchRow, button("Sort", this::sortMenu), 58, 44);
    add(root, searchRow, -1, -2);
    searchBox.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int before, int count) {
            search = s.toString();
            refreshRows();
          }

          public void afterTextChanged(Editable e) {}
        });
    root.setFocusableInTouchMode(true);
    root.requestFocus();
    if (group != null) {
      LinearLayout g = row();
      add(
          g,
          button(
              "‹",
              () -> {
                group = null;
                search = "";
                showLibrary();
              }),
          44,
          44);
      space(g, 8);
      TextView gt = txt(displayGroup(group), 18, fg);
      gt.setMaxLines(2);
      weight(g, gt);
      add(g, button("Play all", () -> playVisible(false)), 76, 44);
      add(root, g, -1, -2);
    }
    LinearLayout info = row();
    status = txt("Scanning music…", 12, muted);
    weight(info, status);
    add(info, button(orderLabel() + " all", () -> playVisible(true)), 100, 40);
    add(root, info, -1, -2);
    list = new ListView(this);
    list.setDivider(null);
    list.setCacheColorHint(Color.TRANSPARENT);
    list.setPadding(0, dp(3), 0, dp(4));
    adapter = new Rows();
    list.setAdapter(adapter);
    weight(root, list);
    list.setOnItemClickListener((p, v, pos, id) -> selectRow(adapter.items.get(pos)));
    list.setOnItemLongClickListener(
        (p, v, pos, id) -> {
          longRow(adapter.items.get(pos));
          return true;
        });
    buildMini();
    refreshRows();
    updatePlayer();
  }

  void buildMini() {
    space(root, 6);
    mini = row();
    mini.setBackground(round(panel, 16));
    mini.setPadding(dp(12), dp(8), dp(9), dp(8));
    FrameLayout artTile = new FrameLayout(this);
    artTile.setBackground(round(bg, 12));
    artTile.setClipToOutline(true);
    artTile.setContentDescription("Open Now Playing");
    miniArtFallback = txt("♫", 25, accent);
    miniArtFallback.setGravity(Gravity.CENTER);
    miniArtFallback.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    artTile.addView(miniArtFallback, -1, -1);
    miniPicture = new ImageView(this);
    miniPicture.setScaleType(ImageView.ScaleType.CENTER_CROP);
    miniPicture.setVisibility(View.INVISIBLE);
    miniPicture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    artTile.addView(miniPicture, -1, -1);
    add(mini, artTile, 46, 46);
    space(mini, 10);
    LinearLayout words = column();
    miniTitle = txt("Nothing playing", 15, fg);
    miniTitle.setMaxLines(1);
    miniTitle.setEllipsize(TextUtils.TruncateAt.END);
    miniSub = txt("Choose a track", 12, muted);
    miniSub.setMaxLines(1);
    miniSub.setEllipsize(TextUtils.TruncateAt.END);
    add(words, miniTitle, -1, -2);
    add(words, miniSub, -1, -2);
    weight(mini, words);
    words.setOnClickListener(v -> showNow());
    artTile.setOnClickListener(v -> showNow());
    space(mini, 5);
    miniPlay = button("▶", this::toggle);
    miniPlay.setTextSize(20);
    add(mini, miniPlay, 46, 48);
    add(
        mini,
        button(
            "≫",
            () -> {
              if (playback != null) {
                startPlaybackService();
                playback.next(true);
              }
            }),
        42,
        48);
    add(root, mini, -1, -2);
  }

  void libraryMenu() {
    String[] opts = {
      "Scan library",
      "Grant audio permission",
      "Import audio files",
      "Create playlist",
      "Settings",
      "About Fooyang"
    };
    dialogBuilder()
        .setTitle("Library")
        .setItems(
            opts,
            (d, p) -> {
              switch (p) {
                case 0:
                  rescanLibrary();
                  break;
                case 1:
                  audioPermissionAction();
                  break;
                case 2:
                  pickAudio();
                  break;
                case 3:
                  createPlaylist(null);
                  break;
                case 4:
                  showSettings();
                  break;
                case 5:
                  about();
                  break;
              }
            })
        .show();
  }

  void sortMenu() {
    String[] all = {
      "Title",
      "Artist",
      "Album / track",
      "Folder / file",
      "Year",
      "Duration",
      "Recently played",
      "Most played",
      "Rating"
    };
    int i = Arrays.asList(all).indexOf(sort);
    dialogBuilder()
        .setTitle("Sort tracks")
        .setSingleChoiceItems(
            all,
            i,
            (d, p) -> {
              sort = all[p];
              store.prefs.edit().putString("sort", sort).apply();
              refreshRows();
              d.dismiss();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private String folderStorage() {
    return FolderLocation.selection(store.prefs.getString("folder_storage", FolderLocation.BOTH));
  }

  private void addStorageDropdown() {
    LinearLayout line = row();
    weight(line, txt("Storage", 13, muted));
    String current = folderStorage();
    ListPopupWindow menu = new ListPopupWindow(this);
    TextView trigger = button(current + " ▾", menu::show);
    trigger.setContentDescription("Folder storage: " + current + ". Choose storage");
    trigger.setGravity(Gravity.CENTER);
    add(line, trigger, 114, 44);
    add(root, line, -1, -2);
    space(root, 6);

    String[] values = {FolderLocation.INTERNAL, FolderLocation.EXTERNAL, FolderLocation.BOTH};
    String[] labels = {"Internal", "External (SD / USB)", "Both"};
    menu.setAnchorView(trigger);
    menu.setDropDownGravity(Gravity.END);
    menu.setWidth(dp(190));
    menu.setModal(true);
    menu.setBackgroundDrawable(round(panel, 12));
    menu.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
      @Override public View getView(int position, View recycled, ViewGroup parent) {
        String label = labels[position];
        boolean active = values[position].equals(current);
        TextView row = txt(label + (active ? " ✓" : ""), 15, active ? accent : fg);
        row.setPadding(dp(14), 0, dp(14), 0);
        row.setMinHeight(dp(46));
        return row;
      }
    });
    menu.setOnItemClickListener((parent, view, index, id) -> {
      menu.dismiss();
      if (values[index].equals(current)) return;
      store.prefs.edit().putString("folder_storage", values[index]).apply();
      group = null;
      showLibrary();
    });
  }

  String displayGroup(String key) {
    if (category.equals("Folders")) return FolderLocation.display(key);
    return category.equals("Albums") && key.contains("\u001f")
        ? key.substring(key.indexOf('\u001f') + 1)
        : key;
  }

  String groupKey(Track t) {
    switch (category) {
      case "Albums":
        return t.albumKey();
      case "Artists":
        return t.artist;
      case "Album artists":
        return t.albumArtist;
      case "Folders":
        return t.folder;
      case "Genres":
        return t.genre;
      default:
        return "";
    }
  }

  ArrayList<Track> visibleTracks() {
    ArrayList<Track> source = new ArrayList<>();
    if (category.equals("Playlists") && group != null) {
      if (group.equals("♥ Favorites")) {
        for (Track t : library) if (store.fav(t)) source.add(t);
      } else if (group.equals("Recently played")) {
        for (Track t : library) if (store.prefs.getLong("recent:" + t.uri, 0) > 0) source.add(t);
      } else source.addAll(store.playlists().getOrDefault(group, new ArrayList<>()));
    } else {
      boolean folders = category.equals("Folders");
      String storage = folders ? folderStorage() : FolderLocation.BOTH;
      for (Track t : library)
        if ((!folders || FolderLocation.matches(t, storage))
            && (group == null || groupKey(t).equals(group))) source.add(t);
    }
    String q = search.trim().toLowerCase(Locale.ROOT);
    if (!q.isEmpty()) source.removeIf(t -> !t.search().contains(q));
    if (category.equals("Playlists")
        && group != null
        && !group.equals("♥ Favorites")
        && !group.equals("Recently played")) return source;
    Comparator<String> s = String.CASE_INSENSITIVE_ORDER;
    Comparator<Track> c;
    switch (sort) {
      case "Artist":
        c =
            Comparator.comparing((Track t) -> t.artist, s)
                .thenComparing(t -> t.album, s)
                .thenComparingInt(t -> t.disc)
                .thenComparingInt(t -> t.number);
        break;
      case "Album / track":
        c =
            Comparator.comparing((Track t) -> t.album, s)
                .thenComparing(t -> t.albumArtist, s)
                .thenComparingInt(t -> t.disc)
                .thenComparingInt(t -> t.number);
        break;
      case "Folder / file":
        c = Comparator.comparing((Track t) -> t.folder, s).thenComparing(t -> t.name, s);
        break;
      case "Year":
        c = Comparator.comparingInt(t -> t.year);
        break;
      case "Duration":
        c = Comparator.comparingLong(t -> t.duration);
        break;
      case "Most played":
        c = Comparator.comparingInt((Track t) -> store.count(t)).reversed();
        break;
      case "Recently played":
        c =
            Comparator.comparingLong((Track t) -> store.prefs.getLong("recent:" + t.uri, 0))
                .reversed();
        break;
      case "Rating":
        c = Comparator.comparingInt((Track t) -> store.rating(t)).reversed();
        break;
      default:
        c = Comparator.comparing((Track t) -> t.title, s);
    }
    if (group != null && category.equals("Albums"))
      c = Comparator.comparingInt((Track t) -> t.disc).thenComparingInt(t -> t.number);
    if ("Recently played".equals(group))
      c =
          Comparator.comparingLong((Track t) -> store.prefs.getLong("recent:" + t.uri, 0))
              .reversed();
    source.sort(c.thenComparing(t -> t.title, s));
    return source;
  }

  static class Item {
    Track track;
    ArrayList<Track> artGroup;
    String key, title, sub, end, icon;
    int queueIndex = -1;

    Item(Track t, String title, String sub, String end, String icon) {
      track = t;
      this.title = title;
      this.sub = sub;
      this.end = end;
      this.icon = icon;
    }

    Item(String key, String title, String sub, String end, String icon) {
      this((Track) null, title, sub, end, icon);
      this.key = key;
    }
  }

  // Preserve navigation: an artwork representative is not a playable row.
  private Item withCovers(Item item, List<Track> tracks) {
    if (tracks.isEmpty()) return item;
    item.artGroup = new ArrayList<>(4);
    Set<String> albums = new HashSet<>();
    for (Track candidate : tracks) {
      if (category.equals("Albums") || albums.add(coverKey(candidate)))
        item.artGroup.add(candidate);
      if (item.artGroup.size() == 4) return item;
    }
    for (Track candidate : tracks) {
      if (!item.artGroup.contains(candidate)) item.artGroup.add(candidate);
      if (item.artGroup.size() == 4) break;
    }
    return item;
  }

  private void addSmartPlaylists(ArrayList<Item> items, String q) {
    boolean favorites = "♥ favorites".contains(q);
    boolean recent = "recently played".contains(q);
    if (!favorites && !recent) return;
    ArrayList<Track> liked = new ArrayList<>(4), latest = new ArrayList<>(4);
    long[] times = new long[4];
    for (Track t : library) {
      if (favorites && liked.size() < 4 && store.fav(t)) liked.add(t);
      if (!recent) {
        if (liked.size() == 4) break;
        continue;
      }
      long when = store.prefs.getLong("recent:" + t.uri, 0);
      if (when <= times[3]) continue;
      int pos = 0;
      while (pos < latest.size() && times[pos] >= when) pos++;
      for (int i = 3; i > pos; --i) times[i] = times[i - 1];
      times[pos] = when;
      if (latest.size() == 4) latest.remove(3);
      latest.add(pos, t);
    }
    if (favorites)
      items.add(withCovers(new Item("♥ Favorites", "Favorites", "Loved tracks", "", "♥"), liked));
    if (recent)
      items.add(withCovers(new Item("Recently played", "Recently played", "Listening history", "", "◷"), latest));
  }

  void refreshRows() {
    if (adapter == null) return;
    ArrayList<Item> items = new ArrayList<>();
    if (screen.equals("queue")) {
      if (playback != null) {
        boolean random = playback.randomActive();
        List<Integer> displayOrder = playback.playNext.displayOrder(playback.order, playback.index);
        int currentPosition = displayOrder.indexOf(playback.index);
        for (int position = 0; position < displayOrder.size(); position++) {
          int i = displayOrder.get(position);
          Track t = playback.queue.get(i);
          String state = i == playback.index ? "Now • " : playback.playNext.contains(i) ? "Play next • "
              : !random && position < currentPosition ? "Earlier • " : "";
          Item item =
              new Item(
                  t,
                  t.title,
                  state + t.artist + " • " + t.album,
                  Track.time(t.duration),
                  i == playback.index ? "▶" : random ? "·" : String.valueOf(position + 1));
          item.queueIndex = i;
          items.add(item);
        }
        queueShuffle.setText(orderLabel() + (playback.shuffle ? " •" : ""));
        queueShuffle.setTextColor(playback.shuffle ? accent : muted);
      }
      if (status != null)
        status.setText(items.size() + (playback != null && playback.randomActive()
                ? " tracks in random pool" : " tracks in play order")
            + (playback != null && playback.repeat == 2 ? " • Repeat one" :
               playback != null && playback.repeat == 1 ? " • Repeat all" : ""));
    } else if (category.equals("Playlists") && group == null) {
      String q = search.toLowerCase(Locale.ROOT);
      addSmartPlaylists(items, q);
      for (Map.Entry<String, ArrayList<Track>> e : store.playlists().entrySet())
        if (e.getKey().toLowerCase(Locale.ROOT).contains(q))
          items.add(withCovers(new Item(e.getKey(), e.getKey(),
              e.getValue().size() + " tracks", "", "≡"), e.getValue()));
      items.add(new Item("+", "New playlist", "Create your own collection", "", "+"));
      status.setText("Your playlists");
    } else if (!category.equals("Tracks") && group == null) {
      boolean folders = category.equals("Folders");
      Comparator<String> folderSort = Comparator
          .comparing(FolderLocation::display, String.CASE_INSENSITIVE_ORDER)
          .thenComparing(Comparator.naturalOrder());
      TreeMap<String, ArrayList<Track>> m =
          new TreeMap<>(folders ? folderSort : String.CASE_INSENSITIVE_ORDER);
      for (Track t : visibleTracks()) m.computeIfAbsent(groupKey(t), k -> new ArrayList<>()).add(t);
      for (Map.Entry<String, ArrayList<Track>> e : m.entrySet()) {
        Track t = e.getValue().get(0);
        String sub =
            category.equals("Albums")
                ? t.albumArtist + " • " + e.getValue().size() + " tracks"
                : e.getValue().size() + " tracks";
        if (folders && FolderLocation.BOTH.equals(folderStorage()))
          sub = FolderLocation.storage(t) + " • " + sub;
        Item item = new Item(e.getKey(), displayGroup(e.getKey()), sub, "›",
            category.equals("Folders") ? "▱" : category.equals("Albums") ? "◉" : "♫");
        items.add(withCovers(item, e.getValue()));
      }
      status.setText(m.size() + " " + category.toLowerCase(Locale.ROOT));
    } else {
      String format = store.prefs.getString("format", "%title%");
      for (Track t : visibleTracks()) {
        String title = FooyinLogic.format(format, t);
        if (title.isEmpty()) title = t.title;
        items.add(
            new Item(
                t,
                title,
                t.artist + " • " + t.album,
                Track.time(t.duration),
                store.fav(t) ? "♥" : "♫"));
      }
      status.setText(scanning || manualScanRunning() ? "Scanning music…" : items.size() + " tracks");
    }
    if (items.isEmpty()) {
      items.add(
          new Item(
              "empty",
              screen.equals("queue") ? "Queue is empty" : "No music found",
              screen.equals("queue")
                  ? "Choose tracks from the library"
                  : store.prefs.getBoolean(MusicSources.ONLY, false)
                      ? "Check Settings → Library → Music folders or try a rescan"
                      : category.equals("Folders")
                          ? "Try another storage location, clear search, or rescan"
                          : "Grant audio access, import a file, or rescan",
              "",
              "—"));
    }
    adapter.items = items;
    adapter.notifyDataSetChanged();
  }

  private class Rows extends BaseAdapter {
    ArrayList<Item> items = new ArrayList<>();

    public int getCount() {
      return items.size();
    }

    public Object getItem(int i) {
      return items.get(i);
    }

    public long getItemId(int i) {
      return i;
    }

    public View getView(int i, View v, android.view.ViewGroup parent) {
      Item item = items.get(i);
      RowViews h = v == null ? new RowViews() : (RowViews) v.getTag();
      h.title.setText(item.title);
      h.sub.setText(item.sub);
      h.end.setText(item.end);
      h.glyph.setText(item.icon);
      h.badge.setText(item.queueIndex >= 0 && !"·".equals(item.icon) ? item.icon : "");
      bindThumb(h, item);
      h.updateBadge();
      return h.rowView;
    }
  }

  private class RowViews {
    final LinearLayout rowView = row();
    final TextView glyph = txt("", 18, accent), title = txt("", 16, fg),
        sub = txt("", 12, muted), end = txt("", 12, muted);
    final TextView badge = txt("", 10, Color.WHITE);
    final ImageView picture = new ImageView(FooyangActivity.this);
    Future<?> job;
    String key;
    int drawGeneration = -1;

    RowViews() {
      rowView.setTag(this);
      rowView.setPadding(dp(3), dp(6), dp(4), dp(6));
      rowView.setMinimumHeight(dp(62));
      FrameLayout square = new FrameLayout(FooyangActivity.this);
      square.setBackground(round(panel, 9));
      square.setClipToOutline(true);
      glyph.setGravity(Gravity.CENTER);
      square.addView(glyph, -1, -1);
      picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
      picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      square.addView(picture, -1, -1);
      badge.setSingleLine();
      badge.setMaxWidth(dp(44));
      badge.setGravity(Gravity.CENTER);
      badge.setPadding(dp(4), 0, dp(4), 0);
      badge.setBackground(round(0xd915181d, 4));
      badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      FrameLayout.LayoutParams badgeParams =
          new FrameLayout.LayoutParams(-2, dp(16), Gravity.BOTTOM | Gravity.END);
      badgeParams.setMarginEnd(dp(2));
      badgeParams.bottomMargin = dp(2);
      square.addView(badge, badgeParams);
      badge.setVisibility(View.GONE);
      add(rowView, square, 46, 46);
      space(rowView, 10);
      LinearLayout col = column();
      title.setMaxLines(1);
      title.setEllipsize(TextUtils.TruncateAt.END);
      sub.setMaxLines(1);
      sub.setEllipsize(TextUtils.TruncateAt.END);
      add(col, title, -1, -2);
      add(col, sub, -1, -2);
      weight(rowView, col);
      space(rowView, 6);
      add(rowView, end, -2, -2);
    }

    void updateBadge() {
      badge.setVisibility(picture.getVisibility() == View.VISIBLE
          && badge.length() > 0 ? View.VISIBLE : View.GONE);
    }
  }

  boolean showsLibraryCovers() {
    return screen.equals("library");
  }

  void invalidateThumbs() {
    thumbGeneration++;
    thumbWorker.getQueue().clear();
    thumbnails.evictAll();
    missingThumbnails.evictAll();
  }

  void bindThumb(RowViews h, Item item) {
    String key = null;
    ArrayList<Track> candidates = new ArrayList<>();
    if (showsLibraryCovers() || item.queueIndex >= 0) {
      if (item.artGroup != null && !item.artGroup.isEmpty()) {
        candidates.addAll(item.artGroup);
        // A playlist may change without changing its name or first track.
        StringBuilder id = new StringBuilder("group:");
        for (String value : new String[] {category, item.key})
          id.append(value.length()).append(':').append(value);
        for (Track candidate : candidates)
          id.append(candidate.uri.length()).append(':').append(candidate.uri);
        key = id.toString();
      } else if (item.track != null) {
        Track t = item.track;
        key = "track:" + t.uri;
        candidates.add(t);
        List<Track> album = artByAlbum.get(t.albumKey());
        if (album != null) for (Track other : album)
          if (!other.uri.equals(t.uri)) candidates.add(other);
      }
    }
    if (Objects.equals(h.key, key) && h.drawGeneration == thumbGeneration &&
        (h.picture.getDrawable() != null || h.job != null && !h.job.isDone())) return;
    if (h.job != null) {
      h.job.cancel(false);
      if (h.job instanceof Runnable) thumbWorker.remove((Runnable) h.job);
      h.job = null;
    }
    h.key = key;
    h.drawGeneration = thumbGeneration;
    h.picture.setImageDrawable(null);
    h.picture.setVisibility(View.INVISIBLE);
    h.glyph.setVisibility(View.VISIBLE);
    if (key == null) return;
    Bitmap cached = thumbnails.get(key);
    if (cached != null) {
      renderThumb(h, cached);
      return;
    }
    if (missingThumbnails.get(key) != null || closing) return;
    String requested = key;
    int generation = thumbGeneration;
    int size = Math.min(184, dp(46));
    h.job = thumbWorker.submit(() -> {
      Bitmap bitmap = null;
      for (Track candidate : candidates) {
        bitmap = singleCover(candidate, size);
        if (bitmap != null) break;
      }
      Bitmap result = bitmap;
      runOnUiThread(() -> {
        if (closing || generation != thumbGeneration) return;
        if (result == null) missingThumbnails.put(requested, Boolean.TRUE);
        else thumbnails.put(requested, result);
        if (result != null && requested.equals(h.key) && h.drawGeneration == generation)
          renderThumb(h, result);
      });
    });
  }

  private void renderThumb(RowViews h, Bitmap bitmap) {
    h.picture.setImageBitmap(bitmap);
    h.picture.setVisibility(View.VISIBLE);
    h.glyph.setVisibility(View.INVISIBLE);
    h.updateBadge();
  }

  void selectRow(Item item) {
    if (item.track != null) {
      if (playback == null) {
        toast("Playback service is starting. Try again.");
        return;
      }
      startPlaybackService();
      if (item.queueIndex >= 0) {
        playback.select(item.queueIndex);
      } else {
        ArrayList<Track> tracks = visibleTracks();
        int i = -1;
        for (int n = 0; n < tracks.size(); n++)
          if (tracks.get(n).uri.equals(item.track.uri)) {
            i = n;
            break;
          }
        if (i >= 0) playback.replaceQueue(tracks, i);
      }
      updatePlayer();
    } else if ("+".equals(item.key)) createPlaylist(null);
    else if ("empty".equals(item.key)) {
      if (!screen.equals("queue")) libraryMenu();
    } else {
      group = item.key;
      search = "";
      showLibrary();
    }
  }

  void longRow(Item item) {
    if (item.track != null) trackMenu(item.track, item.queueIndex);
    else if (category.equals("Playlists")
        && group == null
        && store.playlists().containsKey(item.key)) {
      dialogBuilder()
          .setTitle(item.key)
          .setItems(
              new String[] {"Rename", "Delete playlist"},
              (d, p) -> {
                if (p == 0) renamePlaylist(item.key);
                else
                  dialogBuilder()
                      .setMessage("Delete this playlist? Audio files will not be deleted.")
                      .setPositiveButton(
                          "Delete",
                          (x, y) -> {
                            TreeMap<String, ArrayList<Track>> map = store.playlists();
                            map.remove(item.key);
                            store.savePlaylists(map);
                            refreshRows();
                          })
                      .setNegativeButton("Cancel", null)
                      .show();
              })
          .show();
    }
  }

  String orderLabel() {
    return store.prefs.getBoolean("random_instead_of_shuffle", false) ? "Random" : "Shuffle";
  }

  void playVisible(boolean shuffle) {
    ArrayList<Track> tracks = visibleTracks();
    if (tracks.isEmpty() || playback == null) return;
    startPlaybackService();
    if (playback.shuffle != shuffle) playback.toggleShuffle();
    playback.replaceQueue(tracks, shuffle ? new Random().nextInt(tracks.size()) : 0);
    updatePlayer();
  }

  void startPlaybackService() {
    try {
      startService(new Intent(this, PlaybackService.class));
    } catch (Exception e) {
      toast("Playback service could not start");
    }
  }

  void toggle() {
    if (playback == null || playback.current() == null) {
      showLibrary();
      return;
    }
    if (!playback.isPlaying() && !playback.loading) startPlaybackService();
    playback.toggle();
    updatePlayer();
  }

  void trackMenu(Track track, int qIndex) {
    ArrayList<String> options =
        new ArrayList<>(
            Arrays.asList(
                "Play next",
                "Add to queue",
                store.fav(track) ? "Remove from favorites" : "Add to favorites",
                "Add to playlist",
                "Rate track",
                "Track details"));
    if (qIndex >= 0) options.add("Remove from queue");
    else if (category.equals("Playlists") && group != null && store.playlists().containsKey(group))
      options.add("Remove from playlist");
    dialogBuilder()
        .setTitle(track.title)
        .setItems(
            options.toArray(new String[0]),
            (d, p) -> {
              switch (p) {
                case 0:
                  if (playback == null) toast("Playback service is starting. Try again.");
                  else {
                    playback.enqueue(track, true);
                    toast("Queued to play next");
                  }
                  break;
                case 1:
                  if (playback != null) playback.enqueue(track, false);
                  break;
                case 2:
                  store.toggleFav(track);
                  refreshRows();
                  break;
                case 3:
                  addToPlaylist(track);
                  break;
                case 4:
                  rate(track);
                  break;
                case 5:
                  details(track);
                  break;
                case 6:
                  if (qIndex >= 0 && playback != null) playback.remove(qIndex);
                  else {
                    TreeMap<String, ArrayList<Track>> map = store.playlists();
                    ArrayList<Track> l = map.get(group);
                    if (l != null) {
                      for (int i = 0; i < l.size(); i++)
                        if (l.get(i).uri.equals(track.uri)) {
                          l.remove(i);
                          break;
                        }
                      store.savePlaylists(map);
                    }
                  }
                  break;
              }
              refreshRows();
              updatePlayer();
            })
        .show();
  }

  void createPlaylist(Track first) {
    EditText e = new EditText(this);
    e.setTextColor(fg);
    e.setHintTextColor(muted);
    e.setSingleLine();
    e.setHint("Name");
    dialogBuilder()
        .setTitle("New playlist")
        .setView(e)
        .setPositiveButton(
            "Create",
            (d, p) -> {
              String name = e.getText().toString().trim();
              if (name.isEmpty()) return;
              TreeMap<String, ArrayList<Track>> m = store.playlists();
              if (m.containsKey(name)
                  || name.equals("♥ Favorites")
                  || name.equals("Recently played")
                  || name.equals("+")) {
                toast("Choose a different name");
                return;
              }
              ArrayList<Track> l = new ArrayList<>();
              if (first != null) l.add(first);
              m.put(name, l);
              store.savePlaylists(m);
              refreshRows();
              toast("Playlist created");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void renamePlaylist(String old) {
    EditText e = new EditText(this);
    e.setTextColor(fg);
    e.setText(old);
    dialogBuilder()
        .setTitle("Rename playlist")
        .setView(e)
        .setPositiveButton(
            "Rename",
            (d, p) -> {
              String n = e.getText().toString().trim();
              TreeMap<String, ArrayList<Track>> m = store.playlists();
              if (n.isEmpty() || m.containsKey(n)) return;
              m.put(n, m.remove(old));
              store.savePlaylists(m);
              refreshRows();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void addToPlaylist(Track t) {
    TreeMap<String, ArrayList<Track>> m = store.playlists();
    ArrayList<String> names = new ArrayList<>(m.keySet());
    names.add("+ New playlist");
    dialogBuilder()
        .setTitle("Add to playlist")
        .setItems(
            names.toArray(new String[0]),
            (d, p) -> {
              if (p == names.size() - 1) createPlaylist(t);
              else {
                m.get(names.get(p)).add(t);
                store.savePlaylists(m);
                toast("Added to " + names.get(p));
              }
            })
        .show();
  }

  void rate(Track t) {
    String[] labels = {"Unrated", "★", "★★", "★★★", "★★★★", "★★★★★"};
    dialogBuilder()
        .setTitle("Rating (local)")
        .setSingleChoiceItems(
            labels,
            store.rating(t),
            (d, p) -> {
              store.rate(t, p);
              refreshRows();
              d.dismiss();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void details(Track t) {
    String data =
        "Title: "
            + t.title
            + "\nArtist: "
            + t.artist
            + "\nAlbum: "
            + t.album
            + "\nAlbum artist: "
            + t.albumArtist
            + "\nGenre: "
            + t.genre
            + "\nYear: "
            + (t.year == 0 ? "—" : t.year)
            + "\nDisc / track: "
            + t.disc
            + " / "
            + t.number
            + "\nDuration: "
            + Track.time(t.duration)
            + "\nFormat: "
            + t.mime
            + "\nFile: "
            + t.name
            + "\nFolder: "
            + t.folder
            + "\nPlay count: "
            + store.count(t);
    dialogBuilder()
        .setTitle("Track details")
        .setMessage(data)
        .setPositiveButton("Close", null)
        .show();
  }

  void showQueue() {
    base("queue");
    header("Queue", true);
    LinearLayout actions = row();
    status = txt("Queue", 12, muted);
    weight(actions, status);
    queueShuffle = button(orderLabel(), () -> {
      if (playback != null) playback.toggleShuffle();
    });
    add(actions, queueShuffle, -2, 44);
    add(
        actions,
        button(
            "Clear",
            () ->
                dialogBuilder()
                    .setMessage("Clear the playback queue?")
                    .setPositiveButton(
                        "Clear",
                        (d, p) -> {
                          if (playback != null) playback.clearQueue();
                          refreshRows();
                        })
                    .setNegativeButton("Cancel", null)
                    .show()),
        80,
        44);
    add(root, actions, -1, -2);
    list = new ListView(this);
    list.setDivider(null);
    adapter = new Rows();
    list.setAdapter(adapter);
    weight(root, list);
    list.setOnItemClickListener((p, v, i, id) -> selectRow(adapter.items.get(i)));
    list.setOnItemLongClickListener(
        (p, v, i, id) -> {
          longRow(adapter.items.get(i));
          return true;
        });
    buildMini();
    refreshRows();
    if (playback != null) {
      int row = playback.order.indexOf(playback.index);
      if (row >= 0) list.setSelection(row);
    }
    updatePlayer();
  }

  void showNow() {
    base("now");
    header("Now playing", true);
    boolean landscape = getResources().getConfiguration().orientation
        == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    ScrollView scroll = new ScrollView(this);
    LinearLayout body = column();
    body.setGravity(Gravity.CENTER_HORIZONTAL);
    scroll.setFillViewport(true);
    scroll.addView(body);
    LinearLayout coverColumn = null;
    FrameLayout coverFrame = null;
    if (landscape) {
      LinearLayout playerColumns = row();
      playerColumns.setGravity(Gravity.TOP);
      coverColumn = column();
      coverColumn.setGravity(Gravity.CENTER_HORIZONTAL);
      coverFrame = new FrameLayout(this);
      weight(coverColumn, coverFrame);
      playerColumns.addView(coverColumn, new LinearLayout.LayoutParams(0, -1, 1));
      space(playerColumns, 16);
      playerColumns.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1.7f));
      weight(root, playerColumns);
    } else {
      weight(root, scroll);
    }
    art = new ImageView(this);
    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
    art.setBackground(round(panel, 20));
    art.setClipToOutline(true);
    art.setImageResource(emblemChoice().preview);
    art.setContentDescription("Album artwork options");
    art.setOnClickListener(v -> coverMenu());
    if (landscape) {
      ImageView cover = art;
      coverFrame.addView(cover, new FrameLayout.LayoutParams(0, 0, Gravity.CENTER));
      coverFrame.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
        int size = FooyinLogic.landscapeCoverSize(right - left, bottom - top, dp(242));
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) cover.getLayoutParams();
        if (p.width != size || p.height != size) {
          p.width = p.height = size;
          cover.setLayoutParams(p);
        }
      });
    } else {
      add(body, art, 160, 160);
      space(body, 6);
    }
    nowTitle = txt("Nothing playing", landscape ? 20 : 22, fg);
    nowTitle.setTypeface(null, Typeface.BOLD);
    nowTitle.setGravity(Gravity.CENTER);
    nowTitle.setMaxLines(landscape ? 1 : 2);
    nowTitle.setEllipsize(TextUtils.TruncateAt.END);
    add(body, nowTitle, -1, -2);
    nowArtist = txt("Choose a track", 13, muted);
    nowArtist.setGravity(Gravity.CENTER);
    nowArtist.setMaxLines(landscape ? 1 : 2);
    nowArtist.setEllipsize(TextUtils.TruncateAt.END);
    add(body, nowArtist, -1, -2);
    space(body, 2);
    seek = new SeekBar(this);
    seek.setProgressTintList(ColorStateList.valueOf(accent));
    seek.setThumbTintList(ColorStateList.valueOf(accent));
    add(body, seek, -1, landscape ? 36 : 42);
    seek.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar bar, int value, boolean user) {
            if (user && nowTime != null) nowTime.setText(Track.time(value));
          }

          public void onStartTrackingTouch(SeekBar b) {
            dragging = true;
          }

          public void onStopTrackingTouch(SeekBar b) {
            dragging = false;
            if (playback != null) playback.seek(b.getProgress());
          }
        });
    LinearLayout times = row();
    nowTime = txt("0:00", 12, muted);
    weight(times, nowTime);
    nowRemain = txt("0:00", 12, muted);
    add(times, nowRemain, -2, -2);
    add(body, times, -1, -2);
    space(body, 4);
    LinearLayout controls = row();
    controls.setGravity(Gravity.CENTER);
    TextView previous = button("⏮", () -> {
      if (playback != null) {
        startPlaybackService();
        playback.previous();
      }
    });
    bindHoldSeek(previous, -1, "Previous track", "rewind");
    previous.setTextSize(30);
    add(controls, previous, 68, 54);
    space(controls, 10);
    nowPlay = button("▶", this::toggle);
    nowPlay.setContentDescription("Play or pause");
    nowPlay.setTextSize(30);
    nowPlay.setBackground(round(accent, 36));
    nowPlay.setTextColor(bg);
    add(controls, nowPlay, 64, landscape ? 54 : 62);
    space(controls, 10);
    TextView next = button("⏭", () -> {
      if (playback != null) {
        startPlaybackService();
        playback.next(true);
      }
    });
    bindHoldSeek(next, 1, "Next track", "fast-forward");
    next.setTextSize(30);
    add(controls, next, 68, 54);
    add(body, controls, -1, -2);
    space(body, 5);
    LinearLayout modes = row();
    modes.setGravity(Gravity.CENTER);
    shuffleBtn = button(orderLabel(), () -> {
      if (playback != null) playback.toggleShuffle();
      updatePlayer();
    });
    add(modes, shuffleBtn, -2, 48);
    space(modes, 10);
    repeatBtn = button("Repeat", () -> {
      if (playback != null) playback.cycleRepeat();
      updatePlayer();
    });
    add(modes, repeatBtn, -2, 48);
    add(body, modes, -1, -2);
    space(body, 4);
    LinearLayout actions = row();
    actions.setGravity(Gravity.CENTER);
    for (String shortcut : playerShortcuts()) {
      if (shortcut.equals("Hidden")) continue;
      if (actions.getChildCount() > 0) space(actions, 5);
      boolean speedShortcut = shortcut.equals("Playback speed and pitch");
      TextView action = button(speedShortcut ? "Speed / Pitch" : shortcut, () -> runShortcut(shortcut));
      if (speedShortcut) action.setContentDescription(shortcut);
      action.setTextSize(13);
      action.setMaxLines(2);
      action.setPadding(dp(3), 0, dp(3), 0);
      actions.addView(action, new LinearLayout.LayoutParams(0, dp(48), 1));
    }
    if (actions.getChildCount() > 0) add(body, actions, -1, -2);
    space(body, 4);
    if (landscape) {
      // The cover itself still opens Artwork. Keep both transport and seek
      // above the optional controls on shorter landscape displays.
      space(coverColumn, 4);
      add(coverColumn, button("Edit shortcuts", this::shortcutDialog), -1, 44);
    } else {
      LinearLayout tools = row();
      tools.setGravity(Gravity.CENTER);
      add(tools, button("Artwork", this::coverMenu), -2, 48);
      space(tools, 6);
      add(tools, button("Edit shortcuts", this::shortcutDialog), -2, 48);
      add(body, tools, -1, -2);
      space(body, 2);
    }
    lyricsText = txt("", 12, muted);
    lyricsText.setGravity(Gravity.CENTER);
    add(body, lyricsText, -1, -2);
    if (!landscape) {
      ImageView cover = art;
      View.OnLayoutChangeListener fit = (v, left, top, right, bottom, ol, ot, or, ob) ->
          scroll.post(() -> {
            if (cover == art) fitNowCover(scroll, body, cover);
          });
      scroll.addOnLayoutChangeListener(fit);
      body.addOnLayoutChangeListener(fit);
      nowTitle.addOnLayoutChangeListener(fit);
      nowArtist.addOnLayoutChangeListener(fit);
      lyricsText.addOnLayoutChangeListener(fit);
    }
    updatePlayer();
  }

  void fitNowCover(ScrollView scroll, LinearLayout body, ImageView cover) {
    if (scroll.getHeight() <= 0 || body.getWidth() <= 0) return;
    int controls = body.getPaddingTop() + body.getPaddingBottom() + dp(2);
    for (int i = 0; i < body.getChildCount(); i++) {
      View child = body.getChildAt(i);
      if (child == cover || child.getVisibility() == View.GONE) continue;
      LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) child.getLayoutParams();
      controls += child.getMeasuredHeight() + params.topMargin + params.bottomMargin;
    }
    int size = FooyinLogic.coverFit(scroll.getHeight(), controls, body.getWidth(), dp(72), dp(242));
    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) cover.getLayoutParams();
    if (params.height == size && params.width == size) return;
    params.height = size;
    params.width = size;
    cover.setLayoutParams(params);
  }

  static final String[] DEFAULT_SHORTCUTS = {"Queue", "EQ", "Lyrics", "More"};
  static final String[] SHORTCUT_OPTIONS = {"Queue", "EQ", "Lyrics", "More",
      "ReplayGain", "Scan gain", "Album art", "Settings", "Playback speed and pitch", "Hidden"};

  String[] playerShortcuts() {
    String[] selected = DEFAULT_SHORTCUTS.clone();
    for (int i = 0; i < selected.length; i++)
      selected[i] = store.prefs.getString("player_shortcut_" + i, selected[i]);
    return selected;
  }

  void runShortcut(String shortcut) {
    switch (shortcut) {
      case "Queue": showQueue(); break;
      case "EQ": eqDialog(); break;
      case "Lyrics": lyricsDialog(); break;
      case "More":
        if (playback != null && playback.current() != null) trackMenu(playback.current(), -1);
        else toast("Choose a track first");
        break;
      case "ReplayGain": gainDialog(); break;
      case "Scan gain": scanChoices(); break;
      case "Album art": coverMenu(); break;
      case "Settings": showSettings(); break;
      case "Playback speed and pitch": speedDialog(); break;
    }
  }

  void shortcutDialog() {
    LinearLayout column = column();
    column.setPadding(dp(16), dp(8), dp(16), 0);
    String[] values = playerShortcuts();
    Spinner[] slots = new Spinner[4];
    for (int i = 0; i < slots.length; i++) {
      LinearLayout slot = row();
      add(slot, txt("Slot " + (i + 1), 14, fg), 72, -2);
      Spinner spinner = new Spinner(this);
      ArrayAdapter<String> choices = new ArrayAdapter<>(this,
          android.R.layout.simple_spinner_item, SHORTCUT_OPTIONS);
      choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
      spinner.setAdapter(choices);
      spinner.setSelection(Math.max(0, Arrays.asList(SHORTCUT_OPTIONS).indexOf(values[i])));
      weight(slot, spinner);
      add(column, slot, -1, 48);
      slots[i] = spinner;
    }
    dialogBuilder().setTitle("Now Playing shortcuts").setView(column)
        .setPositiveButton("Save", (d, w) -> {
          SharedPreferences.Editor prefs = store.prefs.edit();
          for (int i = 0; i < slots.length; i++)
            prefs.putString("player_shortcut_" + i, (String) slots[i].getSelectedItem());
          prefs.apply();
          if (screen.equals("now")) showNow();
        })
        .setNeutralButton("Reset", (d, w) -> {
          SharedPreferences.Editor prefs = store.prefs.edit();
          for (int i = 0; i < slots.length; i++) prefs.remove("player_shortcut_" + i);
          prefs.apply();
          if (screen.equals("now")) showNow();
        })
        .setNegativeButton("Cancel", null).show();
  }

  private void bindHoldSeek(TextView button, int direction, String tap, String hold) {
    button.setContentDescription(tap + "; hold to " + hold);
    button.setOnLongClickListener(v -> {
      // Android accessibility/keyboard long-clicks receive one seek step.
      if (playback != null && playback.current() != null)
        playback.seek(HoldSeek.stepPosition(playback.position(), playback.duration(), direction,
            store.prefs.getInt("hold_seek_seconds", 5), true));
      return true;
    });
    button.setOnTouchListener((v, event) -> {
      int kind = event.getActionMasked();
      if (kind == MotionEvent.ACTION_DOWN) {
        cancelSeekPress();
        seekPress = new SeekPress(button, direction, event.getPointerId(0), event.getDownTime());
        button.setPressed(true);
        handler.postDelayed(seekPress, HoldSeek.HOLD_MS);
        return true;
      }
      SeekPress press = seekPress;
      if (press == null || press.button != button) return true;
      int pointerIndex = event.findPointerIndex(press.pointer);
      boolean inside = pointerIndex >= 0 && event.getX(pointerIndex) >= 0
          && event.getY(pointerIndex) >= 0 && event.getX(pointerIndex) < button.getWidth()
          && event.getY(pointerIndex) < button.getHeight();
      if (kind == MotionEvent.ACTION_CANCEL || kind == MotionEvent.ACTION_POINTER_DOWN || !inside) {
        cancelSeekPress();
      } else if (kind == MotionEvent.ACTION_UP) {
        boolean tapAction = !press.held && HoldSeek.isTap(event.getEventTime() - press.downTime);
        cancelSeekPress();
        if (tapAction && press.sameTrack()) button.performClick();
      }
      return true;
    });
    button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(View v) {}
      @Override public void onViewDetachedFromWindow(View v) {
        if (seekPress != null && seekPress.button == v) cancelSeekPress();
      }
    });
  }

  private void cancelSeekPress() {
    SeekPress press = seekPress;
    seekPress = null;
    if (press != null) {
      handler.removeCallbacks(press);
      if (press.service != null && press.transport != null)
        press.service.finishHeldTransport(press.transport, true);
      press.button.setPressed(false);
      updatePlayer();
      if (press.button.getParent() != null)
        press.button.getParent().requestDisallowInterceptTouchEvent(false);
    }
  }

  private final class SeekPress implements Runnable {
    final TextView button;
    final int pointer;
    final long downTime;
    final int direction;
    final PlaybackService service = playback;
    final Track track = service == null ? null : service.current();
    final Object player = service == null ? null : service.player;
    boolean held;
    PlaybackService.HeldTransport transport;

    SeekPress(TextView button, int direction, int pointer, long downTime) {
      this.button = button;
      this.direction = direction;
      this.pointer = pointer;
      this.downTime = downTime;
    }

    boolean sameTrack() {
      return playback == service
          && (service == null || service.current() == track && service.player == player);
    }

    @Override public void run() {
      if (seekPress != this || !button.isAttachedToWindow() || !sameTrack()) {
        if (seekPress == this) cancelSeekPress();
        return;
      }
      if (!held) {
        held = true;
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (button.getParent() != null) button.getParent().requestDisallowInterceptTouchEvent(true);
        if (service != null) transport = service.startHeldTransport(direction);
      }
      if (transport == null || !service.tickHeldTransport(transport)) {
        cancelSeekPress();
        return;
      }
      updatePlayer();
      handler.postDelayed(this, HoldSeek.FRAME_MS);
    }
  }

  private void updateMiniArtwork(Bitmap bitmap) {
    if (miniPicture == null || miniArtworkShown == bitmap) return;
    miniArtworkShown = bitmap;
    miniPicture.setImageBitmap(bitmap);
    miniPicture.setVisibility(bitmap == null ? View.INVISIBLE : View.VISIBLE);
    miniArtFallback.setVisibility(bitmap == null ? View.VISIBLE : View.INVISIBLE);
  }

  void updatePlayer() {
    if (playback == null) {
      updateMiniArtwork(null);
      return;
    }
    Track t = playback.current();
    boolean active = playback.reportsPlaying() || playback.loading;
    String title = t == null ? "Nothing playing" : t.title;
    String sub =
        !playback.error.isEmpty()
            ? playback.error
            : t == null ? "Choose a track" : t.artist + " • " + t.album;
    if (miniTitle != null) {
      updateMiniArtwork(playback.currentArtwork());
      miniTitle.setText(title);
      miniSub.setText(sub);
      miniPlay.setText(active ? "Ⅱ" : "▶");
    }
    if (nowTitle != null) {
      nowTitle.setText(title);
      nowArtist.setText(sub);
      nowPlay.setText(active ? "Ⅱ" : "▶");
      shuffleBtn.setText(orderLabel() + (playback.shuffle ? " •" : ""));
      repeatBtn.setText(playback.repeat == 1 ? "All ↻" : playback.repeat == 2 ? "One ↻" : "Repeat");
      shuffleBtn.setTextColor(playback.shuffle ? accent : muted);
      repeatBtn.setTextColor(playback.repeat != 0 ? accent : muted);
      if (!dragging) {
        int duration = playback.duration();
        int position = playback.position();
        seek.setMax(Math.max(1, duration));
        seek.setProgress(position);
        nowTime.setText(Track.time(position));
        nowRemain.setText("−" + Track.time(Math.max(0, duration - position)));
      }
      String r = store.prefs.getString("rg_mode", "Off");
      lyricsText.setText(
          t == null
              ? ""
              : r.equals("Off")
                  ? t.mime
                  : "ReplayGain "
                      + r
                      + " • "
                      + String.format(
                          Locale.ROOT,
                          "%+.1f dB",
                          20 * Math.log10(Math.max(.00001, playback.gainScale)))
                      + (playback.currentTags.trackGain == null && playback.effectiveTags().trackGain != null
                          && (r.equals("Track") || (r.equals("Playback order") && playback.shuffle)
                              || playback.currentTags.albumGain == null)
                          ? " • scanned track gain"
                          : playback.effectiveTags().tagged() ? "" : " • no gain tag")
                      + (playback.boostUnavailable ? " • boost unavailable on this output" : ""));
      String nextArt = t == null ? "" : t.uri;
      if (!nextArt.equals(loadedArt)) {
        loadedArt = nextArt;
        artRequest++;
        art.setImageResource(emblemChoice().preview);
        if (t != null) loadArt(t, artRequest);
      }
    }
  }

  String coverKey(Track t) { return CoverArt.key(t); }

  File coverFile(String key) { return CoverArt.file(this, key); }

  void coverMenu() {
    Track t = playback == null ? null : playback.current();
    if (t == null) {
      toast("Choose a track first");
      return;
    }
    String key = coverKey(t);
    boolean custom = coverFile(key).isFile();
    dialogBuilder().setTitle("Album art")
        .setItems(custom ? new String[]{"Choose local image…", "Restore automatic art"}
                         : new String[]{"Choose local image…"},
            (d, which) -> {
              if (which == 1) {
                if (coverFile(key).delete()) refreshCover(key);
                else toast("Could not remove the custom cover");
                return;
              }
              coverPickKey = key;
              Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                  .addCategory(Intent.CATEGORY_OPENABLE)
                  .setType("image/*")
                  .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
              startActivityForResult(intent, COVER);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void refreshCover(String key) {
    if (playback != null) playback.refreshArtworkForAlbum(key);
    invalidateThumbs();
    if (screen.equals("library") || screen.equals("queue")) refreshRows();
    Track t = playback == null ? null : playback.current();
    if (art != null && t != null && key.equals(coverKey(t))) {
      loadedArt = "";
      updatePlayer();
    }
  }

  void importCover(String key, Uri uri) {
    worker.execute(() -> {
      boolean saved = false;
      AtomicFile target = new AtomicFile(coverFile(key));
      FileOutputStream out = null;
      try {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
          BitmapFactory.decodeStream(in, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Not an image");
        sampleCover(options);
        Bitmap bitmap;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
          bitmap = BitmapFactory.decodeStream(in, null, options);
        }
        if (bitmap == null) throw new IOException("Could not decode image");
        out = target.startWrite();
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException("Could not save image");
        target.finishWrite(out);
        saved = true;
      } catch (Exception e) {
        if (out != null) target.failWrite(out);
      }
      boolean result = saved;
      runOnUiThread(() -> {
        if (closing) return;
        if (result) {
          refreshCover(key);
          toast("Album art saved");
        } else toast("Could not open that image");
      });
    });
  }

  static void sampleCover(BitmapFactory.Options options) {
    int s = 1;
    while (Math.max(options.outHeight, options.outWidth) / s > 1100) s *= 2;
    options.inSampleSize = s;
    options.inJustDecodeBounds = false;
  }

  Bitmap singleCover(Track track, int target) {
    return CoverArt.single(this, track, target);
  }

  void loadArt(Track t, int request) {
    ArrayList<Track> candidates = new ArrayList<>();
    candidates.add(t);
    List<Track> album = artByAlbum.get(t.albumKey());
    if (album != null) for (Track other : album)
      if (!other.uri.equals(t.uri)) candidates.add(other);
    ImageView view = art;
    worker.execute(() -> {
      Bitmap bitmap = null;
      for (Track candidate : candidates) {
        bitmap = singleCover(candidate, 720);
        if (bitmap != null) break;
      }
      Bitmap result = bitmap;
      runOnUiThread(() -> {
        if (!closing && art == view && request == artRequest && result != null)
          view.setImageBitmap(result);
      });
    });
  }

  void pickAudio() {
    Intent i =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("audio/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    startActivityForResult(i, IMPORT);
  }

  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (req == PICK_MUSIC_FOLDER) {
      if (result == RESULT_OK && data != null) addMusicFolder(data.getData());
      musicFoldersDialog();
      return;
    }
    if (req == ALLOW_UPDATE_INSTALL) {
      if (pendingUpdate != null && getPackageManager().canRequestPackageInstalls())
        offerInstall(pendingUpdate);
      return;
    }
    if (req == COVER) {
      String key = coverPickKey;
      coverPickKey = null;
      if (result == RESULT_OK && data != null && data.getData() != null && key != null)
        importCover(key, data.getData());
      return;
    }
    if (result != RESULT_OK || data == null) return;
    if (req == IMPORT) {
      ArrayList<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int n = 0; n < data.getClipData().getItemCount(); n++)
          uris.add(data.getClipData().getItemAt(n).getUri());
      else if (data.getData() != null) uris.add(data.getData());
      for (Uri u : uris)
        try {
          getContentResolver()
              .takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
      worker.execute(
          () -> {
            ArrayList<Track> imports = store.readTracks("imports");
            Set<String> known = new HashSet<>();
            for (Track t : imports) known.add(t.uri);
            for (Uri u : uris) if (known.add(u.toString())) imports.add(store.importTrack(u));
            store.writeTracks("imports", imports);
            runOnUiThread(this::scan);
          });
    } else if (req == LYRICS && data.getData() != null && !lyricsFor.isEmpty()) {
      try (InputStream in = getContentResolver().openInputStream(data.getData())) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0 && out.size() < 262144) out.write(b, 0, n);
        store
            .prefs
            .edit()
            .putString(
                "lyrics:" + lyricsFor,
                new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8))
            .apply();
        lyricsDialog();
      } catch (Exception e) {
        toast("Cannot read lyrics file");
      }
    }
  }

  void lyricsDialog() {
    Track t = playback == null ? null : playback.current();
    if (t == null) {
      toast("Choose a track first");
      return;
    }
    String lyric = store.prefs.getString("lyrics:" + t.uri, "");
    List<Lyrics.Line> lines = Lyrics.parse(lyric);
    LinearLayout layout = column();
    layout.setPadding(dp(20), dp(12), dp(20), dp(12));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(layout);
    ArrayList<TextView> rows = new ArrayList<>();
    if (lines.isEmpty()) {
      TextView text =
          txt(
              lyric.isEmpty() ? "No lyrics attached. Import a local .lrc or .txt file." : lyric,
              16,
              fg);
      add(layout, text, -1, -2);
    } else
      for (Lyrics.Line l : lines) {
        TextView line = txt(l.words, 18, muted);
        line.setPadding(0, dp(8), 0, dp(8));
        rows.add(line);
        add(layout, line, -1, -2);
      }
    AlertDialog dialog =
        dialogBuilder()
            .setTitle(lines.isEmpty() ? "Local lyrics" : "Synchronized lyrics")
            .setView(scroll)
            .setNeutralButton(
                "Import",
                (d, p) -> {
                  lyricsFor = t.uri;
                  startActivityForResult(
                      new Intent(Intent.ACTION_OPEN_DOCUMENT)
                          .setType("*/*")
                          .addCategory(Intent.CATEGORY_OPENABLE),
                      LYRICS);
                })
            .setPositiveButton("Close", null)
            .create();
    dialog.show();
    if (!lines.isEmpty()) {
      Runnable follow =
          new Runnable() {
            int prev = -2;

            public void run() {
              if (!dialog.isShowing()) return;
              Track now = playback == null ? null : playback.current();
              if (now == null || !now.uri.equals(t.uri)) return;
              int at = Lyrics.current(lines, playback.position());
              if (at != prev) {
                if (prev >= 0) {
                  rows.get(prev).setTextColor(muted);
                  rows.get(prev).setTypeface(null, Typeface.NORMAL);
                }
                if (at >= 0) {
                  TextView active = rows.get(at);
                  active.setTextColor(accent);
                  active.setTypeface(null, Typeface.BOLD);
                  scroll.smoothScrollTo(0, Math.max(0, active.getTop() - scroll.getHeight() / 3));
                }
                prev = at;
              }
              handler.postDelayed(this, 250);
            }
          };
      handler.post(follow);
      dialog.setOnDismissListener(d -> handler.removeCallbacks(follow));
    }
  }

  void speedDialog() {
    LinearLayout c = column();
    c.setPadding(dp(17), dp(8), dp(17), dp(8));
    speedSlider(c, "Speed", "speed");
    speedSlider(c, "Pitch", "pitch");
    add(
        c,
        txt(
            "Device playback parameters; preloading is disabled when either value differs from"
                + " 1.00×.",
            12,
            muted),
        -1,
        -2);
    dialogBuilder()
        .setTitle("Playback speed and pitch")
        .setView(c)
        .setNeutralButton(
            "Reset",
            (d, p) -> {
              store.prefs.edit().putFloat("speed", 1).putFloat("pitch", 1).apply();
              if (playback != null) {
                playback.applySpeed();
                playback.rebuildPreload();
              }
              if (screen.equals("settings")) showSettings();
            })
        .setPositiveButton(
            "Done",
            (d, p) -> {
              if (screen.equals("settings")) showSettings();
            })
        .show();
  }

  void speedSlider(LinearLayout c, String title, String key) {
    TextView t =
        txt(
            title + "  " + String.format(Locale.ROOT, "%.2f×", store.prefs.getFloat(key, 1f)),
            15,
            fg);
    add(c, t, -1, -2);
    SeekBar bar = new SeekBar(this);
    bar.setProgressTintList(ColorStateList.valueOf(accent));
    bar.setThumbTintList(ColorStateList.valueOf(accent));
    bar.setMax(30);
    bar.setProgress(Math.round((store.prefs.getFloat(key, 1f) - .5f) * 20));
    add(c, bar, -1, 44);
    bar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar b) {}

          public void onStopTrackingTouch(SeekBar b) {
            if (playback != null) playback.rebuildPreload();
          }

          public void onProgressChanged(SeekBar b, int v, boolean user) {
            if (user) {
              float n = .5f + v * .05f;
              store.prefs.edit().putFloat(key, n).apply();
              t.setText(title + "  " + String.format(Locale.ROOT, "%.2f×", n));
              if (playback != null) playback.applySpeed();
            }
          }
        });
  }

  void sleepDialog() {
    String[] opts = {
      "Off", "15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "120 minutes"
    };
    int[] mins = {0, 15, 30, 45, 60, 90, 120};
    String title = "Sleep timer";
    if (playback != null && playback.sleepEnds > 0)
      title +=
          " • "
              + Math.max(0, (playback.sleepEnds - SystemClock.elapsedRealtime()) / 60000)
              + " min left";
    dialogBuilder()
        .setTitle(title)
        .setItems(
            opts,
            (d, p) -> {
              if (playback != null) {
                playback.setSleep(mins[p]);
                toast(
                    p == 0
                        ? "Sleep timer disabled"
                        : "Playback will pause in " + mins[p] + " minutes");
              }
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private ArrayList<MusicSources.Root> chosenMusicFolders() {
    return MusicSources.read(store.prefs.getString(MusicSources.SAVED, ""));
  }

  private String musicFoldersSummary() {
    if (!store.prefs.getBoolean(MusicSources.ONLY, false)) return "All indexed music";
    int n = chosenMusicFolders().size();
    return n == 0 ? "No folders selected" : n == 1 ? "1 selected folder" : n + " selected folders";
  }

  private void sourceScopeChanged() {
    // Keep saved playlists, queue, and ReplayGain data untouched. The old
    // library list is no longer representative of the selected scan scope.
    if (category.equals("Folders")) group = null;
    library = new ArrayList<>();
    artByAlbum.clear();
    invalidateThumbs();
    LibraryScanService.Job job = LibraryScanService.latest();
    if (job != null && job.running()) {
      deferredLibraryRefresh = true;
      LibraryScanService.stop(this, job);
    } else scan();
  }

  private void addMusicFolder(Uri folder) {
    MusicSources.Root chosen = null;
    if (folder != null && "com.android.externalstorage.documents".equals(folder.getAuthority())) {
      try {
        if (DocumentsContract.isTreeUri(folder))
          chosen = MusicSources.parse(DocumentsContract.getTreeDocumentId(folder));
      } catch (IllegalArgumentException ignored) {}
    }
    if (chosen == null) {
      toast("Choose a folder on internal storage or a removable drive.");
      return;
    }
    ArrayList<MusicSources.Root> roots = chosenMusicFolders();
    for (MusicSources.Root old : roots) {
      if (old.key().equals(chosen.key())) {
        toast("That folder is already selected.");
        return;
      }
    }
    roots.add(chosen);
    store.prefs.edit().putString(MusicSources.SAVED, MusicSources.save(roots))
        .putBoolean(MusicSources.ONLY, true).apply();
    sourceScopeChanged();
  }

  private void musicFoldersDialog() {
    ScrollView scroll = new ScrollView(this);
    LinearLayout pane = column();
    pane.setPadding(dp(16), dp(6), dp(16), dp(8));
    scroll.addView(pane);
    ArrayList<MusicSources.Root> roots = chosenMusicFolders();
    check(pane, "Only use selected folders", MusicSources.ONLY, false, this::sourceScopeChanged);
    add(pane, txt("Includes subfolders and music already indexed by Android. "
        + "Turn this off to use all storage, including file-picker imports.", 12, muted), -1, -2);
    space(pane, 7);
    LinearLayout rows = column();
    add(pane, rows, -1, -2);
    Runnable draw = new Runnable() {
      @Override public void run() {
        rows.removeAllViews();
        if (roots.isEmpty()) {
          add(rows, txt("No folders selected. Tap Add folder to choose one.", 14, muted), -1, -2);
          return;
        }
        for (MusicSources.Root root : roots) {
          LinearLayout row = row();
          weight(row, txt(root.display(), 14, fg));
          TextView remove = button("Remove", () -> {
            roots.remove(root);
            store.prefs.edit().putString(MusicSources.SAVED, MusicSources.save(roots)).apply();
            if (store.prefs.getBoolean(MusicSources.ONLY, false)) sourceScopeChanged();
            run();
          });
          remove.setContentDescription("Remove " + root.display() + " from music folders");
          add(row, remove, -2, 44);
          add(rows, row, -1, -2);
        }
      }
    };
    draw.run();
    dialogBuilder().setTitle("Music folders").setView(scroll)
        .setNegativeButton("Done", (d, w) -> { if (screen.equals("settings")) showSettings(); })
        .setPositiveButton("Add folder", (d, w) -> {
          Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
              .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
          try { startActivityForResult(picker, PICK_MUSIC_FOLDER); }
          catch (ActivityNotFoundException e) {
            toast("No Android folder picker is available.");
            musicFoldersDialog();
          }
        }).show();
  }

  private void categoryOrderDialog() {
    ArrayList<String> tabs = LibraryCategories.restore(store.prefs.getString("library_category_order", ""));
    ScrollView scroll = new ScrollView(this);
    LinearLayout rows = column();
    rows.setPadding(dp(16), dp(3), dp(16), dp(10));
    scroll.addView(rows);
    Runnable draw = new Runnable() {
      @Override public void run() {
        rows.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
          final int index = i;
          String name = tabs.get(i);
          LinearLayout row = row();
          row.setPadding(0, dp(3), 0, dp(3));
          weight(row, txt((i + 1) + ". " + name, 15, fg));
          for (int direction : new int[]{-1, 1}) {
            int target = i + direction;
            TextView move = button(direction < 0 ? "↑" : "↓", () -> {
              Collections.swap(tabs, index, target);
              run();
            });
            move.setContentDescription("Move " + name + (direction < 0 ? " up" : " down"));
            move.setEnabled(target >= 0 && target < tabs.size());
            if (!move.isEnabled()) move.setAlpha(.35f);
            add(row, move, 44, 44);
          }
          add(rows, row, -1, -2);
        }
      }
    };
    draw.run();
    AlertDialog dialog = dialogBuilder().setTitle("Library category order").setView(scroll)
        .setNegativeButton("Cancel", null)
        .setNeutralButton("Reset", null)
        .setPositiveButton("Save", (d, w) -> {
          store.prefs.edit().putString("library_category_order", String.join("|", tabs)).apply();
          libraryTabsScrollX = 0;
        }).create();
    dialog.show();
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
      tabs.clear();
      tabs.addAll(LibraryCategories.restore(""));
      draw.run();
    });
  }

  void showSettings() {
    base("settings");
    header("Settings", true);
    ScrollView s = new ScrollView(this);
    LinearLayout c = column();
    s.addView(c);
    weight(root, s);
    section(c, "Appearance");
    setting(c, "App emblem", emblemChoice().label, this::emblemDialog);
    setting(
        c,
        "Theme",
        store.prefs.getString("theme", "Graphite"),
        () ->
            choose(
                "Theme",
                "theme",
                Build.VERSION.SDK_INT >= 31
                    ? new String[] {"Graphite", "AMOLED", "AMOLED Violet", "Light", "Material You"}
                    : new String[] {"Graphite", "AMOLED", "AMOLED Violet", "Light"},
                "Graphite",
                () -> {
                  applyTheme();
                  showSettings();
                }));
    setting(
        c,
        "Track title formatting",
        store.prefs.getString("format", "%title%"),
        this::formatDialog);
    section(c, "Playback");
    setting(c, "Playback queue", "Manage upcoming tracks", this::showQueue);
    check(c, "Use Random instead of Shuffle", "random_instead_of_shuffle", false, () -> {
      if (playback != null) playback.shuffleControlChanged();
    });
    TextView randomHelp = txt("With Random on, Previous and Next each pick another track from "
        + "the queue. A track can come up again before the whole queue plays.", 12, muted);
    randomHelp.setPadding(dp(10), 0, dp(10), dp(8));
    add(c, randomHelp, -1, -2);
    setting(c, "ReplayGain", store.prefs.getString("rg_mode", "Off"), this::gainDialog);
    setting(c, "Now Playing shortcuts", "Choose and reorder four buttons", this::shortcutDialog);
    setting(
        c,
        "Equalizer",
        store.prefs.getBoolean("eq_enabled", false) ? "Enabled" : "Disabled",
        this::eqDialog);
    setting(
        c,
        "Playback speed and pitch",
        String.format(
            Locale.ROOT,
            "%.2f× / %.2f×",
            store.prefs.getFloat("speed", 1f),
            store.prefs.getFloat("pitch", 1f)),
        this::speedDialog);
    setting(c, "Seek controls",
        store.prefs.getBoolean("hold_seek_stepped", false)
            ? "Stepped • " + HoldSeek.stepSeconds(store.prefs.getInt("hold_seek_seconds", 5)) + " seconds"
            : "Smooth • " + SEEK_SPEED_NAMES[Math.max(0, Math.min(2, store.prefs.getInt("hold_seek_profile", 1)))],
        this::seekControlsDialog);
    setting(c, "Sleep timer", "Pause automatically", this::sleepDialog);
    check(
        c,
        "Preload next track (gapless where supported)",
        "preload",
        true,
        () -> {
          if (playback != null) playback.rebuildPreload();
        });
    section(c, "Library");
    check(c, "Include all indexed audio (not just music)", "all_audio", false, this::scan);
    setting(c, "Music folders", musicFoldersSummary(), this::musicFoldersDialog);
    setting(c, "Rescan music library", store.prefs.getBoolean(MusicSources.ONLY, false)
        ? "Selected music folders" : "Internal and removable storage", this::rescanLibrary);
    setting(c, "Category order", "Reorder the tabs at the top of the library", this::categoryOrderDialog);
    setting(c, "Import audio files", "Use Android's file picker", this::pickAudio);
    setting(c, "Create playlist", "Start a new playlist", () -> createPlaylist(null));
    setting(c, "Audio permission", hasAudioPermission() ? "Granted" : "Allow access to your local music",
        this::audioPermissionAction);
    section(c, "About");
    setting(c, "App updates", "Installed: " + installedVersion(), this::appUpdates);
    setting(c, "About Fooyang", installedVersion() + " • GPL-3.0-or-later", this::about);
  }

  private static final String[] SEEK_SPEED_NAMES = {"Gentle", "Normal", "Fast"};
  private static final int[] SEEK_STEPS = {2, 5, 10, 15, 30};

  private Spinner seekSpinner(String[] options, int selected) {
    Spinner spinner = new Spinner(this);
    ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    spinner.setSelection(selected);
    return spinner;
  }

  private void seekControlsDialog() {
    LinearLayout pane = column();
    pane.setPadding(dp(18), dp(8), dp(18), 0);
    int selectedStep = HoldSeek.stepSeconds(store.prefs.getInt("hold_seek_seconds", 5));
    int stepIndex = 1;
    String[] labels = new String[SEEK_STEPS.length];
    for (int i = 0; i < SEEK_STEPS.length; i++) {
      labels[i] = SEEK_STEPS[i] + " seconds";
      if (SEEK_STEPS[i] == selectedStep) stepIndex = i;
    }
    Spinner mode = seekSpinner(new String[]{"Smooth", "Stepped"},
        store.prefs.getBoolean("hold_seek_stepped", false) ? 1 : 0);
    Spinner step = seekSpinner(labels, stepIndex);
    String[] speeds = {"Gentle • 1.5× forward / 0.75× reverse",
        "Normal • 2× forward / 1× reverse", "Fast • 3× forward / 1.5× reverse"};
    Spinner speed = seekSpinner(speeds, Math.max(0, Math.min(2, store.prefs.getInt("hold_seek_profile", 1))));
    add(pane, txt("When you hold Next or Previous", 14, fg), -1, -2);
    add(pane, mode, -1, 48);
    add(pane, txt("Seek step (Stepped mode and accessibility seek)", 14, fg), -1, -2);
    add(pane, step, -1, 48);
    add(pane, txt("Speed (Smooth mode)", 14, fg), -1, -2);
    add(pane, speed, -1, 48);
    add(pane, txt("Short taps still skip tracks. Smooth speeds are approximate and depend on your device.", 12, muted), -1, -2);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(pane);
    dialogBuilder().setTitle("Seek controls").setView(scroll)
        .setPositiveButton("Save", (dialog, which) -> {
          store.prefs.edit().putBoolean("hold_seek_stepped", mode.getSelectedItemPosition() == 1)
              .putInt("hold_seek_seconds", SEEK_STEPS[step.getSelectedItemPosition()])
              .putInt("hold_seek_profile", speed.getSelectedItemPosition()).apply();
          if (screen.equals("settings")) showSettings();
        }).setNegativeButton("Cancel", null).show();
  }

  void section(LinearLayout c, String s) {
    space(c, 14);
    TextView t = txt(s.toUpperCase(Locale.ROOT), 12, accent);
    t.setTypeface(null, Typeface.BOLD);
    add(c, t, -1, -2);
    space(c, 7);
  }

  void setting(LinearLayout c, String title, String desc, Runnable action) {
    LinearLayout l = column();
    l.setBackground(round(panel, 12));
    l.setPadding(dp(13), dp(11), dp(13), dp(11));
    add(l, txt(title, 16, fg), -1, -2);
    add(l, txt(desc, 12, muted), -1, -2);
    l.setOnClickListener(v -> action.run());
    add(c, l, -1, -2);
    space(c, 5);
  }

  void check(LinearLayout c, String title, String key, boolean def, Runnable action) {
    Switch s = new Switch(this);
    s.setText(title);
    s.setTextColor(fg);
    s.setTextSize(15);
    s.setChecked(store.prefs.getBoolean(key, def));
    s.setPadding(dp(10), dp(6), dp(10), dp(6));
    s.setMinHeight(dp(54));
    s.setThumbTintList(ColorStateList.valueOf(accent));
    s.setOnCheckedChangeListener(
        (b, on) -> {
          store.prefs.edit().putBoolean(key, on).apply();
          action.run();
        });
    add(c, s, -1, -2);
  }

  private EmblemChoice emblemChoice() {
    return EmblemChoice.fromId(store.prefs.getInt(EmblemChoice.KEY, EmblemChoice.WHITE_OUTLINE.id));
  }

  private ComponentName launcher(EmblemChoice choice) {
    return new ComponentName(getPackageName(), choice.launcher);
  }

  private void emblemDialog() {
    EmblemChoice[] choices = EmblemChoice.values();
    String[] labels = new String[choices.length];
    for (int i = 0; i < choices.length; i++) labels[i] = choices[i].label;
    ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, labels) {
      @Override public View getView(int position, View v, ViewGroup parent) {
        CheckedTextView item = (CheckedTextView) super.getView(position, v, parent);
        android.graphics.drawable.Drawable icon = getDrawable(choices[position].preview);
        if (icon != null) icon.setBounds(0, 0, dp(36), dp(36));
        item.setMinHeight(dp(53));
        item.setCompoundDrawablePadding(dp(12));
        item.setCompoundDrawablesRelative(icon, null, null, null);
        return item;
      }
    };
    dialogBuilder().setTitle("App emblem")
        .setSingleChoiceItems(adapter, emblemChoice().ordinal(), (d, position) -> {
          EmblemChoice selected = choices[position];
          if (selected != emblemChoice() && switchEmblem(selected)) {
            store.prefs.edit().putInt(EmblemChoice.KEY, selected.id).apply();
            toast("Emblem changed. Your launcher may take a moment to refresh.");
            if (screen.equals("settings")) showSettings();
          }
          d.dismiss();
        }).setNegativeButton("Cancel", null).show();
  }

  private void reconcileEmblem() {
    EmblemChoice selected = emblemChoice();
    PackageManager pm = getPackageManager();
    for (EmblemChoice choice : EmblemChoice.values()) {
      int state = pm.getComponentEnabledSetting(launcher(choice));
      boolean enabled = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
          || (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
              && choice == EmblemChoice.WHITE_OUTLINE);
      if (enabled != (choice == selected)) {
        switchEmblem(selected);
        return;
      }
    }
  }

  private boolean switchEmblem(EmblemChoice selected) {
    PackageManager pm = getPackageManager();
    int flags = PackageManager.DONT_KILL_APP;
    try {
      if (Build.VERSION.SDK_INT >= 33) {
        ArrayList<PackageManager.ComponentEnabledSetting> settings = new ArrayList<>();
        for (EmblemChoice choice : EmblemChoice.values())
          settings.add(new PackageManager.ComponentEnabledSetting(
              launcher(choice),
              choice == selected ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                 : PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags));
        pm.setComponentEnabledSettings(settings);
      } else {
        pm.setComponentEnabledSetting(launcher(selected), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags);
        for (EmblemChoice choice : EmblemChoice.values()) if (choice != selected)
          pm.setComponentEnabledSetting(launcher(choice), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags);
      }
      return true;
    } catch (RuntimeException e) {
      toast("Android couldn't change the launcher emblem");
      return false;
    }
  }

  void choose(String title, String key, String[] opts, String fallback, Runnable after) {
    dialogBuilder()
        .setTitle(title)
        .setSingleChoiceItems(
            opts,
            Arrays.asList(opts).indexOf(store.prefs.getString(key, fallback)),
            (d, p) -> {
              store.prefs.edit().putString(key, opts[p]).apply();
              d.dismiss();
              after.run();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void formatDialog() {
    LinearLayout c = column();
    c.setPadding(dp(19), dp(12), dp(19), dp(8));
    EditText e = new EditText(this);
    e.setTextColor(fg);
    e.setText(store.prefs.getString("format", "%title%"));
    e.setTextSize(16);
    e.setSingleLine();
    add(c, e, -1, -2);
    TextView preview = txt("", 14, fg);
    add(c, preview, -1, -2);
    TextView help =
        txt(
            "Fields: %title%, %artist%, %album%, %tracknumber%, %year%, %length%. Functions: $num,"
                + " $upper, $lower, $trim, $if2, $replace. This is only a small FooScript subset.",
            12, muted);
    add(c, help, -1, -2);
    Track sample =
        playback != null && playback.current() != null
            ? playback.current()
            : library.isEmpty()
                ? new Track(
                    "",
                    "Track title",
                    "Artist",
                    "Album",
                    "Artist",
                    "Genre",
                    "Folder",
                    "file.flac",
                    "audio/flac",
                    200000,
                    1,
                    3,
                    2026)
                : library.get(0);
    preview.setText("Preview: " + FooyinLogic.format(e.getText().toString(), sample));
    e.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int a, int b, int x) {}

          public void onTextChanged(CharSequence s, int a, int b, int x) {
            preview.setText("Preview: " + FooyinLogic.format(s.toString(), sample));
          }

          public void afterTextChanged(Editable x) {}
        });
    dialogBuilder()
        .setTitle("Title formatting")
        .setView(c)
        .setPositiveButton(
            "Save",
            (d, p) -> {
              store.prefs.edit().putString("format", e.getText().toString()).apply();
              if (screen.equals("settings")) showSettings();
              else refreshRows();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void gainDialog() {
    LinearLayout c = column();
    c.setPadding(dp(18), dp(7), dp(18), dp(7));
    String[] modes = {"Off", "Track", "Album", "Playback order"};
    Spinner spin = new Spinner(this);
    spin.setAdapter(
        new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, modes));
    spin.setSelection(
        Math.max(0, Arrays.asList(modes).indexOf(store.prefs.getString("rg_mode", "Off"))));
    add(c, txt("Gain source", 14, fg), -1, -2);
    add(c, spin, -1, 48);
    check(
        c,
        "Apply gain",
        "rg_apply",
        true,
        () -> {
          if (playback != null) playback.applyGain();
        });
    check(
        c,
        "Prevent clipping using peak data",
        "rg_clip",
        true,
        () -> {
          if (playback != null) playback.applyGain();
        });
    check(c, "Allow volume boost", "rg_boost", true, () -> {
      if (playback != null) playback.applyGain();
    });
    check(c, "Scan true peaks (slower)", "rg_true_peak", false, () -> {
      if (playback != null) {
        playback.cancelAutoScan();
        playback.applyGain();
        playback.refreshAutoScan();
      }
    });
    gainSlider(c, "Preamp for tagged tracks", "rg_preamp");
    gainSlider(c, "Preamp for untagged tracks", "rg_untagged");
    check(c, "Auto-scan tracks missing gain", "rg_auto", false, () -> {
      if (playback != null) playback.refreshAutoScan();
    });
    add(
        c,
        txt(
            "Boost is a fixed gain, not compression. With clipping protection on, "
                + "a boost needs peak data. True peak scans use more battery and reserve "
                + "1 dB of headroom. Run Scan… to measure true peaks for existing tracks. "
                + "File tags are not changed.",
            12,
            muted),
        -1,
        -2);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(c);
    dialogBuilder()
        .setTitle("ReplayGain")
        .setView(scroll)
        .setPositiveButton(
            "Save",
            (d, p) -> {
              store
                  .prefs
                  .edit()
                  .putString("rg_mode", modes[spin.getSelectedItemPosition()])
                  .apply();
              if (playback != null) playback.applyGain();
              if (screen.equals("settings")) showSettings();
            })
        .setNeutralButton("Scan…", (d, p) -> {
          store.prefs.edit().putString("rg_mode", modes[spin.getSelectedItemPosition()]).apply();
          if (playback != null) playback.applyGain();
          scanChoices();
        })
        .setNegativeButton("Close", null)
        .show();
  }

  void scanChoices() {
    GainScanService.Job latest = GainScanService.latest();
    if (latest != null && latest.running()) {
      showGainProgress(latest);
      return;
    }
    String[] choices = latest == null
        ? new String[]{"Current track", "Music library"}
        : new String[]{"Current track", "Music library", "Last scan result"};
    dialogBuilder().setTitle("Scan ReplayGain")
        .setItems(choices, (d, which) -> {
          if (which == 0) {
            Track t = playback == null ? null : playback.current();
            if (t == null) { toast("Choose a track first"); return; }
            scanGain(Collections.singletonList(t));
          } else if (which == 1) {
            if (library.isEmpty()) { toast("Scan or import music into the library first"); return; }
            scanGain(new ArrayList<>(library));
          } else {
            showGainProgress(latest);
          }
        }).setNegativeButton("Cancel", null).show();
  }

  void scanGain(List<Track> tracks) {
    GainScanService.Job job = GainScanService.begin(this, tracks);
    if (job == null) return;
    showGainProgress(job);
    requestScanNotifications();
  }

  void showGainProgress(GainScanService.Job job) {
    if (gainProgress != null) gainProgress.dismiss();
    LinearLayout content = column();
    content.setPadding(dp(20), dp(10), dp(20), 0);
    TextView label = txt("", 14, fg);
    add(content, label, -1, -2);
    ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(job.total);
    add(content, bar, -1, 24);
    boolean canNotify = getSystemService(NotificationManager.class).areNotificationsEnabled();
    TextView hint = txt(canNotify
        ? "Hide this window and keep listening. Stop here or in the scan notification."
        : "Hide this window and keep listening. Reopen ReplayGain → Scan… to stop.",
        12, muted);
    add(content, hint, -1, -2);
    AlertDialog dialog = dialogBuilder().setTitle(job.truePeak ? "Scanning ReplayGain true peaks" : "Scanning ReplayGain")
        .setView(content)
        .setNegativeButton("Hide", null)
        .setPositiveButton("Stop", null)
        .create();
    dialog.show();
    gainProgress = dialog;
    Runnable poll = new Runnable() {
      @Override public void run() {
        if (closing || !dialog.isShowing()) return;
        boolean running = job.running();
        int done = job.done;
        bar.setProgress(done);
        label.setText(running
            ? done + " of " + job.total + " checked • up to " + job.workers
                + (job.workers == 1 ? " track at a time" : " tracks at a time")
                + (job.track.isEmpty() ? "" : "\n" + job.track)
            : job.report() + "\n\nCompleted measurements stay saved in Fooyang.");
        hint.setVisibility(running ? View.VISIBLE : View.GONE);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(running ? "Hide" : "Close");
        Button action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        action.setText(running ? "Stop" : "Use Track gain");
        action.setVisibility(running || job.done > 0 ? View.VISIBLE : View.GONE);
        if (!running) dialog.setTitle(job.outcome);
        if (running) handler.postDelayed(this, 400);
      }
    };
    dialog.setOnDismissListener(d -> {
      handler.removeCallbacks(poll);
      if (gainProgress == dialog) gainProgress = null;
    });
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if ("Stop".contentEquals(dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText())) {
        GainScanService.stop(this, job);
        return;
      }
      if (job.running()) return;
      store.prefs.edit().putString("rg_mode", "Track").putBoolean("rg_apply", true).apply();
      if (playback != null) playback.applyGain();
      if (screen.equals("settings")) showSettings();
      else updatePlayer();
      dialog.dismiss();
    });
    poll.run();
  }

  void gainSlider(LinearLayout c, String label, String key) {
    float initial = store.prefs.getFloat(key, 0);
    TextView t = txt(label + ": " + initial + " dB", 14, fg);
    add(c, t, -1, -2);
    SeekBar s = new SeekBar(this);
    s.setMax(36);
    s.setProgress((int) (initial + 18));
    add(c, s, -1, 44);
    s.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar b) {}

          public void onStopTrackingTouch(SeekBar b) {}

          public void onProgressChanged(SeekBar b, int v, boolean user) {
            if (user) {
              float db = v - 18;
              store.prefs.edit().putFloat(key, db).apply();
              t.setText(label + ": " + db + " dB");
              if (playback != null) playback.applyGain();
            }
          }
        });
  }

  void eqDialog() {
    boolean forcedDevice = store.prefs.getBoolean(SessionBoost.FORCE_DEVICE_EQ, false);
    boolean automaticFallback = !forcedDevice && playback != null && playback.fullEqFallback();
    boolean usingDevice = forcedDevice || automaticFallback;
    LinearLayout c = column();
    c.setPadding(dp(18), dp(7), dp(18), dp(7));
    final AlertDialog[] shown = {null};
    check(c, "Enable equalizer", "eq_enabled", false, () -> {
      if (playback != null) {
        playback.applyEq();
        if (!usingDevice && playback.fullEqFallback() && shown[0] != null) {
          shown[0].dismiss();
          eqDialog();
        }
      }
    });
    check(c, "Use Android device equalizer", SessionBoost.FORCE_DEVICE_EQ, false, () -> {
      if (playback != null) playback.applyEq();
      if (shown[0] != null) shown[0].dismiss();
      eqDialog();
    });

    String detail;
    if (automaticFallback)
      detail = "Full 10-band EQ isn't available for this audio session. Showing device controls.";
    else if (usingDevice) detail = "Using the equalizer supplied by Android.";
    else detail = "31 Hz–16 kHz · 10 bands · ±12 dB. Boosting bands can cause clipping even with ReplayGain clipping protection.";
    add(c, txt(detail, 12, muted), -1, -2);

    ArrayList<String> keys = new ArrayList<>();
    if (!usingDevice) {
      for (int i = 0; i < FullEqBands.CENTER_HZ.length; i++) {
        String key = SessionBoost.fullKey(i);
        keys.add(key);
        eqBandControl(c, key, FullEqBands.CENTER_HZ[i], FullEqBands.MIN_MB, FullEqBands.MAX_MB);
      }
    } else {
      android.media.audiofx.Equalizer eq = playback == null ? null : playback.eq;
      try {
        if (eq != null) {
          short[] range = eq.getBandLevelRange();
          for (short i = 0; i < eq.getNumberOfBands(); i++) {
            String key = "eq_" + i;
            keys.add(key);
            eqBandControl(c, key, eq.getCenterFreq(i) / 1000, range[0], range[1]);
          }
        }
      } catch (RuntimeException ignored) {}
      if (keys.isEmpty()) {
        boolean selected = playback != null && playback.current() != null;
        add(c, txt(selected ? "No device EQ controls are available for this audio session."
            : "Start a track to check whether the device equalizer is available.", 13, muted), -1, -2);
      }
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(c);
    shown[0] = dialogBuilder()
        .setTitle(usingDevice ? "Device equalizer" : "10-band equalizer")
        .setView(scroll)
        .setNeutralButton("Reset", (d, p) -> {
          android.content.SharedPreferences.Editor edit = store.prefs.edit();
          for (String key : keys) edit.putInt(key, 0);
          edit.apply();
          if (playback != null) playback.applyEq();
        })
        .setPositiveButton("Done", (d, p) -> {
          if (screen.equals("settings")) showSettings();
        })
        .show();
  }

  private void eqBandControl(LinearLayout c, String key, int hz, int min, int max) {
    String f = hz >= 1000 && hz % 1000 == 0 ? (hz / 1000) + " kHz" : hz + " Hz";
    int value = Math.max(min, Math.min(max, store.prefs.getInt(key, 0)));
    TextView label = txt(eqBandLabel(f, value), 13, fg);
    add(c, label, -1, -2);
    SeekBar band = new SeekBar(this);
    band.setContentDescription(f + " equalizer band");
    band.setProgressTintList(ColorStateList.valueOf(accent));
    band.setThumbTintList(ColorStateList.valueOf(accent));
    band.setMax(max - min);
    band.setProgress(value - min);
    add(c, band, -1, 40);
    band.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onStartTrackingTouch(SeekBar b) {}
      public void onStopTrackingTouch(SeekBar b) {}
      public void onProgressChanged(SeekBar b, int progress, boolean user) {
        if (!user) return;
        int updated = progress + min;
        store.prefs.edit().putInt(key, updated).apply();
        label.setText(eqBandLabel(f, updated));
        if (playback != null) playback.applyEq();
      }
    });
  }

  private static String eqBandLabel(String frequency, int millibels) {
    return String.format(Locale.getDefault(), "%s • %+.1f dB", frequency, millibels / 100f);
  }

  String installedVersion() {
    try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
    catch (PackageManager.NameNotFoundException e) { return "Unknown"; }
  }

  void appUpdates() {
    if (pendingUpdate != null) {
      String verified = pendingUpdate;
      pendingUpdate = null; // The install prompt can restore it.
      if (UpdateFiles.safeName(verified) && new File(AppUpdater.directory(this), verified).isFile()) {
        offerInstall(verified);
        return;
      }
    }
    LinearLayout pane = column();
    pane.setPadding(dp(18), dp(6), dp(18), dp(3));
    add(pane, txt("Installed: " + installedVersion(), 15, fg), -1, -2);
    add(pane, txt("Updates from " + UpdateSpec.OFFICIAL_REPOSITORY, 13, muted), -1, -2);
    Switch launch = new Switch(this);
    launch.setText("Check on launch (at most daily)");
    launch.setTextColor(fg);
    launch.setChecked(store.prefs.getBoolean("update_auto", false));
    launch.setOnCheckedChangeListener((v, enabled) -> store.prefs.edit()
        .putBoolean("update_auto", enabled).apply());
    add(pane, launch, -1, 50);
    dialogBuilder().setTitle("App updates").setView(pane)
        .setPositiveButton("Check", (d, w) -> checkUpdate(false))
        .setNegativeButton("Close", null)
        .show();
  }

  void checkOnLaunch() {
    if (!store.prefs.getBoolean("update_auto", false)) return;
    long now = System.currentTimeMillis(), last = store.prefs.getLong("update_checked", 0);
    if (now < last || now - last >= 86400000L) checkUpdate(true);
  }

  void checkUpdate(boolean quiet) {
    if (updateBusy || updateWorker.isShutdown()) {
      if (!quiet) toast("An update check is already running");
      return;
    }
    updateBusy = true;
    store.prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply();
    if (!quiet) toast("Checking for Fooyang updates…");
    updateWorker.execute(() -> {
      AppUpdater.Offer found = null;
      String error = null;
      try { found = new AppUpdater(this).check(); }
      catch (Exception e) {
        String detail = e.getMessage();
        error = (e instanceof IOException || e instanceof IllegalArgumentException) && detail != null
            ? detail : "The release manifest could not be read.";
      }
      AppUpdater.Offer offer = found;
      String problem = error;
      runOnUiThread(() -> {
        updateBusy = false;
        if (closing || !updateVisible) return;
        if (problem != null) { if (!quiet) toast(problem); return; }
        if (offer == null) { if (!quiet) toast("No newer update is available"); return; }
        dialogBuilder().setTitle("Fooyang " + offer.spec.versionName)
            .setMessage("A newer Fooyang release is available. The app checks the download and signing certificate before Android installs it.")
            .setPositiveButton("Download", (d, w) -> downloadUpdate(offer))
            .setNegativeButton("Later", null).show();
      });
    });
  }

  void downloadUpdate(AppUpdater.Offer offer) {
    if (updateBusy || updateWorker.isShutdown()) return;
    updateBusy = true;
    toast("Downloading and verifying update…");
    updateWorker.execute(() -> {
      String filename = null;
      String error = null;
      try { filename = new AppUpdater(this).download(offer).getName(); }
      catch (Exception e) {
        error = e instanceof IOException ? e.getMessage() : "Android could not verify the update.";
      }
      String ready = filename, problem = error;
      runOnUiThread(() -> {
        updateBusy = false;
        if (closing) return;
        if (ready != null) {
          pendingUpdate = ready;
          if (updateVisible) offerInstall(ready);
        } else if (updateVisible) toast(problem == null ? "The update could not be downloaded" : problem);
      });
    });
  }

  void offerInstall(String verifiedName) {
    if (!UpdateFiles.safeName(verifiedName) || !new File(AppUpdater.directory(this), verifiedName).isFile()) {
      pendingUpdate = null;
      toast("The verified download is no longer stored. Check again.");
      return;
    }
    pendingUpdate = verifiedName;
    dialogBuilder().setTitle("Update verified")
        .setMessage("Install the downloaded update over the current version. Android will handle installation.")
        .setPositiveButton("Open installer", (d, w) -> {
          try {
            if (!getPackageManager().canRequestPackageInstalls()) {
              Intent enable = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                  Uri.parse("package:" + getPackageName()));
              startActivityForResult(enable, ALLOW_UPDATE_INSTALL);
              return;
            }
            Uri uri = UpdateFiles.uri(this, verifiedName);
            Intent install = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, UpdateFiles.APK_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.setClipData(ClipData.newRawUri("Verified Fooyang update", uri));
            startActivity(install);
            pendingUpdate = null;
          } catch (ActivityNotFoundException | SecurityException e) {
            toast("Android could not open its package installer");
          }
        }).setNegativeButton("Later", (d, w) -> pendingUpdate = null).show();
  }

  void about() {
    dialogBuilder()
        .setTitle("About Fooyang")
        .setMessage(
            getString(org.fooyin.mobile.unofficial.R.string.app_description) + "\n\n"
                + "Fooyang adapts parts of fooyin 0.16.2 for Android.\n\n"
                + "GPL-3.0-or-later. Portions of ReplayGain, shuffle ordering and formatting logic"
                + " adapted from upstream fooyin by Luke Taylor. Native Android UI and MediaPlayer"
                + " backend.\n\n"
                + "No ads or telemetry. Internet is used only for optional GitHub release checks and APK downloads.\n\n"
                + "Not the desktop playback engine: codec support, audio output, and gapless"
                + " behavior depend on the device.\n\n"
                + "Upstream: github.com/fooyin/fooyin")
        .setPositiveButton("Close", null)
        .show();
  }

  AlertDialog.Builder dialogBuilder() {
    if ("AMOLED Violet".equals(store.prefs.getString("theme", "Graphite")))
      return new AlertDialog.Builder(this, org.fooyin.mobile.unofficial.R.style.AmoledVioletDialog);
    if (materialYou())
      return new AlertDialog.Builder(this, org.fooyin.mobile.unofficial.R.style.MaterialYouDialog);
    return new AlertDialog.Builder(
        this,
        store.prefs.getString("theme", "Graphite").equals("Light")
            ? android.R.style.Theme_Material_Light_Dialog_Alert
            : android.R.style.Theme_Material_Dialog_Alert);
  }

  void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
  }

  @Override
  public void onBackPressed() {
    if (!screen.equals("library")) {
      showLibrary();
    } else if (group != null) {
      group = null;
      search = "";
      showLibrary();
    } else super.onBackPressed();
  }
}
