package com.aliceincradle.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import com.aliceincradle.launcher.bridge.EnvDetector
import java.io.File
import java.util.Locale

data class DeviceInfo(
    val cpu: String = "检测中...",
    val gpu: String = "检测中...",
    val memory: String = "检测中...",
    val androidVersion: String = "检测中...",
    val pythonVersion: String = "检测中...",
    val aicVersion: String = "检测中..."
)

object DeviceInfoProvider {
    @Volatile
    private var cachedGpuRenderer: String? = null

    fun load(
        context: Context?,
        envDetector: EnvDetector = EnvDetector(),
        procRoot: File = File("/proc")
    ): DeviceInfo {
        val memText = sampleMemorySummary(context, procRoot)
        val gpuText = probeGpuRenderer(context)
        val envSnapshot = envDetector.probeAll(context)
        val aicText = if (envSnapshot.aicDirectory.isDetected) {
            val suffix = if (envSnapshot.aicDirectory.hasExecutable) "已就绪" else "已探测"
            "$suffix (${envSnapshot.aicDirectory.displayPath})"
        } else {
            envSnapshot.aicDirectory.displayPath
        }

        return DeviceInfo(
            cpu = getCpuInfo(),
            gpu = gpuText,
            memory = memText,
            androidVersion = getAndroidVersion(),
            pythonVersion = envSnapshot.python.versionText,
            aicVersion = aicText
        )
    }

    internal fun sampleMemorySummary(context: Context?, procRoot: File = File("/proc")): String {
        if (context != null) {
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    val memInfo = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(memInfo)
                    if (memInfo.totalMem > 0L) {
                        val totalMb = memInfo.totalMem / BYTES_PER_MB
                        val availMb = (memInfo.availMem / BYTES_PER_MB).coerceIn(0L, totalMb)
                        return formatMemoryGb(availMb, totalMb)
                    }
                }
            } catch (e: SecurityException) {
                SafeProbeIo.warn(TAG, "Permission denied querying ActivityManager memory", e)
            } catch (e: RuntimeException) {
                SafeProbeIo.warn(TAG, "ActivityManager memory probe failed", e)
            }
        }

        val lines = SafeProbeIo.readLines(TAG, File(procRoot, "meminfo")).orEmpty()
        var totalKb = 0L
        var availKb = 0L
        var freeKb = 0L
        for (line in lines) {
            when {
                line.startsWith("MemTotal:") -> totalKb = parseMeminfoKb(line)
                line.startsWith("MemAvailable:") -> availKb = parseMeminfoKb(line)
                line.startsWith("MemFree:") -> freeKb = parseMeminfoKb(line)
            }
        }
        val effectiveAvailKb = if (availKb > 0L) availKb else freeKb
        val totalMb = totalKb / 1024L
        if (totalMb <= 0L) return "--"
        val availMb = (effectiveAvailKb / 1024L).coerceIn(0L, totalMb)
        return formatMemoryGb(availMb, totalMb)
    }

    internal fun formatMemoryGb(availMb: Long, totalMb: Long): String {
        if (totalMb <= 0L) return "--"
        val availGb = availMb / 1024.0
        val totalGb = totalMb / 1024.0
        return String.format(Locale.US, "%.2f / %.2f GB", availGb, totalGb)
    }

    fun probeGpuRenderer(context: Context?): String {
        cachedGpuRenderer?.let { return it }

        var display = EGL14.EGL_NO_DISPLAY
        var eglContext = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        val eglRenderer = try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display != EGL14.EGL_NO_DISPLAY) {
                val version = IntArray(2)
                if (EGL14.eglInitialize(display, version, 0, version, 1)) {
                    val configAttribs = intArrayOf(
                        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_NONE
                    )
                    val configs = arrayOfNulls<EGLConfig>(1)
                    val numConfigs = IntArray(1)
                    if (EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                        numConfigs[0] > 0 && configs[0] != null
                    ) {
                        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                        eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
                        val surfaceAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
                        surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0)
                        if (EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                            GLES20.glGetString(GLES20.GL_RENDERER)?.trim()?.takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }
            } else {
                null
            }
        } catch (e: RuntimeException) {
            SafeProbeIo.warn(TAG, "EGL GPU probe failed", e)
            null
        } catch (e: UnsatisfiedLinkError) {
            SafeProbeIo.warn(TAG, "EGL native library unavailable in test host", e)
            null
        } finally {
            try {
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                    EGL14.eglTerminate(display)
                }
            } catch (e: RuntimeException) {
                SafeProbeIo.warn(TAG, "Failed releasing EGL resources", e)
            }
        }

        val hardwareName = try {
            Build.HARDWARE?.takeIf { it.isNotBlank() } ?: "Device"
        } catch (e: RuntimeException) {
            SafeProbeIo.debug(TAG, "Build.HARDWARE unavailable: ${e.message}")
            "Device"
        }
        val amRenderer = probeGpuFromActivityManager(context, hardwareName)
        val resolved = eglRenderer ?: amRenderer ?: "$hardwareName (GPU)"
        if (eglRenderer != null || amRenderer != null || context != null) {
            cachedGpuRenderer = resolved
        }
        return resolved
    }

    private fun probeGpuFromActivityManager(context: Context?, hardwareName: String): String? {
        if (context == null) return null
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val glVersion = am.deviceConfigurationInfo?.glEsVersion
            if (!glVersion.isNullOrBlank()) "$hardwareName (OpenGL ES $glVersion)" else null
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "SecurityException probing ActivityManager GPU info", e)
            null
        } catch (e: RuntimeException) {
            SafeProbeIo.warn(TAG, "Failed reading ActivityManager GPU info", e)
            null
        }
    }

    private fun parseMeminfoKb(line: String): Long {
        val parts = line.substringAfter(':').trim().split(Regex("\\s+"))
        return parts.firstOrNull()?.toLongOrNull() ?: 0L
    }

    fun getCpuInfo(): String {
        val arch = try {
            val abis: Array<String>? = Build.SUPPORTED_ABIS
            abis?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: System.getProperty("os.arch")
                ?: "unknown"
        } catch (e: RuntimeException) {
            SafeProbeIo.debug(TAG, "Build.SUPPORTED_ABIS unavailable: ${e.message}")
            System.getProperty("os.arch") ?: "unknown"
        }
        val cores = Runtime.getRuntime().availableProcessors()
        return "$arch ($cores Cores)"
    }

    fun getAndroidVersion(): String {
        val release: String? = try {
            Build.VERSION.RELEASE
        } catch (e: RuntimeException) {
            SafeProbeIo.debug(TAG, "Build.VERSION.RELEASE unavailable: ${e.message}")
            null
        }
        val sdkInt = try {
            Build.VERSION.SDK_INT
        } catch (e: RuntimeException) {
            SafeProbeIo.debug(TAG, "Build.VERSION.SDK_INT unavailable: ${e.message}")
            0
        }
        return if (!release.isNullOrBlank()) {
            "Android $release (API $sdkInt)"
        } else {
            "Android --"
        }
    }

    private const val TAG = "DeviceInfoProvider"
    private const val BYTES_PER_MB = 1024L * 1024L
}
