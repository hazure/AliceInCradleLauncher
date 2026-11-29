package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persists the set of module ids the user has switched off. */
interface DisabledModuleStore {
    fun load(): Set<String>
    fun save(ids: Set<String>)
}

class InMemoryDisabledModuleStore : DisabledModuleStore {
    @Volatile
    private var ids: Set<String> = emptySet()
    override fun load(): Set<String> = ids
    override fun save(ids: Set<String>) {
        this.ids = ids.toSet()
    }
}

class FileDisabledModuleStore(private val file: File) : DisabledModuleStore {
    override fun load(): Set<String> {
        return try {
            if (!file.isFile) return emptySet()
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed to read disabled-module list ${file.name}", e)
            emptySet()
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied reading ${file.name}", e)
            emptySet()
        }
    }

    override fun save(ids: Set<String>) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(ids.sorted().joinToString("\n"), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(ids.sorted().joinToString("\n"), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed to persist disabled-module list", e)
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied persisting disabled-module list", e)
        }
    }

    private companion object {
        const val TAG = "FileDisabledModuleStore"
    }
}

/**
 * Thread-safe dynamic capability registry. Modules join with [register], leave with [unregister],
 * and can be switched off without leaving via [setEnabled]. [resolve] always degrades to the best
 * remaining enabled + available module of the requested type.
 */
class CapabilityRegistry(
    private val disabledStore: DisabledModuleStore = InMemoryDisabledModuleStore()
) {
    private val lock = Any()
    private val modules = LinkedHashMap<String, RuntimeModule>()
    private var disabledIds: Set<String> = safeLoadDisabled()

    private val _statuses = MutableStateFlow<List<ModuleStatus>>(emptyList())
    val statuses: StateFlow<List<ModuleStatus>> = _statuses.asStateFlow()

    /** Registers (or replaces) a module. Returns false if [RuntimeModule.register] failed. */
    fun register(module: RuntimeModule): Boolean {
        synchronized(lock) {
            modules[module.id]?.let { previous ->
                safeUnregister(previous)
                modules.remove(module.id)
            }
            val ok = try {
                module.register()
                true
            } catch (t: Exception) {
                SafeProbeIo.warn(TAG, "Module ${module.id} failed to register", t)
                false
            }
            if (ok) modules[module.id] = module
            publishLocked()
            return ok
        }
    }

    /** Removes a module and releases its resources. Returns false if it was not registered. */
    fun unregister(moduleId: String): Boolean {
        synchronized(lock) {
            val removed = modules.remove(moduleId) ?: return false
            safeUnregister(removed)
            publishLocked()
            return true
        }
    }

    fun setEnabled(moduleId: String, enabled: Boolean) {
        synchronized(lock) {
            disabledIds = if (enabled) disabledIds - moduleId else disabledIds + moduleId
            try {
                disabledStore.save(disabledIds)
            } catch (e: RuntimeException) {
                SafeProbeIo.warn(TAG, "Failed to persist enabled state of $moduleId", e)
            }
            publishLocked()
        }
    }

    fun isEnabled(moduleId: String): Boolean = synchronized(lock) { moduleId !in disabledIds }

    fun get(moduleId: String): RuntimeModule? = synchronized(lock) { modules[moduleId] }

    /** Best enabled + available module of [capabilityType], or null when none remains. */
    fun resolve(capabilityType: String): RuntimeModule? {
        val snapshot = synchronized(lock) { modules.values.toList() to disabledIds }
        return snapshot.first
            .filter { it.capabilityType == capabilityType && it.id !in snapshot.second }
            .filter { safeAvailable(it) }
            .maxByOrNull { it.priority }
    }

    /** Re-evaluates availability flags (e.g. after a config change) and republishes. */
    fun refresh() {
        synchronized(lock) { publishLocked() }
    }

    private fun publishLocked() {
        _statuses.value = modules.values
            .sortedWith(compareBy<RuntimeModule>({ it.capabilityType }, { -it.priority }, { it.id }))
            .map { m ->
                ModuleStatus(
                    id = m.id,
                    displayName = m.displayName,
                    description = m.description,
                    capabilityType = m.capabilityType,
                    priority = m.priority,
                    available = safeAvailable(m),
                    enabled = m.id !in disabledIds
                )
            }
    }

    private fun safeAvailable(module: RuntimeModule): Boolean {
        return try {
            module.isAvailable()
        } catch (t: Exception) {
            SafeProbeIo.warn(TAG, "Module ${module.id} availability probe failed", t)
            false
        }
    }

    private fun safeUnregister(module: RuntimeModule) {
        try {
            module.unregister()
        } catch (t: Exception) {
            SafeProbeIo.warn(TAG, "Module ${module.id} failed to unregister cleanly", t)
        }
    }

    private fun safeLoadDisabled(): Set<String> {
        return try {
            disabledStore.load()
        } catch (e: RuntimeException) {
            SafeProbeIo.warn(TAG, "Failed to load disabled-module list", e)
            emptySet()
        }
    }

    private companion object {
        const val TAG = "CapabilityRegistry"
    }
}
