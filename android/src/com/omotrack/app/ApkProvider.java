package com.omotrack.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Provider kecil untuk membagikan APK hasil unduhan ke pemasang Android
 * (tanpa AndroidX FileProvider). Hanya melayani file di cacheDir/updates.
 */
public class ApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.omotrack.app.apk";

    public static File updateDir(Context context) {
        return new File(context.getCacheDir(), "updates");
    }

    public static Uri uriFor(Context context, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(file.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        File dir = updateDir(getContext());
        File file = new File(dir, name == null ? "" : name);
        try {
            if (!file.getCanonicalPath().startsWith(dir.getCanonicalPath())) {
                throw new FileNotFoundException("Di luar folder update");
            }
        } catch (Exception e) {
            throw new FileNotFoundException("Path tidak valid");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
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
