package com.pictag.app.data

import android.content.ContentResolver
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class VaultBadPasswordException(message: String = "归档密码不正确，请核对后重试") : IOException(message)

data class VaultArchiveExportSummary(
    val mediaCount: Int,
    val albumCount: Int,
    val smartAlbumCount: Int,
)

data class VaultArchiveRestoreSummary(
    val importedMedia: Int,
    val mergedExistingMedia: Int,
    val restoredAlbums: Int,
    val restoredSmartAlbums: Int,
    val restoredFavoriteTags: Set<String>,
    val restoredThresholds: Map<String, Float>,
)

/**
 * Pure offline, zero-network full-vault encrypted archive (`PTVB` v1):
 * - Derives an AES-256 key from the user's passphrase via PBKDF2-HMAC-SHA256 (210,000 iterations + 16-byte random salt).
 * - Streams a ZIP archive inside 512 KB AES-256-GCM AEAD frames (chunk index + frame length bound in AAD + authenticated 0-byte EOF sentinel).
 * - Never writes decrypted media to external storage or large heap buffers, supporting multi-GB vaults safely.
 */
object VaultArchiveManager {
    private val MAGIC = byteArrayOf(0x50, 0x54, 0x56, 0x42) // "PTVB"
    private const val FORMAT_VERSION: Byte = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = 16
    private const val CHUNK_SIZE = 512 * 1024
    private const val MIN_CHUNK_SIZE = 4 * 1024
    private const val MAX_CHUNK_SIZE = 4 * 1024 * 1024
    private const val DEFAULT_ITERATIONS = 210_000
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private val SHA_256_HEX = Regex("[0-9a-fA-F]{64}")

    /** 归档密码最低长度（安全评审口径）。 */
    const val MIN_PASSWORD_LENGTH = 8

    private fun exportFeatures(features: MediaAiFeatureEntity): ByteArray? {
        val engine = when (features.visualEngineId) {
            AiEngineRegistry.ID_MATTO_V1 -> "arcana-matto-v1-448"
            AiEngineRegistry.ID_MATTO_V21 -> "arcana-matto-lite-384"
            else -> return null
        }
        val data = JSONObject().put("engineId", engine)
        val encoder = java.util.Base64.getEncoder()
        features.siglipVec?.takeIf { AiFeatureCodec.validVector(it, 768) }?.let {
            data.put("siglipVecB64", encoder.encodeToString(it))
        }
        features.dinov2Vec?.takeIf { AiFeatureCodec.validVector(it, 1024) }?.let {
            data.put("dinov2VecB64", encoder.encodeToString(it))
        }
        features.sceneVectors?.takeIf { SceneVectors.decode(it) != null }?.let {
            data.put("sceneVectorsB64", encoder.encodeToString(it))
        }
        return if (data.length() == 1) null else data.toString().toByteArray(Charsets.UTF_8)
    }

