package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import com.pictag.app.AppLogger
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

data class TaggingResult(
    val tags: List<String>,
    val isR18: Boolean,
    val usedHighAccuracy: Boolean = false,
    val tagConfidences: Map<String, Float> = emptyMap(),
    val memoryDowngraded: Boolean = false,
    val wdRawProbs: FloatArray? = null,
    val wdCategories: IntArray? = null,
    val blockHash: ByteArray? = null,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val faceBoxNorm: String? = null,
    val faceCount: Int = 0,
    val aestheticScore: Float = 0f,
    val textRatio: Float = 0f,
    val videoRepJpeg: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TaggingResult) return false
        return tags == other.tags &&
            isR18 == other.isR18 &&
            usedHighAccuracy == other.usedHighAccuracy &&
            tagConfidences == other.tagConfidences &&
            memoryDowngraded == other.memoryDowngraded &&
            wdRawProbs.contentEquals(other.wdRawProbs) &&
            wdCategories.contentEquals(other.wdCategories) &&
            blockHash.contentEquals(other.blockHash) &&
            faceCenterX == other.faceCenterX &&
            faceCenterY == other.faceCenterY &&
            faceBoxNorm == other.faceBoxNorm &&
            faceCount == other.faceCount &&
            aestheticScore == other.aestheticScore &&
            textRatio == other.textRatio &&
            videoRepJpeg.contentEquals(other.videoRepJpeg)
    }

    override fun hashCode(): Int {
        var result = tags.hashCode()
        result = 31 * result + isR18.hashCode()
        result = 31 * result + usedHighAccuracy.hashCode()
        result = 31 * result + tagConfidences.hashCode()
        result = 31 * result + memoryDowngraded.hashCode()
        result = 31 * result + (wdRawProbs?.contentHashCode() ?: 0)
        result = 31 * result + (wdCategories?.contentHashCode() ?: 0)
        result = 31 * result + (blockHash?.contentHashCode() ?: 0)
        result = 31 * result + (faceCenterX?.hashCode() ?: 0)
        result = 31 * result + (faceCenterY?.hashCode() ?: 0)
        result = 31 * result + (faceBoxNorm?.hashCode() ?: 0)
        result = 31 * result + faceCount
        result = 31 * result + aestheticScore.hashCode()
        result = 31 * result + textRatio.hashCode()
        result = 31 * result + (videoRepJpeg?.contentHashCode() ?: 0)
        return result
    }
}

data class TagDiagnostics(
    val fileName: String,
    val topScores: List<Pair<String, Float>>,
    val tags: List<String>,
    val isR18: Boolean,
    val nudeScore: Float,
    val width: Int,
    val height: Int,
    val averageColor: String,
    val tagCount: Int,
    val modelStatus: String,
    val filenameTags: List<String>,
    val rawStats: String,
    val thresholdSample: String,
    val a6ExplicitScore: Float = 0f,
    val aestheticScore: Float = 0f,
    val faceCount: Int = 0,
    val textRatio: Float = 0f,
)

data class JtpStageOutput(
    val fusedTags: List<String>,
    val fusedConfidences: Map<String, Float>,
    val isR18: Boolean,
    val jtpRawProbs: FloatArray,
    val wdJtpSparse: ByteArray,
)

internal data class NudeDetections(
    val explicitMax: Float = 0f,
    val feetExposedMax: Float = 0f,
    val buttocksExposedMax: Float = 0f,
    val armpitsExposedMax: Float = 0f,
    val bellyExposedMax: Float = 0f,
)

private data class C4FaceResult(
    val centerX: Float? = null,
    val centerY: Float? = null,
    val boxNorm: String? = null,
    val faceCount: Int = 0,
)

private data class C2TextResult(
    val textRatio: Float = 0f,
    val cellBoxes: List<RectF> = emptyList(),
)

private data class JtpTagEntry(
    val tag: String,
    val category: String,
    val implications: List<String>,
)

/**
 * 9-model offline AI engine with zero-copy mmap (`MappedByteBuffer`) and strict 3-stage
 * memory-isolated scheduling:
 *
 * - Stage 1 (Light Group, ~205 MB total): WD ConvNeXt v3 INT8 + A3 NudeNet 640m INT8 +
 *   A6 NSFW MobileNetV2 + C2 DBNet Text INT8 + C4 Anime Face YOLOv8n INT8 + C6 CAFormer-S36 Aesthetic INT8.
 * - Stage 2 (~90 MB): S3 SigLIP2 Vision INT8 (only opens after Stage 1 closes).
 * - Stage 3 (~279 MB): B3 RedRocket JTP-3 Hydra INT4 (only opens after Stage 2 closes).
 * - Search (~93 MB, on-demand with 30s idle release): Chinese-CLIP Text Q8 + `BertWordPieceTokenizer`.
 */
internal class ManagedCloseable(
    private val closeBlock: () -> Unit,
) {
    private val lock = Any()
    private var inFlight = 0
    private var closeRequested = false
    private var closed = false

    val isActive: Boolean
        get() = synchronized(lock) { !closeRequested && !closed }

    val activeCount: Int
        get() = synchronized(lock) { inFlight }

    val isClosed: Boolean
        get() = synchronized(lock) { closed }

    fun tryAcquire(): Boolean = synchronized(lock) {
        if (closeRequested || closed) return false
        inFlight++
        true
    }

    fun releaseUse() {
        val shouldCloseNow = synchronized(lock) {
            if (inFlight > 0) inFlight--
            if (closeRequested && inFlight == 0 && !closed) {
                closed = true
                true
            } else {
                false
            }
        }
        if (shouldCloseNow) {
            runCatching { closeBlock() }
        }
    }

    fun requestClose() {
        val shouldCloseNow = synchronized(lock) {
            if (closed) return
            closeRequested = true
            if (inFlight == 0) {
                closed = true
                true
            } else {
                false
            }
        }
        if (shouldCloseNow) {
            runCatching { closeBlock() }
        }
    }

    inline fun <T> useIfActive(block: () -> T): T? {
        if (!tryAcquire()) return null
        return try {
            block()
        } finally {
            releaseUse()
        }
    }
}

internal class ManagedOrtSession(
    val session: OrtSession,
    @Suppress("unused") val buffer: ByteBuffer?,
    val inputName: String,
) {
    private val guard = ManagedCloseable { session.close() }

    val isActive: Boolean
        get() = guard.isActive

    fun requestClose() {
        guard.requestClose()
    }

    inline fun <T> useSession(block: (session: OrtSession, inputName: String) -> T): T? =
        guard.useIfActive { block(session, inputName) }
}

open class AutoTagger(private val context: Context) {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    // Stage 1: Light Group
    @Volatile private var wdSlot: ManagedOrtSession? = null

    // v2 student_pro_q8 的附加输出（同一次前向即可拿到，供 JTP/门控/美学复用）
    @Volatile private var lastStudentJtp: FloatArray = FloatArray(0)
    @Volatile private var lastStudentGate: FloatArray = FloatArray(0)
    @Volatile private var lastStudentAesthetic: Float = 0f

    // Camie v2 可选插件（GPL-3.0，按需加载，用完可释放）
    @Volatile private var camieSlot: ManagedOrtSession? = null
    private var camieTagNames: List<String> = emptyList()
    private var camieHeadIndex: IntArray = IntArray(0)

    @Volatile private var nudeSlot: ManagedOrtSession? = null
    @Volatile private var nsfwSlot: ManagedOrtSession? = null
    @Volatile private var c2Slot: ManagedOrtSession? = null
    @Volatile private var c4Slot: ManagedOrtSession? = null

    // Stage 2: SigLIP2 Vision
    @Volatile private var siglipVisionSlot: ManagedOrtSession? = null

    /** B2 新增：DINOv2-Small 384 维视觉/差分塔。 */
    @Volatile private var dinoSlot: ManagedOrtSession? = null

    // Stage 3: B3 JTP-3 Hydra
    @Volatile private var jtpSlot: ManagedOrtSession? = null

