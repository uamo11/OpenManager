/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/** The package, manifest or registry does not follow the schema. */
class OmFormatException(message: String) : Exception(message)

const val OM_SCHEMA_VERSION = 1
const val OM_FORMAT_PLUGIN = "omplugin"
const val OM_FORMAT_THEME = "omtheme"

object OmPermission {
    const val TERMINAL_EXEC = "terminal.exec"
    const val FILE_READ = "file.read"
    const val EDITOR_SELECTION = "editor.selection"
    const val NETWORK_HTTPS = "network.https"
    const val CLIPBOARD_WRITE = "clipboard.write"

    val ALL = setOf(TERMINAL_EXEC, FILE_READ, EDITOR_SELECTION, NETWORK_HTTPS, CLIPBOARD_WRITE)
}

object OmActionType {
    const val FILE_ACTION = "file_action"
    const val EDITOR_SELECTION = "editor_selection"
    /** On a folder: `{path}` and `{dir}` are the folder itself. */
    const val FOLDER_ACTION = "folder_action"

    val ALL = setOf(FILE_ACTION, EDITOR_SELECTION, FOLDER_ACTION)
}

object OmRunnerKind {
    const val TERMINAL_COMMAND = "terminal_command"
    const val HTTP_TRANSLATE = "http_translate"
    const val COPY_TRANSFORMED = "copy_transformed"
    const val OPEN_URL = "open_url"

    val ALL = setOf(TERMINAL_COMMAND, HTTP_TRANSLATE, COPY_TRANSFORMED, OPEN_URL)
}

object OmThemeMode {
    const val DARK = "dark"
    const val LIGHT = "light"
    const val AMOLED = "amoled"
    const val ANY = "any"

    val ALL = setOf(DARK, LIGHT, AMOLED, ANY)
}

data class OmRunner(
    val kind: String,
    val commandTemplate: String? = null,
    val cwd: String? = null,
    val endpoint: String? = null,
    val defaultTargetLang: String? = null,
    val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    val transform: String? = null,
    val urlTemplate: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        // JSONObject.put(name, null) removes the key, so absent options stay absent.
        put("commandTemplate", commandTemplate)
        put("cwd", cwd)
        put("endpoint", endpoint)
        put("defaultTargetLang", defaultTargetLang)
        put("timeoutMs", timeoutMs)
        put("transform", transform)
        put("urlTemplate", urlTemplate)
    }

    companion object {
        const val MIN_TIMEOUT_MS = 1_000
        const val MAX_TIMEOUT_MS = 10_000
        const val DEFAULT_TIMEOUT_MS = 5_000

        fun fromJson(json: JSONObject) = OmRunner(
            kind = json.requireString("kind"),
            commandTemplate = json.stringOrNull("commandTemplate"),
            cwd = json.stringOrNull("cwd"),
            endpoint = json.stringOrNull("endpoint"),
            defaultTargetLang = json.stringOrNull("defaultTargetLang"),
            timeoutMs = (json.longOrNull("timeoutMs") ?: DEFAULT_TIMEOUT_MS.toLong())
                .coerceIn(MIN_TIMEOUT_MS.toLong(), MAX_TIMEOUT_MS.toLong()).toInt(),
            transform = json.stringOrNull("transform"),
            urlTemplate = json.stringOrNull("urlTemplate")
        )
    }
}

data class OmPluginAction(
    val id: String,
    val type: String,
    val title: String,
    /** Lowercase, without the dot. Empty (or `"*"`) means any file. */
    val extensions: List<String> = emptyList(),
    val icon: String = "",
    val runner: OmRunner,
    /** Asked in a dialog before each run: `{input.key}` in the command. */
    val inputs: List<OmPluginSetting> = emptyList(),
    /** Only in the menu of a long press: a tap opens the file as always. */
    val isMenuOnly: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("title", title)
        put("extensions", JSONArray(extensions))
        put("icon", icon)
        if (inputs.isNotEmpty()) put("inputs", JSONArray().apply { inputs.forEach { put(it.toJson()) } })
        if (isMenuOnly) put("menuOnly", true)
        put("runner", runner.toJson())
    }

    companion object {
        fun fromJson(json: JSONObject) = OmPluginAction(
            id = json.requireString("id"),
            type = json.requireString("type"),
            title = json.requireString("title"),
            extensions = json.stringList("extensions"),
            icon = json.stringOrNull("icon").orEmpty(),
            runner = OmRunner.fromJson(
                json.opt("runner") as? JSONObject ?: throw OmFormatException("Missing \"runner\"")
            ),
            inputs = json.objectList("inputs").map { OmPluginSetting.fromJson(it) },
            isMenuOnly = json.optBoolean("menuOnly", false)
        )
    }
}

