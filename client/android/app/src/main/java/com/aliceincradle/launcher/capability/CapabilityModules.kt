package com.aliceincradle.launcher.capability

import androidx.compose.runtime.Composable
import com.aliceincradle.launcher.ui.ExternalShortCodeRelayDialog
import java.io.File

/** Always-available capture fallback: external browser + short-code relay. */
class ExternalRelayCaptureModule : CaptureEngineProvider {
    override val id: String = ID
    override val displayName: String = "外部浏览器接力"
    override val description: String = "通过系统浏览器下载，并以短码接力回 AICL（始终可用的兜底通道）"
    override val capabilityType: String = CapabilityType.CAPTURE_ENGINE
    override val priority: Int = 0

    override fun isAvailable(): Boolean = true
    override fun register() = Unit
    override fun unregister() = Unit

    @Composable
    override fun CaptureContent(callbacks: CaptureCallbacks) {
        ExternalShortCodeRelayDialog(
            onCaptured = callbacks.onCaptured,
            onFallbackManual = callbacks.onFallbackManual,
            onDismiss = callbacks.onDismiss
        )
    }

    companion object {
        const val ID = "capture.external_relay"
    }
}

/** Fetches the components manifest from the configurable remote source. */
class OnlineComponentSourceModule(
    private val configProvider: () -> ComponentSourceConfig,
    private val fetcher: ComponentTextFetcher = HttpComponentTransport,
    override val priority: Int = 10
) : ComponentSourceProvider {
    override val id: String = ID
    override val displayName: String = "联机组件源"
    override val description: String = "从配置的远端清单按需拉取、校验并更新组件"
    override val capabilityType: String = CapabilityType.COMPONENT_SOURCE

    override fun isAvailable(): Boolean = configProvider().isUsable
    override fun register() = Unit
    override fun unregister() = Unit

    override fun loadManifestJson(): String = fetcher.fetch(configProvider().manifestUrl)

    companion object {
        const val ID = "source.online_components"
    }
}

/** A downloaded component payload currently participating in the registry. */
class InstalledComponentModule(
    val componentId: String,
    override val displayName: String,
    val version: String,
    private val payload: File
) : RuntimeModule {
    override val id: String = moduleIdFor(componentId)
    override val description: String = "已安装组件 v$version"
    override val capabilityType: String = CapabilityType.COMPONENT_PACKAGE
    override val priority: Int = 0

    override fun isAvailable(): Boolean = payload.isFile && payload.length() > 0L
    override fun register() = Unit
    override fun unregister() = Unit

    companion object {
        const val ID_PREFIX = "component."
        fun moduleIdFor(componentId: String): String = ID_PREFIX + componentId
    }
}
