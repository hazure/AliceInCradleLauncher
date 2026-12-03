package com.aliceincradle.launcher.display

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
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
class WaylandInputAndViewportTest {

    @Test
    fun fitCenterLandscapePillarboxMappingAndBlackBarClamping() {
        // 2400x1080 landscape screen displaying 1280x720 (16:9) -> scaled 1920x1080, left/right 240px pillarbox
        val vp = DisplayViewportMapper.computeAspectFitViewport(2400f, 1080f, 1280f, 720f)
        assertEquals(240f, vp.left, 0.5f)
        assertEquals(0f, vp.top, 0.5f)
        assertEquals(2160f, vp.right, 0.5f)
        assertEquals(1080f, vp.bottom, 0.5f)

        // Left black bar clamps to normX=0.0
        val leftBar = DisplayViewportMapper.mapTouchToNormalized(50f, 540f, vp)
        assertFalse(leftBar.insideViewport)
        assertEquals(0f, leftBar.normX, 1e-4f)
        assertEquals(0.5f, leftBar.normY, 1e-4f)

        // Right black bar clamps to normX=1.0
        val rightBar = DisplayViewportMapper.mapTouchToNormalized(2350f, 1080f, vp)
        assertFalse(rightBar.insideViewport)
        assertEquals(1f, rightBar.normX, 1e-4f)
        assertEquals(1f, rightBar.normY, 1e-4f)

        // Exact center inside viewport maps to (0.5, 0.5)
        val center = DisplayViewportMapper.mapTouchToNormalized(1200f, 540f, vp)
        assertTrue(center.insideViewport)
        assertEquals(0.5f, center.normX, 1e-4f)
        assertEquals(0.5f, center.normY, 1e-4f)
    }

    @Test
    fun fitCenterPortraitLetterboxMappingAndBlackBarClamping() {
        // 1080x2400 portrait screen displaying 1280x720 -> scaled 1080x607.5, top/bottom letterbox
        val vp = DisplayViewportMapper.computeAspectFitViewport(1080f, 2400f, 1280f, 720f)
        assertEquals(0f, vp.left, 0.5f)
        assertEquals(1080f, vp.right, 0.5f)
        assertEquals(607.5f, vp.height, 0.5f)
        assertEquals(896.25f, vp.top, 0.5f)

        // Top black bar clamps to normY=0.0
        val topBar = DisplayViewportMapper.mapTouchToNormalized(540f, 100f, vp)
        assertFalse(topBar.insideViewport)
        assertEquals(0.5f, topBar.normX, 1e-4f)
        assertEquals(0f, topBar.normY, 1e-4f)

        // Bottom black bar clamps to normY=1.0
        val bottomBar = DisplayViewportMapper.mapTouchToNormalized(540f, 2300f, vp)
        assertFalse(bottomBar.insideViewport)
        assertEquals(0.5f, bottomBar.normX, 1e-4f)
        assertEquals(1f, bottomBar.normY, 1e-4f)
    }

    @Test
    fun dacInputEventEncodesTouchAndKeyEventsToNdjson() {
        val touchEv = DacInputEvent(
            type = DacInputEvent.TYPE_TOUCH_DOWN,
            sessionId = "sess-in",
            pointerId = 0,
            normX = 0.25f,
            normY = 0.75f,
            pressure = 1.0f,
            timestampMs = 12345L
        )
        val touchJson = JSONObject(touchEv.toNdjsonLine())
        assertEquals("touch_down", touchJson.getString("type"))
        assertEquals("sess-in", touchJson.getString("sessionId"))
        assertEquals(0.25, touchJson.getDouble("normX"), 1e-4)
        assertEquals(0.75, touchJson.getDouble("normY"), 1e-4)

        val keyDown = DacInputEvent.fromKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER), "sess-in")
        assertNotNull(keyDown)
        val keyJson = JSONObject(keyDown!!.toNdjsonLine())
        assertEquals("key_down", keyJson.getString("type"))
        assertEquals(28, keyJson.getInt("keyCode"))

        val keyUp = DacInputEvent.fromKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z), "sess-in")
        assertNotNull(keyUp)
        val keyUpJson = JSONObject(keyUp!!.toNdjsonLine())
        assertEquals("key_up", keyUpJson.getString("type"))
        assertEquals(44, keyUpJson.getInt("keyCode"))
    }
}
