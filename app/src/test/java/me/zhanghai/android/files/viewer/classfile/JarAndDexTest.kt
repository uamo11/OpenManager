/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.classfile

import java.io.File
import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import me.zhanghai.android.files.provider.archive.ArchiveWriteBack
import me.zhanghai.android.files.viewer.text.EditorTheme
import me.zhanghai.android.files.viewer.text.FastSyntaxScanner
import me.zhanghai.android.files.viewer.text.SyntaxLanguage
import me.zhanghai.android.files.javatools.JavaToolsImpl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 3.8.6: JAR to DEX, DEX to JAR, and the bytecode of a class as text. */
class JarAndDexTest {
    private val tools = JavaToolsImpl()

    @Before
    fun useThePlugin() = JavaToolsPlugin.useForTests(tools)

    @After
    fun forgetIt() = JavaToolsPlugin.useForTests(null)

    private fun <T> withFolder(work: (File) -> T): T {
        val folder = Files.createTempDirectory("jar_dex").toFile()
        try {
            return work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    /** What is converted: loops, strings, a lambda, a switch, exceptions and an inner class. */
    class Sample : Runnable {
        class Counter(var value: Int) {
            fun add(n: Int) = apply { value += n }
        }

        override fun run() {}

        fun work(text: String): String {
            val counter = Counter(0)
            val words = text.split(' ').map { it.reversed() }.sortedBy { it.length }
            for ((i, word) in words.withIndex()) {
                counter.add(
                    when (word.length) {
                        1 -> 10
                        2 -> 200
                        5 -> i
                        else -> try {
                            word.toInt()
                        } catch (_: NumberFormatException) {
                            -1
                        }
                    }
                )
            }
            return words.joinToString("|") + "=" + counter.value * 2.5
        }
    }

    private fun sampleJar(jar: File) {
        val folder = File(Sample::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = Sample::class.java.name.replace('.', '/')
        ZipOutputStream(jar.outputStream()).use { zip ->
            File(folder, prefix).parentFile!!.listFiles()!!
                .filter { it.name.startsWith(prefix.substringAfterLast('/')) && it.name.endsWith(".class") }
                .forEach {
                    zip.putNextEntry(ZipEntry(prefix.substringBeforeLast('/') + "/" + it.name))
                    zip.write(it.readBytes())
                }
        }
    }

    @Test
    fun aJarMadeDexAndJarAgainDoesTheSame() = withFolder { folder ->
        val jar = File(folder, "sample.jar").also(::sampleJar)
        val made = JarToDex.convert(jar, File(folder, "dex").apply { mkdirs() })
        assertEquals(listOf("classes.dex"), made.map { it.name })

        val back = File(folder, "back.jar")
        assertEquals(0, back.outputStream().use { out -> DexToJar.convert(made, out) { _, _, _ -> } })

        // Only the classes of the new JAR, and Kotlin's.
        val parent = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith(Sample::class.java.name)) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        URLClassLoader(arrayOf(back.toURI().toURL()), parent).use { loader ->
            val type = loader.loadClass(Sample::class.java.name)
            assertTrue(type !== Sample::class.java)
            val text = "a bc 73 hello openmanager"
            val result = type.getMethod("work", String::class.java).invoke(type.getConstructor().newInstance(), text)
            assertEquals(Sample().work(text), result)
        }

        val name = Sample::class.java.name.replace('.', '/')
        val classes = tools.openDex(made)
        val java = tools.decompile(name, classes::translate)
        assertEquals(name, tools.nameOf(classes.translate(name)!!))
        assertTrue(java, java.contains("String work(String") && java.contains("catch (NumberFormatException"))
        assertTrue(java, java.contains("class Counter"))
    }

    @Test
    fun conversionsSayWhatIsWrong() = withFolder { folder ->
        val empty = File(folder, "empty.jar")
        ZipOutputStream(empty.outputStream()).use { it.putNextEntry(ZipEntry("readme.txt")) }
        val dex = File(folder, "dex").apply { mkdirs() }
        assertThrows(IOException::class.java) { JarToDex.convert(empty, dex) }
        val broken = File(folder, "broken.jar")
        ZipOutputStream(broken.outputStream()).use {
            it.putNextEntry(ZipEntry("a/B.class"))
            it.write("not a class".toByteArray())
        }
        assertThrows(IOException::class.java) { JarToDex.convert(broken, dex) }
        val notDex = File(folder, "classes.dex").apply { writeText("not a dex, whatever its name says".repeat(9)) }
        assertThrows(IOException::class.java) { tools.openDex(listOf(notDex)) }
        assertThrows(IOException::class.java) { tools.nameOf("not a class".toByteArray()) }
        Unit
    }

    @Test
    fun noFileIsReplaced() = withFolder { folder ->
        assertEquals("a.jar", ClassFileActions.freeName(folder, "a", "jar").name)
        File(folder, "a.jar").writeText("mine")
        File(folder, "a (2).jar").writeText("mine")
        assertEquals("a (3).jar", ClassFileActions.freeName(folder, "a", "jar").name)
        assertEquals(listOf("b.dex"), ClassFileActions.freeNames(folder, "b", 1).map { it.name })
        File(folder, "b-classes2.dex").writeText("mine")
        assertEquals(
            listOf("b (2)-classes.dex", "b (2)-classes2.dex"),
            ClassFileActions.freeNames(folder, "b", 2).map { it.name }
        )
    }

    @Test
    fun theLineOfAnErrorOfTheAssembler() {
        assertEquals(12, ClassFileEditing.errorLine("A\$b.j", "A\$b.j:12:5 Error: Invalid token\n…"))
        assertEquals(0, ClassFileEditing.errorLine("A.j", "internal error"))
    }

    @Test
    fun aChangedJarLosesItsSignature() {
        val names = listOf("META-INF/MANIFEST.MF", "META-INF/KEY.SF", "META-INF/key.rsa", "META-INF/x/A.SF", "a/B.class")
        assertEquals(
            listOf("META-INF/KEY.SF", "META-INF/key.rsa"),
            ArchiveWriteBack.staleSignature(File("x.jar"), names, listOf("a/B.class"))
        )
        assertEquals(
            listOf("META-INF/key.rsa"),
            ArchiveWriteBack.staleSignature(File("x.JAR"), names, listOf("META-INF/KEY.SF"))
        )
        assertTrue(ArchiveWriteBack.staleSignature(File("x.apk"), names, emptyList()).isEmpty())
    }

    @Test
    fun theBytecodeHasColors() {
        val theme = EditorTheme.ONE_DARK
        val text = "L5:     ldc \"a ; b\" ; note\n    invokevirtual Method java/A append (Ljava/lang/String;)V\n    .stack same\n.end code\n"
        val tokens = FastSyntaxScanner.scan(text, SyntaxLanguage.detectFromFileName("A.j"), theme)
            .map { text.substring(it.start, it.end) to it.color }
        assertEquals(
            listOf(
                "L5:" to theme.operatorColor, "ldc" to theme.annotationColor, "\"a ; b\"" to theme.stringColor,
                "; note" to theme.commentColor, "invokevirtual" to theme.annotationColor, "Method" to theme.tagColor,
                "(Ljava/lang/String;)V" to theme.typeColor, ".stack" to theme.keywordColor, "same" to theme.keywordColor,
                ".end code" to theme.keywordColor
            ),
            tokens
        )
    }
}
