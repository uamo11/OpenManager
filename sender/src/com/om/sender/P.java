package com.om.sender;
import android.content.*; import android.database.*; import android.net.Uri; import android.os.ParcelFileDescriptor; import java.io.*;
public class P extends ContentProvider {
    File file(Uri u) { return new File(A.base(getContext(), u.getPathSegments().get(0)), u.getLastPathSegment()); }
    public boolean onCreate() { return true; }
    public ParcelFileDescriptor openFile(Uri u, String m) throws FileNotFoundException { return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY); }
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) { MatrixCursor c = new MatrixCursor(new String[]{"_display_name", "_size"}); c.addRow(new Object[]{file(u).getName(), file(u).length()}); return c; }
    public String getType(Uri u) { String n = u.getLastPathSegment(); return n.endsWith("mp4") ? "video/mp4" : n.endsWith("txt") ? "text/plain" : "application/octet-stream"; }
    public Uri insert(Uri u, ContentValues v) { return null; } public int delete(Uri u, String s, String[] a) { return 0; } public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