    suspend fun exportArchive(
        output: OutputStream,
        password: String,
        mediaDir: File,
        thumbDir: File,
        crypto: CryptoManager,
        mediaDao: MediaDao,
        albumDao: AlbumDao,
        favoriteTags: Set<String>,
        tagThresholds: Map<String, Float>,
        contentResolver: ContentResolver? = null,
        pbkdf2Iterations: Int = DEFAULT_ITERATIONS,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): VaultArchiveExportSummary = output.use {
        // WP6 9.1：4 位弱口令无法靠 PBKDF2 弥补，导出前强制最低强度。
        validatePasswordStrength(password)
        val context = currentCoroutineContext()
        val allMedia = mediaDao.allIncludingTrashOnce()
        val allAlbums = albumDao.allAlbumsOnce()
        val albumWithItems = albumDao.allAlbumsWithItemsOnce()
        val smartAlbums = albumDao.allSmartAlbumsOnce()

        val entryKeyById = allMedia.associate { it.id to "m_${it.id}" }
        val sortedMembersByAlbumId = albumWithItems.associate { row ->
            val ordered = sortAlbumEntities(row.items, row.links, row.album.sortMode)
            row.album.id to ordered.mapNotNull { entryKeyById[it.id] }.distinct()
        }

        val manifest = JSONObject().apply {
            put("formatVersion", 1)
            put("exportedAt", System.currentTimeMillis())
            put("favoriteTags", JSONArray(favoriteTags.sorted()))
            val thresholdsObj = JSONObject()
            tagThresholds.forEach { (k, v) -> thresholdsObj.put(k, v.toDouble()) }
            put("tagThresholds", thresholdsObj)

            val albumsArr = JSONArray()
            allAlbums.forEach { album ->
                albumsArr.put(
                    JSONObject().apply {
                        put("name", album.name)
                        put("createdAt", album.createdAt)
                        put("sortMode", album.sortMode)
                        album.coverMediaId?.let { cid -> entryKeyById[cid]?.let { put("coverEntryKey", it) } }
                        put("members", JSONArray(sortedMembersByAlbumId[album.id].orEmpty()))
                    },
                )
            }
            put("albums", albumsArr)

            val smartArr = JSONArray()
            smartAlbums.forEach { sa ->
                smartArr.put(
                    JSONObject().apply {
                        put("name", sa.name)
                        put("filterJson", sa.filterJson)
                        put("createdAt", sa.createdAt)
                    },
                )
            }
            put("smartAlbums", smartArr)

            val itemsArr = JSONArray()
            // 一次性批量读取标签，避免每个媒体一次查询（N+1）。
            val tagsByMedia = mediaDao.allMediaTags().groupBy { it.mediaId }
            val conceptsByMedia = mediaDao.allConcepts().groupBy { it.mediaId }
            allMedia.forEach { e ->
                val thumbExists = e.encryptedThumbName?.let { File(thumbDir, it).exists() } == true
                val automaticTags = tagsByMedia[e.id].orEmpty()
                    .filter { it.source == "auto" }.mapTo(HashSet()) { it.tag }
                itemsArr.put(
                    JSONObject().apply {
                        put("entryKey", "m_${e.id}")
                        put("hasThumb", thumbExists)
                        put("displayName", e.displayName)
                        put("mimeType", e.mimeType)
                        put("mediaType", e.mediaType)
                        put("sizeBytes", e.sizeBytes)
                        put("width", e.width)
                        put("height", e.height)
                        if (e.durationMs != null) put("durationMs", e.durationMs)
                        put("takenAt", e.takenAt)
                        put("importedAt", e.importedAt)
                        put("isR18", e.isR18)
                        e.manualR18?.let { put("manualR18", it) }
                        e.modelR18?.let { put("modelR18", it) }
                        put("ratingEditedAt", e.ratingEditedAt)
                        put("conceptVersion", 1)
                        put("concepts", conceptsByMedia[e.id].orEmpty().toConceptJson())
                        if (e.ratingReview) put("ratingReview", true)
                        put("sampledMs", JSONArray(e.sampledMsJson))
                        put("timedTags", JSONArray(e.timedTagsJson))
                        put("favorite", e.favorite)
                        put("tags", JSONArray(e.tagList()))
                        put("manualTags", JSONArray(e.tagList().filterNot { it in automaticTags }))
                        put("suppressedTags", JSONArray(e.suppressedTagList()))
                        put("tagStatus", e.tagStatus)
                        if (!e.contentHash.isNullOrBlank()) put("contentHash", e.contentHash)
                        put("tagsUpdatedAt", e.tagsUpdatedAt)
                        put("taggedAt", e.taggedAt)
                        put("trashedAt", e.trashedAt)
                        if (!e.perceptualHash.isNullOrBlank()) put("perceptualHash", e.perceptualHash)
                    },
                )
            }
            put("items", itemsArr)
        }

        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(password, salt, pbkdf2Iterations)

        val aeadOut = AeadArchiveOutputStream(output, key, salt, pbkdf2Iterations, random, context::ensureActive)
        val total = allMedia.size.coerceAtLeast(1)
        ZipOutputStream(NonClosingOutputStream(aeadOut)).use { zipOut ->
            zipOut.setLevel(Deflater.DEFAULT_COMPRESSION)
            zipOut.putNextEntry(ZipEntry("manifest.json"))
            zipOut.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()

            // Media & thumbnails are already JPEG/PNG/MP4 compressed; level 0 streams fast without CRC pre-scan.
            zipOut.setLevel(Deflater.NO_COMPRESSION)
            val nonClosingZip = NonClosingOutputStream(zipOut)
            var batchFeatures = emptyMap<Long, MediaAiFeatureEntity>()
            allMedia.forEachIndexed { idx, e ->
                context.ensureActive()
                onProgress(idx, total, "加密打包 ${idx + 1}/${allMedia.size}：${e.displayName}")
                val keyName = "m_${e.id}"
                val entry = ZipEntry("media/$keyName.bin")
                try {
                    zipOut.putNextEntry(entry)
                    if (e.isExternalLink) {
                        val source = contentResolver?.openInputStream(Uri.parse(e.sourceUri))
                            ?: throw IOException("无法读取原位索引的原文件")
                        source.use { input ->
                            val digest = MessageDigest.getInstance("SHA-256")
                            val copied = DigestInputStream(input, digest).copyTo(nonClosingZip, 64 * 1024)
                            if (copied == 0L) throw IOException("原文件为空")
                            val expectedHash = e.contentHash?.takeIf(SHA_256_HEX::matches)
                            if (expectedHash != null) {
                                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                                if (!expectedHash.equals(actualHash, ignoreCase = true)) {
                                    throw IOException("原位索引的原文件已变更，请重新导入后再备份")
                                }
                            }
                        }
                    } else {
                        val mediaFile = File(mediaDir, e.encryptedName)
                        mediaFile.inputStream().use { src -> crypto.decrypt(src, nonClosingZip) }
                    }
                    zipOut.closeEntry()
                    if (entry.size == 0L) throw IOException("原文件为空")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    throw IOException("无法备份「${e.displayName}」：${error.message ?: "读取媒体失败"}", error)
                }

                // Stream optional feature records separately to bound manifest memory on large libraries.
                if (idx % 128 == 0) {
                    val ids = allMedia.subList(idx, minOf(idx + 128, allMedia.size)).map { it.id }
                    batchFeatures = mediaDao.archiveFeatures(ids).associateBy { it.mediaId }
                }
                batchFeatures[e.id]?.let(::exportFeatures)?.let { payload ->
                    zipOut.putNextEntry(ZipEntry("features/$keyName.json"))
                    zipOut.write(payload)
                    zipOut.closeEntry()
                }
                val thumbName = e.encryptedThumbName
                if (thumbName != null) {
                    val thumbFile = File(thumbDir, thumbName)
                    if (thumbFile.exists()) {
                        zipOut.putNextEntry(ZipEntry("thumbs/$keyName.jpg"))
                        thumbFile.inputStream().use { src ->
                            crypto.decrypt(src, nonClosingZip)
                        }
                        zipOut.closeEntry()
                    }
                }
            }
        }
        context.ensureActive()
        aeadOut.finishArchive()
        onProgress(total, total, "整库加密归档完成")

        VaultArchiveExportSummary(
            mediaCount = allMedia.size,
            albumCount = allAlbums.size,
            smartAlbumCount = smartAlbums.size,
        )
    }

