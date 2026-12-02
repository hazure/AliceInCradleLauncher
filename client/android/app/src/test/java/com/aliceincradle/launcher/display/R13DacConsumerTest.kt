package com.aliceincradle.launcher.display

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class R13DacConsumerTest {

    @Test
    fun parsesControlMessagesAndBuildsConsumerSubscribeJson() {
        val subJson = JSONObject(DacDisplayControlMessage.buildConsumerSubscribeJson("sess-r13"))
        assertEquals("consumer_subscribe", subJson.getString("type"))
        assertEquals("sess-r13", subJson.getString("sessionId"))
        assertFalse(subJson.has("session_id"))

        val parsed = DacDisplayControlMessage.parseOrNull(
            """{"type":"surface_resize","session_id":"s-2","width":1920,"height":1080,"format":"RGBA8888","has_fd":true}"""
        )
        assertNotNull(parsed)
        assertEquals("surface_resize", parsed!!.type)
        assertEquals("s-2", parsed.sessionId)
        assertEquals(1920, parsed.width)
        assertEquals(1080, parsed.height)
        assertTrue(parsed.hasFd)
    }

    @Test
    fun dispatchMessageEnforcesSingleFdOwnershipAndClosesOnFailureOrMalformedJson() {
        val clientWithConsumer = DacDisplaySocketClient(
            displaySocketPath = "/cache/dac/test.sock",
            sessionId = "s-fd-close",
            fdConsumer = object : ShmFdFrameConsumer {
                override fun onFrameFd(fd: FileDescriptor, message: DacDisplayControlMessage): Boolean = true
                override fun close() {}
            }
        )
        var closeCount1 = 0
        clientWithConsumer.dispatchMessage(
            msg = DacDisplayControlMessage(type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED, hasFd = true),
            fds = arrayOf(FileDescriptor(), FileDescriptor()),
            fdCloser = { fds -> if (fds != null) closeCount1 += fds.size }
        )
        // Primary FD owned/closed by consumer; only the 1 extra FD is closed by dispatchMessage
        assertEquals(1, closeCount1)

        var badJsonClosed = 0
        clientWithConsumer.dispatchRawLine(
            rawLine = "{not-valid-json",
            fds = arrayOf(FileDescriptor()),
            fdCloser = { fds -> if (fds != null) badJsonClosed += fds.size }
        )
        assertEquals(1, badJsonClosed)

        val throwingClient = DacDisplaySocketClient(
            displaySocketPath = "/cache/dac/test.sock",
            sessionId = "s-fd-throw",
            fdConsumer = object : ShmFdFrameConsumer {
                override fun onFrameFd(fd: FileDescriptor, message: DacDisplayControlMessage): Boolean {
                    throw IllegalStateException("decode failed")
                }
                override fun close() {}
            }
        )
        var closeCount2 = 0
        throwingClient.dispatchMessage(
            msg = DacDisplayControlMessage(type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED, hasFd = true),
            fds = arrayOf(FileDescriptor(), FileDescriptor()),
            fdCloser = { fds -> if (fds != null) closeCount2 += fds.size }
        )
        assertEquals(2, closeCount2)

        val noConsumerClient = DacDisplaySocketClient(
            displaySocketPath = "/cache/dac/test.sock",
            sessionId = "s-fd-none",
            fdConsumer = null
        )
        var closeCount3 = 0
        noConsumerClient.dispatchMessage(
            msg = DacDisplayControlMessage(type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED, hasFd = true),
            fds = arrayOf(FileDescriptor()),
            fdCloser = { fds -> if (fds != null) closeCount3 += fds.size }
        )
        assertEquals(1, closeCount3)
    }

    @Test
    fun dacDisplayFrameSourceMapsShmFdAndDelegatesToAhbPresenter() {
        val root = Files.createTempDirectory("aicl-r13-shm-fd").toFile()
        try {
            val shmFile = File(root, "frame.raw")
            val width = 2
            val height = 2
            // RGBA8888 bytes [R, G, B, A] -> Android ARGB_8888 0xFFRRGGBB (no R/B swap)
            val rgbaBytes = byteArrayOf(
                0xFF.toByte(), 0x11, 0x22, 0xFF.toByte(),
                0x11, 0x22, 0x33, 0xFF.toByte(),
                0x44, 0x55, 0x66, 0xFF.toByte(),
                0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xFF.toByte()
            )
            val expectedArgb = intArrayOf(
                0xFFFF1122.toInt(),
                0xFF112233.toInt(),
                0xFF445566.toInt(),
                0xFFAABBCC.toInt()
            )
            FileOutputStream(shmFile).use { it.write(rgbaBytes) }

            val source = DacDisplayFrameSource(
                displaySocketPath = "/cache/dac/test.sock",
                sessionId = "s-fd",
                autoConnect = false
            )
            source.handleControlMessage(
                DacDisplayControlMessage(
                    type = DacDisplayControlMessage.TYPE_SURFACE_READY,
                    sessionId = "s-fd",
                    width = width,
                    height = height
                )
            )
            FileInputStream(shmFile).use { fis ->
                assertTrue(
                    source.onFrameFd(
                        fis.fd,
                        DacDisplayControlMessage(
                            type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED,
                            sessionId = "s-fd",
                            width = width,
                            height = height,
                            format = "RGBA8888",
                            hasFd = true
                        )
                    )
                )
            }

            val out = IntArray(4)
            val info = source.readFrameArgb(out)
            assertNotNull(info)
            assertEquals(2, info!!.width)
            assertEquals(2, info.height)
            for (i in expectedArgb.indices) {
                assertEquals(expectedArgb[i], out[i])
            }
            assertEquals(1L, source.currentStats().frameCount)

            // surface_resize must atomically clear stale pixel snapshot
            source.handleControlMessage(
                DacDisplayControlMessage(
                    type = DacDisplayControlMessage.TYPE_SURFACE_RESIZE,
                    sessionId = "s-fd",
                    width = 1,
                    height = 1
                )
            )
            assertEquals(null, source.readFrameArgb(IntArray(4)))

            // Non-finite touch values must not throw JSONException
            val nanJson = JSONObject(
                DacInputEvent(
                    type = DacInputEvent.TYPE_TOUCH_MOVE,
                    sessionId = "s-fd",
                    pointerId = 0,
                    normX = Float.NaN,
                    normY = Float.POSITIVE_INFINITY,
                    pressure = Float.NaN
                ).toNdjsonLine()
            )
            assertEquals(0.0, nanJson.getDouble("normX"), 1e-6)
            assertEquals(0.0, nanJson.getDouble("normY"), 1e-6)
            assertEquals(1.0, nanJson.getDouble("pressure"), 1e-6)

            // Verify AhbNativeSurfacePresenter hook takes precedence when provided
            var presenterCalled = false
            val presenterSource = DacDisplayFrameSource(
                displaySocketPath = "/cache/dac/test.sock",
                sessionId = "s-ahb",
                ahbPresenter = object : AhbNativeSurfacePresenter {
                    override fun presentAhbFd(fd: FileDescriptor, width: Int, height: Int, format: String): Boolean {
                        presenterCalled = width == 1280 && height == 720
                        return true
                    }
                },
                autoConnect = false
            )
            FileInputStream(shmFile).use { fis2 ->
                assertTrue(
                    presenterSource.onFrameFd(
                        fis2.fd,
                        DacDisplayControlMessage(
                            type = DacDisplayControlMessage.TYPE_FRAME_PRESENTED,
                            width = 1280,
                            height = 720
                        )
                    )
                )
            }
            assertTrue(presenterCalled)
            assertEquals(1L, presenterSource.currentStats().frameCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun factoryPrefersDacAndFallsBackToXvfbAndParsesLaunchParams() {
        val dacSource = DisplayFrameSourceFactory.createFromPath(
            displayKind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
            framebufferPath = "/cache/shm/Xvfb_screen0",
            isActive = true,
            displaySocketPath = "/cache/dac/bionic-display.sock",
            sessionId = "bionic-1"
        )
        assertTrue(dacSource is DacDisplayFrameSource)
        dacSource?.close()

        val xvfbSource = DisplayFrameSourceFactory.createFromPath(
            displayKind = RuntimeDisplayDescriptor.KIND_XVFB_FBDIR,
            framebufferPath = "/cache/shm/Xvfb_screen0",
            isActive = true,
            displaySocketPath = null,
            sessionId = ""
        )
        assertTrue(xvfbSource is XvfbFbdirFrameSource)
        assertFalse(xvfbSource is DacDisplayFrameSource)
        xvfbSource?.close()

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = GameDisplayActivity.createIntent(
            context = context,
            displayKind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
            framebufferPath = null,
            inputSocketPath = "/cache/dac/in.sock",
            sessionId = "s-13",
            displaySocketPath = "/cache/dac/disp.sock",
            transport = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC
        )
        val params = GameDisplayActivity.parseLaunchParams(intent)
        assertEquals("/cache/dac/disp.sock", params.displaySocketPath)
        assertEquals("/cache/dac/in.sock", params.inputSocketPath)
        assertEquals(RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC, params.transport)
        assertEquals("s-13", params.sessionId)
        assertTrue(params.usesDacDisplay())
        assertEquals(RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC, params.resolvedTransport())

        // Verify dynamic DisplayFrameSourceFactory register/unregister
        val customKey = "custom_r13_test"
        DisplayFrameSourceFactory.register(customKey) { desc, _ ->
            DacDisplayFrameSource(desc.displaySocketPath ?: "/tmp/custom.sock", desc.sessionId, autoConnect = false)
        }
        try {
            assertTrue(DisplayFrameSourceFactory.listRegisteredKeys().contains(customKey))
        } finally {
            DisplayFrameSourceFactory.unregister(customKey)
        }
        assertFalse(DisplayFrameSourceFactory.listRegisteredKeys().contains(customKey))
    }
}
