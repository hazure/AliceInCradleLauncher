package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.AicpBinaryResolution
import com.aliceincradle.launcher.capability.AicpBinarySource
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class AicpClientTest {

    @Test
    fun parsesProgressLinesAndIgnoresNonProgressLogs() {
        val p1 = AicpEnvelopeParser.parseProgressLine("[PROGRESS] 42% (patching Assembly-CSharp.dll)")
        assertNotNull(p1)
        assertEquals(42, p1?.percent)
        assertEquals("patching Assembly-CSharp.dll", p1?.detail)

        val p2 = AicpEnvelopeParser.parseProgressLine("[PROGRESS] 100%")
        assertNotNull(p2)
        assertEquals(100, p2?.percent)
        assertEquals("", p2?.detail)

        assertNull(AicpEnvelopeParser.parseProgressLine("[INFO] loading manifest"))
        assertNull(AicpEnvelopeParser.parseProgressLine("[ERROR] failed"))
    }

    @Test
    fun parsesSuccessAndMalformedJsonEnvelopes() {
        val raw = """{"schemaVersion":2,"command":"apply","success":true,"data":{"ok":true,"patchId":"unmosaic","patchVersion":"1.0.0","gameDir":"/tmp/game","dryRun":false,"changedCount":2,"durationMs":150},"timestamp":"2026-12-01T00:00:00Z"}"""
        val env = AicpEnvelopeParser.parse(raw, exitCode = 0, stderrLogs = listOf("[INFO] ok"))
        assertTrue(env.success)
        assertEquals("apply", env.command)
        val summary = AicpEnvelopeParser.parseApplySummary(env)
        assertNotNull(summary)
        assertEquals("unmosaic", summary?.patchId)
        assertEquals(2, summary?.changedCount)

        val bad = AicpEnvelopeParser.parse("not-json", exitCode = 1, stderrLogs = listOf("[ERROR] boom"))
        assertFalse(bad.success)
        assertEquals("INVALID_JSON_RESPONSE", bad.error?.code)
        assertEquals(1, bad.exitCode)
    }

    @Test
    fun clientEnforcesJsonFlagStreamsProgressAndHandlesErrors() = runBlocking {
        val tmpDir = Files.createTempDirectory("aicp-client-test").toFile()
        try {
            val fakeBinary = File(tmpDir, "libaicp.so").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            val capturedCommands = mutableListOf<List<String>>()
            val progressUpdates = mutableListOf<AicpProgressUpdate>()

            val client = AICPClient(
                binaryResolver = {
                    AicpBinaryResolution(fakeBinary, AicpBinarySource.NATIVE_LIB, "ok")
                },
                processFactory = { cmd, _ ->
                    capturedCommands += cmd
                    FakeProcess(
                        stdoutText = """{"schemaVersion":2,"command":"apply","success":true,"data":{"ok":true,"patchId":"p1","patchVersion":"1.0","gameDir":"/g","dryRun":false,"changedCount":1,"durationMs":12},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderrText = "[INFO] start\n[PROGRESS] 25% (step 1)\n[PROGRESS] 100% (done)\n",
                        exitCode = 0
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val res = client.apply("/m.json", "/g", onProgress = { progressUpdates += it })
            assertTrue(res.success)
            assertTrue(capturedCommands.single().contains("--json"))
            assertTrue(capturedCommands.single().contains("--progress"))
            assertEquals(listOf(25, 100), progressUpdates.map { it.percent })

            val failingClient = AICPClient(
                binaryResolver = {
                    AicpBinaryResolution(fakeBinary, AicpBinarySource.NATIVE_LIB, "ok")
                },
                processFactory = { _, _ ->
                    FakeProcess(
                        stdoutText = """{"schemaVersion":2,"command":"apply","success":false,"error":{"code":"PATCH_CONFLICT","message":"conflict"},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderrText = "[ERROR] apply (PATCH_CONFLICT): conflict\n",
                        exitCode = 2
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val failRes = failingClient.apply("/m.json", "/g")
            assertFalse(failRes.success)
            assertEquals(2, failRes.exitCode)
            assertEquals("PATCH_CONFLICT", failRes.error?.code)
            assertTrue(failRes.stderrLogs.any { it.contains("PATCH_CONFLICT") })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun clientReturnsStructuredErrorWhenBinaryMissingOrShaMismatch() = runBlocking {
        val tmpDir = Files.createTempDirectory("aicp-missing-test").toFile()
        try {
            val missingClient = AICPClient(
                binaryResolver = {
                    AicpBinaryResolution(null, AicpBinarySource.MISSING, "missing")
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val missingRes = missingClient.version()
            assertFalse(missingRes.success)
            assertEquals("AICP_BINARY_UNAVAILABLE", missingRes.error?.code)

            val fakeBinary = File(tmpDir, "libaicp.so").apply {
                writeText("hello")
                setExecutable(true, false)
            }
            val shaClient = AICPClient(
                binaryResolver = {
                    AicpBinaryResolution(fakeBinary, AicpBinarySource.NATIVE_LIB, "ok")
                },
                expectedSha256 = "0000000000000000000000000000000000000000000000000000000000000000",
                ioDispatcher = Dispatchers.Unconfined
            )
            val shaRes = shaClient.version()
            assertFalse(shaRes.success)
            assertEquals("AICP_CHECKSUM_MISMATCH", shaRes.error?.code)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun storagePathProviderPrioritizesNativeLibAndDeployerVerifiesSha() {
        val root = Files.createTempDirectory("aicp-storage-test").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            val provider = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            assertEquals(AicpBinarySource.MISSING, provider.resolveAicpBinary().source)

            val fallbackTarget = provider.aicpFallbackBinaryFile
            val sourceFile = File(root, "src_aicp").apply { writeText("aicp-binary-payload") }
            val expectedSha = AicpAssetDeployer.computeSha256(sourceFile)
            AicpAssetDeployer.deployFallbackBinary(sourceFile, fallbackTarget, expectedSha)
            assertEquals(AicpBinarySource.FILES_FALLBACK, provider.resolveAicpBinary().source)

            val nativeFile = File(nativeDir, StoragePathProvider.AICP_NATIVE_LIB_NAME).apply {
                writeText("native-aicp")
                setExecutable(true, false)
            }
            val nativeRes = provider.resolveAicpBinary()
            assertEquals(AicpBinarySource.NATIVE_LIB, nativeRes.source)
            assertEquals(nativeFile.absolutePath, nativeRes.file?.absolutePath)
        } finally {
            root.deleteRecursively()
        }
    }

    private class FakeProcess(
        stdoutText: String,
        stderrText: String,
        private val exitCode: Int
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdoutText.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderrText.toByteArray(StandardCharsets.UTF_8))

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = exitCode
        override fun destroy() = Unit
    }
}
