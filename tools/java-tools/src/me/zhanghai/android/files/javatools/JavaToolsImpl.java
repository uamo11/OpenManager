/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.javatools;

import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.Diagnostic;
import com.android.tools.r8.DiagnosticsHandler;
import com.android.tools.r8.origin.Origin;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.zhanghai.android.files.viewer.classfile.JavaTools;
import org.benf.cfr.reader.api.CfrDriver;
import org.benf.cfr.reader.api.ClassFileSource;
import org.benf.cfr.reader.api.OutputSinkFactory;
import org.benf.cfr.reader.api.SinkReturns;
import org.benf.cfr.reader.bytecode.analysis.parse.utils.Pair;
import org.objectweb.asm.ClassReader;

/** Created by its name from the app. In Java, so that it does not need Kotlin's library. */
public final class JavaToolsImpl implements JavaTools {
    /** The DEX runs on Android 5 and later: what Java 8 and newer added is translated for them. */
    private static final String MIN_API = "21";

    private static final Map<String, String> CFR_OPTIONS = new HashMap<>();

    static {
        CFR_OPTIONS.put("showversion", "false");
        CFR_OPTIONS.put("silent", "true");
        // Text in any language as it is, not as escapes.
        CFR_OPTIONS.put("hideutf", "false");
        // "Could not load the following classes: java.lang.…": Android's classes are never at hand.
        CFR_OPTIONS.put("comments", "false");
        CFR_OPTIONS.put("clobber", "true");
        CFR_OPTIONS.put("removebadgenerics", "true");
    }

    @Override
    public void jarToDex(File jar, File folder) throws IOException {
        List<String> errors = new ArrayList<>();
        DiagnosticsHandler handler = new DiagnosticsHandler() {
            @Override
            public void error(Diagnostic error) {
                if (errors.size() < 5) errors.add(error.getOrigin() + ": " + error.getDiagnosticMessage());
            }

            // "Type `java.lang.…` was not found": Android's classes are never at hand.
            @Override
            public void warning(Diagnostic warning) {}

            @Override
            public void info(Diagnostic info) {}
        };
        String[] arguments = {
            "--release", "--min-api", MIN_API, "--output", folder.getAbsolutePath(), jar.getAbsolutePath()
        };
        try {
            D8.run(D8Command.parse(arguments, Origin.unknown(), handler).build());
        } catch (Exception e) {
            throw new IOException(errors.isEmpty() ? messageOf(e) : String.join("\n", errors), e);
        } catch (OutOfMemoryError e) {
            throw new IOException(jar.getName() + ": not enough memory", e);
        }
    }

    @Override
    public DexClasses openDex(List<File> dexFiles) throws IOException {
        return new DexToClasses(dexFiles);
    }

    @Override
    public String decompile(String name, ClassFiles classFiles) throws IOException {
        String[] source = new String[1];
        String[] problem = new String[1];
        OutputSinkFactory output = new OutputSinkFactory() {
            @Override
            public List<SinkClass> getSupportedSinks(SinkType type, Collection<SinkClass> available) {
                return Collections.singletonList(type == SinkType.JAVA ? SinkClass.DECOMPILED : SinkClass.STRING);
            }

            @Override
            public <T> Sink<T> getSink(SinkType type, SinkClass sinkClass) {
                return value -> {
                    if (type == SinkType.JAVA && value instanceof SinkReturns.Decompiled) {
                        if (source[0] == null) source[0] = ((SinkReturns.Decompiled) value).getJava();
                    } else if (type == SinkType.EXCEPTION && problem[0] == null) {
                        problem[0] = String.valueOf(value);
                    }
                };
            }
        };
        ClassFileSource input = new ClassFileSource() {
            @Override
            public void informAnalysisRelativePathDetail(String usePath, String classFilePath) {}

            @Override
            public Collection<String> addJar(String path) {
                return Collections.emptyList();
            }

            @Override
            public String getPossiblyRenamedPath(String path) {
                return path;
            }

            @Override
            public Pair<byte[], String> getClassFileContent(String path) throws IOException {
                String wanted = path.endsWith(".class") ? path.substring(0, path.length() - 6) : path;
                byte[] bytes = classFiles.read(wanted);
                if (bytes == null) throw new IOException(path + " is not here");
                return Pair.make(bytes, path);
            }
        };
        new CfrDriver.Builder().withClassFileSource(input).withOutputSink(output).withOptions(CFR_OPTIONS).build()
            .analyse(Collections.singletonList(name + ".class"));
        if (source[0] == null) {
            throw new IOException(problem[0] == null ? "no Java came out" : problem[0].split("\r?\n", 2)[0]);
        }
        return source[0].trim() + "\n";
    }

    @Override
    public String nameOf(byte[] classFile) throws IOException {
        try {
            return new ClassReader(classFile).getClassName();
        } catch (RuntimeException e) {
            throw new IOException(e.getMessage() == null ? "not a class file" : e.getMessage(), e);
        }
    }

    static String messageOf(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