object OmSettingType {
    const val STRING = "string"
    const val BOOL = "bool"
    const val SELECT = "select"
    const val INT = "int"
    /** A folder of the phone, chosen with the app's own picker. Empty: the one open in the panel. */
    const val FOLDER = "folder"
    /** Of the inputs of an action: a web address, already filled in if one was copied. */
    const val LINK = "link"
    /** Of the inputs of an action: a file of the phone, chosen with the app's own picker. */
    const val FILE = "file"

    val ALL = setOf(STRING, BOOL, SELECT, INT, FOLDER)
    val INPUTS = setOf(STRING, BOOL, SELECT, INT, LINK, FILE)
}

data class OmPluginSetting(
    val key: String,
    val title: String,
    val type: String = OmSettingType.STRING,
    val defaultValue: String = "",
    val options: List<String> = emptyList(),
    val description: String = "",
    /** Of a plugin with a [OmTool]: a command that prints one value per line, offered as a list. */
    val optionsCommand: String = "",
    /** The [OmTool] is installed again when it changes; its script gets it as `$SETTING_KEY`. */
    val reinstall: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("title", title)
        put("type", type)
        put("defaultValue", defaultValue)
        if (options.isNotEmpty()) put("options", JSONArray(options))
        if (description.isNotEmpty()) put("description", description)
        if (optionsCommand.isNotEmpty()) put("optionsCommand", optionsCommand)
        if (reinstall) put("reinstall", true)
    }

    companion object {
        fun fromJson(json: JSONObject) = OmPluginSetting(
            key = json.requireString("key"),
            title = json.requireString("title"),
            type = json.stringOrNull("type") ?: OmSettingType.STRING,
            defaultValue = json.stringOrNull("defaultValue").orEmpty(),
            options = json.stringList("options"),
            description = json.stringOrNull("description").orEmpty(),
            optionsCommand = json.stringOrNull("optionsCommand").orEmpty(),
            reinstall = json.optBoolean("reinstall", false)
        )
    }
}

/** Measured by installing it, not an estimate; without Alpine, which several programs share. */
data class OmProgramSize(val downloadBytes: Long, val installedBytes: Long) {
    operator fun plus(other: OmProgramSize) =
        OmProgramSize(downloadBytes + other.downloadBytes, installedBytes + other.installedBytes)

    companion object {
        /** By phone, as Android names them (`arm64-v8a`). */
        fun mapFromJson(json: JSONObject?): Map<String, OmProgramSize> = buildMap {
            for (abi in json?.keys() ?: return@buildMap) {
                val size = json.opt(abi) as? JSONObject ?: continue
                val download = size.longOrNull("downloadBytes") ?: continue
                val installed = size.longOrNull("installedBytes") ?: continue
                if (download > 0 && installed > 0) put(abi, OmProgramSize(download, installed))
            }
        }

        fun mapToJson(sizes: Map<String, OmProgramSize>) = JSONObject().apply {
            for ((abi, size) in sizes) {
                put(abi, JSONObject().put("downloadBytes", size.downloadBytes).put("installedBytes", size.installedBytes))
            }
        }
    }
}

/**
 * A program that the plugin installs from its official site and that becomes a command of the
 * terminal. See [me.zhanghai.android.files.linux.OmLinux] for how it runs without root.
 */
