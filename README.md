# Fooyang — Android music player (1.0.10)

The unofficial fooyin mobile companion.

An experimental GPL-3.0-or-later Android adaptation of selected fooyin concepts
and logic. This is **not** an official release and is **not** the full desktop
C++/Qt player port. The UI, library integration, playback, Android audio output,
and device equalizer are newly written against the Android platform SDK.

## Install
- Android 10 (API 29) or newer, no root. Pure Java/DEX; no native ABI restriction.
- The APK is signed with a local development certificate. Enable installation
  from your chosen file manager temporarily, install the APK, launch it, and
  grant access to local audio. Disable unknown-app installation again afterward.
- The library includes MediaStore-indexed music on internal and removable
  storage. Use the menu to rescan, grant permission, or import individual files
  through Android's document picker.
- No ads or telemetry. Audio and preferences remain local. Network access is used only for the opt-in GitHub updater.

## Features
- Tracks, albums, artists, album artists, folders, genres and playlists; search
  and multiple sort orders.
- Queue, play-next, shuffle/repeat, progress restore, favorites, ratings and
  local play counts; playlist creation, removal and renaming.
- Native local playback, lock-screen/media notification controls, audio focus,
  headphone disconnect handling and background service.
- Preloading the next MediaPlayer for best-effort gapless playback, embedded
  album artwork, seek controls, sleep timer, independent speed and pitch.
- Track/album/playback-order ReplayGain selection, clipping prevention and
  preamp controls; common FLAC Vorbis comments and ID3v2.3/2.4 TXXX tags.
- Platform-provided equalizer bands where available; Graphite, AMOLED and Light
  themes; small FooScript-style display formatting subset.
- Local TXT lyrics and timestamped LRC lyrics (import from the Lyrics dialog).

## Important limitations
- Playback uses Android MediaPlayer, not the fooyin desktop engine or FFmpeg.
  Codecs depend on the device. FLAC/MP3/AAC/Opus are common; desktop-only codecs,
  CUE sheets, archives, CD features, converter, tagging and verification are
  not implemented. USB exclusive/bit-perfect playback is not implemented.
- Preloading is a best-effort MediaPlayer feature; gapless transitions are not
  guaranteed. Disabled at non-default speed/pitch.
- ReplayGain reads common existing tags and can also measure untagged tracks.
  Playback attenuates via MediaPlayer volume and can boost with a supported
  Android audio effect. Peak protection applies before EQ; it cannot guarantee no clipping
  during later processing. Tags and automatic scans are asynchronous.
- Some metadata columns depend on MediaStore; virtual folder paths and manually
  imported file entries are not the full desktop directory browser.
- FooScript support is a limited display-only subset rather than the original
  parser/runtime. No automatic smart playlists or desktop plugins.
- Device DSP, USB behavior, and codec support vary by device.

## 1.0.10

- Folders, Genres and Playlists now show song covers just like Tracks, including inside Favorites and Recently played.
- Group rows try artwork from up to four tracks. Empty playlists and missing covers keep their icons. No library or ReplayGain rescan is required.

## 1.0.9

- Move the queue to Playback settings and keep ReplayGain scanning in its own dialog.
- Remove the library header overflow; library actions remain in Settings.
- Add AMOLED Violet and a Speed / Pitch shortcut for Now Playing.
- Add a built-in 10-band equalizer (31 Hz–16 kHz, ±12 dB) with Android device EQ fallback.

## 1.0.8

- Long-press any song for Play next, even when Random is active. The queue
  labels explicitly picked tracks. Random or Shuffle resumes after the picks.
- Repeat One still repeats automatically; manually pressing Next honors picks.

## 1.0.7

- The full Now Playing screen stays open when the phone rotates. Landscape puts
  the cover next to the playback controls; rotating back restores the portrait
  layout without restarting playback.

## 1.0.6

- Adds two black dragons with violet eyes under Settings → Appearance → App
  emblem: one without nostrils, and one with subtle charcoal nostrils.
- White remains the default and previous choices stay available.

## 1.0.5

