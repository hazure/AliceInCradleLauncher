package com.aliceincradle.launcher.data

import android.content.Context
import android.content.SharedPreferences
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.runtime.FexWineRuntimeConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromKey(raw: String?): ThemeMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

enum class AppLanguage(val key: String) {
    ZH_CN("zh-CN"),
    EN("en");

    companion object {
        fun fromKey(raw: String?): AppLanguage =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: ZH_CN
    }
}

enum class RuntimeBackendPreference(val key: String) {
    BIONIC_AICR("bionic_aicr"),
    PROOT_FEX("proot_fex");

    companion object {
        fun fromKey(raw: String?): RuntimeBackendPreference =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: BIONIC_AICR
    }
}

data class EnvVarEntry(
    val key: String,
    val value: String,
    val isProtected: Boolean = key in SettingsManager.PROTECTED_ENV_KEYS
)

data class AppSettingsSnapshot(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.ZH_CN,
    val runtimeBackend: RuntimeBackendPreference = RuntimeBackendPreference.BIONIC_AICR,
    val developerOptionsEnabled: Boolean = false,
    val autoScrollLogs: Boolean = true,
    val showDxvkHud: Boolean = true,
    val enableAudioDriver: Boolean = false,
    val enableNoExecHack: Boolean = true,
    val customEnvVars: Map<String, String> = SettingsManager.defaultCustomEnvVars()
) {
    /**
     * Produces the live effective environment overrides reflecting both custom variables
     * and the three quick toggles (`DXVK_HUD`, `WINEDLLOVERRIDES`, `LD_PRELOAD`).
     */
    fun toEffectiveEnvMap(): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        for ((k, v) in customEnvVars) {
            if (k.isNotBlank()) {
                map[k] = v
            }
        }
        if (showDxvkHud) {
            if (map["DXVK_HUD"].isNullOrBlank()) {
                map["DXVK_HUD"] = FexWineRuntimeConfig.DEFAULT_DXVK_HUD
            }
        } else {
            map.remove("DXVK_HUD")
        }

        map["WINEDLLOVERRIDES"] = if (enableAudioDriver) {
            SettingsManager.AUDIO_ENABLED_DLL_OVERRIDES
        } else {
            FexWineRuntimeConfig.DEFAULT_WINE_DLL_OVERRIDES
        }

        // Never emit LD_PRELOAD into the host proot environment (targetSdk=28 lifts W^X).
        map.remove("LD_PRELOAD")
        return map
    }

    /**
     * Returns all visible entries for the Environment Variable Manager UI, including
     * read-only protected system entries so users can inspect them without deleting them.
     */
    fun toDisplayEnvEntries(): List<EnvVarEntry> {
        val effective = toEffectiveEnvMap()
        val combined = LinkedHashMap<String, EnvVarEntry>()
        // Include core protected runtime variables as read-only reference rows.
        combined["WINEPREFIX"] = EnvVarEntry("WINEPREFIX", "/root/.wine", isProtected = true)
        combined["WINELOADER"] = EnvVarEntry("WINELOADER", "/wine/bin/wine", isProtected = true)
        combined["PATH"] = EnvVarEntry("PATH", "/wine/bin:/usr/bin:/bin", isProtected = true)
        for ((k, v) in effective) {
            combined[k] = EnvVarEntry(
                key = k,
                value = v,
                isProtected = k in SettingsManager.PROTECTED_ENV_KEYS
            )
        }
        return combined.values.toList()
    }
}

sealed class EnvVarValidationResult {
    object Valid : EnvVarValidationResult()
    data class Invalid(val errorCode: String) : EnvVarValidationResult()
}

/**
 * Persistent settings & environment variable manager backed by SharedPreferences
 * (with safe in-memory fallback when constructed without Android Context in unit tests).
 */
