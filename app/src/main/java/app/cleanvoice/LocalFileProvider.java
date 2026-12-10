package app.cleanvoice;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Tiny framework-only provider for sharing files from the app cache with other
 * apps (the role usually played by AndroidX FileProvider, which this app avoids).
 * URI path: /&lt;cache-subdir&gt;/&lt;file-name&gt;, e.g. /cleaned/cleanvoice_x.wav
 */
public final class LocalFileProvider extends ContentProvider {
    static final String AUTHORITY = "app.cleanvoice.fileprovider";
    private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);

    private static final String[] KNOWN_SUBDIRS = {
            "cleaned", "originals", "original_play", "samples_play", "samples"};

    static {
        MATCHER.addURI(AUTHORITY, "cleaned/*", 1);
        MATCHER.addURI(AUTHORITY, "original_play/*", 2);
        MATCHER.addURI(AUTHORITY, "samples_play/*", 3);
        MATCHER.addURI(AUTHORITY, "originals/*", 4);
        MATCHER.addURI(AUTHORITY, "samples/*", 5);
    }

    public static Uri uriFor(File cacheDir, String subdir, String fileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(subdir)
                .appendPath(fileName)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (parts.size() < 2) throw new FileNotFoundException("Bad path: " + uri);
        String subdir = parts.get(0);
        String name = new File(parts.get(1)).getName(); // basename only: blocks ../ traversal
        boolean known = false;
        for (String allowed : KNOWN_SUBDIRS) {
            if (allowed.equals(subdir)) { known = true; break; }
        }
        if (!known) throw new FileNotFoundException("Unknown area: " + subdir);
        // Persistent app files first (library), then legacy cache locations.
        File[] bases = {getContext().getFilesDir(), getContext().getCacheDir()};
        for (File root : bases) {
            File file = new File(new File(root, subdir), name);
            if (file.isFile()) return file;
        }
        throw new FileNotFoundException("Missing file: " + name);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolve(uri);
            MatrixCursor cursor = new MatrixCursor(new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, "_id"});
            cursor.addRow(new Object[]{f.getName(), f.length(), 1});
            return cursor;
        } catch (FileNotFoundException e) {
            return new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, "_id"});
        }
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name != null && name.toLowerCase().endsWith(".wav")) return "audio/wav";
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read-only provider");
        File f = resolve(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
