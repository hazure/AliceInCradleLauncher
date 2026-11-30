package com.aliceincradle.launcher.brand

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** Pixel-level guard for the generated launcher / notification / splash assets. */
@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class BrandIconPixelTest {
    private val res = File("src/main/res")

    private fun alphaOf(argb: Int) = argb ushr 24

    private fun load(rel: String): Bitmap =
        BitmapFactory.decodeFile(File(res, rel).absolutePath) ?: throw AssertionError("unreadable $rel")

    private fun contentRatio(img: Bitmap): Pair<Double, Double> {
        var minX = img.width
        var minY = img.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until img.height) for (x in 0 until img.width) {
            if (alphaOf(img.getPixel(x, y)) > 0) {
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) return 0.0 to 0.0
        return (maxX + 1 - minX).toDouble() / img.width to (maxY + 1 - minY).toDouble() / img.height
    }

    @Test
    fun splashAndAdaptiveIconsPreserveOriginalSizeAndProportion() {
        val splash = load("drawable-nodpi/ic_splash_aicl.png")
        assertEquals(1152, splash.width)
        assertEquals(1152, splash.height)
        val (sw, sh) = contentRatio(splash)
        assertTrue("splash width ratio $sw", sw in 0.40..0.48)
        assertTrue("splash height ratio $sh", sh in 0.28..0.36)

        for (name in listOf("ic_launcher_foreground", "ic_launcher_monochrome", "ic_brand_logo", "ic_brand_logo_light")) {
            val size = if (name.startsWith("ic_brand")) 512 else 432
            val img = load("drawable-nodpi/$name.png")
            assertEquals(size, img.width)
            assertEquals(size, img.height)
            val (w, h) = contentRatio(img)
            assertTrue("$name width ratio $w", w in 0.40..0.48)
            assertTrue("$name height ratio $h", h in 0.28..0.36)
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
        val (w, h) = contentRatio(load("drawable-xxxhdpi/ic_stat_aicl.png"))
        assertTrue("ic_stat_aicl width ratio $w", w in 0.75..0.88)
        assertTrue("ic_stat_aicl height ratio $h", h in 0.50..0.70)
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
        var minX = img.width
        var maxX = -1
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val argb = img.getPixel(x, y)
            assertEquals(255, alphaOf(argb))
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            if (r > 15 || g > 15 || b > 15) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
        }
        val ratio = (maxX + 1 - minX).toDouble() / img.width
        assertTrue("mipmap-xxxhdpi/ic_launcher non-bg width ratio $ratio", ratio in 0.40..0.48)

        val colors = File(res, "values/colors.xml").readText()
        assertTrue(Regex("""name="ic_launcher_background">#[0-9A-Fa-f]{6}<""").containsMatchIn(colors))
    }
}