class SettingsManager(private val prefs: SharedPreferences? = null) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val _settings = MutableStateFlow(loadInitialSnapshot())
    val settings: StateFlow<AppSettingsSnapshot> = _settings.asStateFlow()

    val current: AppSettingsSnapshot get() = _settings.value

    fun setThemeMode(mode: ThemeMode) {
        updateAndPersist { it.copy(themeMode = mode) }
    }

    fun setLanguage(language: AppLanguage) {
        updateAndPersist { it.copy(language = language) }
    }

    fun setRuntimeBackend(backend: RuntimeBackendPreference) {
        updateAndPersist { it.copy(runtimeBackend = backend) }
    }

    fun setDeveloperOptionsEnabled(enabled: Boolean) {
        updateAndPersist { it.copy(developerOptionsEnabled = enabled) }
    }

    fun setAutoScrollLogs(enabled: Boolean) {
        updateAndPersist { it.copy(autoScrollLogs = enabled) }
    }

    fun setShowDxvkHud(enabled: Boolean) {
        updateAndPersist { cur ->
            val nextVars = LinkedHashMap(cur.customEnvVars)
            if (enabled) {
                nextVars["DXVK_HUD"] = nextVars["DXVK_HUD"]?.takeIf { it.isNotBlank() }
                    ?: FexWineRuntimeConfig.DEFAULT_DXVK_HUD
            } else {
                nextVars.remove("DXVK_HUD")
            }
            cur.copy(showDxvkHud = enabled, customEnvVars = nextVars)
        }
    }

    fun setEnableAudioDriver(enabled: Boolean) {
        updateAndPersist { cur ->
            val nextVars = LinkedHashMap(cur.customEnvVars)
            nextVars["WINEDLLOVERRIDES"] = if (enabled) {
                AUDIO_ENABLED_DLL_OVERRIDES
            } else {
                FexWineRuntimeConfig.DEFAULT_WINE_DLL_OVERRIDES
            }
            cur.copy(enableAudioDriver = enabled, customEnvVars = nextVars)
        }
    }

    fun setEnableNoExecHack(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        updateAndPersist { cur ->
            val nextVars = LinkedHashMap(cur.customEnvVars)
            nextVars.remove("LD_PRELOAD")
            cur.copy(enableNoExecHack = false, customEnvVars = nextVars)
        }
    }

    fun putEnvVar(rawKey: String, rawValue: String): EnvVarValidationResult {
        val key = rawKey.trim()
        val validation = validateEnvKey(key, allowProtected = false)
        if (validation !is EnvVarValidationResult.Valid) {
            return validation
        }
        val value = rawValue.trim()
        updateAndPersist { cur ->
            val nextVars = LinkedHashMap(cur.customEnvVars)
            nextVars[key] = value
            val nextHud = if (key == "DXVK_HUD") value.isNotBlank() else cur.showDxvkHud
            val nextAudio = if (key == "WINEDLLOVERRIDES") {
                !value.contains("winealsa.drv=d", ignoreCase = true) &&
                    !value.contains("winepulse.drv=d", ignoreCase = true)
            } else {
                cur.enableAudioDriver
            }
            val nextNoExec = if (key == "LD_PRELOAD") {
                value.contains("libnoexec_hack.so")
            } else {
                cur.enableNoExecHack
            }
            cur.copy(
                customEnvVars = nextVars,
                showDxvkHud = nextHud,
                enableAudioDriver = nextAudio,
                enableNoExecHack = nextNoExec
            )
        }
        return EnvVarValidationResult.Valid
    }

    fun removeEnvVar(rawKey: String): EnvVarValidationResult {
        val key = rawKey.trim()
        if (key in PROTECTED_ENV_KEYS) {
            return EnvVarValidationResult.Invalid(ERR_PROTECTED_KEY)
        }
        updateAndPersist { cur ->
            val nextVars = LinkedHashMap(cur.customEnvVars)
            nextVars.remove(key)
            cur.copy(
                customEnvVars = nextVars,
                showDxvkHud = if (key == "DXVK_HUD") false else cur.showDxvkHud,
                enableNoExecHack = if (key == "LD_PRELOAD") false else cur.enableNoExecHack
            )
        }
        return EnvVarValidationResult.Valid
    }

    fun restoreDefaultEnvVars() {
        updateAndPersist { cur ->
            cur.copy(
                showDxvkHud = true,
                enableAudioDriver = false,
                enableNoExecHack = false,
                customEnvVars = defaultCustomEnvVars()
            )
        }
    }

    private fun updateAndPersist(transform: (AppSettingsSnapshot) -> AppSettingsSnapshot) {
        val updated = transform(_settings.value)
        _settings.value = updated
        persistSnapshot(updated)
    }

    private fun loadInitialSnapshot(): AppSettingsSnapshot {
        val p = prefs ?: return AppSettingsSnapshot()
        return try {
            val envJson = p.getString(KEY_CUSTOM_ENV_JSON, null)
            val parsedEnv = if (envJson.isNullOrBlank()) {
                defaultCustomEnvVars()
            } else {
                parseEnvMap(envJson)
            }
            AppSettingsSnapshot(
                themeMode = ThemeMode.fromKey(p.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.key)),
                language = AppLanguage.fromKey(p.getString(KEY_LANGUAGE, AppLanguage.ZH_CN.key)),
                runtimeBackend = RuntimeBackendPreference.fromKey(
                    p.getString(KEY_RUNTIME_BACKEND, RuntimeBackendPreference.BIONIC_AICR.key)
                ),
                developerOptionsEnabled = p.getBoolean(KEY_DEV_OPTIONS, false),
                autoScrollLogs = p.getBoolean(KEY_AUTO_SCROLL_LOGS, true),
                showDxvkHud = p.getBoolean(KEY_SHOW_DXVK_HUD, true),
                enableAudioDriver = p.getBoolean(KEY_ENABLE_AUDIO_DRIVER, false),
                enableNoExecHack = p.getBoolean(KEY_ENABLE_NOEXEC_HACK, false),
                customEnvVars = parsedEnv
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed loading persisted settings; using defaults", t)
            AppSettingsSnapshot()
        }
    }

    private fun persistSnapshot(snapshot: AppSettingsSnapshot) {
        val p = prefs ?: return
        try {
            val envObj = JSONObject()
            for ((k, v) in snapshot.customEnvVars) {
                envObj.put(k, v)
            }
            p.edit()
                .putString(KEY_THEME_MODE, snapshot.themeMode.key)
                .putString(KEY_LANGUAGE, snapshot.language.key)
                .putString(KEY_RUNTIME_BACKEND, snapshot.runtimeBackend.key)
                .putBoolean(KEY_DEV_OPTIONS, snapshot.developerOptionsEnabled)
                .putBoolean(KEY_AUTO_SCROLL_LOGS, snapshot.autoScrollLogs)
                .putBoolean(KEY_SHOW_DXVK_HUD, snapshot.showDxvkHud)
                .putBoolean(KEY_ENABLE_AUDIO_DRIVER, snapshot.enableAudioDriver)
                .putBoolean(KEY_ENABLE_NOEXEC_HACK, snapshot.enableNoExecHack)
                .putString(KEY_CUSTOM_ENV_JSON, envObj.toString())
                .apply()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed persisting settings snapshot", t)
        }
    }

    private fun parseEnvMap(rawJson: String): Map<String, String> {
        val obj = JSONObject(rawJson)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.isNotBlank()) {
                    val rawVal = obj.optString(k, "")
                    result[k] = if (k == "WINEDEBUG" && FexWineRuntimeConfig.isLegacyDefaultWineDebug(rawVal)) {
                        FexWineRuntimeConfig.DEFAULT_WINE_DEBUG
                    } else {
                        rawVal
                    }
                }
            }
            return result
    }

    companion object {
        private const val TAG = "AICL_SETTINGS"
        private const val PREFS_NAME = "aicl_settings_v1"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_RUNTIME_BACKEND = "runtime_backend"
        private const val KEY_DEV_OPTIONS = "dev_options"
        private const val KEY_AUTO_SCROLL_LOGS = "auto_scroll_logs"
        private const val KEY_SHOW_DXVK_HUD = "show_dxvk_hud"
        private const val KEY_ENABLE_AUDIO_DRIVER = "enable_audio_driver"
        private const val KEY_ENABLE_NOEXEC_HACK = "enable_noexec_hack"
        private const val KEY_CUSTOM_ENV_JSON = "custom_env_json"

        const val AUDIO_ENABLED_DLL_OVERRIDES = "d3d11,dxgi=n,b"
        const val ERR_EMPTY_KEY = "EMPTY_KEY"
        const val ERR_WHITESPACE_KEY = "WHITESPACE_KEY"
        const val ERR_INVALID_KEY_CHARS = "INVALID_KEY_CHARS"
        const val ERR_PROTECTED_KEY = "PROTECTED_KEY"

        private val ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        val PROTECTED_ENV_KEYS: Set<String> = setOf(
            "WINEPREFIX",
            "PATH",
            "WINELOADER",
            "WINESERVER",
            "PROOT_TMP_DIR",
            "PROOT_LOADER",
            "PROOT_LOADER_32",
            "TMPDIR",
            "HOME",
            "LD_LIBRARY_PATH",
            "LD_PRELOAD",
            "VK_ICD_FILENAMES",
            "AICL_DAC_ENABLE",
            "AICL_DAC_SOCKET",
            "AICL_DAC_INPUT_SOCKET",
            "AICL_DAC_SESSION_ID",
            "AICL_DAC_LAYER_DIR",
            "AICL_DISPLAY_BACKEND",
            "FEX_ROOTFS"
        )

        @Volatile
        var globalInstance: SettingsManager? = null

        fun defaultCustomEnvVars(): Map<String, String> = linkedMapOf(
            "FEX_TSOENABLED" to FexWineRuntimeConfig.DEFAULT_FEX_TSO_ENABLED,
            "FEX_X87REDUCEDPRECISION" to FexWineRuntimeConfig.DEFAULT_FEX_X87_REDUCED_PRECISION,
            "WINEDEBUG" to FexWineRuntimeConfig.DEFAULT_WINE_DEBUG,
            "DXVK_HUD" to FexWineRuntimeConfig.DEFAULT_DXVK_HUD,
            "WINEDLLOVERRIDES" to FexWineRuntimeConfig.DEFAULT_WINE_DLL_OVERRIDES
        )

        fun validateEnvKey(rawKey: String, allowProtected: Boolean = false): EnvVarValidationResult {
            if (rawKey.isBlank()) {
                return EnvVarValidationResult.Invalid(ERR_EMPTY_KEY)
            }
            if (rawKey.any { it.isWhitespace() }) {
                return EnvVarValidationResult.Invalid(ERR_WHITESPACE_KEY)
            }
            if (!ENV_KEY_REGEX.matches(rawKey)) {
                return EnvVarValidationResult.Invalid(ERR_INVALID_KEY_CHARS)
            }
            if (!allowProtected && rawKey in PROTECTED_ENV_KEYS) {
                return EnvVarValidationResult.Invalid(ERR_PROTECTED_KEY)
            }
            return EnvVarValidationResult.Valid
        }
    }
}