data class OmTool(
    /**
     * [LINUX]: inside the app's Alpine. [SYSTEM]: another Linux of its own, from [images], which only
     * sees its [folder] of the storage. [ANDROID]: a program built for Android, run directly.
     */
    val runtime: String,
    /** Names in the terminal and the program of each: absolute in Linux, or a name in its folder. */
    val commands: Map<String, String>,
    /** The phones it works on, as Android names them (`arm64-v8a`). */
    val abis: List<String>,
    /** Roughly what will be downloaded, for when the catalog does not have [OmRegistryItem.programSizes]. */
    val downloadMb: Int = 0,
    /** [LINUX]: Alpine packages it needs. */
    val packages: List<String> = emptyList(),
    /** [LINUX] and [SYSTEM]: the shell script that installs it, and updates it when run again. */
    val install: String = "",
    /** [LINUX]: what to delete when it is removed. */
    val files: List<String> = emptyList(),
    /** [ANDROID]: a JSON with the `version`, `url` and `sha512`. `{abi}` is the phone's one of [abis]. */
    val release: String = "",
    /** The command that prints the version. */
    val version: String = "",
    val env: Map<String, String> = emptyMap(),
    /** `uv`: the settings also manage Python packages. */
    val packageManager: String = "",
    /**
     * A screen of the app instead of the terminal: `cloud`, `voices` or `proxy_check`. The program
     * of the last one can only open connections: see native/om-box, applets/netbox.rs.
     */
    val ui: String = "",
    /** [SYSTEM]: the file system of each of [abis], a .tar.gz from its official site. */
    val images: Map<String, OmSystemImage> = emptyMap(),
    /** [SYSTEM]: the name of its folder in OM2, the only one it sees unless the user lets it. */
    val folder: String = ""
) {
    val isAndroid: Boolean get() = runtime == ANDROID

    val isSystem: Boolean get() = runtime == SYSTEM

    /** Not a command of the terminal: only its screen uses it. */
    val isLocked: Boolean get() = ui == UI_PROXY_CHECK || ui == UI_VOICES

    fun toJson(): JSONObject = JSONObject().apply {
        put("runtime", runtime)
        put("commands", JSONObject(commands))
        put("abis", JSONArray(abis))
        put("downloadMb", downloadMb)
        if (packages.isNotEmpty()) put("packages", JSONArray(packages))
        if (install.isNotEmpty()) put("install", install)
        if (files.isNotEmpty()) put("files", JSONArray(files))
        if (release.isNotEmpty()) put("release", release)
        if (version.isNotEmpty()) put("version", version)
        if (env.isNotEmpty()) put("env", JSONObject(env))
        if (packageManager.isNotEmpty()) put("packageManager", packageManager)
        if (ui.isNotEmpty()) put("ui", ui)
        if (images.isNotEmpty()) {
            put("images", JSONObject().apply { images.forEach { (abi, image) -> put(abi, image.toJson()) } })
        }
        if (folder.isNotEmpty()) put("folder", folder)
    }

    companion object {
        const val LINUX = "linux"
        const val SYSTEM = "system"
        const val ANDROID = "android"
        const val PACKAGE_MANAGER_UV = "uv"
        const val UI_PROXY_CHECK = "proxy_check"
        const val UI_CLOUD = "cloud"
        const val UI_VOICES = "voices"

        fun fromJson(json: JSONObject) = OmTool(
            runtime = json.requireString("runtime"),
            commands = json.stringMap("commands"),
            abis = json.stringList("abis"),
            downloadMb = (json.longOrNull("downloadMb") ?: 0L).coerceIn(0L, 100_000L).toInt(),
            packages = json.stringList("packages"),
            install = json.stringOrNull("install").orEmpty(),
            files = json.stringList("files"),
            release = json.stringOrNull("release").orEmpty(),
            version = json.stringOrNull("version").orEmpty(),
            env = json.stringMap("env"),
            packageManager = json.stringOrNull("packageManager").orEmpty(),
            ui = json.stringOrNull("ui").orEmpty(),
            images = (json.opt("images") as? JSONObject)?.let { images ->
                images.keys().asSequence().toList().associateWith { abi ->
                    OmSystemImage.fromJson(images.opt(abi) as? JSONObject ?: throw OmFormatException("Invalid image of $abi"))
                }
            }.orEmpty(),
            folder = json.stringOrNull("folder").orEmpty()
        )
    }
}

/** The file system of a [OmTool.SYSTEM], and the checksum it must have. */
data class OmSystemImage(val url: String, val sha256: String) {
    fun toJson(): JSONObject = JSONObject().put("url", url).put("sha256", sha256)

    companion object {
        fun fromJson(json: JSONObject) = OmSystemImage(json.requireString("url"), json.requireString("sha256"))
    }
}

