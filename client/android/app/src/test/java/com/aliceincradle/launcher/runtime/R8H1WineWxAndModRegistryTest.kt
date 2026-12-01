package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.AicpBinaryResolution
import com.aliceincradle.launcher.capability.AicpBinarySource
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.ui.AicpPatchPhase
import com.aliceincradle.launcher.ui.GameLaunchPhase
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class R8H1WineWxAndModRegistryTest {

    @Test
    fun noExecMountDetectionAndNativeLibraryCarrierRedirectionWorkWithoutWritingNativeDir() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h1-wx").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native_ro").apply { mkdirs() }
            val wineRuntime = File(filesDir, "runtime/wine").apply { mkdirs() }
            val wineLib = File(wineRuntime, "lib").apply { mkdirs() }
            val extractedWine = File(wineRuntime, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("extracted-wine")
                setExecutable(true, false)
            }
            val nativeWine = File(nativeDir, "libwine.so").apply {
                writeText("native-libwine")
                setExecutable(true, false)
            }
            val nativeServer = File(nativeDir, "libwineserver.so").apply {
                writeText("native-wineserver")
                setExecutable(true, false)
            }

            // Test /proc/mounts noexec detection
            val mockMounts = File(root, "mock_mounts").apply {
                writeText(
                    """
                    /dev/root / ext4 ro,relatime 0 0
                    /dev/block/userdata ${filesDir.canonicalPath} f2fs rw,nosuid,nodev,noexec,relatime 0 0
                    /dev/block/app ${nativeDir.canonicalPath} ext4 ro,relatime 0 0
                    """.trimIndent()
                )
            }
            assertTrue(WineRuntimeExtractor.detectNoExecMount(wineRuntime, mockMounts))
            assertFalse(WineRuntimeExtractor.detectNoExecMount(nativeDir, mockMounts))

            // Verify nativeLibraryDir carrier redirection keeps libDir linked to extracted runtime/wine/lib
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            val layout = WineRuntimeExtractor.ensureWineRuntimeReady(
                depsWineDir = paths.depsWineDir,
                wineRuntimeDir = paths.wineRuntimeDir,
                nativeLibraryDir = paths.nativeLibraryDir
            )
            assertTrue(layout.usedNativeLibraryCarrier)
            assertEquals(nativeWine.canonicalPath, layout.wineBinary.canonicalPath)
            assertEquals(nativeServer.canonicalPath, layout.wineserverBinary?.canonicalPath)
            assertEquals(wineLib.canonicalPath, layout.libDir?.canonicalPath)
            assertTrue(extractedWine.exists())

            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val builtEnv = FexWineEnvBuilder.build(
                wineLayout = layout,
                depsDir = paths.depsDir,
                depsFexDir = paths.depsFexDir,
                winePrefixDir = paths.winePrefixDir,
                gameRootDir = gameDir,
                baseEnv = emptyMap()
            )
            assertEquals(nativeWine.canonicalPath, builtEnv.env["WINELOADER"])
            assertEquals(nativeServer.canonicalPath, builtEnv.env["WINESERVER"])
            assertTrue(builtEnv.env["LD_LIBRARY_PATH"]!!.contains(wineLib.canonicalPath))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun wineBackendMapsEaccesError13ToFriendlyTermuxGuidanceMessage() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h1-eacces").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val paths = StoragePathProvider(filesDirProvider = { filesDir }, cacheDirProvider = { cacheDir })
            val wineBin = File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }
            assertTrue(wineBin.canExecute())
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            val backend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                processFactory = { _, _, _ ->
                    throw IOException("Cannot run program \"${wineBin.absolutePath}\": error=13, Permission denied")
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val res = backend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(res.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, res.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", res.message)

            // Verify ViewModel propagates exact message to runtime UI state & Snackbar
            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                gameRuntimeBackendOverride = backend
            )
            vm.launchGame(gameDirOverride = gameDir, executableOverride = stubExe)
            assertEquals(GameLaunchPhase.FAILED, vm.uiState.value.gameRuntime.phase)
            assertEquals(
                "当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行",
                vm.uiState.value.gameRuntime.snackbarMessage
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun modRegistrySyncsCloudDownloadsManifestAndFallsBackToLocalManifestScan() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h1-mods").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val externalDir = File(root, "external_files").apply { mkdirs() }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                externalFilesDirProvider = { externalDir }
            )

            val manifestPayload = """{"schemaVersion":2,"id":"unmosaic-core","name":"去马赛克核心补丁","version":"1.2.0","category":"AICP","actions":[]}"""
            val manifestSha = RuntimeProvisioningTest.sha256Hex(manifestPayload.toByteArray(StandardCharsets.UTF_8))
            val registryJson = """
                {
                  "schemaVersion": 1,
                  "patches": [
                    {
                      "id": "unmosaic-core",
                      "name": "去马赛克核心补丁",
                      "version": "1.2.0",
                      "manifestUrl": "https://mock.test/manifests/unmosaic.json",
                      "packageUrl": "",
                      "sha256": "$manifestSha",
                      "compatibleGameVersions": ["0.26"]
                    }
                  ]
                }
            """.trimIndent()

            // 1. Cloud sync succeeds & downloads manifest.json on demand
            val cloudRepo = ModPatchRepository(
                pathProvider = paths,
                downloader = RuntimeAssetDownloader(
                    transport = object : AssetHttpTransport {
                        override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
                            val text = when (url) {
                                "https://mock.test/registry.json" -> registryJson
                                "https://mock.test/manifests/unmosaic.json" -> manifestPayload
                                else -> return HttpStreamResponse(404, 0L)
                            }
                            val bytes = text.toByteArray(StandardCharsets.UTF_8)
                            return HttpStreamResponse(200, bytes.size.toLong(), bodyStream = ByteArrayInputStream(bytes))
                        }
                    },
                    ioDispatcher = Dispatchers.Unconfined
                ),
                configProvider = { ModRegistryConfig("https://mock.test/registry.json", emptyList()) },
                ioDispatcher = Dispatchers.Unconfined
            )

            val synced = cloudRepo.syncMods()
            assertFalse(synced.fallbackUsed)
            assertEquals(PatchEntrySource.CLOUD_REGISTRY, synced.source)
            assertEquals(1, synced.entries.size)
            assertEquals("unmosaic-core", synced.entries[0].id)

            // Wire into MainViewModel -> syncCloudMods -> applyPatchEntry passes downloaded --manifest path to AICPClient
            val capturedCmds = mutableListOf<List<String>>()
            val fakeAicpBin = File(root, "libaicp.so").apply {
                writeText("bin")
                setExecutable(true, false)
            }
            val aicpClient = AICPClient(
                binaryResolver = { AicpBinaryResolution(fakeAicpBin, AicpBinarySource.NATIVE_LIB, "ok") },
                processFactory = { cmd, _ ->
                    capturedCmds += cmd
                    StubProc(
                        stdout = """{"schemaVersion":2,"command":"apply","success":true,"data":{"ok":true,"patchId":"unmosaic-core","patchVersion":"1.2.0","gameDir":"/g","dryRun":false,"changedCount":2,"durationMs":20},"timestamp":"2026-12-01T00:00:00Z"}""",
                        stderr = "[PROGRESS] 100% (done)\n",
                        exitCode = 0
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val vm = MainViewModel(
                ioDispatcher = Dispatchers.Unconfined,
                autoFetchCatalog = false,
                aicpClientOverride = aicpClient,
                modPatchRepositoryOverride = cloudRepo
            )
            // Before sync (empty local manifests): must show friendly empty state, NOT dead error!
            vm.applyAicpPatch(gameDir = gameDir.absolutePath)
            assertEquals(AicpPatchPhase.IDLE, vm.uiState.value.aicpPatch.phase)
            assertEquals("暂无可用补丁，请同步或手动导入", vm.uiState.value.modRegistry.statusMessage)
            assertEquals("暂无可用补丁，请同步或手动导入", vm.uiState.value.aicpPatch.snackbarMessage)

            // Now sync cloud mods and apply the selected mod
            vm.syncCloudMods()
            assertEquals(1, vm.uiState.value.modRegistry.patches.size)
            val entry = vm.uiState.value.modRegistry.patches.first()
            vm.applyPatchEntry(entry = entry, gameDir = gameDir.absolutePath)
            assertEquals(AicpPatchPhase.SUCCESS, vm.uiState.value.aicpPatch.phase)
            val manifestArgIdx = capturedCmds.single().indexOf("--manifest")
            assertTrue("Expected --manifest flag in AICP CLI args", manifestArgIdx >= 0)
            val passedManifestFile = File(capturedCmds.single()[manifestArgIdx + 1])
            assertTrue("Downloaded manifest file must exist on disk", passedManifestFile.isFile)

            // 2. Cloud failure falls back automatically to local external/internal aicp/manifests/*.json
            val externalManifests = File(externalDir, "aicp/manifests").apply { mkdirs() }
            File(externalManifests, "local_custom.json").writeText(
                """{"id":"local-mod","name":"手动导入本地补丁","version":"0.9.1","sha256":"abc123"}"""
            )
            val offlineRepo = ModPatchRepository(
                pathProvider = paths,
                downloader = RuntimeAssetDownloader(
                    transport = object : AssetHttpTransport {
                        override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse =
                            HttpStreamResponse(503, 0L)
                    },
                    ioDispatcher = Dispatchers.Unconfined
                ),
                configProvider = { ModRegistryConfig("https://offline.invalid/registry.json", emptyList()) },
                ioDispatcher = Dispatchers.Unconfined
            )
            val fallbackRes = offlineRepo.syncMods()
            assertTrue(fallbackRes.fallbackUsed)
            assertEquals(PatchEntrySource.LOCAL_MANIFEST, fallbackRes.source)
            assertTrue(fallbackRes.entries.any { it.id == "local-mod" && it.name == "手动导入本地补丁" })
        } finally {
            root.deleteRecursively()
        }
    }

    private class StubProc(
        stdout: String,
        stderr: String,
        private val exitCode: Int
    ) : Process() {
        private val outStream = ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        private val errStream = ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = outStream
        override fun getErrorStream(): InputStream = errStream
        override fun waitFor(): Int = exitCode
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = exitCode
        override fun destroy() = Unit
    }
}
