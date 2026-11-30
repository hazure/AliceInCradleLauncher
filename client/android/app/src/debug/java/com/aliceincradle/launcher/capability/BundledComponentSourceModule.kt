package com.aliceincradle.launcher.capability

import android.content.Context
import java.io.IOException

/** Reads the components manifest bundled in `src/debug/assets`; fallback behind the online source. */
class BundledComponentSourceModule(
    private val context: Context,
    override val priority: Int = 5
) : ComponentSourceProvider {
    override val id: String = ID
    override val displayName: String = "内置组件清单"
    override val description: String = "脱机全量版自带的组件清单（联机源不可用时回退）"
    override val capabilityType: String = CapabilityType.COMPONENT_SOURCE

    override fun isAvailable(): Boolean {
        return try {
            context.assets.list("")?.contains(MANIFEST_ASSET) == true
        } catch (e: IOException) {
            false
        }
    }

    override fun register() = Unit
    override fun unregister() = Unit

    override fun loadManifestJson(): String =
        context.assets.open(MANIFEST_ASSET).use { it.readBytes().toString(Charsets.UTF_8) }

    companion object {
        const val ID = "source.bundled_components"
        const val MANIFEST_ASSET = "components_manifest.json"
    }
}
