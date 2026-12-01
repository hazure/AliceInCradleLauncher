package com.aliceincradle.launcher.capability

import android.content.Context
import com.aliceincradle.launcher.runtime.AicpEngineModule
import com.aliceincradle.launcher.runtime.FexWineRuntimeModule

/** Online lite edition (release build type): relay fallback + on-demand component fetcher only. */
object EditionBootstrapFactory {
    fun create(): EditionModuleBootstrap = object : EditionModuleBootstrap {
        override val editionName: String = "联机极简版"
        override fun bootstrap(
            context: Context,
            registry: CapabilityRegistry,
            sourceConfigProvider: () -> ComponentSourceConfig
        ) {
            val storagePaths = StoragePathProvider(context)
            registry.register(ExternalRelayCaptureModule())
            registry.register(OnlineComponentSourceModule(sourceConfigProvider))
            registry.register(AicpEngineModule(storagePaths))
            registry.register(FexWineRuntimeModule(storagePaths))
        }
    }
}
