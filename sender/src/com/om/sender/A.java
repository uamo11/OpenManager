package com.om.sender;
import android.app.Activity; import android.content.*; import android.net.Uri; import android.os.Bundle; import java.io.*;
/** As a chat app: a file of its own folder, given by a content address and nothing else. */
public class A extends Activity {
    static File base(Context c, String where) { return new File(where.equals("ext") ? c.getExternalFilesDir(null) : c.getFilesDir(), "Chat Video"); }
    @Override public void onCreate(Bundle b) { super.onCreate(b);
        try { for (String w : new String[]{"ext", "int"}) { File d = base(this, w); d.mkdirs();
            for (String n : new String[]{"carta.txt", "dato.xyz", "vecino-" + w + ".txt"}) { File f = new File(d, n); if (!f.exists()) { FileOutputStream o = new FileOutputStream(f); o.write(("hola " + n + "\n").getBytes()); if (n.endsWith("xyz")) o.write(new byte[]{0,1,2,0,(byte)200,(byte)201,0}); o.close(); } } }
        } catch (IOException e) { throw new RuntimeException(e); }
        String f = getIntent().getStringExtra("f"); if (f == null) return;
        Uri u = new Uri.Builder().scheme("content").authority("com.om.sender.provider").appendPath(getIntent().getStringExtra("w")).appendPath(f).build();
        startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, getIntent().getStringExtra("t")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).setClassName("com.y.om", "me.zhanghai.android.files.filelist.SmartOpenActivity"));
    }
}
