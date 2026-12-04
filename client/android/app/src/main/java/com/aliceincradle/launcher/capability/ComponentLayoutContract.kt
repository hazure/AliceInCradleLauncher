package com.aliceincradle.launcher.capability

import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Self-describing component layout & settings declaration contract emitted by components
 * into their isolated room (`rooms/<id>/layout.json`) and rendered dynamically by AICL.
 */
enum class ComponentLayerRole(val wireKey: String, val label: String) {
    VISUAL_HOST("visual_host_ui_and_display", "可视化宿主界面与显示层"),
    NON_VISUAL_ENGINE("non_visual_engine", "不可视化引擎"),
    NON_VISUAL_RUNTIME("non_visual_runtime", "不可视化运行时"),
    NON_VISUAL_TRANSLATOR("non_visual_translator", "不可视化转译器"),
    NON_VISUAL_GRAPHICS("non_visual_graphics_layer", "不可视化图形层"),
    DISPLAY_BRIDGE("display_bridge_layer", "显示与输入桥接层"),
    UNKNOWN("unknown", "未分类组件");

    companion object {
        fun fromRaw(raw: String?): ComponentLayerRole {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return UNKNOWN
            return entries.firstOrNull { it.wireKey.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true) }
                ?: UNKNOWN
        }
    }
}

data class LayoutLayerBoundary(
    val visualHostRole: String = ComponentLayerRole.VISUAL_HOST.wireKey,
    val nonVisualCapabilities: List<String> = emptyList()
)

data class LayoutDependencySpec(
    val id: String,
    val displayName: String,
    val version: String,
    val role: String = ComponentLayerRole.NON_VISUAL_RUNTIME.wireKey,
    val targetSubdir: String = "",
    val required: Boolean = false
)

data class ComponentLayoutDescriptor(
    val schemaVersion: Int,
    val componentId: String,
    val displayName: String,
    val version: String,
    val buildNumber: String,
    val translator: String,
    val hashPolicy: LayoutHashPolicy,
    val components: List<LayoutComponentSpec>,
    val home: LayoutHomeSection,
    val settings: LayoutSettingsSection,
    val componentRole: String = ComponentLayerRole.NON_VISUAL_ENGINE.wireKey,
    val layerBoundary: LayoutLayerBoundary? = null,
    val dependencies: List<LayoutDependencySpec> = emptyList(),
    val packageMode: String = "unified_bundle"
)

data class LayoutHashPolicy(
    val verifyOnLaunch: Boolean = true,
    val requireLayoutFile: Boolean = true,
    val onMismatch: String = "block_and_prompt_reinstall",
    val mismatchTitle: String = "组件哈希校验失败",
    val mismatchMessage: String = "检测到组件文件摘要不匹配，已阻止启动，请在「下载」页卸载并重新安装对应组件。"
)

data class LayoutComponentSpec(
    val id: String,
    val displayName: String,
    val version: String,
    val targetSubdir: String = "",
    val expectedOutputs: List<String> = emptyList(),
    val expectedFileHashes: Map<String, String> = emptyMap(),
    val role: String = ""
)

data class LayoutHomeSection(
    val title: String,
    val subtitle: String,
    val statusFields: List<LayoutStatusField>,
    val guidance: LayoutGuidance,
    val actions: List<LayoutActionItem>
)

data class LayoutStatusField(
    val key: String,
    val label: String,
    val value: String,
    val icon: String
)

data class LayoutGuidance(
    val incompleteTitle: String,
    val incompleteMessage: String,
    val actionId: String,
    val icon: String
)

data class LayoutActionItem(
    val id: String,
    val icon: String,
    val contentDescription: String,
    val visibleWhen: String = "always",
    val primary: Boolean = false
)

data class LayoutSettingsSection(
    val groups: List<LayoutSettingGroup>
)

data class LayoutSettingGroup(
    val id: String,
    val title: String,
    val icon: String,
    val items: List<LayoutSettingItem>
)

data class LayoutSettingItem(
    val key: String,
    val type: String, // "toggle", "choice", "action"
    val title: String,
    val description: String,
    val icon: String,
    val envKey: String = "",
    val actionId: String = "",
    val defaultValue: String = "",
    val options: List<String> = emptyList()
)

