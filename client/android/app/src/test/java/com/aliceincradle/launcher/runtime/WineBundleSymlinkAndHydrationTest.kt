package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ComponentLayerRole
import com.aliceincradle.launcher.capability.ComponentLayoutParser
import com.aliceincradle.launcher.capability.ComponentRoomManager
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream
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
class WineBundleSymlinkAndHydrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun tarHeader(
        name: String,
        size: Long,
        modeOctal: Int,
        typeFlag: Char,
        linkTarget: String = ""
    ): ByteArray {
        val header = ByteArray(512)
        fun writeAscii(offset: Int, maxLen: Int, value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            val len = minOf(bytes.size, maxLen)
            System.arraycopy(bytes, 0, header, offset, len)
        }
        writeAscii(0, 100, name)
        writeAscii(100, 8, "%07o\u0000".format(modeOctal))
        writeAscii(108, 8, "0000000\u0000")
        writeAscii(116, 8, "0000000\u0000")
        writeAscii(124, 12, "%011o\u0000".format(size))
        writeAscii(136, 12, "00000000000\u0000")
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = typeFlag.code.toByte()
        if (linkTarget.isNotEmpty()) {
            writeAscii(157, 100, linkTarget)
        }
        writeAscii(257, 6, "ustar\u0000")
        writeAscii(263, 2, "00")
        var checksum = 0
        for (b in header) checksum += (b.toInt() and 0xFF)
        writeAscii(148, 8, "%06o\u0000 ".format(checksum))
        return header
    }

    private fun buildTarGz(dest: File, entries: List<TarSpec>) {
        val rawTar = ByteArrayOutputStream()
        for (e in entries) {
            val payload = e.content
            rawTar.write(tarHeader(e.path, payload.size.toLong(), e.mode, e.typeFlag, e.linkTarget))
            if (payload.isNotEmpty()) {
                rawTar.write(payload)
                val pad = (512 - (payload.size % 512)) % 512
                if (pad > 0) rawTar.write(ByteArray(pad))
            }
        }
        rawTar.write(ByteArray(1024))
        GZIPOutputStream(FileOutputStream(dest)).use { gz ->
            gz.write(rawTar.toByteArray())
        }
    }

    private data class TarSpec(
        val path: String,
        val typeFlag: Char,
        val mode: Int = 0b111_101_101, // 0755
        val content: ByteArray = ByteArray(0),
        val linkTarget: String = ""
    )

    private fun sampleLayoutJson(): String = """
        {
          "schemaVersion": 1,
          "componentId": "aicp",
          "componentRole": "non_visual_engine",
          "packageMode": "unified_bundle",
          "displayName": "AICP Box64 + Wine",
          "version": "v0.1.0i",
          "buildNumber": "18",
          "translator": "box64",
          "components": [
            {"id": "aicp", "displayName": "AICP 引擎", "version": "v0.1.0i", "role": "non_visual_engine"},
            {"id": "bionic_wine", "displayName": "Wine 运行时", "version": "the412-v19-proton-11.0-3", "role": "non_visual_runtime", "targetSubdir": "bionic_wine", "expectedOutputs": ["bin/wine", "bin/wineserver"]},
            {"id": "box64", "displayName": "Box64 转译器", "version": "hangover-11.16", "role": "non_visual_translator", "targetSubdir": "box64", "expectedOutputs": ["wowbox64.dll"]}
          ],
          "home": {
            "title": "Box64 + Wine 微 Windows 环境",
            "subtitle": "测试",
            "statusFields": [
              {"key": "bionic_wine", "label": "Wine 运行时", "value": "the412-v19-proton-11.0-3", "icon": "terminal"},
              {"key": "box64", "label": "Box64 转译器", "value": "hangover-11.16", "icon": "memory"}
            ],
            "guidance": {"incompleteTitle": "未就绪", "incompleteMessage": "请前往下载页", "actionId": "navigate_download", "icon": "download"},
            "actions": [{"id": "launch_game", "icon": "play_arrow", "contentDescription": "启动游戏", "visibleWhen": "idle", "primary": true}]
          },
          "settings": {"groups": []}
        }
    """.trimIndent()

    @Test
    fun tarGzWithSymlinkBinWineRestoresExecutableAndHydratesInternalDeps() {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val extDir = tempFolder.newFolder("ext")
        val nativeDir = tempFolder.newFolder("native")
        File(nativeDir, "libaicr.so").apply {
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }
        val paths = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir },
            nativeLibraryDirProvider = { nativeDir }
        )

        val tarGz = tempFolder.newFile("aicp-bundle-v0.1.0i-arm64.tar.gz")
        buildTarGz(
            tarGz,
            listOf(
                // Symlink appears BEFORE its target file (same order as proton-11.0-3-arm64ec.wcp)
                TarSpec(path = "./bin/wine", typeFlag = '2', linkTarget = "../lib/wine/aarch64-unix/wine"),
                // Malicious escaping symlink must be blocked
                TarSpec(path = "./bin/evil_escape", typeFlag = '2', linkTarget = "../../../../etc/passwd"),
                TarSpec(path = "./bin/wineserver", typeFlag = '0', content = "#!/bin/sh\necho srv\n".toByteArray()),
                TarSpec(path = "./lib/wine/aarch64-unix/wine", typeFlag = '0', content = "#!/bin/sh\necho wine\n".toByteArray()),
                TarSpec(path = "./BUILD_METADATA.json", typeFlag = '0', mode = 0b110_100_100, content = "{}".toByteArray())
            )
        )

        val item = DownloadCatalogItem(
            id = "aicp",
            title = "AICP 兼容运行时组件包",
            tags = listOf("AICP", "v0.1.0i"),
            sizeLabel = "1 KB",
            status = DownloadContentStatus.DOWNLOADED,
            version = "v0.1.0i",
            categoryEnum = CatalogCategory.AICP,
            sha256 = PostInstallVerifier.computeSha256Hex(tarGz),
            componentRole = ComponentLayerRole.NON_VISUAL_ENGINE.wireKey,
            providesLayoutGeneration = true
        )

        // Verify staging directory is located inside internal files/deps (NOT externalFilesDir/Mods)
        val plan = CatalogInstallRouter.resolvePlan(item, paths, tarGz)
        assertTrue(
            "AICP staging must stay inside internal depsDir",
            plan.stagingDir.canonicalPath.startsWith(paths.depsDir.canonicalPath + File.separator)
        )

        CatalogInstallRouter.installItemPayload(
            item = item,
            payloadFile = tarGz,
            storageProvider = paths,
            engineLayoutGenerator = { Result.success(sampleLayoutJson()) }
        )

        val binWine = File(paths.bionicWineDir, "bin/wine")
        val binServer = File(paths.bionicWineDir, "bin/wineserver")
        val unixWine = File(paths.bionicWineDir, "lib/wine/aarch64-unix/wine")
        val escaped = File(paths.bionicWineDir, "bin/evil_escape")

        assertTrue("bin/wine must exist after hydration", binWine.isFile)
        assertTrue("bin/wine must be executable", binWine.canExecute())
        assertTrue("bin/wineserver must exist and be executable", binServer.isFile && binServer.canExecute())
        assertTrue("lib/wine/aarch64-unix/wine must exist and be executable", unixWine.isFile && unixWine.canExecute())
        assertFalse("Escaping symlink must never be created", escaped.exists() || RuntimeFilePermissions.isSymlink(escaped))

        // Box64WineRuntimeBackend must immediately detect the hydrated Wine runtime
        val backend = Box64WineRuntimeBackend(paths)
        assertTrue("Box64WineRuntimeBackend must be available", backend.isAvailable())

        // Disk readiness map must report bionic_wine=true and box64=false (not yet on disk)
        val layout = ComponentLayoutParser.parse(sampleLayoutJson()).getOrThrow()
        val readiness = ComponentRoomManager(paths).evaluateComponentDiskReadiness(layout)
        assertEquals(true, readiness["aicp"])
        assertEquals(true, readiness["bionic_wine"])
        assertEquals(false, readiness["box64"])
    }

    @Test
    fun legacyModsAicpInstallWithoutBinWineAutoMigratesAndRepairsOnProbe() {
        val filesDir = tempFolder.newFolder("mig_files")
        val cacheDir = tempFolder.newFolder("mig_cache")
        val extDir = tempFolder.newFolder("mig_ext")
        val nativeDir = tempFolder.newFolder("mig_native")
        File(nativeDir, "libaicr.so").apply {
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }
        val paths = StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir },
            nativeLibraryDirProvider = { nativeDir }
        )

        // Simulate prior broken installation in external Mods/aicp/aicp/ lacking bin/wine symlink
        val legacyRoot = File(paths.modsDir, "aicp/aicp").apply { mkdirs() }
        File(legacyRoot, "layout.json").writeText(sampleLayoutJson())
        File(legacyRoot, "bin").mkdirs()
        File(legacyRoot, "bin/wineserver").writeText("#!/bin/sh\n")
        File(legacyRoot, "lib/wine/aarch64-unix").mkdirs()
        File(legacyRoot, "lib/wine/aarch64-unix/wine").writeText("#!/bin/sh\n")
        assertFalse(File(paths.bionicWineDir, "bin/wine").isFile)

        // Probing Box64WineRuntimeBackend must auto-migrate into files/deps/bionic_wine and synthesize bin/wine
        val backend = Box64WineRuntimeBackend(paths)
        assertTrue("Backend should auto-migrate legacy Wine install and become available", backend.isAvailable())

        val repairedWine = File(paths.bionicWineDir, "bin/wine")
        val repairedServer = File(paths.bionicWineDir, "bin/wineserver")
        assertTrue(repairedWine.isFile && repairedWine.canExecute())
        assertTrue(repairedServer.isFile && repairedServer.canExecute())
        // Room metadata files must NOT be copied into deps/bionic_wine
        assertFalse(File(paths.bionicWineDir, "layout.json").exists())
    }
}
