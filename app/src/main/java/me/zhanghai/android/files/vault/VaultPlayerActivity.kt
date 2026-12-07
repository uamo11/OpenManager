/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.util.Log
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.viewer.video.Av1SoftwareDecoder
import java.io.File

/**
 * Plays a vault video through [OmVaultDataSource]: decrypted by range in memory, instant seeks,
 * nothing remembered (no resume position, no recent files), FLAG_SECURE.
 */
@OptIn(UnstableApi::class)
class VaultPlayerActivity : VaultBaseActivity() {
    private lateinit var playerView: PlayerView
    private var player: ExoPlayer? = null
    private var positionMs = 0L
    private var playWhenReady = true

    private val file: File by lazy { File(intent.getStringExtra(EXTRA_PATH).orEmpty()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        positionMs = savedInstanceState?.getLong(STATE_POSITION) ?: 0L
        playWhenReady = savedInstanceState?.getBoolean(STATE_PLAYING) ?: true
        playerView = PlayerView(this)
        playerView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        playerView.setBackgroundColor(Color.BLACK)
        playerView.setShowNextButton(false)
        playerView.setShowPreviousButton(false)
        playerView.keepScreenOn = true
        setContentView(playerView)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        title = intent.getStringExtra(EXTRA_NAME).orEmpty()
    }

    override fun onStart() {
        super.onStart()
        // Locked while away (or opened without the vault open): back to the list, which asks.
        if (!VaultSession.isUnlocked) {
            finish()
            return
        }
        initPlayer()
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_POSITION, positionMs)
        outState.putBoolean(STATE_PLAYING, playWhenReady)
    }

    private fun initPlayer() {
        if (player != null) return
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>
            ) {
                // AV1 without a hardware decoder: dav1d, as in the normal player.
                if (Av1SoftwareDecoder.shouldUse()) {
                    out.add(Av1SoftwareDecoder.createRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener))
                }
                super.buildVideoRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out
                )
            }
        }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        val exo = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "playback error ${error.errorCodeName}")
                Toast.makeText(this@VaultPlayerActivity, getString(R.string.om_vault_damaged), Toast.LENGTH_LONG).show()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (BuildConfig.DEBUG && reason == Player.DISCONTINUITY_REASON_SEEK) {
                    Log.i(TAG, "player seek toMs=${newPosition.positionMs}")
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (BuildConfig.DEBUG && playbackState == Player.STATE_READY) {
                    Log.i(TAG, "player ready durationMs=${exo.duration} positionMs=${exo.currentPosition}")
                }
            }
        })
        val source = ProgressiveMediaSource.Factory(OmVaultDataSource.Factory(file))
            .createMediaSource(MediaItem.fromUri("omvault://local/${file.name}"))
        exo.setMediaSource(source)
        exo.seekTo(positionMs)
        exo.playWhenReady = playWhenReady
        exo.prepare()
        playerView.player = exo
        player = exo
    }

    private fun releasePlayer() {
        val exo = player ?: return
        positionMs = exo.currentPosition
        playWhenReady = exo.playWhenReady
        playerView.player = null
        exo.release()
        player = null
    }

    companion object {
        private const val TAG = "OMVault"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_NAME = "name"
        private const val STATE_POSITION = "position"
        private const val STATE_PLAYING = "playing"

        fun intent(context: Context, file: File, name: String): Intent =
            Intent(context, VaultPlayerActivity::class.java)
                .putExtra(EXTRA_PATH, file.path)
                .putExtra(EXTRA_NAME, name)
    }
}
