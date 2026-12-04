package com.aliceincradle.launcher.data

import android.content.Context
import android.content.SharedPreferences
import com.aliceincradle.launcher.capability.ComponentLayoutDescriptor
import com.aliceincradle.launcher.capability.LayoutSettingItem
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.LogLevel
import java.util.Locale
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

/**
 * User-configurable log file verbosity levels (default: [INFO]) and their corresponding
 * `WINEDEBUG` channel mappings for Wine runtime sessions.
 */
enum class AiclLogLevel(
    val key: String,
    val label: String,
    val appLogLevel: LogLevel,
    val wineDebugValue: String,
    val description: String
) {
    DEBUG(
        key = "debug",
        label = "Debug",
        appLogLevel = LogLevel.DEBUG,
        wineDebugValue = "+all",
        description = "输出全部调试与 Wine 频道日志"
    ),
    INFO(
        key = "info",
        label = "Info",
        appLogLevel = LogLevel.INFO,
        wineDebugValue = "err+all,fixme+all",
        description = "默认运行信息、错误与 fixme 日志"
    ),
    WARN(
        key = "warn",
        label = "Warn",
        appLogLevel = LogLevel.WARN,
        wineDebugValue = "warn+all,err+all,fixme-all",
        description = "输出警告与错误日志"
    ),
    ERROR(
        key = "error",
        label = "Error",
        appLogLevel = LogLevel.ERROR,
        wineDebugValue = "err+all,warn-all,fixme-all,trace-all",
        description = "仅输出错误与异常日志"
    );

    companion object {
        /**
         * Parses a log level identifier case-insensitively, explicitly accepting the `"warm"` alias
         * for [WARN] and defaulting safely to [INFO].
         */
        fun fromKey(raw: String?): AiclLogLevel {
            return when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "debug", "d", "all" -> DEBUG
                "info", "i" -> INFO
                "warn", "warning", "warm", "w" -> WARN
                "error", "err", "e" -> ERROR
                else -> INFO
            }
        }
    }
}

object CustomEnvValidator {
    private val ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
    private val BLOCKED_KEYS = setOf(
        "LD_PRELOAD",
        "DISPLAY",
        "GLIBC_TUNABLES",
        "GCONV_PATH",
        "HODLL64"
    )
    private val BLOCKED_PREFIXES = listOf("PROOT_", "FEX_")
    const val MAX_VALUE_LENGTH = 2048
    const val MAX_CUSTOM_ENTRIES = 64

    fun validateEntry(rawKey: String, rawValue: String): Result<Pair<String, String>> {
        val key = rawKey.trim()
        if (key.isEmpty()) {
            return Result.failure(IllegalArgumentException("环境变量名不能为空"))
        }
        if (!ENV_KEY_REGEX.matches(key)) {
            return Result.failure(
                IllegalArgumentException("环境变量名格式无效（仅允许字母、数字与下划线，且不能以数字开头）: $key")
            )
        }
        val upper = key.uppercase(Locale.ROOT)
        if (upper in BLOCKED_KEYS || BLOCKED_PREFIXES.any { upper.startsWith(it) }) {
            return Result.failure(
                IllegalArgumentException("为保障沙盒与 Bionic Wine 稳定性，禁止自定义环境变量: $key")
            )
        }
        if (rawValue.contains('\u0000') || rawValue.contains('\n') || rawValue.contains('\r')) {
            return Result.failure(IllegalArgumentException("环境变量值不能包含换行符或空字符"))
        }
        val value = rawValue.trim()
        if (value.isEmpty()) {
            return Result.failure(IllegalArgumentException("环境变量值不能为空"))
        }
        if (value.length > MAX_VALUE_LENGTH) {
            return Result.failure(IllegalArgumentException("环境变量值过长（最多 $MAX_VALUE_LENGTH 字符）"))
        }
        return Result.success(key to value)
    }

