/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions;

import android.app.Activity;

import java.io.File;

/**
 * A screen that a plugin brings as code (see {@link OmPluginCode}): it says what there is and
 * {@link OmPluginScreenActivity} draws it like the rest of the app. The other side is built apart
 * against this file, so a change here means a new version of those plugins.
 */
public interface PluginScreen {
    int PLAIN = 0;
    int GOOD = 1;
    int WARNING = 2;
    int BAD = 3;

    /** On the main thread, also after the phone is turned: anything slow goes on a thread of its own. */
    void open(Host host);

    /** The screen is no longer there: nothing of the host can be called. */
    void close();

    /** All of it is for the main thread. */
    interface Host {
        Activity activity();

        /** Leaves the screen empty. */
        void clear();

        void heading(String text);

        /** With the color of its state: {@link #PLAIN}, {@link #GOOD}, {@link #WARNING} or {@link #BAD}. */
        void card(int state, String title, String text);

        /** One card with a name and a value in each row: name, value, name, value... */
        void table(String... rows);

        /** Buttons side by side, the first one highlighted. */
        void buttons(String[] labels, Runnable[] actions);

        void busy(String text);

        void toast(String text);

        /** Opens a file in the app. */
        void show(File file);
    }
}
