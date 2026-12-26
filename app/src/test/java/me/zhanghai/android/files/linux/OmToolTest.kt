/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import me.zhanghai.android.files.extensions.OmActionExecutor
import me.zhanghai.android.files.extensions.OmCredit
import me.zhanghai.android.files.extensions.OmFormatException
import me.zhanghai.android.files.extensions.OmPackageSecurity
import me.zhanghai.android.files.extensions.OmPluginManifest
import me.zhanghai.android.files.extensions.OmProgramSize
import me.zhanghai.android.files.extensions.OmRegistry
import me.zhanghai.android.files.extensions.OmRegistryItem
import me.zhanghai.android.files.extensions.OmSecurityException
import me.zhanghai.android.files.extensions.textFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 3.7.0: plugins that bring a program (opencode, uv, Antigravity...) with them. */
class OmToolTest {
    private fun manifest(
        tool: String = TOOL, permissions: String = "\"terminal.exec\", \"network.https\""
    ) = OmPluginManifest.parse(
        """
        {"format": "omplugin", "schemaVersion": 1, "id": "org.test.ai", "name": "AI", "version": "1.0.0",
         "permissions": [$permissions], "tool": $tool,
         "description": "Hello", "translations": {"es": {"description": "Hola"}, "id": {"description": "Halo"}},
         "settings": [{"key": "model", "title": "Model", "optionsCommand": "ai models"}],
         "actions": [{"id": "open", "type": "folder_action", "title": "Open",
                      "runner": {"kind": "terminal_command", "commandTemplate": "ai {setting.model} {path}"}}]}
        """.trimIndent()
    )

    @Test
    fun aToolSurvivesTheIndex() {
        val original = manifest()
        OmPackageSecurity.validatePluginManifest(original)
        val again = OmPluginManifest.parse(original.toJson().toString())
        assertEquals(original, again)
        assertEquals("/root/.ai/bin/ai", again.tool!!.commands["ai"])
        assertTrue(again.isConfigurable)
    }

    @Test
    fun theCreditIsKeptAndOnlyLinksToTheWeb() {
        fun credit(url: String) = OmCredit.fromJson(
            JSONObject("""{"name": "NetVex", "author": "drag-team", "license": "Apache-2.0", "url": "$url"}""")
        )
        val good = credit("https://github.com/drag-team/netvex-go")!!
        assertTrue(good.isGitHub)
        val original = manifest().copy(credit = good)
        assertEquals(original, OmPluginManifest.parse(original.toJson().toString()))
        assertFalse(credit("https://github.com.example.org/netvex")!!.isGitHub)
        for (url in listOf("", "http://github.com/a/b", "intent://x", "file:///sdcard/x", "https://a@github.com/b")) {
            assertNull(url, credit(url))
        }
        assertNull(OmCredit.fromJson(null))
        assertNull(manifest().credit)
    }

    @Test
    fun anUpdateIsOnlyAnotherVersion() {
        assertTrue(OmTools.isSameVersion("1.0.2", "1.0.2"))
        assertTrue(OmTools.isSameVersion("1.0.2", "1.0.2.1"))
        assertFalse(OmTools.isSameVersion("1.0.2", "1.0.20"))
        assertFalse(OmTools.isSameVersion("1.0.2", "1.0.3"))
        assertFalse(OmTools.isSameVersion("", "1.0.3"))
    }

    @Test
    fun onlyTheProgramsBeingRemovedAreEnded() {
        val root = "/data/user/0/com.y.om/no_backup/om-linux"
        fun line(path: String) = "7f00-7f10 r-xp 00000000 fd:00 123 /data/data/com.y.om/no_backup/om-linux$path"
        val opencode = listOf(File("$root/rootfs/root/.opencode"))
        assertTrue(OmLinux.usesAny("0-1 r-xp 0 0:0 0\n" + line("/rootfs/root/.opencode/bin/opencode"), opencode))
        assertTrue(OmLinux.usesAny(line("/rootfs/root/.opencode (deleted)"), opencode))
        assertFalse(OmLinux.usesAny(line("/rootfs/root/.opencode2/bin/x"), opencode))
        assertFalse(OmLinux.usesAny(line("/rootfs/root/.local/bin/uv"), opencode))
        assertTrue(OmLinux.usesAny(line("/rootfs/root/.local/bin/uv"), listOf(File(root))))
        assertFalse(OmLinux.usesAny("7f00-7f10 r-xp 0 fd:00 1 /data/app/com.y.om/lib/libom_box.so", listOf(File(root))))
    }

