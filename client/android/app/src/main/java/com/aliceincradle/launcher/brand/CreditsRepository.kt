package com.aliceincradle.launcher.brand

import android.content.Context
import androidx.annotation.RawRes
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

data class CreditEntry(val name: String, val url: String?)
data class CreditSection(val title: String, val entries: List<CreditEntry>)

/** Structured, data-driven contributor credits; contributors can be added without touching UI code. */
object CreditsRepository {
    private const val TAG = "CreditsRepository"
    const val OVERRIDE_FILE_NAME = "credits.json"

    fun parse(json: String): List<CreditSection> {
        return try {
            val sections = JSONObject(json).optJSONArray("sections") ?: return emptyList()
            buildList {
                for (i in 0 until sections.length()) {
                    val section = sections.optJSONObject(i) ?: continue
                    val title = section.optString("title").trim()
                    val entriesJson = section.optJSONArray("entries") ?: continue
                    val entries = buildList {
                        for (j in 0 until entriesJson.length()) {
                            val entry = entriesJson.optJSONObject(j) ?: continue
                            val name = entry.optString("name").trim()
                            if (name.isEmpty()) continue
                            val url = entry.optString("url").trim().takeIf { it.startsWith("https://") }
                            add(CreditEntry(name, url))
                        }
                    }
                    if (title.isNotEmpty() && entries.isNotEmpty()) add(CreditSection(title, entries))
                }
            }
        } catch (e: JSONException) {
            SafeProbeIo.warn(TAG, "Malformed credits manifest", e)
            emptyList()
        }
    }

    /** External override under `filesDir/brand/` wins; falls back to the bundled raw resource. */
    fun load(context: Context, @RawRes rawRes: Int = R.raw.credits): List<CreditSection> {
        val app = context.applicationContext
        try {
            val override = File(File(app.filesDir, BrandAssetProvider.BRAND_DIR), OVERRIDE_FILE_NAME)
            if (override.isFile) {
                val parsed = parse(override.readText(Charsets.UTF_8))
                if (parsed.isNotEmpty()) return parsed
            }
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed reading credits override", e)
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied reading credits override", e)
        }
        return try {
            app.resources.openRawResource(rawRes).use { parse(it.readBytes().toString(Charsets.UTF_8)) }
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed reading bundled credits", e)
            emptyList()
        } catch (e: android.content.res.Resources.NotFoundException) {
            SafeProbeIo.warn(TAG, "Bundled credits missing", e)
            emptyList()
        }
    }
}