    fun parseBatchLines(rawText: String): Result<LinkedHashMap<String, String>> {
        val result = LinkedHashMap<String, String>()
        val lines = rawText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for ((index, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) {
                return Result.failure(
                    IllegalArgumentException("第 ${index + 1} 行格式错误，请使用 KEY=VALUE 格式")
                )
            }
            val keyPart = trimmed.substring(0, eqIdx)
            val valPart = trimmed.substring(eqIdx + 1)
            val validated = validateEntry(keyPart, valPart).getOrElse { err ->
                return Result.failure(IllegalArgumentException("第 ${index + 1} 行无效：${err.message}"))
            }
            result[validated.first] = validated.second
            if (result.size > MAX_CUSTOM_ENTRIES) {
                return Result.failure(IllegalArgumentException("自定义环境变量数量不能超过 $MAX_CUSTOM_ENTRIES 项"))
            }
        }
        return Result.success(result)
    }
}

data class AiclSettingsSnapshot(
    val themeMode: AiclThemeMode = AiclThemeMode.SYSTEM,
    val smoothAnimationsEnabled: Boolean = true,
    val predictiveBackEnabled: Boolean = true,
    val verifyHashesOnLaunch: Boolean = true,
    val logLevel: AiclLogLevel = AiclLogLevel.INFO,
    val customEnvVars: Map<String, String> = emptyMap(),
    val declaredSettingValues: Map<String, String> = emptyMap()
) {
    fun resolveValue(item: LayoutSettingItem): String {
        val stored = declaredSettingValues[item.key]?.trim()
        if (!stored.isNullOrEmpty()) return stored
        return item.defaultValue
    }

    fun resolveBool(item: LayoutSettingItem): Boolean {
        val raw = resolveValue(item).lowercase(Locale.ROOT)
        return raw == "1" || raw == "true" || raw == "yes" || raw == "on"
    }

    /**
     * Resolves effective runtime environment overrides:
     * 1) `WINEDEBUG` mapped from [logLevel]
     * 2) Self-describing component setting items (`envKey`)
     * 3) Validated user [customEnvVars] (highest settings precedence so users can fine-tune any key)
     */
    fun resolveEnvOverrides(layouts: List<ComponentLayoutDescriptor>): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        out["WINEDEBUG"] = logLevel.wineDebugValue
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
        customEnvVars.forEach { (rawKey, rawVal) ->
            CustomEnvValidator.validateEntry(rawKey, rawVal).onSuccess { (k, v) ->
                out[k] = v
            }.onFailure { err ->
                AppLogger.w("AICL_SETTINGS", "Ignored invalid stored custom env entry", err, "key" to rawKey)
            }
        }
        return out
    }
}

