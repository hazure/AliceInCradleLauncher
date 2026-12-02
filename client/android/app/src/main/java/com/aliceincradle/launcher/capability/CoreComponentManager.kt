package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ComponentStatus { AVAILABLE, DOWNLOADING, INSTALLED, FAILED }

data class ComponentItemState(
    val descriptor: RuntimeComponentDescriptor,
    val status: ComponentStatus,
    val installedVersion: String?,
    val enabled: Boolean,
    val errorMessage: String? = null
)

data class ComponentsUiState(
    val items: List<ComponentItemState> = emptyList(),
    val isRefreshing: Boolean = false,
    val message: String? = null
)

private data class InstalledMeta(val version: String, val sha256: String, val displayName: String)

/**
 * Online install / update / uninstall pipeline for hot-updatable components.
 * download -> `.part` -> SHA-256 (+ magic) -> atomic move -> register in [CapabilityRegistry].
 * Every failure cleans temporary files and surfaces through [state]; nothing throws to callers.
 */
class CoreComponentManager(
    private val paths: StoragePathProvider,
    private val registry: CapabilityRegistry,
    private val downloader: ComponentDownloader = HttpComponentTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val mutex = Mutex()
    private var catalog: List<RuntimeComponentDescriptor> = emptyList()
    private val installed = LinkedHashMap<String, InstalledMeta>()
    private val failures = HashMap<String, String>()
    private val downloading = HashSet<String>()

    private val _state = MutableStateFlow(ComponentsUiState())
    val state: StateFlow<ComponentsUiState> = _state.asStateFlow()

    fun requestRestore() { scope.launch { restoreInstalled() } }
    fun requestRefresh() { scope.launch { refreshManifest() } }
    fun requestInstall(componentId: String) { scope.launch { install(componentId) } }
    fun requestUninstall(componentId: String) { scope.launch { uninstall(componentId) } }

    /** Scans the sandbox for previously installed components and re-registers them. */
    suspend fun restoreInstalled() = withContext(ioDispatcher) {
        mutex.withLock {
            try {
                installed.clear()
                paths.installedRoot().listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                    val meta = readMeta(dir.name)
                    if (meta != null && paths.payloadFile(dir.name).isFile) {
                        installed[dir.name] = meta
                        registerInstalled(dir.name, meta)
                    }
                }
            } catch (e: SecurityException) {
                SafeProbeIo.warn(TAG, "Permission denied scanning installed components", e)
            }
            publish(message = null)
        }
    }

    suspend fun refreshManifest() = withContext(ioDispatcher) {
        mutex.withLock {
            _state.update { it.copy(isRefreshing = true, message = null) }
            val source = registry.resolve(CapabilityType.COMPONENT_SOURCE) as? ComponentSourceProvider
            if (source == null) {
                publish(message = "当前没有可用的组件源，请检查组件源配置或模块开关")
                return@withContext
            }
            try {
                val json = source.loadManifestJson()
                val parsed = ComponentManifestParser.parse(json)
                parsed.fold(
                    onSuccess = { manifest ->
                        catalog = manifest.components
                        publish(message = "已获取 ${manifest.components.size} 个组件" +
                            if (manifest.skippedEntries > 0) "（忽略 ${manifest.skippedEntries} 个无效条目）" else "")
                    },
                    onFailure = { publish(message = "组件清单解析失败：${it.message}") }
                )
            } catch (e: IOException) {
                SafeProbeIo.warn(TAG, "Manifest fetch failed", e)
                publish(message = "组件清单获取失败：${e.message}")
            } catch (e: RuntimeException) {
                SafeProbeIo.warn(TAG, "Manifest source crashed", e)
                publish(message = "组件源异常：${e.message}")
            }
        }
    }

    suspend fun install(componentId: String) = withContext(ioDispatcher) {
        val descriptor = mutex.withLock {
            val found = catalog.firstOrNull { it.id == componentId }
            if (found == null) {
                publish(message = "清单中不存在组件 $componentId")
                return@withContext
            }
            if (!found.enabled) {
                publish(message = "组件 ${found.displayName} 已被清单禁用")
                return@withContext
            }
            failures.remove(componentId)
            downloading.add(componentId)
            publish(message = null)
            found
        }
        val part = paths.partFile(componentId)
        try {
            part.parentFile?.mkdirs()
            part.delete()
            // Perform network download & SHA/magic verification outside global mutex.
            downloader.download(descriptor.downloadUrl, part)
            verify(descriptor, part)
            mutex.withLock {
                commit(descriptor, part)
                val meta = InstalledMeta(descriptor.version, descriptor.sha256, descriptor.displayName)
                installed[componentId] = meta
                registerInstalled(componentId, meta)
                downloading.remove(componentId)
                publish(message = "组件 ${descriptor.displayName} 已安装")
            }
        } catch (e: IOException) {
            mutex.withLock { failInstall(componentId, descriptor.displayName, e) }
        } catch (e: SecurityException) {
            mutex.withLock { failInstall(componentId, descriptor.displayName, e) }
        } catch (e: RuntimeException) {
            mutex.withLock { failInstall(componentId, descriptor.displayName, e) }
        } finally {
            deleteQuietly(part)
        }
    }

    /** Dynamic exit: unregisters the module and deletes its files; the app keeps running. */
    suspend fun uninstall(componentId: String) = withContext(ioDispatcher) {
        mutex.withLock {
            registry.unregister(InstalledComponentModule.moduleIdFor(componentId))
            try {
                paths.installedDir(componentId).deleteRecursively()
            } catch (e: SecurityException) {
                SafeProbeIo.warn(TAG, "Permission denied removing $componentId", e)
            }
            installed.remove(componentId)
            failures.remove(componentId)
            publish(message = "组件 $componentId 已卸载")
        }
    }

    private fun verify(descriptor: RuntimeComponentDescriptor, file: File) {
        if (!file.isFile || file.length() == 0L) throw IOException("下载内容为空")
        if (descriptor.sizeBytes > 0L && file.length() != descriptor.sizeBytes) {
            throw IOException("文件大小与清单不符")
        }
        if (descriptor.magicHex.isNotEmpty()) {
            val expected = hexToBytes(descriptor.magicHex)
            val head = ByteArray(expected.size)
            val read = file.inputStream().use { it.read(head) }
            if (read != expected.size || !head.contentEquals(expected)) throw IOException("魔数校验失败")
        }
        val actual = sha256Hex(file)
        if (!actual.equals(descriptor.sha256, ignoreCase = true)) throw IOException("SHA-256 校验失败")
    }

    private fun commit(descriptor: RuntimeComponentDescriptor, part: File) {
        val dir = paths.installedDir(descriptor.id)
        dir.mkdirs()
        val payload = paths.payloadFile(descriptor.id)
        val staged = File(dir, PAYLOAD_STAGING)
        part.copyTo(staged, overwrite = true)
        if (!staged.renameTo(payload)) {
            payload.delete()
            if (!staged.renameTo(payload)) {
                deleteQuietly(staged)
                throw IOException("无法原子落盘组件文件")
            }
        }
        val props = Properties().apply {
            setProperty("version", descriptor.version)
            setProperty("sha256", descriptor.sha256)
            setProperty("name", descriptor.displayName)
        }
        paths.metaFile(descriptor.id).outputStream().use { props.store(it, null) }
    }

    private fun readMeta(componentId: String): InstalledMeta? {
        return try {
            val file = paths.metaFile(componentId)
            if (!file.isFile) return null
            val props = Properties()
            file.inputStream().use { props.load(it) }
            InstalledMeta(
                version = props.getProperty("version") ?: "0",
                sha256 = props.getProperty("sha256").orEmpty(),
                displayName = props.getProperty("name") ?: componentId
            )
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Unreadable meta for $componentId", e)
            null
        }
    }

    private fun registerInstalled(componentId: String, meta: InstalledMeta) {
        registry.register(
            InstalledComponentModule(componentId, meta.displayName, meta.version, paths.payloadFile(componentId))
        )
    }

    private fun failInstall(componentId: String, name: String, t: Throwable) {
        SafeProbeIo.warn(TAG, "Install of $componentId failed", t)
        downloading.remove(componentId)
        failures[componentId] = t.message ?: t.javaClass.simpleName
        publish(message = "组件 $name 安装失败：${failures[componentId]}")
    }

    private fun publish(message: String?) {
        val items = LinkedHashMap<String, ComponentItemState>()
        for (d in catalog) {
            items[d.id] = toItem(d)
        }
        for ((id, meta) in installed) {
            if (id !in items) {
                items[id] = toItem(
                    RuntimeComponentDescriptor(id, meta.version, "", meta.sha256, displayName = meta.displayName)
                )
            }
        }
        _state.value = ComponentsUiState(items = items.values.toList(), isRefreshing = false, message = message)
    }

    private fun toItem(d: RuntimeComponentDescriptor): ComponentItemState {
        val meta = installed[d.id]
        val status = when {
            d.id in downloading -> ComponentStatus.DOWNLOADING
            d.id in failures -> ComponentStatus.FAILED
            meta != null -> ComponentStatus.INSTALLED
            else -> ComponentStatus.AVAILABLE
        }
        return ComponentItemState(
            descriptor = d,
            status = status,
            installedVersion = meta?.version,
            enabled = registry.isEnabled(InstalledComponentModule.moduleIdFor(d.id)),
            errorMessage = failures[d.id]
        )
    }

    private fun deleteQuietly(file: File) {
        try {
            if (file.exists() && !file.delete()) {
                SafeProbeIo.debug(TAG, "Could not delete ${file.name}")
            }
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied deleting ${file.name}", e)
        }
    }

    companion object {
        private const val TAG = "CoreComponentManager"
        private const val PAYLOAD_STAGING = "payload.bin.tmp"

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        }

        private fun hexToBytes(hex: String): ByteArray =
            ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
