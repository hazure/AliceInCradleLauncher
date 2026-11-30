package com.aliceincradle.launcher.brand

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BrandAssetPack(
    val id: String,
    val displayName: String,
    @DrawableRes val logoRes: Int,
    @DrawableRes val placeholderRes: Int,
    /** Variant drawn on white backgrounds; falls back to [logoRes] when the pack has none. */
    @DrawableRes val logoLightRes: Int = logoRes,
    /** Single source of truth for status-bar notification small icons (downloads / foreground service). */
    @DrawableRes val notificationIconRes: Int
)

/**
 * Soft-coded brand asset source. Packs can join ([registerPack]) or leave ([unregisterPack]) at
 * runtime; an optional external logo file overrides the pack image. Resolution never throws and
 * always ends on the built-in vector placeholder.
 */
class BrandAssetProvider(
    private val customLogoFileProvider: () -> File? = { null },
    private val resourceValidator: (Resources, Int) -> Boolean = ::defaultResourceExists
) {
    private val lock = Any()
    private val packs = LinkedHashMap<String, BrandAssetPack>()
    private val _activePackId = MutableStateFlow(DEFAULT_PACK_ID)
    val activePackId: StateFlow<String> = _activePackId.asStateFlow()

    init {
        registerPack(defaultPack())
    }

    fun registerPack(pack: BrandAssetPack) {
        synchronized(lock) { packs[pack.id] = pack }
        publish()
    }

    /** Removes a pack; if it was active the provider degrades to the default / safe placeholder. */
    fun unregisterPack(id: String): Boolean {
        val removed = synchronized(lock) { packs.remove(id) != null }
        if (removed) publish()
        return removed
    }

    fun setActivePack(id: String): Boolean {
        val exists = synchronized(lock) { packs.containsKey(id) }
        if (exists) _activePackId.value = id
        return exists
    }

    fun activePack(): BrandAssetPack? = synchronized(lock) {
        packs[_activePackId.value] ?: packs[DEFAULT_PACK_ID] ?: packs.values.firstOrNull()
    }

    fun resolveLogoRes(resources: Resources, light: Boolean = false): Int {
        val active = activePack()
        val default = packs[DEFAULT_PACK_ID]
        val candidates = if (light) {
            arrayOf(active?.logoLightRes, default?.logoLightRes, active?.logoRes, default?.logoRes)
        } else {
            arrayOf(active?.logoRes, default?.logoRes)
        }
        return firstValid(resources, *candidates) ?: SAFE_PLACEHOLDER_RES
    }

    fun resolvePlaceholderRes(resources: Resources): Int =
        firstValid(resources, activePack()?.placeholderRes, packs[DEFAULT_PACK_ID]?.placeholderRes)
            ?: SAFE_PLACEHOLDER_RES

    fun resolveNotificationIconRes(resources: Resources): Int =
        firstValid(resources, activePack()?.notificationIconRes, packs[DEFAULT_PACK_ID]?.notificationIconRes)
            ?: SAFE_PLACEHOLDER_RES

    /** External override image, or null when absent / undecodable. */
    fun loadCustomLogo(): Bitmap? {
        return try {
            val file = customLogoFileProvider()
            if (file == null || !file.isFile || !hasSupportedImageMagic(file)) null
            else BitmapFactory.decodeFile(file.absolutePath)
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed reading custom logo", e)
            null
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied reading custom logo", e)
            null
        } catch (e: RuntimeException) {
            SafeProbeIo.warn(TAG, "Custom logo decode failed", e)
            null
        }
    }

    private fun hasSupportedImageMagic(file: File): Boolean {
        val header = ByteArray(12)
        val read = file.inputStream().use { it.read(header) }
        if (read < 4) return false
        val isPng = header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        val isJpeg = header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() &&
            header[2] == 0xFF.toByte()
        val isWebp = read >= 12 && header[0] == 0x52.toByte() && header[1] == 0x49.toByte() &&
            header[2] == 0x46.toByte() && header[3] == 0x46.toByte() &&
            header[8] == 0x57.toByte() && header[9] == 0x45.toByte() &&
            header[10] == 0x42.toByte() && header[11] == 0x50.toByte()
        return isPng || isJpeg || isWebp
    }

    private fun publish() {
        // Re-emit so collectors recompute resolution after pack registry changes.
        val current = _activePackId.value
        _activePackId.value = ""
        _activePackId.value = current
    }

    private fun firstValid(resources: Resources, vararg candidates: Int?): Int? {
        for (res in candidates) {
            if (res != null && res != 0 && resourceValidator(resources, res)) return res
        }
        return null
    }

    companion object {
        private const val TAG = "BrandAssetProvider"
        const val DEFAULT_PACK_ID = "aicl.default"
        const val CUSTOM_LOGO_FILE_NAME = "logo_override.png"
        const val BRAND_DIR = "brand"
        @DrawableRes
        val SAFE_PLACEHOLDER_RES: Int = R.drawable.ic_brand_placeholder

        private fun defaultResourceExists(resources: Resources, @DrawableRes res: Int): Boolean {
            return try {
                resources.getResourceName(res)
                true
            } catch (e: Resources.NotFoundException) {
                false
            }
        }

        fun defaultPack() = BrandAssetPack(
            id = DEFAULT_PACK_ID,
            displayName = "AICL 默认品牌包",
            logoRes = R.drawable.ic_brand_logo,
            placeholderRes = R.drawable.ic_brand_logo,
            logoLightRes = R.drawable.ic_brand_logo_light,
            notificationIconRes = R.drawable.ic_stat_aicl
        )

        fun customLogoFile(filesDir: File): File = File(File(filesDir, BRAND_DIR), CUSTOM_LOGO_FILE_NAME)
    }
}

/** Process-wide provider; initialised with the sandbox files dir for external overrides. */
object BrandAssets {
    @Volatile
    var provider: BrandAssetProvider = BrandAssetProvider()
        private set

    @Synchronized
    fun initialize(filesDir: File) {
        provider = BrandAssetProvider(customLogoFileProvider = { BrandAssetProvider.customLogoFile(filesDir) })
    }
}