/**
 * Persists AICL core UX preferences (theme, smooth animations, predictive back gesture, launch hash check,
 * log file level / WINEDEBUG mapping, custom environment variables) and dynamic component settings.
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

    fun setLogLevel(level: AiclLogLevel) {
        updateAndPersist { it.copy(logLevel = level) }
    }

    fun setLogLevelByName(rawLevel: String): AiclLogLevel {
        val resolved = AiclLogLevel.fromKey(rawLevel)
        setLogLevel(resolved)
        return resolved
    }

    fun upsertCustomEnvVar(rawKey: String, rawValue: String): Result<Pair<String, String>> {
        val validated = CustomEnvValidator.validateEntry(rawKey, rawValue).getOrElse { err ->
            return Result.failure(err)
        }
        val existing = _settings.value.customEnvVars
        if (validated.first !in existing && existing.size >= CustomEnvValidator.MAX_CUSTOM_ENTRIES) {
            return Result.failure(
                IllegalStateException("自定义环境变量最多支持 ${CustomEnvValidator.MAX_CUSTOM_ENTRIES} 项")
            )
        }
        updateAndPersist { cur ->
            val next = LinkedHashMap(cur.customEnvVars)
            next[validated.first] = validated.second
            cur.copy(customEnvVars = next)
        }
        return Result.success(validated)
    }

    fun removeCustomEnvVar(key: String): Boolean {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty() || cleanKey !in _settings.value.customEnvVars) return false
        updateAndPersist { cur ->
            val next = LinkedHashMap(cur.customEnvVars)
            next.remove(cleanKey)
            cur.copy(customEnvVars = next)
        }
        return true
    }

    fun replaceCustomEnvVarsFromText(rawText: String): Result<Map<String, String>> {
        val parsed = CustomEnvValidator.parseBatchLines(rawText).getOrElse { err ->
            return Result.failure(err)
        }
        updateAndPersist { cur -> cur.copy(customEnvVars = parsed) }
        return Result.success(parsed)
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
        val editor = prefs?.edit() ?: return
        runCatching {
            editor.putString(KEY_THEME, next.themeMode.key)
            editor.putBoolean(KEY_SMOOTH_ANIMATIONS, next.smoothAnimationsEnabled)
            editor.putBoolean(KEY_PREDICTIVE_BACK, next.predictiveBackEnabled)
            editor.putBoolean(KEY_VERIFY_HASHES, next.verifyHashesOnLaunch)
            editor.putString(KEY_LOG_LEVEL, next.logLevel.key)
            val declaredJson = JSONObject().apply {
                next.declaredSettingValues.forEach { (k, v) -> put(k, v) }
            }
            editor.putString(KEY_DECLARED_VALUES, declaredJson.toString())
            val customEnvJson = JSONObject().apply {
                next.customEnvVars.forEach { (k, v) -> put(k, v) }
            }
            editor.putString(KEY_CUSTOM_ENV_VARS, customEnvJson.toString())
            editor.apply()
        }.onFailure { err ->
            AppLogger.w(TAG, "Failed persisting AICL settings snapshot", err)
        }
    }

    private fun loadInitialSnapshot(): AiclSettingsSnapshot {
        val store = prefs ?: return AiclSettingsSnapshot()
        val theme = AiclThemeMode.fromKey(store.getString(KEY_THEME, null))
        val smoothAnim = store.getBoolean(KEY_SMOOTH_ANIMATIONS, true)
        val predictiveBack = store.getBoolean(KEY_PREDICTIVE_BACK, true)
        val verifyHashes = store.getBoolean(KEY_VERIFY_HASHES, true)
        val logLevel = AiclLogLevel.fromKey(store.getString(KEY_LOG_LEVEL, null))

        val parsedValues = LinkedHashMap<String, String>()
        val rawMap = store.getString(KEY_DECLARED_VALUES, null)
        if (!rawMap.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(rawMap)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    parsedValues[k] = obj.optString(k, "")
                }
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed parsing persisted declared setting values", err)
            }
        }

        val parsedCustomEnv = LinkedHashMap<String, String>()
        val rawCustomEnv = store.getString(KEY_CUSTOM_ENV_VARS, null)
        if (!rawCustomEnv.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(rawCustomEnv)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "")
                    CustomEnvValidator.validateEntry(k, v).onSuccess { (cleanK, cleanV) ->
                        parsedCustomEnv[cleanK] = cleanV
                    }.onFailure { err ->
                        AppLogger.w(TAG, "Dropped invalid persisted custom env entry", err, "key" to k)
                    }
                }
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed parsing persisted custom environment variables", err)
            }
        }

        return AiclSettingsSnapshot(
            themeMode = theme,
            smoothAnimationsEnabled = smoothAnim,
            predictiveBackEnabled = predictiveBack,
            verifyHashesOnLaunch = verifyHashes,
            logLevel = logLevel,
            customEnvVars = parsedCustomEnv,
            declaredSettingValues = parsedValues
        )
    }

    companion object {
        private const val TAG = "AICL_SETTINGS"
        private const val PREFS_NAME = "aicl_settings"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_SMOOTH_ANIMATIONS = "smooth_animations"
        private const val KEY_PREDICTIVE_BACK = "predictive_back"
        private const val KEY_VERIFY_HASHES = "verify_hashes_on_launch"
        private const val KEY_LOG_LEVEL = "log_level"
        private const val KEY_DECLARED_VALUES = "declared_values_json"
        private const val KEY_CUSTOM_ENV_VARS = "custom_env_vars_json"
    }
}
