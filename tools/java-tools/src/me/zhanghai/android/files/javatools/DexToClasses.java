/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.javatools;

import com.googlecode.d2j.DexConstants;
import com.googlecode.d2j.Field;
import com.googlecode.d2j.Method;
import com.googlecode.d2j.converter.IR2JConverter;
import com.googlecode.d2j.dex.BaseDexExceptionHandler;
import com.googlecode.d2j.dex.ExDex2Asm;
import com.googlecode.d2j.dex.LambadaNameSafeClassAdapter;
import com.googlecode.d2j.node.DexClassNode;
import com.googlecode.d2j.node.DexFileNode;
import com.googlecode.d2j.node.DexMethodNode;
import com.googlecode.d2j.reader.DexFileReader;
import com.googlecode.d2j.visitors.DexClassVisitor;
import com.googlecode.d2j.visitors.DexFieldVisitor;
import com.googlecode.d2j.visitors.DexFileVisitor;
import com.googlecode.d2j.visitors.DexMethodVisitor;
import com.googlecode.dex2jar.ir.IrMethod;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.zhanghai.android.files.viewer.classfile.JavaTools;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;

/**
 * The classes of one or more DEX files as Java `.class` files (dex2jar's translator).
 *
 * dex2jar's own front end keeps every class with its code in memory and writes through a ZIP file
 * system Android does not have. Here a class is read, translated and forgotten, and the DEX files
 * are mapped instead of loaded, so the size of the DEX does not matter.
 */
final class DexToClasses implements JavaTools.DexClasses {
    private static final String OBJECT = "java/lang/Object";
    private static final int READ = DexFileReader.IGNORE_READ_EXCEPTION;

    private static final class Source {
        final DexFileReader reader;
        final int index;

        Source(DexFileReader reader, int index) {
            this.reader = reader;
            this.index = index;
        }
    }

    /** Internal name (`com/foo/Bar`) to where it is. The first DEX wins, as in Android. */
    private final Map<String, Source> sources = new LinkedHashMap<>();
    private final Map<String, String> supers = new HashMap<>();
    private final Set<String> interfaces = new HashSet<>();
    private final Translator translator = new Translator();
    private volatile int failedMethods;

    DexToClasses(List<File> dexFiles) throws IOException {
        DexFileNode outline = new DexFileNode();
        Exception problem = null;
        for (File file : dexFiles) {
            // A protected APK may carry a DEX that is not one: the others are still read.
            try {
                addClasses(file, outline);
            } catch (Exception e) {
                if (problem == null) problem = e;
            }
        }
        if (sources.isEmpty() && problem != null) {
            throw new IOException(dexFiles.get(0).getName() + ": " + problem.getMessage(), problem);
        }
        translator.readInnerClasses(outline);
    }