    @Test
    fun aToolCannotLeaveItsPlace() {
        fun refuse(change: (String) -> String, permissions: String = "\"terminal.exec\", \"network.https\"") {
            val changed = change(TOOL)
            val e = runCatching { OmPackageSecurity.validatePluginManifest(manifest(changed, permissions)) }.exceptionOrNull()
            assertTrue("$changed: $e", e is OmSecurityException || e is OmFormatException)
        }
        refuse({ it.replace("/root/.ai\"", "/root/../sdcard\"") })
        refuse({ it.replace("/root/.ai\"", "/root/\"") })
        refuse({ it.replace("/root/.ai\"", "/etc\"") })
        refuse({ it.replace("{\"ai\":", "{\"su\":") })
        refuse({ it.replace("{\"ai\":", "{\"../ai\":") })
        refuse({ it.replace("\"bash\"", "\"bash; reboot\"") })
        refuse({ it.replace("\"AI_X\"", "\"LD_PRELOAD\"") })
        refuse({ it.replace("\"linux\"", "\"windows\"") })
        refuse({ it }, "\"terminal.exec\"")
    }

    @Test
    fun aToolWithItsOwnScreenOnlyHasTheNetwork() {
        fun check(permissions: String, actions: String = "", ui: String = "proxy_check", runtime: String = "android") = runCatching {
            OmPackageSecurity.validatePluginManifest(
                OmPluginManifest.parse(
                    """{"format": "omplugin", "schemaVersion": 1, "id": "org.test.net", "name": "Net", "version": "1.0.0",
                        "permissions": [$permissions], "actions": [$actions], "tool": {"runtime": "$runtime", "ui": "$ui",
                        "commands": {"net": "net"}, "abis": ["arm64-v8a"], "release": "https://example.com/{abi}.json"}}"""
                )
            )
        }.isSuccess
        assertTrue(check("\"network.https\""))
        assertFalse(check("\"network.https\", \"terminal.exec\""))
        assertFalse(check("\"network.https\", \"file.read\""))
        assertFalse(check(""))
        assertFalse(check("\"network.https\"", ui = "other"))
        assertFalse(check("\"network.https\"", runtime = "linux"))
        assertFalse(
            check(
                "\"network.https\"",
                """{"id": "a", "type": "file_action", "title": "A", "runner": {"kind": "open_url", "urlTemplate": "https://a.b/"}}"""
            )
        )
    }

    @Test
    fun aFolderIsItsOwnWorkingFolder() {
        val action = manifest().actions.single()
        val (command, cwd) = OmActionExecutor.buildTerminalInvocation(action, "/sdcard/My app/", mapOf("model" to "a/b"))
        assertEquals("/sdcard/My app", cwd)
        assertEquals("ai 'a/b' '/sdcard/My app/'", command)
    }

    @Test
    fun androidProgramsGoThroughTheLinker() {
        val tool = manifest(
            """{"runtime": "android", "commands": {"agy": "antigravity"}, "abis": ["arm64-v8a"],
                "release": "https://example.com/release.json", "env": {"AI_X": "true"}}"""
        ).also { OmPackageSecurity.validatePluginManifest(it) }.tool!!
        val dir = File("/data/om")
        assertEquals(
            "runtime=android\nexec=/system/bin/linker64\narg=/data/om/antigravity\nenv=AI_X=true\n",
            OmTools.definition(tool, "antigravity", dir, 35, "org.test.ai")
        )
        assertEquals(
            "runtime=android\nexec=/data/om/antigravity\nenv=AI_X=true\n", OmTools.definition(tool, "antigravity", dir, 28, "org.test.ai")
        )
        assertEquals(
            "runtime=linux\nexec=/root/.ai/bin/ai\nenv=AI_X=1\n",
            OmTools.definition(manifest().tool!!, "/root/.ai/bin/ai", dir, 35, "org.test.ai")
        )
    }