    suspend fun restoreArchive(
        input: InputStream,
        password: String,
        mediaDir: File,
        thumbDir: File,
        crypto: CryptoManager,
        database: AppDatabase,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): VaultArchiveRestoreSummary {
        val context = currentCoroutineContext()
        val mediaDao = database.mediaDao()
        val albumDao = database.albumDao()
        val createdFiles = mutableListOf<File>()
        val retainedFiles = mutableSetOf<File>()
        var dbCommitted = false

        data class ParsedPcAiFeatures(
            val engine: String,
            val dinoVec: ByteArray?,
            val siglipVec: ByteArray?,
            val sceneVectors: ByteArray?,
            val blockHash: ByteArray?,
            val faceCenterX: Float?,
            val faceCenterY: Float?,
            val faceBoxNorm: String?,
            val faceCount: Int,
            val aestheticScore: Float,
            val textRatio: Float,
        )

        fun parseFeatures(ai: JSONObject, durationMs: Long): ParsedPcAiFeatures {
            val engine = when (ai.optString("engineId")) {
                "arcana-matto-v1-448", "arcana-matto-v1-448+fortuna" -> AiEngineRegistry.ID_MATTO_V1
                "arcana-matto-lite-384" -> AiEngineRegistry.ID_MATTO_V21
                else -> ""
            }
            fun vector(key: String, dim: Int): ByteArray? {
                if (engine.isEmpty()) return null
                return runCatching { java.util.Base64.getDecoder().decode(ai.optString(key)) }
                    .getOrNull()?.takeIf { AiFeatureCodec.validVector(it, dim) }
            }
            val blkB64 = ai.optString("blockHashB64", "").trim()
            fun optFloatOrNull(keyName: String): Float? =
                if (ai.has(keyName) && !ai.isNull(keyName)) ai.optDouble(keyName).toFloat() else null
            val scenes = if (engine.isBlank()) null else runCatching {
                val bytes = java.util.Base64.getDecoder().decode(ai.optString("sceneVectorsB64"))
                bytes.takeIf { SceneVectors.decode(it, durationMs) != null }
            }.getOrNull()
            return ParsedPcAiFeatures(
                sceneVectors = scenes,
                engine = engine,
                siglipVec = vector("siglipVecB64", 768),
                dinoVec = vector("dinov2VecB64", 1024),
                blockHash = if (blkB64.isNotEmpty()) runCatching { java.util.Base64.getDecoder().decode(blkB64) }.getOrNull() else null,
                faceCenterX = optFloatOrNull("faceCenterX"),
                faceCenterY = optFloatOrNull("faceCenterY"),
                faceBoxNorm = ai.optString("faceBoxNorm", "").takeIf { it.isNotBlank() },
                faceCount = ai.optInt("faceCount", 0),
                aestheticScore = ai.optDouble("aestheticScore", 0.0).toFloat(),
                textRatio = ai.optDouble("textRatio", 0.0).toFloat(),
            )
        }

        data class PendingMeta(
            val displayName: String,
            val mimeType: String,
            val mediaType: String,
            val width: Int,
            val height: Int,
            val durationMs: Long?,
            val takenAt: Long,
            val importedAt: Long,
            val isR18: Boolean,
            val manualR18: Boolean?,
            val modelR18: Boolean?,
            val ratingEditedAt: Long,
            val concepts: List<MediaConceptRow>,
            val ratingReview: Boolean,
            val sampledMsJson: String,
            val timedTagsJson: String,
            val favorite: Boolean,
            val tags: List<String>,
            val manualTags: Set<String>,
            val suppressedTags: List<String>,
            val tagStatus: String,
            val contentHash: String?,
            val tagsUpdatedAt: Long,
            val taggedAt: Long,
            val trashedAt: Long,
            val perceptualHash: String?,
            val pcAiFeatures: ParsedPcAiFeatures? = null,
        )

        val metaByKey = LinkedHashMap<String, PendingMeta>()
        val payloadSizes = LinkedHashMap<String, Long>()
        val stagedMedia = HashMap<String, File>()
        val stagedThumbs = HashMap<String, File>()
        var manifestObj: JSONObject? = null

        try {
            input.use { rawInput ->
                require(password.isNotEmpty()) { "请输入迁移密码" }
                mediaDir.mkdirs()
                thumbDir.mkdirs()
                val aeadIn = AeadArchiveInputStream(rawInput, password, context::ensureActive)
                val initialHashes = mediaDao.allIncludingTrashOnce()
                    .mapNotNullTo(mutableSetOf()) { it.contentHash }
                ZipInputStream(BufferedInputStream(NonClosingInputStream(aeadIn), 64 * 1024)).use { zipIn ->
                    val nonClosingIn = NonClosingInputStream(zipIn)
                    while (true) {
                        context.ensureActive()
                        val entry = zipIn.nextEntry ?: break
                        val name = entry.name
                        when {
                            name == "manifest.json" -> {
                                if (manifestObj != null) throw IOException("归档包含重复清单")
                                val jsonBytes = zipIn.readBytes()
                                val obj = JSONObject(String(jsonBytes, Charsets.UTF_8))
                                manifestObj = obj
                                val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                                for (i in 0 until itemsArr.length()) {
                                    val o = itemsArr.getJSONObject(i)
                                    val key = o.getString("entryKey")
                                    if (key.isBlank() || key in metaByKey) throw IOException("归档媒体标识无效或重复")
                                    fun strList(field: String): List<String> {
                                        val a = o.optJSONArray(field) ?: return emptyList()
                                        return (0 until a.length())
                                            .mapNotNull { idx -> a.optString(idx).trim().takeIf { it.isNotEmpty() } }
                                            .distinct()
                                    }
                                    val pcAiObj = o.optJSONObject("pcAiFeatures")
                                    val parsedAi = pcAiObj?.let { parseFeatures(it, o.optLong("durationMs", 0L)) }
                                    metaByKey[key] = PendingMeta(
                                        displayName = o.optString("displayName", "restored_media"),
                                        mimeType = o.optString("mimeType", "image/jpeg"),
                                        mediaType = o.optString("mediaType", "image"),
                                        width = o.optInt("width", 0),
                                        height = o.optInt("height", 0),
                                        durationMs = if (o.has("durationMs") && !o.isNull("durationMs")) o.optLong("durationMs") else null,
                                        takenAt = o.optLong("takenAt", System.currentTimeMillis()),
                                        importedAt = o.optLong("importedAt", System.currentTimeMillis()),
                                        isR18 = o.optBoolean("isR18", false),
                                        manualR18 = o.opt("manualR18") as? Boolean,
                                        modelR18 = o.opt("modelR18") as? Boolean,
                                        ratingEditedAt = o.optLong("ratingEditedAt", if (o.has("manualR18")) o.optLong("tagsUpdatedAt") else 0L),
                                        concepts = parseConceptRows(o.optJSONArray("concepts")),
                                        ratingReview = o.optBoolean("ratingReview", false),
                                        sampledMsJson = o.optJSONArray("sampledMs")?.toString() ?: "[]",
                                        timedTagsJson = o.optJSONArray("timedTags")?.toString() ?: "[]",
                                        favorite = o.optBoolean("favorite", false),
                                        tags = strList("tags"),
                                        manualTags = strList(if (o.has("manualTags")) "manualTags" else "tags").toSet(),
                                        suppressedTags = strList("suppressedTags"),
                                        tagStatus = o.optString("tagStatus", "done"),
                                        contentHash = o.optString("contentHash", "").takeIf { it.isNotBlank() },
                                        tagsUpdatedAt = o.optLong("tagsUpdatedAt", 0L),
                                        taggedAt = o.optLong("taggedAt", 0L),
                                        trashedAt = o.optLong("trashedAt", 0L),
                                        perceptualHash = o.optString("perceptualHash", "").takeIf { it.isNotBlank() },
                                        pcAiFeatures = parsedAi,
                                    )
                                }
                            }

                            name.startsWith("features/") && name.endsWith(".json") -> {
                                val key = name.removePrefix("features/").removeSuffix(".json")
                                val meta = metaByKey[key]
                                val buffer = ByteArray(20 * 1024 + 1)
                                var used = 0
                                while (used < buffer.size) {
                                    val n = zipIn.read(buffer, used, buffer.size - used)
                                    if (n < 0) break
                                    used += n
                                }
                                if (meta != null && meta.pcAiFeatures == null && used < buffer.size) {
                                    val obj = runCatching { JSONObject(String(buffer, 0, used, Charsets.UTF_8)) }.getOrNull()
                                    if (obj != null) {
                                        metaByKey[key] = meta.copy(pcAiFeatures = parseFeatures(obj, meta.durationMs ?: 0L))
                                    }
                                }
                            }

                            name.startsWith("media/") && name.endsWith(".bin") -> {
                                val key = name.removePrefix("media/").removeSuffix(".bin")
                                val meta = metaByKey[key] ?: throw IOException("归档中有未列入清单的媒体：$key")
                                if (key in payloadSizes) throw IOException("归档包含重复媒体：${meta.displayName}")
                                if (meta.contentHash != null && meta.contentHash in initialHashes) {
                                    // PC tag sync often includes media that already exist on this device.
                                    drainStream(nonClosingIn)
                                } else {
                                    val target = File(mediaDir, "${UUID.randomUUID()}.bin")
                                    createdFiles += target
                                    target.outputStream().use { out ->
                                        crypto.encrypt(nonClosingIn, NonClosingOutputStream(out))
                                    }
                                    stagedMedia[key] = target
                                }
                                if (entry.size <= 0L) throw IOException("归档中的媒体为空：${meta.displayName}")
                                payloadSizes[key] = entry.size
                                val total = metaByKey.size.coerceAtLeast(1)
                                onProgress(payloadSizes.size, total, "正在校验 ${payloadSizes.size}/$total：${meta.displayName}")
                            }

                            name.startsWith("thumbs/") && name.endsWith(".jpg") -> {
                                val key = name.removePrefix("thumbs/").removeSuffix(".jpg")
                                if (key in stagedMedia) {
                                    if (key in stagedThumbs) throw IOException("归档包含重复缩略图：$key")
                                    val target = File(thumbDir, "${UUID.randomUUID()}.thumb.bin")
                                    createdFiles += target
                                    target.outputStream().use { out ->
                                        crypto.encrypt(nonClosingIn, NonClosingOutputStream(out))
                                    }
                                    if (entry.size > 0L) stagedThumbs[key] = target
                                } else {
                                    drainStream(nonClosingIn)
                                }
                            }

                            else -> drainStream(nonClosingIn)
                        }
                        zipIn.closeEntry()
                    }
                }

                // The ZIP reader stops at the central directory. Authenticate the remaining PTVB frames.
                drainStream(aeadIn)
            }

            val manifest = manifestObj ?: throw VaultBadPasswordException("归档缺少清单数据")
            val missingEntry = metaByKey.entries.firstOrNull { (key, _) -> key !in payloadSizes }
            if (missingEntry != null) throw IOException("归档缺少媒体：${missingEntry.value.displayName}")
            val finalTotal = metaByKey.size.coerceAtLeast(1)
            onProgress(finalTotal, finalTotal, "正在写入数据库与相册关联…")
            context.ensureActive()

            // Keep the file cleanup in step with Room's commit, even if the caller
            // is cancelled as withTransaction returns from the transaction dispatcher.
            return withContext(NonCancellable) {
                val summary = database.withTransaction {
                    context.ensureActive()
                    val existingByHash = mediaDao.allIncludingTrashOnce()
                        .mapNotNull { media -> media.contentHash?.let { it to media } }.toMap()
                    val resolvedIdByKey = HashMap<String, Long>()
                    var importedCount = 0
                    var mergedCount = 0

                    for ((key, size) in payloadSizes) {
                        context.ensureActive()
                        val meta = metaByKey.getValue(key)
                        val existing = meta.contentHash?.let { existingByHash[it] }?.let { mediaDao.get(it.id) }
                        if (existing != null) {
                            val mergedSuppressed = (existing.suppressedTagList() + meta.suppressedTags).distinct()
                            val mergedTags = ((existing.tagList() + meta.tags).distinct() - mergedSuppressed.toSet())
                            val now = maxOf(existing.tagsUpdatedAt, meta.tagsUpdatedAt, System.currentTimeMillis())
                            val currentRefs = mediaDao.getMediaTags(existing.id).associateBy { it.tag }
                            val currentTags = existing.tagList().toSet()
                            val refs = mergedTags.map { tag ->
                                if (tag in meta.manualTags || tag in currentTags && tag !in currentRefs) {
                                    MediaTagEntity(mediaId = existing.id, tag = tag, confidence = 1f, source = "manual")
                                } else {
                                    currentRefs[tag] ?: MediaTagEntity(mediaId = existing.id, tag = tag, source = "auto")
                                }
                            }
                            mediaDao.updateManualTags(
                                id = existing.id,
                                tagsJson = tagsToJson(mergedTags),
                                updatedAt = now,
                                taggedAt = maxOf(existing.taggedAt, meta.taggedAt),
                                tagEntities = refs,
                                suppressedTagsJson = tagsToJson(mergedSuppressed),
                            )
                            if (meta.favorite && !existing.favorite) {
                                mediaDao.setFavoriteWithClock(existing.id, true, now)
                            }
                            val concepts = database.mediaConceptDao()
                            val prior = concepts.read(existing.id)
                            val merged = (prior + meta.concepts).filter { it.displayName in mergedTags }
                                .distinctBy { it.conceptId }.map { it.copy(mediaId = existing.id) }
                            concepts.delete(existing.id)
                            if (merged.isNotEmpty()) concepts.write(merged)
                            if ((meta.sampledMsJson != "[]" || meta.modelR18 != null) && meta.taggedAt >= existing.taggedAt) {
                                val stale = BinaryRating.stale(existing, TaggingResult(tags = emptyList(), isR18 = false, ratingReview = meta.ratingReview))
                                mediaDao.updateTagEvidence(
                                    existing.id, meta.ratingReview, stale,
                                    meta.sampledMsJson.takeUnless { it == "[]" } ?: existing.sampledMsJson,
                                    meta.timedTagsJson.takeUnless { it == "[]" } ?: existing.timedTagsJson,
                                    meta.modelR18 ?: existing.modelR18,
                                )
                            }
                            if (meta.ratingEditedAt > existing.ratingEditedAt ||
                                (meta.manualR18 != null && existing.manualR18 == null && existing.ratingEditedAt == 0L)
                            ) {
                                if (meta.manualR18 != null) mediaDao.setR18WithClock(existing.id, meta.manualR18, meta.ratingEditedAt)
                                else mediaDao.resetRating(existing.id, meta.ratingEditedAt)
                            } else if (existing.manualR18 == null && meta.manualR18 == null && meta.isR18 && !existing.isR18) {
                                mediaDao.setImportedRating(existing.id, true)
                            }
                            if (meta.displayName.isNotBlank() &&
                                meta.displayName != "restored_media" &&
                                meta.displayName != existing.displayName &&
                                meta.tagsUpdatedAt >= existing.tagsUpdatedAt
                            ) {
                                mediaDao.updateDisplayName(existing.id, meta.displayName)
                            }
                            meta.pcAiFeatures?.let { ai ->
                                val prevAi = mediaDao.getAiFeature(existing.id)
                                val engine = prevAi?.visualEngineId?.takeIf { it.isNotBlank() } ?: ai.engine
                                val compatible = engine == ai.engine && engine.isNotBlank()
                                val mergedSig = prevAi?.siglipVec?.takeIf { prevAi.visualEngineId == engine && AiFeatureCodec.validVector(it, 768) }
                                    ?: ai.siglipVec?.takeIf { compatible }
                                val mergedDino = prevAi?.dinov2Vec?.takeIf { prevAi.visualEngineId == engine && AiFeatureCodec.validVector(it, 1024) }
                                    ?: ai.dinoVec?.takeIf { compatible }
                                var mask = ((prevAi?.stageMask ?: 0) and (2 or 32).inv()) or 1
                                if (mergedSig != null) mask = mask or 2
                                if (mergedDino != null) mask = mask or 32
                                mediaDao.upsertAiFeature(
                                    (prevAi ?: MediaAiFeatureEntity(mediaId = existing.id)).copy(
                                        siglipVec = mergedSig,
                                        sceneVectors = prevAi?.sceneVectors?.takeIf { prevAi.visualEngineId == engine }
                                            ?: ai.sceneVectors?.takeIf { compatible },
                                        dinov2Vec = mergedDino,
                                        visualEngineId = engine,
                                        wdJtpSparse = prevAi?.wdJtpSparse,
                                        blockHash = ai.blockHash ?: prevAi?.blockHash,
                                        faceCenterX = ai.faceCenterX ?: prevAi?.faceCenterX,
                                        faceCenterY = ai.faceCenterY ?: prevAi?.faceCenterY,
                                        faceBoxNorm = ai.faceBoxNorm ?: prevAi?.faceBoxNorm,
                                        faceCount = maxOf(ai.faceCount, prevAi?.faceCount ?: 0),
                                        aestheticScore = if (ai.aestheticScore > 0f) ai.aestheticScore else (prevAi?.aestheticScore ?: 0f),
                                        textRatio = if (ai.textRatio > 0f) ai.textRatio else (prevAi?.textRatio ?: 0f),
                                        stageMask = mask,
                                        updatedAt = now,
                                    ),
                                )
                            }
                            resolvedIdByKey[key] = existing.id
                            mergedCount++
                            continue
                        }
                        val media = stagedMedia[key]
                            ?: throw IOException("图库中的「${meta.displayName}」在恢复期间发生变动，请重试")
                        val thumb = stagedThumbs[key]
                        val entity = MediaEntity(
                            displayName = meta.displayName,
                            mimeType = meta.mimeType,
                            mediaType = meta.mediaType,
                            encryptedName = media.name,
                            encryptedThumbName = thumb?.name,
                            sizeBytes = size,
                            width = meta.width,
                            height = meta.height,
                            durationMs = meta.durationMs,
                            takenAt = meta.takenAt,
                            importedAt = meta.importedAt,
                            isR18 = meta.manualR18 ?: meta.isR18,
                            manualR18 = meta.manualR18,
                            modelR18 = meta.modelR18,
                            ratingEditedAt = meta.ratingEditedAt,
                            ratingReview = meta.ratingReview,
                            sampledMsJson = meta.sampledMsJson,
                            timedTagsJson = meta.timedTagsJson,
                            favorite = meta.favorite,
                            tagsJson = tagsToJson(meta.tags),
                            tagStatus = meta.tagStatus,
                            contentHash = meta.contentHash,
                            tagsUpdatedAt = meta.tagsUpdatedAt,
                            taggedAt = if (meta.taggedAt > 0L) meta.taggedAt else meta.tagsUpdatedAt,
                            trashedAt = meta.trashedAt,
                            perceptualHash = meta.perceptualHash,
                            suppressedTagsJson = tagsToJson(meta.suppressedTags),
                        )
                        val newId = mediaDao.insert(entity)
                        if (meta.tags.isNotEmpty()) {
                            mediaDao.insertMediaTags(
                                meta.tags.distinct().map { t ->
                                    MediaTagEntity(mediaId = newId, tag = t, source = if (t in meta.manualTags) "manual" else "auto")
                                },
                            )
                        }
                        if (meta.concepts.isNotEmpty()) {
                            database.mediaConceptDao().write(meta.concepts.filter { it.displayName in meta.tags }.map { it.copy(mediaId = newId) })
                        }
                        if (meta.pcAiFeatures != null || meta.tagStatus == "done") {
                            val ai = meta.pcAiFeatures
                            var mask = 1
                            if (ai?.siglipVec != null) mask = mask or 2
                            if (ai?.dinoVec != null) mask = mask or 32
                            mediaDao.upsertAiFeature(
                                MediaAiFeatureEntity(
                                    mediaId = newId,
                                    siglipVec = ai?.siglipVec,
                                    sceneVectors = ai?.sceneVectors,
                                    dinov2Vec = ai?.dinoVec,
                                    visualEngineId = ai?.engine.orEmpty(),
                                    blockHash = ai?.blockHash,
                                    faceCenterX = ai?.faceCenterX,
                                    faceCenterY = ai?.faceCenterY,
                                    faceBoxNorm = ai?.faceBoxNorm,
                                    faceCount = ai?.faceCount ?: 0,
                                    aestheticScore = ai?.aestheticScore ?: 0f,
                                    textRatio = ai?.textRatio ?: 0f,
                                    stageMask = mask,
                                    updatedAt = System.currentTimeMillis(),
                                ),
                            )
                        }
                        resolvedIdByKey[key] = newId
                        retainedFiles += media
                        if (thumb != null) retainedFiles += thumb
                        importedCount++
                    }

                    // Restore regular albums and member links
                    var restoredAlbums = 0
                    val albumsArr = manifest.optJSONArray("albums") ?: JSONArray()
                    val baseAddedAt = System.currentTimeMillis()
                    for (i in 0 until albumsArr.length()) {
                        val ao = albumsArr.getJSONObject(i)
                        val name = ao.optString("name", "").trim()
                        if (name.isEmpty()) continue
                        val existingAlbum = albumDao.findByName(name)
                        val sortMode = ao.optString("sortMode", "natural").ifBlank { "natural" }
                        val albumId = existingAlbum?.id ?: run {
                            restoredAlbums++
                            albumDao.insert(
                                AlbumEntity(
                                    name = name,
                                    createdAt = ao.optLong("createdAt", System.currentTimeMillis()),
                                    sortMode = sortMode,
                                ),
                            )
                        }
                        val members = ao.optJSONArray("members") ?: JSONArray()
                        for (m in 0 until members.length()) {
                            val memberKey = members.optString(m)
                            val targetMediaId = resolvedIdByKey[memberKey] ?: continue
                            albumDao.link(
                                AlbumMediaCrossRef(
                                    albumId = albumId,
                                    mediaId = targetMediaId,
                                    addedAt = baseAddedAt + m,
                                ),
                            )
                        }
                        val coverKey = ao.optString("coverEntryKey", "")
                        if (coverKey.isNotEmpty() && existingAlbum?.coverMediaId == null) {
                            resolvedIdByKey[coverKey]?.let { coverId ->
                                albumDao.setAlbumCover(albumId, coverId)
                            }
                        }
                    }

                    // Restore Smart Dynamic Collections
                    var restoredSmart = 0
                    val smartArr = manifest.optJSONArray("smartAlbums") ?: JSONArray()
                    for (i in 0 until smartArr.length()) {
                        val so = smartArr.getJSONObject(i)
                        val name = so.optString("name", "").trim()
                        val filterJson = so.optString("filterJson", "").trim()
                        if (name.isEmpty() || filterJson.isEmpty()) continue
                        if (albumDao.findSmartByName(name) == null) {
                            albumDao.insertSmart(
                                SmartAlbumEntity(
                                    name = name,
                                    filterJson = filterJson,
                                    createdAt = so.optLong("createdAt", System.currentTimeMillis()),
                                ),
                            )
                            restoredSmart++
                        }
                    }

                    // Extract favoriteTags & tagThresholds
                    val favSet = LinkedHashSet<String>()
                    val favArr = manifest.optJSONArray("favoriteTags") ?: JSONArray()
                    for (i in 0 until favArr.length()) {
                        val t = favArr.optString(i).trim()
                        if (t.isNotEmpty()) favSet += t
                    }
                    val thresholds = LinkedHashMap<String, Float>()
                    val threshObj = manifest.optJSONObject("tagThresholds")
                    if (threshObj != null) {
                        val iter = threshObj.keys()
                        while (iter.hasNext()) {
                            val k = iter.next()
                            val v = threshObj.optDouble(k, Double.NaN)
                            if (!v.isNaN() && v in 0.10..0.95) {
                                thresholds[k] = v.toFloat()
                            }
                        }
                    }

                    context.ensureActive()
                    VaultArchiveRestoreSummary(
                        importedMedia = importedCount,
                        mergedExistingMedia = mergedCount,
                        restoredAlbums = restoredAlbums,
                        restoredSmartAlbums = restoredSmart,
                        restoredFavoriteTags = favSet,
                        restoredThresholds = thresholds,
                    )
                }
                dbCommitted = true
                summary
            }
        } finally {
            createdFiles.forEach { file ->
                if (!dbCommitted || file !in retainedFiles) runCatching { file.delete() }
            }
        }
    }

