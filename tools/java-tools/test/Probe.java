import dalvik.system.DexClassLoader;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import me.zhanghai.android.files.viewer.classfile.JavaTools;

/** The plugin on a device without the app: Probe <code folder> <jar> <work folder> <also D8: yes>. */
public class Probe {
    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();
        StringBuilder path = new StringBuilder();
        for (int i = 1; ; i++) {
            File dex = new File(args[0], i == 1 ? "classes.dex" : "classes" + i + ".dex");
            if (!dex.isFile()) break;
            if (i > 1) path.append(File.pathSeparator);
            path.append(dex.getPath());
        }
        DexClassLoader loader = new DexClassLoader(path.toString(), args[2], null, Probe.class.getClassLoader());
        JavaTools tools = (JavaTools) loader.loadClass("me.zhanghai.android.files.javatools.JavaToolsImpl")
            .getConstructor().newInstance();
        System.out.println("LOADED " + (System.currentTimeMillis() - start) + " ms");

        File jar = new File(args[1]);
        File folder = new File(args[2], jar.getName() + ".d");
        List<File> dexFiles = new ArrayList<>();
        boolean hasD8 = args[3].equals("yes");
        if (hasD8) {
            folder.mkdirs();
            start = System.currentTimeMillis();
            tools.jarToDex(jar, folder);
            System.out.println("JAR2DEX " + (System.currentTimeMillis() - start) + " ms");
            for (File file : folder.listFiles()) if (file.getName().endsWith(".dex")) dexFiles.add(file);
        } else {
            // Android 7 cannot run D8: a DEX made before, beside the JAR.
            dexFiles.add(new File(jar.getPath().replace(".jar", ".dex")));
        }

        start = System.currentTimeMillis();
        JavaTools.DexClasses classes = tools.openDex(dexFiles);
        int failed = 0;
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(new File(args[2], jar.getName() + ".back.jar")))) {
            for (String name : classes.names()) {
                byte[] bytes = classes.translate(name);
                if (bytes == null) { failed++; continue; }
                zip.putNextEntry(new ZipEntry(name + ".class"));
                zip.write(bytes);
                zip.closeEntry();
                if (!name.equals(tools.nameOf(bytes))) throw new Exception("another name: " + name);
            }
        }
        System.out.println("DEX2JAR " + (System.currentTimeMillis() - start) + " ms, " + classes.names().size()
            + " classes, failed " + failed + " and " + classes.failedMethods() + " methods");

        long javaStart = System.currentTimeMillis();
        int[] count = new int[2];
        Thread worker = new Thread(null, () -> {
            for (String name : classes.names()) {
                if (name.contains("$") || count[0] + count[1] >= 150) continue;
                try {
                    String java = tools.decompile(name, classes::translate);
                    count[0]++;
                    if (name.equals("Demo")) System.out.println(java);
                } catch (Throwable e) {
                    count[1]++;
                    System.out.println("NO JAVA " + name + ": " + e);
                }
            }
        }, "java", 32L << 20);
        worker.start();
        worker.join();
        System.out.println("JAVA " + (System.currentTimeMillis() - javaStart) + " ms, " + count[0] + " classes, failed " + count[1]);

        if (hasD8) {
            File broken = new File(args[2], "broken.jar");
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(broken))) {
                zip.putNextEntry(new ZipEntry("a/B.class"));
                zip.write("not a class".getBytes("UTF-8"));
            }
            try {
                tools.jarToDex(broken, folder);
                System.out.println("BROKEN accepted");
            } catch (java.io.IOException e) {
                System.out.println("BROKEN refused: " + e.getMessage());
            }
        }
        System.out.println("END");
    }
}
