package com.aliceincradle.launcher.capability

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class CoreComponentManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val payload = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)

    private fun sha(bytes: ByteArray): String {
        val f = File(tempFolder.root, "sha.tmp").apply { writeBytes(bytes) }
        return CoreComponentManager.sha256Hex(f)
    }

    private fun manifest(sha256: String, magic: String = "504b", enabled: Boolean = true) = """
        {"components":[{"id":"py-runtime","version":"1.2","downloadUrl":"https://example.invalid/py.zip",
        "sha256":"$sha256","enabled":$enabled,"magic":"$magic","name":"Python Runtime"}]}
    """.trimIndent()

    private class Source(var json: String, var fail: Boolean = false) : ComponentSourceProvider {
        override val id = "source.test"
        override val displayName = "t"
        override val description = ""
        override val capabilityType = CapabilityType.COMPONENT_SOURCE
        override val priority = 1
        override fun isAvailable() = true
        override fun register() = Unit
        override fun unregister() = Unit
        override fun loadManifestJson(): String {
            if (fail) throw IOException("offline")
            return json
        }
    }

    private fun newManager(
        registry: CapabilityRegistry,
        downloader: ComponentDownloader
    ): CoreComponentManager {
        val paths = StoragePathProvider({ File(tempFolder.root, "files") }, { File(tempFolder.root, "cache") })
        return CoreComponentManager(
            paths, registry, downloader,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined
        )
    }

    @Test
    fun parserSkipsInvalidEntriesAndRejectsMalformedJson() {
        val good = ComponentManifestParser.parse(
            """{"components":[
              {"id":"a","downloadUrl":"https://x/a","sha256":"${"a".repeat(64)}"},
              {"id":"../evil","downloadUrl":"https://x/a","sha256":"${"a".repeat(64)}"},
              {"id":"b","downloadUrl":"http://x/b","sha256":"${"a".repeat(64)}"},
              {"id":"c","downloadUrl":"https://x/c","sha256":"short"},
              {"id":"a","downloadUrl":"https://x/dup","sha256":"${"b".repeat(64)}"}]}"""
        ).getOrThrow()
        assertEquals(listOf("a"), good.components.map { it.id })
        assertEquals(4, good.skippedEntries)
        assertTrue(ComponentManifestParser.parse("not json").isFailure)
        assertTrue(ComponentManifestParser.parse("[]").getOrThrow().components.isEmpty())
    }

    @Test
    fun installRegistersModuleAndUninstallExitsCleanly() = runBlocking {
        val registry = CapabilityRegistry()
        registry.register(Source(manifest(sha(payload))))
        val manager = newManager(registry) { _, dest -> dest.writeBytes(payload) }

        manager.refreshManifest()
        assertEquals(ComponentStatus.AVAILABLE, manager.state.value.items.single().status)

        manager.install("py-runtime")
        val item = manager.state.value.items.single()
        assertEquals(ComponentStatus.INSTALLED, item.status)
        assertEquals("1.2", item.installedVersion)
        assertNotNull(registry.get("component.py-runtime"))
        val paths = StoragePathProvider({ File(tempFolder.root, "files") }, { File(tempFolder.root, "cache") })
        assertTrue(paths.payloadFile("py-runtime").isFile)
        assertFalse(paths.partFile("py-runtime").exists())

        // Restart: restore must re-register from disk.
        val registry2 = CapabilityRegistry()
        val manager2 = newManager(registry2) { _, _ -> }
        manager2.restoreInstalled()
        assertNotNull(registry2.get("component.py-runtime"))

        manager.uninstall("py-runtime")
        assertNull(registry.get("component.py-runtime"))
        assertFalse(paths.installedDir("py-runtime").exists())
    }

    @Test
    fun checksumMismatchCleansPartFileAndReportsFailure() = runBlocking {
        val registry = CapabilityRegistry()
        registry.register(Source(manifest("f".repeat(64))))
        val manager = newManager(registry) { _, dest -> dest.writeBytes(payload) }
        manager.refreshManifest()
        manager.install("py-runtime")

        val item = manager.state.value.items.single()
        assertEquals(ComponentStatus.FAILED, item.status)
        assertNull(registry.get("component.py-runtime"))
        val paths = StoragePathProvider({ File(tempFolder.root, "files") }, { File(tempFolder.root, "cache") })
        assertFalse(paths.partFile("py-runtime").exists())
        assertFalse(paths.payloadFile("py-runtime").exists())
    }

    @Test
    fun magicMismatchAndDownloadErrorFailGracefully() = runBlocking {
        val registry = CapabilityRegistry()
        registry.register(Source(manifest(sha(payload), magic = "ffff")))
        val manager = newManager(registry) { _, dest -> dest.writeBytes(payload) }
        manager.refreshManifest()
        manager.install("py-runtime")
        assertEquals(ComponentStatus.FAILED, manager.state.value.items.single().status)

        val failing = newManager(registry) { _, _ -> throw IOException("net down") }
        failing.refreshManifest()
        failing.install("py-runtime")
        assertEquals("net down", failing.state.value.items.single().errorMessage)
    }

    @Test
    fun refreshWithoutSourceOrWithFailingSourceDegradesWithMessage() = runBlocking {
        val empty = newManager(CapabilityRegistry()) { _, _ -> }
        empty.refreshManifest()
        assertTrue(empty.state.value.message!!.contains("没有可用"))
        assertFalse(empty.state.value.isRefreshing)

        val registry = CapabilityRegistry()
        registry.register(Source("", fail = true))
        val manager = newManager(registry) { _, _ -> }
        manager.refreshManifest()
        assertTrue(manager.state.value.message!!.contains("offline"))
    }

    @Test
    fun manifestDisabledComponentCannotBeInstalled() = runBlocking {
        val registry = CapabilityRegistry()
        registry.register(Source(manifest(sha(payload), enabled = false)))
        var called = false
        val manager = newManager(registry) { _, _ -> called = true }
        manager.refreshManifest()
        manager.install("py-runtime")
        assertFalse(called)
        assertEquals(ComponentStatus.AVAILABLE, manager.state.value.items.single().status)
    }
}