    private fun drainStream(input: InputStream) {
        val buf = ByteArray(16 * 1024)
        while (input.read(buf) >= 0) {
            // discard
        }
    }

    /**
     * 归档密码强度（WP6 9.1）。
     *
     * 最低 8 位，且不能是纯重复/纯数字序列；老归档仍可正常恢复（校验只作用于导出）。
     */
    fun validatePasswordStrength(password: String) {
        require(password.length >= MIN_PASSWORD_LENGTH) {
            "迁移密码至少需要 $MIN_PASSWORD_LENGTH 位字符（4 位弱口令无法保证归档安全）"
        }
        val distinct = password.toSet().size
        require(distinct >= 3) { "迁移密码过于简单：请避免全重复字符" }
        val isAllDigits = password.all { it.isDigit() }
        if (isAllDigits) {
            require(password.length >= 10) { "纯数字密码至少需要 10 位" }
        }
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        return try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
            SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun buildAad(chunkIndex: Long, plainLen: Int): ByteArray =
        ByteBuffer.allocate(16)
            .put(MAGIC)
            .putLong(chunkIndex)
            .putInt(plainLen)
            .array()

    private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = out.flush()
    }

    private class NonClosingInputStream(input: InputStream) : FilterInputStream(input) {
        override fun close() = Unit
    }

