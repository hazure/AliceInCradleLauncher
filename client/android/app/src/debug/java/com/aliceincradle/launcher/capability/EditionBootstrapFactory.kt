package com.aliceincradle.launcher.capability

import android.content.Context
import com.aliceincradle.launcher.runtime.AicpEngineModule
import com.aliceincradle.launcher.runtime.BionicAicrRuntimeModule
import com.aliceincradle.launcher.runtime.FexWineRuntimeModule
import com.aliceincradle.launcher.runtime.RuntimeProvisionerModule

/** Offline full edition (debug build type): registers every bundled module. */
object EditionBootstrapFactory {
    fun create(): EditionModuleBootstrap = object : EditionModuleBootstrap {
        override val editionName: String = "脱机全量版"
        override fun bootstrap(
            context: Context,
            registry: CapabilityRegistry,
            sourceConfigProvider: () -> ComponentSourceConfig
        ) {
            val storagePaths = StoragePathProvider(context)
            registry.register(GeckoCaptureEngineModule())
            registry.register(ExternalRelayCaptureModule())
            registry.register(OnlineComponentSourceModule(sourceConfigProvider))
            registry.register(BundledComponentSourceModule(context))
            registry.register(AicpEngineModule(storagePaths))
            registry.register(FexWineRuntimeModule(storagePaths))
            registry.register(BionicAicrRuntimeModule(storagePaths))
            registry.register(
                RuntimeProvisionerModule(
                    pathProvider = storagePaths,
                    buildMode = AicpBuildMode.DEBUG_BUNDLED,
                    onProvisionCompleted = { registry.refresh() }
                )
            )
        }
    }
}
