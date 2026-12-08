package com.mlbb.draftassist

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.util.concurrent.TimeUnit

data class HeroDetection(
    val hero: String,
    val confidence: Double,
    val side: String,
    val team: String,
    val slot: Int,
    val reviewNeeded: Boolean,
    val alternatives: List<String>
)
data class DraftScanResult(val detections: List<HeroDetection>, val supportedHeroes: Int)

object ApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun health(apiBase: String): String {
        val request = Request.Builder().url("$apiBase/health").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return "API returned HTTP ${response.code}"
            val data = JSONObject(response.body?.string().orEmpty())
            if (!data.optBoolean("ok")) return "API health check failed"
            return "Connected: ${data.optInt("heroes")} heroes, " +
                "model ${if (data.optBoolean("win_model")) "ready" else "unavailable"}"
        }
    }

    fun draftAdvice(
        apiBase: String,
        allies: List<String>,
        enemies: List<String>,
        banned: List<String>,
        firstPickSide: String
    ): String {
        val bodyJson = JSONObject()
            .put("allies", JSONArray(allies))
            .put("enemies", JSONArray(enemies))
            .put("banned", JSONArray(banned))
            .put("enemy_items", JSONArray())
            .put("first_pick_side", firstPickSide)

        val request = Request.Builder()
            .url("$apiBase/draft-advice")
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try {
                    JSONObject(raw).optString("detail", raw)
                } catch (_: Exception) {
                    raw
                }
                return "API error ${response.code}: $detail"
            }
            return formatAdvice(JSONObject(raw))
        }
    }

    fun detectDraft(apiBase: String, jpeg: ByteArray): DraftScanResult {
        val payload = JSONObject().put("image_base64", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        val request = Request.Builder()
            .url("$apiBase/detect-draft")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("Detection API ${response.code}: $raw")
            val result = JSONObject(raw)
            val rows = result.optJSONArray("detections") ?: JSONArray()
            val detections = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                HeroDetection(
                    row.getString("hero"),
                    row.optDouble("confidence", 0.0),
                    row.optString("side", "unknown"),
                    row.optString("team", "unknown"),
                    row.optInt("slot", 0),
                    row.optBoolean("review_needed", false),
                    row.optJSONArray("alternatives")?.let { choices ->
                        (0 until choices.length()).map { choices.getString(it) }
                    } ?: emptyList()
                )
            }
            return DraftScanResult(detections, result.optInt("supported_heroes", 0))
        }
    }

    private fun formatAdvice(obj: JSONObject): String {
        val sb = StringBuilder()
        sb.append("Suggested picks:\n")
        appendRecommendations(sb, obj.optJSONArray("pick_recommendations"))
        sb.append("\nSuggested bans:\n")
        appendRecommendations(sb, obj.optJSONArray("ban_recommendations"))

        sb.append("\nSynergy:\n")
        appendChips(sb, obj.optJSONArray("synergy_chips"))
        sb.append("\nCounters:\n")
        appendChips(sb, obj.optJSONArray("counter_chips"))

        val win = obj.optDouble("win_probability", Double.NaN)
        if (!win.isNaN()) {
            sb.append("\nExperimental win estimate: ")
                .append(String.format("%.1f%%", win * 100.0)).append('\n')
        }

        val item = obj.optJSONObject("suggested_item")
        if (item != null) {
            sb.append("\nSuggested item: ")
                .append(item.optString("recommended_item"))
                .append(" (")
                .append(item.optString("priority"))
                .append(")\n")
                .append(item.optString("reason"))
                .append('\n')
        }

        val contribs = obj.optJSONArray("hero_contributions")
        if (contribs != null && contribs.length() > 0) {
            sb.append("\nHero contributions:\n")
            for (i in 0 until minOf(contribs.length(), 10)) {
                val c = contribs.getJSONObject(i)
                val low = if (c.optBoolean("low_confidence")) " [limited data]" else ""
                sb.append("- ")
                    .append(c.optString("side"))
                    .append(' ')
                    .append(c.optString("hero"))
                    .append(": ")
                    .append(String.format("%+.3f", c.optDouble("contribution")))
                    .append(low)
                    .append('\n')
            }
        }
        sb.append("\nSource: ").append(obj.optString("scoring_source", "?"))
        sb.append("\n").append(obj.optString("disclaimer", ""))
        return sb.toString().trim()
    }

    private fun appendChips(sb: StringBuilder, arr: JSONArray?) {
        if (arr == null || arr.length() == 0) {
            sb.append("- (none)\n")
            return
        }
        for (i in 0 until minOf(arr.length(), 8)) {
            val chip = arr.getJSONObject(i)
            val limited = if (chip.optBoolean("low_confidence")) " [limited data]" else ""
            sb.append("- ").append(chip.optString("text")).append(limited).append('\n')
        }
    }

    private fun appendRecommendations(sb: StringBuilder, arr: JSONArray?) {
        if (arr == null || arr.length() == 0) {
            sb.append("- (none)\n")
            return
        }
        for (i in 0 until minOf(arr.length(), 5)) {
            val rec = arr.getJSONObject(i)
            sb.append("- ").append(rec.optString("hero"))
            val role = rec.optString("role")
            if (role.isNotBlank()) sb.append(" (").append(role).append(')')
            val reason = rec.optString("reason")
            if (reason.isNotBlank()) sb.append(": ").append(reason)
            sb.append('\n')
        }
    }
}
