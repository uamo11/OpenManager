/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import android.content.Context
import me.zhanghai.android.files.terminal.remote.RemoteProfileStore
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * The user's own translation service for `http_translate` plugins, chosen in the plugin's settings.
 *
 * It belongs to the app and not to the plugin's manifest: a plugin can neither read the key nor
 * change where it is sent, which is the service's fixed address or the one the user typed.
 */
object OmTranslateApi {
    enum class Field { URL, KEY, MODEL }

    enum class Provider(
        val id: String,
        /** Brand name, the same in every language; null for the plugin's own service. */
        val label: String?,
        /** Fixed address; null if the user types it. */
        val fixedUrl: String? = null,
        val urlHint: String? = null,
        val isKeyRequired: Boolean = false,
        val hasModel: Boolean = false,
        val hasRegion: Boolean = false
    ) {
        PLUGIN("plugin", null),
        DEEPL("deepl", "DeepL", fixedUrl = "https://api.deepl.com/v2/translate", isKeyRequired = true),
        GOOGLE(
            "google", "Google Cloud Translation",
            fixedUrl = "https://translation.googleapis.com/language/translate/v2", isKeyRequired = true
        ),
        MICROSOFT(
            "microsoft", "Microsoft Translator",
            fixedUrl = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0",
            isKeyRequired = true, hasRegion = true
        ),
        LIBRETRANSLATE("libretranslate", "LibreTranslate", urlHint = "https://libretranslate.com"),
        OPENAI("openai", "OpenAI / Ollama / Groq…", urlHint = "https://api.openai.com/v1", hasModel = true);

        val needsUrl: Boolean get() = urlHint != null

        companion object {
            fun of(id: String?): Provider = entries.firstOrNull { it.id == id } ?: PLUGIN
        }
    }

    data class Config(
        val provider: Provider = Provider.PLUGIN,
        val url: String = "",
        val key: String = "",
        val model: String = "",
        val region: String = ""
    ) {
        /** The first field that is empty or not valid, or null if the service can be used. */
        fun problem(): Field? = when {
            provider.needsUrl && serviceUrl(this) == null -> Field.URL
            provider.isKeyRequired && key.isBlank() -> Field.KEY
            // A header with anything else would be refused by HttpURLConnection, key and all.
            key.any { it <= ' ' || it > '~' } -> Field.KEY
            provider.hasModel && model.isBlank() -> Field.MODEL
            else -> null
        }

        // Never the key in a log or a crash report.
        override fun toString(): String = "Config(${provider.id})"
    }

    class Request(val url: String, val headers: Map<String, String>, val body: String)

    // region Storage

    private const val PREFS = "om_plugin_translate_api"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun providerOf(context: Context, pluginId: String): Provider =
        Provider.of(prefs(context).getString("$pluginId.provider", null))

    /**
     * The provider is kept even if the rest can not be read (a backup restored on another phone):
     * the user is asked for the key again, and the text never goes to another service meanwhile.
     */
    fun load(context: Context, pluginId: String): Config {
        val provider = providerOf(context, pluginId)
        if (provider == Provider.PLUGIN) return Config()
        val json = prefs(context).getString("$pluginId.secret", null)
            ?.let { RemoteProfileStore.SecretCipher.decrypt(it) }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return Config(provider)
        return Config(
            provider, json.optString("url"), json.optString("key"), json.optString("model"), json.optString("region")
        )
    }

    /** False if the phone's keystore could not seal the key: nothing is saved in clear text. */
    fun save(context: Context, pluginId: String, config: Config): Boolean {
        if (config.provider == Provider.PLUGIN) {
            clear(context, pluginId)
            return true
        }
        val json = JSONObject()
            .put("url", config.url).put("key", config.key).put("model", config.model).put("region", config.region)
        val sealed = RemoteProfileStore.SecretCipher.encrypt(json.toString()) ?: return false
        prefs(context).edit()
            .putString("$pluginId.provider", config.provider.id).putString("$pluginId.secret", sealed).apply()
        return true
    }

    fun clear(context: Context, pluginId: String) {
        prefs(context).edit().remove("$pluginId.provider").remove("$pluginId.secret").apply()
    }

    // endregion

    // region Requests