- The white outlined dragon is the default app emblem. The mint outlined
  dragon is available under Settings → Appearance → App emblem.
- Previous emblems stay available. If you explicitly picked one, your
  selection is kept. Playback and the always-on display are unchanged.

## 1.0.4

- Normal library ReplayGain scans measure up to three tracks at a time while
  playback is idle. They fall back to one during playback or when Android
  reports thermal pressure. Failed parallel reads are tried again individually.
- Removed the temporary ReplayGain speed test. Existing gain and peak
  measurements still carry over, with no full-library rescan required.

## 1.0.3

- The read-only ReplayGain speed test can compare 2, 3, and 4 workers on the
  same twelve tracks. The original four-track quick test is still available.
- Reports scan times and whether gain and peak matched across all runs. The
  test stops if Android reports severe thermal pressure. Nothing changes for
  normal scans, saved results, or playback.

## 1.0.2

- Settings → ReplayGain speed test compares one scanner with two on the same
  four tracks, in sample-peak or true-peak mode. It reports times and checks
  that measured gain and peak agree.
- The test is read-only. It does not change saved measurements, file tags,
  or how ordinary scans run. Keep playback paused while testing.

## 1.0.1

- Reduced decoder waits and added a fast path for common 16-bit PCM in both
  ReplayGain scan modes.
- True-peak scans skip interpolation only when it cannot raise the measured
  peak. The filter, oversampling rates, and loudness calculation are unchanged.
- Existing ReplayGain measurements are kept. No library-wide rescan is needed.

## 1.0.0

- First stable Fooyang release. Keeps the feature set and settings from
  0.2.6 Beta, including the selectable dragon emblems and music folders.
- Update through **Settings → App updates → Check**. Install over the
  previous version to keep settings, playlists, and ReplayGain measurements.

## Beta 0.2.6

- **Settings → Appearance → App emblem** adds a textured Black-and-white
  dragon (the new default) and a Mint dragon. The wolf and equalizer
  choices are still available. Existing explicit emblem choices are retained.
- Android themed launcher icons and the small media notification use a simplified
  single-color dragon shape when a dragon emblem is selected.

## Beta 0.2.5

- **Settings → Library → Music folders** selects multiple internal or removable
  folders using Android's folder picker. Selected folders include subfolders.
  The first selection enables **Only use selected folders**; turn it off to
  return to all storage without forgetting your choices.
- This filters music already indexed by Android; it does not read unindexed
  folders recursively or change files. File-picker imports that aren't in
  Android's index are shown in all-storage mode. Existing playback queues,
  playlists, and ReplayGain measurements are not deleted.

## Beta 0.2.4

- **Folders → Storage** switches between Internal, External (SD/removable),
  and Both. Folder titles show relative paths; with Both selected, a subtitle
  distinguishes same-named folders on different storage locations.
  File-picker imports remain visible under Both.

## Beta 0.2.3

- A manually started music-library rescan shows progress for the current storage
  volume in the app and in an Android notification when notifications are enabled.
  Hide the dialog to browse, or Stop to keep the existing library. This reads
  Android's indexed music and imported files; it does not run ReplayGain.
- **Audio permission** reports when access is already granted rather than
  starting a scan. **Library → Category order** rearranges tabs without
  changing the library's contents or track sorting.

## Beta 0.2.2

- Small edge chevrons indicate when more library categories are available.
  Swipe the category row as before, or tap a chevron to scroll it. The arrow
  disappears when there are no more tabs in that direction.

## Beta 0.2.1

- The Queue shows cover thumbnails in Random, Shuffle, and normal playback.
  It uses a custom cover, the track's art, or art from another track on the
  same album when available, and keeps the current-track marker visible.
- The mini-player at the bottom shows the current song's cover; the artwork
  still opens the full Now Playing screen. The library header says Beta.
- A short explanation below the Random toggle describes how tracks are picked.
- **Settings → Appearance → Theme → Material You** uses Android's system color
  palette and follows light/dark mode on Android 12 and newer.

## Beta 0.2.0

