package com.aliceincradle.launcher.capability

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.data.AiclSettingsManager
import com.aliceincradle.launcher.data.AiclThemeMode
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import java.io.File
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
        val missingOutcome = roomMgr.provisionFromDirectory("comp_x", "无布局组件", noLayoutSrc)
        assertTrue(missingOutcome is RoomLoadOutcome.RejectedMissingLayout)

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
}
