package com.aliceincradle.launcher.capability

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.data.AiclSettingsManager
import com.aliceincradle.launcher.data.AiclThemeMode
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogHttpClient
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.CatalogInstallRouter
import com.aliceincradle.launcher.runtime.PostInstallVerifier
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.ui.MainViewModel
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(AndroidJUnit4::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [34])
class ComponentRoomAndLayoutTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun validLayoutJson(
        version: String = "v0.1.0g",
        box64Hash: String = "a".repeat(64)
    ): String = """
        {
          "schemaVersion": 1,
          "componentId": "aicp",
          "displayName": "AICP Box64 + Wine",
          "version": "$version",
          "buildNumber": "16",
          "translator": "box64",
          "hashPolicy": {
            "verifyOnLaunch": true,
            "requireLayoutFile": true,
            "onMismatch": "block_and_prompt_reinstall"
          },
          "components": [
            {
              "id": "box64",
              "displayName": "Box64",
              "version": "hangover-11.16",
              "targetSubdir": "box64",
              "expectedFileHashes": {
                "wowbox64.dll": "$box64Hash"
              }
            }
          ],
          "home": {
            "title": "Box64 + Wine 环境",
            "subtitle": "房间沙盒隔离",
            "statusFields": [
              {"key": "box64", "label": "Box64", "value": "hangover-11.16", "icon": "memory"}
            ],
            "guidance": {
              "incompleteTitle": "未就绪",
              "incompleteMessage": "请前往下载页安装",
              "actionId": "navigate_download",
              "icon": "download"
            },
            "actions": [
              {"id": "launch_game", "icon": "play_arrow", "contentDescription": "启动游戏", "visibleWhen": "idle", "primary": true},
              {"id": "navigate_download", "icon": "download", "contentDescription": "前往下载页", "visibleWhen": "always"}
            ]
          },
          "settings": {
            "groups": [
              {
                "id": "box64_runtime",
                "title": "Box64 设置",
                "icon": "memory",
                "items": [
                  {
                    "key": "box64_dynarec",
                    "type": "toggle",
                    "title": "Box64 Dynarec",
                    "description": "动态重编译",
                    "icon": "speed",
                    "envKey": "BOX64_DYNAREC",
                    "defaultValue": "1"
                  },
                  {
                    "key": "box64_strongmem",
                    "type": "choice",
                    "title": "内存模型",
                    "description": "多线程严格度",
                    "icon": "memory",
                    "envKey": "BOX64_STRONGMEM",
                    "defaultValue": "1",
                    "options": ["0", "1", "2"]
                  }
                ]
              }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun roomAllocationBlocksPathTraversalAndEnforcesConcreteLayoutFile() {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val paths = StoragePathProvider({ filesDir }, { cacheDir })
        val roomMgr = ComponentRoomManager(paths)

        var threw = false
        try {
            roomMgr.allocateRoom("../escape")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Path traversal must be rejected", threw)

        val noLayoutSrc = tempFolder.newFolder("comp_no_layout").apply {
            File(this, "payload.bin").writeText("abc")
        }
        val withoutLayoutOutcome = roomMgr.provisionFromDirectory("comp_x", "无布局组件", noLayoutSrc)
        assertTrue(
            "Component with payload files but without layout.json must load via fallback",
            withoutLayoutOutcome is RoomLoadOutcome.LoadedWithoutLayout
        )

        val emptyDirSrc = tempFolder.newFolder("comp_empty")
        val emptyOutcome = roomMgr.provisionFromDirectory("comp_empty", "空目录组件", emptyDirSrc)
        assertTrue(emptyOutcome is RoomLoadOutcome.RejectedMissingLayout)

        val latestSrc = tempFolder.newFolder("comp_latest").apply {
            File(this, "layout.json").writeText(validLayoutJson(version = "latest"))
        }
        val invalidOutcome = roomMgr.provisionFromDirectory("comp_latest", "Latest组件", latestSrc)
        assertTrue(invalidOutcome is RoomLoadOutcome.RejectedInvalidLayout)
        assertFalse(roomMgr.scanAllRooms().isAicpLoaded)
    }

    @Test
    fun validRoomLoadsAndBlocksLaunchWhenComponentHashMismatches() = runBlocking {
        val filesDir = tempFolder.newFolder("files2")
        val cacheDir = tempFolder.newFolder("cache2")
        val nativeDir = tempFolder.newFolder("native2")
        val gameDir = tempFolder.newFolder("game2")
        val exeFile = File(gameDir, "stub.exe").apply { writeText("MZ") }
        File(nativeDir, "libaicr.so").apply {
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }

        val paths = StoragePathProvider({ filesDir }, { cacheDir }, nativeLibraryDirProvider = { nativeDir })
        File(paths.bionicWineDir, "bin").mkdirs()
        File(paths.bionicWineDir, "bin/wine").writeText("#!/bin/sh\n")
        paths.box64Dir.mkdirs()
        val dll = File(paths.box64Dir, "wowbox64.dll").apply { writeText("valid-wowbox64") }
        val expectedHash = CoreComponentManager.sha256Hex(dll)

        val roomMgr = ComponentRoomManager(paths)
        val loaded = roomMgr.materializeIntoRoom(
            componentId = "aicp",
            displayName = "AICP",
            generator = { _ -> Result.success(validLayoutJson(version = "v0.1.0g", box64Hash = expectedHash)) },
            verifyHashes = true
        )
        assertTrue("Expected Loaded outcome, got $loaded", loaded is RoomLoadOutcome.Loaded)
        val scan = roomMgr.scanAllRooms(verifyHashes = true)
        assertTrue(scan.isAicpLoaded)

        // Settings env resolution maps declared keys cleanly
        val settingsMgr = AiclSettingsManager()
        settingsMgr.setThemeMode(AiclThemeMode.DARK)
        settingsMgr.setSmoothAnimationsEnabled(false)
        settingsMgr.setPredictiveBackEnabled(true)
        settingsMgr.setDeclaredValue("box64_strongmem", "2")
        val resolvedEnv = settingsMgr.current.resolveEnvOverrides(scan.loadedLayouts)
        assertEquals("1", resolvedEnv["BOX64_DYNAREC"])
        assertEquals("2", resolvedEnv["BOX64_STRONGMEM"])

        // Corrupt wowbox64.dll and verify Box64WineRuntimeBackend blocks launch & prompts reinstall
        dll.writeText("tampered-wowbox64")
        val backend = Box64WineRuntimeBackend(paths, roomManager = roomMgr, settingsProvider = { settingsMgr.current })
        val launchRes = backend.launch(RuntimeLaunchRequest(gameDir, exeFile))
        assertFalse(launchRes.success)
        assertEquals("COMPONENT_HASH_MISMATCH", launchRes.errorCode)
        assertTrue(launchRes.message.contains("卸载") && launchRes.message.contains("重新安装"))
    }

    @Test
    fun aicpCatalogInstallationEnforcesLayoutAndReconcilesDiskState() = runBlocking {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val filesDir = tempFolder.newFolder("vm_files")
        val cacheDir = tempFolder.newFolder("vm_cache")
        val extDir = tempFolder.newFolder("vm_ext")
        val paths = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )

        val noLayoutZip = tempFolder.newFile("aicp_no_layout.zip")
        ZipOutputStream(FileOutputStream(noLayoutZip)).use { zos ->
            zos.putNextEntry(ZipEntry("bin/aicp_stub"))
            zos.write("elf".toByteArray())
            zos.closeEntry()
        }
        val vm = MainViewModel(
            ioDispatcher = Dispatchers.Unconfined,
            catalogFetcher = object : RemoteCatalogFetcher(CatalogHttpClient { "{}" }) {
                override fun fetchCatalog(downloadDir: File?) = Result.success(
                    listOf(
                        DownloadCatalogItem(
                            id = "aicp-custom",
                            title = "Custom AICP Package",
                            tags = listOf("AICP"),
                            sizeLabel = "1 KB",
                            status = DownloadContentStatus.DOWNLOADED,
                            version = "v0.1.0g",
                            categoryEnum = CatalogCategory.AICP,
                            localFilePath = noLayoutZip.absolutePath,
                            sha256 = PostInstallVerifier.computeSha256Hex(noLayoutZip)
                        )
                    )
                )
            },
            autoFetchCatalog = false
        )
        val noLayoutItem = DownloadCatalogItem(
            id = "aicp-custom",
            title = "Custom AICP Package",
            tags = listOf("AICP"),
            sizeLabel = "1 KB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "v0.1.0g",
            categoryEnum = CatalogCategory.AICP,
            localFilePath = noLayoutZip.absolutePath,
            sha256 = PostInstallVerifier.computeSha256Hex(noLayoutZip)
        )
        val fallbackRes = vm.installOrRouteItemWithStorage(noLayoutItem, paths, ctx)
        assertTrue(
            "AICP package without layout.json must be allowed via fallback existence check: ${fallbackRes.exceptionOrNull()?.message}",
            fallbackRes.isSuccess
        )
        assertEquals(MainViewModel.AcquisitionPhase.READY, vm.acquisitionState.value.phase)

        // Valid AICP package with valid layout.json installs cleanly
        val validZip = tempFolder.newFile("aicp_valid.zip")
        ZipOutputStream(FileOutputStream(validZip)).use { zos ->
            zos.putNextEntry(ZipEntry("layout.json"))
            zos.write(validLayoutJson(version = "v0.1.0g", box64Hash = "a".repeat(64)).toByteArray())
            zos.closeEntry()
        }
        val validItem = noLayoutItem.copy(
            id = "aicp",
            localFilePath = validZip.absolutePath,
            sha256 = PostInstallVerifier.computeSha256Hex(validZip)
        )
        val okRes = vm.installOrRouteItemWithStorage(validItem, paths, ctx)
        assertTrue("Expected AICP with valid layout.json to succeed: ${okRes.exceptionOrNull()?.message}", okRes.isSuccess)
        assertTrue(File(paths.roomsRoot, "aicp/layout.json").isFile)

        // Bare binary installs cleanly even without layout.json, and engine payload materializes optional layout.json when provided
        val soFile = tempFolder.newFile("libaicr.so").apply { writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46)) }
        val soSha = PostInstallVerifier.computeSha256Hex(soFile)
        val bareItem = DownloadCatalogItem(
            id = "aicp-bare",
            title = "Bare Binary",
            tags = emptyList(),
            sizeLabel = "4 B",
            status = DownloadContentStatus.DOWNLOADED,
            version = "v0.1.0h",
            categoryEnum = CatalogCategory.AICP,
            sha256 = soSha,
            componentRole = ""
        )
        val bareDir = CatalogInstallRouter.installItemPayload(bareItem, soFile, paths)
        assertTrue(File(bareDir, "libaicr.so").isFile)

        val engineItem = bareItem.copy(
            id = "aicp-engine-gen",
            title = "AICP Engine Package",
            componentRole = ComponentLayerRole.NON_VISUAL_ENGINE.wireKey,
            providesLayoutGeneration = true,
            requiredDependencies = listOf("aicp-bionic-wine@the412-v19-proton-11.0-3")
        )
        val materializedDir = CatalogInstallRouter.installItemPayload(
            item = engineItem,
            payloadFile = soFile,
            storageProvider = paths,
            engineLayoutGenerator = { _ -> Result.success(validLayoutJson(version = "v0.1.0h", box64Hash = "a".repeat(64))) }
        )
        assertTrue(File(materializedDir, "layout.json").isFile)
        assertTrue(File(paths.roomsRoot, "aicp-engine-gen/layout.json").isFile)

        // Reject @latest in requiredDependencies
        var latestDepRejected = false
        try {
            CatalogInstallRouter.installItemPayload(
                item = engineItem.copy(requiredDependencies = listOf("aicp-bionic-wine@latest")),
                payloadFile = soFile,
                storageProvider = paths,
                engineLayoutGenerator = { _ -> Result.success(validLayoutJson(version = "v0.1.0h")) }
            )
        } catch (e: Exception) {
            latestDepRejected = e.message?.contains("latest") == true
        }
        assertTrue("Dependency declaring @latest must be rejected", latestDepRejected)

        // Layer boundary & dependency parsing in ComponentLayoutParser
        val parsedWithLayers = ComponentLayoutParser.parse(
            """
            {
              "schemaVersion": 1,
              "componentId": "aicp",
              "componentRole": "non_visual_engine",
              "displayName": "AICP",
              "version": "v0.1.0h",
              "translator": "box64",
              "layerBoundary": {
                "visualHostRole": "visual_host_ui_and_display",
                "nonVisualCapabilities": ["box64_translation", "wine_runtime"]
              },
              "dependencies": [
                {"id": "bionic_wine", "displayName": "Wine", "version": "the412-v19-proton-11.0-3", "role": "non_visual_runtime", "required": true}
              ],
              "components": [],
              "home": {"title": "Box64+Wine", "subtitle": "", "statusFields": [], "actions": []},
              "settings": {"groups": []}
            }
            """.trimIndent()
        ).getOrThrow()
        assertEquals(ComponentLayerRole.NON_VISUAL_ENGINE.wireKey, parsedWithLayers.componentRole)
        assertEquals(ComponentLayerRole.VISUAL_HOST.wireKey, parsedWithLayers.layerBoundary?.visualHostRole)
        assertEquals("the412-v19-proton-11.0-3", parsedWithLayers.dependencies.single().version)
    }

    @Test
    fun failedMaterializationRollsBackEmptyRoomAndAicrClientCatchesProcessStartErrors() = runBlocking {
        val filesDir = tempFolder.newFolder("rb_files")
        val cacheDir = tempFolder.newFolder("rb_cache")
        val paths = StoragePathProvider({ filesDir }, { cacheDir })
        val roomMgr = ComponentRoomManager(paths)

        // 1) Generator failure rolls back newly allocated room directory cleanly
        val failGen = roomMgr.materializeIntoRoom(
            componentId = "aicp",
            displayName = "AICP",
            generator = { _ -> Result.failure(java.io.IOException("Permission denied")) }
        )
        assertTrue(failGen is RoomLoadOutcome.RejectedMissingLayout)
        assertFalse("Uncommitted empty room must be rolled back", File(paths.roomsRoot, "aicp").exists())
        assertTrue("Clean scan must have no phantom rejected notices", roomMgr.scanAllRooms().rejectedNotices.isEmpty())

        // 2) Invalid latest layout also rolls back uncommitted room directory
        val invalidGen = roomMgr.materializeIntoRoom(
            componentId = "aicp",
            displayName = "AICP",
            generator = { _ -> Result.success(validLayoutJson(version = "latest")) }
        )
        assertTrue(invalidGen is RoomLoadOutcome.RejectedInvalidLayout)
        assertFalse(File(paths.roomsRoot, "aicp").exists())

        // 3) pruneEmptySkeletonRooms cleans zero-file leftover room shells, but preserves rooms with real files
        roomMgr.allocateRoom("aicp") // empty skeleton (config/ + state/ only, zero files)
        val brokenRoom = roomMgr.allocateRoom("broken_comp")
        File(brokenRoom.stateDir, "marker.txt").writeText("non-empty-room-without-layout")

        val pruned = roomMgr.pruneEmptySkeletonRooms()
        assertEquals(listOf("aicp"), pruned)
        assertFalse(File(paths.roomsRoot, "aicp").exists())
        assertTrue(File(paths.roomsRoot, "broken_comp").isDirectory)
        val scan = roomMgr.scanAllRooms()
        assertTrue(
            "Room without layout.json must not emit blocking rejected notices",
            scan.rejectedNotices.isEmpty()
        )

        // 4) AicrClient gracefully catches IOException & SecurityException from process spawn
        val fakeBin = tempFolder.newFile("libaicr.so").apply { writeText("elf") }
        val ioClient = com.aliceincradle.launcher.runtime.AicrClient(
            binaryProvider = { fakeBin },
            ioDispatcher = Dispatchers.Unconfined,
            processFactory = { _, _ -> throw java.io.IOException("error=13, Permission denied") }
        )
        val ioRes = ioClient.emitLayout(outFile = File(cacheDir, "out_layout.json"))
        assertEquals(1, ioRes.exitCode)
        assertTrue(ioRes.stderrLines.any { it.contains("Permission denied") })

        val secClient = com.aliceincradle.launcher.runtime.AicrClient(
            binaryProvider = { fakeBin },
            ioDispatcher = Dispatchers.Unconfined,
            processFactory = { _, _ -> throw SecurityException("exec blocked") }
        )
        val secRes = secClient.emitLayout(outFile = File(cacheDir, "out_layout2.json"))
        assertEquals(1, secRes.exitCode)
        assertTrue(secRes.stderrLines.any { it.contains("exec blocked") })
    }

    @Test
    fun unifiedAicpBundleHydratesDepsValidatesHashesAndRollsBackOnTamper() {
        val filesDir = tempFolder.newFolder("uni_files")
        val cacheDir = tempFolder.newFolder("uni_cache")
        val extDir = tempFolder.newFolder("uni_ext")
        val paths = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir }
        )

        val goodDllBytes = "valid-unified-wowbox64".toByteArray()
        val tmpDll = tempFolder.newFile("good_wowbox64.dll").apply { writeBytes(goodDllBytes) }
        val goodDllSha = PostInstallVerifier.computeSha256Hex(tmpDll)

        // 1) Valid unified bundle containing layout.json + deps/bionic_wine + deps/box64
        val unifiedZip = tempFolder.newFile("aicp-bundle-v0.1.0i-arm64.zip")
        ZipOutputStream(FileOutputStream(unifiedZip)).use { zos ->
            zos.putNextEntry(ZipEntry("layout.json"))
            zos.write(validLayoutJson(version = "v0.1.0i", box64Hash = goodDllSha).toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("deps/bionic_wine/bin/wine"))
            zos.write("#!/bin/sh\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("deps/box64/wowbox64.dll"))
            zos.write(goodDllBytes)
            zos.closeEntry()
        }
        val unifiedItem = DownloadCatalogItem(
            id = "aicp",
            title = "AICP 兼容运行时组件包",
            tags = listOf("AICP", "v0.1.0i"),
            sizeLabel = "1 KB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "v0.1.0i",
            categoryEnum = CatalogCategory.AICP,
            sha256 = PostInstallVerifier.computeSha256Hex(unifiedZip),
            componentRole = ComponentLayerRole.NON_VISUAL_ENGINE.wireKey,
            providesLayoutGeneration = true
        )
        val installedDir = CatalogInstallRouter.installItemPayload(unifiedItem, unifiedZip, paths)
        assertTrue(File(installedDir, "layout.json").isFile)
        assertTrue(File(paths.roomsRoot, "aicp/layout.json").isFile)
        assertTrue(File(paths.bionicWineDir, "bin/wine").isFile)
        assertTrue(File(paths.box64Dir, "wowbox64.dll").isFile)
        val scan = ComponentRoomManager(paths).scanAllRooms(verifyHashes = true)
        assertTrue(scan.isAicpLoaded)
        assertTrue(scan.rejectedNotices.isEmpty())

        // 2) Tampered DLL inside unified bundle must reject AND rollback hydrated dep & room
        val filesDir2 = tempFolder.newFolder("uni_files2")
        val cacheDir2 = tempFolder.newFolder("uni_cache2")
        val extDir2 = tempFolder.newFolder("uni_ext2")
        val paths2 = StoragePathProvider(
            filesDirProvider = { filesDir2 },
            cacheDirProvider = { cacheDir2 },
            externalFilesDirProvider = { extDir2 }
        )
        val tamperedZip = tempFolder.newFile("aicp-bundle-tampered.zip")
        ZipOutputStream(FileOutputStream(tamperedZip)).use { zos ->
            zos.putNextEntry(ZipEntry("layout.json"))
            zos.write(validLayoutJson(version = "v0.1.0i", box64Hash = goodDllSha).toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("deps/box64/wowbox64.dll"))
            zos.write("corrupted-dll-bytes".toByteArray())
            zos.closeEntry()
        }
        var rejected = false
        try {
            CatalogInstallRouter.installItemPayload(
                unifiedItem.copy(sha256 = PostInstallVerifier.computeSha256Hex(tamperedZip)),
                tamperedZip,
                paths2
            )
        } catch (e: Exception) {
            rejected = e.message?.contains("哈希校验不匹配") == true
        }
        assertTrue("Tampered unified bundle must be rejected", rejected)
        assertFalse("Room must be rolled back on hash mismatch", File(paths2.roomsRoot, "aicp").exists())
        assertFalse("Hydrated box64 dep must be rolled back", paths2.box64Dir.exists())

        // 3) Bundled components_manifest.json & root catalog.json contain exactly 1 unified AICP entry (zero split entries, no latest)
        val manifestFile = listOf(
            File("src/debug/assets/components_manifest.json"),
            File("app/src/debug/assets/components_manifest.json")
        ).first { it.isFile }
        val bundledRaw = manifestFile.readText(Charsets.UTF_8)
        val bundledItems = RemoteCatalogFetcher().parseComponentsManifestAsCatalogItems(bundledRaw, null)
        assertEquals(listOf("aicp"), bundledItems.map { it.id })
        assertEquals(CatalogCategory.AICP, bundledItems.single().categoryEnum)
        assertFalse(bundledItems.single().version.equals("latest", ignoreCase = true))
        assertTrue(bundledItems.single().sha256?.length == 64)

        val rootCatalogFile = listOf(
            File("../../../catalog.json"),
            File("../../catalog.json")
        ).firstOrNull { it.isFile }
        if (rootCatalogFile != null) {
            val catalogItems = RemoteCatalogFetcher().parseCatalogJson(rootCatalogFile.readText(Charsets.UTF_8), null)
            val aicpCatalogItems = catalogItems.filter { it.categoryEnum == CatalogCategory.AICP }
            assertEquals(listOf("aicp"), aicpCatalogItems.map { it.id })
            assertFalse(aicpCatalogItems.single().version.equals("latest", ignoreCase = true))
            assertTrue(aicpCatalogItems.single().sha256?.length == 64)
        }
    }
}
