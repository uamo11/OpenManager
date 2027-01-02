package com.om.docs;
import android.app.Activity; import android.net.Uri; import android.os.Bundle; import android.provider.DocumentsContract; import android.system.Os; import java.io.*;
public class A extends Activity {
  static void put(File f, String s) throws IOException { f.getParentFile().mkdirs(); try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes()); } }
  protected void onCreate(Bundle b) { super.onCreate(b);
    try { for (String a : new String[] {"mt", "plain"}) { File r = new File(getFilesDir(), a);
        for (int i = 0; i < 3; i++) put(new File(r, "real" + i + "/keep/file" + i + ".txt"), "keep me");
        put(new File(r, "tree/one.txt"), "1"); put(new File(r, "tree/folder/inner/two.txt"), "2"); new File(r, "tree/holder").mkdirs(); put(new File(r, "tree/holder/three.txt"), "3");
        Os.symlink(new File(r, "real0").getPath(), new File(r, "tree/alink").getPath()); Os.symlink(new File(r, "real1").getPath(), new File(r, "tree/holder/blink").getPath());
        grantUriPermission("com.y.om", DocumentsContract.buildTreeDocumentUri("com.om.docs." + a, "root"), 1 | 2 | 64 | 128); } } catch (Exception e) { android.util.Log.e("OmDocs", "setup", e); }
    finish(); }
}
