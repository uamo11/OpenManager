/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.voices

import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import me.zhanghai.android.files.app.AppActivity
import java.util.Locale

/**
 * The voices of the Offline Voices plugin as a speech engine of the phone, for this app's reader and
 * for any other. It is off until the plugin is installed. In a process of its own: a voice takes up
 * to 200 MB while it speaks, and Android takes them back when nobody uses it.
 */
class OmVoiceService : TextToSpeechService() {
    private var engine: OfflineTts? = null
    private var engineVoice: String? = null
    @Volatile
    private var isStopped = false
    @Volatile
    private var language: Array<String> = arrayOf("eng", "USA", "")

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val (_, level) = find(lang, country) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        return level
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val (voice, level) = find(lang, country) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val locale = OmVoice.localeOf(voice)
        language = arrayOf(locale.iso3Language(), locale.iso3Country(), "")
        return level
    }

    override fun onGetLanguage(): Array<String> = language

    override fun onGetVoices(): List<Voice> = OmVoices.installed(this).map {
        Voice(it, OmVoice.localeOf(it), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
    }

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (voiceName in OmVoices.installed(this)) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? =
        find(lang, country)?.first

    /** The voice for a language, and how well it fits. */
    private fun find(lang: String?, country: String?): Pair<String, Int>? {
        val voices = OmVoices.installed(this)
        // Some apps ask with two letters.
        val sameLanguage = voices.filter {
            val locale = OmVoice.localeOf(it)
            lang.equals(locale.iso3Language(), true) || lang.equals(locale.language, true)
        }
        val sameCountry = sameLanguage.filter {
            val locale = OmVoice.localeOf(it)
            country.equals(locale.iso3Country(), true) || country.equals(locale.country, true)
        }
        OmVoices.preferred(this, sameCountry)?.let { return it to TextToSpeech.LANG_COUNTRY_AVAILABLE }
        return OmVoices.preferred(this, sameLanguage)?.let { it to TextToSpeech.LANG_AVAILABLE }
    }

    override fun onStop() {
        isStopped = true
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        isStopped = false
        try {
            val voices = OmVoices.installed(this)
            val voice = request.voiceName?.takeIf { it in voices } ?: find(request.language, request.country)?.first
                ?: OmVoices.preferred(this, voices) ?: return callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            val speaker = engine?.takeIf { engineVoice == voice } ?: run {
                engine?.release()
                engine = null
                OmVoices.load(this, voice).also {
                    engine = it
                    engineVoice = voice
                }
            }
            callback.start(speaker.sampleRate(), AudioFormat.ENCODING_PCM_16BIT, 1)
            val start = SystemClock.elapsedRealtime()
            val text = speakable(request.charSequenceText?.toString().orEmpty())
            if (text.any { it.isLetterOrDigit() }) {
                val speed = (request.speechRate / 100f).coerceIn(0.25f, 4f)
                speaker.generate(text, speed, object : (FloatArray) -> Int {
                    override fun invoke(samples: FloatArray): Int = if (play(samples, callback)) 1 else 0
                })
            }
            // The text itself is never written to the log.
            Log.i("OMVoices", "Spoke with $voice in ${SystemClock.elapsedRealtime() - start} ms${if (isStopped) ", stopped" else ""}")
            callback.done()
        } catch (e: Throwable) {
            // Also a library that does not load: this process must answer, not end.
            Log.w("OMVoices", "Could not speak", e)
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    private fun play(samples: FloatArray, callback: SynthesisCallback): Boolean {
        val bytes = toPcm(samples)
        val step = callback.maxBufferSize.coerceAtLeast(2) and 1.inv()
        var offset = 0
        while (offset < bytes.size) {
            if (isStopped) return false
            val count = minOf(step, bytes.size - offset)
            if (callback.audioAvailable(bytes, offset, count) != TextToSpeech.SUCCESS) return false
            offset += count
        }
        return !isStopped
    }

    override fun onDestroy() {
        super.onDestroy()
        engine?.release()
        engine = null
    }

    companion object {
        /** Emojis reach the library as something that is not UTF-8. */
        internal fun speakable(text: String): String =
            text.filterNot { it.isSurrogate() }.map { if (it.isISOControl()) ' ' else it }.joinToString("")

        internal fun toPcm(samples: FloatArray): ByteArray {
            val bytes = ByteArray(samples.size * 2)
            for ((i, sample) in samples.withIndex()) {
                val value = (sample.coerceIn(-1f, 1f) * 32767).toInt()
                bytes[i * 2] = value.toByte()
                bytes[i * 2 + 1] = (value shr 8).toByte()
            }
            return bytes
        }

        private fun Locale.iso3Language(): String = runCatching { isO3Language }.getOrDefault(language)

        private fun Locale.iso3Country(): String = runCatching { isO3Country }.getOrDefault(country)
    }
}

/** Android's settings ask an engine what it can speak before letting the user choose it. */
class OmVoiceDataActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val voices = OmVoices.installed(this).map { id ->
            OmVoice.localeOf(id).let { locale -> runCatching { "${locale.isO3Language}-${locale.isO3Country}" }.getOrDefault(locale.language) }
        }.distinct()
        setResult(
            if (voices.isEmpty()) TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL else TextToSpeech.Engine.CHECK_VOICE_DATA_PASS,
            Intent().putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, ArrayList(voices))
                .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, ArrayList())
        )
        finish()
    }
}
