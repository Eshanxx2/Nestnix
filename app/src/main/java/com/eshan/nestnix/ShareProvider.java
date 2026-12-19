package com.eshan.nestnix;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/** Serves one cached file for share-out (read-only, grant-based). */
public class ShareProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    private File fileFor(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) name = "file";
        name = new File(name).getName();
        return new File(new File(getContext().getCacheDir(), "share"), name);
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileFor(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri) {
        String n = uri.getLastPathSegment();
        String mime = n == null ? null : android.webkit.MimeTypeMap
                .getSingleton().getMimeTypeFromExtension(
                        android.webkit.MimeTypeMap.getFileExtensionFromUrl(n));
        return mime == null ? "*/*" : mime;
    }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
