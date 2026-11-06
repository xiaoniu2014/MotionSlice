package com.hongw.motionphoto.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import com.hongw.motionphoto.planning.TimeRange
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max

data class VideoInfo(
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val mime: String
)

object ClipMuxer {
    private val allowedVideoMimes = setOf(
        MediaFormat.MIMETYPE_VIDEO_AVC,
        MediaFormat.MIMETYPE_VIDEO_HEVC,
        MediaFormat.MIMETYPE_VIDEO_AV1
    )

    fun readVideoInfo(context: Context, uri: Uri): VideoInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: error("无法读取视频时长")
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: error("无法读取视频宽度")
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: error("无法读取视频高度")
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            return VideoInfo(durationMs * 1_000, width, height, rotation, mime)
        } finally {
            retriever.release()
        }
    }

    fun snapToKeyframes(context: Context, uri: Uri, ideal: List<Long>): List<Long> {
        if (ideal.size <= 2) return ideal
        val extractor = createExtractor(context, uri)
        try {
            val videoTrack = findVideoTrack(extractor)
            extractor.selectTrack(videoTrack)
            val duration = ideal.last()
            val result = mutableListOf(0L)
            ideal.drop(1).dropLast(1).forEach { requested ->
                extractor.seekTo(requested, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val snapped = extractor.sampleTime
                val previous = result.last()
                // Avoid zero-length clips on sources with sparse keyframes.
                if (snapped > previous + 100_000 && snapped < duration - 100_000) result += snapped
            }
            result += duration
            return result.distinct().sorted()
        } finally {
            extractor.release()
        }
    }

    fun mux(
        context: Context,
        uri: Uri,
        range: TimeRange,
        output: File,
        rotation: Int,
        keepAudio: Boolean
    ) {
        val extractor = createExtractor(context, uri)
        var muxer: MediaMuxer? = null
        try {
            val selected = mutableMapOf<Int, Int>()
            var maxInputSize = 1_048_576
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val keep = when {
                    mime.startsWith("video/") -> {
                        require(mime in allowedVideoMimes) {
                            "暂不支持 $mime，请先将视频转为 H.264、H.265 或 AV1"
                        }
                        true
                    }
                    mime.startsWith("audio/") -> keepAudio && mime == MediaFormat.MIMETYPE_AUDIO_AAC
                    else -> false
                }
                if (keep) {
                    extractor.selectTrack(track)
                    maxInputSize = max(maxInputSize, format.intOrNull(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0)
                }
            }
            require((0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            }) { "文件中没有视频轨道" }

            output.parentFile?.mkdirs()
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || (keepAudio && mime == MediaFormat.MIMETYPE_AUDIO_AAC)) {
                    selected[track] = muxer.addTrack(format)
                }
            }
            require(selected.keys.any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            }) { "没有可封装的视频轨道" }
            muxer.start()

            extractor.seekTo(range.startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buffer = ByteBuffer.allocateDirect(maxInputSize.coerceAtMost(16 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            while (true) {
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0 || sampleTime >= range.endUs) break
                val inputTrack = extractor.sampleTrackIndex
                val outputTrack = selected[inputTrack]
                if (sampleTime >= range.startUs && outputTrack != null) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size > 0) {
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = sampleTime - range.startUs
                        info.flags = 0
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            info.flags = info.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                        }
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
                            info.flags = info.flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                        }
                        muxer.writeSampleData(outputTrack, buffer, info)
                    }
                }
                if (!extractor.advance()) break
            }
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            extractor.release()
        }
        require(output.exists() && output.length() > 0) { "视频片段输出失败" }
    }

    private fun createExtractor(context: Context, uri: Uri): MediaExtractor {
        val extractor = MediaExtractor()
        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: error("无法打开所选视频")
        descriptor.use {
            if (it.length >= 0) extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            else extractor.setDataSource(it.fileDescriptor)
        }
        return extractor
    }

    private fun findVideoTrack(extractor: MediaExtractor): Int =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        } ?: error("文件中没有视频轨道")

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null
}
