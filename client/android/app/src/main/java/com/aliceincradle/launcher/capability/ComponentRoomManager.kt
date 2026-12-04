package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONObject

data class ComponentRoom(
    val componentId: String,
    val roomDir: File,
    val layoutFile: File,
    val hashesFile: File,
    val configDir: File,
    val stateDir: File
)

sealed interface RoomLoadOutcome {
    data class Loaded(
        val room: ComponentRoom,
        val layout: ComponentLayoutDescriptor
    ) : RoomLoadOutcome

    data class RejectedMissingLayout(
        val componentId: String,
        val displayName: String,
        val message: String
    ) : RoomLoadOutcome

    data class RejectedInvalidLayout(
        val componentId: String,
        val displayName: String,
        val message: String
    ) : RoomLoadOutcome

    data class RejectedHashMismatch(
        val componentId: String,
        val fileName: String,
        val expectedSha256: String,
        val actualSha256: String,
        val message: String
    ) : RoomLoadOutcome
}

data class RoomScanSummary(
    val allocatedRooms: List<ComponentRoom> = emptyList(),
    val loadedLayouts: List<ComponentLayoutDescriptor> = emptyList(),
    val rejectedNotices: List<String> = emptyList(),
    val hashMismatchNotices: List<String> = emptyList()
) {
    val primaryLayout: ComponentLayoutDescriptor?
        get() = loadedLayouts.firstOrNull()

    val hasLoadedComponent: Boolean
        get() = loadedLayouts.isNotEmpty()

    val aicpLayout: ComponentLayoutDescriptor?
        get() = loadedLayouts.firstOrNull { it.componentId.equals("aicp", ignoreCase = true) }

    val isAicpLoaded: Boolean
        get() = aicpLayout != null
}

/**
 * Allocates sandbox-isolated component "rooms" (`files/rooms/<id>/`) where each component
 * places or generates its self-describing `layout.json` and checksum files.
 * Components lacking a valid `layout.json` are strictly refused from loading.
 */
