package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.AicpBuildMode
import com.aliceincradle.launcher.capability.RuntimeDepsManifest
import com.aliceincradle.launcher.capability.RuntimeDepsManifestRepository
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.RuntimeBackendPreference
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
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
class BionicRuntimeProvisioningAndBackendTest {

    @Test
    fun `default manifest pins explicit Pre-Release tag URLs and SHA-256 for bionicWine and dacLayer`() {
        val manifest = RuntimeDepsManifestRepository.defaultManifest()
        listOf(manifest.bionicWine, manifest.dacLayer).forEach { spec ->
            assertTrue("${spec.id} must use https://", spec.primaryUrl.startsWith("https://"))
            assertFalse(
                "${spec.id} must NOT rely on GitHub /releases/latest (ignores Pre-Release)",
                spec.primaryUrl.contains("/releases/latest")
            )
            assertTrue(
                "${spec.id} should pin explicit release tag",
                spec.primaryUrl.contains("/releases/download/wine-bionic-arm64-the412-v19-r14/")
            )
            assertTrue("${spec.id} must provide mirrors", spec.mirrorUrls.isNotEmpty())
            assertEquals("${spec.id} SHA-256 must be 64 hex chars", 64, spec.expectedSha256.length)
            assertTrue("${spec.id} sizeBytes must be positive", spec.sizeBytes > 0L)
        }
        assertEquals("r14-b5-wayland-ndk-r27c-api28", manifest.dacLayer.version)
        assertEquals("3fc5f15fd7879cbf5bdbe07d219d91cccc89b1d1b929bb6dcdbb0285a313e8e0", manifest.dacLayer.expectedSha256)
        assertEquals(11296L, manifest.dacLayer.sizeBytes)
        val fex = manifest.fexDlls
        assertTrue(fex.primaryUrl.startsWith("https://"))
        assertTrue(fex.primaryUrl.contains("/releases/download/wine-bionic-arm64-the412-v19-r14/fexcore-bionic-arm64.tar.gz"))
        assertEquals("FEXCore-2611.1-PPA", fex.version)
        assertEquals(64, fex.expectedSha256.length)
        assertTrue(fex.extractAllowList.containsAll(listOf("libarm64ecfex.dll", "libwow64fex.dll")))
    }

