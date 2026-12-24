/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import org.json.JSONObject

/** What an `.om4` keeps encrypted about its video (the header's meta block, at most 1 KB). */
data class VaultMeta(
    val name: String,
    val mime: String = "video/mp4",
    /** Size of what is stored (after HEVC, if it was re-encoded). */
    val size: Long = 0,
    /** Size of the file that was imported. */
    val originalSize: Long = 0,
    val durationMs: Long = 0,
    /** As shown, rotation applied (since thumbnail rule 4; before, a phone's vertical video was 1920×1080). */
    val width: Int = 0,
    val height: Int = 0,
    /** "hevc" when OpenManager re-encoded it, else the original codec. */
    val codec: String = "",
    val reencoded: Boolean = false,
    val addedMs: Long = 0,
    /** Which rule took the thumbnail ([VaultImporter.THUMB_RULE]); older ones are taken again. */
    val thumbRule: Int = 0
) {
    /** A vertical video: the thumbnail views show it in the Shorts row. */
    val isShort: Boolean get() = width in 1 until height

    fun toJson(): String {
        val o = JSONObject()
            .put("name", name.take(MAX_NAME))
            .put("mime", mime)
            .put("size", size)
            .put("orig", originalSize)
            .put("dur", durationMs)
            .put("w", width)
            .put("h", height)
            .put("codec", codec)
            .put("hevc", reencoded)
            .put("added", addedMs)
            .put("thumb", thumbRule)
        return o.toString()
    }

    companion object {
        /** Keeps the JSON well under the 1 KB block even with multi-byte names. */
        const val MAX_NAME = 200

        fun parse(json: String?): VaultMeta {
            val o = runCatching { JSONObject(json ?: "{}") }.getOrElse { JSONObject() }
            return VaultMeta(
                name = o.optString("name", "video.mp4"),
                mime = o.optString("mime", "video/mp4"),
                size = o.optLong("size"),
                originalSize = o.optLong("orig"),
                durationMs = o.optLong("dur"),
                width = o.optInt("w"),
                height = o.optInt("h"),
                codec = o.optString("codec"),
                reencoded = o.optBoolean("hevc"),
                addedMs = o.optLong("added"),
                thumbRule = o.optInt("thumb")
            )
        }
    }
}
