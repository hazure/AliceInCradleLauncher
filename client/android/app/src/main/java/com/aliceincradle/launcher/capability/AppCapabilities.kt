package com.aliceincradle.launcher.capability

import android.content.Context
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide holder wiring the registry, config and component manager.
 * [initialize] is idempotent; UI code only talks to [registry] / [componentManager].
 */
object AppCapabilities {
    @Volatile
    var registry: CapabilityRegistry = CapabilityRegistry()
        private set

    @Volatile
    var componentManager: CoreComponentManager? = null
        private set

    @Volatile
    private var sourceConfigStore: ComponentSourceConfigStore? = null

    private val _editionName = MutableStateFlow("")
    val editionName: StateFlow<String> = _editionName.asStateFlow()

    @Volatile
    private var initialized = false

    fun sourceConfig(): ComponentSourceConfig =
        sourceConfigStore?.load() ?: ComponentSourceConfig("", enabled = false)

    fun updateSourceConfig(config: ComponentSourceConfig): Boolean {
        val ok = sourceConfigStore?.save(config) ?: false
        registry.refresh()
        return ok
    }

    @Synchronized
    fun initialize(context: Context, bootstrap: EditionModuleBootstrap) {
        if (initialized) return
        val app = context.applicationContext
        val paths = StoragePathProvider(app)
        val store = ComponentSourceConfigStore(paths.sourceConfigFile) {
            try {
                app.getString(R.string.component_manifest_url)
            } catch (e: RuntimeException) {
                ""
            }
        }
        sourceConfigStore = store
        val reg = CapabilityRegistry(FileDisabledModuleStore(paths.disabledModulesFile))
        bootstrap.bootstrap(app, reg) { store.load() }
        registry = reg
        componentManager = CoreComponentManager(paths, reg)
        GameRuntimeBackendRegistry.register(Box64WineRuntimeBackend(paths))
        _editionName.value = bootstrap.editionName
        initialized = true
    }
}