    private class AeadArchiveOutputStream(
        rawOut: OutputStream,
        private val key: SecretKey,
        salt: ByteArray,
        iterations: Int,
        private val random: SecureRandom,
        private val checkActive: () -> Unit,
    ) : OutputStream() {
        private val out = DataOutputStream(BufferedOutputStream(rawOut, 64 * 1024))
        private val buffer = ByteArray(CHUNK_SIZE)
        private var buffered = 0
        private var chunkIndex = 0L
        private var finished = false

        init {
            out.write(MAGIC)
            out.writeByte(FORMAT_VERSION.toInt())
            out.writeInt(iterations)
            out.write(salt)
            out.writeInt(CHUNK_SIZE)
        }

        override fun write(b: Int) {
            buffer[buffered++] = b.toByte()
            if (buffered == buffer.size) flushChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var cursor = off
            var remaining = len
            while (remaining > 0) {
                val space = buffer.size - buffered
                val toCopy = minOf(space, remaining)
                System.arraycopy(b, cursor, buffer, buffered, toCopy)
                buffered += toCopy
                cursor += toCopy
                remaining -= toCopy
                if (buffered == buffer.size) flushChunk()
            }
        }

        private fun flushChunk() {
            if (buffered <= 0) return
            writeEncryptedFrame(buffer, buffered)
            buffered = 0
        }

        private fun writeEncryptedFrame(src: ByteArray, plainLen: Int) {
            checkActive()
            val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildAad(chunkIndex, plainLen))
            val ciphertext = cipher.doFinal(src, 0, plainLen)
            out.writeInt(plainLen)
            out.write(iv)
            out.write(ciphertext)
            chunkIndex++
        }

