package com.aliceincradle.launcher.capability

import android.content.Context
import com.aliceincradle.launcher.runtime.AicpEngineModule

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
            registry.register(AicpEngineModule(StoragePathProvider(context)))
        }
    }
}
