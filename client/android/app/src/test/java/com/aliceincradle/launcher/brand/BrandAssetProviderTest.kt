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
            resId == R.drawable.ic_stat_aicl ||
            resId == R.drawable.ic_brand_placeholder
    }

    @Test
    fun defaultPackResolvesRealResources() {
        val provider = BrandAssetProvider(resourceValidator = knownValidValidator)
        val res = context.resources
        assertEquals(R.drawable.ic_brand_logo, provider.resolveLogoRes(res))
        assertEquals(R.drawable.ic_stat_aicl, provider.resolveNotificationIconRes(res))
        assertEquals(R.drawable.ic_brand_logo_light, provider.resolveLogoRes(res, light = true))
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
