package com.aliceincradle.launcher.capability

import android.content.Context
import com.aliceincradle.launcher.runtime.AicpEngineModule

/** Online lite edition (release build type): relay fallback + on-demand component fetcher only. */
object EditionBootstrapFactory {
    fun create(): EditionModuleBootstrap = object : EditionModuleBootstrap {
        override val editionName: String = "联机极简版"
        override fun bootstrap(
            context: Context,
            registry: CapabilityRegistry,
            sourceConfigProvider: () -> ComponentSourceConfig
        ) {
            registry.register(ExternalRelayCaptureModule())
            registry.register(OnlineComponentSourceModule(sourceConfigProvider))
            registry.register(AicpEngineModule(StoragePathProvider(context)))
        }
    }
}
