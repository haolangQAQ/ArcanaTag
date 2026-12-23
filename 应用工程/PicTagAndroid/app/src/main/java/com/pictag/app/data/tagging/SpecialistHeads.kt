package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

data class ActionScore(val probability: Float, val threshold: Float)

internal data class SpecialistResult(
    val rating: Float? = null,
    val actions: Map<String, ActionScore> = emptyMap(),
)

/**
 * Optional frozen-feature probes, bound to the exact encoder rather than its dimensions alone.
 *
 * hotfix.15 (diagnostic report §4.3/§4.5): the bundled app does NOT ship
 * `assets/models/specialist_v1.json` — this probe is an un-delivered reserved capability, so
 * it is explicitly marked unavailable (with a diagnostic log) instead of silently returning null.
 * It becomes active only when a config + weights are delivered under that exact asset path.
 */
internal class SpecialistHeads private constructor(
    private val encoder: String,
    private val rating: Probe?,
    private val actions: Map<String, Probe>,
) {
    private class Probe(json: JSONObject, binary: Boolean) {
        private val bias = json.getDouble("bias").toFloat()
        val threshold = json.getDouble("threshold").toFloat()
        val safety = if (binary) json.getDouble("safetyWeight").toFloat() else 0f
        private val weights = json.getJSONArray("weights").let { values ->
            require(values.length() == 1792)
            FloatArray(1792) { values.getDouble(it).toFloat() }
        }
        init {
            require(weights.all(Float::isFinite) && bias.isFinite() && safety.isFinite())
            require(threshold in 0.10f..0.95f)
            if (binary) require(threshold == BinaryRating.THRESHOLD)
        }
        fun predict(x: FloatArray, logit: Double): Float {
            var z = bias.toDouble() + safety * logit
            for (i in weights.indices) z += weights[i].toDouble() * x[i]
            return (1.0 / (1.0 + exp(-z))).toFloat()
        }
    }

    fun coversAction(sha: String, id: String) = sha == encoder && id in actions

    fun supportsRating(sha: String) = encoder == sha && rating != null

    fun predict(sha: String, semantic: FloatArray, visual: FloatArray, safety: Float?): SpecialistResult {
        if (sha != encoder || semantic.size != 768 || visual.size != 1024) return SpecialistResult()
        val x = FloatArray(1792)
        fun normalize(input: FloatArray, start: Int): Boolean {
            val norm = sqrt(input.sumOf { it.toDouble() * it })
            if (!norm.isFinite() || norm <= 1e-9) return false
            for (i in input.indices) x[start + i] = (input[i] / norm).toFloat()
            return true
        }
        if (!normalize(semantic, 0) || !normalize(visual, 768)) return SpecialistResult()
        val p = safety?.takeIf { it.isFinite() }?.toDouble()?.coerceIn(1e-5, 1.0 - 1e-5)
        val risk = rating?.takeIf { p != null || it.safety == 0f }?.predict(x,
            if (p == null) 0.0 else ln(p / (1 - p)))
        return SpecialistResult(risk, actions.mapValues { (_, probe) ->
            ActionScore(probe.predict(x, 0.0), probe.threshold)
        })
    }

    companion object {
        private val licenses = setOf("MIT", "Apache-2.0")
        internal fun parse(obj: JSONObject, allowed: Set<String>): SpecialistHeads {
            require(obj.getInt("version") == 1 && obj.getString("license") in licenses)
            val encoder = obj.getString("encoderSha256")
            require(encoder.matches(Regex("[0-9a-f]{64}")))
            val sources = obj.getJSONArray("sources")
            require(sources.length() > 0)
            for (i in 0 until sources.length()) {
                val source = sources.getJSONObject(i)
                require(source.getString("license") in licenses && source.getString("id").isNotBlank())
                require(source.getString("sha256").matches(Regex("[0-9a-f]{64}")))
            }
            val rating = obj.optJSONObject("rating")?.let { Probe(it, true) }
            val rows = obj.optJSONObject("actions") ?: JSONObject()
            require(rows.length() == 0 || rows.length() in 16..32)
            require(rating != null || rows.length() > 0)
            val actions = rows.keys().asSequence().associateWith { id ->
                require(id in allowed)
                Probe(rows.getJSONObject(id), false)
            }
            return SpecialistHeads(encoder, rating, actions)
        }

        private const val ASSET_SPECIALIST = "models/specialist_v1.json"

        fun load(context: Context): SpecialistHeads? = try {
            fun json(name: String) = context.assets.open(name).bufferedReader().use { JSONObject(it.readText()) }
            val obj = json(ASSET_SPECIALIST)
            val allowed = TagCatalog.load(context).defs.filter {
                it.tagType == "general" && it.id !in setOf("general", "sensitive", "questionable", "explicit")
            }.mapTo(HashSet()) { it.id }
            parse(obj, allowed).also {
                AppLogger.i("SpecialistHeads", "event=loaded asset=$ASSET_SPECIALIST")
            }
        } catch (_: java.io.FileNotFoundException) {
            if (missingLogged.compareAndSet(false, true)) {
                AppLogger.i("SpecialistHeads", "event=unavailable reason=asset_missing asset=$ASSET_SPECIALIST")
            }
            null
        } catch (invalid: Exception) {
            android.util.Log.w("ArcanaTag", "已跳过不兼容的专项分类头", invalid)
            AppLogger.w("SpecialistHeads", "event=unavailable reason=invalid asset=$ASSET_SPECIALIST type=${invalid.javaClass.simpleName}")
            null
        }

        private val missingLogged = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Short availability label for the in-app diagnostics report. */
        fun statusLabel(context: Context): String =
            if (load(context) != null) "已加载" else "未启用（未随包提供 $ASSET_SPECIALIST）"
    }
}
