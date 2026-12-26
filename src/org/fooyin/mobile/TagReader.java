package org.fooyin.mobile;

import android.content.Context;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Bounded parser for ordinary native FLAC Vorbis comments and ID3v2.3/2.4 TXXX frames.
final class TagReader {
  static final int LIMIT = 4 * 1024 * 1024;

  static FooyinLogic.Gain read(Context context, Track t) {
    FooyinLogic.Gain g = new FooyinLogic.Gain();
    try (InputStream in = context.getContentResolver().openInputStream(t.contentUri())) {
      if (in == null) return g;
      read(new BufferedInputStream(in), g);
    } catch (Exception ignored) {
    }
    return g;
  }

  static void read(InputStream raw, FooyinLogic.Gain g) throws IOException {
    DataInputStream in = new DataInputStream(raw);
    byte[] h = new byte[4];
    in.readFully(h);
    if (Arrays.equals(h, new byte[] {'f', 'L', 'a', 'C'})) {
      for (int j = 0; j < 128; j++) {
        int flag = in.readUnsignedByte();
        int size =
            (in.readUnsignedByte() << 16) | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
        if ((flag & 127) == 4 && size <= LIMIT) {
          byte[] buf = new byte[size];
          in.readFully(buf);
          vorbis(buf, g);
        } else skip(in, size);
        if ((flag & 128) != 0) break;
      }
    } else if (h[0] == 'I' && h[1] == 'D' && h[2] == '3' && (h[3] == 3 || h[3] == 4)) {
      int version = h[3];
      in.readUnsignedByte();
      int flags = in.readUnsignedByte();
      int size = sync(in.readInt());
      if (size < 0 || size > LIMIT || (flags & 0xC0) != 0) return;
      byte[] b = new byte[size];
      in.readFully(b);
      int p = 0;
      while (p + 10 <= size) {
        String id = new String(b, p, 4, StandardCharsets.US_ASCII);
        int len = be(b, p + 4);
        if (version == 4) len = sync(len);
        int frameFlags = (b[p + 8] & 255) << 8 | (b[p + 9] & 255);
        p += 10;
        if (len <= 0 || len > size - p) break;
        if (id.equals("TXXX") && frameFlags == 0 && len > 2) {
          int enc = b[p] & 255;
          Charset cs =
              enc == 1
                  ? StandardCharsets.UTF_16
                  : enc == 2
                      ? StandardCharsets.UTF_16BE
                      : enc == 3 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1;
          String v = new String(b, p + 1, len - 1, cs);
          int split = v.indexOf('\0');
          if (split >= 0)
            g.tag(v.substring(0, split), v.substring(split + 1).replace("\0", "").trim());
        }
        p += len;
      }
    }
  }

  private static void vorbis(byte[] b, FooyinLogic.Gain g) {
    try {
      int p = 0, vendor = le(b, p);
      p += 4;
      if (vendor < 0 || vendor > b.length - p - 4) return;
      p += vendor;
      int count = le(b, p);
      p += 4;
      if (count < 0) return;
      for (int i = 0; i < Math.min(count, 10000) && p + 4 <= b.length; i++) {
        int n = le(b, p);
        p += 4;
        if (n < 0 || n > b.length - p) break;
        String s = new String(b, p, n, StandardCharsets.UTF_8);
        p += n;
        int j = s.indexOf('=');
        if (j > 0) g.tag(s.substring(0, j), s.substring(j + 1));
      }
    } catch (Exception ignored) {
    }
  }

  private static int le(byte[] b, int p) {
    return (b[p] & 255) | ((b[p + 1] & 255) << 8) | ((b[p + 2] & 255) << 16) | (b[p + 3] << 24);
  }

  private static int be(byte[] b, int p) {
    return (b[p] << 24) | ((b[p + 1] & 255) << 16) | ((b[p + 2] & 255) << 8) | (b[p + 3] & 255);
  }

  private static int sync(int v) {
    return ((v >> 24) & 127) << 21 | ((v >> 16) & 127) << 14 | ((v >> 8) & 127) << 7 | (v & 127);
  }

  private static void skip(DataInputStream in, int n) throws IOException {
    while (n > 0) {
      int s = in.skipBytes(n);
      if (s == 0) {
        if (in.read() < 0) throw new EOFException();
        s = 1;
      }
      n -= s;
    }
  }
}
