package org.fooyin.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Shares only a previously verified update, by a per-file Android URI grant. */
public final class UpdateFiles extends ContentProvider {
  static final String APK_TYPE = "application/vnd.android.package-archive";

  static Uri uri(Context context, String filename) {
    if (!safeName(filename)) throw new IllegalArgumentException("Invalid update filename.");
    return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".updates")
        .appendPath(filename).build();
  }

  static boolean safeName(String name) { return name != null && name.matches("[a-f0-9]{64}\\.apk"); }

  private File file(Uri uri) throws FileNotFoundException {
    String name = uri.getLastPathSegment();
    if (uri.getPathSegments().size() != 1 || !safeName(name))
      throw new FileNotFoundException("Invalid update path.");
    File file = new File(AppUpdater.directory(getContext()), name);
    if (!file.isFile()) throw new FileNotFoundException("Verified update is no longer stored.");
    return file;
  }

  @Override public boolean onCreate() { return true; }
  @Override public String getType(Uri uri) { return APK_TYPE; }

  @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) throw new FileNotFoundException("Update files are read-only.");
    return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
    String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
    MatrixCursor rows = new MatrixCursor(columns);
    try {
      File update = file(uri);
      Object[] values = new Object[columns.length];
      for (int i = 0; i < columns.length; i++) {
        if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) values[i] = "fooyin-mobile-update.apk";
        else if (OpenableColumns.SIZE.equals(columns[i])) values[i] = update.length();
      }
      rows.addRow(values);
    } catch (FileNotFoundException ignored) {}
    return rows;
  }

  @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri uri, ContentValues v, String selection, String[] args) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
