package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.CapabilityRegistry
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class FexWineRuntimeTest {

    @Test
    fun wineExtractorSafelyExtractsTarGzSkipsIdempotentlyAndRejectsTraversal() {
        val root = Files.createTempDirectory("aicl-wine-extract").toFile()
        try {
            val depsWineDir = File(root, "deps/wine").apply { mkdirs() }
            val runtimeDir = File(root, "runtime/wine")
            val archive = File(depsWineDir, "aicp-wine-fex-arm64-11.16.tar.gz")
            writeTestTarGz(
                target = archive,
                entries = listOf(
                    TarTestEntry("bin/wine", "#!/bin/sh\necho ok\n".toByteArray(), mode = 0x1ED),
                    TarTestEntry("lib/wine/aarch64-windows/libarm64ecfex.dll", "arm64ec".toByteArray(), mode = 0x1A4),
                    TarTestEntry("lib/wine/aarch64-windows/libwow64fex.dll", "wow64".toByteArray(), mode = 0x1A4),
                    TarTestEntry("BUILD_METADATA.json", """{"version":"hangover-11.16"}""".toByteArray(), mode = 0x1A4)
                )
            )

            val first = WineRuntimeExtractor.ensureWineRuntimeReady(depsWineDir, runtimeDir)
            assertFalse(first.reusedExisting)
            assertTrue(first.wineBinary.isFile)
            assertTrue(first.wineBinary.canExecute())
            assertNotNull(first.arm64ecFexDll)
            assertNotNull(first.wow64FexDll)
            assertEquals("hangover-11.16", first.versionLabel)

            // Second call must idempotently reuse existing ready runtime without re-extracting.
            val second = WineRuntimeExtractor.ensureWineRuntimeReady(depsWineDir, runtimeDir)
            assertTrue(second.reusedExisting)
            assertEquals(first.wineBinary.canonicalPath, second.wineBinary.canonicalPath)

            // Path traversal archive must be rejected.
            val evilArchive = File(root, "evil.tar.gz")
            writeTestTarGz(
                target = evilArchive,
                entries = listOf(
                    TarTestEntry("../escape.sh", "evil".toByteArray(), mode = 0x1ED)
                )
            )
            val evilDest = File(root, "evil_dest").apply { mkdirs() }
            try {
                WineRuntimeExtractor.extractTarOrTarGz(evilArchive, evilDest)
                fail("Expected PATH_TRAVERSAL exception")
            } catch (ex: WineRuntimeException) {
                assertEquals("PATH_TRAVERSAL", ex.code)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun envBuilderSkipsMissingOrEmptyFexRootFsAndInjectsWhenValid() {
        val root = Files.createTempDirectory("aicl-fex-env").toFile()
        try {
            val depsDir = File(root, "deps").apply { mkdirs() }
            val depsFexDir = File(depsDir, "fex").apply { mkdirs() }
            val wineRoot = File(root, "runtime/wine").apply { mkdirs() }
            val wineBin = File(wineRoot, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }
            val wineLib = File(wineRoot, "lib").apply { mkdirs() }
            val winePrefix = File(root, "runtime/wineprefix").apply { mkdirs() }
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val layout = WineRuntimeLayout(
                runtimeRoot = wineRoot,
                wineBinary = wineBin,
                wineserverBinary = null,
                libDir = wineLib,
                arm64ecFexDll = null,
                wow64FexDll = null,
                versionLabel = "hangover-11.16",
                reusedExisting = true
            )

            // Case 1: Empty deps/fex containing only RootFS_links.json metadata -> must SKIP FEX_ROOTFS!
            File(depsFexDir, "RootFS_links.json").writeText("""{"links":[]}""")
            val builtSkipped = FexWineEnvBuilder.build(
                wineLayout = layout,
                depsDir = depsDir,
                depsFexDir = depsFexDir,
                winePrefixDir = winePrefix,
                gameRootDir = gameDir,
                config = FexWineRuntimeConfig(),
                baseEnv = mapOf("PATH" to "/usr/bin", "FEX_ROOTFS" to "/stale/invalid/path")
            )
            assertEquals(FexRootFsStatus.SKIPPED_MISSING_OR_EMPTY, builtSkipped.fexRootFsStatus)
            assertFalse("FEX_ROOTFS must not be injected when deps/fex has no real RootFS", builtSkipped.env.containsKey("FEX_ROOTFS"))
            assertNull(builtSkipped.resolvedFexRootFs)
            assertTrue(builtSkipped.warnings.isNotEmpty())
            assertEquals(winePrefix.canonicalPath, builtSkipped.env["WINEPREFIX"])
            assertEquals("1", builtSkipped.env["FEX_X87REDUCEDPRECISION"])
            assertEquals("d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d", builtSkipped.env["WINEDLLOVERRIDES"])
            assertTrue(builtSkipped.env["PATH"]!!.startsWith(wineBin.parentFile!!.canonicalPath))
            assertTrue(builtSkipped.env["LD_LIBRARY_PATH"]!!.contains(wineLib.canonicalPath))

            // Case 2: FAIL_FAST policy rejects missing/empty FEX_ROOTFS gracefully.
            try {
                FexWineEnvBuilder.build(
                    wineLayout = layout,
                    depsDir = depsDir,
                    depsFexDir = depsFexDir,
                    winePrefixDir = winePrefix,
                    gameRootDir = gameDir,
                    config = FexWineRuntimeConfig(missingFexRootFsPolicy = MissingFexRootFsPolicy.FAIL_FAST),
                    baseEnv = emptyMap()
                )
                fail("Expected FEX_ROOTFS_UNAVAILABLE")
            } catch (ex: FexWineEnvException) {
                assertEquals("FEX_ROOTFS_UNAVAILABLE", ex.code)
            }

            // Case 3: Real non-empty SquashFS RootFS image -> injects FEX_ROOTFS!
            val sqsh = File(depsFexDir, "Ubuntu_24_04.sqsh").apply { writeBytes(ByteArray(128) { 0x5A }) }
            val builtInjected = FexWineEnvBuilder.build(
                wineLayout = layout,
                depsDir = depsDir,
                depsFexDir = depsFexDir,
                winePrefixDir = winePrefix,
                gameRootDir = gameDir,
                config = FexWineRuntimeConfig(),
                baseEnv = emptyMap()
            )
            assertEquals(FexRootFsStatus.INJECTED, builtInjected.fexRootFsStatus)
            assertEquals(sqsh.canonicalPath, builtInjected.env["FEX_ROOTFS"])
            assertTrue(builtInjected.warnings.isEmpty())

            // Case 4: WINEPREFIX overlapping gameDir is rejected.
            try {
                FexWineEnvBuilder.build(
                    wineLayout = layout,
                    depsDir = depsDir,
                    depsFexDir = depsFexDir,
                    winePrefixDir = File(gameDir, "nested_prefix").apply { mkdirs() },
                    gameRootDir = gameDir,
                    config = FexWineRuntimeConfig(),
                    baseEnv = emptyMap()
                )
                fail("Expected WINEPREFIX_OVERLAPS_GAME_DIR")
            } catch (ex: FexWineEnvException) {
                assertEquals("WINEPREFIX_OVERLAPS_GAME_DIR", ex.code)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun dxvkMounterCopiesIdempotentlyAndReCopiesOnContentChange() {
        val root = Files.createTempDirectory("aicl-dxvk").toFile()
        try {
            val dxvkX64 = File(root, "deps/dxvk/x64").apply { mkdirs() }
            val d3d11Src = File(dxvkX64, "d3d11.dll").apply { writeText("d3d11-v1") }
            val dxgiSrc = File(dxvkX64, "dxgi.dll").apply { writeText("dxgi-v1") }
            val winePrefix = File(root, "runtime/wineprefix").apply { mkdirs() }

            val first = DxvkMounter.mount(
                depsDxvkDir = File(root, "deps/dxvk"),
                winePrefixDir = winePrefix,
                requireAll = true
            )
            assertEquals(2, first.copiedCount)
            assertEquals(0, first.skippedCount)
            val d3d11Dst = File(winePrefix, "drive_c/windows/system32/d3d11.dll")
            val dxgiDst = File(winePrefix, "drive_c/windows/system32/dxgi.dll")
            assertEquals(AicpAssetDeployer.computeSha256(d3d11Src), AicpAssetDeployer.computeSha256(d3d11Dst))
            assertEquals(AicpAssetDeployer.computeSha256(dxgiSrc), AicpAssetDeployer.computeSha256(dxgiDst))

            // Second mount must idempotently skip both files.
            val second = DxvkMounter.mount(
                depsDxvkDir = File(root, "deps/dxvk"),
                winePrefixDir = winePrefix,
                requireAll = true
            )
            assertEquals(0, second.copiedCount)
            assertEquals(2, second.skippedCount)

            // Updating source d3d11.dll re-copies only the changed file.
            d3d11Src.writeText("d3d11-v2-updated")
            val third = DxvkMounter.mount(
                depsDxvkDir = File(root, "deps/dxvk"),
                winePrefixDir = winePrefix,
                requireAll = true
            )
            assertEquals(1, third.copiedCount)
            assertEquals(1, third.skippedCount)
            assertEquals(AicpAssetDeployer.computeSha256(d3d11Src), AicpAssetDeployer.computeSha256(d3d11Dst))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pathValidatorHandlesSpacesChineseUnicodeAndFallbackExecutable() {
        val root = Files.createTempDirectory("aicl-unicode-path").toFile()
        try {
            val gameDir = File(root, "0.26 测试 版 - Alice In Cradle").apply { mkdirs() }
            val exeFile = File(gameDir, "AliceInCradle.exe").apply { writeText("MZ-fake-pe") }
            val wineBin = File(root, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }

            // Requested stub.exe absent -> falls back to soft-coded AliceInCradle.exe candidate.
            val resolved = GamePathValidator.resolveAndValidate(
                gameRootDir = gameDir,
                requestedExecutable = File(gameDir, "stub.exe"),
                candidateNames = listOf("stub.exe", "AliceInCradle.exe")
            )
            assertEquals(exeFile.canonicalPath, resolved.executableFile.canonicalPath)

            val argv = GamePathValidator.buildIndependentArgv(wineBin, resolved.executableFile)
            assertEquals(2, argv.size)
            assertEquals(wineBin.canonicalPath, argv[0])
            assertEquals(exeFile.canonicalPath, argv[1])
            assertTrue(argv[1].contains("测试 版"))

            val escaped = GamePathValidator.escapeForShellArgument("/tmp/测试 目录/it's stub.exe")
            assertEquals("'/tmp/测试 目录/it'\\''s stub.exe'", escaped)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun realBackendReplacesPlaceholderViaRegistryAndStreamsStdoutStderr() = runBlocking {
        val root = Files.createTempDirectory("aicl-real-backend").toFile()
        val filesDir = File(root, "files").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val paths = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir }
        )

        val depsWineDir = paths.depsWineDir.apply { mkdirs() }
        writeTestTarGz(
            target = File(depsWineDir, "aicp-wine-fex-arm64-11.16.tar.gz"),
            entries = listOf(
                TarTestEntry("bin/wine", "#!/bin/sh\n".toByteArray(), mode = 0x1ED),
                TarTestEntry("lib/wine/aarch64-windows/libarm64ecfex.dll", "arm64ec".toByteArray(), mode = 0x1A4),
                TarTestEntry("lib/wine/aarch64-windows/libwow64fex.dll", "wow64".toByteArray(), mode = 0x1A4)
            )
        )
        val dxvkDir = paths.depsDxvkDir.apply { mkdirs() }
        File(dxvkDir, "d3d11.dll").writeText("d3d11")
        File(dxvkDir, "dxgi.dll").writeText("dxgi")

        val gameDir = File(root, "Games/0.26 中文 测试-AliceInCradle").apply { mkdirs() }
        val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

        var capturedCmd: List<String> = emptyList()
        var capturedEnv: Map<String, String> = emptyMap()
        val capturedLogs = java.util.Collections.synchronizedList(mutableListOf<String>())

        val backend = FexWineGameRuntimeBackend(
            pathProvider = paths,
            baseEnvProvider = { mapOf("PATH" to "/system/bin") },
            processFactory = { cmd, _, env ->
                capturedCmd = cmd
                capturedEnv = env
                FakeGameProcess(
                    stdoutText = "Unity engine init\nGame ready\n",
                    stderrText = "wine: created configuration\n",
                    exitCode = 0
                )
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        val registry = CapabilityRegistry()
        val module = FexWineRuntimeModule(paths, backendInstance = backend)
        try {
            assertTrue(registry.register(module))
            val resolvedModule = registry.resolve(CapabilityType.GAME_RUNTIME) as? GameRuntimeProvider
            assertNotNull(resolvedModule)
            assertEquals(FexWineGameRuntimeBackend.BACKEND_ID, GameRuntimeBackendRegistry.resolveBestBackend()?.backendId)

            val result = resolvedModule!!.backend().launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = stubExe,
                    onLog = { capturedLogs += it }
                )
            )
            assertTrue(result.success)
            assertFalse(result.isPlaceholder)
            assertEquals(0, result.exitCode)
            assertEquals(2, capturedCmd.size)
            assertEquals(stubExe.canonicalPath, capturedCmd[1])
            assertFalse(capturedEnv.containsKey("FEX_ROOTFS"))
            assertEquals("1", capturedEnv["FEX_X87REDUCEDPRECISION"])
            assertEquals("d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d", capturedEnv["WINEDLLOVERRIDES"])
            assertEquals(paths.winePrefixDir.canonicalPath, capturedEnv["WINEPREFIX"])
            assertTrue(File(paths.winePrefixDir, "drive_c/windows/system32/d3d11.dll").isFile)
            assertTrue(File(paths.winePrefixDir, "drive_c/windows/system32/dxgi.dll").isFile)
            assertTrue(capturedLogs.any { it.contains("[OUT] Unity engine init") })
            assertTrue(capturedLogs.any { it.contains("[ERR] wine: created configuration") })
        } finally {
            registry.unregister(FexWineRuntimeModule.ID)
            root.deleteRecursively()
        }
    }

    private data class TarTestEntry(
        val name: String,
        val bytes: ByteArray,
        val mode: Int
    )

    private fun writeTestTarGz(target: File, entries: List<TarTestEntry>) {
        GZIPOutputStream(FileOutputStream(target)).use { gz ->
            for (entry in entries) {
                val header = ByteArray(512)
                writeAscii(header, 0, 100, entry.name)
                writeOctal(header, 100, 8, entry.mode.toLong())
                writeOctal(header, 108, 8, 0L)
                writeOctal(header, 116, 8, 0L)
                writeOctal(header, 124, 12, entry.bytes.size.toLong())
                writeOctal(header, 136, 12, 1700000000L)
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                writeAscii(header, 257, 6, "ustar")
                header[263] = '0'.code.toByte()
                header[264] = '0'.code.toByte()
                var checksum = 0L
                for (b in header) checksum += (b.toInt() and 0xFF)
                writeOctal(header, 148, 7, checksum)
                header[155] = ' '.code.toByte()

                gz.write(header)
                gz.write(entry.bytes)
                val rem = entry.bytes.size % 512
                if (rem != 0) {
                    gz.write(ByteArray(512 - rem))
                }
            }
            gz.write(ByteArray(1024))
        }
    }

    private fun writeAscii(buf: ByteArray, offset: Int, len: Int, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(bytes, 0, buf, offset, minOf(bytes.size, len))
    }

    private fun writeOctal(buf: ByteArray, offset: Int, len: Int, value: Long) {
        val formatted = value.toString(8).padStart(len - 1, '0')
        writeAscii(buf, offset, len - 1, formatted)
        buf[offset + len - 1] = 0
    }

    private class FakeGameProcess(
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
