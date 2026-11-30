package com.aliceincradle.launcher.capability

import android.content.Context

/** Offline full edition (debug build type): registers every bundled module. */
object EditionBootstrapFactory {
    fun create(): EditionModuleBootstrap = object : EditionModuleBootstrap {
        override val editionName: String = "脱机全量版"
        override fun bootstrap(
            context: Context,
            registry: CapabilityRegistry,
            sourceConfigProvider: () -> ComponentSourceConfig
        ) {
            registry.register(GeckoCaptureEngineModule())
            registry.register(ExternalRelayCaptureModule())
            registry.register(OnlineComponentSourceModule(sourceConfigProvider))
            registry.register(BundledComponentSourceModule(context))
        }
    }
}
