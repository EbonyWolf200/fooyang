package org.fooyin.mobile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class LogicTest {
  static void check(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
  }

  static void near(double actual, double expected, String msg) {
    check(Math.abs(actual - expected) < 1e-6, msg + ": " + actual);
  }

  static void le(ByteArrayOutputStream out, int n) {
    out.write(n & 255);
    out.write((n >> 8) & 255);
    out.write((n >> 16) & 255);
    out.write((n >> 24) & 255);
  }

  public static void main(String[] args) throws Exception {
    check(EmblemChoice.fromId(-1) == EmblemChoice.WHITE_OUTLINE, "unset emblem defaults to white outline");
    check(EmblemChoice.fromId(42) == EmblemChoice.WHITE_OUTLINE, "invalid emblem defaults to white outline");
    check(EmblemChoice.fromId(0) == EmblemChoice.WOLF, "retains explicit grayscale wolf");
    check(EmblemChoice.fromId(1) == EmblemChoice.MINT_WOLF, "retains mint wolf");
    check(EmblemChoice.fromId(2) == EmblemChoice.CLASSIC, "retains classic equalizer");
    check(EmblemChoice.fromId(3) == EmblemChoice.DRAGON, "retains grayscale dragon");
    check(EmblemChoice.fromId(4) == EmblemChoice.MINT_DRAGON, "retains mint dragon");

    check(EmblemChoice.fromId(5) == EmblemChoice.WHITE_OUTLINE, "retains outlined white dragon");
    check(EmblemChoice.fromId(6) == EmblemChoice.MINT_OUTLINE, "retains outlined mint dragon");
    check(EmblemChoice.WHITE_OUTLINE.launcher.endsWith(".MainActivity"),
        "default launcher keeps its existing component name");
    check(!EmblemChoice.DRAGON.launcher.equals(EmblemChoice.WHITE_OUTLINE.launcher),
        "legacy black-and-white selection has its own alias");

    check(EmblemChoice.fromId(7) == EmblemChoice.VIOLET_DRAGON, "retains black dragon with violet eyes");

    check(EmblemChoice.fromId(8) == EmblemChoice.VIOLET_NOSTRILS, "retains violet dragon with visible nostrils");
    check(!EmblemChoice.VIOLET_NOSTRILS.launcher.equals(EmblemChoice.VIOLET_DRAGON.launcher),
        "the two violet emblems have separate launcher aliases");

    check(FooyinLogic.landscapeCoverSize(236, 184, 242) == 184,
        "landscape art fits a short area without cropping");
    check(FooyinLogic.landscapeCoverSize(142, 220, 242) == 142,
        "landscape art fits a narrow area without cropping");
    check(FooyinLogic.landscapeCoverSize(500, 480, 242) == 242,
        "landscape art caps its size on large displays");
    check(FooyinLogic.landscapeCoverSize(0, 220, 242) == 0,
        "landscape art waits for layout measurement");

    PlayNextOrder priority = new PlayNextOrder();
    priority.inserted(2, true);
    priority.inserted(2, true);
    priority.inserted(0, false);
    check(priority.peek(false, 0) == 3, "latest explicit pick comes first");
    check(priority.peek(false, 2) == -1 && priority.peek(true, 2) == 3,
        "automatic repeat-one remains on but manual next uses the pick");
    check(priority.displayOrder(Arrays.asList(0, 1, 2, 4, 3), 1)
        .equals(Arrays.asList(0, 1, 3, 4, 2)), "queue shows pending picks after current");
    priority.started(3);
    check(priority.peek(false, 0) == 4, "starting the pick consumes it");
    priority.removed(1);
    check(priority.peek(false, 0) == 3, "deleting an earlier track remaps the pick");
    PlayNextOrder restored = new PlayNextOrder();
    restored.restore(priority.save(), 4, 0);
    check(restored.peek(false, 0) == 3, "pending track survives save and restore");
    restored.restore("3,3,-2,99,bad,0", 4, 0);
    check(restored.save().equals("3"), "restore ignores invalid, duplicate, and playing entries");
    restored.removed(3);
    check(restored.peek(false, 0) == -1, "removing a pending track clears it");

    UpdateSpec stable = new UpdateSpec(23, "1.0.0", "fooyin-mobile-v1.0.0.apk",
        String.join("", Collections.nCopies(64, "a")), 1024);
    check(UpdateSpec.newer(stable.versionCode, 22), "stable upgrade from 0.2.6 beta");
    check("v1.0.0".equals(UpdateSpec.releaseTag(UpdateSpec.OFFICIAL_REPOSITORY,
        UpdateSpec.pinnedAsset(UpdateSpec.OFFICIAL_REPOSITORY, "v1.0.0", UpdateSpec.MANIFEST))),
        "stable upgrade manifest tag");

    Track t =
        new Track(
            "",
            "Alpha",
            "Artist",
            "Album",
            "Album artist",
            "Rock",
            "folder",
            "file.flac",
            "audio/flac",
            120000,
            1,
            3,
            2025);
    check(
        FooyinLogic.format("%artist% — $num(%tracknumber%,2) %title%", t)
            .equals("Artist — 03 Alpha"),
        "format");
    check(
        FooyinLogic.format("$upper($if2(%unsupported%,%title%))", t).equals("ALPHA"),
        "nested format");
    check(FooyinLogic.format("$replace(%title%,Alpha,Beta)", t).equals("Beta"), "replace");
    FooyinLogic.Gain g = new FooyinLogic.Gain();
    g.tag("REPLAYGAIN_TRACK_GAIN", "-6.0 dB");
    g.tag("REPLAYGAIN_ALBUM_GAIN", "-4 dB");
    g.tag("REPLAYGAIN_TRACK_PEAK", "0.99");
    near(
        FooyinLogic.gain(g, "Track", false, true, true, 0, 0),
        Math.pow(10, -6 / 20.0),
        "track gain");
    near(
        FooyinLogic.gain(g, "Playback order", false, true, true, 0, 0),
        Math.pow(10, -4 / 20.0),
        "album selection");
    near(
        FooyinLogic.gain(g, "Playback order", true, true, true, 0, 0),
        Math.pow(10, -6 / 20.0),
        "shuffle selection");
    near(FooyinLogic.gain(g, "Off", false, true, true, 0, 0), 1, "off");
    near(FooyinLogic.gain(g, "Track", false, true, true, 12, 0), 1 / .99, "clipping");
    FooyinLogic.Gain quiet = new FooyinLogic.Gain();
    quiet.trackGain = 6.0;
    quiet.trackPeak = .35;
    near(FooyinLogic.gain(quiet, "Track", false, true, true, 0, 0, true, false),
        Math.pow(10, .3), "quiet tracks receive fixed positive gain");
    near(FooyinLogic.gain(quiet, "Track", false, true, true, 0, 0, false, false),
        1, "boost toggle preserves unity");
    quiet.trackPeak = .6;
    near(FooyinLogic.gain(quiet, "Track", false, true, true, 0, 0, true, false),
        1 / .6, "sample peak caps positive gain");
    quiet.trackPeak = null;
    near(FooyinLogic.gain(quiet, "Track", false, true, true, 0, 0, true, false),
        1, "no peak data means no boost with protection");
    near(FooyinLogic.gain(quiet, "Track", false, true, false, 0, 0, true, false),
        Math.pow(10, .3), "clipping protection can be disabled");
    quiet.albumGain = 3.0;
    quiet.albumPeak = .5;
    quiet.trackPeak = .93;
    quiet.trackPeakScannedTrue = true;
    near(FooyinLogic.gain(quiet, "Album", false, true, true, 0, 0, true, true),
        Math.pow(10, -.05) / .93, "higher measured true peak protects album mode");
    near(FooyinLogic.gain(quiet, "Track", false, true, true, 0, 0, false, true),
        Math.pow(10, -.05) / .93, "attenuation remains with boost disabled");
    for (int rate : new int[] {44100, 48000, 96000}) {
      LoudnessMeter sample = new LoudnessMeter(rate, 2);
      LoudnessMeter truePeak = new LoudnessMeter(rate, 2, true);
      for (int i = 0; i < rate; i++) {
        // A synthetic quarter-rate tone peaking halfway between samples.
        double edge = Math.min(1, Math.min(i, rate - 1 - i) / 180.0);
        double l = .4 * edge * Math.sin(i * Math.PI / 2 + Math.PI / 4);
        double r = .99 * edge * Math.sin(i * Math.PI / 2 + Math.PI / 4);
        sample.frame(l, r);
        truePeak.frame(l, r);
      }
      near(sample.measuredPeak(), .99 / Math.sqrt(2), "sample peak on louder channel");
      check(Math.abs(truePeak.measuredPeak() - .99) < .003, "true peak recovers intersample amplitude");
      near(truePeak.lufs(), sample.lufs(), "interpolation never affects loudness result");
      near(truePeak.measuredPeak(), truePeak.measuredPeak(), "true peak EOF flush is repeatable");
    }
    ArrayList<Integer> shuffle = FooyinLogic.shuffle(32, 10, new Random(42));
    check(
        shuffle.get(0) == 10 && new HashSet<>(shuffle).size() == 32,
        "shuffle anchor + permutation");
    check(FooyinLogic.restoreOrder(FooyinLogic.encodeOrder(shuffle), 32).equals(shuffle),
        "shuffle order survives reload");
    check(FooyinLogic.restoreOrder("0,0", 2).isEmpty(), "duplicate queue indexes rejected");
    check(FooyinLogic.restoreOrder("0,2", 2).isEmpty(), "out-of-range queue indexes rejected");
    ArrayList<Integer> order = new ArrayList<>(Arrays.asList(3, 1, 0, 2, 4));
    FooyinLogic.removeFromOrder(order, 1);
    check(order.equals(Arrays.asList(2, 0, 1, 3)), "remove preserves shuffle order");
    Track a = new Track("content://a", "A", "", "", "", "", "", "", "", 0, 0, 0, 0);
    Track b = new Track("content://b", "B", "", "", "", "", "", "", "", 0, 0, 0, 0);
    Track c = new Track("content://c", "C", "", "", "", "", "", "", "", 0, 0, 0, 0);
    List<Track> pool = Arrays.asList(a, a, b, c);
    RandomOrder fresh = new RandomOrder(new Random(42));
    int[] hits = new int[4];
    for (int i = 0; i < 10000; i++) hits[fresh.next(pool, 0, true, 2)]++;
    check(hits[0] == 0 && hits[1] == 0 && Math.abs(hits[2] - hits[3]) < 500,
        "manual draws ignore Repeat one, avoid immediate repeats, and stay uniform");
    int automatic = fresh.next(pool, 0, false, 0);
    fresh.next(pool, 0, true, 0);
    check(automatic == fresh.next(pool, 0, false, 0), "preload and completion agree");
    check(fresh.next(pool, 0, false, 2) == 0, "Repeat one still repeats automatically");
    fresh.reset();
    check(fresh.next(Arrays.asList(a,b), 0, false, 0) == 1, "two-track pool keeps playing");
    fresh.reset();
    check(fresh.next(Arrays.asList(a,b), 1, false, 0) == 0, "random can revisit before cycling a list");
    check(fresh.next(Collections.singletonList(a), 0, false, 0) == -1, "one track ends when repeat is off");
    check(fresh.next(Collections.singletonList(a), 0, false, 1) == 0, "one track repeats in Repeat all");
    check(fresh.next(Collections.emptyList(), -1, true, 0) == -1, "empty pool cannot draw");
    List<String> defaultTabs = Arrays.asList("Tracks", "Albums", "Artists",
        "Album artists", "Folders", "Genres", "Playlists");
    check(LibraryCategories.restore("").equals(defaultTabs), "default category order");
    List<String> reorderedTabs = Arrays.asList("Playlists", "Genres", "Albums",
        "Tracks", "Artists", "Album artists", "Folders");
    check(LibraryCategories.restore(String.join("|", reorderedTabs)).equals(reorderedTabs),
        "category order persists");
    check(LibraryCategories.restore("Playlists|unknown|Playlists|Tracks").equals(Arrays.asList(
        "Playlists", "Tracks", "Albums", "Artists", "Album artists", "Folders", "Genres")),
        "invalid categories never hide or duplicate tabs");
    Track internalMusic = new Track("content://media/external_primary/audio/media/19",
        "Song", "", "", "", "", "Internal storage / Music/Synth/", "", "", 0, 0, 0, 0);
    Track sdMusic = new Track("content://media/abcd-1234/audio/media/19",
        "Song", "", "", "", "", "abcd-1234 / Music/Synth/", "", "", 0, 0, 0, 0);
    Track pickedMusic = new Track("content://com.android.providers.downloads.documents/document/x",
        "Song", "", "", "", "", "Imported files", "", "", 0, 0, 0, 0);
    check(FolderLocation.matches(internalMusic, "Internal") && !FolderLocation.matches(internalMusic, "External"),
        "Android external_primary is the internal shared storage");
    check(FolderLocation.matches(sdMusic, "External") && !FolderLocation.matches(sdMusic, "Internal"),
        "SD or USB volume is external");
    check(FolderLocation.matches(pickedMusic, "Both") && !FolderLocation.matches(pickedMusic, "External")
        && !FolderLocation.matches(pickedMusic, "Internal"), "imports remain in Both");
    check(FolderLocation.display(internalMusic.folder).equals("Music/Synth")
        && FolderLocation.display(sdMusic.folder).equals("Music/Synth")
        && !internalMusic.folder.equals(sdMusic.folder), "same names retain distinct folder keys");
    check(FolderLocation.display("Internal storage / /storage/emulated/0/Music/Test").equals("Music/Test")
        && FolderLocation.display("abcd-1234 / /storage/abcd-1234/Music/Test").equals("Music/Test")
        && FolderLocation.display("Internal storage / ").equals("Storage root"), "legacy and root paths");
    MusicSources.Root phoneMusic = MusicSources.parse("primary:Music/FLAC/");
    MusicSources.Root cardMusic = MusicSources.parse("ABCD-1234:Tunes");
    List<MusicSources.Root> musicRoots = MusicSources.read(MusicSources.save(Arrays.asList(phoneMusic, cardMusic)));
    check(musicRoots.size() == 2 && "external_primary:Music/FLAC".equals(musicRoots.get(0).key()),
        "folder selections persist with normalized volume IDs");
    check(MusicSources.includesVolume(musicRoots, "ABCD-1234")
        && !MusicSources.includesVolume(musicRoots, "unselected-device"), "scan only selected volumes");
    check(MusicSources.includes(musicRoots, "external_primary", "Music/FLAC")
        && MusicSources.includes(musicRoots, "external_primary", "Music/FLAC/Album")
        && !MusicSources.includes(musicRoots, "external_primary", "Music/FLAC2")
        && !MusicSources.includes(musicRoots, "abcd-1234", "Music/FLAC"),
        "include exact folders and descendants, not same-prefix sibling folders or other volumes");
    check(MusicSources.includes(musicRoots, "abcd-1234", "Tunes/Album")
        && !MusicSources.includes(Collections.emptyList(), "abcd-1234", "Tunes/Album"),
        "removable selection works and empty restricted scope stays empty");
    check(MusicSources.parse("primary:Music/../Pictures") == null
        && MusicSources.parse("primary:/Music") == null && MusicSources.parse("missing") == null,
        "reject malformed folder identities");
    MusicSources.Root oddFolder = MusicSources.parse("primary:Music/Jazz | ライブ");
    check(MusicSources.read(MusicSources.save(Collections.singletonList(oddFolder))).get(0).key().equals(oddFolder.key()),
        "folder names with punctuation and Unicode round-trip");
    check(FooyinLogic.coverFit(580, 387, 310, 72, 242) == 193, "cover shrinks to fit");
    check(FooyinLogic.coverFit(900, 387, 310, 72, 242) == 242, "cover stays bounded");
    check(FooyinLogic.coverFit(410, 387, 310, 72, 242) == 72, "allow access via scrolling in short windows");
    check(FooyinLogic.coverFit(800, 387, 150, 72, 242) == 150, "cover respects available width");
    String sha = new String(new char[64]).replace('\0', 'a');
    UpdateSpec release = new UpdateSpec(6, "0.1.5-alpha", "fooyin-mobile-v0.1.5-alpha.apk", sha, 1000);
    check(UpdateSpec.newer(release.versionCode, 5) && !UpdateSpec.newer(5, 5)
        && !UpdateSpec.newer(4, 5), "update upgrade only");
    check(UpdateSpec.latestManifest().toString().equals(
        "https://github.com/EbonyWolf200/fooyang/releases/latest/download/fooyin-mobile-update.json"),
        "pin official Fooyang feed");
    check(UpdateSpec.repository(" https://github.com/owner/repo/ ").equals("owner/repo"), "normalize feed");
    java.net.URI redirect = java.net.URI.create("https://github.com/Owner/Repo/releases/download/v0.1.5-alpha/" + UpdateSpec.MANIFEST);
    check("v0.1.5-alpha".equals(UpdateSpec.releaseTag("owner/repo", redirect)), "pin manifest release");
    check(UpdateSpec.releaseTag("owner/repo", java.net.URI.create(
        "https://github.com/owner/repo/releases/download/" + UpdateSpec.MANIFEST)) == null, "reject empty release tag");
    check(UpdateSpec.pinnedAsset("owner/repo", "v0.1.5-alpha", release.apk).getPath()
        .endsWith("/releases/download/v0.1.5-alpha/" + release.apk), "bind APK to the manifest release");
    check(UpdateSpec.allowedTransfer(java.net.URI.create("https://release-assets.githubusercontent.com/path")),
        "permit GitHub CDN");
    check(!UpdateSpec.allowedTransfer(java.net.URI.create("https://github.com.invalid/path"))
        && !UpdateSpec.allowedTransfer(java.net.URI.create("http://github.com/path"))
        && !UpdateSpec.allowedTransfer(java.net.URI.create("https://user@github.com/path")), "reject unsafe transfer redirects");
    try { UpdateSpec.repository("owner/../repo"); throw new AssertionError("unsafe repository"); }
    catch (IllegalArgumentException expected) {}
    try {
      new UpdateSpec(6, "0.1.5-alpha", "../bad.apk", sha, 1000);
      throw new AssertionError("unsafe package path");
    } catch (IllegalArgumentException expected) {}
    try {
      new UpdateSpec(6, release.versionName, release.apk, sha, UpdateSpec.MAX_BYTES + 1);
      throw new AssertionError("oversize APK");
    } catch (IllegalArgumentException expected) {}
    for (int rate : new int[]{44100, 48000, 96000}) {
      LoudnessMeter tone = new LoudnessMeter(rate, 1);
      LoudnessMeter quieter = new LoudnessMeter(rate, 1);
      LoudnessMeter stereo = new LoudnessMeter(rate, 2);
      LoudnessMeter empty = new LoudnessMeter(rate, 1);
      for (int i = 0; i < rate; i++) {
        double value = Math.sin(2 * Math.PI * 1000 * i / rate);
        tone.frame(value, 0);
        quieter.frame(value / 2, 0);
        stereo.frame(value, value);
        empty.frame(0, 0);
      }
      check(Math.abs(tone.lufs() + 3.01) < .08, "BS.1770 reference tone at " + rate + ": " + tone.lufs());
      near(tone.lufs() - quieter.lufs(), 20 * Math.log10(2), "gain tracks level differences");
      near(stereo.lufs() - tone.lufs(), 10 * Math.log10(2), "stereo energy weighting");
      check(Double.isNaN(empty.lufs()), "silence yields no gain");
      check(tone.peak > .99 && quieter.peak > .49 && quieter.peak <= .5, "sample peak");
    }
    ByteArrayOutputStream v = new ByteArrayOutputStream();
    le(v, 0);
    le(v, 2);
    for (String field :
        Arrays.asList("REPLAYGAIN_TRACK_GAIN=-7.5 dB", "REPLAYGAIN_TRACK_PEAK=0.88")) {
      byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
      le(v, bytes.length);
      v.write(bytes);
    }
    byte[] block = v.toByteArray();
    ByteArrayOutputStream flac = new ByteArrayOutputStream();
    flac.write(
        new byte[] {
          'f',
          'L',
          'a',
          'C',
          (byte) 0x84,
          (byte) (block.length >> 16),
          (byte) (block.length >> 8),
          (byte) block.length
        });
    flac.write(block);
    FooyinLogic.Gain fromFlac = new FooyinLogic.Gain();
    TagReader.read(new ByteArrayInputStream(flac.toByteArray()), fromFlac);
    near(fromFlac.trackGain, -7.5, "FLAC gain");
    near(fromFlac.trackPeak, .88, "FLAC peak");
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    byte[] val = "REPLAYGAIN_ALBUM_GAIN\0-8.0 dB".getBytes(StandardCharsets.UTF_8);
    int length = val.length + 1;
    body.write(new byte[] {'T', 'X', 'X', 'X', 0, 0, 0, (byte) length, 0, 0, 3});
    body.write(val);
    byte[] frame = body.toByteArray();
    ByteArrayOutputStream id3 = new ByteArrayOutputStream();
    id3.write(new byte[] {'I', 'D', '3', 3, 0, 0, 0, 0, 0, (byte) frame.length});
    id3.write(frame);
    FooyinLogic.Gain fromId3 = new FooyinLogic.Gain();
    TagReader.read(new ByteArrayInputStream(id3.toByteArray()), fromId3);
    near(fromId3.albumGain, -8, "ID3 gain");
    List<Lyrics.Line> lyrics =
        Lyrics.parse("[offset:100]\n[00:01.25][00:02.00]First\n[00:03.005]Next");
    check(
        lyrics.size() == 3
            && lyrics.get(0).millis == 1350
            && Lyrics.current(lyrics, 2100) == 1
            && Lyrics.current(lyrics, 3105) == 2,
        "LRC timing and offset");
    check(HoldSeek.isTap(399) && !HoldSeek.isTap(400), "hold threshold preserves brief taps");
    check(HoldSeek.position(8000, 24000, 50, 1, 2, true) == 8100, "fluid forward scrub");
    check(HoldSeek.position(8000, 24000, 50, -1, 1, false) == 7950, "fluid reverse scrub");
    check(HoldSeek.position(8000, 24000, 99999, -1, 1, false) == 0, "reverse stops at zero");
    check(HoldSeek.position(8000, 24000, 99999, 1, 2, true) == 23880, "forward retains end margin");
    check(HoldSeek.position(23950, 24000, 99999, 1, 2, true) == 23950, "never rewind near tail");
    check(HoldSeek.position(Integer.MAX_VALUE - 1000, Integer.MAX_VALUE, Long.MAX_VALUE, 1, 2, false)
        == Integer.MAX_VALUE, "duration clamp avoids overflow");
    check(HoldSeek.stepSeconds(2) == 2 && HoldSeek.stepSeconds(30) == 30
        && HoldSeek.stepSeconds(200) == 5, "validated step settings");
    check(HoldSeek.stepPosition(7000, 60000, 1, 2, true) == 9000, "two-second forward step");
    check(HoldSeek.stepPosition(7000, 60000, -1, 10, true) == 0, "step clamps to start");
    check(HoldSeek.stepPosition(59000, 60000, 1, 30, true) == 59250, "stepped playback keeps the tail");
    near(HoldSeek.durationScale(0), .75, "gentle speed");
    near(HoldSeek.durationScale(1), 1, "default smooth speed");
    near(HoldSeek.durationScale(2), 1.5, "fast smooth speed");
    short[] stereoPcm = {1, 10, 2, 20, 3, 30};
    ReversePcm.reverseFrames(stereoPcm, 2);
    check(Arrays.equals(stereoPcm, new short[]{3, 30, 2, 20, 1, 10}), "reverse preserves channel order");
    short[] monoPcm = {1, 2, 3, 4};
    ReversePcm.reverseFrames(monoPcm, 1);
    check(Arrays.equals(monoPcm, new short[]{4, 3, 2, 1}), "reverse mono frames");
    check(ReversePcm.windowFrame(1, 44_100) == 1 && ReversePcm.windowFrame(1_000_000, 44_100) == 44_100,
        "time crop uses a half-open sample interval");
    check(ReversePcm.clampOffset(9, 10, 6) == 0 && ReversePcm.clampOffset(17, 10, 6) == 6
        && ReversePcm.clampOffset(13, 10, 6) == 3, "window clips decoder buffer");
    check(ReversePcm.positionMs(4000, 48_000, 48_000) == 3000, "position follows output frames");
    check(ReversePcm.floatToShort(1) == 32767 && ReversePcm.floatToShort(-1) == -32768,
        "float to PCM saturates");
    ArtworkRequest covers = new ArtworkRequest();
    long firstCover = covers.begin("track-a");
    check(covers.accepts("track-a", firstCover) && !covers.needsLoad("track-a"), "current artwork request");
    long switchedCover = covers.begin("track-b");
    check(!covers.accepts("track-a", firstCover) && covers.accepts("track-b", switchedCover),
        "late old track's artwork is ignored");
    long refreshedCover = covers.begin("track-b");
    check(!covers.accepts("track-b", switchedCover) && covers.accepts("track-b", refreshedCover),
        "custom cover replaces pending automatic artwork");
    covers.begin(null);
    check(!covers.accepts("track-b", refreshedCover), "clearing playback drops pending artwork");
    check(ArtworkRequest.scaleEdge(1200, 1200, 320) == 320
        && ArtworkRequest.scaleEdge(600, 1200, 320) == 160
        && ArtworkRequest.scaleEdge(24, 24, 320) == 24, "artwork size bound and aspect ratio");
    check(FullEqBands.CENTER_HZ.length == 10 && FullEqBands.cutoffHz(9) == 20_000,
        "full-audible-range EQ bands");
    for (int i = 1; i < 10; i++)
      check(FullEqBands.cutoffHz(i) > FullEqBands.cutoffHz(i - 1), "ordered EQ cutoff");
    check(FullEqBands.interpolate(new int[]{100, 400}, new int[]{-600, 600}, 200) == 0,
        "EQ curve migration uses octaves");
    check(FullEqBands.interpolate(new int[]{100, 400}, new int[]{-1500, 1800}, 40) == -1200
        && FullEqBands.interpolate(new int[]{100, 400}, new int[]{-1500, 1800}, 800) == 1200,
        "EQ migration keeps bounded endpoints");
    System.out.println(
        "PASS: format, nested format, replace, ReplayGain source/clip/order/boost/true peak, shuffle and random order, library category order, storage filtering and selected sources, update validation, loudness and sample peak, FLAC"
            + " and ID3 tag parsing, LRC synchronization, continuous seek, reversed PCM, artwork request ordering");
  }
}
