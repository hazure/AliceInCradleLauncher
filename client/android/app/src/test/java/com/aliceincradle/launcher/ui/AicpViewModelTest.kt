package com.aliceincradle.launcher.ui

import com.aliceincradle.launcher.capability.AicpBinaryResolution
import com.aliceincradle.launcher.capability.AicpBinarySource
import com.aliceincradle.launcher.runtime.AICPClient
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class AicpViewModelTest {

    @Test
    fun applyAicpPatchTransitionsToSuccessAndUpdatesSummary() {
        val tmpDir = Files.createTempDirectory("aicp-vm-success").toFile()
        try {
            val fakeBin = File(tmpDir, "libaicp.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val client = AICPClient(
                binaryResolver = { AicpBinaryResolution(fakeBin, AicpBinarySource.NATIVE_LIB, "ok") },
                processFactory = { _, _ ->
                    StubProcess(
                        stdout = """{"schemaVersion":2,"command":"apply","success":true,"data":{"ok":true,"patchId":"unmosaic","patchVersion":"1.2.0","gameDir":"/g","dryRun":false,"changedCount":3,"durationMs":42},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderr = "[PROGRESS] 50% (patching)\n[PROGRESS] 100% (done)\n",
                        code = 0
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                aicpClientOverride = client
            )
            vm.applyAicpPatch(manifestPath = "/tmp/manifest.json", gameDir = "/tmp/game")

            val state = vm.uiState.value.aicpPatch
            assertEquals(AicpPatchPhase.SUCCESS, state.phase)
            assertEquals(100, state.progressPercent)
            assertTrue(state.summaryMessage?.contains("unmosaic") == true)
            assertNotNull(state.snackbarMessage)

            vm.consumeAicpSnackbar()
            assertEquals(null, vm.uiState.value.aicpPatch.snackbarMessage)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun applyAicpPatchTransitionsToErrorOnFailure() {
        val tmpDir = Files.createTempDirectory("aicp-vm-error").toFile()
        try {
            val fakeBin = File(tmpDir, "libaicp.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val client = AICPClient(
                binaryResolver = { AicpBinaryResolution(fakeBin, AicpBinarySource.NATIVE_LIB, "ok") },
                processFactory = { _, _ ->
                    StubProcess(
                        stdout = """{"schemaVersion":2,"command":"apply","success":false,"error":{"code":"GAME_DIR_REQUIRED","message":"game dir missing"},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderr = "[ERROR] apply (GAME_DIR_REQUIRED): game dir missing\n",
                        code = 1
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                aicpClientOverride = client
            )
            vm.applyAicpPatch(manifestPath = "/tmp/manifest.json", gameDir = "/tmp/missing")

            val state = vm.uiState.value.aicpPatch
            assertEquals(AicpPatchPhase.ERROR, state.phase)
            assertTrue(state.errorMessage?.contains("GAME_DIR_REQUIRED") == true)
            assertTrue(state.snackbarMessage?.contains("game dir missing") == true)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private class StubProcess(
        stdout: String,
        stderr: String,
        private val code: Int
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = code
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = code
        override fun destroy() = Unit
    }
}