    private void addClasses(File file, DexFileNode outline) throws IOException {
        ByteBuffer buffer;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            buffer = input.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, input.length());
        }
        DexFileReader reader = new DexFileReader(buffer);
        for (int index = 0; index < reader.getClassSize(); index++) {
            int before = outline.clzs.size();
            // The hierarchy and the inner classes only: no fields, methods or code.
            reader.accept(new OutlineVisitor(outline), index, READ | DexFileReader.SKIP_CODE);
            if (outline.clzs.size() == before) continue;
            DexClassNode node = outline.clzs.get(before);
            String name = internalName(node.className);
            if (sources.containsKey(name)) {
                outline.clzs.remove(before);
                continue;
            }
            sources.put(name, new Source(reader, index));
            if (node.superClass != null) supers.put(name, internalName(node.superClass));
            if ((node.access & DexConstants.ACC_INTERFACE) != 0) interfaces.add(name);
        }
    }

    @Override
    public Collection<String> names() {
        return sources.keySet();
    }

    @Override
    public int failedMethods() {
        return failedMethods;
    }

    @Override
    public synchronized byte[] translate(String name) {
        Source source = sources.get(name);
        if (source == null) return null;
        byte[] bytes = write(source, true);
        return bytes != null ? bytes : write(source, false);
    }

    /** With stack frames, which Java 8 and later ask for; without them when they cannot be computed. */
    private byte[] write(Source source, boolean frames) {
        DexFileNode file = new DexFileNode();
        file.dexVersion = source.reader.getDexVersion();
        source.reader.accept(file, source.index, READ);
        if (file.clzs.isEmpty()) return null;
        ClassWriter writer = frames ? new FrameWriter() : new ClassWriter(ClassWriter.COMPUTE_MAXS);
        int failedBefore = failedMethods;
        try {
            translator.convert(file.dexVersion, file.clzs.get(0), writer);
            return writer.toByteArray();
        } catch (Exception e) {
            failedMethods = failedBefore;
            return null;
        }
    }

    private final class FrameWriter extends ClassWriter {
        FrameWriter() {
            super(COMPUTE_FRAMES);
        }

        // ASM's own looks for both classes in this app, where the classes of the DEX are not.
        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            if (type1.equals(type2)) return type1;
            if (interfaces.contains(type1) || interfaces.contains(type2)) return OBJECT;
            Set<String> parents = new HashSet<>();
            for (String type = type1; type != null && parents.add(type); ) type = superOf(type);
            String type = type2;
            for (int steps = 0; type != null && steps < 1000; steps++) {
                if (parents.contains(type)) return type;
                type = superOf(type);
            }
            return OBJECT;
        }
    }

    private String superOf(String name) {
        String known = supers.get(name);
        if (known != null) return known;
        if (sources.containsKey(name) || name.equals(OBJECT)) return null;
        // Android's own classes.
        String found = OBJECT;
        try {
            Class<?> parent = Class.forName(name.replace('/', '.'), false, ClassLoader.getSystemClassLoader()).getSuperclass();
            if (parent != null) found = parent.getName().replace('.', '/');
        } catch (ClassNotFoundException | LinkageError e) {
            // Of a library that is not here.
        }
        supers.put(name, found);
        return found;
    }

    private final class Translator extends ExDex2Asm {
        private Map<String, Clz> innerClasses;

        Translator() {
            super(new BaseDexExceptionHandler() {
                @Override
                public void handleFileException(Exception e) {}

                @Override
                public void handleMethodTranslateException(Method method, DexMethodNode node, MethodVisitor mv, Exception e) {
                    failedMethods++;
                    super.handleMethodTranslateException(method, node, mv, e);
                }
            });
        }

        void readInnerClasses(DexFileNode outline) {
            innerClasses = collectClzInfo(outline);
        }

        void convert(int dexVersion, DexClassNode node, ClassWriter writer) {
            convertClass(dexVersion, node, name -> new LambadaNameSafeClassAdapter(writer, true), innerClasses);
        }

        // The same steps, in the same order, as Dex2jar.doTranslate().
        @Override
        public void optimize(IrMethod method) {
            T_CLEAN_LABEL.transform(method);
            T_DEAD_CODE.transform(method);
            T_REMOVE_LOCAL.transform(method);
            T_REMOVE_CONST.transform(method);
            T_ZERO.transform(method);
            if (T_NPE.transformReportChanged(method)) {
                T_DEAD_CODE.transform(method);
                T_REMOVE_LOCAL.transform(method);
                T_REMOVE_CONST.transform(method);
            }
            T_NEW.transform(method);
            T_FILL_ARRAY.transform(method);
            T_AGG.transform(method);
            T_MULTI_ARRAY.transform(method);
            T_VOID_INVOKE.transform(method);
            T_DEAD_CODE.transform(method);
            T_REMOVE_LOCAL.transform(method);
            T_REMOVE_CONST.transform(method);
            T_TYPE.transform(method);
            T_UNSSA.transform(method);
            T_IR_2_J_REG_ASSIGN.transform(method);
            T_TRIM_EX.transform(method);
        }

        @Override
        public void ir2j(IrMethod method, MethodVisitor mv, ClzCtx context) {
            new IR2JConverter().optimizeSynchronized(true).clzCtx(context).ir(method).asm(mv).convert();
        }
    }

    private static final class OutlineVisitor extends DexFileVisitor {
        private final DexFileNode file;

        OutlineVisitor(DexFileNode file) {
            this.file = file;
        }

        @Override
        public DexClassVisitor visit(int access, String name, String superName, String[] interfaces) {
            DexClassNode node = new DexClassNode(access, name, superName, interfaces) {
                @Override
                public DexFieldVisitor visitField(int access, Field field, Object value) {
                    return null;
                }

                @Override
                public DexMethodVisitor visitMethod(int access, Method method) {
                    return null;
                }
            };
            file.clzs.add(node);
            return node;
        }
    }

    /** `Lcom/foo/Bar;` as `com/foo/Bar`. */
    private static String internalName(String name) {
        return name.startsWith("L") && name.endsWith(";") ? name.substring(1, name.length() - 1) : name.replace('.', '/');
    }
}
