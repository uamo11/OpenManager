package com.om.ssaidprobe;

import android.app.Activity;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

/** Logs the ANDROID_ID Settings.Secure gives this app ("OMProbe: id=…") and closes. */
public class Probe extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        Log.d("OMProbe", "id=" + id);
        finish();
    }
}
