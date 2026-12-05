package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.ComponentLayerRole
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
class Arm64ecPreflightAndPrefixResetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newPaths(prefix: String): StoragePathProvider {
        val filesDir = tempFolder.newFolder("${prefix}_files")
        val cacheDir = tempFolder.newFolder("${prefix}_cache")
        val extDir = tempFolder.newFolder("${prefix}_ext")
        val nativeDir = tempFolder.newFolder("${prefix}_native")
        File(nativeDir, "libaicr.so").apply {
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }
        return StoragePathProvider(
            filesDirProvider = { filesDir },
            cacheDirProvider = { cacheDir },
            externalFilesDirProvider = { extDir },
            nativeLibraryDirProvider = { nativeDir }
        )
    }

    private fun writeSyntheticPe(file: File, machine: Int) {
        file.parentFile?.mkdirs()
        val buf = ByteArray(0x100)
        buf[0] = 'M'.code.toByte()
        buf[1] = 'Z'.code.toByte()
        buf[0x3C] = 0x80.toByte()
        buf[0x80] = 'P'.code.toByte()
        buf[0x81] = 'E'.code.toByte()
        buf[0x84] = (machine and 0xFF).toByte()
        buf[0x85] = ((machine ushr 8) and 0xFF).toByte()
        file.writeBytes(buf)
    }

    private fun tarHeader(name: String, size: Long, modeOctal: Int = 0b111_101_101): ByteArray {
        val header = ByteArray(512)
        fun writeAscii(offset: Int, maxLen: Int, value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            System.arraycopy(bytes, 0, header, offset, minOf(bytes.size, maxLen))
        }
        writeAscii(0, 100, name)
        writeAscii(100, 8, "%07o\u0000".format(modeOctal))
        writeAscii(108, 8, "0000000\u0000")
        writeAscii(116, 8, "0000000\u0000")
        writeAscii(124, 12, "%011o\u0000".format(size))
        writeAscii(136, 12, "00000000000\u0000")
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = '0'.code.toByte()
        writeAscii(257, 6, "ustar\u0000")
        writeAscii(263, 2, "00")
        var checksum = 0
        for (b in header) checksum += (b.toInt() and 0xFF)
        writeAscii(148, 8, "%06o\u0000 ".format(checksum))
        return header
    }

    private fun buildTarGz(dest: File, entries: List<Pair<String, ByteArray>>) {
        val rawTar = ByteArrayOutputStream()
        for ((path, payload) in entries) {
            rawTar.write(tarHeader(path, payload.size.toLong()))
            if (payload.isNotEmpty()) {
                rawTar.write(payload)
                val pad = (512 - (payload.size % 512)) % 512
                if (pad > 0) rawTar.write(ByteArray(pad))
            }
        }
        rawTar.write(ByteArray(1024))
        GZIPOutputStream(FileOutputStream(dest)).use { gz -> gz.write(rawTar.toByteArray()) }
    }

    @Test
    fun arm64ecRuntimeBlocksAmd64TargetWhenLibarm64ecfexMissing(): Unit = runBlocking {
        val paths = newPaths("arm64ec_missing")
        File(paths.bionicWineDir, "bin/wine").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }
        writeSyntheticPe(File(paths.bionicWineDir, "lib/wine/aarch64-windows/ntdll.dll"), 0xaa64)
        paths.box64Dir.mkdirs()
        File(paths.box64Dir, "wowbox64.dll").writeBytes("MZ-wowbox64".toByteArray())

        val gameDir = tempFolder.newFolder("game_arm64ec")
        val gameExe = File(gameDir, "AliceInCradle.exe")
        writeSyntheticPe(gameExe, 0x8664)

        var aicrInvoked = false
        val fakeClient = AicrClient(
            binaryProvider = { paths.resolveAicrBinary() },
            processFactory = { _, _ ->
                aicrInvoked = true
                throw AssertionError("libaicr.so must not be invoked when libarm64ecfex.dll is missing")
            }
        )
        val backend = Box64WineRuntimeBackend(paths, aicrClient = fakeClient)
        val res = backend.launch(
            RuntimeLaunchRequest(
                gameRootDir = gameDir,
                executableFile = gameExe
            )
        )

        assertFalse("Launch must be blocked when libarm64ecfex.dll is missing", res.success)
        assertEquals("ARM64EC_FEX_MISSING", res.errorCode)
        assertTrue(res.message.contains("libarm64ecfex.dll"))
        assertTrue(res.message.contains("c0000135"))
        assertFalse("libaicr.so must not have been started", aicrInvoked)

        // Placing libarm64ecfex.dll in deps/box64 satisfies preflight helper.
        File(paths.box64Dir, "libarm64ecfex.dll").writeBytes("MZ-libarm64ecfex".toByteArray())
        assertTrue(
            RuntimeFilePermissions.hasArm64ecFexModule(
                wineRoot = paths.bionicWineDir,
                box64Dir = paths.box64Dir,
                prefixDir = paths.bionicWinePrefixDir
            )
        )
    }

    @Test
    fun x86_64RuntimeRequiresNativeBox64BinaryInPreflightAndReadiness(): Unit = runBlocking {
        val paths = newPaths("x86_missing_box64")
        File(paths.bionicWineDir, "bin/wine").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true, false)
        }
        File(paths.bionicWineDir, "lib/wine/x86_64-unix/ntdll.so").apply {
            parentFile?.mkdirs()
            writeBytes("ELF-ntdll".toByteArray())
        }
        paths.box64Dir.mkdirs()
        // Legacy wowbox64.dll alone must NOT satisfy x86_64 Wine's native box64 binary requirement.
        File(paths.box64Dir, "wowbox64.dll").writeBytes("MZ-wowbox64".toByteArray())

        val roomMgr = ComponentRoomManager(paths)
        assertEquals(false, roomMgr.evaluateFallbackRuntimeReadiness()["box64"])

        val gameDir = tempFolder.newFolder("game_x86")
        val gameExe = File(gameDir, "AliceInCradle.exe")
        writeSyntheticPe(gameExe, 0x8664)

        val backend = Box64WineRuntimeBackend(paths)
        val res = backend.launch(
            RuntimeLaunchRequest(
                gameRootDir = gameDir,
                executableFile = gameExe
            )
        )
        assertFalse(res.success)
        assertEquals("BOX64_BINARY_MISSING", res.errorCode)

        // Adding native box64 binary restores fallback readiness.
        File(paths.box64Dir, "box64").apply {
            writeBytes("ELF-box64".toByteArray())
            setExecutable(true, false)
        }
        assertEquals(true, roomMgr.evaluateFallbackRuntimeReadiness()["box64"])
    }

    @Test
    fun hydratingX86_64BundleOverArm64ecAutomaticallyClearsStaleWinePrefix() {
        val paths = newPaths("arch_switch_reset")
        // Seed prior ARM64EC Wine runtime and an existing prefix containing stale system.reg.
        File(paths.bionicWineDir, "bin/wine").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\n")
        }
        writeSyntheticPe(File(paths.bionicWineDir, "lib/wine/aarch64-windows/ntdll.dll"), 0xaa64)
        val staleReg = File(paths.bionicWinePrefixDir, "system.reg").apply {
            parentFile?.mkdirs()
            writeText("WINE REGISTRY Version 2\n[Software\\\\Microsoft\\\\Wow64\\\\amd64]\n@=\"libarm64ecfex.dll\"\n")
        }
        assertTrue(staleReg.isFile)

        val tarGz = tempFolder.newFile("aicp-x86_64-bundle.tar.gz")
        buildTarGz(
            tarGz,
            listOf(
                "./deps/bionic_wine/bin/wine" to "#!/bin/sh\n".toByteArray(),
                "./deps/bionic_wine/bin/wineserver" to "#!/bin/sh\n".toByteArray(),
                "./deps/bionic_wine/lib/wine/x86_64-unix/ntdll.so" to "ELF-x86_64".toByteArray(),
                "./deps/box64/box64" to "ELF-box64".toByteArray()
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
            providesLayoutGeneration = false
        )

        CatalogInstallRouter.installItemPayload(
            item = item,
            payloadFile = tarGz,
            storageProvider = paths
        )

        assertEquals(WineRuntimeArch.X86_64, RuntimeFilePermissions.detectWineRuntimeArch(paths.bionicWineDir))
        assertFalse(
            "Stale ARM64EC wineprefix must be cleared when switching to x86_64 Wine",
            staleReg.exists()
        )
    }
}