/** Whose work the plugin is made with, when that is not its author: shown with a link to it. */
data class OmCredit(
    val name: String,
    val author: String,
    val url: String,
    val license: String = ""
) {
    val isGitHub: Boolean get() = url.startsWith("https://github.com/")

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("author", author)
        put("url", url)
        if (license.isNotEmpty()) put("license", license)
    }

    companion object {
        /** Null without one, and also if it is not valid: a plugin works the same without it. */
        fun fromJson(json: JSONObject?): OmCredit? {
            fun text(key: String) = json?.stringOrNull(key).orEmpty().trim()
                .takeIf { it.length <= 60 && it.none { char -> char.isISOControl() } }.orEmpty()
            val credit = OmCredit(text("name"), text("author"), json?.stringOrNull("url").orEmpty(), text("license"))
            return credit.takeIf {
                it.name.isNotEmpty() && it.author.isNotEmpty() && OmPackageSecurity.isSafeHttpsUrl(it.url)
            }
        }
    }
}

/**
 * Texts of the plugin in other languages: `{"es": {"description": "..."}}`. Also `action.ID`,
 * `setting.KEY`, `setting.KEY.description` and `option.KEY.VALUE`; an input of an action is a setting.
 */
internal fun JSONObject.localizedTexts(): Map<String, Map<String, String>> {
    val json = opt("translations") as? JSONObject ?: return emptyMap()
    val result = LinkedHashMap<String, Map<String, String>>()
    for (language in json.keys()) {
        if (json.opt(language) is JSONObject) result[language] = json.stringMap(language)
    }
    return result
}

internal fun Map<String, Map<String, String>>.toTranslationsJson(): JSONObject =
    JSONObject().also { root -> forEach { (language, texts) -> root.put(language, JSONObject(texts)) } }

/** [key] in the phone's language ("pt-BR", then "pt"), or null. */
internal fun Map<String, Map<String, String>>.textFor(key: String, locale: Locale = Locale.getDefault()): String? =
    if (isEmpty()) null else get(locale.toLanguageTag())?.get(key) ?: entries.firstOrNull { (language, texts) ->
        // Locale knows that "in" and "id" are the same language.
        Locale(language.substringBefore('-')).language == locale.language && key in texts
    }?.value?.get(key)

data class OmPluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val permissions: List<String>,
    val actions: List<OmPluginAction>,
    val format: String = OM_FORMAT_PLUGIN,
    val schemaVersion: Int = OM_SCHEMA_VERSION,
    val category: String = "",
    val icon: String = "",
    val screenshots: List<String> = emptyList(),
    val settings: List<OmPluginSetting> = emptyList(),
    val tool: OmTool? = null,
    val translations: Map<String, Map<String, String>> = emptyMap(),
    val credit: OmCredit? = null,
    /** Code that the app itself runs, which it must know: see [OmPluginCode]. */
    val code: String = ""
) {
    val localizedDescription: String get() = translations.textFor("description") ?: description

    /** It translates, so the user can set an own service for it: see [OmTranslateApi]. */
    val isTranslator: Boolean get() = actions.any { it.runner.kind == OmRunnerKind.HTTP_TRANSLATE }

    val isConfigurable: Boolean get() = settings.isNotEmpty() || isTranslator || tool != null

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", format)
        put("schemaVersion", schemaVersion)
        put("id", id)
        put("name", name)
        put("version", version)
        put("author", author)
        put("description", description)
        put("permissions", JSONArray(permissions))
        put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })
        if (category.isNotEmpty()) put("category", category)
        if (icon.isNotEmpty()) put("icon", icon)
        if (screenshots.isNotEmpty()) put("screenshots", JSONArray(screenshots))
        if (settings.isNotEmpty()) put("settings", JSONArray().apply { settings.forEach { put(it.toJson()) } })
        tool?.let { put("tool", it.toJson()) }
        if (translations.isNotEmpty()) put("translations", translations.toTranslationsJson())
        credit?.let { put("credit", it.toJson()) }
        if (code.isNotEmpty()) put("code", code)
    }

    companion object {
        /** Reads the fields only: [OmPackageSecurity.validatePluginManifest] decides if they are allowed. */
        fun fromJson(json: JSONObject) = OmPluginManifest(
            id = json.requireString("id"),
            name = json.requireString("name"),
            version = json.requireString("version"),
            author = json.stringOrNull("author").orEmpty(),
            description = json.stringOrNull("description").orEmpty(),
            permissions = json.stringList("permissions"),
            actions = json.objectList("actions").map { OmPluginAction.fromJson(it) },
            format = json.requireString("format"),
            schemaVersion = json.requireInt("schemaVersion"),
            category = json.stringOrNull("category").orEmpty(),
            icon = json.stringOrNull("icon").orEmpty(),
            screenshots = json.stringList("screenshots"),
            settings = json.objectList("settings").map { OmPluginSetting.fromJson(it) },
            tool = (json.opt("tool") as? JSONObject)?.let { OmTool.fromJson(it) },
            translations = json.localizedTexts(),
            credit = OmCredit.fromJson(json.opt("credit") as? JSONObject),
            code = json.stringOrNull("code").orEmpty()
        )

        fun parse(text: String): OmPluginManifest = fromJson(OmJson.parseObject(text))
    }
}