    // On-Demand Text Search
    @Volatile private var siglipTextSlot: ManagedOrtSession? = null
    private var tokenizer: BertWordPieceTokenizer? = null
    private val textQueryCache = LruCache<String, FloatArray>(64)
    private val textReleaseLock = Any()
    private val idleExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "pictag-siglip-idle").apply { isDaemon = true }
    }
    private var pendingTextRelease: ScheduledFuture<*>? = null

    // Lightweight metadata
    private var wdTagNames: List<String> = emptyList()
    private var wdTagCategories: IntArray = IntArray(0)
    private var wdTagIndex: Map<String, Int> = emptyMap()
    private var jtpEntries: List<JtpTagEntry> = emptyList()
    private var jtpIndex: Map<String, Int> = emptyMap()
    private var catalog: TagCatalog? = null

    private var modelStatus: String = "未加载"
    private var lastRawStats: String = ""
    private var options: TaggingOptions = TaggingOptions()
    private var lastThreads: Int = 3

    open fun configure(options: TaggingOptions) {
        this.options = options
    }

    /** True only after Stage 1 native ORT sessions actually loaded on device. */
    open fun supportsAiBackfill(): Boolean = wdSlot?.isActive == true

    @Synchronized
    open fun ensureLoaded(onStatus: (String) -> Unit) {
        if (wdSlot?.isActive == true) return

        // Enforce 3-stage memory isolation: close heavy Stage 2 / Stage 3 / Search / Depth / Translate first.
        releaseSiglipVisionSession()
        releaseJtp3Session()
        releaseSiglipTextSession()
        runCatching { DepthEstimator.releaseSession() }
        runCatching { MarianTranslator.release() }

        onStatus("正在校验本地模型…")
        cleanupLegacyExtractedModels()

        ensureWdMetadataLoaded()

        val wdMapped = requireMappedAsset(ASSET_WD, WD_SHA256, "主识别模型 ConvNeXt v3")
        val c4Mapped = mapAssetBuffer(ASSET_C4, C4_SHA256)

        onStatus("正在初始化本地多模型引擎…")
        // 线程档位：8G=3、12G/16G+=4（骁龙/天玑/麒麟统一按物理内存分档，不依赖 SoC 型号）
        val threads = if (options.memoryTierGb > 0) {
            ThreadTier.threadsFor(options.memoryTierGb)
        } else {
            ThreadTier.threadsForCores(Runtime.getRuntime().availableProcessors())
        }
        lastThreads = threads

        val wdSessionCreated = createSessionFromBuffer(wdMapped, threads, allowAccel = true)
        wdSlot = ManagedOrtSession(wdSessionCreated, wdMapped, wdSessionCreated.inputNames.first())

        // 其余辅助模型（A3 NudeNet / A6 NSFW / C2 文字检测）改为门控命中后懒加载，
        // 避免点「开始打标」瞬间在原生堆集中分配大量张量工作区导致低内存设备 OOM/闪退。
        c4Mapped?.let { buf ->
            runCatching {
                val created = createPlainSessionFromBuffer(buf, threads)
                c4Slot = ManagedOrtSession(created, buf, created.inputNames.first())
            }.onFailure { releaseC4Session() }
        }

        val activeAux = listOfNotNull(c4Slot?.takeIf { it.isActive }?.let { "C4" }).joinToString("+")
        modelStatus = "零拷贝内存映射 · Student-Pro v2 (${wdTagNames.size}词条)" +
            (if (activeAux.isNotEmpty()) "+$activeAux" else "") +
            " + 按需辅助模型 · 多视野精细增强"
    }

    @Synchronized
    open fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = try {
        ensureLoaded(onStatus)
        true
    } catch (_: Exception) {
        false
    }

    @Synchronized
    open fun releaseHighSession() {
        // Multi-Crop TTA shares Stage 1 ConvNeXt v3 session; nothing extra to release here.
    }

    @Synchronized
    open fun ensureSiglipVisionOnly(onStatus: (String) -> Unit = {}): Boolean {
        if (siglipVisionSlot?.isActive == true) return true
        releaseStage1Sessions()
        releaseJtp3Session()
        releaseSiglipTextSession()
        runCatching { DepthEstimator.releaseSession() }
        runCatching { MarianTranslator.release() }
        return try {
            onStatus("正在加载画面语义索引模型 Chinese-CLIP…")
            val mapped = mapAssetBuffer(ASSET_SIGLIP_VISION, SIGLIP_VISION_SHA256) ?: return false
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val created = createPlainSessionFromBuffer(mapped, threads)
            siglipVisionSlot = ManagedOrtSession(created, mapped, created.inputNames.first())
            true
        } catch (_: Throwable) {
            releaseSiglipVisionSession()
            false
        }
    }

    @Synchronized
    open fun ensureJtp3Only(onStatus: (String) -> Unit = {}): Boolean {
        // v2：JTP 头已并入 student_pro_q8 的第二个输出，不再需要独立的 JTP-3 模型
        return try {
            ensureLoaded(onStatus)
            ensureJtpMetadataLoaded()
            wdSlot?.isActive == true
        } catch (_: Throwable) {
            false
        }
    }

    @Synchronized
    fun releaseWd14Session() {
        val old = wdSlot
        wdSlot = null
        old?.requestClose()
    }

    @Synchronized
    fun releaseStage1Sessions() {
        releaseWd14Session()
        releaseNudeSession()
        releaseNsfwSession()
        releaseC2Session()
        releaseC4Session()
    }

    /** 后台打标收到内存告警时仅通知可选辅助模型延迟释放，绝不销毁正在运行的主推理会话。 */
    @Synchronized
    fun releaseAuxSessionsOnly() {
        releaseCamieSession()
        releaseNudeSession()
        releaseNsfwSession()
        releaseC2Session()
        releaseSiglipTextSession()
    }

    @Synchronized
    private fun ensureNudeLoaded(): ManagedOrtSession? {
        nudeSlot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_NUDE, NUDE_SHA256) ?: return null
            val created = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { nudeSlot = it }
        }.onFailure {
            AppLogger.e("AutoTagger", "NudeNet 加载失败", it)
            releaseNudeSession()
        }.getOrNull()
    }

    @Synchronized
    private fun ensureNsfwLoaded(): ManagedOrtSession? {
        nsfwSlot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_A6, A6_SHA256) ?: return null
            val created = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { nsfwSlot = it }
        }.onFailure {
            AppLogger.e("AutoTagger", "A6 NSFW 加载失败", it)
            releaseNsfwSession()
        }.getOrNull()
    }

    @Synchronized
    private fun ensureC2Loaded(): ManagedOrtSession? {
        c2Slot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_C2, C2_SHA256) ?: return null
            val created = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { c2Slot = it }
        }.onFailure {
            AppLogger.e("AutoTagger", "C2 文字检测加载失败", it)
            releaseC2Session()
        }.getOrNull()
    }

    private fun releaseNudeSession() {
        val old = nudeSlot
        nudeSlot = null
        old?.requestClose()
    }

    @Synchronized
    fun releaseSiglipVisionSession() {
        val old = siglipVisionSlot
        siglipVisionSlot = null
        old?.requestClose()
    }

    @Synchronized
    fun releaseJtp3Session() {
        val old = jtpSlot
        jtpSlot = null
        old?.requestClose()
    }

    @Synchronized
    fun releaseSiglipTextSession() {
        synchronized(textReleaseLock) {
            pendingTextRelease?.cancel(false)
            pendingTextRelease = null
        }
        val old = siglipTextSlot
        siglipTextSlot = null
        old?.requestClose()
    }

    private fun releaseNsfwSession() {
        val old = nsfwSlot
        nsfwSlot = null
        old?.requestClose()
    }

    private fun releaseC2Session() {
        val old = c2Slot
        c2Slot = null
        old?.requestClose()
    }

    private fun releaseC4Session() {
        val old = c4Slot
        c4Slot = null
        old?.requestClose()
    }


    @Synchronized
    fun releaseAllSessions() {
        releaseStage1Sessions()
        releaseSiglipVisionSession()
        releaseDinoSession()
        releaseCamieSession()
        releaseJtp3Session()
        releaseSiglipTextSession()
    }

    private fun ensureWdMetadataLoaded() {
        if (wdTagNames.isEmpty()) {
            val csvBytes = readVerifiedAssetBytes(ASSET_WD_CSV, WD_CSV_SHA256)
                ?: throw IllegalStateException("主识别词表校验失败，请重新安装应用")
            val (names, cats) = readWdTagTable(csvBytes)
            require(names.size == WD_TAG_COUNT) {
                "主识别词表数量异常：${names.size}，应为 $WD_TAG_COUNT"
            }
            wdTagNames = names
            wdTagCategories = cats
            wdTagIndex = names.withIndex().associate { it.value to it.index }
        }
        if (catalog == null) {
            catalog = TagCatalog.load(context)
        }
    }

    private fun ensureJtpMetadataLoaded() {
        if (jtpEntries.isNotEmpty()) return
        val bytes = readVerifiedAssetBytes(ASSET_JTP_TAGS, JTP_TAGS_SHA256)
            ?: throw IllegalStateException("JTP-3 词表校验失败")
        val arr = JSONArray(String(bytes, Charsets.UTF_8))
        val list = ArrayList<JtpTagEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val idx = obj.optInt("index", i)
            if (idx != i) {
                throw IllegalStateException("JTP 词表索引不连续：第 $i 项 index=$idx")
            }
            val impsArr = obj.optJSONArray("implications")
            val imps = if (impsArr == null) {
                emptyList()
            } else {
                (0 until impsArr.length()).mapNotNull { j ->
                    impsArr.optString(j).takeIf { it.isNotBlank() }
                }
            }
            list += JtpTagEntry(
                tag = obj.getString("tag"),
                category = obj.optString("category", "general"),
                implications = imps,
            )
        }
        require(list.size == JTP_TAG_COUNT) {
            "JTP-3 词表数量异常：${list.size}，应为 $JTP_TAG_COUNT"
        }
        jtpEntries = list
        jtpIndex = list.withIndex().associate { it.value.tag to it.index }
    }

    private fun cleanupLegacyExtractedModels() {
        val legacyDir = File(context.filesDir, "models")
        if (legacyDir.exists()) {
            runCatching { legacyDir.deleteRecursively() }
        }
    }

    private fun requireMappedAsset(assetPath: String, expectedSha256: String, label: String): ByteBuffer =
        mapAssetBuffer(assetPath, expectedSha256)
            ?: throw IllegalStateException("${label}校验失败或未正确打包，请重新安装 APK")

    /** Encodes a user search query into a 768-dim L2-normalized SigLIP2 vector on demand. */
    @Synchronized
    open fun encodeTextQuery(query: String): FloatArray? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val normalizedKey = trimmed.lowercase()
        textQueryCache.get(normalizedKey)?.let {
            scheduleTextSessionIdleRelease()
            return it
        }
        return try {
            val tok = tokenizer ?: BertWordPieceTokenizer.load(context).also { tokenizer = it }
            if (siglipTextSlot?.isActive != true) {
                val mapped = mapAssetBuffer(ASSET_SIGLIP_TEXT, SIGLIP_TEXT_SHA256) ?: return null
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                val created = createPlainSessionFromBuffer(mapped, threads)
                siglipTextSlot = ManagedOrtSession(created, mapped, "input_ids")
            }
            val slot = siglipTextSlot ?: return null
            // BERT WordPiece：input_ids + attention_mask 两个 int64 输入，长度固定 52
            val encoded = tok.encode(normalizedKey, BertWordPieceTokenizer.DEFAULT_MAX_LENGTH)
            val pooled = slot.useSession { session, _ ->
                val idsTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(encoded.inputIds),
                    longArrayOf(1, encoded.inputIds.size.toLong()),
                )
                val maskTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(encoded.attentionMask),
                    longArrayOf(1, encoded.attentionMask.size.toLong()),
                )
                try {
                    session.run(
                        mapOf("input_ids" to idsTensor, "attention_mask" to maskTensor),
                        setOf("text_embeds"),
                    ).use { result ->
                        val outTensor = result.get("text_embeds").orElse(result.get(0)) as OnnxTensor
                        val buf = outTensor.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    idsTensor.close()
                    maskTensor.close()
                }
            } ?: return null
            val normed = AiFeatureCodec.l2Normalize(pooled)
            textQueryCache.put(normalizedKey, normed)
            scheduleTextSessionIdleRelease()
            normed
        } catch (_: Throwable) {
            null
        }
    }

    private fun scheduleTextSessionIdleRelease() {
        synchronized(textReleaseLock) {
            pendingTextRelease?.cancel(false)
            pendingTextRelease = idleExecutor.schedule(
                { releaseSiglipTextSession() },
                30L,
                TimeUnit.SECONDS,
            )
        }
    }

    /** P0 #4：包一层耗时/异常日志，真正的识别逻辑在 [tagImageUnlogged]。 */
    open fun tagImage(
        file: File,
        displayName: String,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        val started = SystemClock.elapsedRealtime()
        return try {
            tagImageUnlogged(file, displayName, onStage).also {
                AppLogger.model("AutoTagger", "tagImage", "infer", SystemClock.elapsedRealtime() - started)
            }
        } catch (e: Exception) {
            AppLogger.model("AutoTagger", "tagImage", "infer_failed", SystemClock.elapsedRealtime() - started, e)
            throw e
        }
    }

    /** Stage 1 image analysis: ConvNeXt v3 + Multi-Crop TTA + A3 + A6 + C2 + C4 + C6 (plus animated GIF sampling). */
    private fun tagImageUnlogged(
        file: File,
        displayName: String,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val gifInfo = GifHeaderParser.inspect(file)
        if (gifInfo.isGif && gifInfo.frameCount > 1) {
            return tagAnimatedGif(file, displayName, gifInfo, onStage)
        }
        onStage("正在解码图片…", TaggingStageWeights.DECODE)
        val rawDecoded = if (gifInfo.isGif) {
            decodeGifFrameAt(file, 0, 2048)
        } else {
            decodeBitmap(file)
        } ?: throw IllegalStateException("无法解码图片")
        val decoded = if (gifInfo.isGif) compositeOnWhite(rawDecoded) else rawDecoded
        val bitmap = limitBitmap(decoded, 2048)
        return try {
            onStage("正在识别主画面特征…", TaggingStageWeights.MAIN_MODEL)
            val (wdProbs, fullScores) = runWdConvNext(bitmap)
            // c6 已移除：直接复用 student_pro 自带的 aesthetic_score（同一路输出，精度不变）。
            val studentAesthetic = lastStudentAesthetic
            var fusedScores: MutableMap<String, Float> = HashMap(fullScores)
            var usedHigh = false

            // 批量打标默认关闭多视野裁剪：这是批量提速最大的一刀。
            // 只有单图手动「精标」（manualPrecise && HIGH）才跑 TTA。
            val shouldRunTta = if (!TaggingGates.shouldRunMultiCrop(options.mode, options.manualPrecise)) {
                false
            } else when (options.mode) {
                TaggingMode.HIGH -> true
                TaggingMode.FAST -> false
                TaggingMode.CASCADE -> {
                    val fastMatches = catalog!!.mapScores(
                        scores = fullScores,
                        thresholdOverrides = options.thresholdOverrides,
                        profile = options.profile,
                        sensitivity = options.sensitivity,
                        includeCharacterTags = options.includeCharacterTags,
                    )
                    val ratio = maxOf(bitmap.width, bitmap.height).toFloat() /
                        minOf(bitmap.width, bitmap.height).coerceAtLeast(1)
                    val specificCount = fastMatches.count {
                        it.first.id !in TagCatalog.GENERIC_FILLER_IDS
                    }
                    val best = fastMatches.maxOfOrNull { it.second } ?: 0f
                    ratio >= 1.35f || specificCount < 4 || best < CASCADE_THRESHOLD
                }
            }

            if (shouldRunTta) {
                val crops = extractDetailCrops(bitmap)
                if (crops.isNotEmpty()) {
                    usedHigh = true
                    val cropScores = mutableListOf<Map<String, Float>>()
                    try {
                        crops.forEachIndexed { idx, crop ->
                            onStage(
                                "多视野局部增强识别 (${idx + 1}/${crops.size})…",
                                TaggingStageWeights.detailCrop(idx + 1, crops.size),
                            )
                            cropScores += runWdConvNext(crop).second
                        }
                    } finally {
                        crops.forEach { it.recycle() }
                    }
                    fusedScores = mergeMultiCropScores(fullScores, cropScores)
                }
            }

            // v2 Camie 双模型融合：16G+ 全量；8G/12G 按路由触发或串行高精开关
            if (shouldRunCamie(fusedScores)) {
                onStage("正在运行高精融合模型…", TaggingStageWeights.CAMIE_FUSION)
                val camieProbs = runCamie(bitmap)
                if (camieProbs != null) {
                    fusedScores = HashMap(
                        fuseDanbooruScores(fusedScores, camieScoresByName(camieProbs))
                    )
                }
                // 8G/12G 串行策略：融合完立即释放，避免两个大模型同时常驻
                if (options.memoryTierGb < 16) releaseCamieSession()
            }

            onStage("正在检测私密分级与身体细节…", TaggingStageWeights.NUDE_DETECT)
            // 门控：只有在门控分或内容标签提示「可能涉敏」时才跑 640 检测，普通图直接跳过。
            val nudeDetections = if (TaggingGates.shouldRunNudeNet(lastStudentGate, fusedScores)) {
                runNudeDetections(bitmap)
            } else {
                NudeDetections()
            }
            applyNudeDetections(fusedScores, nudeDetections)
            val a6Explicit = if (lastStudentGate.isNotEmpty()) {
                lastStudentGate[0]
            } else {
                runNsfwMobileNet(bitmap)
            }

            onStage("正在分析文字气泡、人脸焦点与画质…", TaggingStageWeights.SIDE_MODELS)
            // 门控：文字检测只在可能含气泡/文字时才跑（普通图直接跳过）。
            val gateNow = lastStudentGate
            val c2Result = if (TaggingGates.shouldRunTextDetector(gateNow, fusedScores)) {
                runC2TextDetector(bitmap)
            } else {
                C2TextResult()
            }
            val c4Result = runC4AnimeFace(bitmap)
            // 已移除 c6_aesthetic_q8：直接复用 student_pro 输出的美学分。
            val aestheticScore = studentAesthetic
            val blockSig = AiFeatureCodec.computeBlockSignature(bitmap, c2Result.cellBoxes)

            onStage("正在汇总领域标签…", TaggingStageWeights.FINALIZE)
            val mapped = catalog!!.mapScoresDetailed(
                scores = fusedScores,
                thresholdOverrides = options.thresholdOverrides,
                profile = options.profile,
                sensitivity = options.sensitivity,
                includeCharacterTags = options.includeCharacterTags,
                maxTags = options.clampedMaxTags,
            )
            val gifMatches = if (gifInfo.isGif) {
                listOfNotNull(catalog!!.byId["animated_gif"]?.let { it to 0.96f })
            } else {
                emptyList()
            }
            val filenameMatches = catalog!!.filenameTags(displayName)
            val mergedPairs = mergeTagPairs(
                matches = gifMatches + filenameMatches + mapped.matched,
                maxTags = options.clampedMaxTags,
            )
            val wdExplicit = fusedScores["explicit"] ?: 0f
            val isR18 = computeFusedR18(wdExplicit, nudeDetections.explicitMax, a6Explicit)
            TaggingResult(
                tags = mergedPairs.map { it.first },
                isR18 = isR18,
                usedHighAccuracy = usedHigh,
                tagConfidences = mergedPairs.toMap(),
                memoryDowngraded = false,
                wdRawProbs = wdProbs,
                wdCategories = wdTagCategories,
                blockHash = blockSig,
                faceCenterX = c4Result.centerX,
                faceCenterY = c4Result.centerY,
                faceBoxNorm = c4Result.boxNorm,
                faceCount = c4Result.faceCount,
                aestheticScore = aestheticScore,
                textRatio = c2Result.textRatio,
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun tagAnimatedGif(
        file: File,
        displayName: String,
        gifInfo: GifInfo,
        onStage: (String, Float) -> Unit,
    ): TaggingResult {
        val tagScores = HashMap<String, Float>()
        val tagHits = HashMap<String, Int>()
        var framesSeen = 0
        var isR18 = false
        var usedHigh = false
        var lastSignature: IntArray? = null

        var bestFrameProbs: FloatArray? = null
        var bestFrameBitmap: Bitmap? = null
        var bestFrameEnergy = -1f
        var bestFrameBlockHash: ByteArray? = null
        var bestFace = C4FaceResult()
        var bestAesthetic = 0f
        var bestTextRatio = 0f
        var repJpeg: ByteArray? = null

        val durationMs = gifInfo.totalDurationMs.coerceAtLeast(400)
        val sampleCount = if (options.videoKeyframes) 4 else 6
        val sampleTimesMs = (0 until sampleCount).map { idx ->
            ((idx + 0.5) * durationMs / sampleCount).toInt().coerceIn(0, (durationMs - 1).coerceAtLeast(0))
        }

        @Suppress("DEPRECATION")
        val movie = runCatching { android.graphics.Movie.decodeFile(file.absolutePath) }
            .getOrNull()
            ?.takeIf { it.width() > 0 && it.height() > 0 }
        var fallbackDecoded = false

        try {
            for (index in sampleTimesMs.indices) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
                val baseFrac = 0.05f + 0.78f * index / sampleTimesMs.size
                onStage("读取动图关键帧 ${index + 1}/${sampleTimesMs.size}…", baseFrac)
                val frame = if (movie != null) {
                    drawMovieFrameAt(movie, sampleTimesMs[index], 640)
                } else {
                    if (fallbackDecoded) break
                    fallbackDecoded = true
                    decodeStaticGifFallback(file, 640) ?: break
                }
                val limited = limitBitmap(frame, 640)
                try {
                    val sig = computeFrameSignature(limited)
                    val skip = shouldSkipVideoFrame(
                        isFlat = isFlatFrame(sig),
                        isNearDuplicate = framesSeen > 0 && isNearDuplicateFrame(sig, lastSignature),
                        framesAnalysed = framesSeen,
                        isLastSample = index == sampleTimesMs.lastIndex,
                    )
                    if (skip) continue
                    lastSignature = sig
                    framesSeen++

                    onStage("识别动图关键帧 ${index + 1}/${sampleTimesMs.size}…", baseFrac + 0.05f)
                    val (wdProbs, fullScores) = runWdConvNext(limited)
                    val fusedScores: MutableMap<String, Float> = if (options.mode == TaggingMode.HIGH && framesSeen == 1) {
                        val crops = extractDetailCrops(limited).take(1)
                        if (crops.isNotEmpty()) {
                            usedHigh = true
                            val cropScores = try {
                                crops.map { runWdConvNext(it).second }
                            } finally {
                                crops.forEach { it.recycle() }
                            }
                            mergeMultiCropScores(fullScores, cropScores)
                        } else {
                            HashMap(fullScores)
                        }
                    } else {
                        HashMap(fullScores)
                    }

                    val a6Explicit = runNsfwMobileNet(limited)
                    val needsNudeCheck = a6Explicit >= 0.18f ||
                        (fusedScores["explicit"] ?: 0f) >= 0.18f ||
                        (fusedScores["questionable"] ?: 0f) >= 0.35f
                    val nudeDetections = if (needsNudeCheck) runNudeDetections(limited) else NudeDetections()
                    applyNudeDetections(fusedScores, nudeDetections)

                    if (computeFusedR18(fusedScores["explicit"] ?: 0f, nudeDetections.explicitMax, a6Explicit)) {
                        isR18 = true
                    }

                    val mapped = catalog!!.mapScoresDetailed(
                        scores = fusedScores,
                        thresholdOverrides = options.thresholdOverrides,
                        profile = options.profile,
                        sensitivity = options.sensitivity,
                        includeCharacterTags = options.includeCharacterTags,
                    )
                    for ((definition, confidence) in mapped.matched) {
                        tagScores[definition.id] = maxOf(tagScores[definition.id] ?: 0f, confidence)
                        tagHits[definition.id] = (tagHits[definition.id] ?: 0) + 1
                    }

                    val energy = mapped.matched.sumOf { it.second.toDouble() }.toFloat() +
                        mapped.matched.size * 0.04f
                    if (bestFrameBitmap == null || energy > bestFrameEnergy) {
                        bestFrameEnergy = energy
                        bestFrameProbs = wdProbs
                        bestAesthetic = lastStudentAesthetic
                        bestFrameBitmap?.recycle()
                        bestFrameBitmap = limited.copy(Bitmap.Config.ARGB_8888, false)
                    }
                } finally {
                    if (limited !== frame) frame.recycle()
                    limited.recycle()
                }
            }

            val rep = bestFrameBitmap ?: throw IllegalStateException("无法解码动图帧")
            onStage("提取动图画质与特征…", 0.90f)
            val c2Result = runC2TextDetector(rep)
            bestTextRatio = c2Result.textRatio
            bestFace = runC4AnimeFace(rep)
            if (bestAesthetic <= 0f) {
                bestAesthetic = studentAestheticOf(rep)
            }
            bestFrameBlockHash = AiFeatureCodec.computeBlockSignature(rep, c2Result.cellBoxes)
            repJpeg = runCatching {
                val thumb256 = Bitmap.createScaledBitmap(rep, 256, 256, true)
                try {
                    ByteArrayOutputStream().use { bos ->
                        thumb256.compress(Bitmap.CompressFormat.JPEG, 85, bos)
                        bos.toByteArray()
                    }
                } finally {
                    if (thumb256 !== rep) thumb256.recycle()
                }
            }.getOrNull()
        } finally {
            bestFrameBitmap?.recycle()
        }

        onStage("汇总动图多帧标签…", 0.97f)
        val minHits = if (framesSeen >= 4) 2 else 1
        val modelMatches = tagScores.entries
            .filter { (id, confidence) ->
                (tagHits[id] ?: 0) >= minHits || confidence >= 0.65f
            }
            .mapNotNull { (id, confidence) ->
                catalog!!.byId[id]?.let { it to confidence }
            }
        val gifSelfTag = listOfNotNull(catalog!!.byId["animated_gif"]?.let { it to 0.98f })
        val mergedPairs = mergeTagPairs(
            matches = gifSelfTag + catalog!!.filenameTags(displayName) + modelMatches,
            maxTags = options.clampedMaxTags,
        )
        return TaggingResult(
            tags = mergedPairs.map { it.first },
            isR18 = isR18,
            usedHighAccuracy = usedHigh,
            tagConfidences = mergedPairs.toMap(),
            memoryDowngraded = false,
            wdRawProbs = bestFrameProbs,
            wdCategories = wdTagCategories,
            blockHash = bestFrameBlockHash,
            faceCenterX = bestFace.centerX,
            faceCenterY = bestFace.centerY,
            faceBoxNorm = bestFace.boxNorm,
            faceCount = bestFace.faceCount,
            aestheticScore = bestAesthetic,
            textRatio = bestTextRatio,
            videoRepJpeg = repJpeg,
        )
    }

    open fun tagVideo(
        file: File,
        displayName: String,
        fallbackDurationMs: Long?,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在读取视频信息…", 0.02f)
            retriever.setDataSource(file.absolutePath)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, onStage)
        } finally {
            retriever.release()
        }
    }

    open fun tagVideoUri(
        uri: Uri,
        displayName: String,
        fallbackDurationMs: Long?,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在读取视频信息…", 0.02f)
            retriever.setDataSource(context, uri)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, onStage)
        } finally {
            retriever.release()
        }
    }

    open fun tagVideoDataSource(
        dataSource: MediaDataSource,
        displayName: String,
        fallbackDurationMs: Long?,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在流式解析视频帧…", 0.02f)
            retriever.setDataSource(dataSource)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, onStage)
        } finally {
            retriever.release()
        }
    }

    /** Stage 2: Extract 768-dim Float16 SigLIP2 vector from a cached 256px representative JPEG frame. */
    open fun extractSiglipForEncodedFrame(encodedBytes: ByteArray): ByteArray? {
        if (siglipVisionSlot?.isActive != true || encodedBytes.isEmpty()) return null
        val decoded = BitmapFactory.decodeByteArray(encodedBytes, 0, encodedBytes.size) ?: return null
        return try {
            runSiglipVision(decoded)?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
        } finally {
            decoded.recycle()
        }
    }

    /** B2：按需加载 DINOv2-Small（384 维），不占用语义塔的会话。 */
    @Synchronized
    open fun ensureDinoVisionOnly(onStatus: (String) -> Unit = {}): Boolean {
        if (dinoSlot?.isActive == true) return true
        runCatching { DepthEstimator.releaseSession() }
        runCatching { MarianTranslator.release() }
        return try {
            onStatus("正在加载视觉/差分特征模型 DINOv2…")
            val mapped = mapAssetBuffer(ASSET_DINOV2, DINOV2_SHA256) ?: return false
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val created = createPlainSessionFromBuffer(mapped, threads)
            dinoSlot = ManagedOrtSession(created, mapped, created.inputNames.first())
            true
        } catch (_: Throwable) {
            releaseDinoSession()
            false
        }
    }

    @Synchronized
    fun releaseDinoSession() {
        val old = dinoSlot
        dinoSlot = null
        old?.requestClose()
    }

    /** B2：提取 384 维 DINOv2 视觉/差分向量（Float16）。 */
    open fun extractDinoForImage(file: File): ByteArray? {
        if (dinoSlot?.isActive != true) return null
        val gifInfo = GifHeaderParser.inspect(file)
        val decoded = if (gifInfo.isGif) {
            decodeGifFrameAt(file, (gifInfo.totalDurationMs * 0.45f).toInt(), 1024)
        } else {
            decodeBitmap(file, maxSize = 1024)
        } ?: return null
        return try {
            runDinoVision(decoded)?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
        } finally {
            decoded.recycle()
        }
    }

    /** Stage 2: Extract 512-dim Float16 semantic (Chinese-CLIP) vector from image file. */
    open fun extractSiglipForImage(file: File): ByteArray? {
        if (siglipVisionSlot?.isActive != true) return null
        val gifInfo = GifHeaderParser.inspect(file)
        val decoded = if (gifInfo.isGif) {
            decodeGifFrameAt(file, (gifInfo.totalDurationMs * 0.45f).toInt(), 1024)
        } else {
            decodeBitmap(file, maxSize = 1024)
        } ?: return null
        return try {
            runSiglipVision(decoded)?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
        } finally {
            decoded.recycle()
        }
    }

    /** Stage 2: Extract 768-dim Float16 SigLIP2 vector from midpoint video frame. */
    open fun extractSiglipForVideo(file: File, fallbackDurationMs: Long?): ByteArray? {
        if (siglipVisionSlot?.isActive != true) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            extractSiglipFromRetriever(retriever, fallbackDurationMs)
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    open fun extractSiglipForVideoUri(uri: Uri, fallbackDurationMs: Long?): ByteArray? {
        if (siglipVisionSlot?.isActive != true) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            extractSiglipFromRetriever(retriever, fallbackDurationMs)
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    open fun extractSiglipForVideoDataSource(dataSource: MediaDataSource, fallbackDurationMs: Long?): ByteArray? {
        if (siglipVisionSlot?.isActive != true) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(dataSource)
            extractSiglipFromRetriever(retriever, fallbackDurationMs)
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun extractSiglipFromRetriever(
        retriever: MediaMetadataRetriever,
        fallbackDurationMs: Long?,
    ): ByteArray? {
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: fallbackDurationMs ?: 0L
        val timeUs = if (durationMs > 0) (durationMs * 1000L) / 3L else 0L
        val frame = extractVideoFrame(retriever, timeUs, 256, 256) ?: return null
        return try {
            runSiglipVision(frame)?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
        } finally {
            frame.recycle()
        }
    }

    /**
     * Stage 3: Run B3 JTP-3 Hydra on an image, fuse with reconstructed WD sparse scores,
     * and return updated tags + merged WD/JTP sparse vector.
     */
    open fun runJtp3ForImage(
        file: File,
        displayName: String,
        existingFeature: MediaAiFeatureEntity?,
        existingIsR18: Boolean,
    ): JtpStageOutput? {
        if (wdSlot?.isActive != true) ensureLoaded {}
        val gifInfo = GifHeaderParser.inspect(file)
        val decoded = if (gifInfo.isGif) {
            decodeGifFrameAt(file, (gifInfo.totalDurationMs * 0.45f).toInt(), 1536)
        } else {
            decodeBitmap(file, maxSize = 1536)
        } ?: return null
        val jtpProbs = try {
            // v2：直接复用 student_pro_q8 的 jtp_probs（同一张 448 白底图），不再单跑 JTP-3
            runCatching {
                runWdConvNext(decoded)
                lastStudentJtp
            }.getOrNull()?.takeIf { it.size == jtpEntries.size }
        } finally {
            decoded.recycle()
        } ?: return null

        val jtpScores = buildJtpScoreMap(jtpProbs)
        val wdSparseScores = decodeWdScoreMapFromSparse(existingFeature?.wdJtpSparse)

        val mapped = catalog!!.mapScoresDetailed(
            scores = wdSparseScores,
            thresholdOverrides = options.thresholdOverrides,
            profile = options.profile,
            sensitivity = options.sensitivity,
            includeCharacterTags = options.includeCharacterTags,
            jtpScores = jtpScores,
            maxTags = options.clampedMaxTags,
        )
        val gifMatches = if (gifInfo.isGif) {
            listOfNotNull(catalog!!.byId["animated_gif"]?.let { it to 0.98f })
        } else {
            emptyList()
        }
        val filenameMatches = catalog!!.filenameTags(displayName)
        val mergedPairs = mergeTagPairs(
            matches = gifMatches + filenameMatches + mapped.matched,
            maxTags = options.clampedMaxTags,
        )
        val mergedWdAndJtpSparse = mergeSparseWithJtp(existingFeature?.wdJtpSparse, jtpProbs)
        val jtpExplicit = maxOf(jtpScores["explicit"] ?: 0f, jtpScores["genitals"] ?: 0f)
        val isR18 = existingIsR18 || jtpExplicit >= 0.78f
        return JtpStageOutput(
            fusedTags = mergedPairs.map { it.first },
            fusedConfidences = mergedPairs.toMap(),
            isR18 = isR18,
            jtpRawProbs = jtpProbs,
            wdJtpSparse = mergedWdAndJtpSparse,
        )
    }

    private fun decodeWdScoreMapFromSparse(wdJtpSparse: ByteArray?): Map<String, Float> {
        if (wdJtpSparse == null || wdJtpSparse.size < 6 || wdTagNames.isEmpty()) return emptyMap()
        val out = HashMap<String, Float>()
        val count = wdJtpSparse.size / 6
        val bb = ByteBuffer.wrap(wdJtpSparse).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val key = bb.int
            val w = AiFeatureCodec.halfToFloat(bb.short)
            if (key in 0 until wdTagNames.size) {
                out[wdTagNames[key]] = w.coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun mergeSparseWithJtp(existingSparse: ByteArray?, jtpProbs: FloatArray): ByteArray {
        val wdReconstructed = if (wdTagNames.isNotEmpty() && existingSparse != null && existingSparse.size >= 6) {
            FloatArray(wdTagNames.size).also { arr ->
                val bb = ByteBuffer.wrap(existingSparse).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until existingSparse.size / 6) {
                    val key = bb.int
                    val w = AiFeatureCodec.halfToFloat(bb.short)
                    if (key in arr.indices) arr[key] = w
                }
            }
        } else {
            null
        }
        return AiFeatureCodec.encodeSparseTags(
            wdProbs = wdReconstructed,
            jtpProbs = jtpProbs,
            wdCategories = wdTagCategories,
            jtpCategories = { idx -> jtpEntries.getOrNull(idx)?.category },
        )
    }

    private fun tagVideoFromRetriever(
        retriever: MediaMetadataRetriever,
        displayName: String,
        fallbackDurationMs: Long?,
        onStage: (String, Float) -> Unit,
    ): TaggingResult {
        val tagScores = HashMap<String, Float>()
        val tagHits = HashMap<String, Int>()
        var framesSeen = 0
        var isR18 = false
        var usedHigh = false
        var lastSignature: IntArray? = null
        var prevTopIds: Set<String>? = null
        var stableHitStreak = 0

        var bestFrameProbs: FloatArray? = null
        var bestFrameBitmap: Bitmap? = null
        var bestFrameEnergy = -1f
        var bestFrameBlockHash: ByteArray? = null
        var bestFace = C4FaceResult()
        var bestAesthetic = 0f

        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: fallbackDurationMs ?: 0L
        val videoWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull() ?: 0
        val videoHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull() ?: 0
        val frameWidth: Int
        val frameHeight: Int
        if (videoWidth > 0 && videoHeight > 0) {
            // Models only take <= 448px; hardware sync-frame decode at <= 512px avoids CPU 1080p scaling bottleneck.
            val scale = minOf(1f, 512f / maxOf(videoWidth, videoHeight))
            frameWidth = (videoWidth * scale).toInt().coerceAtLeast(1)
            frameHeight = (videoHeight * scale).toInt().coerceAtLeast(1)
        } else {
            frameWidth = 0
            frameHeight = 0
        }
        val targetFrameCount = if (options.videoKeyframes) {
            when {
                durationMs in 1..14_999 -> 3
                durationMs in 15_000..89_999 -> 4
                else -> 5
            }
        } else {
            8
        }
        val frameTimes = sampleTimesUs(durationMs, targetFrameCount)

        var repJpeg: ByteArray? = null
        try {
            for (index in frameTimes.indices) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
                val timeUs = frameTimes[index]
                val base = 0.05f + 0.80f * index / frameTimes.size
                onStage("读取视频关键帧 ${index + 1}/${frameTimes.size}…", base)
                val frame = extractVideoFrame(retriever, timeUs, frameWidth, frameHeight)
                    ?: continue
                val limited = limitBitmap(frame, 512)
                try {
                    val sig = computeFrameSignature(limited)
                    val skip = shouldSkipVideoFrame(
                        isFlat = isFlatFrame(sig),
                        isNearDuplicate = framesSeen > 0 && isNearDuplicateFrame(sig, lastSignature),
                        framesAnalysed = framesSeen,
                        isLastSample = index == frameTimes.lastIndex,
                    )
                    if (skip) continue
                    lastSignature = sig
                    framesSeen++

                    onStage("识别视频关键帧 ${index + 1}/${frameTimes.size}…", base + 0.04f)
                    val (wdProbs, fullScores) = runWdConvNext(limited)
                    val fusedScores: MutableMap<String, Float> = if (options.mode == TaggingMode.HIGH && framesSeen <= 2) {
                        val crops = extractDetailCrops(limited).take(1)
                        if (crops.isNotEmpty()) {
                            usedHigh = true
                            val cropScores = try {
                                crops.map { runWdConvNext(it).second }
                            } finally {
                                crops.forEach { it.recycle() }
                            }
                            mergeMultiCropScores(fullScores, cropScores)
                        } else {
                            HashMap(fullScores)
                        }
                    } else {
                        HashMap(fullScores)
                    }

                    // A6 fast gate (224px, ~8ms) decides whether 640px NudeNet YOLO needs to run on this frame.
                    val a6Explicit = runNsfwMobileNet(limited)
                    val needsNudeCheck = a6Explicit >= 0.18f ||
                        (fusedScores["explicit"] ?: 0f) >= 0.18f ||
                        (fusedScores["questionable"] ?: 0f) >= 0.35f
                    val nudeDetections = if (needsNudeCheck) runNudeDetections(limited) else NudeDetections()
                    applyNudeDetections(fusedScores, nudeDetections)

                    if (computeFusedR18(fusedScores["explicit"] ?: 0f, nudeDetections.explicitMax, a6Explicit)) {
                        isR18 = true
                    }

                    val mapped = catalog!!.mapScoresDetailed(
                        scores = fusedScores,
                        thresholdOverrides = options.thresholdOverrides,
                        profile = options.profile,
                        sensitivity = options.sensitivity,
                        includeCharacterTags = options.includeCharacterTags,
                    )
                    for ((definition, confidence) in mapped.matched) {
                        tagScores[definition.id] = maxOf(tagScores[definition.id] ?: 0f, confidence)
                        tagHits[definition.id] = (tagHits[definition.id] ?: 0) + 1
                    }

                    val energy = mapped.matched.sumOf { it.second.toDouble() }.toFloat() +
                        mapped.matched.size * 0.04f
                    if (bestFrameBitmap == null || energy > bestFrameEnergy) {
                        bestFrameEnergy = energy
                        bestFrameProbs = wdProbs
                        bestAesthetic = lastStudentAesthetic
                        bestFrameBitmap?.recycle()
                        bestFrameBitmap = limited.copy(Bitmap.Config.ARGB_8888, false)
                    }

                    // Early exit when video frames stabilize (loops/static camera/Live2D) after >= 2 distinct frames.
                    val curTopIds = mapped.matched.take(8).mapTo(HashSet()) { it.first.id }
                    val prevIds = prevTopIds
                    if (framesSeen >= 2 && prevIds != null && prevIds.isNotEmpty() && curTopIds.isNotEmpty()) {
                        val overlap = curTopIds.count { it in prevIds }.toFloat() / curTopIds.size
                        if (overlap >= 0.80f) {
                            stableHitStreak++
                            if (stableHitStreak >= 1 && framesSeen >= 2 && targetFrameCount >= 4) {
                                break
                            }
                        }
                    }
                    prevTopIds = curTopIds
                } finally {
                    if (limited !== frame) frame.recycle()
                    limited.recycle()
                }
            }

            bestFrameBitmap?.let { rep ->
                onStage("提取视频封面特征与画质评分…", 0.90f)
                if (bestAesthetic <= 0f) {
                    bestAesthetic = studentAestheticOf(rep)
                }
                bestFace = runC4AnimeFace(rep)
                bestFrameBlockHash = AiFeatureCodec.computeBlockSignature(rep, emptyList())
                repJpeg = runCatching {
                    val thumb256 = Bitmap.createScaledBitmap(rep, 256, 256, true)
                    try {
                        ByteArrayOutputStream().use { bos ->
                            thumb256.compress(Bitmap.CompressFormat.JPEG, 85, bos)
                            bos.toByteArray()
                        }
                    } finally {
                        if (thumb256 !== rep) thumb256.recycle()
                    }
                }.getOrNull()
            }
        } finally {
            bestFrameBitmap?.recycle()
        }

        onStage("正在汇总视频标签…", 0.97f)
        val minHits = if (framesSeen >= 4) 2 else 1
        val modelMatches = tagScores.entries
            .filter { (id, confidence) ->
                (tagHits[id] ?: 0) >= minHits || confidence >= 0.68f
            }
            .mapNotNull { (id, confidence) ->
                catalog!!.byId[id]?.let { it to confidence }
            }
        val mergedPairs = mergeTagPairs(
            matches = catalog!!.filenameTags(displayName) + modelMatches,
            maxTags = options.clampedMaxTags,
        )
        return TaggingResult(
            tags = mergedPairs.map { it.first },
            isR18 = isR18,
            usedHighAccuracy = usedHigh,
            tagConfidences = mergedPairs.toMap(),
            memoryDowngraded = false,
            wdRawProbs = bestFrameProbs,
            wdCategories = wdTagCategories,
            blockHash = bestFrameBlockHash,
            faceCenterX = bestFace.centerX,
            faceCenterY = bestFace.centerY,
            faceBoxNorm = bestFace.boxNorm,
            faceCount = bestFace.faceCount,
            aestheticScore = bestAesthetic,
            textRatio = 0f,
            videoRepJpeg = repJpeg,
        )
    }

    internal fun computeFusedR18(wdExplicit: Float, nudeExplicit: Float, a6Explicit: Float): Boolean =
        wdExplicit >= TagCatalog.R18_THRESHOLD ||
            nudeExplicit >= TagCatalog.R18_THRESHOLD ||
            a6Explicit >= 0.72f ||
            (a6Explicit >= 0.48f && maxOf(wdExplicit, nudeExplicit) >= 0.30f)

    private fun extractVideoFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        frameWidth: Int,
        frameHeight: Int,
    ): Bitmap? {
        if (frameWidth > 0 && frameHeight > 0) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                frameWidth,
                frameHeight,
            )?.let { return it }
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                frameWidth,
                frameHeight,
            )?.let { return it }
        }
        return retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
    }

    private fun sampleTimesUs(durationMs: Long, frameCount: Int): List<Long> {
        if (durationMs <= 0) return listOf(0L)
        val durationUs = durationMs * 1000
        return (0 until frameCount).map { index ->
            ((index + 0.5) * durationUs / frameCount).toLong()
        }
    }

    /**
     * 辅助模型会话（Camie / NudeNet / CLIP / DINOv2 / c2 / c4 / A6）。
     *
     * 走标准 ORT CPU EP，并关闭 intra_op 自旋等待以减少多线程争抢和发热。
     * 不启用 XNNPACK EP（部分 QDQ / 动态形状模型在 ARM64 上经 XNNPACK 会触发原生层异常或额外打包开销）。
     */
    private fun createPlainSessionFromBuffer(buffer: ByteBuffer, threads: Int): OrtSession =
        createSessionFromBuffer(buffer, threads, allowAccel = false)

    private fun createSessionFromBuffer(
        buffer: ByteBuffer,
        threads: Int,
        allowAccel: Boolean,
    ): OrtSession {
        fun make(cpuOnly: Boolean): OrtSession {
            val sessionOptions = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
                if (options.optimizeGraph) {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setMemoryPatternOptimization(true)
                }
                if (!cpuOnly && allowAccel) {
                    when (options.acceleration) {
                        TaggingAcceleration.NNAPI -> runCatching { addNnapi() }
                        TaggingAcceleration.QNN -> runCatching { addQnn(mapOf("backend_type" to "htp")) }
                        TaggingAcceleration.CPU -> Unit
                    }
                }
            }
            return try {
                env.createSession(buffer.duplicate(), sessionOptions).also { sessionOptions.close() }
            } catch (e: Throwable) {
                sessionOptions.close()
                throw e
            }
        }
        val label = "session(${buffer.remaining() / 1048576}MiB accel=${options.acceleration})"
        val started = SystemClock.elapsedRealtime()
        return try {
            make(cpuOnly = false).also {
                AppLogger.model("AutoTagger", label, "load", SystemClock.elapsedRealtime() - started)
            }
        } catch (e: Throwable) {
            if (e is java.util.concurrent.CancellationException) throw e
            // 完整异常栈入日志：真机 NNAPI/QNN 回退与 ONNX 算子缺失都靠它定位。
            AppLogger.model("AutoTagger", label, "load_failed", SystemClock.elapsedRealtime() - started, e)
            make(cpuOnly = true).also {
                AppLogger.model("AutoTagger", label, "load_cpu_fallback", SystemClock.elapsedRealtime() - started)
            }
        }
    }

    private fun mapAssetBuffer(
        assetPath: String,
        expectedSha256: String,
    ): ByteBuffer? = runCatching {
        context.assets.openFd(assetPath).use { afd ->
            val len = afd.declaredLength
            if (len <= 0L) return null
            val mapped = afd.createInputStream().use { fis ->
                fis.channel.map(
                    java.nio.channels.FileChannel.MapMode.READ_ONLY,
                    afd.startOffset,
                    len,
                )
            }
            val prefs = context.getSharedPreferences("pictag_model_verify", Context.MODE_PRIVATE)
            val cacheKey = "v3_${assetPath}_${len}_${expectedSha256}"
            if (!prefs.getBoolean(cacheKey, false)) {
                val actual = sha256(mapped.duplicate())
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    return null
                }
                prefs.edit().putBoolean(cacheKey, true).apply()
            }
            mapped.rewind()
            mapped
        }
    }.getOrNull()

    private fun readVerifiedAssetBytes(assetPath: String, expectedSha256: String): ByteArray? = runCatching {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        val actual = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        if (actual.equals(expectedSha256, ignoreCase = true)) bytes else null
    }.getOrNull()

    private fun sha256(buffer: ByteBuffer): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteArray(64 * 1024)
        while (buffer.hasRemaining()) {
            val count = minOf(chunk.size, buffer.remaining())
            buffer.get(chunk, 0, count)
            digest.update(chunk, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun readWdTagTable(csvBytes: ByteArray): Pair<List<String>, IntArray> {
        // v2: student_danbooru_tags.json = [{"index":i,"tag":"...","category":n}, ...]
        val arr = JSONArray(String(csvBytes, Charsets.UTF_8))
        val names = ArrayList<String>(arr.length())
        val cats = IntArray(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val idx = obj.optInt("index", i)
            if (idx != i) {
                // 索引必须与输出列严格对齐，出现跳号直接失败，避免"标签全错"
                throw IllegalStateException("主识别词表索引不连续：第 $i 项 index=$idx")
            }
            names += obj.getString("tag")
            cats[i] = obj.optInt("category", 0)
        }
        return names to cats
    }

    fun diagnoseImage(file: File, displayName: String): TagDiagnostics {
        ensureLoaded {}
        val decoded = decodeBitmap(file) ?: throw IllegalStateException("无法解码图片")
        val bitmap = limitBitmap(decoded, 2048)
        return try {
            diagnoseBitmap(bitmap, displayName)
        } finally {
            bitmap.recycle()
        }
    }

    fun diagnoseVideo(file: File, displayName: String, fallbackDurationMs: Long?): TagDiagnostics {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            diagnoseVideoFromRetriever(retriever, displayName, fallbackDurationMs)
        } finally {
            retriever.release()
        }
    }

    fun diagnoseVideoUri(uri: Uri, displayName: String, fallbackDurationMs: Long?): TagDiagnostics {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            diagnoseVideoFromRetriever(retriever, displayName, fallbackDurationMs)
        } finally {
            retriever.release()
        }
    }

    fun diagnoseVideoDataSource(
        dataSource: MediaDataSource,
        displayName: String,
        fallbackDurationMs: Long?,
    ): TagDiagnostics {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(dataSource)
            diagnoseVideoFromRetriever(retriever, displayName, fallbackDurationMs)
        } finally {
            retriever.release()
        }
    }

    private fun diagnoseVideoFromRetriever(
        retriever: MediaMetadataRetriever,
        displayName: String,
        fallbackDurationMs: Long?,
    ): TagDiagnostics {
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: fallbackDurationMs ?: 0L
        val timeUs = if (durationMs > 0) durationMs * 1000 / 6 else 0L
        val frame = extractVideoFrame(retriever, timeUs, 0, 0)
            ?: throw IllegalStateException("无法读取视频帧")
        val limited = limitBitmap(frame, 1280)
        return try {
            diagnoseBitmap(limited, displayName)
        } finally {
            if (limited !== frame) frame.recycle()
            limited.recycle()
        }
    }

    private fun diagnoseBitmap(bitmap: Bitmap, displayName: String): TagDiagnostics {
        val (_, rawScores) = runWdConvNext(bitmap, includeAll = true)
        val mutableScores = HashMap(rawScores)
        val nudeDetections = runNudeDetections(bitmap)
        applyNudeDetections(mutableScores, nudeDetections)
        val a6Explicit = runNsfwMobileNet(bitmap)
        val c2 = runC2TextDetector(bitmap)
        val c4 = runC4AnimeFace(bitmap)
        val aes = lastStudentAesthetic

        val filenameMatches = catalog!!.filenameTags(displayName)
        val matches = catalog!!.mapScores(
            scores = mutableScores,
            thresholdOverrides = options.thresholdOverrides,
            profile = options.profile,
            sensitivity = options.sensitivity,
            includeCharacterTags = options.includeCharacterTags,
        ) + filenameMatches

        val isR18 = computeFusedR18(
            mutableScores["explicit"] ?: 0f,
            nudeDetections.explicitMax,
            a6Explicit,
        )

        return TagDiagnostics(
            fileName = displayName,
            topScores = mutableScores.entries
                .sortedByDescending { it.value }
                .take(15)
                .map { it.key to it.value },
            tags = mergeTags(matches),
            isR18 = isR18,
            nudeScore = nudeDetections.explicitMax,
            width = bitmap.width,
            height = bitmap.height,
            averageColor = averageColor(bitmap),
            tagCount = wdTagNames.size,
            modelStatus = modelStatus,
            filenameTags = filenameMatches.map { it.first.zh },
            rawStats = lastRawStats,
            thresholdSample = listOf("solo", "multiple", "gag", "white_pantyhose")
                .mapNotNull { id ->
                    catalog?.byId?.get(id)?.let { "${it.id}=${it.threshold}/${it.excludeThreshold}" }
                }
                .joinToString(", "),
            a6ExplicitScore = a6Explicit,
            aestheticScore = aes,
            faceCount = c4.faceCount,
            textRatio = c2.textRatio,
        )
    }

    private fun averageColor(bitmap: Bitmap): String {
        var red = 0L
        var green = 0L
        var blue = 0L
        var count = 0
        val stepX = maxOf(1, bitmap.width / 32)
        val stepY = maxOf(1, bitmap.height / 32)
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                red += (pixel ushr 16) and 0xFF
                green += (pixel ushr 8) and 0xFF
                blue += pixel and 0xFF
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return "#000000"
        return "#%02X%02X%02X".format(
            (red / count).toInt(),
            (green / count).toInt(),
            (blue / count).toInt(),
        )
    }

    private fun runWdConvNext(
        bitmap: Bitmap,
        includeAll: Boolean = false,
    ): Pair<FloatArray, Map<String, Float>> {
        val slot = wdSlot ?: throw IllegalStateException("ConvNeXt v3 未加载")
        val input = wdConvNextInput(bitmap)
        val flat = slot.useSession { session, inputName ->
            val tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(input),
                longArrayOf(1, 3, 448, 448),
            )
            try {
                session.run(mapOf(inputName to tensor)).use { result ->
                    // v2 四输出：0=danbooru_probs 1=jtp_probs 2=aesthetic_score 3=gate_probs
                    if (result.size() >= 4) {
                        (result.get(1) as? OnnxTensor)?.let { t ->
                            t.floatBuffer.rewind()
                            val buf = FloatArray(t.floatBuffer.remaining())
                            t.floatBuffer.get(buf)
                            lastStudentJtp = buf
                        }
                        (result.get(2) as? OnnxTensor)?.let { t ->
                            t.floatBuffer.rewind()
                            if (t.floatBuffer.remaining() > 0) lastStudentAesthetic = t.floatBuffer.get(0)
                        }
                        (result.get(3) as? OnnxTensor)?.let { t ->
                            t.floatBuffer.rewind()
                            val buf = FloatArray(t.floatBuffer.remaining())
                            t.floatBuffer.get(buf)
                            lastStudentGate = buf
                        }
                    }
                    val output = result.get(0) as OnnxTensor
                    val buffer = output.floatBuffer
                    buffer.rewind()
                    FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            } finally {
                tensor.close()
            }
        } ?: throw InterruptedException("ConvNeXt v3 会话已关闭")
        if (flat.size != wdTagNames.size) {
            throw IllegalStateException("ConvNeXt v3 输出 ${flat.size} 与词表 ${wdTagNames.size} 不一致")
        }
        var rawMin = Float.MAX_VALUE
        var rawMax = -Float.MAX_VALUE
        var rawSum = 0.0
        var rawHigh = 0
        for (value in flat) {
            if (value < rawMin) rawMin = value
            if (value > rawMax) rawMax = value
            rawSum += value
            if (value > 0.35f) rawHigh++
        }
        val rawMean = rawSum / flat.size
        val needsSigmoid = rawMin < -0.01f || rawMax > 1.01f
        if (needsSigmoid) {
            for (index in flat.indices) {
                flat[index] = (1.0 / (1.0 + exp(-flat[index].toDouble()))).toFloat()
            }
        } else {
            for (index in flat.indices) {
                flat[index] = flat[index].coerceIn(0f, 1f)
            }
        }
        if (includeAll) {
            lastRawStats = String.format(
                java.util.Locale.US,
                "min=%.4f max=%.4f mean=%.6f high(>0.35)=%d sigmoid=%s",
                rawMin,
                rawMax,
                rawMean,
                rawHigh,
                needsSigmoid,
            )
        } else {
            var scoreSum = 0.0
            for (value in flat) scoreSum += value
            val scoreMean = scoreSum / flat.size
            if (scoreMean.isNaN() || scoreMean > 0.12) {
                throw IllegalStateException(
                    "识别输出异常（平均分 " +
                        String.format(java.util.Locale.US, "%.4f", scoreMean) +
                        "），请到设置 → 模型诊断查看详细数据。",
                )
            }
        }
        val scores = HashMap<String, Float>()
        if (includeAll) {
            for (index in wdTagNames.indices) {
                scores[wdTagNames[index]] = flat[index]
            }
        } else {
            for (name in catalog!!.scoreNames()) {
                val index = wdTagIndex[name] ?: continue
                scores[name] = flat[index]
            }
        }
        return flat to scores
    }

    /** 三档路由：16G+ 全量融合；8G/12G 默认只在疑难样本上触发，开启串行高精后 100% 触发。 */
    internal fun shouldRunCamie(scores: Map<String, Float>): Boolean {
        if (options.memoryTierGb >= 16) return true
        if (options.serialHighPrecision) return true
        val gateUnc = lastStudentGate.getOrNull(2) ?: 0f
        val girl = scores["1girl"] ?: 0f
        val boy = scores["1boy"] ?: 0f
        val genderTie = girl > 0.25f && boy > 0.25f && abs(girl - boy) < 0.30f
        val pokeDoubt = (scores["pokemon_(creature)"] ?: 0f) > 0.22f
        return gateUnc >= 0.35f || genderTie || pokeDoubt
    }

    /** Camie v2 词表：pruned_index 必须连续，danbooru_head_index 用于把结果映射回学生词表。 */
    @Synchronized
    private fun ensureCamieLoaded(): Boolean {
        if (camieSlot?.isActive == true) return true
        return try {
            if (camieTagNames.isEmpty()) {
                val bytes = readVerifiedAssetBytes(ASSET_CAMIE_TAGS, CAMIE_TAGS_SHA256) ?: return false
                val arr = JSONArray(String(bytes, Charsets.UTF_8))
                val names = ArrayList<String>(arr.length())
                val heads = IntArray(arr.length()) { -1 }
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (obj.optInt("pruned_index", i) != i) {
                        throw IllegalStateException("Camie 词表索引不连续：第 $i 项")
                    }
                    names += obj.getString("tag")
                    heads[i] = obj.optInt("danbooru_head_index", -1)
                }
                camieTagNames = names
                camieHeadIndex = heads
            }
            val mapped = mapAssetBuffer(ASSET_CAMIE, CAMIE_SHA256) ?: return false
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 3)
            val created = createPlainSessionFromBuffer(mapped, threads)
            camieSlot = ManagedOrtSession(created, mapped, created.inputNames.first())
            true
        } catch (_: Throwable) {
            releaseCamieSession()
            false
        }
    }

    internal fun releaseCamieSession() {
        val old = camieSlot
        camieSlot = null
        old?.requestClose()
    }

    /** 512x512、(124,116,104) 填底、ImageNet 归一化、NCHW（与 model_io_contract 一致）。 */
    internal fun camieInput(bitmap: Bitmap): FloatArray {
        val width = bitmap.width
        val height = bitmap.height
        val side = maxOf(width, height)
        bitmap.density = Bitmap.DENSITY_NONE
        val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        square.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(square)
        canvas.drawColor(Color.rgb(124, 116, 104))
        val left = (side - width) / 2
        val top = (side - height) / 2
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, width, height),
            Rect(left, top, left + width, top + height),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        val scaled = Bitmap.createScaledBitmap(square, CAMIE_SIZE, CAMIE_SIZE, true)
        if (scaled !== square) square.recycle()
        scaled.density = Bitmap.DENSITY_NONE
        val pixels = IntArray(CAMIE_SIZE * CAMIE_SIZE)
        scaled.getPixels(pixels, 0, CAMIE_SIZE, 0, 0, CAMIE_SIZE, CAMIE_SIZE)
        scaled.recycle()

        val plane = CAMIE_SIZE * CAMIE_SIZE
        val data = FloatArray(plane * 3)
        val meanR = 0.485f * 255f; val meanG = 0.456f * 255f; val meanB = 0.406f * 255f
        val stdR = 0.229f * 255f; val stdG = 0.224f * 255f; val stdB = 0.225f * 255f
        for (index in pixels.indices) {
            val pixel = pixels[index]
            data[index] = (((pixel ushr 16) and 0xFF) - meanR) / stdR
            data[plane + index] = (((pixel ushr 8) and 0xFF) - meanG) / stdG
            data[plane * 2 + index] = ((pixel and 0xFF) - meanB) / stdB
        }
        return data
    }

    /** 返回已 sigmoid 的 refined_predictions（长度 = camie 词表大小）。 */
    internal fun runCamie(bitmap: Bitmap): FloatArray? {
        if (!ensureCamieLoaded()) return null
        val slot = camieSlot ?: return null
        val input = camieInput(bitmap)
        return try {
            slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, CAMIE_SIZE.toLong(), CAMIE_SIZE.toLong()),
                )
                try {
                    session.run(mapOf(inputName to tensor)).use { result ->
                        val out = result.get(1) as OnnxTensor // refined_predictions
                        val buf = out.floatBuffer
                        buf.rewind()
                        val logits = FloatArray(buf.remaining())
                        buf.get(logits)
                        for (i in logits.indices) {
                            logits[i] = (1.0 / (1.0 + exp(-logits[i].toDouble()))).toFloat()
                        }
                        logits
                    }
                } finally {
                    tensor.close()
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** 把 Camie 结果映射到学生词表名，再按服务端 fuse_danbooru_scores 的同一套规则融合。 */
    internal fun fuseDanbooruScores(
        student: Map<String, Float>,
        camieByName: Map<String, Float>,
    ): Map<String, Float> {
        val fused = HashMap<String, Float>(student.size)
        val keys = HashSet<String>(student.keys)
        keys.addAll(camieByName.keys)
        for (k in keys) {
            val hasCl = student.containsKey(k)
            val hasCamie = camieByName.containsKey(k)
            val c1 = student[k] ?: 0f
            val c2 = camieByName[k] ?: 0f
            val value = when {
                hasCl && hasCamie -> {
                    var blend = 0.55f * c1 + 0.45f * c2
                    if (c1 >= 0.35f && c2 >= 0.35f) {
                        blend = maxOf(blend, minOf(0.99f, maxOf(c1, c2) * 0.95f))
                    } else if (minOf(c1, c2) < 0.05f && maxOf(c1, c2) >= 0.20f) {
                        blend *= 0.78f
                    }
                    blend
                }
                hasCl -> c1 * 0.92f
                else -> c2 * 0.92f
            }
            if (value >= 0.04f) fused[k] = minOf(0.99f, value)
        }
        return fused
    }

    /** Camie 概率按 danbooru_head_index 映射回学生词表名。 */
    internal fun camieScoresByName(probs: FloatArray): Map<String, Float> {
        val out = HashMap<String, Float>(probs.size)
        for (i in probs.indices) {
            val head = camieHeadIndex.getOrNull(i) ?: -1
            if (head < 0 || head >= wdTagNames.size) continue
            val name = wdTagNames[head]
            val v = probs[i]
            if (v > (out[name] ?: 0f)) out[name] = v
        }
        return out
    }

    private fun runNudeDetections(bitmap: Bitmap): NudeDetections {
        val slot = ensureNudeLoaded() ?: return NudeDetections()
        val input = topLeftSquareInput(bitmap, NUDE_SIZE, Color.BLACK)
        val flat = slot.useSession { session, inputName ->
            val tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(input),
                longArrayOf(1, 3, NUDE_SIZE.toLong(), NUDE_SIZE.toLong()),
            )
            try {
                session.run(mapOf(inputName to tensor)).use { result ->
                    val output = result.get(0) as OnnxTensor
                    val buffer = output.floatBuffer
                    buffer.rewind()
                    FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            } finally {
                tensor.close()
            }
        } ?: return NudeDetections()
        return parseNudeOutput(flat)
    }

    /** 解析 NudeNet 输出 [22, anchors]（按类连续布局），供单测直接喂合成张量。 */
    internal fun parseNudeOutput(flat: FloatArray): NudeDetections {
        if (flat.isEmpty() || flat.size % NUDE_CLASSES != 0) return NudeDetections()
        val anchors = flat.size / NUDE_CLASSES
        fun classMax(row: Int): Float {
            val base = row * anchors
            var peak = 0f
            for (anchor in 0 until anchors) {
                val value = flat[base + anchor]
                if (value > peak) peak = value
            }
            return peak
        }
        var explicitMax = 0f
        for (classIndex in EXPLICIT_CLASS_INDICES) {
            val peak = classMax(classIndex)
            if (peak > explicitMax) explicitMax = peak
        }
        return NudeDetections(
            explicitMax = explicitMax,
            feetExposedMax = classMax(NUDE_ROW_FEET_EXPOSED),
            buttocksExposedMax = classMax(NUDE_ROW_BUTTOCKS_EXPOSED),
            armpitsExposedMax = classMax(NUDE_ROW_ARMPITS_EXPOSED),
            bellyExposedMax = classMax(NUDE_ROW_BELLY_EXPOSED),
        )
    }

    private fun applyNudeDetections(
        scores: MutableMap<String, Float>,
        detections: NudeDetections,
    ) {
        if (detections.explicitMax >= TagCatalog.R18_THRESHOLD) {
            scores["explicit"] = maxOf(scores["explicit"] ?: 0f, minOf(0.95f, detections.explicitMax))
        }
        if (detections.feetExposedMax >= 0.48f) {
            scores["feet"] = maxOf(scores["feet"] ?: 0f, minOf(0.85f, detections.feetExposedMax * 0.90f))
        }
        if (detections.buttocksExposedMax >= 0.55f) {
            scores["ass"] = maxOf(scores["ass"] ?: 0f, minOf(0.85f, detections.buttocksExposedMax * 0.88f))
        }
        if (detections.armpitsExposedMax >= 0.58f) {
            scores["armpits"] = maxOf(scores["armpits"] ?: 0f, minOf(0.82f, detections.armpitsExposedMax * 0.85f))
        }
        if (detections.bellyExposedMax >= 0.58f) {
            scores["belly"] = maxOf(scores["belly"] ?: 0f, minOf(0.82f, detections.bellyExposedMax * 0.85f))
        }
    }

    /** A6: GantMan NSFW MobileNetV2 (drawings/hentai/neutral/porn/sexy), returns hentai + porn. */
    private fun runNsfwMobileNet(bitmap: Bitmap): Float {
        val slot = ensureNsfwLoaded() ?: return 0f
        return runCatching {
            bitmap.density = Bitmap.DENSITY_NONE
            val scaled = Bitmap.createScaledBitmap(bitmap, 224, 224, true)
            val pixels = IntArray(224 * 224)
            scaled.getPixels(pixels, 0, 224, 0, 0, 224, 224)
            if (scaled !== bitmap) scaled.recycle()

            val data = FloatArray(224 * 224 * 3)
            var off = 0
            for (px in pixels) {
                data[off++] = ((px ushr 16) and 0xFF) / 255f
                data[off++] = ((px ushr 8) and 0xFF) / 255f
                data[off++] = (px and 0xFF) / 255f
            }
            val out = slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 224, 224, 3))
                try {
                    session.run(mapOf(inputName to tensor)).use { res ->
                        val t = res.get(0) as OnnxTensor
                        val buf = t.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    tensor.close()
                }
            } ?: return@runCatching 0f
            if (out.size >= 5) (out[1] + out[3]).coerceIn(0f, 1f) else 0f
        }.getOrDefault(0f)
    }

    /** C2: DBNet ResNet18 text/bubble probability map -> global text ratio + 4x4 bubble cell boxes. */
    private fun runC2TextDetector(bitmap: Bitmap): C2TextResult {
        val slot = ensureC2Loaded() ?: return C2TextResult()
        return runCatching {
            bitmap.density = Bitmap.DENSITY_NONE
            val size = 640
            val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            if (scaled !== bitmap) scaled.recycle()

            val plane = size * size
            val data = FloatArray(plane * 3)
            for (i in pixels.indices) {
                val px = pixels[i]
                val r = ((px ushr 16) and 0xFF).toFloat()
                val g = ((px ushr 8) and 0xFF).toFloat()
                val b = (px and 0xFF).toFloat()
                data[i] = (r - 123.675f) / 58.395f
                data[plane + i] = (g - 116.28f) / 57.12f
                data[plane * 2 + i] = (b - 103.53f) / 57.375f
            }
            val map = slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(data),
                    longArrayOf(1, 3, size.toLong(), size.toLong()),
                )
                try {
                    session.run(mapOf(inputName to tensor)).use { res ->
                        val t = res.get(0) as OnnxTensor
                        val buf = t.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    tensor.close()
                }
            } ?: return@runCatching C2TextResult()
            if (map.size < plane) return@runCatching C2TextResult()
            var hitTotal = 0
            val cellHits = IntArray(16)
            val cellSize = size / 4 // 160
            for (y in 0 until size) {
                val by = y / cellSize
                val row = y * size
                for (x in 0 until size) {
                    if (map[row + x] > 0.30f) {
                        hitTotal++
                        cellHits[by * 4 + (x / cellSize)]++
                    }
                }
            }
            val cellPixels = (cellSize * cellSize).toFloat()
            val boxes = ArrayList<RectF>()
            for (c in 0 until 16) {
                if (cellHits[c] / cellPixels >= 0.16f) {
                    val bx = c % 4
                    val by = c / 4
                    boxes += RectF(bx * 0.25f, by * 0.25f, (bx + 1) * 0.25f, (by + 1) * 0.25f)
                }
            }
            C2TextResult(
                textRatio = (hitTotal.toFloat() / plane).coerceIn(0f, 1f),
                cellBoxes = boxes,
            )
        }.getOrDefault(C2TextResult())
    }

    /** C4: YOLOv8n anime face detection with NMS and normalized focal center/box output. */
    private fun runC4AnimeFace(bitmap: Bitmap): C4FaceResult {
        val slot = c4Slot ?: return C4FaceResult()
        return runCatching {
            val origW = bitmap.width.coerceAtLeast(1)
            val origH = bitmap.height.coerceAtLeast(1)
            val side = maxOf(origW, origH).toFloat()
            val input = topLeftSquareInput(bitmap, 640, Color.rgb(114, 114, 114))
            var shape: LongArray = longArrayOf()
            val flat = slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, 640, 640))
                try {
                    session.run(mapOf(inputName to tensor)).use { res ->
                        val t = res.get(0) as OnnxTensor
                        shape = t.info.shape
                        val buf = t.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    tensor.close()
                }
            } ?: return@runCatching C4FaceResult()
            val rowsFirst = shape.size >= 3 && shape[1] == 5L
            val anchors = if (rowsFirst) (flat.size / 5) else (flat.size / 5)
            if (anchors <= 0) return@runCatching C4FaceResult()

            data class Det(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val score: Float)
            val candidates = ArrayList<Det>(16)
            for (a in 0 until anchors) {
                val cx: Float
                val cy: Float
                val bw: Float
                val bh: Float
                val score: Float
                if (rowsFirst) {
                    cx = flat[a]
                    cy = flat[anchors + a]
                    bw = flat[2 * anchors + a]
                    bh = flat[3 * anchors + a]
                    score = flat[4 * anchors + a]
                } else {
                    val base = a * 5
                    cx = flat[base]
                    cy = flat[base + 1]
                    bw = flat[base + 2]
                    bh = flat[base + 3]
                    score = flat[base + 4]
                }
                if (score < 0.32f || bw <= 2f || bh <= 2f) continue
                val scale = side / 640f
                val x1 = ((cx - bw * 0.5f) * scale / origW).coerceIn(0f, 1f)
                val y1 = ((cy - bh * 0.5f) * scale / origH).coerceIn(0f, 1f)
                val x2 = ((cx + bw * 0.5f) * scale / origW).coerceIn(0f, 1f)
                val y2 = ((cy + bh * 0.5f) * scale / origH).coerceIn(0f, 1f)
                if (x2 > x1 + 0.01f && y2 > y1 + 0.01f) {
                    candidates += Det(x1, y1, x2, y2, score)
                }
            }
            if (candidates.isEmpty()) return@runCatching C4FaceResult()
            candidates.sortByDescending { it.score }

            val kept = ArrayList<Det>(candidates.size)
            for (det in candidates) {
                var overlaps = false
                for (prev in kept) {
                    val ix1 = maxOf(det.x1, prev.x1)
                    val iy1 = maxOf(det.y1, prev.y1)
                    val ix2 = minOf(det.x2, prev.x2)
                    val iy2 = minOf(det.y2, prev.y2)
                    val inter = maxOf(0f, ix2 - ix1) * maxOf(0f, iy2 - iy1)
                    val union = (det.x2 - det.x1) * (det.y2 - det.y1) +
                        (prev.x2 - prev.x1) * (prev.y2 - prev.y1) - inter
                    if (union > 0f && inter / union > 0.45f) {
                        overlaps = true
                        break
                    }
                }
                if (!overlaps) kept += det
            }

            // Prefer highest score among prominent faces
            val primary = kept.maxBy { det ->
                val area = ((det.x2 - det.x1) * (det.y2 - det.y1)).coerceAtLeast(0.002f)
                det.score * (0.7f + 0.3f * minOf(1f, area * 12f))
            }
            C4FaceResult(
                centerX = ((primary.x1 + primary.x2) * 0.5f).coerceIn(0f, 1f),
                centerY = ((primary.y1 + primary.y2) * 0.5f).coerceIn(0f, 1f),
                boxNorm = String.format(
                    java.util.Locale.US,
                    "%.4f,%.4f,%.4f,%.4f",
                    primary.x1,
                    primary.y1,
                    primary.x2,
                    primary.y2,
                ),
                faceCount = kept.size,
            )
        }.getOrDefault(C4FaceResult())
    }

    /**
     * 取 student_pro 的美学分。
     *
     * c6_aesthetic_q8 已移除（约省 38 MB APK + 一次 36 MB 模型加载）：
     * student_pro_q8 的第二个输出本身就是 aesthetic_score，
     * 与 c6 的 7 档美学分布同源同精度，没必要再跑一个独立模型。
     */
    private fun studentAestheticOf(bitmap: Bitmap): Float {
        val before = lastStudentAesthetic
        runCatching { runWdConvNext(bitmap) }
        return lastStudentAesthetic.takeIf { it != before } ?: before
    }


    private fun runSiglipVision(bitmap: Bitmap): FloatArray? {
        val slot = siglipVisionSlot ?: return null
        return runCatching {
            val size = VisionPreprocess.INPUT_SIZE
            val pixels = bitmapToPixels(bitmap, size)
            val data = VisionPreprocess.buildClip(pixels, size, size)
            slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(data),
                    longArrayOf(1, 3, size.toLong(), size.toLong()),
                )
                try {
                    session.run(mapOf(inputName to tensor), setOf("image_embeds")).use { res ->
                        val outTensor = res.get("image_embeds").orElse(res.get(0)) as OnnxTensor
                        val buf = outTensor.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    tensor.close()
                }
            }
        }.getOrNull()
    }

    /** B2 视觉/差分塔：DINOv2-Small 224×224 + ImageNet 归一化 → 384 维（`cls_embedding`）。 */
    private fun runDinoVision(bitmap: Bitmap): FloatArray? {
        val slot = dinoSlot ?: return null
        return runCatching {
            val size = VisionPreprocess.INPUT_SIZE
            val pixels = bitmapToPixels(bitmap, size)
            val data = VisionPreprocess.buildImageNet(pixels, size, size)
            slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(data),
                    longArrayOf(1, 3, size.toLong(), size.toLong()),
                )
                try {
                    session.run(mapOf(inputName to tensor), setOf("cls_embedding")).use { res ->
                        val outTensor = res.get("cls_embedding").orElse(res.get(0)) as OnnxTensor
                        val buf = outTensor.floatBuffer
                        buf.rewind()
                        FloatArray(buf.remaining()).also { buf.get(it) }
                    }
                } finally {
                    tensor.close()
                }
            }
        }.getOrNull()
    }

    private fun bitmapToPixels(bitmap: Bitmap, size: Int): IntArray {
        val scaled = if (bitmap.width == size && bitmap.height == size) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, size, size, true)
        }
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        if (scaled !== bitmap) scaled.recycle()
        return pixels
    }

    /** Stage 3 helper: B3 JTP-3 Hydra INT4 384x384 aspect-fit black center canvas -> 7504 probs. */
    private fun runJtp3(slot: ManagedOrtSession, bitmap: Bitmap): FloatArray? = runCatching {
        val size = 384
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val scale = minOf(size.toFloat() / w, size.toFloat() / h)
        val nw = (w * scale).roundToInt().coerceIn(1, size)
        val nh = (h * scale).roundToInt().coerceIn(1, size)
        bitmap.density = Bitmap.DENSITY_NONE
        val resized = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        resized.density = Bitmap.DENSITY_NONE
        val canvasBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        canvasBmp.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(canvasBmp)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(
            resized,
            Rect(0, 0, nw, nh),
            Rect((size - nw) / 2, (size - nh) / 2, (size - nw) / 2 + nw, (size - nh) / 2 + nh),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        if (resized !== bitmap) resized.recycle()

        val pixels = IntArray(size * size)
        canvasBmp.getPixels(pixels, 0, size, 0, 0, size, size)
        canvasBmp.recycle()

        val plane = size * size
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            val px = pixels[i]
            data[i] = (((px ushr 16) and 0xFF) / 127.5f) - 1f
            data[plane + i] = (((px ushr 8) and 0xFF) / 127.5f) - 1f
            data[plane * 2 + i] = ((px and 0xFF) / 127.5f) - 1f
        }
        slot.useSession { session, inputName ->
            val tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(data),
                longArrayOf(1, 3, size.toLong(), size.toLong()),
            )
            try {
                val probs = session.run(mapOf(inputName to tensor)).use { res ->
                    val out = res.get(0) as OnnxTensor
                    val buf = out.floatBuffer
                    buf.rewind()
                    FloatArray(buf.remaining()).also { buf.get(it) }
                }
                if (probs.size == jtpEntries.size) probs else null
            } finally {
                tensor.close()
            }
        }
    }.getOrNull()

    private fun buildJtpScoreMap(probs: FloatArray): Map<String, Float> {
        val scores = HashMap<String, Float>()
        val needed = catalog!!.jtpScoreNames()
        for (name in needed) {
            val idx = jtpIndex[name] ?: continue
            val p = probs[idx].coerceIn(0f, 1f)
            if (p > 0.05f) scores[name] = p
        }
        // Propagate parent implications (e.g. canine_penis -> animal_penis, wolf -> canid)
        for (i in probs.indices) {
            val p = probs[i]
            if (p < 0.35f) continue
            val entry = jtpEntries[i]
            if (entry.tag in needed) {
                scores[entry.tag] = maxOf(scores[entry.tag] ?: 0f, p)
            }
            for (imp in entry.implications) {
                if (imp in NO_IMPLICATION_FANIN) continue
                if (imp in needed) {
                    scores[imp] = maxOf(scores[imp] ?: 0f, p * 0.92f)
                }
            }
        }
        return scores
    }

    private fun extractDetailCrops(bitmap: Bitmap): List<Bitmap> {
        val w = bitmap.width
        val h = bitmap.height
        val minSide = minOf(w, h)
        if (minSide < 220) return emptyList()
        val crops = mutableListOf<Bitmap>()
        when {
            h > w * 1.28f -> {
                val side = minOf(w, h)
                crops += Bitmap.createBitmap(bitmap, 0, 0, side, side)
                crops += Bitmap.createBitmap(bitmap, 0, (h - side).coerceAtLeast(0), side, side)
                if (h > w * 1.9f) {
                    crops += Bitmap.createBitmap(bitmap, 0, ((h - side) / 2).coerceAtLeast(0), side, side)
                }
            }
            w > h * 1.28f -> {
                val side = minOf(w, h)
                crops += Bitmap.createBitmap(bitmap, 0, 0, side, side)
                crops += Bitmap.createBitmap(bitmap, (w - side).coerceAtLeast(0), 0, side, side)
            }
            else -> {
                val side = (minSide * 0.72f).toInt().coerceAtLeast(160)
                val x = ((w - side) / 2).coerceAtLeast(0)
                val y = ((h - side) / 2).coerceAtLeast(0)
                crops += Bitmap.createBitmap(bitmap, x, y, side, side)
            }
        }
        crops.forEach { it.density = Bitmap.DENSITY_NONE }
        return crops
    }

    private fun computeFrameSignature(bitmap: Bitmap): IntArray {
        val sig = IntArray(64)
        val stepX = maxOf(1, bitmap.width / 8)
        val stepY = maxOf(1, bitmap.height / 8)
        var idx = 0
        for (row in 0 until 8) {
            val y = (row * stepY + stepY / 2).coerceAtMost(bitmap.height - 1)
            for (col in 0 until 8) {
                val x = (col * stepX + stepX / 2).coerceAtMost(bitmap.width - 1)
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF
                sig[idx++] = (r * 30 + g * 59 + b * 11) / 100
            }
        }
        return sig
    }

    private fun isFlatFrame(signature: IntArray): Boolean {
        var minLuma = 255
        var maxLuma = 0
        for (value in signature) {
            if (value < minLuma) minLuma = value
            if (value > maxLuma) maxLuma = value
        }
        return maxLuma - minLuma < 10
    }

    private fun isNearDuplicateFrame(
        signature: IntArray,
        previous: IntArray?,
    ): Boolean {
        if (previous == null || previous.size != signature.size) return false
        var totalDiff = 0
        for (i in signature.indices) totalDiff += abs(signature[i] - previous[i])
        return totalDiff.toFloat() / signature.size < 3.0f
    }

    internal fun wdConvNextInput(bitmap: Bitmap): FloatArray {
        val width = bitmap.width
        val height = bitmap.height
        val side = maxOf(width, height).coerceAtLeast(1)
        bitmap.density = Bitmap.DENSITY_NONE
        val scaled = Bitmap.createBitmap(448, 448, Bitmap.Config.ARGB_8888)
        scaled.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(scaled)
        canvas.drawColor(Color.WHITE)
        val scale = 448f / side.toFloat()
        val drawW = width * scale
        val drawH = height * scale
        val left = (448f - drawW) / 2f
        val top = (448f - drawH) / 2f
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, width, height),
            RectF(left, top, left + drawW, top + drawH),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        val pixels = IntArray(448 * 448)
        scaled.getPixels(pixels, 0, 448, 0, 0, 448, 448)
        scaled.recycle()

        val data = FloatArray(3 * 448 * 448)
        // v2 student_pro_q8：NCHW、RGB、[0,1]，白底等比居中（与 eval_tiers.py 预处理一致）
        var offset = 0
        for (pixel in pixels) {
            data[offset] = ((pixel ushr 16) and 0xFF) / 255f
            data[448 * 448 + offset] = ((pixel ushr 8) and 0xFF) / 255f
            data[2 * 448 * 448 + offset] = (pixel and 0xFF) / 255f
            offset++
        }
        return data
    }

    internal fun topLeftSquareInput(bitmap: Bitmap, size: Int, padColor: Int): FloatArray {
        val width = bitmap.width
        val height = bitmap.height
        val side = maxOf(width, height).coerceAtLeast(1)
        bitmap.density = Bitmap.DENSITY_NONE
        val scaled = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        scaled.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(scaled)
        canvas.drawColor(padColor)
        val scale = size.toFloat() / side.toFloat()
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, width, height),
            RectF(0f, 0f, width * scale, height * scale),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        scaled.recycle()

        val plane = size * size
        val data = FloatArray(plane * 3)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            data[index] = ((pixel ushr 16) and 0xFF) / 255f
            data[plane + index] = ((pixel ushr 8) and 0xFF) / 255f
            data[plane * 2 + index] = (pixel and 0xFF) / 255f
        }
        return data
    }

    private fun mergeTags(matches: List<Pair<TagRule, Float>>): List<String> =
        mergeTagPairs(matches).map { it.first }

    internal fun mergeTagPairs(
        matches: List<Pair<TagRule, Float>>,
        maxTags: Int = options.clampedMaxTags,
    ): List<Pair<String, Float>> {
        val merged = LinkedHashMap<String, Float>()
        for ((definition, confidence) in matches) {
            merged[definition.zh] = maxOf(merged[definition.zh] ?: 0f, confidence)
        }
        if ("白丝" in merged && "高弹运动裤" in merged) {
            merged.remove("白丝")
        }
        return merged.entries
            .take(maxTags.coerceIn(1, 34))
            .map { it.key to it.value }
    }

    @Suppress("DEPRECATION")
    private fun drawMovieFrameAt(
        movie: android.graphics.Movie,
        timeMs: Int,
        maxSize: Int,
    ): Bitmap {
        val scale = minOf(1f, maxSize.toFloat() / maxOf(movie.width(), movie.height()))
        val targetW = (movie.width() * scale).roundToInt().coerceAtLeast(1)
        val targetH = (movie.height() * scale).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        bmp.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(targetW.toFloat() / movie.width(), targetH.toFloat() / movie.height())
        val dur = movie.duration()
        if (dur > 0) {
            movie.setTime(timeMs.coerceIn(0, (dur - 1).coerceAtLeast(0)))
        }
        movie.draw(canvas, 0f, 0f)
        return bmp
    }

    private fun decodeStaticGifFallback(file: File, maxSize: Int): Bitmap? {
        val decoded = if (Build.VERSION.SDK_INT >= 28) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val maxDim = maxOf(w, h)
                    if (maxDim > maxSize && maxDim > 0) {
                        val scale = maxSize.toFloat() / maxDim
                        decoder.setTargetSize(
                            (w * scale).roundToInt().coerceAtLeast(1),
                            (h * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            }.getOrNull()
        } else {
            null
        } ?: decodeBitmap(file, maxSize)
        return decoded?.let { compositeOnWhite(it) }
    }

    @Suppress("DEPRECATION")
    private fun decodeGifFrameAt(file: File, timeMs: Int, maxSize: Int): Bitmap? {
        val movie = runCatching { android.graphics.Movie.decodeFile(file.absolutePath) }
            .getOrNull()
            ?.takeIf { it.width() > 0 && it.height() > 0 }
        if (movie != null) {
            return drawMovieFrameAt(movie, timeMs, maxSize)
        }
        return decodeStaticGifFallback(file, maxSize)
    }

    private fun compositeOnWhite(src: Bitmap): Bitmap {
        if (!src.hasAlpha() && src.config == Bitmap.Config.ARGB_8888) return src
        val out = Bitmap.createBitmap(
            src.width.coerceAtLeast(1),
            src.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        out.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        return out
    }

    private fun decodeBitmap(file: File, maxSize: Int = 2048): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSize || bounds.outHeight / sample > maxSize) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return rotate(bitmap, orientation)
    }

    private fun limitBitmap(bitmap: Bitmap, maxSize: Int): Bitmap {
        val maxDimension = maxOf(bitmap.width, bitmap.height)
        if (maxDimension <= maxSize) return bitmap
        val scale = maxSize.toFloat() / maxDimension
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== bitmap) bitmap.recycle()
        scaled.density = Bitmap.DENSITY_NONE
        return scaled
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    companion object {
        private const val NUDE_CLASSES = 22
        private const val NUDE_SIZE = 640
        private const val WD_TAG_COUNT = 10866
        private const val JTP_TAG_COUNT = 3715
        private const val CASCADE_THRESHOLD = 0.62f

        // v2 蒸馏学生模型（student_pro_q8）：4 输出头，448x448 RGB[0,1] 白底居中
        private const val ASSET_WD = "models/student_pro_q8.onnx"
        // P0 #5：已把 ConvInteger 子图改写为 Conv + 运行时 INT8 反量化，SHA 随模型更新
        private const val WD_SHA256 =
            "edfab3c9648c55e6f917ef607996c589437d99c6344ebbd573b8b0a03c20fad7"

        private const val ASSET_WD_CSV = "models/student_danbooru_tags.json"
        private const val WD_CSV_SHA256 =
            "01702da58d433b9dea5d2a0cac146eaa7d5bc98b5a62e6a5201860464853779f"

        private const val ASSET_NUDE = "models/nudenet_640m_q8.onnx"
        // v2 同源量化版：输入 images[batch,3,H,W]，输出 output0[batch,22,N]，与旧版布局一致
        private const val NUDE_SHA256 =
            "f1ded695533363896e85f5dd8001a628e447614a1f4b51e4948c684d19751136"

        private const val ASSET_A6 = "models/nsfw_mobilenet_v2.onnx"
        private const val A6_SHA256 =
            "510dce55edcd1cf8281cbe906dedb3f4963f8814bc1edfbd42d3bf261148df2d"

        private const val ASSET_C2 = "models/c2_text_det_q8.onnx"
        private const val C2_SHA256 =
            "ced9dbfa50d7191f6384ae94d43642b16b8c3b92fc747d2c4337e4cce9ebe1b2"

        private const val ASSET_C4 = "models/c4_anime_face_q8.onnx"
        private const val C4_SHA256 =
            "94afb31967d0a3da9ef197062b706d56a83b79e02732477f5ced0350fede63d7"

        // Camie v2（GPL-3.0 独立插件）：512x512、(124,116,104) 填底、ImageNet 归一化
        private const val ASSET_CAMIE = "models/camie_v2_pruned_q8q4.onnx"
        private const val CAMIE_SHA256 =
            "4112fb0a98b11235b282356595e01f4db44518b70015d260e266c5cfeca711f4"
        private const val ASSET_CAMIE_TAGS = "models/camie_pruned_tags.json"
        private const val CAMIE_TAGS_SHA256 =
            "0195e04c54cf2aa9a64a4e2a50a800f33f315cac54d161730fc2993eb9dab2ca"
        private const val CAMIE_SIZE = 512

        // ── B2：语义向量换成 Chinese-CLIP 512 维（替换掉 SigLIP2 768 维）──────
        private const val ASSET_SIGLIP_VISION = "models/semantic_vision_q8.onnx"
        private const val SIGLIP_VISION_SHA256 =
            "95867ce5328191cd3b48c9379ccf45d0fafd272096ce27ae74f0545d0f5001c8"

        private const val ASSET_SIGLIP_TEXT = "models/semantic_text_q8.onnx"
        private const val SIGLIP_TEXT_SHA256 =
            "217af5632fef11d24516aa1353d2d9953cab13e3a2bea3c87f3ed9907b1d0555"

        // ── B2：视觉/差分向量 DINOv2-Small 384 维（新增）─────────────────────
        private const val ASSET_DINOV2 = "models/dinov2_small_q8.onnx"
        private const val DINOV2_SHA256 =
            "59c98e8b85b7ea395ad14c25b1f60e4f266111469d3e535344326606cae902bd"

        private const val ASSET_JTP3 = "models/jtp3_hydra_q4.onnx"
        private const val JTP3_SHA256 =
            "a69009a1e7272b0f469a18b32c18cc8fdc74165c41e22a137fb71a4c6f766085"

        private const val ASSET_JTP_TAGS = "models/student_jtp_tags.json"
        private const val JTP_TAGS_SHA256 =
            "020451d60bf789497f398d31f9b292e6b0236038ef7fc31d86ab9899d893f203"

        private const val NUDE_ROW_BUTTOCKS_EXPOSED = 6
        private const val NUDE_ROW_FEET_EXPOSED = 11
        private const val NUDE_ROW_ARMPITS_EXPOSED = 15
        private const val NUDE_ROW_BELLY_EXPOSED = 17
        private val EXPLICIT_CLASS_INDICES = intArrayOf(7, 8, 10, 18)

        private val NO_IMPLICATION_FANIN = setOf(
            "female",
            "male",
            "male_only",
            "female_only",
            "pokemon",
            "pokemon_(species)",
        )

        private val GLOBAL_COMPOSITION_KEYS = setOf(
            "solo",
            "1girl",
            "1boy",
            "2girls",
            "2boys",
            "3girls",
            "3boys",
            "multiple_girls",
            "multiple_boys",
            "group_sex",
            "simple_background",
            "white_background",
            "grey_background",
            "black_background",
            "portrait",
            "upper_body",
            "cowboy_shot",
            "full_body",
            "wide_shot",
            "close-up",
            "no_humans",
            "scenery",
            "general",
            "sensitive",
            "questionable",
            "multiple_views",
            "zoom_layer",
            "lower_body",
            "head_only",
            "headless",
            "faceless",
            "faceless_male",
            "faceless_female",
            "out_of_frame",
            "head_out_of_frame",
            "feet_out_of_frame",
            "foot_out_of_frame",
            "cropped_legs",
            "cropped_torso",
            "cropped_shoulders",
            "cropped_arms",
        )

        private const val CROP_SCORE_ATTENUATION = 0.94f

        internal fun isFullImageOnly(tag: String): Boolean =
            tag in GLOBAL_COMPOSITION_KEYS ||
                (tag.endsWith("_focus") && tag != "male_focus")

        internal fun mergeMultiCropScores(
            fullScores: Map<String, Float>,
            cropScoresList: List<Map<String, Float>>,
        ): MutableMap<String, Float> {
            val fused = HashMap<String, Float>(fullScores)
            for (cropScores in cropScoresList) {
                for ((tag, score) in cropScores) {
                    if (isFullImageOnly(tag)) continue
                    val attenuated = score * CROP_SCORE_ATTENUATION
                    if (attenuated > (fused[tag] ?: 0f)) {
                        fused[tag] = attenuated
                    }
                }
            }
            return fused
        }

        internal fun shouldSkipVideoFrame(
            isFlat: Boolean,
            isNearDuplicate: Boolean,
            framesAnalysed: Int,
            isLastSample: Boolean,
        ): Boolean {
            if (!isFlat && !isNearDuplicate) return false
            val lastResort = isLastSample && framesAnalysed == 0
            return !lastResort
        }
    }
}

