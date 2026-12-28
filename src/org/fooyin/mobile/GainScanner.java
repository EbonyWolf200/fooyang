package org.fooyin.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.*;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CancellationException;

final class GainScanner {
  static final int SCANNED = 1, EXISTING = 0, UNAVAILABLE = -1;
  private final Context context;
  private final SharedPreferences measurements;
  private final SharedPreferences trueMeasurements;
  private final SharedPreferences prefs;

  GainScanner(Context c) {
    context = c.getApplicationContext();
    measurements = context.getSharedPreferences("rg_measurements_v1", Context.MODE_PRIVATE);
    trueMeasurements = context.getSharedPreferences("rg_true_measurements_v1", Context.MODE_PRIVATE);
    prefs = new LibraryStore(context).prefs;
  }

  void watch(SharedPreferences.OnSharedPreferenceChangeListener listener) {
    measurements.registerOnSharedPreferenceChangeListener(listener);
    trueMeasurements.registerOnSharedPreferenceChangeListener(listener);
  }

  void unwatch(SharedPreferences.OnSharedPreferenceChangeListener listener) {
    measurements.unregisterOnSharedPreferenceChangeListener(listener);
    trueMeasurements.unregisterOnSharedPreferenceChangeListener(listener);
  }

  String key(Track t) {
    return t.uri + "\u001f" + t.duration;
  }

  boolean truePeaks() { return prefs.getBoolean("rg_true_peak", false); }

  private SharedPreferences cache(boolean truePeak) {
    return truePeak ? trueMeasurements : measurements;
  }

  boolean measured(Track t, boolean truePeak) {
    return t != null && cache(truePeak).contains(key(t));
  }

  boolean needsScan(Track t, FooyinLogic.Gain embedded, boolean truePeak) {
    return !measured(t, truePeak) && (truePeak || embedded.trackGain == null);
  }

  FooyinLogic.Gain effective(Track t, FooyinLogic.Gain embedded) {
    if (t == null) return embedded;
    boolean truePeak = truePeaks();
    String key = key(t);
    String saved = cache(truePeak).getString(key, "");
    boolean canOverridePeak = truePeak && !saved.isEmpty();
    if (saved.isEmpty() && truePeak) saved = measurements.getString(key, "");
    if (saved.isEmpty() || (embedded.trackGain != null && !canOverridePeak)) return embedded;
    try {
      int comma = saved.indexOf(',');
      FooyinLogic.Gain merged = new FooyinLogic.Gain();
      merged.trackGain = embedded.trackGain != null ? embedded.trackGain
          : Double.valueOf(saved.substring(0, comma));
      merged.trackPeak = Double.parseDouble(saved.substring(comma + 1));
      // Existing album data is retained. A larger per-track true peak is
      // still respected when the player is using album normalization.
      merged.albumGain = embedded.albumGain;
      merged.albumPeak = embedded.albumPeak;
      merged.trackPeakScannedTrue = canOverridePeak;
      return merged;
    } catch (RuntimeException e) {
      return embedded;
    }
  }

  int scan(Track t, FooyinLogic.Gain embedded, boolean truePeak) {
    if (!needsScan(t, embedded, truePeak)) return EXISTING;
    return measure(t, truePeak);
  }

  int scanLibraryTrack(Track t, boolean truePeak) {
    if (measured(t, truePeak)) return EXISTING;
    // True-peak scanning does not need to parse tags: playback resolves
    // embedded gain separately. Sample mode still skips already-tagged tracks.
    if (!truePeak && TagReader.read(context, t).trackGain != null) return EXISTING;
    return measure(t, truePeak);
  }

  private int measure(Track t, boolean truePeak) {
    try {
      Reading reading = read(t, truePeak, null);
      if (reading == null) return UNAVAILABLE;
      cache(truePeak).edit().putString(key(t), reading.gain + "," + reading.peak).apply();
      return SCANNED;
    } catch (CancellationException e) {
      throw e;
    } catch (Exception e) {
      return UNAVAILABLE;
    }
  }

  static final class Reading {
    final double gain, peak;
    Reading(double gain, double peak) {
      this.gain = gain;
      this.peak = peak;
    }
  }

  static final class Profile {
    long pcmNanos;
  }

  // Shared with the read-only speed test. Only measure() above writes results.
  Reading read(Track t, boolean truePeak, Profile profile) throws IOException {
    LoudnessMeter meter = decode(t, truePeak, profile);
    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    if (meter == null) return null;
    long start = profile == null ? 0 : System.nanoTime();
    double lufs = meter.lufs();
    if (!Double.isFinite(lufs)) return null;
    double peak = meter.measuredPeak();
    if (profile != null) profile.pcmNanos += System.nanoTime() - start;
    return new Reading(-18 - lufs, peak);
  }

  private static void readPcm(Pcm pcm, ByteBuffer buffer, Profile profile) {
    if (profile == null) {
      pcm.read(buffer);
      return;
    }
    long start = System.nanoTime();
    pcm.read(buffer);
    profile.pcmNanos += System.nanoTime() - start;
  }

  static final class Pcm {
    final int rate, channels, encoding, bytesPerSample;
    final LoudnessMeter meter;

    Pcm(MediaFormat fmt, boolean truePeak) {
      this(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE),
          fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
          fmt.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
          truePeak);
    }

