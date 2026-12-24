/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import com.sun.net.httpserver.HttpServer
import me.zhanghai.android.files.extensions.OmTranslateApi.Config
import me.zhanghai.android.files.extensions.OmTranslateApi.Field
import me.zhanghai.android.files.extensions.OmTranslateApi.Provider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** 3.6.23: the user's own translation service in the settings of a translation plugin. */
class OmTranslateApiTest {
    @Test
    fun eachServiceGetsItsOwnRequest() {
        val free = OmTranslateApi.buildRequest(Config(Provider.DEEPL, key = "abc:fx"), "Hola", "zh-CN")
        assertEquals("https://api-free.deepl.com/v2/translate", free.url)
        assertEquals("DeepL-Auth-Key abc:fx", free.headers["Authorization"])
        assertEquals("ZH-HANS", JSONObject(free.body).getString("target_lang"))
        assertEquals("Hola", JSONObject(free.body).getJSONArray("text").getString(0))
        assertEquals(
            "https://api.deepl.com/v2/translate",
            OmTranslateApi.buildRequest(Config(Provider.DEEPL, key = "abc"), "x", "en").url
        )

        val google = OmTranslateApi.buildRequest(Config(Provider.GOOGLE, key = "k1"), "a & b", "es")
        // In a header: addresses end up in logs.
        assertFalse(google.url.contains("k1"))
        assertEquals("k1", google.headers["X-Goog-Api-Key"])
        assertEquals("text", JSONObject(google.body).getString("format"))

        val microsoft = OmTranslateApi.buildRequest(Config(Provider.MICROSOFT, key = "k", region = "westeurope"), "x", "zh-CN")
        assertTrue(microsoft.url.endsWith("&to=zh-Hans"))
        assertEquals("westeurope", microsoft.headers["Ocp-Apim-Subscription-Region"])
        assertEquals("x", JSONArray(microsoft.body).getJSONObject(0).getString("Text"))

        val ai = OmTranslateApi.buildRequest(
            Config(Provider.OPENAI, url = "http://192.168.1.5:11434/v1/", model = "gemma"), "x", "pt"
        )
        assertEquals("http://192.168.1.5:11434/v1/chat/completions", ai.url)
        assertTrue(ai.headers.isEmpty())
        assertTrue(JSONObject(ai.body).getJSONArray("messages").getJSONObject(0).getString("content").contains("Portuguese"))
    }

    @Test
    fun answersOfEachService() {
        assertEquals("Hola", OmTranslateApi.parseResponse(Provider.DEEPL, """{"translations":[{"detected_source_language":"EN","text":"Hola"}]}"""))
        assertEquals("Hola", OmTranslateApi.parseResponse(Provider.GOOGLE, """{"data":{"translations":[{"translatedText":"Hola"}]}}"""))
        assertEquals("Hola", OmTranslateApi.parseResponse(Provider.MICROSOFT, """[{"translations":[{"text":"Hola","to":"es"}]}]"""))
        assertEquals("Hola", OmTranslateApi.parseResponse(Provider.LIBRETRANSLATE, """{"translatedText":"Hola"}"""))
        assertEquals("Hola", OmTranslateApi.parseResponse(Provider.OPENAI, """{"choices":[{"message":{"content":"<think>es…\n</think>\n\nHola"}}]}"""))
        assertThrows(OmFormatException::class.java) { OmTranslateApi.parseResponse(Provider.DEEPL, "<html>") }
        assertThrows(OmFormatException::class.java) { OmTranslateApi.parseResponse(Provider.OPENAI, """{"choices":[]}""") }
    }

    @Test
    fun missingOrWrongFieldsAreFound() {
        assertNull(Config().problem())
        assertEquals(Field.KEY, Config(Provider.DEEPL).problem())
        assertEquals(Field.KEY, Config(Provider.DEEPL, key = "with space").problem())
        assertEquals(Field.KEY, Config(Provider.GOOGLE, key = "a\nb").problem())
        assertEquals(Field.URL, Config(Provider.LIBRETRANSLATE).problem())
        assertEquals(Field.URL, Config(Provider.LIBRETRANSLATE, url = "ftp://host").problem())
        assertEquals(Field.URL, Config(Provider.LIBRETRANSLATE, url = "https://user:pass@host").problem())
        assertEquals(Field.MODEL, Config(Provider.OPENAI, url = "https://api.openai.com/v1", key = "k").problem())
        assertNull(Config(Provider.LIBRETRANSLATE, url = "192.168.1.5:5000").problem())
        assertEquals(
            "https://example.org/translate",
            OmTranslateApi.serviceUrl(Config(Provider.LIBRETRANSLATE, url = "example.org/translate/"))
        )
        assertFalse(Config(Provider.DEEPL, key = "secret-key").toString().contains("secret-key"))
    }

