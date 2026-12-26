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

  GainScanner(Context c) {
    context = c.getApplicationContext();
    measurements = context.getSharedPreferences("rg_measurements_v1", Context.MODE_PRIVATE);
  }

  void watch(SharedPreferences.OnSharedPreferenceChangeListener listener) {
    measurements.registerOnSharedPreferenceChangeListener(listener);
  }

  void unwatch(SharedPreferences.OnSharedPreferenceChangeListener listener) {
    measurements.unregisterOnSharedPreferenceChangeListener(listener);
  }

  String key(Track t) {
    return t.uri + "\u001f" + t.duration;
  }

  boolean measured(Track t) {
    return t != null && measurements.contains(key(t));
  }

  FooyinLogic.Gain effective(Track t, FooyinLogic.Gain embedded) {
    if (t == null || embedded.trackGain != null) return embedded;
    String saved = measurements.getString(key(t), "");
    if (saved.isEmpty()) return embedded;
    try {
      int comma = saved.indexOf(',');
      FooyinLogic.Gain merged = new FooyinLogic.Gain();
      merged.trackGain = Double.parseDouble(saved.substring(0, comma));
      merged.trackPeak = Double.parseDouble(saved.substring(comma + 1));
      merged.albumGain = embedded.albumGain;
      merged.albumPeak = embedded.albumPeak;
      return merged;
    } catch (RuntimeException e) {
      return embedded;
    }
  }

  int scan(Track t, FooyinLogic.Gain embedded) {
    if (embedded.trackGain != null || measured(t)) return EXISTING;
    try {
      LoudnessMeter meter = decode(t);
      if (Thread.currentThread().isInterrupted()) throw new CancellationException();
      if (meter == null || !Double.isFinite(meter.lufs())) return UNAVAILABLE;
      measurements.edit().putString(key(t), (-18 - meter.lufs()) + "," + meter.peak).apply();
      return SCANNED;
    } catch (CancellationException e) {
      throw e;
    } catch (Exception e) {
      return UNAVAILABLE;
    }
  }

  private static final class Pcm {
    final int rate, channels, encoding, bytesPerSample;
    final LoudnessMeter meter;

    Pcm(MediaFormat fmt) {
      rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
      channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      encoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
      switch (encoding) {
        case AudioFormat.ENCODING_PCM_8BIT: bytesPerSample = 1; break;
        case AudioFormat.ENCODING_PCM_16BIT: bytesPerSample = 2; break;
        case AudioFormat.ENCODING_PCM_24BIT_PACKED: bytesPerSample = 3; break;
        case AudioFormat.ENCODING_PCM_32BIT:
        case AudioFormat.ENCODING_PCM_FLOAT: bytesPerSample = 4; break;
        default: throw new IllegalArgumentException("Unsupported PCM encoding");
      }
      meter = new LoudnessMeter(rate, channels);
    }

    void read(ByteBuffer buffer) {
      buffer.order(ByteOrder.LITTLE_ENDIAN);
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

  private LoudnessMeter decode(Track t) throws IOException {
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
        Pcm pcm = new Pcm(format);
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
          pcm.read(buffer);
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
        if (!sentEnd) {
          int slot = codec.dequeueInputBuffer(5000);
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
            lastProgress = SystemClock.elapsedRealtime();
          }
        }
        int slot = codec.dequeueOutputBuffer(info, 5000);
        if (slot >= 0) {
          if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            if (pcm == null) pcm = new Pcm(codec.getOutputFormat(slot));
            ByteBuffer output = codec.getOutputBuffer(slot);
            if (output == null) return null;
            output.position(info.offset).limit(info.offset + info.size);
            pcm.read(output);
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
