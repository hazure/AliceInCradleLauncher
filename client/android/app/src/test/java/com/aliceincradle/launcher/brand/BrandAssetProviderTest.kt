package com.aliceincradle.launcher.brand

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [34])
class BrandAssetProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val knownValidValidator: (android.content.res.Resources, Int) -> Boolean = { _, resId ->
        resId == R.drawable.ic_brand_logo ||
            resId == R.drawable.ic_brand_logo_light ||
            resId == R.drawable.ic_aicl_banner ||
            resId == R.drawable.ic_aicl_banner_light ||
            resId == R.drawable.ic_aicl_banner_dark ||
            resId == R.drawable.ic_stat_aicl ||
            resId == R.drawable.ic_brand_placeholder
    }

    @Test
    fun defaultPackResolvesRealResourcesIncludingBanner() {
        val provider = BrandAssetProvider(resourceValidator = knownValidValidator)
        val res = context.resources
        assertEquals(R.drawable.ic_brand_logo, provider.resolveLogoRes(res))
        assertEquals(R.drawable.ic_stat_aicl, provider.resolveNotificationIconRes(res))
        assertEquals(R.drawable.ic_brand_logo_light, provider.resolveLogoRes(res, light = true))
        assertEquals(R.drawable.ic_aicl_banner_light, provider.resolveBannerRes(res, light = true))
        assertEquals(R.drawable.ic_aicl_banner_dark, provider.resolveBannerRes(res, light = false))
    }

    @Test
    fun customBannerOverrideLoadsOrDegradesGracefully() {
        val file = File(tempFolder.root, "banner_override.png")
        val provider = BrandAssetProvider(customBannerFileProvider = { file })
        assertNull(provider.loadCustomBanner())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(provider.loadCustomBanner())

        val src = File("src/main/res/drawable-nodpi/ic_aicl_banner.png")
        file.writeBytes(src.readBytes())
        val decoded = provider.loadCustomBanner()
        assertNotNull(decoded)
        assertEquals(1600, decoded!!.width)
    }

    @Test
    fun dualThemeBannerAssetsHaveTargetDimensionsTransparencyAndCrimsonEmblem() {
        val lightFiles = listOf(
            File("src/main/res/drawable-nodpi/ic_aicl_banner.png"),
            File("src/main/res/drawable-nodpi/ic_aicl_banner_light.png")
        )
        val darkFiles = listOf(
            File("src/main/res/drawable-night-nodpi/ic_aicl_banner.png"),
            File("src/main/res/drawable-nodpi/ic_aicl_banner_dark.png")
        )
        (lightFiles + darkFiles).forEach { file ->
            assertTrue("Missing banner: ${file.path}", file.isFile)
            val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            assertNotNull("Banner unreadable: ${file.path}", bmp)
            assertEquals(1600, bmp!!.width)
            assertTrue(bmp.height in 450..470)
            // Corner must stay transparent after 8px anti-alias padding + Lanczos downscale
            assertEquals(0, bmp.getPixel(0, 0) ushr 24)
            assertEquals(0, bmp.getPixel(bmp.width - 1, bmp.height - 1) ushr 24)

            var foundCrimson = false
            var darkInkPixels = 0
            var lightInkPixels = 0
            for (y in 0 until bmp.height step 2) {
                for (x in 0 until bmp.width step 2) {
                    val argb = bmp.getPixel(x, y)
                    val a = argb ushr 24
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    if (a > 200) {
                        if (r >= 130 && g <= 60 && b <= 60) {
                            foundCrimson = true
                        } else if (r < 60 && g < 60 && b < 60) {
                            darkInkPixels++
                        } else if (r > 200 && g > 200 && b > 200) {
                            lightInkPixels++
                        }
                    }
                }
            }
            assertTrue("Crimson emblem colors missing in ${file.path}", foundCrimson)
            if (file in lightFiles) {
                assertTrue("Light-theme banner must use dark ink: ${file.path}", darkInkPixels > 1000)
                assertEquals("Light-theme banner must not mix white ink: ${file.path}", 0, lightInkPixels)
            } else {
                assertTrue("Dark-theme banner must use white ink: ${file.path}", lightInkPixels > 1000)
                assertEquals("Dark-theme banner must not mix dark ink: ${file.path}", 0, darkInkPixels)
            }
        }
    }

    @Test
    fun invalidPackResourceDegradesToDefaultThenSafePlaceholder() {
        val provider = BrandAssetProvider(resourceValidator = knownValidValidator)
        val res = context.resources
        provider.registerPack(BrandAssetPack("broken", "Broken", 0x7f7f7f7f, 0x7f7f7f7f, 0x7f7f7f7f, 0x7f7f7f7f))
        assertTrue(provider.setActivePack("broken"))
        assertEquals(R.drawable.ic_brand_logo, provider.resolveLogoRes(res))

        provider.unregisterPack(BrandAssetProvider.DEFAULT_PACK_ID)
        assertEquals(BrandAssetProvider.SAFE_PLACEHOLDER_RES, provider.resolveLogoRes(res))
        assertEquals(BrandAssetProvider.SAFE_PLACEHOLDER_RES, provider.resolveNotificationIconRes(res))
    }

    @Test
    fun packCanBeSwitchedAndExited() {
        val provider = BrandAssetProvider(resourceValidator = knownValidValidator)
        provider.registerPack(BrandAssetPack("alt", "Alt", R.drawable.ic_brand_placeholder, R.drawable.ic_brand_placeholder, R.drawable.ic_brand_placeholder, R.drawable.ic_stat_aicl))
        assertTrue(provider.setActivePack("alt"))
        assertEquals(R.drawable.ic_brand_placeholder, provider.resolveLogoRes(context.resources))
        assertTrue(provider.unregisterPack("alt"))
        assertEquals(R.drawable.ic_brand_logo, provider.resolveLogoRes(context.resources))
        assertFalse(provider.setActivePack("missing"))
    }

    @Test
    fun customLogoOverrideLoadsOrFailsGracefully() {
        val file = File(tempFolder.root, "logo_override.png")
        val provider = BrandAssetProvider(customLogoFileProvider = { file })
        assertNull(provider.loadCustomLogo())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(provider.loadCustomLogo())

        val src = File("src/main/res/drawable-nodpi/ic_splash_aicl.png")
        file.writeBytes(src.readBytes())
        assertNotNull(provider.loadCustomLogo())
    }

    @Test
    fun creditsParseDegradesAndBundledResourceLoads() {
        assertTrue(CreditsRepository.parse("garbage").isEmpty())
        assertTrue(CreditsRepository.parse("{}").isEmpty())
        val parsed = CreditsRepository.parse(
            """{"sections":[{"title":"A","entries":[{"name":"x","url":"https://u"},{"name":"","url":"https://v"},{"name":"y","url":"http://bad"}]},{"title":"","entries":[{"name":"z"}]},{"title":"B","entries":[]}]}"""
        )
        assertEquals(1, parsed.size)
        assertEquals(listOf("x", "y"), parsed[0].entries.map { it.name })
        assertEquals("https://u", parsed[0].entries[0].url)
        assertNull(parsed[0].entries[1].url)

        val bundled = CreditsRepository.parse(File("src/main/res/raw/credits.json").readText(Charsets.UTF_8))
        val names = bundled.flatMap { it.entries }.map { it.name }
        assertTrue(names.contains("CircuitDG"))
        assertTrue(names.contains("Hazure"))
        // Verify load(context) does not crash even when Robolectric has no raw resources.
        CreditsRepository.load(context)
    }

    @Test
    fun creditsOverrideFileWinsOverBundled() {
        val dir = File(File(context.filesDir, BrandAssetProvider.BRAND_DIR).also { it.mkdirs() }, CreditsRepository.OVERRIDE_FILE_NAME)
        dir.writeText("""{"sections":[{"title":"T","entries":[{"name":"Only"}]}]}""")
        try {
            assertEquals("Only", CreditsRepository.load(context).single().entries.single().name)
        } finally {
            dir.delete()
        }
    }
}