class ComponentRoomManager(
    private val pathProvider: StoragePathProvider
) {
    fun allocateRoom(componentId: String): ComponentRoom {
        val roomDir = pathProvider.componentRoomDir(componentId)
        val layoutFile = pathProvider.componentRoomLayoutFile(componentId)
        val hashesFile = pathProvider.componentRoomHashesFile(componentId)
        val configDir = pathProvider.componentRoomConfigDir(componentId)
        val stateDir = pathProvider.componentRoomStateDir(componentId)
        return ComponentRoom(
            componentId = componentId,
            roomDir = roomDir,
            layoutFile = layoutFile,
            hashesFile = hashesFile,
            configDir = configDir,
            stateDir = stateDir
        )
    }

    fun findLayoutFileInSourceDir(sourceDir: File): File? {
        if (!sourceDir.isDirectory) return null
        val direct = File(sourceDir, StoragePathProvider.ROOM_LAYOUT_FILE)
        if (direct.isFile && direct.length() > 0L) return direct
        sourceDir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val nested = File(child, StoragePathProvider.ROOM_LAYOUT_FILE)
                if (nested.isFile && nested.length() > 0L) return nested
            }
        }
        return null
    }

    /**
     * Provisions a component archive/directory into its dedicated room.
     * Strictly blocks loading if `layout.json` is absent or invalid (including `latest` version).
     */
    fun provisionFromDirectory(
        componentId: String,
        displayName: String,
        sourceDir: File,
        verifyHashes: Boolean = true
    ): RoomLoadOutcome {
        val sourceLayout = findLayoutFileInSourceDir(sourceDir)
            ?: return RoomLoadOutcome.RejectedMissingLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件「$displayName」缺少自描述布局声明文件 (${StoragePathProvider.ROOM_LAYOUT_FILE})，已严禁加载"
            )
        val raw = runCatching { sourceLayout.readText(StandardCharsets.UTF_8) }.getOrElse { t ->
            AppLogger.w(TAG, "Failed reading layout file in $componentId", t)
            return RoomLoadOutcome.RejectedInvalidLayout(
                componentId = componentId,
                displayName = displayName,
                message = "读取组件「$displayName」布局文件失败: ${t.message}"
            )
        }
        val parsed = ComponentLayoutParser.parse(raw).getOrElse { err ->
            return RoomLoadOutcome.RejectedInvalidLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件「$displayName」布局声明非法（禁止加载）: ${err.message}"
            )
        }

        val room = allocateRoom(componentId)
        writeFileAtomic(room.layoutFile, raw)
        writeCombinedHashesFile(room, parsed)
        if (verifyHashes) {
            verifyComponentSpecsOnDisk(parsed)?.let { mismatch ->
                return mismatch
            }
        }
        return RoomLoadOutcome.Loaded(room = room, layout = parsed)
    }

    /**
     * Generates/materializes a room's `layout.json` when a native self-describing generator
     * (such as `libaicr.so layout --json --out ...`) produces it inside the allocated room,
     * and validates the result strictly before allowing load.
     */
    fun materializeIntoRoom(
        componentId: String,
        displayName: String,
        generator: (ComponentRoom) -> Result<String>,
        verifyHashes: Boolean = true
    ): RoomLoadOutcome {
        val cleanId = StoragePathProvider.sanitizePathSegment(componentId, "")
        val preExistingLayout = if (cleanId.isNotEmpty()) {
            val existing = File(File(pathProvider.roomsRoot, cleanId), StoragePathProvider.ROOM_LAYOUT_FILE)
            existing.isFile && existing.length() > 0L
        } else {
            false
        }
        val room = allocateRoom(componentId)
        val generated = generator(room).getOrElse { t ->
            rollbackUncommittedRoom(room, preExistingLayout)
            return RoomLoadOutcome.RejectedMissingLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件「$displayName」未生成布局声明文件 (${StoragePathProvider.ROOM_LAYOUT_FILE})，已严禁加载: ${t.message}"
            )
        }
        val parsed = ComponentLayoutParser.parse(generated).getOrElse { err ->
            rollbackUncommittedRoom(room, preExistingLayout)
            return RoomLoadOutcome.RejectedInvalidLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件「$displayName」布局声明无效，已严禁加载: ${err.message}"
            )
        }
        if (!room.layoutFile.isFile || room.layoutFile.length() == 0L) {
            writeFileAtomic(room.layoutFile, generated)
        }
        writeCombinedHashesFile(room, parsed)
        if (verifyHashes) {
            verifyComponentSpecsOnDisk(parsed)?.let { mismatch ->
                rollbackUncommittedRoom(room, preExistingLayout)
                return mismatch
            }
        }
        return RoomLoadOutcome.Loaded(room = room, layout = parsed)
    }

    /**
     * Removes strictly empty skeleton directories under `files/rooms/` (containing zero files,
     * such as leftover `config/`/`state/` folders from interrupted allocation or older builds),
     * while preserving any room that contains files so missing/corrupt `layout.json` checks stay strict.
     */
    fun pruneEmptySkeletonRooms(): List<String> {
        val removed = mutableListOf<String>()
        val root = pathProvider.roomsRoot
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (dir in dirs) {
            val hasAnyFile = dir.walkTopDown().any { it.isFile }
            if (!hasAnyFile) {
                val deleted = runCatching { dir.deleteRecursively() }.onFailure { t ->
                    AppLogger.w(TAG, "Failed pruning empty skeleton room ${dir.name}", t)
                }.getOrDefault(false)
                if (deleted) {
                    removed.add(dir.name)
                    AppLogger.i(TAG, "Pruned empty skeleton component room", "roomId" to dir.name)
                }
            }
        }
        return removed
    }

    private fun rollbackUncommittedRoom(room: ComponentRoom, preExistingLayout: Boolean) {
        if (preExistingLayout) return
        runCatching {
            if (room.roomDir.exists() && !room.roomDir.deleteRecursively()) {
                AppLogger.w(TAG, "Failed rolling back uncommitted room dir ${room.componentId}")
            }
        }.onFailure { t ->
            AppLogger.w(TAG, "Error rolling back uncommitted room dir ${room.componentId}", t)
        }
    }

    /** Loads and validates an already-allocated component room. */
    fun loadRoom(
        componentId: String,
        displayName: String = componentId,
        verifyHashes: Boolean = true
    ): RoomLoadOutcome {
        val room = allocateRoom(componentId)
        if (!room.layoutFile.isFile || room.layoutFile.length() == 0L) {
            return RoomLoadOutcome.RejectedMissingLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件房间 [$componentId] 缺少布局声明文件 (${StoragePathProvider.ROOM_LAYOUT_FILE})，已严禁加载"
            )
        }
        val raw = runCatching { room.layoutFile.readText(StandardCharsets.UTF_8) }.getOrElse { t ->
            AppLogger.w(TAG, "Failed reading room layout for $componentId", t)
            return RoomLoadOutcome.RejectedInvalidLayout(
                componentId = componentId,
                displayName = displayName,
                message = "读取组件房间 [$componentId] 布局文件失败: ${t.message}"
            )
        }
        val parsed = ComponentLayoutParser.parse(raw).getOrElse { err ->
            return RoomLoadOutcome.RejectedInvalidLayout(
                componentId = componentId,
                displayName = displayName,
                message = "组件房间 [$componentId] 布局声明无效: ${err.message}"
            )
        }
        writeCombinedHashesFile(room, parsed)
        if (verifyHashes) {
            verifyComponentSpecsOnDisk(parsed)?.let { mismatch ->
                return mismatch
            }
        }
        return RoomLoadOutcome.Loaded(room = room, layout = parsed)
    }

    /**
     * Scans existing sandbox rooms plus any installed component folders under `Mods/aicp`
     * so components without valid `layout.json` are explicitly blocked and reported.
     */
    fun scanAllRooms(verifyHashes: Boolean = true): RoomScanSummary {
        val rooms = mutableListOf<ComponentRoom>()
        val layouts = mutableListOf<ComponentLayoutDescriptor>()
        val rejected = mutableListOf<String>()
        val hashMismatches = mutableListOf<String>()

        val root = pathProvider.roomsRoot
        val existingRoomDirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (dir in existingRoomDirs) {
            val id = dir.name
            when (val outcome = loadRoom(id, id, verifyHashes = verifyHashes)) {
                is RoomLoadOutcome.Loaded -> {
                    rooms.add(outcome.room)
                    layouts.add(outcome.layout)
                }
                is RoomLoadOutcome.RejectedMissingLayout -> rejected.add(outcome.message)
                is RoomLoadOutcome.RejectedInvalidLayout -> rejected.add(outcome.message)
                is RoomLoadOutcome.RejectedHashMismatch -> {
                    rejected.add(outcome.message)
                    hashMismatches.add(outcome.message)
                }
            }
        }

        // Also enforce layout requirement for any external package placed under Mods/aicp/<id>.
        val aicpModsDir = File(pathProvider.modsDir, "aicp")
        if (aicpModsDir.isDirectory) {
            aicpModsDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { modDir ->
                val alreadyLoaded = layouts.any { it.componentId.equals(modDir.name, ignoreCase = true) }
                if (!alreadyLoaded) {
                    when (val res = provisionFromDirectory(modDir.name, modDir.name, modDir, verifyHashes = verifyHashes)) {
                        is RoomLoadOutcome.Loaded -> {
                            if (rooms.none { it.componentId == res.room.componentId }) rooms.add(res.room)
                            layouts.add(res.layout)
                        }
                        is RoomLoadOutcome.RejectedMissingLayout -> rejected.add(res.message)
                        is RoomLoadOutcome.RejectedInvalidLayout -> rejected.add(res.message)
                        is RoomLoadOutcome.RejectedHashMismatch -> {
                            rejected.add(res.message)
                            hashMismatches.add(res.message)
                        }
                    }
                }
            }
        }

        return RoomScanSummary(
            allocatedRooms = rooms,
            loadedLayouts = layouts,
            rejectedNotices = rejected.distinct(),
            hashMismatchNotices = hashMismatches.distinct()
        )
    }

    fun collectExpectedFileHashes(layout: ComponentLayoutDescriptor): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        layout.components.forEach { spec ->
            spec.expectedFileHashes.forEach { (rel, sha) ->
                val targetDir = resolveComponentSubdir(spec.targetSubdir.ifBlank { spec.id })
                if (targetDir != null && targetDir.isDirectory) {
                    out["${spec.id}:$rel"] = sha
                }
            }
        }
        return out
    }

    /**
     * Checks on-disk presence for every component declared in [layout] so Home UI reflects
     * real disk readiness rather than static `layout.json` strings alone.
     */
    fun evaluateComponentDiskReadiness(layout: ComponentLayoutDescriptor): Map<String, Boolean> {
        val readiness = LinkedHashMap<String, Boolean>()
        for (spec in layout.components) {
            val idLower = spec.id.trim().lowercase()
            if (idLower == "aicp") {
                readiness[spec.id] = pathProvider.resolveAicrBinary() != null
                continue
            }
            val targetDir = resolveComponentSubdir(spec.targetSubdir.ifBlank { spec.id })
            if (targetDir == null || !targetDir.isDirectory) {
                readiness[spec.id] = false
                continue
            }
            val expectedRelPaths = buildList {
                addAll(spec.expectedOutputs)
                addAll(spec.expectedFileHashes.keys)
            }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

            val present = when {
                expectedRelPaths.isNotEmpty() -> expectedRelPaths.all { rel ->
                    resolveSafeRelativeFile(targetDir, rel) != null
                }
                idLower == "bionic_wine" || idLower == "wine" ->
                    File(targetDir, "bin/wine").isFile && File(targetDir, "bin/wineserver").isFile
                else -> !targetDir.listFiles().isNullOrEmpty()
            }
            readiness[spec.id] = present
        }
        return readiness
    }

    fun verifyComponentSpecsOnDisk(layout: ComponentLayoutDescriptor): RoomLoadOutcome.RejectedHashMismatch? {
        for (spec in layout.components) {
            if (spec.expectedFileHashes.isEmpty()) continue
            val targetDir = resolveComponentSubdir(spec.targetSubdir.ifBlank { spec.id }) ?: continue
            if (!targetDir.isDirectory) continue
            for ((rel, expectedSha) in spec.expectedFileHashes) {
                val targetFile = resolveSafeRelativeFile(targetDir, rel)
                if (targetFile == null || !targetFile.isFile) {
                    return RoomLoadOutcome.RejectedHashMismatch(
                        componentId = spec.id,
                        fileName = rel,
                        expectedSha256 = expectedSha,
                        actualSha256 = "",
                        message = "组件 ${spec.displayName} 缺失文件 $rel，已阻止启动，请在「下载」页卸载并重新安装该组件"
                    )
                }
                val actual = runCatching { CoreComponentManager.sha256Hex(targetFile) }.getOrNull().orEmpty()
                if (!actual.equals(expectedSha, ignoreCase = true)) {
                    return RoomLoadOutcome.RejectedHashMismatch(
                        componentId = spec.id,
                        fileName = rel,
                        expectedSha256 = expectedSha,
                        actualSha256 = actual,
                        message = "组件 ${spec.displayName} ($rel) 哈希校验不匹配，已阻止启动，请在「下载」页卸载并重新安装该组件"
                    )
                }
            }
        }
        return null
    }

    private fun resolveComponentSubdir(subdir: String): File? {
        return when (subdir.trim().lowercase()) {
            "box64" -> pathProvider.box64Dir
            "dxvk" -> pathProvider.dxvkDir
            "bionic_wine", "wine" -> when {
                File(pathProvider.bionicWineDir, "bin/wine").isFile -> pathProvider.bionicWineDir
                File(pathProvider.depsWineDir, "bin/wine").isFile -> pathProvider.depsWineDir
                else -> pathProvider.bionicWineDir
            }
            "dac_layer" -> pathProvider.dacLayerDir
            else -> File(pathProvider.depsDir, subdir).takeIf { subdir.isNotBlank() }
        }
    }

    private fun resolveSafeRelativeFile(root: File, relPath: String): File? {
        val clean = relPath.replace('\\', '/').trimStart('/')
        if (clean.isEmpty() || clean.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            return null
        }
        val rootCanonical = root.canonicalFile
        val candidate = File(rootCanonical, clean).canonicalFile
        if (!candidate.path.startsWith(rootCanonical.path + File.separator)) return null
        if (candidate.isFile) return candidate
        // Case-insensitive / single-level fallback by basename for unpacked archives
        val targetName = File(clean).name
        return rootCanonical.walkTopDown()
            .maxDepth(3)
            .firstOrNull { it.isFile && it.name.equals(targetName, ignoreCase = true) }
    }

    private fun writeCombinedHashesFile(room: ComponentRoom, layout: ComponentLayoutDescriptor) {
        val hashesObj = JSONObject()
        val scoped = collectExpectedFileHashes(layout)
        if (scoped.isEmpty()) return
        scoped.forEach { (k, v) -> hashesObj.put(k, v) }
        val doc = JSONObject().apply {
            put("version", layout.version)
            put("hashes", hashesObj)
        }
        writeFileAtomic(room.hashesFile, doc.toString(2))
    }

    private fun writeFileAtomic(dst: File, content: String) {
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, ".${dst.name}.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(dst)) {
            dst.writeText(content, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    private companion object {
        const val TAG = "AICL_ROOM_MGR"
    }
}
