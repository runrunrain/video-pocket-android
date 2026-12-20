package com.dot.videopocket;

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
import java.io.IOException;
import java.util.List;

/** Read-only access to one explicitly URI-granted candidate, never a general file gateway. */
public final class UpdateFileProvider extends ContentProvider {
    private static final String SUBDIR = "verified-updates";

    static File directory(Context context) { return new File(context.getCacheDir(), SUBDIR); }

    static Uri uri(Context context, String filename) {
        if (!UpdatePolicy.stagedFile(filename)) throw new IllegalArgumentException("Invalid filename");
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".updates")
            .appendPath(filename).build();
    }

    @Override public boolean onCreate() { return true; }

    private File find(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        List<String> path = uri.getPathSegments();
        if (context == null || path.size() != 1 || !UpdatePolicy.stagedFile(path.get(0))
                || !uri(context, path.get(0)).equals(uri)) {
            throw new FileNotFoundException("Unknown update");
        }
        try {
            File dir = directory(context).getCanonicalFile();
            File raw = new File(dir, path.get(0));
            File file = raw.getCanonicalFile();
            if (!file.equals(raw) || !file.isFile()) throw new FileNotFoundException("Missing update");
            return file;
        } catch (IOException ex) {
            throw new FileNotFoundException("Missing update");
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(find(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri) { return UpdatePolicy.APK_MIME; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        final File f;
        try { f = find(uri); } catch (FileNotFoundException bad) { return null; }
        String[] cols = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = "VideoPocket-update.apk";
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
        }
        cursor.addRow(row);
        return cursor;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
