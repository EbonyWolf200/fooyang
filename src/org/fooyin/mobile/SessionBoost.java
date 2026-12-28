package org.fooyin.mobile;

import android.content.SharedPreferences;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import java.util.Arrays;

/** Owns the session's single DynamicsProcessing insert for ReplayGain and, optionally, graphic EQ. */
final class SessionBoost {
  static final String FORCE_DEVICE_EQ = "eq_force_device";
  private static final String FULL_MIGRATED = "eq_full_migrated";
  private DynamicsProcessing effect;
  private boolean full, fullUnavailable, boostUnavailable;
  private int session = -1;
  private float db;
  private boolean lastEqEnabled;
  private final int[] lastLevels = new int[FullEqBands.CENTER_HZ.length];

  boolean fullEqActive() { return effect != null && full; }
  boolean fullEqUnavailable() { return fullUnavailable; }

  boolean apply(int session, double scale, SharedPreferences prefs, Equalizer legacy) {
    if (this.session != session) {
      release();
      this.session = session;
    }
    if (session <= 0) return scale <= 1;
    float targetDb = scale <= 1 ? 0 : (float) (20 * Math.log10(scale));
    if (!prefs.getBoolean(FORCE_DEVICE_EQ, false)) migrate(prefs, legacy);
    if (prefs.getBoolean("eq_enabled", false)
        && !prefs.getBoolean(FORCE_DEVICE_EQ, false) && !fullUnavailable) {
      if (effect != null && !fullEqActive()) releaseEffect();
      try {
        applyFull(session, targetDb, prefs);
        return true;
      } catch (RuntimeException unsupported) {
        releaseEffect();
        fullUnavailable = true;
      }
    } else if (fullEqActive()) releaseEffect();
    return applyGainOnly(session, targetDb);
  }

  private void applyFull(int session, float targetDb, SharedPreferences prefs) {
    boolean on = prefs.getBoolean("eq_enabled", false);
    int[] levels = new int[lastLevels.length];
    for (int i = 0; i < levels.length; i++)
      levels[i] = FullEqBands.clamp(prefs.getInt(fullKey(i), 0));
    if (effect == null) {
      int channels = channels(session);
      DynamicsProcessing.Config config = new DynamicsProcessing.Config.Builder(
          DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, channels,
          true, levels.length, false, 0, false, 0, false)
          .setInputGainAllChannelsTo(targetDb).build();
      config.setPreEqAllChannelsTo(eq(on, levels));
      effect = new DynamicsProcessing(0, session, config);
      verifyConfig(true);
      full = true;
    } else {
      verifyControl();
      if (targetDb != db) effect.setInputGainAllChannelsTo(targetDb);
      if (on != lastEqEnabled || !Arrays.equals(levels, lastLevels))
        effect.setPreEqAllChannelsTo(eq(on, levels));
    }
    setEnabled(on || targetDb > 0);
    db = targetDb;
    lastEqEnabled = on;
    System.arraycopy(levels, 0, lastLevels, 0, levels.length);
  }

  private boolean applyGainOnly(int session, float targetDb) {
    if (targetDb <= 0) {
      releaseEffect();
      return true;
    }
    if (boostUnavailable) return false;
    try {
      if (effect == null) {
        DynamicsProcessing.Config config = new DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, channels(session),
            false, 0, false, 0, false, 0, false)
            .setInputGainAllChannelsTo(targetDb).build();
        effect = new DynamicsProcessing(0, session, config);
        verifyConfig(false);
      } else {
        verifyControl();
        if (targetDb != db) effect.setInputGainAllChannelsTo(targetDb);
      }
      setEnabled(true);
      db = targetDb;
      return true;
    } catch (RuntimeException unsupported) {
      releaseEffect();
      boostUnavailable = true;
      return false;
    }
  }

  private static int channels(int session) {
    DynamicsProcessing probe = new DynamicsProcessing(0, session, null);
    try { return probe.getChannelCount(); }
    finally { probe.release(); }
  }

  private static DynamicsProcessing.Eq eq(boolean on, int[] levels) {
    DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, on, levels.length);
    for (int i = 0; i < levels.length; i++)
      eq.setBand(i, new DynamicsProcessing.EqBand(true, FullEqBands.cutoffHz(i), levels[i] / 100f));
    return eq;
  }

  private void verifyControl() {
    if (!effect.hasControl()) throw new IllegalStateException("DSP is owned by another app");
  }

  private void verifyConfig(boolean wantsEq) {
    verifyControl();
    DynamicsProcessing.Config actual = effect.getConfig();
    if (actual.isPreEqInUse() != wantsEq || actual.isMbcInUse() || actual.isPostEqInUse()
        || actual.isLimiterInUse()
        || (wantsEq && actual.getPreEqBandCount() != FullEqBands.CENTER_HZ.length))
      throw new IllegalStateException("Unexpected DSP configuration");
  }

  private void setEnabled(boolean enabled) {
    if (effect.getEnabled() != enabled && effect.setEnabled(enabled) != AudioEffect.SUCCESS)
      throw new IllegalStateException("Could not change DSP state");
  }

  static String fullKey(int index) { return "eq_full_" + index; }

  private static void migrate(SharedPreferences prefs, Equalizer legacy) {
    if (legacy == null || prefs.getBoolean(FULL_MIGRATED, false)) return;
    try {
      int n = legacy.getNumberOfBands();
      if (n <= 0) return;
      int[] hz = new int[n], values = new int[n];
      for (short i = 0; i < n; i++) {
        hz[i] = Math.max(1, legacy.getCenterFreq(i) / 1000);
        if (i > 0 && hz[i] <= hz[i - 1]) return;
        values[i] = prefs.getInt("eq_" + i, 0);
      }
      SharedPreferences.Editor edit = prefs.edit();
      for (int i = 0; i < FullEqBands.CENTER_HZ.length; i++)
        if (!prefs.contains(fullKey(i)))
          edit.putInt(fullKey(i), FullEqBands.interpolate(hz, values, FullEqBands.CENTER_HZ[i]));
      edit.putBoolean(FULL_MIGRATED, true).apply();
    } catch (RuntimeException ignored) { /* Legacy equalizer is optional. */ }
  }

  private void releaseEffect() {
    if (effect != null) {
      try { effect.release(); } catch (RuntimeException ignored) {}
      effect = null;
    }
    full = false;
    db = 0;
    lastEqEnabled = false;
  }

  void release() {
    releaseEffect();
    session = -1;
    fullUnavailable = false;
    boostUnavailable = false;
  }
}
