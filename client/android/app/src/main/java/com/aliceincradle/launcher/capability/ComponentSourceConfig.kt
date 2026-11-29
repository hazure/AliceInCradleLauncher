package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.IOException
import java.util.Properties

data class ComponentSourceConfig(
    val manifestUrl: String,
    val enabled: Boolean
) {
    val isUsable: Boolean
        get() = enabled && manifestUrl.startsWith("https://", ignoreCase = true)
}

/**
 * Reads the remote manifest source from a properties file under the sandbox config dir, falling
 * back to [defaultUrlProvider] (backed by an app resource). Both URL and switch are editable at runtime.
 */
class ComponentSourceConfigStore(
    private val file: File,
    private val defaultUrlProvider: () -> String = { "" }
) {
    fun load(): ComponentSourceConfig {
        val defaults = ComponentSourceConfig(defaultUrlProvider().trim(), enabled = true)
        return try {
            if (!file.isFile) return defaults
            val props = Properties()
            file.inputStream().use { props.load(it) }
            ComponentSourceConfig(
                manifestUrl = props.getProperty(KEY_URL)?.trim() ?: defaults.manifestUrl,
                enabled = props.getProperty(KEY_ENABLED)?.trim()?.toBooleanStrictOrNull() ?: defaults.enabled
            )
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed to read component source config", e)
            defaults
        } catch (e: IllegalArgumentException) {
            SafeProbeIo.warn(TAG, "Malformed component source config", e)
            defaults
        }
    }

    fun save(config: ComponentSourceConfig): Boolean {
        return try {
            file.parentFile?.mkdirs()
            val props = Properties()
            props.setProperty(KEY_URL, config.manifestUrl)
            props.setProperty(KEY_ENABLED, config.enabled.toString())
            file.outputStream().use { props.store(it, null) }
            true
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed to persist component source config", e)
            false
        }
    }

    private companion object {
        const val TAG = "ComponentSourceConfig"
        const val KEY_URL = "manifestUrl"
        const val KEY_ENABLED = "enabled"
    }
}
