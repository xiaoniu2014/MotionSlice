package com.hongw.motionphoto.conversion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class MotionPhotoPackagerTest {
    @Test
    fun appendsMp4AndWritesBothMetadataVariants() {
        val directory = Files.createTempDirectory("motion-photo-test").toFile()
        try {
            val jpeg = File(directory, "cover.jpg").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 0xFF.toByte(), 0xD9.toByte()))
            }
            val mp4 = File(directory, "clip.mp4").apply {
                writeBytes(byteArrayOf(0, 0, 0, 20) + "ftypisom".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
            }
            val result = File(directory, "TEST_MP.jpg")

            MotionPhotoPackager.packageFile(jpeg, mp4, result)

            val bytes = result.readBytes()
            val text = String(bytes, StandardCharsets.UTF_8)
            assertTrue(text.contains("GCamera:MotionPhoto=\"1\""))
            assertTrue(text.contains("OpCamera:OLivePhotoVersion=\"2\""))
            assertTrue(text.contains("OpCamera:VideoLength=\"20\""))
            assertTrue(text.contains("oplus_10485792"))
            assertEquals("ftyp", String(bytes, bytes.size - mp4.length().toInt() + 4, 4, StandardCharsets.US_ASCII))
        } finally {
            directory.deleteRecursively()
        }
    }
}
