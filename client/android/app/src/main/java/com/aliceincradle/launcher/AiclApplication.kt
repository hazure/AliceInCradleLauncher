package com.aliceincradle.launcher

import android.app.Application
import com.aliceincradle.launcher.brand.BrandAssets
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.EditionBootstrapFactory
import com.aliceincradle.launcher.logging.AppLogger

class AiclApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        BrandAssets.initialize(filesDir)
        initCapabilities()
    }

    private fun initCapabilities() {
        try {
            AppCapabilities.initialize(this, EditionBootstrapFactory.create())
            AppCapabilities.componentManager?.requestRestore()
        } catch (t: Exception) {
            AppLogger.e("AICL_CAPABILITY", "Capability bootstrap failed; falling back to relay-only", t)
        }
    }
}
