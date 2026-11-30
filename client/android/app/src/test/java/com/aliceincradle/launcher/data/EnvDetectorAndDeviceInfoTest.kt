package com.aliceincradle.launcher.data

import com.aliceincradle.launcher.bridge.EnvDetector
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnvDetectorAndDeviceInfoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deviceInfoSamplesMeminfoAndDegradesWhenUnavailable() {
        val proc = tempFolder.newFolder("proc")
        File(proc, "meminfo").writeText(
            """
            MemTotal:       8192000 kB
            MemFree:        1024000 kB
            MemAvailable:   4096000 kB
            """.trimIndent()
        )
        val summary = DeviceInfoProvider.sampleMemorySummary(null, procRoot = proc)
        assertTrue(summary.contains("3.91") || summary.contains("4.00") || summary.contains("GB"))

        val emptyProc = tempFolder.newFolder("empty_proc")
        assertEquals("--", DeviceInfoProvider.sampleMemorySummary(null, procRoot = emptyProc))

        val detector = EnvDetector(
            procRoot = emptyProc,
            allowBareCommandFallback = false,
            envProvider = { emptyMap() }
        )
        val python = detector.detectPython()
        val aicDir = detector.detectAicDirectory(null)
        assertFalse(python.isInstalled)
        assertEquals(EnvDetector.MISSING_PYTHON_LABEL, python.versionText)
        assertFalse(aicDir.isDetected)
        assertEquals(EnvDetector.MISSING_AIC_DIR_LABEL, aicDir.displayPath)
        assertFalse(detector.isGameRunning())
    }

    @Test
    fun detectsAicDirectoryAndGameProcessFromProcRoot() {
        val proc = tempFolder.newFolder("proc_game")
        val pidDir = File(proc, "4242").apply { mkdirs() }
        File(pidDir, "cmdline").writeText("wine\u0000AliceInCradle.exe\u0000-popupwindow")

        val gameDir = tempFolder.newFolder("game_root")
        File(gameDir, "AliceInCradle.exe").writeText("stub")

        val detector = EnvDetector(
            procRoot = proc,
            allowBareCommandFallback = false,
            envProvider = { mapOf("AIC_GAME_DIR" to gameDir.absolutePath) }
        )

        val aic = detector.detectAicDirectory(null)
        assertTrue(aic.isDetected)
        assertTrue(aic.hasExecutable)
        assertEquals(gameDir.absolutePath, aic.displayPath)

        val process = detector.probeGameProcess()
        assertTrue(detector.isGameRunning())
        assertTrue(process.isAlive)
        assertEquals(4242, process.pid)
        assertNotNull(process.versionName)
    }
}