/** Overrides of [OpenManagerPalette]; `null` keeps the built-in color. Names are the manifest's tokens. */
data class OmThemeColors(
    val accent: Int? = null,
    val toolbarBg: Int? = null,
    val appBarBg: Int? = null,
    val activePanelBg: Int? = null,
    val inactivePanelBg: Int? = null,
    val paneDivider: Int? = null,
    val bottomBarBg: Int? = null,
    val drawerBg: Int? = null,
    val drawerHeaderBg: Int? = null,
    val drawerCircleBg: Int? = null,
    val dialogBg: Int? = null,
    val cardBg: Int? = null,
    val screenBg: Int? = null,
    val textPrimary: Int? = null,
    val filePrimaryText: Int? = null,
    val textSecondary: Int? = null,
    val iconTint: Int? = null,
    val drawerIconTint: Int? = null,
    val dividerLineColor: Int? = null
) {
    fun applyTo(palette: OpenManagerPalette): OpenManagerPalette = palette.copy(
        // Dark status bar icons follow the toolbar behind them.
        isLightStatusBar = toolbarBg?.let { isLight(it) } ?: palette.isLightStatusBar,
        accentColor = accent ?: palette.accentColor,
        toolbarBg = toolbarBg ?: palette.toolbarBg,
        appBarBg = appBarBg ?: palette.appBarBg,
        activePanelBg = activePanelBg ?: palette.activePanelBg,
        inactivePanelBg = inactivePanelBg ?: palette.inactivePanelBg,
        paneDivider = paneDivider ?: palette.paneDivider,
        bottomBarBg = bottomBarBg ?: palette.bottomBarBg,
        drawerBg = drawerBg ?: palette.drawerBg,
        drawerHeaderBg = drawerHeaderBg ?: palette.drawerHeaderBg,
        drawerCircleBg = drawerCircleBg ?: palette.drawerCircleBg,
        dialogBg = dialogBg ?: palette.dialogBg,
        cardBg = cardBg ?: palette.cardBg,
        screenBg = screenBg ?: palette.screenBg,
        textPrimary = textPrimary ?: palette.textPrimary,
        filePrimaryText = filePrimaryText ?: palette.filePrimaryText,
        textSecondary = textSecondary ?: palette.textSecondary,
        iconTint = iconTint ?: palette.iconTint,
        drawerIconTint = drawerIconTint ?: palette.drawerIconTint,
        dividerLineColor = dividerLineColor ?: palette.dividerLineColor
    )

    /**
     * [applyTo] for a theme made for [mode]. A dark theme on a light app starts from the built-in
     * dark palette, so the tokens it leaves out do not end up as dark text on its dark background.
     */
    fun applyTo(palette: OpenManagerPalette, mode: String): OpenManagerPalette {
        val base = when (mode) {
            OmThemeMode.DARK ->
                if (palette.isDark && !palette.isAmoled) palette else OpenManagerPalette.compute(true, false, palette.accentColor)
            OmThemeMode.AMOLED ->
                if (palette.isAmoled) palette else OpenManagerPalette.compute(true, true, palette.accentColor)
            OmThemeMode.LIGHT ->
                if (!palette.isDark) palette else OpenManagerPalette.compute(false, false, palette.accentColor)
            else -> palette
        }
        return applyTo(base)
    }

    companion object {
        val TOKENS = setOf(
            "accent", "toolbarBg", "appBarBg", "activePanelBg", "inactivePanelBg", "paneDivider",
            "bottomBarBg", "drawerBg", "drawerHeaderBg", "drawerCircleBg", "dialogBg", "cardBg",
            "screenBg", "textPrimary", "filePrimaryText", "textSecondary", "iconTint",
            "drawerIconTint", "dividerLineColor"
        )

        private val COLOR = Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")

        /** `#RRGGBB` or `#AARRGGBB` as a color int, or `null` if it is neither. */
        fun parseColor(text: String): Int? {
            if (!COLOR.matches(text)) return null
            val value = text.substring(1).toLong(16)
            return (if (text.length == 7) value or 0xFF000000L else value).toInt()
        }

        fun fromMap(colors: Map<String, String>): OmThemeColors {
            fun color(token: String) = colors[token]?.let { parseColor(it) }
            return OmThemeColors(
                accent = color("accent"),
                toolbarBg = color("toolbarBg"),
                appBarBg = color("appBarBg"),
                activePanelBg = color("activePanelBg"),
                inactivePanelBg = color("inactivePanelBg"),
                paneDivider = color("paneDivider"),
                bottomBarBg = color("bottomBarBg"),
                drawerBg = color("drawerBg"),
                drawerHeaderBg = color("drawerHeaderBg"),
                drawerCircleBg = color("drawerCircleBg"),
                dialogBg = color("dialogBg"),
                cardBg = color("cardBg"),
                screenBg = color("screenBg"),
                textPrimary = color("textPrimary"),
                filePrimaryText = color("filePrimaryText"),
                textSecondary = color("textSecondary"),
                iconTint = color("iconTint"),
                drawerIconTint = color("drawerIconTint"),
                dividerLineColor = color("dividerLineColor")
            )
        }

        private fun isLight(color: Int): Boolean {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0 > 0.55
        }
    }
}

