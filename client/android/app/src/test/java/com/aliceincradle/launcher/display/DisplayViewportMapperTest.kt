package com.aliceincradle.launcher.display

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.AiclApplication
import java.io.BufferedReader
import java.io.File
import java.io.StringReader
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class DisplayViewportMapperTest {

    @Test
    fun deductsPillarboxBlackBarsAndNormalizesCoordinates() {
        // Surface 2400x1080 (20:9), Frame 1280x720 (16:9 -> 1920x1080 centered, 240px pillarbox each side)
        val viewport = DisplayViewportMapper.computeAspectFitViewport(
            surfaceWidth = 2400f,
            surfaceHeight = 1080f,
            frameWidth = 1280f,
            frameHeight = 720f
        )
        assertEquals(240f, viewport.left, 0.01f)
        assertEquals(0f, viewport.top, 0.01f)
        assertEquals(2160f, viewport.right, 0.01f)
        assertEquals(1080f, viewport.bottom, 0.01f)

        val center = DisplayViewportMapper.mapTouchToNormalized(1200f, 540f, viewport)
        assertTrue(center.insideViewport)
        assertEquals(0.5f, center.normX, 0.001f)
        assertEquals(0.5f, center.normY, 0.001f)

        val leftBar = DisplayViewportMapper.mapTouchToNormalized(100f, 540f, viewport)
        assertFalse(leftBar.insideViewport)
        assertEquals(0f, leftBar.normX, 0.001f)
        assertEquals(0.5f, leftBar.normY, 0.001f)

        val rightEdge = DisplayViewportMapper.mapTouchToNormalized(2350f, 1080f, viewport)
        assertFalse(rightEdge.insideViewport)
        assertEquals(1f, rightEdge.normX, 0.001f)
        assertEquals(1f, rightEdge.normY, 0.001f)
    }

    @Test
    fun deductsLetterboxBlackBarsAndFormatsDacInputEventNdjson() {
        // Surface 1080x1080, Frame 1280x720 -> 1080x607.5 centered
        val viewport = DisplayViewportMapper.computeAspectFitViewport(1080f, 1080f, 1280f, 720f)
        assertTrue(viewport.top > 200f)
        assertEquals(1080f, viewport.width, 0.01f)

        val ev = DacInputEvent(
            type = DacInputEvent.TYPE_TOUCH_DOWN,
            sessionId = "s-99",
            pointerId = 2,
            normX = 0.25f,
            normY = 0.75f,
            pressure = 0.9f,
            timestampMs = 123456L
        )
        val json = JSONObject(ev.toNdjsonLine())
        assertEquals("touch_down", json.getString("type"))
        assertEquals("s-99", json.getString("sessionId"))
        assertEquals(2, json.getInt("pointerId"))
        assertEquals(0.25, json.getDouble("normX"), 0.001)
        assertEquals(0.75, json.getDouble("normY"), 0.001)
        assertEquals(123456L, json.getLong("timestampMs"))
    }

    @Test
    fun drainsDacInputAckLinesAndParsesGameDisplayParamsAndProcessIsolation() {
        assertTrue(DacTouchInputClient.drainAckLine(BufferedReader(StringReader("""{"ok":true}""" + "\n"))))
        var capturedErr = ""
        assertFalse(
            DacTouchInputClient.drainAckLine(
                BufferedReader(StringReader("""{"ok":false,"error":"out of range"}""" + "\n")),
                onError = { capturedErr = it }
            )
        )
        assertTrue(capturedErr.contains("out of range"))

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = GameDisplayActivity.createIntent(
            context = context,
            displayKind = "bionic_dac",
            framebufferPath = "",
            inputSocketPath = "/cache/dac/s-1.sock",
            sessionId = "s-1"
        )
        val params = GameDisplayActivity.parseLaunchParams(intent)
        assertEquals("bionic_dac", params.displayKind)
        assertEquals("", params.framebufferPath)
        assertEquals("/cache/dac/s-1.sock", params.inputSocketPath)
        assertEquals("s-1", params.sessionId)
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

        val tmpDir = Files.createTempDirectory("aicl-crash-store").toFile()
        try {
            val crashFile = File(tmpDir, "game_crash.log")
            GameCrashLogStore.writeCrash(
                crashLogFile = crashFile,
                processName = "com.aliceincradle.launcher:game",
                threadName = "main",
                throwable = IllegalStateException("simulated :game crash")
            )
            assertTrue(crashFile.isFile)
            val consumed = GameCrashLogStore.consumeCrashLog(crashFile)
            assertTrue(consumed?.contains("simulated :game crash") == true)
            assertFalse(crashFile.exists())
            assertEquals(null, GameCrashLogStore.consumeCrashLog(crashFile))
        } finally {
            tmpDir.deleteRecursively()
        }

        assertTrue(AiclApplication.isIsolatedGameProcess("com.aliceincradle.launcher:game"))
        assertFalse(AiclApplication.isIsolatedGameProcess("com.aliceincradle.launcher"))
        assertFalse(AiclApplication.isIsolatedGameProcess(null))
    }
}