internal data class GifInfo(
    val isGif: Boolean,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val totalDurationMs: Int,
)

internal object GifHeaderParser {
    fun inspect(file: File): GifInfo {
        if (!file.exists() || file.length() < 14L) return GifInfo(false, 0, 0, 0, 0)
        return runCatching {
            file.inputStream().use { inspectStream(it) }
        }.getOrDefault(GifInfo(false, 0, 0, 0, 0))
    }

    fun inspectBytes(bytes: ByteArray): GifInfo {
        if (bytes.size < 14) return GifInfo(false, 0, 0, 0, 0)
        return inspectStream(ByteArrayInputStream(bytes))
    }

    fun inspectStream(input: InputStream): GifInfo {
        val stream = BufferedInputStream(input, 16 * 1024)
        val header = ByteArray(6)
        if (!readFully(stream, header)) return GifInfo(false, 0, 0, 0, 0)
        val sig = String(header, Charsets.US_ASCII)
        if (sig != "GIF87a" && sig != "GIF89a") return GifInfo(false, 0, 0, 0, 0)

        val lsd = ByteArray(7)
        if (!readFully(stream, lsd)) return GifInfo(true, 0, 0, 1, 0)
        val width = (lsd[0].toInt() and 0xFF) or ((lsd[1].toInt() and 0xFF) shl 8)
        val height = (lsd[2].toInt() and 0xFF) or ((lsd[3].toInt() and 0xFF) shl 8)
        val packed = lsd[4].toInt() and 0xFF
        if ((packed and 0x80) != 0) {
            val gctEntries = 1 shl ((packed and 0x07) + 1)
            if (!skipFully(stream, gctEntries * 3L)) {
                return GifInfo(true, width, height, 1, 0)
            }
        }

        var frameCount = 0
        var totalDurationMs = 0
        var pendingDelayMs = 100
        var blocks = 0

        while (blocks++ < 50_000) {
            val introducer = stream.read()
            if (introducer < 0 || introducer == 0x3B) break
            when (introducer) {
                0x21 -> {
                    val label = stream.read()
                    if (label < 0) break
                    if (label == 0xF9) {
                        val size = stream.read()
                        if (size < 0) break
                        if (size == 4) {
                            val gce = ByteArray(4)
                            if (!readFully(stream, gce)) break
                            val rawMs = (((gce[2].toInt() and 0xFF) shl 8) or (gce[1].toInt() and 0xFF)) * 10
                            pendingDelayMs = if (rawMs < 20) 100 else rawMs
                        } else if (size > 0 && !skipFully(stream, size.toLong())) {
                            break
                        }
                        if (!skipSubBlocks(stream)) break
                    } else {
                        if (!skipSubBlocks(stream)) break
                    }
                }
                0x2C -> {
                    val desc = ByteArray(9)
                    if (!readFully(stream, desc)) break
                    frameCount++
                    totalDurationMs += pendingDelayMs
                    pendingDelayMs = 100
                    val imgPacked = desc[8].toInt() and 0xFF
                    if ((imgPacked and 0x80) != 0) {
                        val lctEntries = 1 shl ((imgPacked and 0x07) + 1)
                        if (!skipFully(stream, lctEntries * 3L)) break
                    }
                    if (stream.read() < 0) break // LZW minimum code size
                    if (!skipSubBlocks(stream)) break
                }
                else -> break
            }
        }
        return GifInfo(
            isGif = true,
            width = width,
            height = height,
            frameCount = frameCount.coerceAtLeast(1),
            totalDurationMs = totalDurationMs,
        )
    }

    private fun readFully(stream: InputStream, dest: ByteArray): Boolean {
        var off = 0
        while (off < dest.size) {
            val r = stream.read(dest, off, dest.size - off)
            if (r <= 0) return false
            off += r
        }
        return true
    }

    private fun skipFully(stream: InputStream, count: Long): Boolean {
        var remaining = count
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (stream.read() < 0) return false
                remaining--
            }
        }
        return true
    }

    private fun skipSubBlocks(stream: InputStream): Boolean {
        while (true) {
            val size = stream.read()
            if (size < 0) return false
            if (size == 0) return true
            if (!skipFully(stream, size.toLong())) return false
        }
    }
}
