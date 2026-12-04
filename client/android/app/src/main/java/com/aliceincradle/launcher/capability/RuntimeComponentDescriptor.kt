package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.data.SafeProbeIo
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One hot-updatable component declared by the external components manifest. */
data class RuntimeComponentDescriptor(
    val id: String,
    val version: String,
    val downloadUrl: String,
    val sha256: String,
    val enabled: Boolean = true,
    val displayName: String = id,
    val description: String = "",
    val sizeBytes: Long = 0L,
    /** Optional hex prefix the payload must start with (magic number). */
    val magicHex: String = ""
)

data class ComponentManifest(
    val components: List<RuntimeComponentDescriptor>,
    val skippedEntries: Int
)

/**
 * Parses `components_manifest.json` (`{"components":[...]}`) or a bare array, tolerating the
 * extension living inside `catalog.json` under the `components` key. Invalid entries are skipped.
 */
object ComponentManifestParser {
    private const val TAG = "ComponentManifestParser"
    private val ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val HEX_REGEX = Regex("^([0-9a-f]{2}){1,16}$")

    fun parse(json: String): Result<ComponentManifest> {
        return try {
            val trimmed = json.trim()
            val array = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> JSONObject(trimmed).optJSONArray("components") ?: JSONArray()
            }
            val parsed = ArrayList<RuntimeComponentDescriptor>()
            val seen = HashSet<String>()
            var skipped = 0
            for (i in 0 until array.length()) {
                val descriptor = array.optJSONObject(i)?.let { toDescriptor(it) }
                if (descriptor == null || !seen.add(descriptor.id)) {
                    skipped++
                } else {
                    parsed.add(descriptor)
                }
            }
            Result.success(ComponentManifest(parsed, skipped))
        } catch (e: JSONException) {
            SafeProbeIo.warn(TAG, "Malformed components manifest", e)
            Result.failure(e)
        }
    }

    private fun toDescriptor(obj: JSONObject): RuntimeComponentDescriptor? {
        val id = obj.optString("id").trim()
        val rawVersion = obj.optString("version").trim()
        val url = obj.optString("downloadUrl").trim()
        val sha = obj.optString("sha256").trim().lowercase(Locale.ROOT)
        val magic = obj.optString("magic").trim().lowercase(Locale.ROOT)
        if (!ID_REGEX.matches(id) || id == "." || id == "..") return null
        if (rawVersion.equals("latest", ignoreCase = true)) return null
        if (!url.startsWith("https://", ignoreCase = true)) return null
        if (!SHA256_REGEX.matches(sha)) return null
        if (magic.isNotEmpty() && !HEX_REGEX.matches(magic)) return null
        return RuntimeComponentDescriptor(
            id = id,
            version = rawVersion.ifEmpty { "0" },
            downloadUrl = url,
            sha256 = sha,
            enabled = obj.optBoolean("enabled", true),
            displayName = obj.optString("name").trim().ifEmpty { id },
            description = obj.optString("description").trim(),
            sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
            magicHex = magic
        )
    }
}
