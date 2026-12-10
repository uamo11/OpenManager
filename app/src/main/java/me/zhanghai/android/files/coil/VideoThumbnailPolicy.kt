/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Which video thumbnails go to [ThumbnailDiskCache] outside Ultra RAM (owner request, 3.4.3):
 * a video that has sat in its folder for a while, in a folder without too many videos, keeps its
 * frame as a small file, so opening the folder again shows it at once instead of decoding the
 * video again. New videos (still being recorded, copied or renamed) and huge camera folders
 * stay in memory only, as before.
 */
object VideoThumbnailPolicy {
    /** "Has been there a long time": not touched for a day. */
    const val MIN_AGE_MS = 24L * 60 * 60 * 1000
    /** "Not that many": a folder with more videos than this is not kept on disk. */
    const val MAX_VIDEOS_IN_FOLDER = 300

    private const val COUNT_TTL_MS = 60_000L
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "3gp", "3g2", "mov", "avi", "ts", "m2ts", "mts", "flv", "wmv", "mpg", "mpeg"
    )

    private class Count(val videos: Int, val atMs: Long)
    private val counts = ConcurrentHashMap<String, Count>()

    fun shouldKeep(lastModifiedMs: Long, nowMs: Long, videosInFolder: Int): Boolean =
        lastModifiedMs > 0 && nowMs - lastModifiedMs >= MIN_AGE_MS && videosInFolder <= MAX_VIDEOS_IN_FOLDER

    /**
     * Videos in the local folder [dir], counted by name once a minute at most (a folder full of
     * thumbnails asks for each of them). -1 when it cannot be listed.
     */
    fun videosIn(dir: File, nowMs: Long = System.currentTimeMillis()): Int {
        val key = dir.path
        counts[key]?.let { if (nowMs - it.atMs < COUNT_TTL_MS) return it.videos }
        val names = dir.list() ?: return -1
        var videos = 0
        for (name in names) {
            val dot = name.lastIndexOf('.')
            if (dot > 0 && name.substring(dot + 1).lowercase() in VIDEO_EXTENSIONS) videos++
        }
        if (counts.size > 256) counts.clear()
        counts[key] = Count(videos, nowMs)
        return videos
    }
}
