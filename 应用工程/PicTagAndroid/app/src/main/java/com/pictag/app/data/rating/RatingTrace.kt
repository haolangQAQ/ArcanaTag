package com.pictag.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * hotfix.15: structured R18 rating trace (diagnostic report §4.4 R1 / stage 4).
 *
 * Local-only JSONL under app-private storage (`filesDir/logs/rating-trace.jsonl`), opt-in
 * and user-exportable/clearable. It records only model scores and routing fields — never
 * filenames, paths, URIs, thumbnails or pixels.
 */
internal object RatingTrace {
    private const val MAX_LINES = 4000
    private const val MAX_BYTES = 1_500_000L
    private const val PREFS = "tag_diagnostics"
    private const val KEY_ENABLED = "rating_trace_enabled"

    @Volatile private var context: Context? = null
    @Volatile var enabled = false
        private set
    private val lock = Any()

    @Synchronized
    fun bind(app: Context) {
        if (context != null) return
        context = app.applicationContext
        enabled = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    }

    @Synchronized
    fun configure(app: Context, on: Boolean) {
        bind(app)
        enabled = on
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
        if (!on) clear(app)
    }

    fun record(
        domain: RoutedRating.Domain,
        subject: RoutedRating.Domain,
        real: Float?,
        wd: FloatArray,
        safety: Float?,
        anime: Float?,
        s36: Float?,
        explicit: Float?,
        explicitSource: String,
        score: Float?,
        conflict: Boolean,
        missing: List<String>,
        traceId: String? = null,
        frameMs: Long? = null,
        cropId: String? = null,
        threshold: Float? = null,
        evidence: RatingEvidence? = null,
        decision: RatingDecision? = null,
        coverage: JSONObject? = null,
    ) {
        if (!enabled) return
        val app = context ?: return
        val entry = JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("traceId", traceId ?: java.util.UUID.randomUUID().toString())
            .put("frameMs", frameMs)
            .put("cropId", cropId)
            .put("strategyVersion", decision?.strategyVersion ?: RatingDecision.STRATEGY_VERSION)
            .put("domain", domain.name)
            .put("subject", subject.name)
            .put("real", real?.toDouble())
            .put("wd", JSONArray().apply { wd.forEach { put(it.toDouble()) } })
            .put("safety", safety?.toDouble())
            .put("anime", anime?.toDouble())
            .put("s36", s36?.toDouble())
            .put("explicit", explicit?.toDouble())
            .put("explicitSource", explicitSource)
            .put("wdExplicitRaw", evidence?.wdExplicitRaw?.toDouble())
            .put("score", score?.toDouble())
            .put("threshold", (threshold ?: evidence?.threshold)?.toDouble())
            .put("review", decision?.review ?: (score == null))
            .put("reviewReason", decision?.reason)
            .put("conflict", conflict)
            .put("missing", JSONArray(missing))
        evidence?.let { ev ->
            entry.put("evidence", ev.toJson())
            entry.put("tagGroups", JSONObject().apply {
                R18TagEvidence.groups(ev.tagEvidence).forEach { (k, v) -> put(k, v.toDouble()) }
            })
        }
        coverage?.let { entry.put("coverage", it) }
        synchronized(lock) {
            runCatching {
                val file = traceFile(app)
                file.parentFile?.mkdirs()
                file.appendText(entry.toString() + "\n")
                if (file.length() > MAX_BYTES) {
                    val lines = file.readLines()
                    file.writeText(lines.takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    fun recordPanelReview(
        traceId: String?,
        frameMs: Long?,
        cropId: String?,
        panels: List<Float>,
        finalScore: Float?,
        threshold: Float?,
    ) {
        if (!enabled || panels.isEmpty()) return
        val app = context ?: return
        val entry = JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("kind", "panel_review")
            .put("traceId", traceId ?: "")
            .put("frameMs", frameMs)
            .put("cropId", cropId ?: "full")
            .put("panels", JSONArray().apply { panels.forEach { put(it.toDouble()) } })
            .put("finalScore", finalScore?.toDouble())
            .put("threshold", threshold?.toDouble())
        synchronized(lock) {
            runCatching {
                val file = traceFile(app)
                file.parentFile?.mkdirs()
                file.appendText(entry.toString() + "\n")
            }
        }
    }

    fun recordCoverage(traceId: String?, coverage: JSONObject) {
        if (!enabled) return
        val app = context ?: return
        val entry = JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("kind", "coverage")
            .put("traceId", traceId ?: "")
            .put("coverage", coverage)
        synchronized(lock) {
            runCatching {
                val file = traceFile(app)
                file.parentFile?.mkdirs()
                file.appendText(entry.toString() + "\n")
            }
        }
    }

    fun exportFile(app: Context): File? = traceFile(app).takeIf { it.isFile && it.length() > 0 }

    fun clear(app: Context) {
        synchronized(lock) { runCatching { traceFile(app).delete() } }
    }

    private fun traceFile(app: Context) = File(app.filesDir, "logs/rating-trace.jsonl")
}
