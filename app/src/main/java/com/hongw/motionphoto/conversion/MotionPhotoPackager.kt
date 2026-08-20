package com.hongw.motionphoto.conversion

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

object MotionPhotoPackager {
    private val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.US_ASCII)

    fun packageFile(jpeg: File, mp4: File, output: File) {
        require(jpeg.length() > 4) { "封面 JPEG 无效" }
        require(mp4.length() > 16) { "视频片段无效" }
        val xmp = buildXmp(mp4.length()).toByteArray(StandardCharsets.UTF_8)
        val exif = buildOppoExif()
        val payloadLength = xmpHeader.size + xmp.size
        require(payloadLength + 2 <= 65_535) { "XMP 元数据过大" }

        BufferedInputStream(FileInputStream(jpeg)).use { imageInput ->
            require(imageInput.read() == 0xFF && imageInput.read() == 0xD8) { "封面不是 JPEG 文件" }
            BufferedOutputStream(FileOutputStream(output)).use { out ->
                out.write(0xFF)
                out.write(0xD8)
                writeApp1(out, exif)
                out.write(0xFF)
                out.write(0xE1)
                val app1Length = payloadLength + 2
                out.write((app1Length ushr 8) and 0xFF)
                out.write(app1Length and 0xFF)
                out.write(xmpHeader)
                out.write(xmp)
                imageInput.copyTo(out)
                BufferedInputStream(FileInputStream(mp4)).use { it.copyTo(out) }
            }
        }
        verify(output, mp4.length())
    }

    private fun writeApp1(out: BufferedOutputStream, payload: ByteArray) {
        val length = payload.size + 2
        require(length <= 65_535) { "EXIF 元数据过大" }
        out.write(0xFF)
        out.write(0xE1)
        out.write((length ushr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(payload)
    }

    /** Minimal valid EXIF block containing the marker required by ColorOS Gallery. */
    private fun buildOppoExif(): ByteArray {
        val marker = "oplus_10485792".toByteArray(StandardCharsets.US_ASCII)
        val userComment = "ASCII\u0000\u0000\u0000".toByteArray(StandardCharsets.US_ASCII) + marker
        val tiffSize = 44 + userComment.size
        val tiff = ByteBuffer.allocate(tiffSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('I'.code.toByte())
            put('I'.code.toByte())
            putShort(42)
            putInt(8) // IFD0 offset
            putShort(1) // IFD0 entries
            putShort(0x8769.toShort()) // ExifIFDPointer
            putShort(4) // LONG
            putInt(1)
            putInt(26) // Exif IFD offset
            putInt(0) // next IFD
            putShort(1) // Exif IFD entries
            putShort(0x9286.toShort()) // UserComment
            putShort(7) // UNDEFINED
            putInt(userComment.size)
            putInt(44) // UserComment data offset
            putInt(0) // next Exif IFD
            put(userComment)
        }.array()
        return "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII) + tiff
    }

    private fun buildXmp(videoLength: Long): String {
        val packetBom = 0xFEFF.toChar()
        return """
        <?xpacket begin="$packetBom" id="W5M0MpCehiHzreSzNTczkc9d"?>
        <x:xmpmeta xmlns:x="adobe:ns:meta/">
          <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <rdf:Description rdf:about=""
              xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
              xmlns:Container="http://ns.google.com/photos/1.0/container/"
              xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
              xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
              GCamera:MotionPhoto="1"
              GCamera:MotionPhotoVersion="1"
              GCamera:MotionPhotoPresentationTimestampUs="0"
              OpCamera:MotionPhotoPrimaryPresentationTimestampUs="0"
              OpCamera:MotionPhotoOwner="oplus"
              OpCamera:OLivePhotoVersion="2"
              OpCamera:VideoLength="$videoLength">
              <Container:Directory>
                <rdf:Seq>
                  <rdf:li rdf:parseType="Resource">
                    <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
                  </rdf:li>
                  <rdf:li rdf:parseType="Resource">
                    <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength" Item:Padding="0"/>
                  </rdf:li>
                </rdf:Seq>
              </Container:Directory>
            </rdf:Description>
          </rdf:RDF>
        </x:xmpmeta>
        <?xpacket end="w"?>
    """.trimIndent()
    }

    private fun verify(file: File, videoLength: Long) {
        require(file.length() > videoLength) { "实况照片文件长度异常" }
        FileInputStream(file).use { input ->
            val skipped = input.skip(file.length() - videoLength)
            require(skipped == file.length() - videoLength) { "无法定位实况视频" }
            val header = ByteArray(12)
            require(input.read(header) == header.size) { "无法读取实况视频头" }
            val type = String(header, 4, 4, StandardCharsets.US_ASCII)
            require(type == "ftyp") { "附加视频不是有效 MP4（缺少 ftyp）" }
        }
    }
}
