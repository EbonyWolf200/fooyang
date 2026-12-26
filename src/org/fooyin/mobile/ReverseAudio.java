package org.fooyin.mobile;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** Bounded, on-demand reverse audition of an authorized local mono or stereo track. */
final class ReverseAudio {
  private static final long CHUNK_US = 3_000_000L;
  private static final long WINDOW_TIMEOUT_MS = 6_000L;
  private static final long MAX_PREROLL_US = 30_000_000L;
  private static final int MAX_SAMPLE_BYTES = 2 * 1024 * 1024;
  private final Context context;
  private final Track track;
  private final int startMs;
  private final float rateScale;
  private final Thread thread;
  private volatile int positionMs;
  private volatile boolean started, stopped, failed, finished;
  private volatile float volume;
  private volatile AudioTrack output;
  private volatile FutureTask<Chunk> prefetch;
  private volatile int outputRate;

  ReverseAudio(Context context, Track track, int startMs, float volume, float rateScale) {
    this.context = context.getApplicationContext();
    this.track = track;
    this.startMs = this.positionMs = Math.max(0, startMs);
    this.volume = Math.max(0, volume);
    this.rateScale = Math.max(.75f, Math.min(1.5f, rateScale));
    thread = new Thread(this::play, "fooyang-reverse-output");
    thread.setDaemon(true);
  }

  void start() { thread.start(); }
  int positionMs() { return positionMs; }
  boolean failed() { return failed; }
  boolean finished() { return finished; }
  boolean started() { return started; }

  void setVolume(float volume) {
    this.volume = Math.max(0, volume);
    AudioTrack speaker = output;
    if (speaker != null && !stopped) {
      try {
        speaker.setVolume(Math.min(1f, this.volume));
        if (stopped) speaker.setVolume(0f);
      } catch (RuntimeException ignored) {}
    }
  }

  void stop() {
    stopped = true;
    // Mute the short queue right away; release and decoder shutdown never join the UI thread.
    AudioTrack speaker = output;
    if (speaker != null) {
      try {
        speaker.setVolume(0f);
        updatePosition(speaker, outputRate);
      } catch (RuntimeException ignored) {}
    }
    thread.interrupt();
    FutureTask<Chunk> pending = prefetch;
    if (pending != null) pending.cancel(true);
  }

  private void play() {
    AudioTrack speaker = null;
    try {
      if (startMs == 0) return;
      long upperUs = startMs * 1000L;
      long lowerUs = Math.max(0, upperUs - CHUNK_US);
      Chunk chunk = decode(lowerUs, upperUs);
      checkRunning();
      speaker = createOutput(chunk);
      outputRate = chunk.rate;
      if (rateScale != 1f) {
        // Position is still measured in source frames, so the seek point
        // remains correct at other output playback rates.
        try { speaker.setPlaybackRate(Math.round(chunk.rate * rateScale)); }
        catch (RuntimeException ignored) { /* device keeps its default rate */ }
      }
      speaker.setVolume(Math.min(1f, volume));
      output = speaker;
      // A concurrent stop after publication mutes the output before any late play().
      checkRunning();
      speaker.play();
      long writtenFrames = 0;
      final int rate = chunk.rate;
      final int channels = chunk.channels;
      while (true) {
        checkRunning();
        if (chunk.rate != rate || chunk.channels != channels)
          throw new IOException("Track format changed while reversing");
        if (lowerUs > 0) {
          final long nextEnd = lowerUs;
          final long nextStart = Math.max(0, nextEnd - CHUNK_US);
          FutureTask<Chunk> next = new FutureTask<>(() -> decode(nextStart, nextEnd));
          prefetch = next;
          Thread loader = new Thread(next, "fooyang-reverse-prefetch");
          loader.setDaemon(true);
          loader.start();
        }
        writtenFrames += writeChunk(speaker, chunk);
        if (lowerUs == 0) {
          waitForOutput(speaker, rate, writtenFrames, 2200);
          positionMs = 0;
          return;
        }
        FutureTask<Chunk> next = prefetch;
        long waitStarted = SystemClock.elapsedRealtime();
        while (!next.isDone()) {
          checkRunning();
          updatePosition(speaker, rate);
          if (SystemClock.elapsedRealtime() - waitStarted >= WINDOW_TIMEOUT_MS)
            throw new IOException("Timed out decoding next reverse chunk");
          Thread.sleep(10);
        }
        chunk = next.get();
        prefetch = null;
        upperUs = lowerUs;
        lowerUs = Math.max(0, upperUs - CHUNK_US);
      }
    } catch (CancellationException | InterruptedException ignored) {
      // Gesture ended.
    } catch (IOException | ExecutionException | RuntimeException e) {
      if (!stopped) failed = true;
    } finally {
      FutureTask<Chunk> pending = prefetch;
      if (pending != null) pending.cancel(true);
      prefetch = null;
      output = null;
      if (speaker != null) {
        try { speaker.pause(); } catch (RuntimeException ignored) {}
        try { speaker.flush(); } catch (RuntimeException ignored) {}
        try { speaker.release(); } catch (RuntimeException ignored) {}
      }
      finished = true;
    }
  }