    @Test
    fun plainHttpStaysInsideTheNetwork() {
        fun ip(text: String) = listOf(InetAddress.getByName(text))
        assertTrue(OmTranslateApi.isTransportAllowed("http://nas:5000/translate", ip("192.168.1.5")))
        assertTrue(OmTranslateApi.isTransportAllowed("http://localhost:11434/v1", ip("127.0.0.1")))
        assertFalse(OmTranslateApi.isTransportAllowed("http://example.org/translate", ip("8.8.8.8")))
        assertFalse(OmTranslateApi.isTransportAllowed("http://mixed/", ip("192.168.1.5") + ip("8.8.8.8")))
        assertTrue(OmTranslateApi.isTransportAllowed("https://example.org/translate", ip("8.8.8.8")))
        assertFalse(OmTranslateApi.isTransportAllowed("https://example.org/translate", emptyList()))
    }

    @Test
    fun errorsSayWhyWithoutTheKey() {
        assertEquals("HTTP 456: Quota exceeded", OmTranslateApi.errorMessage(456, """{"message":"Quota exceeded"}""", "k"))
        assertEquals("HTTP 403: Visit us", OmTranslateApi.errorMessage(403, """{"error":"Visit us"}""", ""))
        assertEquals(
            "HTTP 401: Incorrect API key provided: •••",
            OmTranslateApi.errorMessage(401, """{"error":{"message":"Incorrect API key provided: sk-12345"}}""", "sk-12345")
        )
        assertEquals("HTTP 502", OmTranslateApi.errorMessage(502, "<html>Bad gateway</html>", "k"))
    }

    @Test
    fun longTextsAreCutWithoutLosingAnything() {
        val text = (1..400).joinToString("\n") { "Línea $it. Привет, мир! 你好 😀  fin" } + "\n\n  "
        val pieces = OmTranslateApi.split(text, 5_000, OmTranslateApi::urlCost)
        assertTrue(pieces.size > 1)
        assertEquals(text, pieces.joinToString(""))
        for (piece in pieces) {
            assertTrue(piece.sumOf { OmTranslateApi.urlCost(it) } <= 5_000)
            assertTrue(java.net.URLEncoder.encode(piece, "UTF-8").length <= 5_000)
            assertTrue(piece.endsWith("\n") || piece === pieces.last())
        }
        // An emoji is two chars: never one in each piece.
        val emoji = "😀".repeat(50)
        val emojiPieces = OmTranslateApi.split(emoji, 7)
        assertEquals(emoji, emojiPieces.joinToString(""))
        assertTrue(emojiPieces.none { it.last().isHighSurrogate() })
        assertEquals(listOf("abc"), OmTranslateApi.split("abc", 10))
        assertTrue(OmTranslateApi.split("", 10).isEmpty())

        assertEquals("  \n[a b]\n\n", OmTranslateApi.keepingBlanks("  \na b\n\n") { "[$it] " })
        assertEquals(" \n ", OmTranslateApi.keepingBlanks(" \n ") { "never" })
    }

    @Test
    fun aServerInTheUsersNetworkIsCalledForReal() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = ArrayList<JSONObject>()
        server.createContext("/translate") { exchange ->
            val request = JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            seen.add(request)
            val isKeyRight = request.optString("api_key") == "right"
            val answer = if (isKeyRight) """{"translatedText":"¡Buenos días!"}""" else """{"error":"Invalid API key"}"""
            val bytes = answer.toByteArray()
            exchange.sendResponseHeaders(if (isKeyRight) 200 else 403, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val config = Config(Provider.LIBRETRANSLATE, url = "http://127.0.0.1:${server.address.port}", key = "right")
            assertEquals("¡Buenos días!", OmActionExecutor.translateWithApi(config, "Good morning — ñ", "es"))
            assertEquals("Good morning — ñ", seen.single().getString("q"))
            val error = assertThrows(OmFormatException::class.java) {
                OmActionExecutor.translateWithApi(config.copy(key = "wrong"), "x", "es")
            }
            assertEquals("HTTP 403: Invalid API key", error.message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cachedImagesAreAskedAgainAfterADay() {
        val now = 1_800_000_000_000L
        assertTrue(OmMediaCache.isFresh(now - 60_000, now))
        assertFalse(OmMediaCache.isFresh(now - 25L * 60 * 60 * 1000, now))
        assertFalse(OmMediaCache.isFresh(now + 60_000, now))
    }

    @Test
    fun aLogoWithoutBackgroundIsAlwaysVisible() {
        val clear = 0
        val darkGray = 0xFF414550.toInt()
        val darkCard = 0xFF0B1110.toInt()
        val logo = IntArray(100) { if (it % 2 == 0) clear else darkGray }
        assertEquals(OmIconTile.LIGHT, OmIconTile.colorFor(logo, darkCard))
        assertEquals(0xFFFFFFFF.toInt(), OmIconTile.colorFor(logo, 0xFFFFFFFF.toInt()))
        val white = IntArray(100) { if (it % 2 == 0) clear else 0xFFFFFFFF.toInt() }
        assertEquals(darkCard, OmIconTile.colorFor(white, darkCard))
        assertEquals(OmIconTile.DARK, OmIconTile.colorFor(white, 0xFFFAFAFA.toInt()))
        // An icon with its own dark square keeps it.
        assertEquals(darkCard, OmIconTile.colorFor(IntArray(100) { if (it < 8) clear else 0xFF0B1110.toInt() }, darkCard))
    }
}