data class OmThemeManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val mode: String,
    /** Token to `#RRGGBB`/`#AARRGGBB`, as written in the manifest. */
    val colors: Map<String, String>,
    /** Slot to the image's path inside the package. */
    val icons: Map<String, String>,
    val format: String = OM_FORMAT_THEME,
    val schemaVersion: Int = OM_SCHEMA_VERSION
) {
    val themeColors: OmThemeColors by lazy(LazyThreadSafetyMode.PUBLICATION) { OmThemeColors.fromMap(colors) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", format)
        put("schemaVersion", schemaVersion)
        put("id", id)
        put("name", name)
        put("version", version)
        put("author", author)
        put("description", description)
        put("mode", mode)
        put("colors", JSONObject().apply { colors.forEach { (key, value) -> put(key, value) } })
        put("icons", JSONObject().apply { icons.forEach { (key, value) -> put(key, value) } })
    }

    companion object {
        /** Reads the fields only: [OmPackageSecurity.validateThemeManifest] decides if they are allowed. */
        fun fromJson(json: JSONObject) = OmThemeManifest(
            id = json.requireString("id"),
            name = json.requireString("name"),
            version = json.requireString("version"),
            author = json.stringOrNull("author").orEmpty(),
            description = json.stringOrNull("description").orEmpty(),
            mode = json.stringOrNull("mode") ?: OmThemeMode.ANY,
            colors = json.stringMap("colors"),
            icons = json.stringMap("icons"),
            format = json.requireString("format"),
            schemaVersion = json.requireInt("schemaVersion")
        )

        fun parse(text: String): OmThemeManifest = fromJson(OmJson.parseObject(text))
    }
}

