package com.aliceincradle.launcher.capability

import androidx.compose.runtime.Composable

/** Well-known capability type tokens. Third-party modules may declare their own tokens. */
object CapabilityType {
    const val CAPTURE_ENGINE = "capture_engine"
    const val COMPONENT_SOURCE = "component_source"
    const val COMPONENT_PACKAGE = "component_package"
    const val AICP_ENGINE = "aicp_engine"
    const val GAME_RUNTIME = "game_runtime"
    const val RUNTIME_PROVISIONER = "runtime_provisioner"
}

/**
 * Lifecycle contract for every pluggable capability. Implementations must be cheap to construct;
 * heavy work belongs to [register] and must be reversible via [unregister].
 */
interface RuntimeModule {
    val id: String
    val displayName: String
    val description: String
    val capabilityType: String

    /** Higher wins when several modules provide the same capability. */
    val priority: Int

    /** Whether the module can currently serve requests (re-evaluated on every resolve). */
    fun isAvailable(): Boolean

    /** Called when the module joins the registry. May throw; the registry isolates failures. */
    fun register()

    /** Called when the module leaves the registry. Must release held resources. */
    fun unregister()
}

data class CaptureCallbacks(
    val onCaptured: (shortCode: String, fileName: String) -> Unit,
    val onDirectDownloadUrl: (url: String, fileName: String, preOpenedStream: java.io.InputStream?, contentLength: Long) -> Unit,
    val onFallbackExternalRelay: () -> Unit,
    val onFallbackManual: () -> Unit,
    val onDismiss: () -> Unit
)

/** In-app capture / download engine abstraction (e.g. embedded browser, external relay). */
interface CaptureEngineProvider : RuntimeModule {
    @Composable
    fun CaptureContent(callbacks: CaptureCallbacks)
}

/** Provides the JSON manifest that declares downloadable runtime components. */
interface ComponentSourceProvider : RuntimeModule {
    /** Returns raw manifest JSON. Blocking; callers run it off the main thread. */
    fun loadManifestJson(): String
}

/** Provides the AICP CLI patcher client capability. */
interface AicpEngineProvider : RuntimeModule {
    fun client(): com.aliceincradle.launcher.runtime.AICPClient
}

/** Provides a real pluggable game runtime backend (e.g. FEX + Wine + DXVK). */
interface GameRuntimeProvider : RuntimeModule {
    fun backend(): com.aliceincradle.launcher.runtime.GameRuntimeBackend
}

/** Provides dynamic readiness inspection and automatic provisioning for AICP/Wine/DXVK. */
interface RuntimeProvisionerProvider : RuntimeModule {
    val buildMode: AicpBuildMode
    fun provisioner(): com.aliceincradle.launcher.runtime.RuntimeAutoProvisioner
}

/** Snapshot of a registered module for UI rendering; carries no behaviour. */
data class ModuleStatus(
    val id: String,
    val displayName: String,
    val description: String,
    val capabilityType: String,
    val priority: Int,
    val available: Boolean,
    val enabled: Boolean
)

/** Provides a human-readable name for the current build edition; implemented per build type. */
interface EditionModuleBootstrap {
    val editionName: String
    fun bootstrap(
        context: android.content.Context,
        registry: CapabilityRegistry,
        sourceConfigProvider: () -> ComponentSourceConfig
    )
}
