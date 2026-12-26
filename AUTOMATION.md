# Updating Fooyang safely

This is a separate Android adaptation of fooyin, not a binary-compatible build
of its desktop app. The automated jobs below never execute or merge desktop
source, never sign APKs, and have read-only repository access.

## What the automation does

- **Android candidate CI** builds and aligns an unsigned APK and runs the
  format, queue, ReplayGain, loudness, tag, lyrics, and layout regression tests
  on each mobile push/PR (or manual run). A candidate is a CI artifact, not an
  installable or public release. The GitHub runner obtains Android SDK Platform
  35 / Build Tools 35.0.0 and checks the ECJ JAR's known SHA-256 before execution.
- **Upstream fooyin review** runs weekly on the default branch and can be
  triggered manually. It fetches the latest stable upstream release and emits
  a report comparing it to the last reviewed desktop commit. The report flags
  direct sources for ReplayGain, playback order, and title formatting, then
  lists nearby engine, playback, and scripting changes for context. It is a
  code-review queue, not a declaration that a desktop diff applies on Android.
- **Release preparation** verifies the candidate package, increasing Android
  versionCode, and same signing certificate as the prior trusted APK. It
  creates only local release assets; it cannot publish anything.

These workflows are inert until the project is placed in a GitHub repository
with Actions enabled. No repo or update feed is provisioned by these files.
The upstream runner uses the public fooyin repository only, not private data.

## Review and port

Read the report artifact, use its Compare link for the exact commits, and
select changes relevant to mobile. Don't copy Qt, audio backend, or desktop
plugin changes blindly. Use desktop behavior as a reference for small,
reviewable patches and include a regression test for each port. A relevant
change should not be published solely because it compiled. Advance
`tools/upstream-baseline.txt` to the full commit ID only after reviewing
the changes and documenting intentional omissions. Until then, the same
outstanding changes remain visible in review reports. Build candidates locally
using the same checks as CI:

```bash
export ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
export BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
export ECJ_JAR=/path/to/ecj-3.39.0.jar
bash tools/build-candidate.sh
python3 tools/check-upstream.py
```

## Promote a tested build

1. Bump the Android manifest versionCode and versionName. Build and run CI.
2. Sign locally with the existing Fooyang signing key. Never commit the
   keystore, password, or an encoded keystore; keep them out of pull requests
   and hosted test jobs.
3. Smoke-test the exact signed candidate APK on Android. Install over the
   previous version without uninstalling; verify saved settings and
   ReplayGain scans survive. Test local audio and artwork, shuffled queue and
   next/previous, ReplayGain, and the update screen. Reject a candidate that
   regresses playback or state preservation.
4. Keep the prior trusted APK. Generate the two release assets only after review:

```bash
python3 tools/prepare-update.py \
  --previous /path/to/previous/trusted.apk \
  --candidate /path/to/device-tested.apk \
  --android-build-tools "$BUILD_TOOLS" \
  --output ./reviewed-release --reviewed
```

5. If the repository owner has approved public release, manually publish the
   APK and `fooyin-mobile-update.json` together in the dedicated mobile
   repository's regular published GitHub Release, not a draft or a GitHub
   prerelease. The app uses the release designated as latest:
   `https://github.com/OWNER/REPO/releases/latest/download/fooyin-mobile-update.json`.
   Publish both assets together, and verify that the URL serves the manifest
   for the signed APK. The APK can have an alpha version name while the release
   serves as the default update channel. A failed candidate stays unpublished.