data class OmRegistryItem(
    val format: String,
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val downloadUrl: String,
    /** 64 lowercase hex characters, or `null` if the repository does not publish it. */
    val sha256: String?,
    val sizeBytes: Long,
    val permissions: List<String>,
    val tags: List<String>,
    val category: String = "",
    val iconUrl: String? = null,
    val screenshots: List<String> = emptyList(),
    val settings: List<OmPluginSetting> = emptyList(),
    /** The phones it works on (a plugin with a [OmTool]). Empty: any. */
    val abis: List<String> = emptyList(),
    /** [OmTool.runtime] and the weight of its program, which [sizeBytes] does not count. */
    val runtime: String = "",
    val programSizes: Map<String, OmProgramSize> = emptyMap(),
    val translations: Map<String, Map<String, String>> = emptyMap(),
    val credit: OmCredit? = null
) {
    val localizedDescription: String get() = translations.textFor("description") ?: description

    val isPlugin: Boolean get() = format == OM_FORMAT_PLUGIN

    val displayCategory: String
        get() = category.ifBlank { if (isPlugin) "Plugins" else "Themes" }

    fun matches(query: String): Boolean {
        val needle = query.trim()
        return needle.isEmpty() || name.contains(needle, true) || id.contains(needle, true) ||
            author.contains(needle, true) || description.contains(needle, true) ||
            localizedDescription.contains(needle, true) ||
            displayCategory.contains(needle, true) ||
            tags.any { it.contains(needle, true) }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", format)
        put("id", id)
        put("name", name)
        put("version", version)
        put("author", author)
        put("description", description)
        put("downloadUrl", downloadUrl)
        put("sha256", sha256)
        put("sizeBytes", sizeBytes)
        put("permissions", JSONArray(permissions))
        put("tags", JSONArray(tags))
        if (category.isNotEmpty()) put("category", category)
        if (iconUrl != null) put("iconUrl", iconUrl)
        if (screenshots.isNotEmpty()) put("screenshots", JSONArray(screenshots))
        if (settings.isNotEmpty()) put("settings", JSONArray().apply { settings.forEach { put(it.toJson()) } })
        if (abis.isNotEmpty()) put("abis", JSONArray(abis))
        if (runtime.isNotEmpty()) put("runtime", runtime)
        if (programSizes.isNotEmpty()) put("programSizes", OmProgramSize.mapToJson(programSizes))
        if (translations.isNotEmpty()) put("translations", translations.toTranslationsJson())
        credit?.let { put("credit", it.toJson()) }
    }

    companion object {
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun fromJson(json: JSONObject): OmRegistryItem {
            val format = json.requireString("format")
            if (format != OM_FORMAT_PLUGIN && format != OM_FORMAT_THEME) {
                throw OmFormatException("Unknown format \"$format\"")
            }
            val id = json.requireString("id")
            if (!OmPackageSecurity.isValidId(id)) throw OmFormatException("Invalid id \"$id\"")
            val downloadUrl = json.requireString("downloadUrl")
            if (!OmPackageSecurity.isSafeHttpsUrl(downloadUrl)) {
                throw OmFormatException("Download address not allowed: $downloadUrl")
            }
            val sha256 = json.stringOrNull("sha256")?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null }
            // A broken checksum is not the same as none: never install that item as "unverified".
            if (sha256 != null && !SHA256.matches(sha256)) throw OmFormatException("Invalid sha256 of $id")
            val iconUrl = json.stringOrNull("iconUrl")?.trim()?.takeIf { OmPackageSecurity.isSafeHttpsUrl(it) }
            val screenshots = json.stringList("screenshots")
                .filter { OmPackageSecurity.isSafeHttpsUrl(it) }
                .take(8)
            val settings = json.objectList("settings").mapNotNull { obj ->
                runCatching { OmPluginSetting.fromJson(obj) }.getOrNull()
            }.take(24)
            return OmRegistryItem(
                format = format,
                id = id,
                name = json.requireString("name"),
                version = json.requireString("version"),
                author = json.stringOrNull("author").orEmpty(),
                description = json.stringOrNull("description").orEmpty(),
                downloadUrl = downloadUrl,
                sha256 = sha256,
                sizeBytes = (json.longOrNull("sizeBytes") ?: 0L).coerceAtLeast(0L),
                permissions = json.stringList("permissions").filter { it in OmPermission.ALL },
                tags = json.stringList("tags").take(16),
                category = json.stringOrNull("category").orEmpty().trim().take(32),
                iconUrl = iconUrl,
                screenshots = screenshots,
                settings = settings,
                abis = json.stringList("abis").take(8),
                runtime = json.stringOrNull("runtime").orEmpty(),
                programSizes = OmProgramSize.mapFromJson(json.opt("programSizes") as? JSONObject),
                translations = runCatching { json.localizedTexts() }.getOrDefault(emptyMap()),
                credit = OmCredit.fromJson(json.opt("credit") as? JSONObject)
            )
        }
    }
}

