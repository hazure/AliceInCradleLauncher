package com.aliceincradle.launcher.runtime

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class T44RuntimeContractTest {

    @Test
    fun archiveExtractorRegistrySupportsDynamicRegisterUnregisterAndBlocksZipSlip() {
        val customId = "extractor.test_custom"
        val custom = object : PluggableArchiveExtractor {
            override val id: String = customId
            override val displayName: String = "Test Custom"
            override val supportedExtensions: Set<String> = setOf("tar")
            override fun isAvailable(): Boolean = true
            override fun extract(archiveFile: File, destDir: File, onProgress: (ExtractProgress) -> Unit) = Unit
        }
        ArchiveExtractorRegistry.register(custom)
        assertNotNull(ArchiveExtractorRegistry.resolveForFile(File("game.tar")))
        ArchiveExtractorRegistry.unregister(customId)
        assertNull(ArchiveExtractorRegistry.resolveForFile(File("game.tar")))

        val tempDir = createTempDirectory("aicl_zipslip").toFile()
        try {
            var blocked = false
            try {
                ArchiveExtractorRegistry.validateZipSlip(tempDir, "../../evil.exe")
            } catch (_: IOException) {
                blocked = true
            }
            assertTrue("Expected Zip-Slip traversal to be blocked", blocked)
        } finally {
            tempDir.deleteRecursively()
        }
    }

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
    fun gameRuntimeBackendRegistryFallsBackToPlaceholderAndSupportsTakeover() = runBlocking {
        val tempDir = createTempDirectory("aicl_backend").toFile()
        val stubExe = File(tempDir, "stub.exe").apply { writeText("stub") }
        val customId = "fex_real_test"
        try {
            val initial = GameRuntimeBackendRegistry.resolveBestBackend()
            assertNotNull(initial)
            assertEquals("fex_placeholder", initial?.backendId)
            val placeholderRes = initial!!.launch(RuntimeLaunchRequest(tempDir, stubExe))
            assertTrue(placeholderRes.success)
            assertTrue(placeholderRes.isPlaceholder)

            val realBackend = object : GameRuntimeBackend {
                override val backendId: String = customId
                override val displayName: String = "Real FEX"
                override val priority: Int = 100
                override fun isAvailable(): Boolean = true
                override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult =
                    RuntimeLaunchResult(true, backendId, "Launched via Real FEX", isPlaceholder = false)
            }
            GameRuntimeBackendRegistry.register(realBackend)
            val best = GameRuntimeBackendRegistry.resolveBestBackend()
            assertEquals(customId, best?.backendId)
            val realRes = best!!.launch(RuntimeLaunchRequest(tempDir, stubExe))
            assertTrue(realRes.success)
            assertTrue(!realRes.isPlaceholder)
        } finally {
            GameRuntimeBackendRegistry.unregister(customId)
            tempDir.deleteRecursively()
        }
    }
}
