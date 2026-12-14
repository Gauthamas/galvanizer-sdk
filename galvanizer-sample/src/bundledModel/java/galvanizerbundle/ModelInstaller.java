package galvanizerbundle;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Demo builds only (-PbundleModel): copies the model that the APK carries as an asset to
 * <external files>/models/base100v2.gguf, the path the app reads, before the first activity starts.
 * A file of the same size already there is kept, so this copies once per install.
 */
public final class ModelInstaller extends ContentProvider {
    private static final String NAME = "base100v2.gguf";

    @Override public boolean onCreate() {
        Context c = getContext();
        File dir = c == null ? null : c.getExternalFilesDir("models");
        if (dir == null) return true;
        File out = new File(dir, NAME);
        try (AssetFileDescriptor fd = c.getAssets().openFd(NAME)) {
            if (out.length() == fd.getLength()) return true;
            File part = new File(dir, NAME + ".part");
            try (InputStream in = fd.createInputStream(); OutputStream o = new FileOutputStream(part)) {
                byte[] b = new byte[1 << 20];
                for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            }
            if (!part.renameTo(out) && !(out.delete() && part.renameTo(out))) throw new IOException("rename failed");
            Log.i("Galvanizer", "Bundled model copied to " + out);
        } catch (IOException e) {
            Log.w("Galvanizer", "Bundled model not copied", e);
        }
        return true;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