    @Test
    fun `bionic backend provisioning downloads bionic_wine and dac_layer without downloading PRoot wine`() = runBlocking {
        val root = Files.createTempDirectory("aicl_bionic_prov_test_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeLibDir = File(root, "nativeLibs").apply { mkdirs() }
            File(nativeLibDir, StoragePathProvider.AICP_NATIVE_LIB_NAME).apply {
                writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeLibDir }
            )

            // Pre-populate DXVK so only bionic_wine + dac_layer are missing
            paths.depsDxvkDir.mkdirs()
            File(paths.depsDxvkDir, "d3d11.dll").writeBytes(byteArrayOf('M'.code.toByte(), 'Z'.code.toByte()))
            File(paths.depsDxvkDir, "dxgi.dll").writeBytes(byteArrayOf('M'.code.toByte(), 'Z'.code.toByte()))

            val bionicTarGz = buildTarGz(
                linkedMapOf(
                    "bin/wine" to "#!/system/bin/sh\necho wine\n".toByteArray(),
                    "bin/wineserver" to "#!/system/bin/sh\necho ws\n".toByteArray(),
                    "BUILD_METADATA.json" to """{"status":"verified_bionic_prebuilt"}""".toByteArray()
                )
            )
            val dacTarGz = buildTarGz(
                linkedMapOf(
                    "libaicl_dac.so" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()),
                    "libVkLayer_aicl_dac.so" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()),
                    "VkLayer_aicl_dac.json" to """{"file_format_version":"1.0.0"}""".toByteArray()
                )
            )
            val fexDllsTarGz = buildTarGz(
                linkedMapOf(
                    "libarm64ecfex.dll" to "MZ-FEXCORE-2611.1-ARM64EC".toByteArray(),
                    "libwow64fex.dll" to "MZ-FEXCORE-2611.1-WOW64".toByteArray()
                )
            )
            // Seed stale hangover-11.16 deps/fex to prove version bump invalidates .ready and forces overwrite
            paths.depsFexDir.mkdirs()
            File(paths.depsFexDir, "libarm64ecfex.dll").writeBytes("MZ-OLD-HANGOVER".toByteArray())
            File(paths.depsFexDir, "libwow64fex.dll").writeBytes("MZ-OLD-HANGOVER".toByteArray())
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.depsFexDir, "hangover-11.16", "wine-fex-dlls")

            val defaultManifest = RuntimeDepsManifestRepository.defaultManifest()
            val testManifest = RuntimeDepsManifest(
                schemaVersion = defaultManifest.schemaVersion,
                aicp = defaultManifest.aicp,
                wine = defaultManifest.wine,
                dxvk = defaultManifest.dxvk,
                miniLibs = defaultManifest.miniLibs,
                bionicWine = defaultManifest.bionicWine.copy(
                    expectedSha256 = sha256Hex(bionicTarGz),
                    sizeBytes = bionicTarGz.size.toLong()
                ),
                dacLayer = defaultManifest.dacLayer.copy(
                    expectedSha256 = sha256Hex(dacTarGz),
                    sizeBytes = dacTarGz.size.toLong()
                ),
                fexDlls = defaultManifest.fexDlls.copy(
                    expectedSha256 = sha256Hex(fexDllsTarGz),
                    sizeBytes = fexDllsTarGz.size.toLong()
                )
            )

            val requestedUrls = mutableListOf<String>()
            val transport = object : AssetHttpTransport {
                override fun open(
                    url: String,
                    connectTimeoutMs: Int,
                    readTimeoutMs: Int
                ): HttpStreamResponse {
                    requestedUrls += url
                    val payload = when {
                        url.endsWith("wine-bionic-arm64.tar.gz") -> bionicTarGz
                        url.endsWith("aicl-dac-arm64.tar.gz") -> dacTarGz
                        url.endsWith("fexcore-bionic-arm64.tar.gz") -> fexDllsTarGz
                        else -> error("Unexpected download URL in Bionic mode: $url")
                    }
                    return HttpStreamResponse(
                        statusCode = 200,
                        contentLength = payload.size.toLong(),
                        bodyStream = ByteArrayInputStream(payload)
                    )
                }
            }

            val provisioner = RuntimeAutoProvisioner(
                pathProvider = paths,
                buildMode = AicpBuildMode.DEBUG_BUNDLED,
                manifestProvider = { testManifest },
                downloader = RuntimeAssetDownloader(transport = transport, ioDispatcher = Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined,
                backendPreferenceProvider = { RuntimeBackendPreference.BIONIC_AICR }
            )

            val before = provisioner.checkReadiness()
            assertEquals(
                listOf(RuntimeComponentId.BIONIC_WINE, RuntimeComponentId.FEX_DLLS, RuntimeComponentId.DAC_LAYER),
                before.missingComponents
            )
            assertFalse(RuntimeComponentId.WINE in before.missingComponents)

            val after = provisioner.provisionMissing()
            assertTrue("Bionic environment should be ready after provisioning", after.isReady)
            assertTrue(File(paths.bionicWineDir, "bin/wine").canExecute())
            assertTrue(File(paths.bionicWineDir, "bin/wineserver").canExecute())
            assertTrue(RuntimeAutoProvisioner.isReadyMarkerValid(paths.bionicWineDir, testManifest.bionicWine.version))
            assertTrue(File(paths.depsFexDir, "libarm64ecfex.dll").isFile)
            assertTrue(File(paths.depsFexDir, "libwow64fex.dll").isFile)
            assertTrue(RuntimeAutoProvisioner.isReadyMarkerValid(paths.depsFexDir, testManifest.fexDlls.version))
            assertTrue(paths.dacLayerLibraryFile.canExecute())
            assertTrue(paths.dacLayerManifestFile.isFile)
            assertTrue(RuntimeAutoProvisioner.isReadyMarkerValid(paths.dacLayerDir, testManifest.dacLayer.version))
            assertTrue(
                "Must never download 209MB PRoot hangover archive in Bionic mode",
                requestedUrls.none { it.contains("proot") }
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `switching runtime backend updates settings and home version overview wine label`() {
        val settingsManager = SettingsManager(prefs = null)
        val vm = MainViewModel(
            settingsManagerOverride = settingsManager,
            ioDispatcher = Dispatchers.Unconfined
        )

        // Default is BIONIC_AICR
        assertEquals(RuntimeBackendPreference.BIONIC_AICR, vm.settings.value.runtimeBackend)
        vm.refreshVersionOverview()
        assertEquals(
            "the412-v19-proton-11.0-3 (Bionic)",
            vm.uiState.value.versionOverview.wineVersion
        )

        // Switch to legacy PRoot FEX + Wine
        vm.setRuntimeBackend(RuntimeBackendPreference.PROOT_FEX)
        assertEquals(RuntimeBackendPreference.PROOT_FEX, vm.settings.value.runtimeBackend)
        assertEquals(
            "hangover-11.16 (PRoot)",
            vm.uiState.value.versionOverview.wineVersion
        )

        // Switch back to Bionic + AICR
        vm.setRuntimeBackend(RuntimeBackendPreference.BIONIC_AICR)
        assertEquals(
            "the412-v19-proton-11.0-3 (Bionic)",
            vm.uiState.value.versionOverview.wineVersion
        )
    }

    @Test
    fun `bionic backend uses isolated wineprefix_bionic separate from PRoot wineprefix`() = runBlocking {
        val root = Files.createTempDirectory("aicl_bionic_prefix_iso_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeLibDir = File(root, "nativeLibs").apply { mkdirs() }
            File(nativeLibDir, StoragePathProvider.AICR_NATIVE_LIB_NAME).apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeLibDir }
            )
            File(paths.bionicWineDir, "bin").mkdirs()
            File(paths.bionicWineDir, "bin/wine").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.bionicWineDir, "the412-v19-proton-11.0-3", "bionic_wine")
            paths.depsFexDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.depsFexDir, "FEXCore-2611.1-PPA", "wine-fex-dlls")
            paths.dacLayerDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.dacLayerDir, "r14-b5-wayland-ndk-r27c-api28", "dac_layer")
            paths.depsFexDir.mkdirs()
            File(paths.depsFexDir, "libarm64ecfex.dll").writeBytes(byteArrayOf(0x4D, 0x5A))

            assertEquals("wineprefix", paths.winePrefixDir.name)
            assertEquals("wineprefix_bionic", paths.bionicWinePrefixDir.name)
            assertFalse(
                "Bionic WINEPREFIX must be isolated from legacy PRoot WINEPREFIX",
                paths.bionicWinePrefixDir.canonicalPath == paths.winePrefixDir.canonicalPath
            )

            var capturedLaunchCmd: List<String>? = null
            var capturedConfigPrefix: String? = null
            var capturedConfigFexRootfs: String? = null
            val fakeClient = AicrClient(
                pathProvider = paths,
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _ ->
                    if (cmd.contains("launch")) {
                        capturedLaunchCmd = cmd
                        val cfgIdx = cmd.indexOf("--config")
                        if (cfgIdx >= 0 && cfgIdx + 1 < cmd.size) {
                            val cfgObj = org.json.JSONObject(File(cmd[cfgIdx + 1]).readText(StandardCharsets.UTF_8))
                            capturedConfigPrefix = cfgObj.optString("winePrefixDir", "")
                            capturedConfigFexRootfs = cfgObj.optString("fexRootfs", "")
                        }
                    }
                    ProcessBuilder("/system/bin/sh", "-c", "echo '{\"schemaVersion\":1,\"command\":\"launch\",\"event\":\"result\",\"success\":true}'").start()
                }
            )
            val backend = BionicAicrGameRuntimeBackend(
                pathProvider = paths,
                aicrClient = fakeClient,
                ioDispatcher = Dispatchers.Unconfined
            )
            val gameDir = File(root, "game").apply { mkdirs() }
            val exeFile = File(gameDir, "AliceInCradle.exe").apply { writeBytes(byteArrayOf(0x4D, 0x5A)) }
            backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exeFile
                )
            )
            assertTrue("launch command should pass --config", capturedLaunchCmd?.contains("--config") == true)
            assertEquals(paths.bionicWinePrefixDir.absolutePath, capturedConfigPrefix)
            assertEquals(paths.depsFexDir.absolutePath, capturedConfigFexRootfs)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `bionic backend forwards custom non-protected env vars including WINEDEBUG into config JSON and logs it`() = runBlocking {
        val root = Files.createTempDirectory("aicl_bionic_env_fwd_").toFile()
        val previousGlobalSettings = SettingsManager.globalInstance
        try {
            val settings = SettingsManager(prefs = null)
            settings.putEnvVar("WINEDEBUG", "+loaddll,+seh")
            settings.putEnvVar("HODLL", "libarm64ecfex.dll")
            settings.setShowDxvkHud(true)
            SettingsManager.globalInstance = settings

            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeLibDir = File(root, "nativeLibs").apply { mkdirs() }
            File(nativeLibDir, StoragePathProvider.AICR_NATIVE_LIB_NAME).apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeLibDir }
            )
            File(paths.bionicWineDir, "bin").mkdirs()
            File(paths.bionicWineDir, "bin/wine").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.bionicWineDir, "the412-v19-proton-11.0-3", "bionic_wine")
            paths.depsFexDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.depsFexDir, "FEXCore-2611.1-PPA", "wine-fex-dlls")
            paths.dacLayerDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.dacLayerDir, "r14-b5-wayland-ndk-r27c-api28", "dac_layer")

            var capturedExtraEnv: org.json.JSONObject? = null
            val fakeClient = AicrClient(
                pathProvider = paths,
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _ ->
                    if (cmd.contains("launch")) {
                        val cfgIdx = cmd.indexOf("--config")
                        if (cfgIdx >= 0 && cfgIdx + 1 < cmd.size) {
                            val cfgObj = org.json.JSONObject(File(cmd[cfgIdx + 1]).readText(StandardCharsets.UTF_8))
                            capturedExtraEnv = cfgObj.optJSONObject("extraEnv")
                        }
                    }
                    ProcessBuilder("/system/bin/sh", "-c", "echo '{\"schemaVersion\":1,\"command\":\"launch\",\"event\":\"result\",\"success\":true}'").start()
                }
            )
            val backend = BionicAicrGameRuntimeBackend(
                pathProvider = paths,
                aicrClient = fakeClient,
                ioDispatcher = Dispatchers.Unconfined
            )
            val gameDir = File(root, "game").apply { mkdirs() }
            val exeFile = File(gameDir, "AliceInCradle.exe").apply { writeBytes(byteArrayOf(0x4D, 0x5A)) }
            val logs = mutableListOf<String>()
            backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exeFile,
                    envOverrides = mapOf(
                        "LD_PRELOAD" to "/evil/protected.so",
                        "CUSTOM_FLAG" to "1"
                    ),
                    onLog = { logs += it }
                )
            )
            assertTrue("extraEnv must be written to --config JSON", capturedExtraEnv != null)
            assertEquals("+loaddll,+seh", capturedExtraEnv!!.optString("WINEDEBUG"))
            assertEquals("libarm64ecfex.dll", capturedExtraEnv!!.optString("HODLL"))
            assertEquals("1", capturedExtraEnv!!.optString("CUSTOM_FLAG"))
            assertTrue(capturedExtraEnv!!.optString("DXVK_HUD").isNotBlank())
            assertFalse("protected LD_PRELOAD must not be forwarded", capturedExtraEnv!!.has("LD_PRELOAD"))
            assertTrue(
                "Bionic launch logs must report effective WINEDEBUG",
                logs.any { it.contains("[BIONIC][ENV] WINEDEBUG=+loaddll,+seh") }
            )
            assertTrue(
                "Bionic launch logs must report [BIONIC][DEPS] ready marker versions",
                logs.any {
                    it.contains("[BIONIC][DEPS]") &&
                        it.contains("bionic_wine=the412-v19-proton-11.0-3") &&
                        it.contains("fex=FEXCore-2611.1-PPA") &&
                        it.contains("dac_layer=r14-b5-wayland-ndk-r27c-api28")
                }
            )
        } finally {
            SettingsManager.globalInstance = previousGlobalSettings
            root.deleteRecursively()
        }
    }

    @Test
    fun `bionic backend replaces executablePath and gameArgs when AICL_WINE_PROBE is cmd or winecfg`() = runBlocking {
        val root = Files.createTempDirectory("aicl_bionic_probe_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeLibDir = File(root, "nativeLibs").apply { mkdirs() }
            File(nativeLibDir, StoragePathProvider.AICR_NATIVE_LIB_NAME).apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeLibDir }
            )
            File(paths.bionicWineDir, "bin").mkdirs()
            File(paths.bionicWineDir, "bin/wine").apply {
                writeText("#!/bin/sh\n")
                setExecutable(true, false)
            }
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.bionicWineDir, "the412-v19-proton-11.0-3", "bionic_wine")
            paths.depsFexDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.depsFexDir, "FEXCore-2611.1-PPA", "wine-fex-dlls")
            paths.dacLayerDir.mkdirs()
            RuntimeAutoProvisioner.writeAtomicReadyMarker(paths.dacLayerDir, "r14-b5-wayland-ndk-r27c-api28", "dac_layer")

            var capturedCfg: org.json.JSONObject? = null
            val fakeClient = AicrClient(
                pathProvider = paths,
                ioDispatcher = Dispatchers.Unconfined,
                processFactory = { cmd, _ ->
                    if (cmd.contains("launch")) {
                        val cfgIdx = cmd.indexOf("--config")
                        if (cfgIdx >= 0 && cfgIdx + 1 < cmd.size) {
                            capturedCfg = org.json.JSONObject(File(cmd[cfgIdx + 1]).readText(StandardCharsets.UTF_8))
                        }
                    }
                    ProcessBuilder("/system/bin/sh", "-c", "echo '{\"schemaVersion\":1,\"command\":\"launch\",\"event\":\"result\",\"success\":true}'").start()
                }
            )
            val backend = BionicAicrGameRuntimeBackend(
                pathProvider = paths,
                aicrClient = fakeClient,
                ioDispatcher = Dispatchers.Unconfined
            )
            val gameDir = File(root, "game").apply { mkdirs() }
            val exeFile = File(gameDir, "AliceInCradle.exe").apply { writeBytes(byteArrayOf(0x4D, 0x5A)) }

            // 1. cmd probe
            val cmdLogs = mutableListOf<String>()
            backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exeFile,
                    envOverrides = mapOf(FexWineGameRuntimeBackend.ENV_WINE_PROBE to "cmd"),
                    onLog = { cmdLogs += it }
                )
            )
            assertEquals("cmd", capturedCfg?.optString("executablePath"))
            val cmdArgs = capturedCfg?.optJSONArray("gameArgs")
            assertEquals(2, cmdArgs?.length())
            assertEquals("/c", cmdArgs?.optString(0))
            assertEquals("echo AICL_WINE_CMD_PROBE_OK & ver", cmdArgs?.optString(1))
            assertTrue(cmdLogs.any { it.contains("[BIONIC][PROBE]") && it.contains("target=cmd") })

            // 2. winecfg probe
            val cfgLogs = mutableListOf<String>()
            backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = exeFile,
                    envOverrides = mapOf(FexWineGameRuntimeBackend.ENV_WINE_PROBE to "winecfg"),
                    onLog = { cfgLogs += it }
                )
            )
            assertEquals("winecfg", capturedCfg?.optString("executablePath"))
            assertFalse("winecfg should not emit gameArgs", capturedCfg?.has("gameArgs") == true)
            assertTrue(cfgLogs.any { it.contains("[BIONIC][PROBE]") && it.contains("target=winecfg") })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun buildTar(entries: Map<String, ByteArray>): ByteArray {
        val tarOut = ByteArrayOutputStream()
        for ((name, data) in entries) {
            val header = ByteArray(512)
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.size.coerceAtMost(100))
            writeOctal(header, 100, 8, 0b110100100L) // 0644
            writeOctal(header, 108, 8, 0L)
            writeOctal(header, 116, 8, 0L)
            writeOctal(header, 124, 12, data.size.toLong())
            writeOctal(header, 136, 12, 1700000000L)
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = '0'.code.toByte()
            "ustar".toByteArray(StandardCharsets.US_ASCII).copyInto(header, 257)
            header[263] = '0'.code.toByte()
            header[264] = '0'.code.toByte()
            var checksum = 0L
            for (b in header) checksum += (b.toInt() and 0xFF)
            writeOctal(header, 148, 8, checksum)
            tarOut.write(header)
            tarOut.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) tarOut.write(ByteArray(pad))
        }
        tarOut.write(ByteArray(1024))
        return tarOut.toByteArray()
    }

    private fun buildTarGz(entries: Map<String, ByteArray>): ByteArray {
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(buildTar(entries)) }
        return gzOut.toByteArray()
    }

    private fun writeOctal(buf: ByteArray, offset: Int, length: Int, value: Long) {
        val oct = java.lang.Long.toOctalString(value).padStart(length - 1, '0')
        val bytes = oct.toByteArray(StandardCharsets.US_ASCII)
        val copyLen = bytes.size.coerceAtMost(length - 1)
        System.arraycopy(bytes, bytes.size - copyLen, buf, offset, copyLen)
        buf[offset + length - 1] = 0
    }
}
