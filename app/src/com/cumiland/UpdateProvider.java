package com.cumiland;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Minimaler FileProvider-Ersatz: serviert cacheDir/update.apk
 *  fuer den Update-Install-Intent (kein androidx noetig). */
public class UpdateProvider extends ContentProvider {

    private static final String AUTH = "com.cumiland.updateprovider";
    private static final int APK = 1;
    private android.content.UriMatcher matcher;

    @Override public boolean onCreate() {
        matcher = new android.content.UriMatcher(android.content.UriMatcher.NO_MATCH);
        matcher.addURI(AUTH, "update.apk", APK);
        return true;
    }

    private File apkFile() {
        return new File(getContext().getCacheDir(), "update.apk");
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (matcher.match(uri) != APK) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(apkFile(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] proj, String sel, String[] args, String order) {
        if (matcher.match(uri) != APK) return null;
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        File f = apkFile();
        c.addRow(new Object[]{"update.apk", f.exists() ? f.length() : 0});
        return c;
    }

    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
