package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.AicpBinaryResolution
import com.aliceincradle.launcher.capability.AicpBinarySource
import com.aliceincradle.launcher.capability.AicpBuildMode
import com.aliceincradle.launcher.capability.AicpDeployStatus
import com.aliceincradle.launcher.capability.DependencyAssetSpec
import com.aliceincradle.launcher.capability.RuntimeDepsManifest
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class RuntimeProvisioningTest {

    @Test
    fun debugModeReusesNativeLibInPlaceWithoutCopyingToFiles() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8-debug").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }
            val nativeLib = File(nativeDir, StoragePathProvider.AICP_NATIVE_LIB_NAME).apply {
                writeText("elf-aicp")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            val probe = AicpAssetDeployer.probeAicpStatus(paths, AicpBuildMode.DEBUG_BUNDLED)
            assertEquals(AicpDeployStatus.READY_NATIVE, probe.status)
            assertEquals(nativeLib.absolutePath, probe.binaryFile?.absolutePath)

            val httpCalls = AtomicInteger(0)
            val downloader = RuntimeAssetDownloader(
                transport = object : AssetHttpTransport {
                    override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                        httpCalls.incrementAndGet()
                        error("Should not download when native libaicp.so is ready")
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val provisioned = AicpAssetDeployer.provisionAicpBinary(
                pathProvider = paths,
                spec = DependencyAssetSpec("aicp", "AICP", "1.0", "aicp", "https://example.invalid/aicp"),
                buildMode = AicpBuildMode.DEBUG_BUNDLED,
                downloader = downloader
            )
            assertEquals(AicpDeployStatus.READY_NATIVE, provisioned.status)
            assertEquals(0, httpCalls.get())
            assertFalse("Debug must never copy native libaicp.so into files/", paths.aicpFallbackBinaryFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun releaseModeStartsUninitializedThenDownloadsWith302MirrorFallbackAndShaCheck() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8-release").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )

            val initial = AicpAssetDeployer.probeAicpStatus(paths, AicpBuildMode.RELEASE_ON_DEMAND)
            assertEquals(AicpDeployStatus.UNINITIALIZED, initial.status)

            val payload = "#!/bin/sh\necho aicp\n".toByteArray(StandardCharsets.UTF_8)
            val expectedSha = sha256Hex(payload)
            val visitedUrls = mutableListOf<String>()
            val downloader = RuntimeAssetDownloader(
                transport = object : AssetHttpTransport {
                    override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                        visitedUrls += url
                        return when (url) {
                            "https://primary.test/aicp" -> HttpStreamResponse(503, 0L)
                            "https://mirror.test/aicp" -> HttpStreamResponse(302, 0L, redirectLocation = "https://cdn.test/aicp-real")
                            "https://cdn.test/aicp-real" -> HttpStreamResponse(200, payload.size.toLong(), bodyStream = ByteArrayInputStream(payload))
                            else -> HttpStreamResponse(404, 0L)
                        }
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val spec = DependencyAssetSpec(
                id = "aicp",
                displayName = "AICP",
                version = "1.0",
                archiveName = "aicp-linux-arm64",
                primaryUrl = "https://primary.test/aicp",
                mirrorUrls = listOf("https://mirror.test/aicp"),
                expectedSha256 = expectedSha,
                sizeBytes = payload.size.toLong()
            )
            val result = AicpAssetDeployer.provisionAicpBinary(
                pathProvider = paths,
                spec = spec,
                buildMode = AicpBuildMode.RELEASE_ON_DEMAND,
                downloader = downloader
            )
            assertEquals(AicpDeployStatus.READY_FILES, result.status)
            assertTrue(paths.aicpFallbackBinaryFile.isFile)
            assertTrue(paths.aicpFallbackBinaryFile.canExecute())
            assertEquals(
                listOf("https://primary.test/aicp", "https://mirror.test/aicp", "https://cdn.test/aicp-real"),
                visitedUrls
            )

            // Verify SHA mismatch cleans up .part and never creates target file.
            val badTarget = File(root, "corrupt.bin")
            try {
                downloader.download(
                    spec = spec.copy(expectedSha256 = "0".repeat(64)),
                    targetFile = badTarget
                )
                fail("Expected AssetDownloadException on SHA mismatch")
            } catch (ex: AssetDownloadException) {
                assertEquals("ALL_SOURCES_FAILED", ex.code)
                assertFalse(badTarget.exists())
                assertFalse(File(root, "corrupt.bin.part").exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun tarGzStripsSingleTopDirHandlesSymlinkAndExtractsDxvkX64Whitelist() {
        val root = Files.createTempDirectory("aicl-r8-tar").toFile()
        try {
            val wineArchive = File(root, "wine.tar.gz")
            wineArchive.writeBytes(
                buildTarGzBytes(
                    listOf(
                        TarBuildEntry("aicp-wine-fex-11.16/bin/wine", "#!/bin/sh\n".toByteArray(), mode = 0x1ED),
                        TarBuildEntry("aicp-wine-fex-11.16/bin/wine64", ByteArray(0), mode = 0x1ED, typeFlag = '2', linkName = "wine"),
                        TarBuildEntry("aicp-wine-fex-11.16/lib/wine/aarch64-windows/libarm64ecfex.dll", "fex".toByteArray(), mode = 0x1A4)
                    )
                )
            )
            val wineRuntimeDir = File(root, "files/runtime/wine")
            val layout = WineRuntimeExtractor.installArchive(wineArchive, wineRuntimeDir)
            assertEquals(File(wineRuntimeDir, "bin/wine").canonicalPath, layout.wineBinary.canonicalPath)
            assertTrue("Single top-level folder must be stripped", File(wineRuntimeDir, "bin/wine").isFile)
            assertTrue("Symlink or fallback copy wine64 must exist", File(wineRuntimeDir, "bin/wine64").exists())

            val dxvkArchive = File(root, "dxvk-3.2.tar.gz")
            dxvkArchive.writeBytes(
                buildTarGzBytes(
                    listOf(
                        TarBuildEntry("dxvk-3.2/README.md", "readme".toByteArray(), mode = 0x1A4),
                        TarBuildEntry("dxvk-3.2/x32/d3d11.dll", "WRONG-32BIT".toByteArray(), mode = 0x1A4),
                        TarBuildEntry("dxvk-3.2/x64/d3d11.dll", "REAL-64BIT-D3D11".toByteArray(), mode = 0x1A4),
                        TarBuildEntry("dxvk-3.2/x64/dxgi.dll", "REAL-64BIT-DXGI".toByteArray(), mode = 0x1A4)
                    )
                )
            )
            val dxvkDir = File(root, "files/deps/dxvk")
            val extracted = DxvkMounter.extractDllsFromArchive(
                archive = dxvkArchive,
                destDxvkDir = dxvkDir,
                allowList = listOf("d3d11.dll", "dxgi.dll"),
                versionLabel = "v3.2"
            )
            assertEquals(setOf("d3d11.dll", "dxgi.dll"), extracted.keys)
            assertEquals("REAL-64BIT-D3D11", File(dxvkDir, "d3d11.dll").readText())
            assertEquals("REAL-64BIT-DXGI", File(dxvkDir, "dxgi.dll").readText())
            assertFalse(File(dxvkDir, "README.md").exists())
            assertTrue(File(dxvkDir, ".dxvk_ready.json").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun autoProvisionerTransitionsEnvironmentFromUninitializedToReadyAndCleansCache() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8-provision").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir }
            )

            val aicpBytes = "#!/bin/sh\necho ok\n".toByteArray()
            val wineTarGz = buildTarGzBytes(
                listOf(
                    TarBuildEntry("wine-bundle/bin/wine", "#!/bin/sh\n".toByteArray(), mode = 0x1ED),
                    TarBuildEntry("wine-bundle/lib/wine/aarch64-windows/libarm64ecfex.dll", "ec".toByteArray(), mode = 0x1A4),
                    TarBuildEntry("wine-bundle/lib/wine/aarch64-windows/libwow64fex.dll", "wow".toByteArray(), mode = 0x1A4)
                )
            )
            val dxvkTarGz = buildTarGzBytes(
                listOf(
                    TarBuildEntry("dxvk-3.2/x64/d3d11.dll", "d3d11-x64".toByteArray(), mode = 0x1A4),
                    TarBuildEntry("dxvk-3.2/x64/dxgi.dll", "dxgi-x64".toByteArray(), mode = 0x1A4)
                )
            )

            val manifest = RuntimeDepsManifest(
                schemaVersion = 1,
                aicp = DependencyAssetSpec("aicp", "AICP", "1.0", "aicp-linux-arm64", "https://mock.test/aicp", expectedSha256 = sha256Hex(aicpBytes)),
                wine = DependencyAssetSpec("wine", "Wine", "11.16", "wine.tar.gz", "https://mock.test/wine.tar.gz", expectedSha256 = sha256Hex(wineTarGz)),
                dxvk = DependencyAssetSpec("dxvk", "DXVK", "3.2", "dxvk.tar.gz", "https://mock.test/dxvk.tar.gz", expectedSha256 = sha256Hex(dxvkTarGz), extractAllowList = listOf("d3d11.dll", "dxgi.dll"))
            )
            val transport = object : AssetHttpTransport {
                override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                    val bytes = when (url) {
                        "https://mock.test/aicp" -> aicpBytes
                        "https://mock.test/wine.tar.gz" -> wineTarGz
                        "https://mock.test/dxvk.tar.gz" -> dxvkTarGz
                        else -> return HttpStreamResponse(404, 0L)
                    }
                    return HttpStreamResponse(200, bytes.size.toLong(), bodyStream = ByteArrayInputStream(bytes))
                }
            }
            val provisioner = RuntimeAutoProvisioner(
                pathProvider = paths,
                buildMode = AicpBuildMode.RELEASE_ON_DEMAND,
                manifestProvider = { manifest },
                downloader = RuntimeAssetDownloader(transport = transport, ioDispatcher = Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined
            )

            val before = provisioner.checkReadiness()
            assertEquals(OverallEnvironmentState.UNINITIALIZED, before.overallState)
            assertEquals(listOf(RuntimeComponentId.AICP, RuntimeComponentId.WINE, RuntimeComponentId.DXVK), before.missingComponents)

            val progressComponents = mutableSetOf<RuntimeComponentId>()
            val after = provisioner.provisionMissing(onProgress = { progressComponents += it.activeComponent })
            assertEquals(OverallEnvironmentState.READY, after.overallState)
            assertTrue(after.isReady)
            assertEquals(setOf(RuntimeComponentId.AICP, RuntimeComponentId.WINE, RuntimeComponentId.DXVK), progressComponents)
            assertFalse("Temp wine archive should be cleaned", File(paths.depsCacheDir, "wine.tar.gz").exists())
            assertFalse("Temp dxvk archive should be cleaned", File(paths.depsCacheDir, "dxvk.tar.gz").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aicpClientGracefullyHandlesNoExecPermissionDenied() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8-noexec").toFile()
        try {
            val fakeBin = File(root, "aicp").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val client = AICPClient(
                binaryResolver = { AicpBinaryResolution(fakeBin, AicpBinarySource.FILES_FALLBACK, "ok") },
                processFactory = { _, _ -> throw IOException("Cannot run program \"aicp\": error=13, Permission denied") },
                ioDispatcher = Dispatchers.Unconfined
            )
            val res = client.version()
            assertFalse(res.success)
            assertEquals("AICP_NOEXEC_EACCES", res.error?.code)
        } finally {
            root.deleteRecursively()
        }
    }

    companion object {
        data class TarBuildEntry(
            val name: String,
            val bytes: ByteArray,
            val mode: Int,
            val typeFlag: Char = '0',
            val linkName: String = ""
        )

        fun buildTarGzBytes(entries: List<TarBuildEntry>): ByteArray {
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { gz ->
                for (entry in entries) {
                    val header = ByteArray(512)
                    writeAscii(header, 0, 100, entry.name)
                    writeOctal(header, 100, 8, entry.mode.toLong())
                    writeOctal(header, 108, 8, 0L)
                    writeOctal(header, 116, 8, 0L)
                    writeOctal(header, 124, 12, entry.bytes.size.toLong())
                    writeOctal(header, 136, 12, 1700000000L)
                    for (i in 148 until 156) header[i] = ' '.code.toByte()
                    header[156] = entry.typeFlag.code.toByte()
                    if (entry.linkName.isNotEmpty()) {
                        writeAscii(header, 157, 100, entry.linkName)
                    }
                    writeAscii(header, 257, 6, "ustar")
                    header[263] = '0'.code.toByte()
                    header[264] = '0'.code.toByte()
                    var checksum = 0L
                    for (b in header) checksum += (b.toInt() and 0xFF)
                    writeOctal(header, 148, 7, checksum)
                    header[155] = ' '.code.toByte()

                    gz.write(header)
                    if (entry.bytes.isNotEmpty()) {
                        gz.write(entry.bytes)
                        val rem = entry.bytes.size % 512
                        if (rem != 0) gz.write(ByteArray(512 - rem))
                    }
                }
                gz.write(ByteArray(1024))
            }
            return out.toByteArray()
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { b ->
                "%02x".format(Locale.ROOT, b.toInt() and 0xFF)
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
    }
}