    private fun system(
        tool: String = SYSTEM,
        settings: String = """{"key": "all_storage", "title": "Storage", "type": "bool", "defaultValue": "false"}"""
    ) = OmPluginManifest.parse(
        """{"format": "omplugin", "schemaVersion": 1, "id": "org.test.ubuntu", "name": "Ubuntu", "version": "1.0.0",
            "permissions": ["terminal.exec", "network.https"], "tool": $tool, "settings": [$settings],
            "actions": [{"id": "open", "type": "folder_action", "title": "Open",
                         "runner": {"kind": "terminal_command", "commandTemplate": "ubuntu"}}]}"""
    )

    /** 3.8.12: another Linux, which only sees its folder. */
    @Test
    fun aSystemRunsInItsOwnPlace() {
        val original = system().also { OmPackageSecurity.validatePluginManifest(it) }
        assertEquals(original, OmPluginManifest.parse(original.toJson().toString()))
        assertEquals(
            "runtime=linux\nsystem=org.test.ubuntu\nfolder=ubuntu-plugin\nexec=/usr/local/bin/ubuntu\n",
            OmTools.definition(original.tool!!, "/usr/local/bin/ubuntu", File("/data/om"), 35, original.id)
        )
    }

    @Test
    fun aSystemCannotReachTheStorageOnItsOwn() {
        fun isRefused(manifest: () -> OmPluginManifest): Boolean {
            val e = runCatching { OmPackageSecurity.validatePluginManifest(manifest()) }.exceptionOrNull()
            return e is OmSecurityException || e is OmFormatException
        }
        // The user must be able to change it, and it starts off.
        assertTrue(isRefused { system(settings = "") })
        assertTrue(isRefused { system(settings = """{"key": "all_storage", "title": "S", "type": "bool", "defaultValue": "true"}""") })
        assertTrue(isRefused { system(settings = """{"key": "all_storage", "title": "S", "type": "string"}""") })
        for ((from, to) in listOf(
            "ubuntu-plugin" to "..", "ubuntu-plugin" to "a/../../DCIM", "ubuntu-plugin" to "",
            "https://" to "http://", "0123456789abcdef" to "xyz", "\"arm64-v8a\"]" to "\"arm64-v8a\", \"x86_64\"]"
        )) {
            assertTrue("$from -> $to", SYSTEM.contains(from) && isRefused { system(SYSTEM.replace(from, to)) })
        }
        // And only a system has them.
        assertTrue(isRefused { system(SYSTEM.replace("\"system\"", "\"linux\"")) })
    }

    @Test
    fun olderVersionsDoNotSeeTheTools() {
        fun item(id: String) = """{"format": "omplugin", "id": "$id", "name": "$id", "version": "1.0.0",
            "downloadUrl": "https://example.com/$id.omplugin", "abis": ["arm64-v8a"]}"""
        val registry = OmRegistry.parse("""{"schemaVersion": 1, "items": [${item("org.a.a")}], "tools": [${item("org.b.b")}, 3]}""")
        assertEquals(listOf("org.a.a", "org.b.b"), registry.items.map { it.id })
        assertEquals(1, registry.skippedItems)
        assertEquals(listOf("arm64-v8a"), registry.items[1].abis)
    }

    @Test
    fun pluginsForALaterVersionAreNotOffered() {
        val text = """{"schemaVersion": 1, "items": [], "tools": [{"format": "omplugin", "id": "org.a.a", "name": "A",
            "version": "1.0.0", "downloadUrl": "https://example.com/a.omplugin", "minVersionCode": 300}]}"""
        assertEquals(0, OmRegistry.parse(text, 299).run { items.size + skippedItems })
        assertEquals(1, OmRegistry.parse(text, 300).items.size)
    }

    @Test
    fun descriptionsInTheLanguageOfThePhone() {
        val texts = manifest().translations
        assertEquals("Hola", texts.textFor("description", Locale("es", "MX")))
        assertEquals("Halo", texts.textFor("description", Locale("in")))
        assertNull(texts.textFor("description", Locale.FRENCH))
    }