object UiTextSanitizer {
    fun containsEmoji(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val isEmojiBlock =
                (cp in 0x1F300..0x1FAFF) ||
                    (cp in 0x2600..0x27BF) ||
                    cp == 0xFE0F
            if (isEmojiBlock) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun stripEmoji(text: String): String {
        if (!containsEmoji(text)) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val isEmojiBlock =
                (cp in 0x1F300..0x1FAFF) ||
                    (cp in 0x2600..0x27BF) ||
                    cp == 0xFE0F
            if (!isEmojiBlock) {
                sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return sb.toString().trim()
    }
}

object ComponentLayoutParser {
    private val ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun parse(rawJson: String): Result<ComponentLayoutDescriptor> {
        return try {
            val root = JSONObject(rawJson)
            val schemaVersion = root.optInt("schemaVersion", 0)
            if (schemaVersion < 1) {
                return Result.failure(IllegalArgumentException("布局声明 schemaVersion 无效"))
            }
            val componentId = root.optString("componentId", "").trim()
            if (!ID_REGEX.matches(componentId) || componentId == "." || componentId == "..") {
                return Result.failure(IllegalArgumentException("布局声明 componentId 非法: $componentId"))
            }
            val version = root.optString("version", "").trim()
            if (version.isEmpty() || version.equals("latest", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("组件 $componentId 版本号必须为具体版本，严禁使用 latest"))
            }
            val displayName = UiTextSanitizer.stripEmoji(
                root.optString("displayName", componentId).trim().ifEmpty { componentId }
            )
            val buildNumber = root.optString("buildNumber", "").trim()
            val translator = root.optString("translator", "box64").trim().ifEmpty { "box64" }
            val componentRole = UiTextSanitizer.stripEmoji(
                root.optString("componentRole", ComponentLayerRole.NON_VISUAL_ENGINE.wireKey)
                    .trim()
                    .ifEmpty { ComponentLayerRole.NON_VISUAL_ENGINE.wireKey }
            )
            val packageMode = UiTextSanitizer.stripEmoji(
                root.optString("packageMode", "unified_bundle").trim().ifEmpty { "unified_bundle" }
            )
            val boundaryObj = root.optJSONObject("layerBoundary")
            val layerBoundary = if (boundaryObj != null) {
                val capArr = boundaryObj.optJSONArray("nonVisualCapabilities") ?: JSONArray()
                val caps = buildList {
                    for (idx in 0 until capArr.length()) {
                        capArr.optString(idx, "").trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
                LayoutLayerBoundary(
                    visualHostRole = boundaryObj.optString("visualHostRole", ComponentLayerRole.VISUAL_HOST.wireKey)
                        .trim()
                        .ifEmpty { ComponentLayerRole.VISUAL_HOST.wireKey },
                    nonVisualCapabilities = caps
                )
            } else {
                null
            }
            val depsArr = root.optJSONArray("dependencies") ?: JSONArray()
            val dependencies = ArrayList<LayoutDependencySpec>(depsArr.length())
            for (i in 0 until depsArr.length()) {
                val obj = depsArr.optJSONObject(i) ?: continue
                val depId = obj.optString("id", "").trim()
                val depVer = obj.optString("version", "").trim()
                if (depId.isEmpty() || depVer.isEmpty() || depVer.equals("latest", ignoreCase = true)) {
                    return Result.failure(IllegalArgumentException("依赖组件 $depId 版本无效（禁止 latest）"))
                }
                dependencies.add(
                    LayoutDependencySpec(
                        id = depId,
                        displayName = UiTextSanitizer.stripEmoji(obj.optString("displayName", depId).trim().ifEmpty { depId }),
                        version = depVer,
                        role = UiTextSanitizer.stripEmoji(
                            obj.optString("role", ComponentLayerRole.NON_VISUAL_RUNTIME.wireKey).trim()
                                .ifEmpty { ComponentLayerRole.NON_VISUAL_RUNTIME.wireKey }
                        ),
                        targetSubdir = obj.optString("targetSubdir", "").trim(),
                        required = obj.optBoolean("required", false)
                    )
                )
            }

            val hashObj = root.optJSONObject("hashPolicy")
            val hashPolicy = LayoutHashPolicy(
                verifyOnLaunch = hashObj?.optBoolean("verifyOnLaunch", true) ?: true,
                requireLayoutFile = hashObj?.optBoolean("requireLayoutFile", true) ?: true,
                onMismatch = hashObj?.optString("onMismatch", "block_and_prompt_reinstall")
                    ?.ifBlank { "block_and_prompt_reinstall" } ?: "block_and_prompt_reinstall",
                mismatchTitle = UiTextSanitizer.stripEmoji(
                    hashObj?.optString("mismatchTitle", "组件哈希校验失败")
                        ?.ifBlank { "组件哈希校验失败" } ?: "组件哈希校验失败"
                ),
                mismatchMessage = UiTextSanitizer.stripEmoji(
                    hashObj?.optString(
                        "mismatchMessage",
                        "检测到组件文件摘要不匹配，已阻止启动，请在「下载」页卸载并重新安装对应组件。"
                    )?.ifBlank {
                        "检测到组件文件摘要不匹配，已阻止启动，请在「下载」页卸载并重新安装对应组件。"
                    } ?: "检测到组件文件摘要不匹配，已阻止启动，请在「下载」页卸载并重新安装对应组件。"
                )
            )

            val compArray = root.optJSONArray("components") ?: JSONArray()
            val components = ArrayList<LayoutComponentSpec>(compArray.length())
            for (i in 0 until compArray.length()) {
                val obj = compArray.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val ver = obj.optString("version", "").trim()
                if (id.isEmpty() || ver.isEmpty() || ver.equals("latest", ignoreCase = true)) {
                    return Result.failure(IllegalArgumentException("子组件 $id 版本无效（禁止 latest）"))
                }
                val outputsArr = obj.optJSONArray("expectedOutputs") ?: JSONArray()
                val outputs = buildList {
                    for (j in 0 until outputsArr.length()) {
                        outputsArr.optString(j, "").trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
                val hashesObj = obj.optJSONObject("expectedFileHashes")
                val hashes = LinkedHashMap<String, String>()
                if (hashesObj != null) {
                    val keys = hashesObj.keys()
                    while (keys.hasNext()) {
                        val rel = keys.next()
                        val sha = hashesObj.optString(rel, "").trim().lowercase(Locale.ROOT)
                        if (!SHA256_REGEX.matches(sha)) {
                            return Result.failure(IllegalArgumentException("子组件 $id 文件 $rel SHA-256 格式无效"))
                        }
                        hashes[rel] = sha
                    }
                }
                components.add(
                    LayoutComponentSpec(
                        id = id,
                        displayName = UiTextSanitizer.stripEmoji(obj.optString("displayName", id).trim().ifEmpty { id }),
                        version = ver,
                        targetSubdir = obj.optString("targetSubdir", "").trim(),
                        expectedOutputs = outputs,
                        expectedFileHashes = hashes,
                        role = UiTextSanitizer.stripEmoji(obj.optString("role", "").trim())
                    )
                )
            }

            val homeObj = root.optJSONObject("home")
                ?: return Result.failure(IllegalArgumentException("布局声明缺少 home 段"))
            val fieldsArr = homeObj.optJSONArray("statusFields") ?: JSONArray()
            val fields = buildList {
                for (i in 0 until fieldsArr.length()) {
                    val f = fieldsArr.optJSONObject(i) ?: continue
                    val key = f.optString("key", "").trim()
                    if (key.isEmpty()) continue
                    add(
                        LayoutStatusField(
                            key = key,
                            label = UiTextSanitizer.stripEmoji(f.optString("label", key).trim()),
                            value = UiTextSanitizer.stripEmoji(f.optString("value", "").trim()),
                            icon = f.optString("icon", "info").trim()
                        )
                    )
                }
            }
            val guidanceObj = homeObj.optJSONObject("guidance")
            val guidance = LayoutGuidance(
                incompleteTitle = UiTextSanitizer.stripEmoji(
                    guidanceObj?.optString("incompleteTitle", "运行环境组件未就绪").orEmpty().ifBlank { "运行环境组件未就绪" }
                ),
                incompleteMessage = UiTextSanitizer.stripEmoji(
                    guidanceObj?.optString("incompleteMessage", "请前往「下载」页安装或补全组件。").orEmpty()
                        .ifBlank { "请前往「下载」页安装或补全组件。" }
                ),
                actionId = guidanceObj?.optString("actionId", "navigate_download").orEmpty().ifBlank { "navigate_download" },
                icon = guidanceObj?.optString("icon", "download").orEmpty().ifBlank { "download" }
            )
            val actionsArr = homeObj.optJSONArray("actions") ?: JSONArray()
            val actions = buildList {
                for (i in 0 until actionsArr.length()) {
                    val a = actionsArr.optJSONObject(i) ?: continue
                    val id = a.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    add(
                        LayoutActionItem(
                            id = id,
                            icon = a.optString("icon", "info").trim().ifEmpty { "info" },
                            contentDescription = UiTextSanitizer.stripEmoji(
                                a.optString("contentDescription", id).trim().ifEmpty { id }
                            ),
                            visibleWhen = a.optString("visibleWhen", "always").trim().ifEmpty { "always" },
                            primary = a.optBoolean("primary", false)
                        )
                    )
                }
            }
            val home = LayoutHomeSection(
                title = UiTextSanitizer.stripEmoji(homeObj.optString("title", displayName).trim().ifEmpty { displayName }),
                subtitle = UiTextSanitizer.stripEmoji(homeObj.optString("subtitle", "").trim()),
                statusFields = fields,
                guidance = guidance,
                actions = actions
            )

            val settingsObj = root.optJSONObject("settings")
                ?: return Result.failure(IllegalArgumentException("布局声明缺少 settings 段"))
            val groupsArr = settingsObj.optJSONArray("groups") ?: JSONArray()
            val groups = buildList {
                for (i in 0 until groupsArr.length()) {
                    val g = groupsArr.optJSONObject(i) ?: continue
                    val gid = g.optString("id", "").trim()
                    if (gid.isEmpty()) continue
                    val itemsArr = g.optJSONArray("items") ?: JSONArray()
                    val items = buildList {
                        for (j in 0 until itemsArr.length()) {
                            val it = itemsArr.optJSONObject(j) ?: continue
                            val key = it.optString("key", "").trim()
                            val type = it.optString("type", "").trim()
                            if (key.isEmpty() || type !in setOf("toggle", "choice", "action")) continue
                            val optsArr = it.optJSONArray("options") ?: JSONArray()
                            val opts = buildList {
                                for (k in 0 until optsArr.length()) {
                                    optsArr.optString(k, "").trim().takeIf { s -> s.isNotEmpty() }?.let(::add)
                                }
                            }
                            add(
                                LayoutSettingItem(
                                    key = key,
                                    type = type,
                                    title = UiTextSanitizer.stripEmoji(it.optString("title", key).trim()),
                                    description = UiTextSanitizer.stripEmoji(it.optString("description", "").trim()),
                                    icon = it.optString("icon", "tune").trim().ifEmpty { "tune" },
                                    envKey = it.optString("envKey", "").trim(),
                                    actionId = it.optString("actionId", "").trim(),
                                    defaultValue = it.optString("defaultValue", "").trim(),
                                    options = opts
                                )
                            )
                        }
                    }
                    add(
                        LayoutSettingGroup(
                            id = gid,
                            title = UiTextSanitizer.stripEmoji(g.optString("title", gid).trim()),
                            icon = g.optString("icon", "settings").trim().ifEmpty { "settings" },
                            items = items
                        )
                    )
                }
            }

            Result.success(
                ComponentLayoutDescriptor(
                    schemaVersion = schemaVersion,
                    componentId = componentId,
                    displayName = displayName,
                    version = version,
                    buildNumber = buildNumber,
                    translator = translator,
                    hashPolicy = hashPolicy,
                    components = components,
                    home = home,
                    settings = LayoutSettingsSection(groups = groups),
                    componentRole = componentRole,
                    layerBoundary = layerBoundary,
                    dependencies = dependencies,
                    packageMode = packageMode
                )
            )
        } catch (e: JSONException) {
            Result.failure(IllegalArgumentException("布局声明 JSON 格式错误: ${e.message}", e))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
