package org.fooyin.mobile;

/** Associates asynchronous cover results with the exact playback item and request. */
final class ArtworkRequest {
  private String uri;
  private long generation;

  boolean needsLoad(String nextUri) {
    return !java.util.Objects.equals(uri, nextUri);
  }

  long begin(String nextUri) {
    uri = nextUri;
    return ++generation;
  }

  boolean accepts(String itemUri, long resultGeneration) {
    return uri != null && uri.equals(itemUri) && generation == resultGeneration;
  }

  static int scaleEdge(int edge, int longest, int limit) {
    if (edge <= 0 || longest <= 0 || limit <= 0) throw new IllegalArgumentException();
    return Math.max(1, (int) Math.round((double) edge * Math.min(longest, limit) / longest));
  }
}
