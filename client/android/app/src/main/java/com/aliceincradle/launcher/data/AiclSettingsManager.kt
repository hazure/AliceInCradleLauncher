package com.aliceincradle.launcher.data

import android.content.Context
import android.content.SharedPreferences
import com.aliceincradle.launcher.capability.ComponentLayoutDescriptor
import com.aliceincradle.launcher.capability.LayoutSettingItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class AiclThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    DARK("dark", "深色"),
    LIGHT("light", "浅色");

    companion object {
        fun fromKey(raw: String?): AiclThemeMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

data class AiclSettingsSnapshot(
    val themeMode: AiclThemeMode = AiclThemeMode.SYSTEM,
    val smoothAnimationsEnabled: Boolean = true,
    val predictiveBackEnabled: Boolean = true,
    val verifyHashesOnLaunch: Boolean = true,
    val declaredSettingValues: Map<String, String> = emptyMap()
) {
    fun resolveValue(item: LayoutSettingItem): String {
        val stored = declaredSettingValues[item.key]?.trim()
        if (!stored.isNullOrEmpty()) return stored
        return item.defaultValue
    }

    fun resolveBool(item: LayoutSettingItem): Boolean {
        val raw = resolveValue(item).lowercase()
        return raw == "1" || raw == "true" || raw == "yes" || raw == "on"
    }

    /** Maps loaded self-describing component setting items with `envKey` to runtime env overrides. */
    fun resolveEnvOverrides(layouts: List<ComponentLayoutDescriptor>): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (layout in layouts) {
            for (group in layout.settings.groups) {
                for (item in group.items) {
                    val envKey = item.envKey.trim()
                    if (envKey.isEmpty()) continue
                    val value = resolveValue(item).trim()
                    when (item.type) {
                        "toggle" -> {
                            val enabled = value == "1" || value.equals("true", ignoreCase = true)
                            when (envKey) {
                                "DXVK_HUD" -> if (enabled) out["DXVK_HUD"] = "fps,devinfo" else out.remove("DXVK_HUD")
                                else -> out[envKey] = if (enabled) "1" else "0"
                            }
                        }
                        "choice" -> if (value.isNotEmpty()) {
                            out[envKey] = value
                        }
                    }
                }
            }
        }
        return out
    }
}

/**
 * Persists AICL core UX preferences (theme, smooth animations, predictive back gesture, launch hash check)
 * and dynamic key-value settings declared by loaded components.
 */
class AiclSettingsManager(private val prefs: SharedPreferences? = null) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val _settings = MutableStateFlow(loadInitialSnapshot())
    val settings: StateFlow<AiclSettingsSnapshot> = _settings.asStateFlow()

    val current: AiclSettingsSnapshot get() = _settings.value

    fun setThemeMode(mode: AiclThemeMode) {
        updateAndPersist { it.copy(themeMode = mode) }
    }

    fun setSmoothAnimationsEnabled(enabled: Boolean) {
        updateAndPersist { it.copy(smoothAnimationsEnabled = enabled) }
    }

    fun setPredictiveBackEnabled(enabled: Boolean) {
        updateAndPersist { it.copy(predictiveBackEnabled = enabled) }
    }

    fun setVerifyHashesOnLaunch(enabled: Boolean) {
        updateAndPersist { it.copy(verifyHashesOnLaunch = enabled) }
    }

    fun setDeclaredValue(key: String, value: String) {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty()) return
        updateAndPersist { cur ->
            val next = LinkedHashMap(cur.declaredSettingValues)
            next[cleanKey] = value.trim()
            cur.copy(declaredSettingValues = next)
        }
    }

    fun setDeclaredToggle(key: String, enabled: Boolean) {
        setDeclaredValue(key, if (enabled) "1" else "0")
    }

    private fun updateAndPersist(transform: (AiclSettingsSnapshot) -> AiclSettingsSnapshot) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs?.edit()?.apply {
            putString(KEY_THEME, next.themeMode.key)
            putBoolean(KEY_SMOOTH_ANIMATIONS, next.smoothAnimationsEnabled)
            putBoolean(KEY_PREDICTIVE_BACK, next.predictiveBackEnabled)
            putBoolean(KEY_VERIFY_HASHES, next.verifyHashesOnLaunch)
            val json = JSONObject().apply {
                next.declaredSettingValues.forEach { (k, v) -> put(k, v) }
            }
            putString(KEY_DECLARED_VALUES, json.toString())
            apply()
        }
    }

    private fun loadInitialSnapshot(): AiclSettingsSnapshot {
        val store = prefs ?: return AiclSettingsSnapshot()
        val theme = AiclThemeMode.fromKey(store.getString(KEY_THEME, null))
        val smoothAnim = store.getBoolean(KEY_SMOOTH_ANIMATIONS, true)
        val predictiveBack = store.getBoolean(KEY_PREDICTIVE_BACK, true)
        val verifyHashes = store.getBoolean(KEY_VERIFY_HASHES, true)
        val rawMap = store.getString(KEY_DECLARED_VALUES, null)
        val parsedValues = LinkedHashMap<String, String>()
        if (!rawMap.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(rawMap)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    parsedValues[k] = obj.optString(k, "")
                }
            }
        }
        return AiclSettingsSnapshot(
            themeMode = theme,
            smoothAnimationsEnabled = smoothAnim,
            predictiveBackEnabled = predictiveBack,
            verifyHashesOnLaunch = verifyHashes,
            declaredSettingValues = parsedValues
        )
    }

    companion object {
        private const val PREFS_NAME = "aicl_settings"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_SMOOTH_ANIMATIONS = "smooth_animations"
        private const val KEY_PREDICTIVE_BACK = "predictive_back"
        private const val KEY_VERIFY_HASHES = "verify_hashes_on_launch"
        private const val KEY_DECLARED_VALUES = "declared_values_json"
    }
}
