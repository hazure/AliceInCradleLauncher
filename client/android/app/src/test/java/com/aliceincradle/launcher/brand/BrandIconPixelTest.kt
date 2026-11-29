package com.aliceincradle.launcher.brand

import java.io.File
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pixel-level guard for the generated launcher / notification / splash assets. */
@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class BrandIconPixelTest {
    private val res = File("src/main/res")

    private fun alphaOf(argb: Int) = argb ushr 24

    private fun load(rel: String) =
        BitmapFactory.decodeFile(File(res, rel).absolutePath) ?: throw AssertionError("unreadable $rel")

    @Test
    fun launcherForegroundAndMonochromeStayInsideSafeCircle() {
        for (name in listOf("ic_launcher_foreground", "ic_launcher_monochrome")) {
            val img = load("drawable-nodpi/$name.png")
            assertEquals(432, img.width)
            assertEquals(432, img.height)
            var maxR = 0.0
            for (y in 0 until img.height) for (x in 0 until img.width) {
                if (alphaOf(img.getPixel(x, y)) > 0) maxR = maxOf(maxR, hypot(x + 0.5 - 216.0, y + 0.5 - 216.0))
            }
            assertTrue("$name radius $maxR exceeds 138+1", maxR <= 139.0)
        }
    }

    @Test
    fun monochromeAndStatIconsAreTransparentPureWhite() {
        val files = listOf("drawable-nodpi/ic_launcher_monochrome.png") +
            listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi").map { "drawable-$it/ic_stat_aicl.png" }
        for (rel in files) {
            val img = load(rel)
            var transparent = false
            var visible = false
            for (y in 0 until img.height) for (x in 0 until img.width) {
                val argb = img.getPixel(x, y)
                if (alphaOf(argb) == 0) transparent = true
                else {
                    visible = true
                    assertEquals("$rel must be white", 0xFFFFFF, argb and 0xFFFFFF)
                }
            }
            assertTrue("$rel needs transparent background", transparent)
            assertTrue("$rel must have visible pixels", visible)
        }
    }

    @Test
    fun densityIconSizesAreExact() {
        val legacy = mapOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)
        val stat = mapOf("mdpi" to 24, "hdpi" to 36, "xhdpi" to 48, "xxhdpi" to 72, "xxxhdpi" to 96)
        for ((d, s) in legacy) for (n in listOf("ic_launcher", "ic_launcher_round")) {
            val img = load("mipmap-$d/$n.png")
            assertEquals("$d/$n", s, img.width)
            assertEquals("$d/$n", s, img.height)
        }
        for ((d, s) in stat) assertEquals(s, load("drawable-$d/ic_stat_aicl.png").width)
    }

    @Test
    fun legacyIconsAreFullyOpaqueAndBackgroundColorIsOpaqueToken() {
        val img = load("mipmap-xxxhdpi/ic_launcher.png")
        for (y in 0 until img.height) for (x in 0 until img.width) assertEquals(255, alphaOf(img.getPixel(x, y)))
        val colors = File(res, "values/colors.xml").readText()
        assertTrue(Regex("""name="ic_launcher_background">#[0-9A-Fa-f]{6}<""").containsMatchIn(colors))
    }
}
