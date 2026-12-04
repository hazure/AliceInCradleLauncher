package com.aliceincradle.launcher.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Locale

/** Maps self-describing layout icon tokens strictly to native Android Material Icons (zero Emoji). */
internal fun resolveNativeMaterialIcon(iconKey: String?): ImageVector {
    return when (iconKey?.trim()?.lowercase(Locale.ROOT)) {
        "play_arrow", "play" -> Icons.Filled.PlayArrow
        "stop" -> Icons.Filled.Stop
        "download" -> Icons.Filled.Download
        "settings" -> Icons.Filled.Settings
        "refresh" -> Icons.Filled.Refresh
        "verified_user", "verify" -> Icons.Outlined.VerifiedUser
        "memory" -> Icons.Outlined.Memory
        "speed" -> Icons.Outlined.Speed
        "tune" -> Icons.Outlined.Tune
        "layers" -> Icons.Outlined.Layers
        "terminal" -> Icons.Outlined.Terminal
        "display_settings" -> Icons.Outlined.DisplaySettings
        "monitor_heart" -> Icons.Outlined.MonitorHeart
        "volume_up" -> Icons.AutoMirrored.Outlined.VolumeUp
        "restart_alt" -> Icons.Outlined.RestartAlt
        "extension" -> Icons.Outlined.Extension
        else -> Icons.Outlined.Info
    }
}
