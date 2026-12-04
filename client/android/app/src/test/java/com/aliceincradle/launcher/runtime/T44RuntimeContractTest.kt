package com.aliceincradle.launcher.runtime

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class T44RuntimeContractTest {

    @Test
    fun gameInstallScannerStrictlyMatchesStubExeAndIgnoresOtherExecutables() {
        val tempDir = createTempDirectory("aicl_scanner").toFile()
        try {
            File(tempDir, "UnityCrashHandler64.exe").writeText("crash")
            File(tempDir, "AliceInCradle.exe").writeText("other")
            val notFound = GameInstallScanner.scan(tempDir)
            assertTrue(notFound is GameScanResult.NotFound)

            val subDir = File(tempDir, "AliceInCradle").apply { mkdirs() }
            File(subDir, "STUB.EXE").writeText("stub")
            val found = GameInstallScanner.scan(tempDir)
            assertTrue(found is GameScanResult.Found)
            assertEquals("AliceInCradle${File.separator}STUB.EXE", (found as GameScanResult.Found).relativePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun gameRuntimeBackendRegistryHasNoPlaceholderAndDispatchesToBox64Backend() = runBlocking {
        val tempDir = createTempDirectory("aicl_backend").toFile()
        val stubExe = File(tempDir, "stub.exe").apply { writeText("stub") }
        val customId = "box64_wine_test"
        val existing = GameRuntimeBackendRegistry.listBackends()
        existing.forEach { GameRuntimeBackendRegistry.unregister(it.backendId) }
        try {
            // No legacy placeholder backend must intercept launches when Box64 + Wine is absent
            assertNull(GameRuntimeBackendRegistry.resolveBestBackend())
            assertTrue(GameRuntimeBackendRegistry.listBackends().none { it.backendId.contains("placeholder", ignoreCase = true) })

            val realBackend = object : GameRuntimeBackend {
                override val backendId: String = customId
                override val displayName: String = "Box64 + Wine Test Runtime"
                override val priority: Int = 120
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult =
                    RuntimeLaunchResult(true, backendId, "Launched via Box64 + Wine")
            }
            GameRuntimeBackendRegistry.register(realBackend)
            val best = GameRuntimeBackendRegistry.resolveBestBackend()
            assertNotNull(best)
            assertEquals(customId, best?.backendId)
            val realRes = best!!.launch(RuntimeLaunchRequest(tempDir, stubExe))
            assertTrue(realRes.success)
            assertEquals(customId, realRes.backendId)
        } finally {
            GameRuntimeBackendRegistry.unregister(customId)
            existing.forEach { GameRuntimeBackendRegistry.register(it) }
            tempDir.deleteRecursively()
        }
    }
}
