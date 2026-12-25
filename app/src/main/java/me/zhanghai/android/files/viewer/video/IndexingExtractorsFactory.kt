package me.zhanghai.android.files.viewer.video

import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.File

/**
 * Media3's extractors, plus an index for the local videos that come without one ([VideoIndex]). The
 * video starts at once, as always; the index is found meanwhile and handed over when it is ready.
 */
@OptIn(UnstableApi::class)
class IndexingExtractorsFactory : ExtractorsFactory {
    private val factory = DefaultExtractorsFactory()
        // Audio without an index: the position is worked out from its constant bitrate.
        .setConstantBitrateSeekingEnabled(true)

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
        apply { factory.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
        apply { factory.setSubtitleParserFactory(subtitleParserFactory) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int
    ): ExtractorsFactory =
        apply { factory.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory =
        apply { factory.setParseHagcMetadata(parseHagcMetadata) }

    override fun createExtractors(): Array<Extractor> = factory.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        // Only local files: over the network this would read all over the video.
        val file = uri.takeIf { it.scheme == "file" }?.path?.let { File(it) }
        // Several partial indexes are joined, which goes through the whole file before it starts.
        factory.setFragmentedMp4ExtractorFlags(if (file != null) FragmentedMp4Extractor.FLAG_MERGE_FRAGMENTED_SIDX else 0)
        val extractors = factory.createExtractors(uri, responseHeaders)
        if (file == null) return extractors
        return Array(extractors.size) {
            val extractor = extractors[it]
            when (extractor) {
                is MatroskaExtractor, is FragmentedMp4Extractor, is FlvExtractor -> IndexingExtractor(extractor, file)
                else -> extractor
            }
        }
    }

    private class IndexingExtractor(private val extractor: Extractor, private val file: File) : Extractor {
        @Volatile
        private var isReleased = false

        override fun sniff(input: ExtractorInput): Boolean = extractor.sniff(input)
        override fun getSniffFailureDetails(): List<SniffFailure> = extractor.sniffFailureDetails
        override fun getUnderlyingImplementation(): Extractor = extractor.underlyingImplementation
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = extractor.read(input, seekPosition)
        override fun seek(position: Long, timeUs: Long) = extractor.seek(position, timeUs)

        override fun init(output: ExtractorOutput) {
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)
                override fun endTracks() = output.endTracks()
                override fun seekMap(seekMap: SeekMap) {
                    output.seekMap(seekMap)
                    if (!seekMap.isSeekable) findIndex(output, seekMap.durationUs)
                }
            })
        }

        override fun release() {
            isReleased = true
            extractor.release()
        }

        private fun findIndex(output: ExtractorOutput, knownDurationUs: Long) {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val start = System.nanoTime()
                val index = try {
                    VideoIndex.scan(file) { isReleased }
                } catch (e: Exception) {
                    Log.w(TAG, "No index for ${file.name}", e)
                    null
                }
                Log.i(TAG, "Index points=${index?.positions?.size ?: 0} durationMs=${(index?.durationUs ?: 0) / 1000} " +
                    "in ${(System.nanoTime() - start) / 1_000_000} ms")
                if (index != null && !isReleased) {
                    val durationUs = if (knownDurationUs != C.TIME_UNSET && knownDurationUs > 0) knownDurationUs else index.durationUs
                    // Media3 takes a new map at any time, from any thread.
                    output.seekMap(IndexSeekMap(index.positions, index.timesUs, durationUs))
                }
            }, "OMVideoIndex").start()
        }
    }

    companion object {
        private const val TAG = "OMVideoIndex"
    }
}