  private AudioTrack createOutput(Chunk chunk) throws IOException {
    int mask = chunk.channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
    int min = AudioTrack.getMinBufferSize(chunk.rate, mask, AudioFormat.ENCODING_PCM_16BIT);
    if (min <= 0) throw new IOException("No reverse audio output for this format");
    int frameBytes = chunk.channels * 2;
    int buffer = Math.max(min, Math.max(1, chunk.rate / 10) * frameBytes);
    buffer = ((buffer + frameBytes - 1) / frameBytes) * frameBytes;
    AudioTrack speaker = new AudioTrack.Builder()
        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(chunk.rate).setChannelMask(mask).build())
        .setBufferSizeInBytes(buffer)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build();
    if (speaker.getState() != AudioTrack.STATE_INITIALIZED) {
      speaker.release();
      throw new IOException("Could not initialize reverse audio output");
    }
    return speaker;
  }

  private long writeChunk(AudioTrack speaker, Chunk chunk) throws IOException, InterruptedException {
    int at = 0;
    long lastWrite = SystemClock.elapsedRealtime();
    int maxWrite = Math.max(1, chunk.rate / 20) * chunk.channels;
    short[] boosted = null;
    while (at < chunk.samples.length) {
      checkRunning();
      int length = Math.min(maxWrite, chunk.samples.length - at);
      float gain = volume;
      short[] data = chunk.samples;
      int offset = at;
      if (gain > 1) {
        if (boosted == null) boosted = new short[maxWrite];
        for (int i = 0; i < length; i++) {
          int amplitude = Math.round(chunk.samples[at + i] * gain);
          boosted[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, amplitude));
        }
        data = boosted;
        offset = 0;
      }
      int result = speaker.write(data, offset, length, AudioTrack.WRITE_NON_BLOCKING);
      if (result < 0) throw new IOException("Reverse audio output stopped");
      at += result;
      updatePosition(speaker, chunk.rate);
      if (result == 0) {
        if (SystemClock.elapsedRealtime() - lastWrite > 2000)
          throw new IOException("Reverse audio output stalled");
        Thread.sleep(10);
      } else lastWrite = SystemClock.elapsedRealtime();
    }
    return at / chunk.channels;
  }

  private void waitForOutput(AudioTrack speaker, int rate, long frames, long maxWait)
      throws IOException, InterruptedException {
    long until = SystemClock.elapsedRealtime() + maxWait;
    while (!stopped) {
      long playedFrames = updatePosition(speaker, rate);
      if (playedFrames >= frames) return;
      if (SystemClock.elapsedRealtime() >= until) throw new IOException("Reverse audio output stalled");
      Thread.sleep(8);
    }
    checkRunning();
  }

  private long updatePosition(AudioTrack speaker, int rate) {
    long frames = Integer.toUnsignedLong(speaker.getPlaybackHeadPosition());
    if (frames > 0) {
      started = true;
      positionMs = Math.min(positionMs, ReversePcm.positionMs(startMs, frames, rate));
    }
    return frames;
  }

  private void checkRunning() {
    if (stopped || Thread.currentThread().isInterrupted()) throw new CancellationException();
  }

  private Chunk decode(long lowerUs, long upperUs) throws IOException {
    checkRunning();
    MediaExtractor in = new MediaExtractor();
    MediaCodec codec = null;
    try {
      long deadline = SystemClock.elapsedRealtime() + WINDOW_TIMEOUT_MS;
      String scheme = track.contentUri().getScheme();
      if (!"content".equals(scheme) && !"file".equals(scheme))
        throw new IOException("Only local tracks can be reversed");
      in.setDataSource(context, track.contentUri(), null);
      MediaFormat format = null;
      String mime = null;
      for (int i = 0; i < in.getTrackCount(); i++) {
        MediaFormat candidate = in.getTrackFormat(i);
        String type = candidate.getString(MediaFormat.KEY_MIME);
        if (type != null && type.startsWith("audio/")) {
          in.selectTrack(i);
          format = candidate;
          mime = type;
          break;
        }
      }
      if (format == null) throw new IOException("No local audio stream");
      in.seekTo(lowerUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      if (in.getSampleTime() >= 0 && lowerUs - in.getSampleTime() > MAX_PREROLL_US)
        throw new IOException("Track cannot seek efficiently for reverse playback");
      if ("audio/raw".equals(mime)) {
        Chunk pcm = new Chunk(format, lowerUs, upperUs);
        ByteBuffer data = ByteBuffer.allocateDirect(65536);
        while (in.getSampleTime() >= 0 && in.getSampleTime() < upperUs) {
          checkDeadline(deadline);
          long size = in.getSampleSize();
          if (size < 0 || size > MAX_SAMPLE_BYTES) throw new IOException("Invalid raw audio packet");
          if (size > data.capacity()) data = ByteBuffer.allocateDirect((int) size);
          data.clear();
          int count = in.readSampleData(data, 0);
          if (count < 0) break;
          data.position(0).limit(count);
          pcm.add(data, in.getSampleTime());
          if (!in.advance()) break;
        }
        return pcm.reverse();
      }
      codec = MediaCodec.createDecoderByType(mime);
      codec.configure(format, null, null, 0);
      codec.start();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      Chunk pcm = null;
      boolean inputEnded = false;
      while (true) {
        checkDeadline(deadline);
        if (!inputEnded) {
          int slot = codec.dequeueInputBuffer(4000);
          if (slot >= 0) {
            ByteBuffer data = codec.getInputBuffer(slot);
            if (data == null) throw new IOException("No decoder input buffer");
            data.clear();
            long pts = in.getSampleTime();
            long packetSize = in.getSampleSize();
            int flags = 0, count = 0;
            if (pts < 0 || packetSize < 0 || pts >= upperUs + 600_000L) {
              inputEnded = true;
              pts = 0;
              flags = MediaCodec.BUFFER_FLAG_END_OF_STREAM;
            } else {
              if (packetSize > data.capacity()) throw new IOException("Audio packet is too large");
              count = in.readSampleData(data, 0);
              if (count < 0) {
                inputEnded = true;
                pts = 0;
                count = 0;
                flags = MediaCodec.BUFFER_FLAG_END_OF_STREAM;
              } else in.advance();
            }
            codec.queueInputBuffer(slot, 0, count, pts, flags);
          }
        }
        int slot = codec.dequeueOutputBuffer(info, 4000);
        if (slot >= 0) {
          boolean reachedEnd = false;
          try {
            if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
              if (pcm == null) pcm = new Chunk(codec.getOutputFormat(slot), lowerUs, upperUs);
              ByteBuffer data = codec.getOutputBuffer(slot);
              if (data == null) throw new IOException("No decoder output buffer");
              data.position(info.offset).limit(info.offset + info.size);
              reachedEnd = pcm.add(data, info.presentationTimeUs);
            }
          } finally { codec.releaseOutputBuffer(slot, false); }
          if (reachedEnd || (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
            if (pcm == null) throw new IOException("No decoded audio for reverse playback");
            return pcm.reverse();
          }
        } else if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && pcm != null) {
          throw new IOException("Audio format changed while decoding");
        }
      }
    } finally {
      try { if (codec != null) codec.release(); }
      finally { in.release(); }
    }
  }

  private void checkDeadline(long deadline) throws IOException {
    checkRunning();
    if (SystemClock.elapsedRealtime() > deadline) throw new IOException("Reverse audio decoder timed out");
  }

  private static final class Chunk {
    final int rate, channels, encoding, width;
    final long lowerFrame, upperFrame;
    final short[] samples;
    int copiedFrames, coveredThrough;

    Chunk(MediaFormat format, long lowerUs, long upperUs) throws IOException {
      rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
      channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      if (rate < 8000 || rate > 192000 || channels < 1 || channels > 2)
        throw new IOException("Reverse playback requires mono or stereo PCM up to 192 kHz");
      encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
      switch (encoding) {
        case AudioFormat.ENCODING_PCM_8BIT: width = 1; break;
        case AudioFormat.ENCODING_PCM_16BIT: width = 2; break;
        case AudioFormat.ENCODING_PCM_24BIT_PACKED: width = 3; break;
        case AudioFormat.ENCODING_PCM_32BIT:
        case AudioFormat.ENCODING_PCM_FLOAT: width = 4; break;
        default: throw new IOException("Unsupported PCM encoding for reverse playback");
      }
      lowerFrame = ReversePcm.windowFrame(lowerUs, rate);
      upperFrame = ReversePcm.windowFrame(upperUs, rate);
      samples = new short[(int) (upperFrame - lowerFrame) * channels];
    }

    boolean add(ByteBuffer data, long ptsUs) {
      int frameBytes = channels * width;
      int inputFrames = data.remaining() / frameBytes;
      long first = ReversePcm.presentedFrame(ptsUs, rate);
      int from = ReversePcm.clampOffset(Math.max(lowerFrame, lowerFrame + coveredThrough), first, inputFrames);
      int to = ReversePcm.clampOffset(upperFrame, first, inputFrames);
      if (to > from) {
        int destination = (int) (first + from - lowerFrame) * channels;
        data.order(ByteOrder.LITTLE_ENDIAN).position(data.position() + from * frameBytes);
        for (int frame = from; frame < to; frame++) {
          for (int channel = 0; channel < channels; channel++) samples[destination++] = sample(data);
        }
        copiedFrames += to - from;
        coveredThrough = (int) (first + to - lowerFrame);
      }
      return first + inputFrames >= upperFrame;
    }

    short sample(ByteBuffer data) {
      switch (encoding) {
        case AudioFormat.ENCODING_PCM_8BIT: return (short) (((data.get() & 255) - 128) << 8);
        case AudioFormat.ENCODING_PCM_16BIT: return data.getShort();
        case AudioFormat.ENCODING_PCM_24BIT_PACKED:
          data.get(); return data.getShort();
        case AudioFormat.ENCODING_PCM_32BIT: return (short) (data.getInt() >> 16);
        default: return ReversePcm.floatToShort(data.getFloat());
      }
    }

    Chunk reverse() throws IOException {
      int frames = samples.length / channels;
      if (copiedFrames == 0 || frames - copiedFrames > Math.max(1, rate / 4))
        throw new IOException("Decoder did not cover the requested reverse audio window");
      ReversePcm.reverseFrames(samples, channels);
      return this;
    }
  }
}
