package com.pictag.app.data

import android.content.Context
import android.util.AtomicFile
import com.pictag.app.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stores imported IDs that the user already queued, including their original recognition settings. */
internal class ImportTaggingJournal(context: Context, private val crypto: CryptoManager) {
    private val root = File(context.noBackupFilesDir, "import_tagging_queue")

    data class Batch(val number: Int, val ids: List<Long>)
    data class Pending(val token: String, val options: TaggingOptions, val paused: Boolean, val batches: List<Batch>)

    fun acknowledge(token: String, batch: Batch) {
        AtomicFile(File(File(root, token), batch.number.toString())).delete()
    }

    fun pending(): List<Pending> = root.listFiles().orEmpty().sortedBy { it.name }.mapNotNull { dir ->
        attempt("恢复导入打标队列") {
            val settings = File(dir, SETTINGS)
            if (!settings.isFile && !File(dir, "$SETTINGS.bak").isFile) return@attempt null
            val options = decodeOptions(JSONObject(read(AtomicFile(settings))))
            val batches = dir.listFiles().orEmpty()
                .mapNotNull { it.name.removeSuffix(".bak").toIntOrNull() }
                .distinct().sorted().mapNotNull { number ->
                    attempt("恢复打标批次") {
                        val ids = JSONArray(read(AtomicFile(File(dir, number.toString()))))
                        Batch(number, List(ids.length()) { ids.getLong(it) })
                    }
                }
            if (batches.isEmpty()) return@attempt null
            Pending(dir.name, options, File(dir, PAUSED).isFile, batches)
        }
    }

    private fun read(file: AtomicFile): String =
        crypto.decryptBytes(file.readFully()).toString(Charsets.UTF_8)

    private fun <T> attempt(action: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        AppLogger.w("TaggingJournal", "$action 失败: ${e.javaClass.simpleName}")
        null
    }

    fun encodeForDatabase(options: TaggingOptions, upperMediaId: Long? = null): ByteArray {
        val payload = encodeOptions(options).put("version", 2)
        if (upperMediaId != null) payload.put("upperMediaId", upperMediaId)
        return crypto.encryptBytes(payload.toString().toByteArray(Charsets.UTF_8))
    }

    fun upperMediaId(bytes: ByteArray): Long =
        JSONObject(crypto.decryptBytes(bytes).toString(Charsets.UTF_8)).getLong("upperMediaId")

    fun decodeFromDatabase(bytes: ByteArray): TaggingOptions =
        decodeOptions(JSONObject(crypto.decryptBytes(bytes).toString(Charsets.UTF_8)))

    private fun encodeOptions(options: TaggingOptions): JSONObject = with(options) {
        JSONObject()
            .put("mode", mode.name)
            .put("acceleration", acceleration.name)
            .put("optimizeGraph", optimizeGraph)
            .put("videoKeyframes", videoKeyframes)
            .put("useCache", useCache)
            .put("moveOriginals", moveOriginals)
            .put("storageMode", storageMode.name)
            .put("compressImages", compressImages)
            .put("profile", profile.name)
            .put("sensitivity", sensitivity.name)
            .put("maxTags", maxTags)
            .put("automaticTagLimit", automaticTagLimit.asAutomaticTagLimit())
            .put("includeCharacterTags", includeCharacterTags)
            .put("enableFurryJtp", enableFurryJtp)
            .put("thresholdOverrides", JSONObject(thresholdOverrides))
            .put("memoryTierGb", memoryTierGb)
            .put("serialHighPrecision", serialHighPrecision)
            .put("manualPrecise", manualPrecise)
            .put("repairSubjectsOnly", repairSubjectsOnly)
            .put("clearBeforeRetag", clearBeforeRetag)
            .put("clearManualTags", clearManualTags)
            .put("visualEngineId", visualEngineId)
    }

    private fun decodeOptions(json: JSONObject): TaggingOptions = with(json) {
        require(optInt("version", 1) in 1..2) { "打标选项版本暂不支持" }
        val thresholds = optJSONObject("thresholdOverrides") ?: JSONObject()
        TaggingOptions(
            mode = TaggingMode.valueOf(getString("mode")),
            acceleration = TaggingAcceleration.valueOf(getString("acceleration")),
            optimizeGraph = getBoolean("optimizeGraph"),
            videoKeyframes = getBoolean("videoKeyframes"),
            useCache = getBoolean("useCache"),
            moveOriginals = getBoolean("moveOriginals"),
            storageMode = ImportStorageMode.valueOf(getString("storageMode")),
            compressImages = getBoolean("compressImages"),
            profile = TaggingProfile.valueOf(getString("profile")),
            sensitivity = TaggingSensitivity.valueOf(getString("sensitivity")),
            maxTags = optInt("maxTags", 0).coerceAtLeast(0),
            automaticTagLimit = optInt("automaticTagLimit", 0).asAutomaticTagLimit(),
            includeCharacterTags = getBoolean("includeCharacterTags"),
            enableFurryJtp = getBoolean("enableFurryJtp"),
            thresholdOverrides = thresholds.keys().asSequence().associateWith { thresholds.getDouble(it).toFloat() },
            memoryTierGb = getInt("memoryTierGb"),
            serialHighPrecision = getBoolean("serialHighPrecision"),
            manualPrecise = getBoolean("manualPrecise"),
            repairSubjectsOnly = optBoolean("repairSubjectsOnly", false),
            clearBeforeRetag = optBoolean("clearBeforeRetag", false),
            clearManualTags = optBoolean("clearManualTags", false),
            visualEngineId = getString("visualEngineId"),
        )
    }

    private companion object {
        const val SETTINGS = "options"
        const val PAUSED = "paused"
    }
}
