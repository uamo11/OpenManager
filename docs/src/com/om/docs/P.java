package com.om.docs;
import android.database.*; import android.os.*; import android.provider.DocumentsContract.*; import android.provider.DocumentsProvider; import android.system.*; import java.io.*;
/** As the one that MT Manager adds: it says what is a link, and deletes a folder whole without going into links. */
public class P extends DocumentsProvider {
  String kind() { return "mt"; } boolean extras() { return true; }
  static final String[] COLS = {"document_id", "mime_type", "_display_name", "last_modified", "flags", "_size"};
  File base() { return new File(getContext().getFilesDir(), kind() + "/tree"); }
  File file(String id) throws FileNotFoundException { File f = id.equals("root") ? base() : new File(base(), id.substring(5)); return f; }
  public boolean onCreate() { return true; }
  public Cursor queryRoots(String[] p) { return new MatrixCursor(new String[] {"root_id", "document_id", "title", "flags", "icon"}); }
  void row(MatrixCursor c, String id) throws FileNotFoundException { File f = file(id); if (!f.exists()) throw new FileNotFoundException(id);
    MatrixCursor.RowBuilder r = c.newRow(); r.add("document_id", id); r.add("_display_name", id.equals("root") ? "root" : f.getName()); r.add("_size", f.length()); r.add("mime_type", f.isDirectory() ? Document.MIME_TYPE_DIR : "text/plain"); r.add("last_modified", f.lastModified()); r.add("flags", Document.FLAG_SUPPORTS_DELETE | (f.isDirectory() ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE));
    if (extras()) try { StructStat s = Os.lstat(f.getPath()); r.add("mt_extras", s.st_mode + "|" + s.st_uid + "|" + s.st_gid + (link(f) ? "|" + Os.readlink(f.getPath()) : "")); } catch (ErrnoException e) { } }
  static boolean link(File f) { try { return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode); } catch (ErrnoException e) { return false; } }
  MatrixCursor cursor(String[] p) { if (p == null) { p = java.util.Arrays.copyOf(COLS, extras() ? 7 : 6); if (extras()) p[6] = "mt_extras"; } return new MatrixCursor(p); }
  public Cursor queryDocument(String id, String[] p) throws FileNotFoundException { MatrixCursor c = cursor(p); row(c, id); return c; }
  public Cursor queryChildDocuments(String id, String[] p, String o) throws FileNotFoundException { android.util.Log.i("OmDocs", kind() + " list " + id); MatrixCursor c = cursor(p); File[] l = file(id).listFiles(); if (l != null) for (File f : l) row(c, id + "/" + f.getName()); return c; }
  public boolean isChildDocument(String a, String b) { return b.startsWith(a); }
  public ParcelFileDescriptor openDocument(String id, String m, CancellationSignal s) throws FileNotFoundException { return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(m)); }
  boolean delete(File f) { if (f.isDirectory() && !link(f)) { File[] l = f.listFiles(); if (l != null) for (File x : l) delete(x); } return f.delete(); }
  public void deleteDocument(String id) throws FileNotFoundException { android.util.Log.i("OmDocs", kind() + " delete " + id); if (!delete(file(id))) throw new FileNotFoundException("Failed to delete " + id); }
}