data class OmRegistry(
    val name: String,
    val description: String,
    val homepage: String,
    val items: List<OmRegistryItem>,
    /** Entries left out because they were not valid; the rest of the repository still works. */
    val skippedItems: Int = 0,
    val schemaVersion: Int = OM_SCHEMA_VERSION
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("name", name)
        put("description", description)
        put("homepage", homepage)
        put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })
    }

    companion object {
        const val MAX_ITEMS = 1_000

        fun fromJson(json: JSONObject, versionCode: Int = BuildConfig.VERSION_CODE): OmRegistry {
            val schemaVersion = json.requireInt("schemaVersion")
            if (schemaVersion != OM_SCHEMA_VERSION) {
                throw OmFormatException("Unsupported schemaVersion $schemaVersion")
            }
            val array = json.opt("items") as? JSONArray ?: throw OmFormatException("Missing \"items\"")
            // Plugins with a tool have their own list, so versions before 3.7.0, which cannot
            // install them, do not offer them.
            val tools = json.opt("tools") as? JSONArray
            val total = array.length() + (tools?.length() ?: 0)
            val items = ArrayList<OmRegistryItem>()
            val seen = HashSet<String>()
            val count = minOf(total, MAX_ITEMS)
            var newer = 0
            for (i in 0 until count) {
                val item = try {
                    val entry = if (i < array.length()) array.opt(i) else tools?.opt(i - array.length())
                    (entry as? JSONObject)?.takeIf {
                        // Made for a later version of the app: not offered, and not an error either.
                        val isSupported = (it.longOrNull("minVersionCode") ?: 0L) <= versionCode
                        if (!isSupported) newer++
                        isSupported
                    }?.let { OmRegistryItem.fromJson(it) }
                } catch (_: OmFormatException) {
                    null
                }
                if (item != null && seen.add(item.format + "/" + item.id)) items.add(item)
            }
            return OmRegistry(
                name = json.stringOrNull("name").orEmpty(),
                description = json.stringOrNull("description").orEmpty(),
                homepage = json.stringOrNull("homepage")?.takeIf { OmPackageSecurity.isSafeHttpsUrl(it) }.orEmpty(),
                items = items,
                skippedItems = total - items.size - newer,
                schemaVersion = schemaVersion
            )
        }

        fun parse(text: String, versionCode: Int = BuildConfig.VERSION_CODE): OmRegistry =
            fromJson(OmJson.parseObject(text), versionCode)
    }
}

/** Strict reads on top of `org.json`, whose Android version turns numbers and `null` into strings. */
object OmJson {
    fun parseObject(text: String): JSONObject = try {
        JSONObject(text.removePrefix("﻿"))
    } catch (e: JSONException) {
        throw OmFormatException("Invalid JSON: ${e.message}")
    } catch (_: StackOverflowError) {
        // org.json is recursive and Android's has no depth limit: a file made of a million "[".
        throw OmFormatException("JSON nested too deep")
    }
}

internal fun JSONObject.stringOrNull(key: String): String? = when (val value = opt(key)) {
    null, JSONObject.NULL -> null
    is String -> value
    else -> throw OmFormatException("\"$key\" must be a string")
}

internal fun JSONObject.requireString(key: String): String =
    stringOrNull(key) ?: throw OmFormatException("Missing \"$key\"")

internal fun JSONObject.longOrNull(key: String): Long? = when (val value = opt(key)) {
    null, JSONObject.NULL -> null
    is Number -> value.toLong()
    else -> throw OmFormatException("\"$key\" must be a number")
}

internal fun JSONObject.requireInt(key: String): Int =
    longOrNull(key)?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
        ?: throw OmFormatException("Missing \"$key\"")

internal fun JSONObject.stringList(key: String): List<String> = arrayOrNull(key)?.let { array ->
    List(array.length()) { i ->
        array.opt(i) as? String ?: throw OmFormatException("\"$key\" must be a list of strings")
    }
}.orEmpty()

internal fun JSONObject.objectList(key: String): List<JSONObject> = arrayOrNull(key)?.let { array ->
    List(array.length()) { i ->
        array.opt(i) as? JSONObject ?: throw OmFormatException("\"$key\" must be a list of objects")
    }
}.orEmpty()

internal fun JSONObject.stringMap(key: String): Map<String, String> {
    val json = when (val value = opt(key)) {
        null, JSONObject.NULL -> return emptyMap()
        is JSONObject -> value
        else -> throw OmFormatException("\"$key\" must be an object")
    }
    val result = LinkedHashMap<String, String>()
    for (name in json.keys()) {
        result[name] = json.requireString(name)
    }
    return result
}

private fun JSONObject.arrayOrNull(key: String): JSONArray? = when (val value = opt(key)) {
    null, JSONObject.NULL -> null
    is JSONArray -> value
    else -> throw OmFormatException("\"$key\" must be a list")
}
