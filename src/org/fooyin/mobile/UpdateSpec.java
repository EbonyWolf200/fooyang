package org.fooyin.mobile;

import java.net.URI;
import java.util.Locale;

/** Validates untrusted release metadata before downloading an APK. */
final class UpdateSpec {
  static final long MAX_BYTES = 32L * 1024 * 1024;
  static final String OFFICIAL_REPOSITORY = "EbonyWolf200/fooyang";
  static URI latestManifest() {
    return URI.create("https://github.com/" + OFFICIAL_REPOSITORY + "/releases/latest/download/" + MANIFEST);
  }

  static final String MANIFEST = "fooyin-mobile-update.json";
  final long versionCode, sizeBytes;
  final String versionName, apk, sha256;

  UpdateSpec(long code, String name, String apk, String sha256, long sizeBytes) {
    if (code <= 0 || code > 2100000000L || name == null
        || !name.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]{1,25})?")
        || !("fooyin-mobile-v" + name + ".apk").equals(apk)
        || sha256 == null || !sha256.matches("[a-fA-F0-9]{64}")
        || sizeBytes <= 0 || sizeBytes > MAX_BYTES) {
      throw new IllegalArgumentException("The release manifest is not valid.");
    }
    versionCode = code;
    versionName = name;
    this.apk = apk;
    this.sha256 = sha256.toLowerCase(Locale.ROOT);
    this.sizeBytes = sizeBytes;
  }

  static String repository(String input) {
    String value = input.trim();
    if (value.startsWith("https://github.com/"))
      value = value.substring("https://github.com/".length());
    if (value.endsWith("/")) value = value.substring(0, value.length() - 1);
    if (!value.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}"))
      throw new IllegalArgumentException("Enter a GitHub repository as owner/repo.");
    return value;
  }

  static URI pinnedAsset(String repo, String releaseTag, String asset) {
    if (!releaseTag.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))
      throw new IllegalArgumentException("The release tag is not supported.");
    return URI.create("https://github.com/" + repository(repo) + "/releases/download/" + releaseTag + "/" + asset);
  }

  static boolean allowedTransfer(URI uri) {
    if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
        || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getHost() == null) return false;
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    return host.equals("github.com") || host.equals("release-assets.githubusercontent.com")
        || host.equals("objects.githubusercontent.com");
  }

  static String releaseTag(String repo, URI redirect) {
    String root = "/" + repository(repo) + "/releases/download/";
    String path = redirect.getPath();
    if (!"github.com".equalsIgnoreCase(redirect.getHost()) || path == null
        || !path.regionMatches(true, 0, root, 0, root.length())
        || !path.endsWith("/" + MANIFEST)
        || path.length() <= root.length() + MANIFEST.length() + 1) return null;
    String tag = path.substring(root.length(), path.length() - 1 - MANIFEST.length());
    return tag.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}") ? tag : null;
  }

  static boolean newer(long candidate, long installed) { return candidate > installed; }
}
