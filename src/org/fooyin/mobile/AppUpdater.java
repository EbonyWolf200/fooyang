package org.fooyin.mobile;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

final class AppUpdater {
  final Context app;
  private static final int LIMIT_MANIFEST = 16384;
  private static final int MAX_REDIRECTS = 5;
  private static final long TRANSFER_MS = 90000;
  private static final int TIMEOUT = 12000;

  AppUpdater(Context app) { this.app = app.getApplicationContext(); }

  static final class Offer {
    final UpdateSpec spec;
    final URI asset;
    Offer(UpdateSpec spec, URI asset) { this.spec = spec; this.asset = asset; }
  }

  Offer check(String inputRepo) throws Exception {
    String repo = UpdateSpec.repository(inputRepo);
    URI manifest = URI.create("https://github.com/" + repo + "/releases/latest/download/" + UpdateSpec.MANIFEST);
    String[] tag = {null};
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    fetch(manifest, LIMIT_MANIFEST, bytes, null, (uri) -> {
      String candidate = UpdateSpec.releaseTag(repo, uri);
      if (candidate != null) tag[0] = candidate;
    });
    JSONObject json = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
    if (!app.getPackageName().equals(json.getString("packageName")))
      throw new IOException("This feed is for a different Android app.");
    UpdateSpec spec = new UpdateSpec(json.getLong("versionCode"), json.getString("versionName"),
        json.getString("apk"), json.getString("sha256"), json.getLong("sizeBytes"));
    if (!UpdateSpec.newer(spec.versionCode, installed().getLongVersionCode())) return null;
    if (tag[0] == null) throw new IOException("Could not identify a fixed GitHub release for this update.");
    return new Offer(spec, UpdateSpec.pinnedAsset(repo, tag[0], spec.apk));
  }

  private PackageInfo installed() throws PackageManager.NameNotFoundException {
    return app.getPackageManager().getPackageInfo(app.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
  }

  private static Set<Signature> signers(PackageInfo p) throws IOException {
    if (p.signingInfo == null) throw new IOException("Missing APK signing certificate.");
    Signature[] current = p.signingInfo.getApkContentsSigners();
    if (current == null || current.length == 0) throw new IOException("Missing APK signing certificate.");
    return new HashSet<>(Arrays.asList(current));
  }

  private void verify(File f, UpdateSpec spec) throws Exception {
    PackageInfo actual = app.getPackageManager().getPackageArchiveInfo(
        f.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
    PackageInfo installed = installed();
    if (actual == null || !app.getPackageName().equals(actual.packageName)
        || actual.getLongVersionCode() != spec.versionCode || !spec.versionName.equals(actual.versionName)
        || !UpdateSpec.newer(actual.getLongVersionCode(), installed.getLongVersionCode()))
      throw new IOException("The downloaded APK does not match this update.");
    if (!signers(installed).equals(signers(actual)))
      throw new IOException("The update wasn't signed with this app's key.");
  }

  File download(Offer offer) throws Exception {
    File dir = directory(app);
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Could not prepare update storage.");
    File out = new File(dir, offer.spec.sha256 + ".apk");
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    File temp = File.createTempFile("download-", ".apk", dir);
    try {
      long count;
      try (OutputStream file = new BufferedOutputStream(new FileOutputStream(temp))) {
        count = fetch(offer.asset, offer.spec.sizeBytes, file, digest, null);
      }
      if (count != offer.spec.sizeBytes || !offer.spec.sha256.equals(hex(digest.digest())))
        throw new IOException("The download did not match the release checksum.");
      verify(temp, offer.spec);
      if (!temp.renameTo(out)) throw new IOException("Could not save the verified update.");
      // Installation always reads the verified file, never the temporary download.
      return out;
    } finally {
      temp.delete();
    }
  }

  static File directory(Context context) { return new File(context.getCacheDir(), "verified-updates"); }

  private static String hex(byte[] bytes) {
    char[] chars = new char[2 * bytes.length];
    String digits = "0123456789abcdef";
    for (int i = 0; i < bytes.length; i++) {
      chars[2 * i] = digits.charAt((bytes[i] & 255) >>> 4);
      chars[2 * i + 1] = digits.charAt(bytes[i] & 15);
    }
    return new String(chars);
  }

  private interface Redirect { void on(URI uri); }

  private static long fetch(URI uri, long limit, OutputStream out, MessageDigest digest, Redirect observer)
      throws IOException {
    for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
      if (!UpdateSpec.allowedTransfer(uri)) throw new IOException("Download redirected outside GitHub.");
      HttpsURLConnection c = (HttpsURLConnection) uri.toURL().openConnection();
      try {
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        c.setRequestProperty("User-Agent", "fooyin-mobile-release-client");
        c.setRequestProperty("Accept-Encoding", "identity");
        int code = c.getResponseCode();
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
          String location = c.getHeaderField("Location");
          if (location == null) throw new IOException("GitHub returned an invalid redirect.");
          try { uri = uri.resolve(location); }
          catch (IllegalArgumentException e) { throw new IOException("GitHub returned an invalid redirect."); }
          if (observer != null) observer.on(uri);
          continue;
        }
        if (code == 404) throw new IOException("No release feed was found in this repository.");
        if (code != 200) throw new IOException("GitHub returned HTTP " + code + ".");
        if (c.getContentLengthLong() > limit) throw new IOException("Update download is larger than expected.");
        long count = 0, start = android.os.SystemClock.elapsedRealtime();
        byte[] buffer = new byte[16384];
        try (InputStream in = c.getInputStream()) {
          int n;
          while ((n = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted() || android.os.SystemClock.elapsedRealtime() - start > TRANSFER_MS)
              throw new IOException("Update transfer was interrupted or timed out.");
            count += n;
            if (count > limit) throw new IOException("Update download is larger than expected.");
            if (digest != null) digest.update(buffer, 0, n);
            out.write(buffer, 0, n);
          }
        }
        return count;
      } finally {
        c.disconnect();
      }
    }
    throw new IOException("Too many redirects while downloading the release.");
  }
}
