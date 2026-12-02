package com.aliceincradle.launcher

import android.app.Application
import android.os.Build
import com.aliceincradle.launcher.brand.BrandAssets
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.EditionBootstrapFactory
import com.aliceincradle.launcher.display.GameCrashLogStore
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.nio.charset.StandardCharsets

class AiclApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        BrandAssets.initialize(filesDir)
        val processName = resolveCurrentProcessName()
        if (isIsolatedGameProcess(processName)) {
            GameCrashLogStore.installUncaughtHandler(cacheDir, processName ?: GAME_PROCESS_SUFFIX)
            AppLogger.i(TAG, "Skipping main capability bootstrap in isolated game process ($processName)")
            return
        }
        initCapabilities()
    }

    private fun initCapabilities() {
        try {
            AppCapabilities.initialize(this, EditionBootstrapFactory.create())
            AppCapabilities.componentManager?.requestRestore()
        } catch (t: Exception) {
            AppLogger.e(TAG, "Capability bootstrap failed; falling back to relay-only", t)
        }
    }

    private fun resolveCurrentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val apiName = getProcessName()
            if (!apiName.isNullOrBlank()) return apiName
        }
        return try {
            File("/proc/self/cmdline")
                .takeIf { it.isFile && it.canRead() }
                ?.readText(StandardCharsets.UTF_8)
                ?.trim('\u0000', ' ', '\n', '\r')
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading /proc/self/cmdline", t)
            null
        }
    }

    companion object {
        private const val TAG = "AICL_CAPABILITY"
        private const val GAME_PROCESS_SUFFIX = ":game"

        internal fun isIsolatedGameProcess(processName: String?): Boolean =
            processName?.trim()?.endsWith(GAME_PROCESS_SUFFIX) == true
    }
}
