package com.aliceincradle.launcher.display

import androidx.test.ext.junit.runners.AndroidJUnit4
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
}