- Shuffle is the default. **Settings → Playback → Use Random instead of Shuffle**
  replaces the Shuffle buttons on Now Playing, Queue, and the library.
- While Random is enabled, a short tap of **Previous** or **Next** draws another
  track from the queue, and tracks can recur after a different track has played.
  This is not a pre-shuffled list. The queue is shown as a pool, not a predicted
  sequence. Holding Previous/Next still seeks. **Repeat one** applies to
  automatic playback only; manual skips still draw another track.

## Alpha 0.1.14

- **Allow volume boost** defaults on in ReplayGain. On supported Android output
  sessions, positive gain is a fixed level adjustment, without compression or
  limiting. Use it off for attenuation only. With clipping protection on,
  missing peak data prevents a boost.
- **Scan true peaks (slower)** is optional; sample peaks remain the default.
  Select it and run ReplayGain **Scan… → Music library** for true-peak
  measurements of existing tracks. The two scan caches are separate.
  True-peak mode reserves 1 dB of headroom when clipping protection is enabled.
  Neither mode guarantees against clipping introduced by downstream EQ or
  another processor. Tracks and tags are never rewritten.

## Alpha 0.1.13

- ReplayGain → Scan… → Music library runs independently of the player screen.
  Tap **Hide** or Back to keep browsing; reopen **Scan…** to see progress or
  stop it, or use **Stop** in the scan notification if notifications are enabled.
  It continues when you go Home or lock the phone. Android can still interrupt
  background work (for example, a force stop or foreground-service timeout).
  Run the scan again to pick up unmeasured tracks; completed results are saved
  track by track. Selecting a music folder does not start a loudness scan.

## Alpha 0.1.12

- **Settings → App updates** now uses the official Fooyang GitHub feed,
  `EbonyWolf200/fooyang`. It has **Check** and **Close** buttons and keeps the
  optional **Check on launch** setting. The saved launch preference survives
  the update. Signing and version checks remain unchanged.

## Alpha 0.1.11

- Fooyang supplies the current track's local artwork to Android's Quick
  Settings media card, playback notification, and lock-screen media controls.
  Custom covers are respected; old artwork is cleared on track changes.
  Android decides how each media surface presents the artwork.

## Alpha 0.1.10

- **Settings → Playback → Seek controls** lets you keep continuous **Smooth**
  playback (Gentle, Normal, or Fast) or choose **Stepped** with 2-, 5-, 10-,
  15-, or 30-second jumps. The step size also applies to accessibility
  long-click seeking. Short taps retain the existing skip actions.

## Alpha 0.1.9

- Tapping Previous and Next still skips normally. Holding Next while playback
  is active speeds the song up continuously, then restores your saved speed.
- Holding Previous plays a bounded reverse PCM preview on supported local
  mono/stereo tracks. While paused, or if a decoder cannot provide preview
  audio, held seeking moves the timeline silently. Releasing the button
  resumes from that position if the track was previously playing.
- Reverse preview uses a separate audio stream: the current gain is applied
  but the player's session equalizer is not used for the preview.

## Alpha 0.1.8

- In Now Playing, hold Next to fast-forward or Previous to rewind. Seeking
  starts after a brief hold and repeats in five-second steps; lift to stop.
  A short tap keeps the usual track controls.

## Alpha 0.1.7

- **Settings → Appearance → App emblem** switches the Android launcher icon
  and the no-cover placeholder between the monochrome wolf, original mint wolf,
  and classic equalizer. Launchers may take a moment to refresh.

## Alpha 0.1.6

- The original wolf emblem now uses a monochrome black, white, and gray palette.
- Added “The unofficial fooyin mobile companion.” as the app description.

## Alpha 0.1.5

- Fooyin Mobile is now **Fooyang**, with an original wolf-head emblem.
- The Android package ID, on-device data, signing certificate and release
  feed format stay the same for in-place updates. The legacy filename for
  release feed assets is intentional.
- Fooyang remains an independent adaptation; it is not endorsed by fooyin or
  affiliated with foobar2000.

## Alpha 0.1.4

