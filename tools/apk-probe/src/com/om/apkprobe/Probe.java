package com.om.apkprobe;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import java.util.Iterator;
import java.util.ServiceLoader;

/** Starts like a real app would: a missing service or native library makes it close. */
public class Probe extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Iterator<Greeter> it = ServiceLoader.load(Greeter.class, getClassLoader()).iterator();
        if (!it.hasNext()) {
            throw new IllegalStateException("no Greeter in META-INF/services");
        }
        String services = it.next().greet();
        System.loadLibrary("omprobe");
        String line = "OK " + services + " native=ok";
        Log.i("OMApkProbe", line);
        TextView view = new TextView(this);
        view.setText(line);
        setContentView(view);
    }
}