    Pcm(int rate, int channels, int encoding, boolean truePeak) {
      this.rate = rate;
      this.channels = channels;
      this.encoding = encoding;
      switch (encoding) {
        case AudioFormat.ENCODING_PCM_8BIT: bytesPerSample = 1; break;
        case AudioFormat.ENCODING_PCM_16BIT: bytesPerSample = 2; break;
        case AudioFormat.ENCODING_PCM_24BIT_PACKED: bytesPerSample = 3; break;
        case AudioFormat.ENCODING_PCM_32BIT:
        case AudioFormat.ENCODING_PCM_FLOAT: bytesPerSample = 4; break;
        default: throw new IllegalArgumentException("Unsupported PCM encoding");
      }
      meter = new LoudnessMeter(rate, channels, truePeak);
    }

    void read(ByteBuffer buffer) {
      buffer.order(ByteOrder.LITTLE_ENDIAN);
      if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
        // The common decoder output: select the channel count once per buffer.
        int frames = buffer.remaining() / (channels * 2);
        if (channels == 2) {
          for (int i = 0; i < frames; i++)
            meter.frame(buffer.getShort() * 0x1.0p-15, buffer.getShort() * 0x1.0p-15);
        } else {
          for (int i = 0; i < frames; i++)
            meter.frame(buffer.getShort() * 0x1.0p-15, 0);
        }
        return;
      }
      while (buffer.remaining() >= channels * bytesPerSample) {
        double left = sample(buffer);
        meter.frame(left, channels == 2 ? sample(buffer) : 0);
      }
    }

    double sample(ByteBuffer b) {
      switch (encoding) {
        case AudioFormat.ENCODING_PCM_8BIT: return ((b.get() & 255) - 128) / 128.0;
        case AudioFormat.ENCODING_PCM_16BIT: return b.getShort() / 32768.0;
        case AudioFormat.ENCODING_PCM_24BIT_PACKED:
          return ((b.get() & 255) | ((b.get() & 255) << 8) | (b.get() << 16)) / 8388608.0;
        case AudioFormat.ENCODING_PCM_32BIT: return b.getInt() / 2147483648.0;
        default: return b.getFloat();
      }
    }
  }

  private LoudnessMeter decode(Track t, boolean truePeak, Profile profile) throws IOException {
    MediaExtractor in = new MediaExtractor();
    MediaCodec codec = null;
    try {
      in.setDataSource(context, t.contentUri(), null);
      MediaFormat format = null;
      String mime = null;
      for (int i = 0; i < in.getTrackCount(); i++) {
        MediaFormat candidate = in.getTrackFormat(i);
        String type = candidate.getString(MediaFormat.KEY_MIME);
        if (type != null && type.startsWith("audio/")) {
          in.selectTrack(i); format = candidate; mime = type; break;
        }
      }
      if (format == null || format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) > 2) return null;
      if ("audio/raw".equals(mime)) {
        Pcm pcm = new Pcm(format, truePeak);
        ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
        while (!Thread.currentThread().isInterrupted()) {
          long size = in.getSampleSize();
          if (size < 0) return pcm.meter;
          if (size > 8 * 1024 * 1024) return null;
          if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect((int) size);
          buffer.clear();
          int count = in.readSampleData(buffer, 0);
          if (count < 0) return pcm.meter;
          buffer.position(0).limit(count);
          readPcm(pcm, buffer, profile);
          in.advance();
        }
        throw new CancellationException();
      }
      codec = MediaCodec.createDecoderByType(mime);
      codec.configure(format, null, null, 0);
      codec.start();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      Pcm pcm = null;
      boolean sentEnd = false;
      long lastProgress = SystemClock.elapsedRealtime();
      while (!Thread.currentThread().isInterrupted()) {
        if (SystemClock.elapsedRealtime() - lastProgress > 10000) return null;
        boolean fedInput = false;
        if (!sentEnd) {
          int slot = codec.dequeueInputBuffer(0);
          if (slot >= 0) {
            ByteBuffer input = codec.getInputBuffer(slot);
            if (input == null) return null;
            input.clear();
            if (in.getSampleSize() > input.capacity()) return null;
            int size = in.readSampleData(input, 0);
            sentEnd = size < 0;
            codec.queueInputBuffer(slot, 0, Math.max(0, size),
                sentEnd ? 0 : Math.max(0, in.getSampleTime()),
                sentEnd ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            if (!sentEnd) in.advance();
            fedInput = true;
            lastProgress = SystemClock.elapsedRealtime();
          }
        }
        // Don't wait after each packet while the decoder can still take input.
        // Block briefly only when feeding it made no progress (also drains EOS).
        int slot = codec.dequeueOutputBuffer(info, fedInput ? 0 : 5000);
        if (slot >= 0) {
          if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            if (pcm == null) pcm = new Pcm(codec.getOutputFormat(slot), truePeak);
            ByteBuffer output = codec.getOutputBuffer(slot);
            if (output == null) return null;
            output.position(info.offset).limit(info.offset + info.size);
            readPcm(pcm, output, profile);
          }
          codec.releaseOutputBuffer(slot, false);
          if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0)
            return pcm == null ? null : pcm.meter;
          lastProgress = SystemClock.elapsedRealtime();
        } else if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && pcm != null) {
          return null; // Don't combine PCM measured under different formats.
        }
      }
      throw new CancellationException();
    } finally {
      try { if (codec != null) codec.release(); }
      finally { in.release(); }
    }
  }
}
