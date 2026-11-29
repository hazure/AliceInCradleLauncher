package com.aliceincradle.launcher.capability

import androidx.compose.runtime.Composable
import com.aliceincradle.launcher.ui.GeckoCaptureDialog

/** Embedded GeckoView capture engine; only compiled into the offline full edition. */
class GeckoCaptureEngineModule : CaptureEngineProvider {
    override val id: String = ID
    override val displayName: String = "内置 GeckoView 浏览器内核"
    override val description: String = "应用内完成人机验证并捕获下载链接；可在此停用并回退外部浏览器接力"
    override val capabilityType: String = CapabilityType.CAPTURE_ENGINE
    override val priority: Int = 100

    override fun isAvailable(): Boolean = true
    override fun register() = Unit
    override fun unregister() = Unit

    @Composable
    override fun CaptureContent(callbacks: CaptureCallbacks) {
        GeckoCaptureDialog(
            onCaptured = callbacks.onCaptured,
            onDirectDownloadUrl = callbacks.onDirectDownloadUrl,
            onFallbackExternalRelay = callbacks.onFallbackExternalRelay,
            onFallbackManual = callbacks.onFallbackManual,
            onDismiss = callbacks.onDismiss
        )
    }

    companion object {
        const val ID = "capture.gecko_embedded"
    }
}
