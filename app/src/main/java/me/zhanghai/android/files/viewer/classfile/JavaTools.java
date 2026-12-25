/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * What the Java tools plugin does: D8, dex2jar and CFR. They weigh 4 MB, so they are not in the
 * app: {@link JavaToolsPlugin} loads them. The other side is tools/java-tools, which is built apart
 * and against this file: only types of Java here, and a change means a new version of the plugin.
 */
public interface JavaTools {
    /** Writes `classes.dex`, `classes2.dex`… of [jar] in the empty folder [folder]. */
    void jarToDex(File jar, File folder) throws IOException;

    /** The classes of one or more DEX files; they are mapped, not loaded. */
    DexClasses openDex(List<File> dexFiles) throws IOException;

    /** The Java of a class, by its internal name (`com/foo/Bar`), with its inner classes inside. */
    String decompile(String name, ClassFiles classFiles) throws IOException;

    /** The internal name of a class file. */
    String nameOf(byte[] classFile) throws IOException;

    interface ClassFiles {
        /** The bytes of a class by its internal name, or null when it is not there. */
        byte[] read(String name);
    }

    interface DexClasses {
        /** Internal names, in order. */
        Collection<String> names();

        /** The class file of a class, or null when it is not there or cannot be written. */
        byte[] translate(String name);

        /** Methods with code that could not be translated: they throw instead (dex2jar's way). */
        int failedMethods();
    }
}
