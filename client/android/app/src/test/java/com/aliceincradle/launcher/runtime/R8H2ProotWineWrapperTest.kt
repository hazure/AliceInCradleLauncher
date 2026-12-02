package com.aliceincradle.launcher.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aliceincradle.launcher.capability.StoragePathProvider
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
class R8H2ProotWineWrapperTest {

    @Test
    fun prootWrapperBuildsBindMountsGuestEnvAndPreservesUnicodePaths() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h2-proot").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            val libProot = File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME).apply {
                writeText("proot-elf")
                setExecutable(true, false)
            }
            val libLoader = File(nativeDir, StoragePathProvider.PROOT_LOADER_NATIVE_LIB_NAME).apply {
                writeText("loader-elf")
                setExecutable(true, false)
            }
            val libLoader32 = File(nativeDir, StoragePathProvider.PROOT_LOADER32_NATIVE_LIB_NAME).apply {
                writeText("loader32-elf")
                setExecutable(true, false)
            }

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            val wineBin = File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine-elf")
                setExecutable(true, false)
            }
            val wineserver = File(paths.wineRuntimeDir, "bin/wineserver").apply {
                writeText("wineserver-elf")
                setExecutable(true, false)
            }
            File(paths.wineRuntimeDir, "lib").mkdirs()

            val gameDir = File(root, "Games/0.26 中文 测试-AliceInCradle").apply { mkdirs() }
            val subDir = File(gameDir, "子目录 Game").apply { mkdirs() }
            val stubExe = File(subDir, "stub.exe").apply { writeText("MZ") }

            var capturedCmd: List<String> = emptyList()
            var capturedEnv: Map<String, String> = emptyMap()
            val logs = mutableListOf<String>()

            val backend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = {
                    mapOf(
                        "LANG" to "C.UTF-8",
                        "PATH" to "/system/bin:/vendor/bin",
                        "LD_PRELOAD" to "/stale/libnoexec_hack.so",
                        "LD_LIBRARY_PATH" to "/stale/host/lib",
                        "BOOTCLASSPATH" to "/apex/com.android.art/javalib/core-oj.jar",
                        "DEX2OATBOOTCLASSPATH" to "/apex/com.android.art/javalib/core-oj.jar",
                        "SYSTEMSERVERCLASSPATH" to "/system/framework/services.jar",
                        "STANDALONE_SYSTEMSERVER_JARS" to "/apex/com.android.os.statsd/javalib/service-statsd.jar",
                        "ANDROID_SOCKET_zygote" to "10"
                    )
                },
                manageForegroundWineserver = false,
                manageWinebootInit = false,
                processFactory = { cmd, _, env ->
                    if (!cmd.any { it.contains("wineserver -k") }) {
                        capturedCmd = cmd
                        capturedEnv = env
                    }
                    MockProotProcess(stdout = "wine started via proot\n", stderr = "", code = 0)
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val result = backend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = stubExe,
                    onLog = { logs += it }
                )
            )

            assertTrue(result.success)
            assertEquals(0, result.exitCode)
            assertFalse(result.isPlaceholder)

            // Verify proot CLI flags & bind mounts
            assertEquals(libProot.canonicalPath, capturedCmd.first())
            assertTrue(capturedCmd.contains("-0"))
            assertTrue(capturedCmd.contains("--link2symlink"))
            val rootIdx = capturedCmd.indexOf("-r")
            assertTrue(rootIdx >= 0 && capturedCmd[rootIdx + 1] == "/")
            assertTrue(capturedCmd.contains("${wineBin.canonicalPath}:/usr/bin/wine"))
            assertTrue(capturedCmd.contains("${wineserver.canonicalPath}:/wine/bin/wineserver"))
            assertTrue(capturedCmd.contains("${paths.wineRuntimeDir.canonicalPath}:/wine"))
            assertTrue(
                "Unified winePrefixDir must be bound directly to /root/.wine (R8H17)",
                capturedCmd.contains("${paths.winePrefixDir.canonicalPath}:/root/.wine")
            )
            assertTrue(capturedCmd.contains("${gameDir.canonicalPath}:/game"))
            assertTrue(capturedCmd.contains("${paths.x11TmpDir.canonicalPath}:/tmp"))
            assertTrue(capturedCmd.contains("${paths.shmDir.canonicalPath}:/dev/shm"))

            // Verify trailing /bin/sh -c inner LD_LIBRARY_PATH export + exec /usr/bin/wine "$@" -- <targetExe> (R8H12)
            assertFalse(capturedCmd.contains("--library-path"))
            assertEquals("/bin/sh", capturedCmd[capturedCmd.size - 5])
            assertEquals("-c", capturedCmd[capturedCmd.size - 4])
            assertEquals(
                "export LD_LIBRARY_PATH=/usr/lib:/usr/lib/mini-libs:/wine/lib; exec /usr/bin/wine \"\$@\"",
                capturedCmd[capturedCmd.size - 3]
            )
            assertEquals("--", capturedCmd[capturedCmd.size - 2])
            assertEquals("/game/子目录 Game/stub.exe", capturedCmd.last())
            val workDirIdx = capturedCmd.indexOf("-w")
            assertTrue(workDirIdx >= 0)
            assertEquals("Game proot -w must point to executable parent dir", "/game/子目录 Game", capturedCmd[workDirIdx + 1])

            // Verify proot guest-view environment variables (host LD_LIBRARY_PATH & LD_PRELOAD must be absent)
            assertEquals(paths.prootTmpDir.canonicalPath, capturedEnv["PROOT_TMP_DIR"])
            assertEquals(libLoader.canonicalPath, capturedEnv["PROOT_LOADER"])
            assertEquals(libLoader32.canonicalPath, capturedEnv["PROOT_LOADER_32"])
            assertEquals("/root/.wine", capturedEnv["WINEPREFIX"])
            assertEquals("/wine/bin/wine", capturedEnv["WINELOADER"])
            assertEquals("/wine/bin/wineserver", capturedEnv["WINESERVER"])
            assertEquals("/wine/lib/wine/aarch64-windows:/wine/lib/wine", capturedEnv["WINEDLLPATH"])
            assertEquals("/wine/share/wine", capturedEnv["WINEDATADIR"])
            assertEquals("/wine/lib/wine/aarch64-windows:/wine/lib/wine", capturedEnv["WINEDLLPATH"])
            assertEquals("/wine/share/wine", capturedEnv["WINEDATADIR"])
            assertFalse("Host LD_PRELOAD must be stripped to protect Bionic libproot.so", capturedEnv.containsKey("LD_PRELOAD"))
            assertFalse("Host LD_LIBRARY_PATH must be stripped to protect Bionic libproot.so", capturedEnv.containsKey("LD_LIBRARY_PATH"))
            assertFalse("BOOTCLASSPATH must be stripped for proot", capturedEnv.containsKey("BOOTCLASSPATH"))
            assertFalse("DEX2OATBOOTCLASSPATH must be stripped for proot", capturedEnv.containsKey("DEX2OATBOOTCLASSPATH"))
            assertFalse("SYSTEMSERVERCLASSPATH must be stripped for proot", capturedEnv.containsKey("SYSTEMSERVERCLASSPATH"))
            assertFalse("STANDALONE_SYSTEMSERVER_JARS must be stripped for proot", capturedEnv.containsKey("STANDALONE_SYSTEMSERVER_JARS"))
            assertFalse("ANDROID_SOCKET_* must be stripped for proot", capturedEnv.keys.any { it.startsWith("ANDROID_SOCKET_") })
            assertEquals("/wine/bin:/usr/bin:/bin", capturedEnv["PATH"])
            assertFalse("Guest PATH must exclude Android /system/bin", capturedEnv["PATH"]!!.contains("/system/bin"))
            assertEquals("1", capturedEnv["FEX_X87REDUCEDPRECISION"])
            assertEquals("d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d", capturedEnv["WINEDLLOVERRIDES"])
            assertFalse("FEX_ROOTFS must stay omitted when deps/fex is empty", capturedEnv.containsKey("FEX_ROOTFS"))
            assertTrue(logs.any { it.contains("[OUT] wine started via proot") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun r8h3MiniLibsAudioBindMountsAndDllOverridesAreInjected() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h3-minilibs").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME).apply {
                writeText("proot-elf")
                setExecutable(true, false)
            }
            File(nativeDir, StoragePathProvider.PROOT_LOADER_NATIVE_LIB_NAME).apply {
                writeText("loader-elf")
                setExecutable(true, false)
            }

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )

            File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine-elf")
                setExecutable(true, false)
            }
            File(paths.wineRuntimeDir, "lib").mkdirs()
            val wineShareDir = File(paths.wineRuntimeDir, "share/wine").apply { mkdirs() }
            File(wineShareDir, "nls/l_intl.nls").apply {
                parentFile?.mkdirs()
                writeText("nls-data")
            }

            // Populate extracted mini-libs with dynamic linker, glibc base libs, Xvfb, and Turnip ICD JSON
            val miniLibDir = File(paths.miniLibsDir, "lib").apply { mkdirs() }
            val ldLinux = File(miniLibDir, "ld-linux-aarch64.so.1").apply { writeText("elf-ld-linux") }
            val libC = File(miniLibDir, "libc.so.6").apply { writeText("elf-libc") }
            val libM = File(miniLibDir, "libm.so.6").apply { writeText("elf-libm") }
            File(miniLibDir, "libvulkan_freedreno.so").writeText("elf-turnip")
            File(miniLibDir, "libgnutls.so.30").writeText("elf-gnutls")
            File(miniLibDir, "libfontconfig.so.1").writeText("elf-fontconfig")
            val fontsConf = File(paths.miniLibsDir, "etc/fonts/fonts.conf").apply {
                parentFile?.mkdirs()
                writeText("<fontconfig/>")
            }
            val xvfbBin = File(paths.miniLibsDir, "bin/Xvfb").apply {
                parentFile?.mkdirs()
                writeText("elf-xvfb")
                setExecutable(true, false)
            }
            val xkbcompBin = File(paths.miniLibsDir, "bin/xkbcomp").apply {
                parentFile?.mkdirs()
                writeText("elf-xkbcomp")
                setExecutable(true, false)
            }
            val shBin = File(paths.miniLibsDir, "bin/sh").apply {
                parentFile?.mkdirs()
                writeText("elf-dash")
                setExecutable(true, false)
            }
            val x11ShareDir = File(paths.miniLibsDir, "share/X11").apply { mkdirs() }
            File(x11ShareDir, "xkb/rules/evdev").apply {
                parentFile?.mkdirs()
                writeText("xkb-rules")
            }
            val icdJson = File(paths.miniLibsDir, "share/vulkan/icd.d/freedreno_icd.aarch64.json").apply {
                parentFile?.mkdirs()
                writeText("""{"file_format_version":"1.0.0","ICD":{"library_path":"/usr/lib/mini-libs/libvulkan_freedreno.so","api_version":"1.3.255"}}""")
            }
            val lvpIcdJson = File(paths.miniLibsDir, "share/vulkan/icd.d/lvp_icd.aarch64.json").apply {
                parentFile?.mkdirs()
                writeText("""{"file_format_version":"1.0.0","ICD":{"library_path":"/usr/lib/mini-libs/libvulkan_lvp.so","api_version":"1.3.255"}}""")
            }
            // Seed a stale libnoexec_hack.so, stale .X0-lock, & stale .wine-0 dir -> must be auto-cleaned at launch
            val staleNoExec = File(miniLibDir, "libnoexec_hack.so").apply { writeText("stale-hack") }
            val staleX0Lock = File(paths.x11TmpDir, ".X0-lock").apply { writeText("99999\n") }
            val staleWine0Dir = File(paths.x11TmpDir, ".wine-0").apply {
                mkdirs()
                File(this, "server-lock").writeText("stale-socket")
            }
            val fakeKgsl = File(root, "dev_kgsl_3d0").apply { writeText("kgsl") }

            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            // Seed a stale half-initialized file in unified winePrefixDir and DXVK DLLs in deps/dxvk
            val unifiedPrefixDir = paths.winePrefixDir.apply { mkdirs() }
            val staleHalfInitFile = File(unifiedPrefixDir, "stale_half_init.reg").apply { writeText("corrupt") }
            val wineserverOpenStateMarker = File(unifiedPrefixDir, ".wineserver_open_state")
            paths.depsDxvkDir.mkdirs()
            File(paths.depsDxvkDir, "d3d11.dll").writeText("dxvk-d3d11-payload")
            File(paths.depsDxvkDir, "dxgi.dll").writeText("dxvk-dxgi-payload")

            var capturedCmd: List<String> = emptyList()
            var capturedXvfbCmd: List<String> = emptyList()
            var capturedWineserverDebugCmd: List<String> = emptyList()
            var capturedWinebootCmd: List<String> = emptyList()
            var capturedWinebootEnv: Map<String, String> = emptyMap()
            var winebootInvocations = 0
            var capturedWineserverKillCmd: List<String> = emptyList()
            var capturedEnv: Map<String, String> = emptyMap()
            var xvfbDestroyed = false
            var wineserverDestroyed = false
            val executionOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
            val capturedLogs = java.util.Collections.synchronizedList(mutableListOf<String>())

            val highFreqTraceLines = buildString {
                repeat(12) { idx ->
                    append("0024:err:win:get_server_queue_handle failed idx=$idx\n")
                    append("0024:err:win:get_desktop_window failed idx=$idx\n")
                }
                append("0024:trace:x11drv:init_display connecting DISPLAY=:0\n")
                append("0024:trace:loaddll:build_module Loaded L\"winex11.drv\"\n")
                append("0024:err:nodrv:create_window nodrv fallback failed\n")
                repeat(35) { idx ->
                    append("0024:trace:server:get_window_tree req=$idx\n")
                    append("0024:trace:msg:dispatch_message msg=$idx\n")
                }
                append("wine: Unhandled Exception 0xc0000005 at 0x00007ff0\n")
                append("segfault in unityplayer.dll\n")
                append("0024:err:module:import_dll Library bar.dll not found\n")
            }

            val backend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8", "LD_PRELOAD" to "/stale/libnoexec_hack.so", "LD_LIBRARY_PATH" to "/stale/host") },
                kgslDeviceFile = fakeKgsl,
                xvfbReadyTimeoutMs = 1_000L,
                xvfbPollIntervalMs = 15L,
                wineserverReadyTimeoutMs = 1_000L,
                wineserverPollIntervalMs = 15L,
                winebootTimeoutMs = 2_000L,
                processFactory = { cmd, _, env ->
                    if (cmd.any { it.contains("wineserver -k") }) {
                        executionOrder += "wineserver_kill"
                        capturedWineserverKillCmd = cmd
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    } else if (cmd.any { it.contains("exec /usr/bin/Xvfb") }) {
                        executionOrder += "xvfb"
                        capturedXvfbCmd = cmd
                        // Verify stale winePrefixDir, .X0-lock & .wine-0 were cleaned and skeleton pre-created BEFORE Xvfb & wineserver start
                        assertFalse("Residual winePrefixDir must be cleaned BEFORE Xvfb/wineserver start", staleHalfInitFile.exists())
                        assertTrue("drive_c/windows/system32 must be pre-created BEFORE wineserver starts", File(unifiedPrefixDir, "drive_c/windows/system32").isDirectory)
                        assertTrue("dosdevices must be pre-created BEFORE wineserver starts", File(unifiedPrefixDir, "dosdevices").isDirectory)
                        val cLink = File(unifiedPrefixDir, "dosdevices/c:").toPath()
                        val zLink = File(unifiedPrefixDir, "dosdevices/z:").toPath()
                        assertTrue("dosdevices/c: must be a real symbolic link", Files.isSymbolicLink(cLink))
                        assertTrue("dosdevices/z: must be a real symbolic link", Files.isSymbolicLink(zLink))
                        assertEquals("../drive_c", Files.readSymbolicLink(cLink).toString())
                        assertEquals("/", Files.readSymbolicLink(zLink).toString())
                        assertFalse("Stale .X0-lock must be deleted before Xvfb starts", staleX0Lock.exists())
                        assertFalse("Stale .wine-0 dir must be deleted before launch", staleWine0Dir.exists())
                        File(paths.x11TmpDir, ".X11-unix/X0").apply {
                            parentFile?.mkdirs()
                            writeText("x11-socket")
                        }
                        object : Process() {
                            private val out = ByteArrayInputStream(ByteArray(0))
                            private val err = ByteArrayInputStream("Xvfb :0 ready\n".toByteArray(StandardCharsets.UTF_8))
                            override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
                            override fun getInputStream(): InputStream = out
                            override fun getErrorStream(): InputStream = err
                            override fun waitFor(): Int = 0
                            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
                            override fun exitValue(): Int {
                                if (!xvfbDestroyed) throw IllegalThreadStateException("still running")
                                return 0
                            }
                            override fun destroy() { xvfbDestroyed = true }
                        }
                    } else if (cmd.any { it.contains("wineserver -f -p") }) {
                        executionOrder += "wineserver"
                        capturedWineserverDebugCmd = cmd
                        assertFalse("Residual winePrefixDir must already be cleaned BEFORE wineserver starts", staleHalfInitFile.exists())
                        // Simulate wineserver holding open state inside unified winePrefixDir
                        wineserverOpenStateMarker.writeText("open-fd")
                        // Simulate wineserver creating /tmp/.wine-0/server-1234/socket
                        File(paths.x11TmpDir, ".wine-0/server-1234/socket").apply {
                            parentFile?.mkdirs()
                            writeText("wineserver-socket")
                        }
                        object : Process() {
                            private val out = ByteArrayInputStream("wineserver: starting\n".toByteArray(StandardCharsets.UTF_8))
                            private val err = ByteArrayInputStream("0020: *fd* created\n".toByteArray(StandardCharsets.UTF_8))
                            override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
                            override fun getInputStream(): InputStream = out
                            override fun getErrorStream(): InputStream = err
                            override fun waitFor(): Int = 0
                            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
                            override fun exitValue(): Int {
                                if (!wineserverDestroyed) throw IllegalThreadStateException("still running")
                                return 0
                            }
                            override fun destroy() { wineserverDestroyed = true }
                        }
                    } else if (cmd.contains("wineboot") && cmd.contains("-u")) {
                        executionOrder += "wineboot"
                        capturedWinebootCmd = cmd
                        capturedWinebootEnv = env
                        winebootInvocations++
                        assertTrue("NEVER delete winePrefixDir after wineserver has started", wineserverOpenStateMarker.isFile)
                        assertFalse("DXVK must be mounted AFTER wineboot -u completes", File(unifiedPrefixDir, "drive_c/windows/system32/d3d11.dll").exists())
                        File(unifiedPrefixDir, "system.reg").writeText("WINE REGISTRY Version 2\n")
                        val bootStderr = buildString {
                            repeat(90) { idx ->
                                append("0024:fixme:font:sample line=$idx\n")
                            }
                        }
                        MockProotProcess(
                            stdout = "wineboot -u ok\n",
                            stderr = bootStderr,
                            code = 0
                        )
                    } else {
                        executionOrder += "wine"
                        // Verify .initialized and DXVK DLLs are ready in unified winePrefixDir BEFORE game launches
                        assertTrue(File(unifiedPrefixDir, FexWineGameRuntimeBackend.WINEPREFIX_INIT_MARKER_NAME).isFile)
                        assertTrue(File(unifiedPrefixDir, "drive_c/windows/system32/d3d11.dll").isFile)
                        assertTrue(File(unifiedPrefixDir, "drive_c/windows/system32/dxgi.dll").isFile)
                        capturedCmd = cmd
                        capturedEnv = env
                        MockProotProcess(
                            stdout = "ok\n",
                            stderr = highFreqTraceLines,
                            code = 0
                        )
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )

            val result = backend.launch(RuntimeLaunchRequest(gameDir, stubExe, onLog = { capturedLogs += it }))
            assertTrue(result.success)
            assertEquals(
                listOf("xvfb", "wineserver", "wineboot", "wine", "wineserver_kill"),
                executionOrder
            )
            assertTrue("Xvfb process must be started and destroyed on Wine exit", xvfbDestroyed)
            assertTrue("Foreground wineserver must be started and destroyed on Wine exit", wineserverDestroyed)
            assertTrue(paths.shmDir.isDirectory)
            assertTrue(capturedLogs.any { it.contains("[SHM]") && it.contains("0777") })
            assertFalse("Quiet wineserver stdout must NOT spam logs", capturedLogs.any { it == "[WINESERVER] wineserver: starting" })
            assertFalse("Quiet wineserver stderr must NOT spam logs", capturedLogs.any { it == "[WINESERVER] 0020: *fd* created" })
            assertTrue(capturedLogs.any { it.contains("[WINESERVER] 服务 Socket 已就绪") && it.contains("server-1234/socket") })
            assertTrue(capturedWineserverDebugCmd.any { it.contains("export LD_LIBRARY_PATH=/usr/lib:/usr/lib/mini-libs:/wine/lib; exec /wine/bin/wineserver -f -p") })
            assertFalse("Foreground wineserver must NOT pass -d1 flag (R8H24)", capturedWineserverDebugCmd.any { it.contains("-d1") })
            val winebootOutErrLines = capturedLogs.filter { it.startsWith("[WINEBOOT][OUT] ") || it.startsWith("[WINEBOOT][ERR] ") }
            assertEquals("wineboot log stream must print first 80 lines and cap thereafter", 80, winebootOutErrLines.size)
            assertTrue(capturedLogs.any { it.contains("[WARN] [WINEBOOT]") && it.contains("80 行") })
            assertTrue(capturedLogs.any { it.contains("[WINEPREFIX] 根目录文件列表") && it.contains("system.reg") })
            assertEquals("wineboot timeout must be 60000ms (R8H27)", 60_000L, FexWineGameRuntimeBackend.WINEBOOT_INIT_TIMEOUT_MS)
            assertEquals("First launch must run wineboot -u once", 1, winebootInvocations)
            assertTrue(capturedWinebootCmd.contains("wineboot") && capturedWinebootCmd.contains("-u"))
            val wbWorkDirIdx = capturedWinebootCmd.indexOf("-w")
            assertTrue(wbWorkDirIdx >= 0)
            assertEquals("wineboot -u must use /root/.wine as working directory", "/root/.wine", capturedWinebootCmd[wbWorkDirIdx + 1])
            assertEquals("wineboot -u must carry DISPLAY=:0", ":0", capturedWinebootEnv["DISPLAY"])
            assertEquals("wineboot -u must inject WINEDLLOVERRIDES=mscoree,mshtml=d", "mscoree,mshtml=d", capturedWinebootEnv["WINEDLLOVERRIDES"])
            assertEquals("/wine/lib/wine/aarch64-windows:/wine/lib/wine", capturedWinebootEnv["WINEDLLPATH"])
            assertEquals("/wine/share/wine", capturedWinebootEnv["WINEDATADIR"])
            val expectedInitMarker = File(unifiedPrefixDir, FexWineGameRuntimeBackend.WINEPREFIX_INIT_MARKER_NAME)
            assertTrue("wineboot -u must write .initialized marker after C:\\windows\\system32 is generated", expectedInitMarker.isFile)
            assertTrue("DXVK d3d11.dll must be mounted into unified winePrefixDir after wineboot -u succeeds", File(unifiedPrefixDir, "drive_c/windows/system32/d3d11.dll").isFile)
            assertTrue("DXVK dxgi.dll must be mounted into unified winePrefixDir after wineboot -u succeeds", File(unifiedPrefixDir, "drive_c/windows/system32/dxgi.dll").isFile)
            assertTrue(capturedWineserverDebugCmd.contains("${unifiedPrefixDir.canonicalPath}:/root/.wine"))
            assertTrue(capturedWineserverKillCmd.contains("${unifiedPrefixDir.canonicalPath}:/root/.wine"))
            assertTrue(capturedCmd.contains("${unifiedPrefixDir.canonicalPath}:/root/.wine"))
            assertFalse("Split cache/proot_tmp/.wine must NOT be created", File(paths.prootTmpDir, ".wine").exists())
            assertTrue(capturedLogs.any { it.contains("[WINEBOOT] WINEPREFIX 初始化完成") })
            // Second launch must skip wineboot -u because .initialized marker exists
            executionOrder.clear()
            val secondLogs = java.util.Collections.synchronizedList(mutableListOf<String>())
            val secondRes = backend.launch(RuntimeLaunchRequest(gameDir, stubExe, onLog = { secondLogs += it }))
            assertTrue(secondRes.success)
            assertEquals(listOf("xvfb", "wineserver", "wine", "wineserver_kill"), executionOrder)
            assertEquals("Second launch must skip wineboot -u when .initialized exists", 1, winebootInvocations)
            assertTrue(secondLogs.any { it.contains("[WINEBOOT] 检测到已完成初始化标记") })
            assertTrue(capturedWineserverDebugCmd.contains("${paths.x11TmpDir.canonicalPath}:/tmp"))
            assertTrue(capturedWineserverDebugCmd.contains("${paths.shmDir.canonicalPath}:/dev/shm"))
            assertTrue(capturedWineserverDebugCmd.contains("${fakeKgsl.canonicalPath}:/dev/kgsl-3d0"))
            assertTrue(capturedWineserverDebugCmd.contains("${paths.wineRuntimeDir.canonicalPath}:/wine"))
            assertTrue(capturedWineserverDebugCmd.contains("${miniLibDir.canonicalPath}:/usr/lib/mini-libs"))
            assertTrue("wineserver -k cleanup must run via proot on teardown", capturedWineserverKillCmd.any { it.contains("/wine/bin/wineserver -k") })
            assertFalse("Cleanup must NEVER invoke killall", capturedWineserverKillCmd.any { it.contains("killall") })
            assertTrue(capturedWineserverKillCmd.contains("${paths.shmDir.canonicalPath}:/dev/shm"))
            assertTrue(backend.hasRequiredMiniLibsAssets(paths.miniLibsDir))
            assertTrue(capturedXvfbCmd.any { it.contains("exec /usr/bin/Xvfb") })
            assertTrue(capturedXvfbCmd.contains(":0"))
            assertTrue(capturedXvfbCmd.contains("1280x720x24"))
            assertTrue(capturedXvfbCmd.contains("-xkbdir"))
            assertTrue(capturedXvfbCmd.contains("/usr/share/X11/xkb"))
            assertTrue(capturedXvfbCmd.contains("-ac"))
            assertTrue(capturedXvfbCmd.contains("${paths.x11TmpDir.canonicalPath}:/tmp"))
            assertTrue(capturedXvfbCmd.contains("${paths.x11TmpDir.canonicalPath}:/var/lib/xkb"))
            assertTrue(capturedXvfbCmd.contains("${paths.shmDir.canonicalPath}:/dev/shm"))
            assertTrue(capturedXvfbCmd.contains("${x11ShareDir.canonicalPath}:/usr/share/X11"))
            assertTrue(capturedXvfbCmd.contains("${xkbcompBin.canonicalPath}:/usr/bin/xkbcomp"))
            assertTrue(capturedXvfbCmd.contains("${shBin.canonicalPath}:/bin/sh"))
            assertTrue(capturedLogs.any { it.contains("已就绪 (/tmp/.X11-unix/X0)") })
            assertTrue(capturedLogs.any { it.contains("[VULKAN]") && it.contains("Turnip KGSL") })
            assertTrue(capturedLogs.any { it.contains("[GAME] 启动目标游戏进程: exe=stub.exe") })
            assertTrue(capturedLogs.any { it.contains("[GAME] 主进程已拉起，正在捕获 stdout/stderr") })
            assertTrue(capturedLogs.any { it.contains("[ENV]") && it.contains("DISPLAY=:0") && it.contains("WINEDEBUG=err+all,fixme-all") && it.contains("VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json") })
            assertEquals("1", capturedEnv["FEX_TSOENABLED"])
            assertEquals("1", capturedEnv["FEX_X87REDUCEDPRECISION"])
            assertEquals("err+all,fixme-all", capturedEnv["WINEDEBUG"])
            assertTrue(capturedCmd.contains("${fontsConf.canonicalPath}:/etc/fonts/fonts.conf"))
            // Verify stale legacy WINEDEBUG from SettingsManager auto-migrates to R8H27 clean default
            val staleSettingsMgr = com.aliceincradle.launcher.data.SettingsManager(prefs = null).apply {
                putEnvVar("WINEDEBUG", "err+all,fixme-all,+seh,+relay")
            }
            val builtWithStaleSettings = FexWineEnvBuilder.build(
                wineLayout = WineRuntimeLayout(
                    runtimeRoot = paths.wineRuntimeDir,
                    wineBinary = File(paths.wineRuntimeDir, "bin/wine"),
                    wineserverBinary = null,
                    libDir = File(paths.wineRuntimeDir, "lib"),
                    arm64ecFexDll = null,
                    wow64FexDll = null,
                    versionLabel = "test",
                    reusedExisting = true
                ),
                depsDir = paths.depsDir,
                depsFexDir = paths.depsFexDir,
                winePrefixDir = paths.winePrefixDir,
                gameRootDir = gameDir,
                baseEnv = emptyMap(),
                settingsManager = staleSettingsMgr
            )
            assertEquals("err+all,fixme-all", builtWithStaleSettings.env["WINEDEBUG"])
            assertEquals("fps", capturedEnv["DXVK_HUD"])
            assertEquals(":0", capturedEnv["DISPLAY"])
            assertEquals("/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json", capturedEnv["VK_ICD_FILENAMES"])
            assertEquals("d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d", capturedEnv["WINEDLLOVERRIDES"])
            assertEquals("/wine/bin/wine", capturedEnv["WINELOADER"])
            assertEquals("/wine/bin/wineserver", capturedEnv["WINESERVER"])
            assertEquals("/wine/lib/wine/aarch64-windows:/wine/lib/wine", capturedEnv["WINEDLLPATH"])
            assertEquals("/wine/share/wine", capturedEnv["WINEDATADIR"])
            assertFalse("Host LD_LIBRARY_PATH must be absent when proot is enabled", capturedEnv.containsKey("LD_LIBRARY_PATH"))
            assertTrue(capturedCmd.contains("${paths.x11TmpDir.canonicalPath}:/tmp"))
            assertTrue(capturedCmd.contains("${paths.x11TmpDir.canonicalPath}:/var/lib/xkb"))
            assertTrue(capturedCmd.contains("${paths.shmDir.canonicalPath}:/dev/shm"))
            assertTrue(capturedCmd.contains("${x11ShareDir.canonicalPath}:/usr/share/X11"))
            assertTrue(capturedCmd.contains("${xkbcompBin.canonicalPath}:/usr/bin/xkbcomp"))
            assertTrue(capturedCmd.contains("${shBin.canonicalPath}:/bin/sh"))
            assertTrue(capturedCmd.contains("${fakeKgsl.canonicalPath}:/dev/kgsl-3d0"))
            assertTrue(capturedCmd.contains("${wineShareDir.canonicalPath}:/usr/share/wine"))
            assertTrue(capturedCmd.contains("${ldLinux.canonicalPath}:/lib/ld-linux-aarch64.so.1"))
            assertTrue(capturedCmd.contains("${ldLinux.canonicalPath}:/usr/lib/ld-linux-aarch64.so.1"))
            assertTrue(capturedCmd.contains("${libC.canonicalPath}:/lib/libc.so.6"))
            assertTrue(capturedCmd.contains("${libC.canonicalPath}:/usr/lib/libc.so.6"))
            assertTrue(capturedCmd.contains("${libM.canonicalPath}:/lib/libm.so.6"))
            assertTrue(capturedCmd.contains("${libM.canonicalPath}:/usr/lib/libm.so.6"))
            assertTrue(capturedCmd.contains("${miniLibDir.canonicalPath}:/usr/lib/mini-libs"))
            assertTrue(capturedCmd.contains("${xvfbBin.canonicalPath}:/usr/bin/Xvfb"))
            assertTrue(capturedCmd.contains("${icdJson.canonicalPath}:/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"))
            assertFalse("Host LD_PRELOAD must never be set in proot env", capturedEnv.containsKey("LD_PRELOAD"))
            assertFalse("Stale libnoexec_hack.so must be cleaned automatically at runtime", staleNoExec.exists())
            assertEquals("/bin/sh", capturedCmd[capturedCmd.size - 5])
            assertEquals("-c", capturedCmd[capturedCmd.size - 4])
            assertEquals(
                "export LD_LIBRARY_PATH=/usr/lib:/usr/lib/mini-libs:/wine/lib; exec /usr/bin/wine \"\$@\"",
                capturedCmd[capturedCmd.size - 3]
            )
            assertEquals("--", capturedCmd[capturedCmd.size - 2])
            assertEquals("/game/stub.exe", capturedCmd.last())
            val desktopSpamCount = capturedLogs.count { it.contains("get_server_queue_handle") || it.contains("get_desktop_window") }
            assertEquals("get_server_queue_handle/get_desktop_window spam must be capped at 10 lines + 1 warn", 11, desktopSpamCount)
            assertTrue(capturedLogs.any { it.contains("[WARN]") && it.contains("已超过 10 条") })
            assertTrue(capturedLogs.any { it == "[ERR] 0024:trace:x11drv:init_display connecting DISPLAY=:0" })
            assertTrue(capturedLogs.any { it == "[ERR] 0024:trace:loaddll:build_module Loaded L\"winex11.drv\"" })
            assertTrue(capturedLogs.any { it == "[ERR] 0024:err:nodrv:create_window nodrv fallback failed" })
            val traceLoggedCount = capturedLogs.count { it.contains("trace:server:") || it.contains("trace:msg:") }
            assertEquals("High-frequency trace:server/trace:msg must be capped at 60 lines", 60, traceLoggedCount)
            assertTrue(capturedLogs.any { it.contains("[WARN]") && it.contains("已超过 60 行") })
            assertTrue(capturedLogs.any { it == "[ERR][CRASH] wine: Unhandled Exception 0xc0000005 at 0x00007ff0" })
            assertTrue(capturedLogs.any { it == "[ERR][CRASH] segfault in unityplayer.dll" })
            assertTrue(capturedLogs.any { it == "[ERR] 0024:err:module:import_dll Library bar.dll not found" })

            // Verify KGSL mount is omitted when /dev/kgsl-3d0 does not exist
            val noKgslArgv = GamePathValidator.buildProotWrappedArgv(
                prootBinary = File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME),
                wineLayout = WineRuntimeLayout(
                    runtimeRoot = paths.wineRuntimeDir,
                    wineBinary = File(paths.wineRuntimeDir, "bin/wine"),
                    wineserverBinary = null,
                    libDir = File(paths.wineRuntimeDir, "lib"),
                    arm64ecFexDll = null,
                    wow64FexDll = null,
                    versionLabel = "test",
                    reusedExisting = true
                ),
                winePrefixDir = paths.winePrefixDir,
                gameRootDir = gameDir,
                executableFile = stubExe,
                prootTmpDir = paths.prootTmpDir,
                x11TmpDir = paths.x11TmpDir,
                kgslDeviceFile = File(root, "nonexistent_kgsl")
            )
            assertFalse("Missing /dev/kgsl-3d0 must not be bind-mounted", noKgslArgv.any { it.contains("kgsl-3d0") })

            // Verify R8H28 non-KGSL fallback: selects Mesa Lavapipe ICD + conditionally mounts /dev/ion and /dev/dma_heap
            val fakeIon = File(root, "dev_ion").apply { writeText("ion") }
            val fakeDmaHeap = File(root, "dev_dma_heap").apply { mkdirs() }
            var lvpCapturedCmd: List<String> = emptyList()
            var lvpCapturedEnv: Map<String, String> = emptyMap()
            val lvpLogs = java.util.Collections.synchronizedList(mutableListOf<String>())
            val lvpBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                kgslDeviceFile = File(root, "nonexistent_kgsl"),
                ionDeviceFile = fakeIon,
                dmaHeapDir = fakeDmaHeap,
                manageXvfb = false,
                manageForegroundWineserver = false,
                manageWinebootInit = false,
                processFactory = { cmd, _, env ->
                    if (!cmd.any { it.contains("wineserver -k") }) {
                        lvpCapturedCmd = cmd
                        lvpCapturedEnv = env
                    }
                    MockProotProcess(stdout = "game started\n", stderr = "", code = 0)
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val lvpRes = lvpBackend.launch(RuntimeLaunchRequest(gameDir, stubExe, onLog = { lvpLogs += it }))
            assertTrue(lvpRes.success)
            assertEquals("/usr/share/vulkan/icd.d/lvp_icd.aarch64.json", lvpCapturedEnv["VK_ICD_FILENAMES"])
            assertTrue(lvpCapturedCmd.contains("${lvpIcdJson.canonicalPath}:/usr/share/vulkan/icd.d/lvp_icd.aarch64.json"))
            assertTrue(lvpCapturedCmd.contains("${fakeIon.canonicalPath}:/dev/ion"))
            assertTrue(lvpCapturedCmd.contains("${fakeDmaHeap.canonicalPath}:/dev/dma_heap"))
            assertFalse(lvpCapturedCmd.any { it.contains("kgsl-3d0") })
            assertTrue(lvpLogs.any { it.contains("[VULKAN]") && it.contains("Lavapipe") })

            // Verify R8H11 fail-fast: dead Xvfb aborts immediately with real stderr and NEVER launches Wine
            var wineInvokedOnDeadXvfb = false
            val deadXvfbBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                xvfbReadyTimeoutMs = 500L,
                xvfbPollIntervalMs = 10L,
                processFactory = { cmd, _, _ ->
                    if (cmd.any { it.contains("exec /usr/bin/Xvfb") }) {
                        MockProotProcess(
                            stdout = "",
                            stderr = "XKB: Failed to compile keymap\n",
                            code = 1
                        )
                    } else {
                        wineInvokedOnDeadXvfb = true
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val deadRes = deadXvfbBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse("Launch must fail fast when Xvfb dies", deadRes.success)
            assertFalse("Wine must NEVER be launched when Xvfb fails to start", wineInvokedOnDeadXvfb)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_XVFB_START_FAILED, deadRes.errorCode)
            assertTrue(deadRes.message.contains("Display server (Xvfb) failed to start"))
            assertTrue(deadRes.message.contains("XKB: Failed to compile keymap"))

            // Verify R8H11 timeout: hung Xvfb without X0 socket is destroyed and Wine is NOT launched
            var hungXvfbDestroyed = false
            var wineInvokedOnHungXvfb = false
            val hungXvfbBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                xvfbReadyTimeoutMs = 80L,
                xvfbPollIntervalMs = 15L,
                processFactory = { cmd, _, _ ->
                    if (cmd.any { it.contains("exec /usr/bin/Xvfb") }) {
                        object : Process() {
                            private val out = ByteArrayInputStream(ByteArray(0))
                            private val err = ByteArrayInputStream("Xvfb hung\n".toByteArray(StandardCharsets.UTF_8))
                            override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
                            override fun getInputStream(): InputStream = out
                            override fun getErrorStream(): InputStream = err
                            override fun waitFor(): Int = 0
                            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
                            override fun exitValue(): Int {
                                if (!hungXvfbDestroyed) throw IllegalThreadStateException("still alive")
                                return 1
                            }
                            override fun destroy() { hungXvfbDestroyed = true }
                        }
                    } else {
                        wineInvokedOnHungXvfb = true
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val hungRes = hungXvfbBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(hungRes.success)
            assertTrue("Hung Xvfb process must be destroyed on timeout", hungXvfbDestroyed)
            assertFalse("Wine must NEVER be launched when Xvfb times out", wineInvokedOnHungXvfb)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_XVFB_START_FAILED, hungRes.errorCode)
            assertTrue(hungRes.message.contains("Display server (Xvfb) failed to start"))

            // Verify R8H13 fail-fast: dead wineserver aborts immediately with real stderr and NEVER launches Wine
            var wineInvokedOnDeadWineserver = false
            val deadWineserverBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                manageXvfb = false,
                wineserverReadyTimeoutMs = 500L,
                wineserverPollIntervalMs = 10L,
                processFactory = { cmd, _, _ ->
                    if (cmd.any { it.contains("wineserver -f -p") }) {
                        MockProotProcess(
                            stdout = "",
                            stderr = "wineserver: /dev/shm Permission denied\n",
                            code = 1
                        )
                    } else {
                        wineInvokedOnDeadWineserver = true
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val deadWsRes = deadWineserverBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse("Launch must fail fast when wineserver dies", deadWsRes.success)
            assertFalse("Wine must NEVER be launched when wineserver fails to start", wineInvokedOnDeadWineserver)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WINESERVER_START_FAILED, deadWsRes.errorCode)
            assertTrue(deadWsRes.message.contains("Wine server (wineserver) failed to start"))
            assertTrue(deadWsRes.message.contains("Permission denied"))

            // Verify R8H13 timeout: hung wineserver without .wine-0/server-*/socket is destroyed and Wine is NOT launched
            var hungWineserverDestroyed = false
            var wineInvokedOnHungWineserver = false
            val hungWineserverBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                manageXvfb = false,
                wineserverReadyTimeoutMs = 80L,
                wineserverPollIntervalMs = 15L,
                processFactory = { cmd, _, _ ->
                    if (cmd.any { it.contains("wineserver -f -p") }) {
                        object : Process() {
                            private val out = ByteArrayInputStream(ByteArray(0))
                            private val err = ByteArrayInputStream("wineserver hung\n".toByteArray(StandardCharsets.UTF_8))
                            override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
                            override fun getInputStream(): InputStream = out
                            override fun getErrorStream(): InputStream = err
                            override fun waitFor(): Int = 0
                            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
                            override fun exitValue(): Int {
                                if (!hungWineserverDestroyed) throw IllegalThreadStateException("still alive")
                                return 1
                            }
                            override fun destroy() { hungWineserverDestroyed = true }
                        }
                    } else {
                        wineInvokedOnHungWineserver = true
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val hungWsRes = hungWineserverBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(hungWsRes.success)
            assertTrue("Hung wineserver process must be destroyed on timeout", hungWineserverDestroyed)
            assertFalse("Wine must NEVER be launched when wineserver times out", wineInvokedOnHungWineserver)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WINESERVER_START_FAILED, hungWsRes.errorCode)
            assertTrue(hungWsRes.message.contains("Wine server (wineserver) failed to start"))

            // Verify R8H18 fail-fast: non-zero wineboot -u exit aborts launch and NEVER launches target game
            File(unifiedPrefixDir, FexWineGameRuntimeBackend.WINEPREFIX_INIT_MARKER_NAME).delete()
            var gameInvokedOnWinebootFail = false
            val failedWinebootBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                manageXvfb = false,
                manageForegroundWineserver = false,
                winebootTimeoutMs = 1_000L,
                processFactory = { cmd, _, _ ->
                    if (cmd.contains("wineboot") && cmd.contains("-u")) {
                        MockProotProcess(
                            stdout = "",
                            stderr = "wineboot: failed to update prefix\n",
                            code = 1
                        )
                    } else {
                        gameInvokedOnWinebootFail = true
                        MockProotProcess(stdout = "", stderr = "", code = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val failedWbRes = failedWinebootBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse("Launch must abort when wineboot -u returns non-zero", failedWbRes.success)
            assertFalse("Target game must NEVER launch when wineboot -u fails", gameInvokedOnWinebootFail)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WINEBOOT_FAILED, failedWbRes.errorCode)
            assertTrue(failedWbRes.message.contains("退出码=1"))

            // Verify Wine cmd probe mode launches /usr/bin/wine cmd even without an exe target
            val probeLogs = mutableListOf<String>()
            var probeCmd: List<String> = emptyList()
            val probeBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { mapOf("LANG" to "C.UTF-8") },
                manageXvfb = false,
                manageForegroundWineserver = false,
                processFactory = { cmd, _, _ ->
                    if (!cmd.any { it.contains("wineserver -k") }) {
                        probeCmd = cmd
                    }
                    MockProotProcess(
                        stdout = "AICL_WINE_CMD_PROBE_OK\nMicrosoft Windows 10.0.19043\n",
                        stderr = "0024:err:module:import_dll Library foo.dll not found\n",
                        code = 0
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val probeRes = probeBackend.launch(
                RuntimeLaunchRequest(
                    gameRootDir = gameDir,
                    executableFile = stubExe,
                    envOverrides = mapOf(FexWineGameRuntimeBackend.ENV_WINE_PROBE to FexWineGameRuntimeBackend.WINE_PROBE_CMD),
                    onLog = { probeLogs += it }
                )
            )
            assertTrue(probeRes.success)
            assertEquals("--", probeCmd[probeCmd.size - 4])
            assertEquals("cmd", probeCmd[probeCmd.size - 3])
            assertEquals("/c", probeCmd[probeCmd.size - 2])
            assertTrue(probeCmd.last().contains("AICL_WINE_CMD_PROBE_OK"))
            assertTrue(probeLogs.any { it.contains("[OUT] AICL_WINE_CMD_PROBE_OK") })
            assertTrue(probeLogs.any { it.contains("[ERR] 0024:err:module:import_dll") })

            // Verify R8H17: unified winePrefixDir is mounted directly to /root/.wine without split cache/proot_tmp/.wine
            assertTrue(probeCmd.contains("${paths.winePrefixDir.canonicalPath}:/root/.wine"))
            assertFalse(File(paths.prootTmpDir, ".wine").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingProotWhenRequiredOrEaccesErrorTriggersFriendlyFallbackMessage() = runBlocking {
        val root = Files.createTempDirectory("aicl-r8h2-fallback").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val nativeDir = File(root, "native").apply { mkdirs() }

            val paths = StoragePathProvider(
                filesDirProvider = { filesDir },
                cacheDirProvider = { cacheDir },
                nativeLibraryDirProvider = { nativeDir }
            )
            File(paths.wineRuntimeDir, "bin/wine").apply {
                parentFile?.mkdirs()
                writeText("wine")
                setExecutable(true, false)
            }
            val gameDir = File(root, "Games/0.26-AliceInCradle").apply { mkdirs() }
            val stubExe = File(gameDir, "stub.exe").apply { writeText("MZ") }

            // Case 1: libproot.so absent with requireProotWrapper = true -> friendly fallback
            val missingProotBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                requireProotWrapper = true,
                ioDispatcher = Dispatchers.Unconfined
            )
            val missingRes = missingProotBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(missingRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, missingRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", missingRes.message)

            // Case 2: libproot.so present, ProcessBuilder throws EACCES -> friendly fallback
            File(nativeDir, StoragePathProvider.PROOT_NATIVE_LIB_NAME).apply {
                writeText("proot")
                setExecutable(true, false)
            }
            val eaccesBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                manageForegroundWineserver = false,
                manageWinebootInit = false,
                processFactory = { _, _, _ ->
                    throw IOException("Cannot run program \"libproot.so\": error=13, Permission denied")
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val eaccesRes = eaccesBackend.launch(RuntimeLaunchRequest(gameDir, stubExe))
            assertFalse(eaccesRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, eaccesRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", eaccesRes.message)

            // Case 3: libproot.so runs but returns non-zero with Permission denied stderr -> friendly fallback + stderr retained
            val capturedLogs = java.util.Collections.synchronizedList(mutableListOf<String>())
            val stderrBlockedBackend = FexWineGameRuntimeBackend(
                pathProvider = paths,
                baseEnvProvider = { emptyMap() },
                manageForegroundWineserver = false,
                manageWinebootInit = false,
                processFactory = { _, _, _ ->
                    MockProotProcess(
                        stdout = "",
                        stderr = "proot error: execve(\"/usr/bin/wine\"): Permission denied\n",
                        code = 1
                    )
                },
                ioDispatcher = Dispatchers.Unconfined
            )
            val stderrRes = stderrBlockedBackend.launch(
                RuntimeLaunchRequest(gameDir, stubExe, onLog = { capturedLogs += it })
            )
            assertFalse(stderrRes.success)
            assertEquals(FexWineGameRuntimeBackend.ERROR_CODE_WX_EACCES, stderrRes.errorCode)
            assertEquals("当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行", stderrRes.message)
            assertTrue(capturedLogs.any { it.contains("proot error: execve") })
        } finally {
            root.deleteRecursively()
        }
    }

    private class MockProotProcess(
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