    @Test
    fun readsTheOutputOfInstallers() {
        assertEquals("Downloading 42%", OmLinux.cleanLine("\u001B[2K\u001B[38;5;214mDownloading 42%\u001B[0m "))
        assertEquals(42, OmTools.percentOf("■■■■ 42%"))
        assertEquals(12, OmTools.percentOf("######    12.3%"))
        assertEquals(-1, OmTools.percentOf("Installing"))
        assertEquals("1.6.4", OmTools.versionOf("E1224 02:03:34.762692 notice\n1.6.4\n"))
        assertEquals("2.1.358", OmTools.versionOf("2.1.358 (Claude Code)"))
    }

    @Test
    fun theCatalogSaysTheWeightOfTheProgram() {
        fun item(sizes: String) = OmRegistry.parse(
            """{"schemaVersion": 1, "items": [], "tools": [{"format": "omplugin", "id": "org.a.b", "name": "A", "version": "1.0.0",
            "downloadUrl": "https://example.com/a.omplugin", "sizeBytes": 7583, "runtime": "linux", "programSizes": $sizes}]}"""
        ).items.single()
        val good = item("""{"arm64-v8a": {"downloadBytes": 130529652, "installedBytes": 352870066}}""")
        assertEquals(OmProgramSize(130_529_652, 352_870_066), good.programSizes["arm64-v8a"])
        assertEquals(good, OmRegistryItem.fromJson(good.toJson()))
        assertEquals(
            OmProgramSize(144_619_453, 379_533_032),
            good.programSizes.getValue("arm64-v8a") + OmLinux.baseSize("arm64-v8a")
        )
        // An older or broken catalog: nothing is said instead of something false.
        for (sizes in listOf("null", "7", """{"arm64-v8a": 3}""", """{"arm64-v8a": {"downloadBytes": 0, "installedBytes": 5}}""")) {
            assertTrue(sizes, item(sizes).programSizes.isEmpty())
        }
    }

    @Test
    fun onlyPackageNamesReachTheShell() {
        for (name in listOf("requests", "requests[socks]", "numpy==2.1.0", "flask>=3", "ruamel.yaml")) {
            assertTrue(name, OmToolUi.PACKAGE.matches(name))
        }
        for (name in listOf("-r", "a;b", "a'b", "\$(x)", "../a", "a b", "git+https://x")) {
            assertFalse(name, OmToolUi.PACKAGE.matches(name))
        }
    }

    /** 3.8.20: actions that ask for something first, and texts in the language of the phone. */
    @Test
    fun anActionAsksForItsInputs() {
        fun convert(command: String, inputs: String, key: String = "setting.quality") = OmPluginManifest.parse(
            """
            {"format": "omplugin", "schemaVersion": 1, "id": "org.test.ff", "name": "FF", "version": "1.0.0",
             "permissions": ["terminal.exec", "network.https"], "tool": $TOOL,
             "translations": {"es": {"action.convert": "Convertir", "$key": "Calidad"}},
             "actions": [{"id": "convert", "type": "file_action", "title": "Convert", "extensions": ["mp4"], "menuOnly": true,
                          "inputs": $inputs, "runner": {"kind": "terminal_command", "commandTemplate": "$command"}}]}
            """.trimIndent()
        )
        val quality = """[{"key": "quality", "title": "Quality", "type": "select", "options": ["high", "low"], "defaultValue": "high"},
            {"key": "link", "title": "Link", "type": "link"}]"""
        val manifest = convert("ai convert {input.quality} {path} {input.link}", quality)
        OmPackageSecurity.validatePluginManifest(manifest)
        assertEquals(manifest, OmPluginManifest.parse(manifest.toJson().toString()))
        assertTrue(manifest.actions.single().isMenuOnly)
        assertTrue(OmToolUi.isOnlyForFiles(manifest))
        val (command, _) = OmActionExecutor.buildTerminalInvocation(
            manifest.actions.single(), "/sdcard/a b.mp4", emptyMap(), mapOf("quality" to "low", "link" to "https://x.y/?a=1&b=\$(reboot)")
        )
        assertTrue(command, "'https://x.y/?a=1&b=\$(reboot)'" in command)
        assertTrue(command, "low" in command)
        for (bad in listOf(
            """[{"key": "a", "title": "A", "type": "folder"}]""", """[{"key": "a", "title": "A", "type": "select"}]""",
            """[{"key": "A b", "title": "A"}]""", """[{"key": "a", "title": "A"}, {"key": "a", "title": "B"}]"""
        )) {
            assertTrue(bad, runCatching { OmPackageSecurity.validatePluginManifest(convert("ai {path}", bad)) }.isFailure)
        }
    }

