/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.voices

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.format.Formatter
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.linux.OmToolInstallService
import me.zhanghai.android.files.linux.OmToolScreen
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.startActivitySafe
import java.util.Locale

/** The screen of the Offline Voices plugin: download voices, hear them and use them in the phone. */
class OmVoicesActivity : OmToolScreen() {
    private var catalog: List<OmVoice> = emptyList()
    private var language = Locale.getDefault().language
    private var player: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_LANGUAGE)?.let { language = it }
        lifecycleScope.launch {
            catalog = withContext(Dispatchers.IO) { OmVoices.catalog(this@OmVoicesActivity) }
            if (catalog.none { it.locale.language == language }) language = "en"
            // The first screen is what is there; then only what changes.
            OmVoices.downloads.collect { render(it) }
        }
    }

    override fun onStart() {
        super.onStart()
        isShown = true
        for (id in OmVoices.installed(this)) OmToolInstallService.cancelEnded(this, OmToolInstallService.VOICE + id)
    }

    override fun onStop() {
        super.onStop()
        isShown = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LANGUAGE, language)
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.shutdown()
        player = null
    }

    private fun render(downloads: Map<String, OmVoices.Download>) {
        content.removeAllViews()
        val installed = OmVoices.installed(this)
        add(card(text(getString(R.string.om_voices_intro))))
        if (installed.isNotEmpty()) {
            add(button(R.string.om_voices_system, true) {
                startActivitySafe(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
            add(heading(getString(R.string.om_voices_installed)))
            for (id in installed) {
                add(entry(
                    OmVoice.labelOf(id), languageName(OmVoice.localeOf(id), true),
                    button(R.string.om_voices_listen) { listen(id) },
                    button(R.string.remove) { confirmRemove(id) }
                ))
            }
        }
        add(heading(getString(R.string.om_voices_available)))
        add(button(R.string.om_voices_language) { chooseLanguage() }.apply {
            text = languageName(Locale(language), false) + "  ▾"
        })
        for (voice in catalog) {
            if (voice.locale.language != language || voice.id in installed) continue
            val download = downloads[voice.id]
            val size = Formatter.formatShortFileSize(this, voice.size)
            val country = voice.locale.getDisplayCountry(Locale.getDefault())
            add(when {
                download == null -> entry(voice.label, "$country · $size", button(R.string.om_voices_download, true) { OmVoices.download(this, voice) })
                download.error != null -> entry(voice.label, download.error, button(R.string.retry, true) { OmVoices.download(this, voice) })
                else -> entry(
                    voice.label, if (download.percent < 0) getString(R.string.om_voices_preparing) else "$size · ${download.percent}%",
                    button(android.R.string.cancel) { OmVoices.cancel(voice.id) }
                )
            })
        }
    }

    private fun languageName(locale: Locale, withCountry: Boolean): String {
        val name = if (withCountry) locale.getDisplayName(Locale.getDefault()) else locale.getDisplayLanguage(Locale.getDefault())
        return name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    private fun chooseLanguage() {
        val languages = catalog.map { it.locale.language }.distinct().sortedBy { languageName(Locale(it), false) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_voices_language)
            .setSingleChoiceItems(languages.map { languageName(Locale(it), false) }.toTypedArray(), languages.indexOf(language)) { dialog, which ->
                language = languages[which]
                dialog.dismiss()
                render(OmVoices.downloads.value)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Says something with it, and from now on it is the one of its language. */
    private fun listen(id: String) {
        OmVoices.prefer(this, id)
        val speak = { engine: TextToSpeech ->
            engine.voice = Voice(id, OmVoice.localeOf(id), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
            engine.speak(sample(OmVoice.localeOf(id)), TextToSpeech.QUEUE_FLUSH, null, id)
        }
        player?.let {
            speak(it)
            return
        }
        player = TextToSpeech(applicationContext, { status ->
            // It may answer from inside the constructor.
            window.decorView.post {
                val engine = player
                if (!isUiAlive || engine == null) return@post
                if (status == TextToSpeech.SUCCESS) speak(engine) else {
                    engine.shutdown()
                    player = null
                    toast(getString(R.string.om_voices_failed))
                }
            }
        }, packageName)
    }

    /** In the language of the voice: the app has it in seven, for the rest it is its name. */
    private fun sample(locale: Locale): String {
        if (locale.language !in SAMPLES) return locale.getDisplayName(locale)
        val configuration = Configuration(resources.configuration).apply { setLocale(locale) }
        return createConfigurationContext(configuration).getString(R.string.om_voices_sample)
    }

    private fun confirmRemove(id: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(OmVoice.labelOf(id))
            .setMessage(R.string.om_voices_remove_text)
            .setPositiveButton(R.string.remove) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { OmVoices.remove(this@OmVoicesActivity, id) }
                    render(OmVoices.downloads.value)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val STATE_LANGUAGE = "language"
        /** Whether the user is seeing how the downloads go. */
        @Volatile
        var isShown = false
            private set

        private val SAMPLES = setOf("en", "es", "zh", "ru", "pt", "id", "in", "vi")

        fun createIntent(context: Context): Intent = Intent(context, OmVoicesActivity::class.java)
    }
}
