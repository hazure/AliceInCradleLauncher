package com.aliceincradle.launcher.display

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XvfbFbdirFrameSourceTest {

    @Test
    fun parsesBigEndianXwdV7HeaderAndPatchesLittleEndianAlpha() {
        val root = Files.createTempDirectory("aicl-xwd-v7-test").toFile()
        try {
            val fbFile = File(root, "Xvfb_screen0")
            val width = 4
            val height = 2
            val headerSize = 160
            val ncolors = 256
            val bytesPerLine = width * 4
            val pixelOffset = headerSize + ncolors * 12

            val initialPixels = intArrayOf(
                0x00112233, 0x00445566, 0x00778899, 0x00AABBCC,
                0x00010203, 0x00102030, 0x00405060, 0x00FEDCBA
            )
            writeXwdV7File(
                target = fbFile,
                headerSize = headerSize,
                fileVersion = 7,
                width = width,
                height = height,
                byteOrder = 0,
                bitsPerPixel = 32,
                bytesPerLine = bytesPerLine,
                ncolors = ncolors,
                pixels = initialPixels
            )

            XvfbFbdirFrameSource(fbFile).use { source ->
                assertTrue(source.isAvailable())
                val header = source.readHeader()
                assertNotNull(header)
                assertEquals(width, header!!.width)
                assertEquals(height, header.height)
                assertEquals(32, header.bitsPerPixel)
                assertEquals(bytesPerLine, header.bytesPerLine)
                assertEquals(pixelOffset.toLong(), header.pixelOffset)

                val out = IntArray(width * height)
                val readInfo = source.readFrameArgb(out)
                assertNotNull(readInfo)
                for (i in initialPixels.indices) {
                    assertEquals(initialPixels[i] or 0xFF000000.toInt(), out[i])
                }

                // Update pixel in-place and confirm mapped read sees updated content
                val updatedPixel = 0x00CAFEE1
                RandomAccessFile(fbFile, "rw").use { raf ->
                    val patchBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    patchBuf.putInt(updatedPixel)
                    raf.seek(pixelOffset.toLong())
                    raf.write(patchBuf.array())
                }
                val readAfterUpdate = source.readFrameArgb(out)
                assertNotNull(readAfterUpdate)
                assertEquals(updatedPixel or 0xFF000000.toInt(), out[0])
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun supportsStridedBytesPerLineAndRejectsInvalidHeaders() {
        val root = Files.createTempDirectory("aicl-xwd-stride-test").toFile()
        try {
            val missing = File(root, "missing_screen0")
            XvfbFbdirFrameSource(missing).use { missingSource ->
                assertFalse(missingSource.isAvailable())
                assertNull(missingSource.readHeader())
            }

            val stridedFile = File(root, "Xvfb_strided")
            val width = 2
            val height = 2
            val bytesPerLine = 16 // 8 bytes pixel + 8 bytes stride padding
            writeXwdV7File(
                target = stridedFile,
                headerSize = 100,
                fileVersion = 7,
                width = width,
                height = height,
                byteOrder = 0,
                bitsPerPixel = 32,
                bytesPerLine = bytesPerLine,
                ncolors = 0,
                pixels = intArrayOf(0x0000FF00, 0x00FF0000, 0x000000FF, 0x00FFFFFF)
            )
            XvfbFbdirFrameSource(stridedFile).use { source ->
                val out = IntArray(width * height)
                val info = source.readFrameArgb(out)
                assertNotNull(info)
                assertEquals(0xFF00FF00.toInt(), out[0])
                assertEquals(0xFFFF0000.toInt(), out[1])
                assertEquals(0xFF0000FF.toInt(), out[2])
                assertEquals(0xFFFFFFFF.toInt(), out[3])
            }

            val badVersionFile = File(root, "Xvfb_badver")
            writeXwdV7File(
                target = badVersionFile,
                headerSize = 100,
                fileVersion = 6,
                width = 2,
                height = 2,
                byteOrder = 0,
                bitsPerPixel = 32,
                bytesPerLine = 8,
                ncolors = 0,
                pixels = intArrayOf(1, 2, 3, 4)
            )
            XvfbFbdirFrameSource(badVersionFile).use { badSource ->
                assertNull(badSource.readHeader())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun writeXwdV7File(
        target: File,
        headerSize: Int,
        fileVersion: Int,
        width: Int,
        height: Int,
        byteOrder: Int,
        bitsPerPixel: Int,
        bytesPerLine: Int,
        ncolors: Int,
        pixels: IntArray
    ) {
        val pixelOffset = headerSize + ncolors * 12
        val totalSize = pixelOffset + bytesPerLine * height
        val raw = ByteArray(totalSize)
        val hdr = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        hdr.putInt(0, headerSize)
        hdr.putInt(4, fileVersion)
        hdr.putInt(8, 2) // ZPixmap
        hdr.putInt(12, 24)
        hdr.putInt(16, width)
        hdr.putInt(20, height)
        hdr.putInt(28, byteOrder)
        hdr.putInt(44, bitsPerPixel)
        hdr.putInt(48, bytesPerLine)
        hdr.putInt(76, ncolors)

        val pxBuf = ByteBuffer.wrap(raw).order(
            if (byteOrder == 1) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        )
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = pixelOffset + y * bytesPerLine + x * 4
                pxBuf.putInt(offset, pixels[y * width + x])
            }
        }
        target.writeBytes(raw)
    }
}