    @Test
    fun aScreenOfTheAppNeedsItsProgram() {
        fun check(ui: String, runtime: String, command: String, program: String) = runCatching {
            val source = if (runtime == "android") "\"release\": \"https://a.b/{abi}.json\"" else "\"install\": \"true\""
            val permissions = if (ui == "voices") "\"network.https\"" else "\"terminal.exec\", \"network.https\""
            OmPackageSecurity.validatePluginManifest(OmPluginManifest.parse(
                """{"format": "omplugin", "schemaVersion": 1, "id": "org.test.ui", "name": "UI", "version": "1.0.0",
                    "permissions": [$permissions], "actions": [],
                    "tool": {"runtime": "$runtime", "ui": "$ui", "abis": ["arm64-v8a"], $source, "commands": {"$command": "$program"}}}"""
            ))
        }.isSuccess
        assertTrue(check("cloud", "linux", "rclone", "/usr/bin/rclone"))
        assertTrue(check("voices", "android", "om-voices", "libsherpa-onnx-jni.so"))
        assertFalse(check("cloud", "linux", "other", "/usr/bin/rclone"))
        assertFalse(check("voices", "android", "om-voices", "libother.so"))
        assertFalse(check("voices", "linux", "om-voices", "/usr/lib/libsherpa-onnx-jni.so"))
        assertFalse(check("other", "linux", "rclone", "/usr/bin/rclone"))
    }

    @Test
    fun onlyFilesOfTheStorageAreOpened() {
        val storage = java.nio.file.Files.createTempDirectory("storage").toFile().canonicalFile
        val outside = File.createTempFile("private", ".txt")
        try {
            val result = File(storage, "a b.pdf").apply { writeText("x") }
            File(storage, "app.APK").writeText("x")
            java.nio.file.Files.createSymbolicLink(File(storage, "link.txt").toPath(), outside.toPath())
            assertEquals(result, OmLinuxLinks.sharedFile(result.path, storage.path))
            assertEquals(result, OmLinuxLinks.sharedFile("/sdcard/a b.pdf", storage.path))
            assertEquals(storage, OmLinuxLinks.sharedFile("/sdcard", storage.path))
            for (bad in listOf(
                outside.path, "$storage/../${outside.name}", "$storage/app.APK", "$storage/link.txt", "$storage/missing", "a b.pdf", "/sdcardx"
            )) {
                assertNull(bad, OmLinuxLinks.sharedFile(bad, storage.path))
            }
        } finally {
            storage.deleteRecursively()
            outside.delete()
        }
    }

    @Test
    fun findsTheProcessToEnd() {
        assertEquals(1234, OmLinux.pidOf("Process[pid=1234, hasExited=false]"))
        assertEquals(77, OmLinux.pidOf("Process[pid=77]"))
        assertNull(OmLinux.pidOf("java.lang.Process@1f2e"))
        assertNull(OmLinux.pidOf("Process[pid=-1]"))
    }

    @Test
    fun onlyWebAddressesReachTheBrowser() {
        assertTrue(OmLinuxLinks.isWebAddress("https://a.b/c?d=e"))
        for (url in listOf("intent://x", "file:///sdcard/x", "https://a b", "content://x")) {
            assertFalse(url, OmLinuxLinks.isWebAddress(url))
        }
    }

    private companion object {
        const val TOOL = """{"runtime": "linux", "commands": {"ai": "/root/.ai/bin/ai"}, "abis": ["arm64-v8a"],
            "packages": ["bash"], "install": "curl -fsSL https://example.com/install | bash", "files": ["/root/.ai"],
            "version": "ai --version", "env": {"AI_X": "1"}}"""
        val SYSTEM = """{"runtime": "system", "commands": {"ubuntu": "/usr/local/bin/ubuntu"}, "abis": ["arm64-v8a"],
            "images": {"arm64-v8a": {"url": "https://example.com/base.tar.gz", "sha256": "${"0123456789abcdef".repeat(4)}"}},
            "folder": "ubuntu-plugin", "install": "true"}"""
    }
}