- **Settings → App updates** can use a user-selected public GitHub mobile
  release repository. Enter `owner/repo`; no feed is preconfigured.
- Checking is manual by default. The optional launch check runs no more than
  once a day. A new update still needs the user's download and install approval.
- Before offering installation, the app checks the manifest size and SHA-256,
  the Android package ID, a strictly newer version, and the same signing
  certificate as the installed APK. It uses Android's package installer.
- The app does not translate, execute, or directly install upstream fooyin
  source. Upstream automation produces an impact report for reviewed Android
  ports. See the release automation guide.

## Alpha 0.1.3

- Tracks, Albums, Artists, and Album artists show locally available cover
  thumbnails. Artist rows use a representative album cover. Track rows try a
  local override, their own cover, then art from other tracks on the album.
- Now Playing uses a smaller layout and sizes the cover around the controls.
  Short windows and large accessibility text can still scroll.
- Settings → App updates shows the installed version and opens ChatGPT's
  Library in a browser. It does not check for or download releases itself.
  The player adds no Internet or installer permission.

## Alpha 0.1.2

- In **Settings → ReplayGain → Scan…**, scan the current track or music library.
  Enable **Auto-scan tracks missing gain** to measure new tracks as you play
  them. Android's decoder must support the file, and the scanner currently
  measures mono/stereo only; it reports unavailable or silent tracks separately.
- The scanner uses BS.1770 K-weighted gated loudness at ReplayGain's -18 LUFS
  target and records sample peak (not oversampled true peak). It stores track
  results privately in the app and does not write metadata or audio files.
  Existing track tags take priority. Album mode can still use existing album
  tags; the scanner does not calculate album-wide loudness.
- Larger Previous/Next controls. Use **Edit shortcuts** in Now Playing to
  assign, reorder, or hide each of the four shortcut slots.
- Loudness reference: https://www.itu.int/rec/R-REC-BS.1770 and
  https://wiki.hydrogenaudio.org/index.php?title=Revised_ReplayGain_specification

## Alpha 0.1.1

- Now Playing artwork tries a user-selected local cover, embedded artwork,
  Android's library thumbnail, and then embedded art from other album tracks.
  Use **Album art…** to choose a local image or restore automatic artwork.
- Queue shows the active playback order with the current track marked. Shuffle
  and queue edits refresh the view; removing a row doesn't reshuffle the rest.
  The current shuffle order is retained across app restarts.

## Build from source

Java 21 runtime, Eclipse ECJ compiler (3.39.0), Android SDK Platform 35,
Android Build Tools 35 (aapt2, d8, zipalign, apksigner), keytool and zip are
used by the dependency-light build script. No Gradle or third-party player SDK
is required.

Set the actual paths before building, for example:

```sh
export ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-35/android.jar"
export BUILD_TOOLS="$ANDROID_SDK_ROOT/build-tools/35.0.0"
export ECJ_JAR=/path/to/ecj-3.39.0.jar
# Optional: use a developer-owned signing keystore for updates.
./build.sh
```

The script creates build/fooyang-v1.0.10.apk. By default, it creates
a local development key if none exists. The signing key is intentionally
excluded from this source archive. Keep a signing key private. Android will
not install a later build with a different signing certificate as an update.

To run JVM-level tests after building:
```sh
./test.sh
```

## Provenance and license

Upstream fooyin 0.16.2, commit 400c61be71eb1d80a7e4347bf954df38b568b679:
https://github.com/fooyin/fooyin/tree/400c61be71eb1d80a7e4347bf954df38b568b679

FooyinLogic.java contains Java adaptations of selected upstream algorithmic
logic from these files:
- src/core/engine/output/postprocessor/replaygainprocessor.cpp
- src/core/playback/playbackorder.cpp
- src/core/scripting/functions/stringfuncs.cpp

Copyright © 2023–2026 Luke Taylor for adapted portions, as indicated in source.
The remaining code is a newly developed Android adaptation; distributed under
GPL-3.0-or-later. The matching complete source, build instructions, and license
are included here. See LICENSE. Upstream developers have not endorsed this app.
