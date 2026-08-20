package com.hongw.motionphoto.conversion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

object CoverProcessor {
    fun createJpeg(context: Context, uri: Uri, width: Int, height: Int, output: File) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val safeWidth = width.coerceIn(480, 2160)
            val safeHeight = height.coerceIn(480, 2160)
            val ratio = max(
                info.size.width.toFloat() / (safeWidth * 2),
                info.size.height.toFloat() / (safeHeight * 2)
            )
            if (ratio > 1f) decoder.setTargetSampleSize(ratio.toInt().coerceAtLeast(1))
        }
        writeCropped(bitmap, width, height, output)
    }

    fun createJpegFromVideoFile(
        videoFile: File,
        width: Int,
        height: Int,
        output: File
    ) {
        val retriever = MediaMetadataRetriever()
        val bitmap = try {
            retriever.setDataSource(videoFile.absolutePath)
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: error("无法从视频提取默认封面")
        } finally {
            retriever.release()
        }
        // MediaMetadataRetriever already applies the MP4 orientation matrix on OPPO.
        // Rotating again here would create the enlarged/sideways cover seen in v0.1.
        writeCropped(bitmap, width, height, output)
    }

    private fun writeCropped(bitmap: Bitmap, width: Int, height: Int, output: File) {
        val safeWidth = width.coerceIn(480, 2160)
        val safeHeight = height.coerceIn(480, 2160)
        val result = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(android.graphics.Color.BLACK)
        val sourceRatio = bitmap.width.toFloat() / bitmap.height
        val targetRatio = safeWidth.toFloat() / safeHeight
        val crop = if (sourceRatio > targetRatio) {
            val cropWidth = (bitmap.height * targetRatio).toInt()
            val left = (bitmap.width - cropWidth) / 2
            Rect(left, 0, left + cropWidth, bitmap.height)
        } else {
            val cropHeight = (bitmap.width / targetRatio).toInt()
            val top = (bitmap.height - cropHeight) / 2
            Rect(0, top, bitmap.width, top + cropHeight)
        }
        canvas.drawBitmap(
            bitmap,
            crop,
            RectF(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat()),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        output.parentFile?.mkdirs()
        FileOutputStream(output).use {
            require(result.compress(Bitmap.CompressFormat.JPEG, 94, it)) { "封面图片生成失败" }
        }
        bitmap.recycle()
        result.recycle()
    }
}
