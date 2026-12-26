package org.fooyin.mobile;

import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;

/** Positive constant gain only. Never falls back to a compressor/limiter. */
final class SessionBoost {
  private DynamicsProcessing effect;
  private boolean unavailable;
  private float db;

  boolean apply(int session, double scale) {
    if (scale <= 1) {
      if (effect != null) release();
      return true;
    }
    if (session <= 0 || unavailable) return false;
    float target = (float) (20 * Math.log10(scale));
    try {
      if (effect == null) {
        // Discover the actual channel count, not just stereo. The default
        // configuration is never enabled: replace it with input gain only.
        int channels;
        DynamicsProcessing probe = new DynamicsProcessing(0, session, null);
        try { channels = probe.getChannelCount(); }
        finally { probe.release(); }
        DynamicsProcessing.Config config = new DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, channels,
            false, 0, false, 0, false, 0, false)
            .setInputGainAllChannelsTo(target).build();
        effect = new DynamicsProcessing(0, session, config);
        DynamicsProcessing.Config actual = effect.getConfig();
        if (!effect.hasControl() || actual.isPreEqInUse() || actual.isMbcInUse()
            || actual.isPostEqInUse() || actual.isLimiterInUse()
            || effect.setEnabled(true) != AudioEffect.SUCCESS) throw new IllegalStateException();
        db = target;
      } else {
        if (!effect.hasControl() || !effect.getEnabled()) throw new IllegalStateException();
        if (target != db) {
          effect.setInputGainAllChannelsTo(target);
          db = target;
        }
      }
      return true;
    } catch (RuntimeException unsupported) {
      release();
      unavailable = true;
      return false;
    }
  }

  void release() {
    if (effect != null) {
      try { effect.release(); } catch (RuntimeException ignored) {}
      effect = null;
    }
    db = 0;
  }
}
