package com.aliceincradle.launcher.capability

import android.content.Context
import java.io.File

/** Resolves every component-related path from sandbox roots; nothing is hardcoded. */
class StoragePathProvider(
    private val filesDirProvider: () -> File,
    private val cacheDirProvider: () -> File
) {
    constructor(context: Context) : this(
        { context.applicationContext.filesDir },
        { context.applicationContext.cacheDir }
    )

    val componentsRoot: File get() = File(filesDirProvider(), COMPONENTS_DIR)
    val configDir: File get() = File(filesDirProvider(), CONFIG_DIR)
    val logsDir: File get() = File(filesDirProvider(), LOGS_DIR)
    val crashLogsDir: File get() = File(logsDir, CRASH_DIR)
    val sourceConfigFile: File get() = File(configDir, "component_source.properties")
    val disabledModulesFile: File get() = File(configDir, "disabled_modules.txt")
    private val tempRoot: File get() = File(cacheDirProvider(), COMPONENTS_DIR)

    fun installedDir(componentId: String): File = File(File(componentsRoot, INSTALLED_DIR), componentId)
    fun payloadFile(componentId: String): File = File(installedDir(componentId), PAYLOAD_NAME)
    fun metaFile(componentId: String): File = File(installedDir(componentId), META_NAME)
    fun partFile(componentId: String): File = File(tempRoot, "$componentId.part")
    fun installedRoot(): File = File(componentsRoot, INSTALLED_DIR)

    companion object {
        const val COMPONENTS_DIR = "components"
        const val CONFIG_DIR = "config"
        const val LOGS_DIR = "logs"
        const val CRASH_DIR = "crash"
        const val INSTALLED_DIR = "installed"
        const val PAYLOAD_NAME = "payload.bin"
        const val META_NAME = "meta.properties"
    }
}