        fun finishArchive() {
            if (finished) return
            flushChunk()
            // Write 0-byte authenticated EOF sentinel
            writeEncryptedFrame(ByteArray(0), 0)
            out.flush()
            finished = true
        }

        override fun flush() {
            out.flush()
        }
    }

    private class AeadArchiveInputStream(
        rawIn: InputStream,
        password: String,
        private val checkActive: () -> Unit,
    ) : InputStream() {
        private val source = DataInputStream(BufferedInputStream(rawIn, 64 * 1024))
        private val key: SecretKey
        private val maxChunkSize: Int
        private var currentPlain: ByteArray = ByteArray(0)
        private var pos = 0
        private var limit = 0
        private var chunkIndex = 0L
        private var eofReached = false

        init {
            val magic = ByteArray(4)
            readExact(source, magic)
            if (!magic.contentEquals(MAGIC)) {
                throw VaultBadPasswordException("不是有效的 .ptvault 归档文件，请确认在 Download/PicTagUSB 或导出目录选择了正确的备份包")
            }
            val version = source.readByte()
            if (version != FORMAT_VERSION) {
                throw VaultBadPasswordException("不支持的归档版本：$version")
            }
            val iterations = source.readInt()
            if (iterations !in 1_000..1_000_000) {
                throw VaultBadPasswordException("归档密钥参数异常")
            }
            val salt = ByteArray(SALT_BYTES)
            readExact(source, salt)
            maxChunkSize = source.readInt()
            if (maxChunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
                throw VaultBadPasswordException("归档分块大小异常")
            }
            key = deriveKey(password, salt, iterations)
        }

        override fun read(): Int {
            if (pos >= limit && !refill()) return -1
            return currentPlain[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= limit && !refill()) return -1
            val count = minOf(len, limit - pos)
            System.arraycopy(currentPlain, pos, b, off, count)
            pos += count
            return count
        }

        private fun refill(): Boolean {
            if (eofReached) return false
            checkActive()
            val plainLen = try {
                source.readInt()
            } catch (_: EOFException) {
                throw VaultBadPasswordException("归档文件不完整或意外截断")
            }
            if (plainLen < 0 || plainLen > maxChunkSize) {
                throw VaultBadPasswordException("归档数据块长度无效")
            }
            val iv = ByteArray(IV_BYTES)
            readExact(source, iv)
            val cipherBytes = ByteArray(plainLen + GCM_TAG_BYTES)
            readExact(source, cipherBytes)
            val plain = try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(buildAad(chunkIndex, plainLen))
                cipher.doFinal(cipherBytes)
            } catch (_: AEADBadTagException) {
                throw VaultBadPasswordException("归档密码不正确，请核对后重试")
            } catch (e: Exception) {
                throw VaultBadPasswordException("解密归档失败，请检查密码或文件完整性：${e.message ?: "密码错误"}")
            }
            chunkIndex++
            if (plainLen == 0) {
                eofReached = true
                return false
            }
            currentPlain = plain
            pos = 0
            limit = plain.size
            return true
        }

        private fun readExact(input: DataInputStream, dst: ByteArray) {
            try {
                input.readFully(dst)
            } catch (_: EOFException) {
                throw VaultBadPasswordException("归档文件已损坏或被截断")
            }
        }
    }
}