    /** The address to call, or null if what the user typed is not one. */
    internal fun serviceUrl(config: Config): String? {
        val provider = config.provider
        if (provider == Provider.DEEPL && config.key.endsWith(":fx")) {
            // DeepL's free plan has its own host, and its keys say so.
            return "https://api-free.deepl.com/v2/translate"
        }
        provider.fixedUrl?.let { return it }
        val typed = config.url.trim().trimEnd('/')
        if (typed.isEmpty()) return null
        val base = if ("://" in typed) typed else "https://$typed"
        val path = if (provider == Provider.OPENAI) "/chat/completions" else "/translate"
        val url = base.removeSuffix(path) + path
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val isHttp = uri.scheme.equals("https", true) || uri.scheme.equals("http", true)
        if (!isHttp || uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        return url
    }

    /** Plain http only inside the user's own network: the text and the key travel in it. */
    internal fun isTransportAllowed(url: String, addresses: List<InetAddress>): Boolean {
        if (addresses.isEmpty()) return false
        if (url.startsWith("https://", ignoreCase = true)) return true
        return addresses.none { OmPackageSecurity.isPublicAddress(it, resolved = true) }
    }

    internal fun buildRequest(config: Config, text: String, target: String): Request {
        val url = serviceUrl(config) ?: throw OmFormatException("Invalid service address")
        val key = config.key
        return when (config.provider) {
            Provider.PLUGIN -> throw OmFormatException("No translation service chosen")
            Provider.DEEPL -> Request(
                url, mapOf("Authorization" to "DeepL-Auth-Key $key"),
                JSONObject().put("text", JSONArray().put(text)).put("target_lang", deepLLanguage(target)).toString()
            )
            Provider.GOOGLE -> Request(
                url, mapOf("X-Goog-Api-Key" to key),
                JSONObject().put("q", JSONArray().put(text)).put("target", target).put("format", "text").toString()
            )
            Provider.MICROSOFT -> Request(
                "$url&to=" + OmPackageSecurity.percentEncode(if (target.equals("zh-CN", true)) "zh-Hans" else target),
                buildMap {
                    put("Ocp-Apim-Subscription-Key", key)
                    if (config.region.isNotBlank()) put("Ocp-Apim-Subscription-Region", config.region.trim())
                },
                JSONArray().put(JSONObject().put("Text", text)).toString()
            )
            Provider.LIBRETRANSLATE -> Request(
                url, emptyMap(),
                JSONObject().put("q", text).put("source", "auto")
                    .put("target", if (target.equals("zh-CN", true)) "zh" else target).put("format", "text")
                    .apply { if (key.isNotEmpty()) put("api_key", key) }.toString()
            )
            Provider.OPENAI -> {
                val language = Locale.forLanguageTag(target).getDisplayLanguage(Locale.ENGLISH).ifEmpty { target }
                val prompt = "Translate the user's text to $language ($target). Reply only with the translation, " +
                    "without notes or quotes. Keep the line breaks, the formatting and any code as they are."
                Request(
                    url, if (key.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $key"),
                    JSONObject().put("model", config.model.trim()).put(
                        "messages", JSONArray()
                            .put(JSONObject().put("role", "system").put("content", prompt))
                            .put(JSONObject().put("role", "user").put("content", text))
                    ).toString()
                )
            }
        }
    }

    private fun deepLLanguage(code: String): String = when (code.lowercase(Locale.ROOT)) {
        "en" -> "EN-US"
        "pt" -> "PT-BR"
        "zh-cn" -> "ZH-HANS"
        else -> code.uppercase(Locale.ROOT)
    }

    internal fun parseResponse(provider: Provider, body: String): String {
        val result = try {
            when (provider) {
                Provider.PLUGIN -> OmActionExecutor.parseTranslateResponse(body)
                Provider.DEEPL -> JSONObject(body).getJSONArray("translations").getJSONObject(0).getString("text")
                Provider.GOOGLE -> JSONObject(body).getJSONObject("data").getJSONArray("translations")
                    .getJSONObject(0).getString("translatedText")
                Provider.MICROSOFT -> JSONArray(body).getJSONObject(0).getJSONArray("translations")
                    .getJSONObject(0).getString("text")
                Provider.LIBRETRANSLATE -> JSONObject(body).getString("translatedText")
                Provider.OPENAI -> JSONObject(body).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
                    // Local reasoning models write their thoughts first.
                    .replace(THOUGHTS, "")
            }
        } catch (_: org.json.JSONException) {
            throw OmFormatException("Unexpected response from the translation service")
        }
        if (result.isBlank()) throw OmFormatException("The translation service returned no text")
        return result
    }

    private val THOUGHTS = Regex("^\\s*<think>.*?</think>\\s*", RegexOption.DOT_MATCHES_ALL)

    /** What the service says went wrong ("Quota exceeded"), without the key some of them repeat. */
    internal fun errorMessage(code: Int, body: String, key: String): String {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val detail = json?.optJSONObject("error")?.optString("message")?.ifEmpty { null }
            ?: json?.optString("message")?.ifEmpty { null }
            ?: (json?.opt("error") as? String)
        val clean = detail?.let { if (key.length >= 4) it.replace(key, "•••") else it }?.trim()?.take(200)
        return if (clean.isNullOrEmpty()) "HTTP $code" else "HTTP $code: $clean"
    }

    // endregion

    // region Long texts

    const val MAX_TEXT_CHARS = 20_000

    /** Length of a character once percent-encoded, for the services that take the text in the URL. */
    internal fun urlCost(c: Char): Int = when {
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' -> 1
        c.code < 0x80 -> 3
        c.code < 0x800 || c.isSurrogate() -> 6
        else -> 9
    }

    /**
     * [text] in pieces of up to [maxCost], cut after a line, else a sentence, else a word. Joined
     * they are [text] again: nothing is left out.
     */
    internal fun split(text: String, maxCost: Int, cost: (Char) -> Int = { 1 }): List<String> {
        val pieces = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = start
            var total = 0
            while (end < text.length && total + cost(text[end]) <= maxCost) total += cost(text[end++])
            if (end < text.length) {
                val middle = start + (end - start) / 2
                fun after(test: (Int) -> Boolean): Int? = (end - 1 downTo middle).firstOrNull(test)?.plus(1)
                end = after { text[it] == '\n' }
                    ?: after { text[it] in "。！？" || (text[it] == ' ' && it > start && text[it - 1] in ".!?") }
                    ?: after { text[it] == ' ' }
                    ?: if (text[end - 1].isHighSurrogate() && end - start > 1) end - 1 else end
            }
            pieces.add(text.substring(start, end))
            start = end
        }
        return pieces
    }

    /** Translates only what is inside the blanks around [piece]: services trim them. */
    internal inline fun keepingBlanks(piece: String, translate: (String) -> String): String {
        if (piece.isBlank()) return piece
        val core = piece.trim()
        val lead = piece.indexOf(core)
        return piece.substring(0, lead) + translate(core).trim() + piece.substring(lead + core.length)
    }

    // endregion
}
