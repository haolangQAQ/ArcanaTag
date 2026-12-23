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
import android.util.Log
import android.util.LruCache
import com.pictag.app.AppLogger
import org.json.JSONArray
import org.json.JSONObject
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

/**
 * 命运之轮（Fortuna）侧挂分支输出（Wave2）。
 *
 * 由主干的 4 个中间张量（s2/s3/s4/pooled）经 `Arcana-Fortuna-v1-Adapter-Q8.onnx` 得到：
 * - [sp14]：`64×14×14` 局部空间特征（未归一，落盘前需 PQ/4-bit 量化）；
 * - [embChar] / [embStyle] / [embComp]：角色 / 画风 / 构图三维解耦子空间，各 128-d，已 L2 归一。
 *
 * 侧挂分支不可用（引擎档位不对、温控降档、资产缺失）时整份对象为 null，不产出半份数据。
 */
data class FortunaSideOutputs(
    val sp14: FloatArray,
    val embChar: FloatArray,
    val embStyle: FloatArray,
    val embComp: FloatArray,
) {
    val isEmpty: Boolean
        get() = sp14.isEmpty() && embChar.isEmpty() && embStyle.isEmpty() && embComp.isEmpty()

    /** 侧挂适配器的契约尺寸：sp_14 = 64×14×14，三个解耦向量各 128。 */
    val matchesContract: Boolean
        get() = sp14.size == FORTUNA_SP14_CHANNELS * FORTUNA_SP14_SIDE * FORTUNA_SP14_SIDE &&
            embChar.size == FORTUNA_EMB_DIM &&
            embStyle.size == FORTUNA_EMB_DIM &&
            embComp.size == FORTUNA_EMB_DIM

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FortunaSideOutputs) return false
        return sp14.contentEquals(other.sp14) &&
            embChar.contentEquals(other.embChar) &&
            embStyle.contentEquals(other.embStyle) &&
            embComp.contentEquals(other.embComp)
    }

    override fun hashCode(): Int {
        var result = sp14.contentHashCode()
        result = 31 * result + embChar.contentHashCode()
        result = 31 * result + embStyle.contentHashCode()
        result = 31 * result + embComp.contentHashCode()
        return result
    }

    companion object {
        const val FORTUNA_SP14_CHANNELS = 64
        const val FORTUNA_SP14_SIDE = 14
        const val FORTUNA_EMB_DIM = 128
    }
}

data class TimedConcept(val id: String, val timeMs: Long, val score: Float)

data class TaggingResult(
    val tags: List<String>,
    val isR18: Boolean,
    val usedHighAccuracy: Boolean = false,
    val tagConfidences: Map<String, Float> = emptyMap(),
    val memoryDowngraded: Boolean = false,
    val wdRawProbs: FloatArray? = null,
    val jtpRawProbs: FloatArray? = null,
    val semantic: FloatArray? = null,
    val visual: FloatArray? = null,
    val ratingReview: Boolean = false,
    val concepts: Map<String, Float> = emptyMap(),
    val sampledMs: List<Long> = emptyList(),
    val timedTags: List<TimedConcept> = emptyList(),
    val wdCategories: IntArray? = null,
    val blockHash: ByteArray? = null,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val faceBoxNorm: String? = null,
    val faceCount: Int = 0,
    val aestheticScore: Float = 0f,
    val textRatio: Float = 0f,
    val videoRepJpeg: ByteArray? = null,
    val sceneVectors: ByteArray? = null,
    /** 命运之轮侧挂分支输出；非命运之轮档位或门控跳过时为 null。 */
    val fortuna: FortunaSideOutputs? = null,
    /** Video/GIF only: per-frame decode/score/scene coverage; static images leave it null. */
    val coverage: FrameCoverage? = null,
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
            jtpRawProbs.contentEquals(other.jtpRawProbs) &&
            semantic.contentEquals(other.semantic) &&
            visual.contentEquals(other.visual) &&
            ratingReview == other.ratingReview && concepts == other.concepts &&
            sampledMs == other.sampledMs && timedTags == other.timedTags &&
            wdCategories.contentEquals(other.wdCategories) &&
            blockHash.contentEquals(other.blockHash) &&
            faceCenterX == other.faceCenterX &&
            faceCenterY == other.faceCenterY &&
            faceBoxNorm == other.faceBoxNorm &&
            faceCount == other.faceCount &&
            aestheticScore == other.aestheticScore &&
            textRatio == other.textRatio &&
            sceneVectors.contentEquals(other.sceneVectors) &&
            videoRepJpeg.contentEquals(other.videoRepJpeg) &&
            fortuna == other.fortuna &&
            coverage == other.coverage
    }

    override fun hashCode(): Int {
        var result = tags.hashCode()
        result = 31 * result + isR18.hashCode()
        result = 31 * result + usedHighAccuracy.hashCode()
        result = 31 * result + tagConfidences.hashCode()
        result = 31 * result + memoryDowngraded.hashCode()
        result = 31 * result + (wdRawProbs?.contentHashCode() ?: 0)
        result = 31 * result + (jtpRawProbs?.contentHashCode() ?: 0)
        result = 31 * result + (semantic?.contentHashCode() ?: 0)
        result = 31 * result + (visual?.contentHashCode() ?: 0)
        result = 31 * result + ratingReview.hashCode()
        result = 31 * result + concepts.hashCode()
        result = 31 * result + sampledMs.hashCode()
        result = 31 * result + timedTags.hashCode()
        result = 31 * result + (wdCategories?.contentHashCode() ?: 0)
        result = 31 * result + (blockHash?.contentHashCode() ?: 0)
        result = 31 * result + (faceCenterX?.hashCode() ?: 0)
        result = 31 * result + (faceCenterY?.hashCode() ?: 0)
        result = 31 * result + (faceBoxNorm?.hashCode() ?: 0)
        result = 31 * result + faceCount
        result = 31 * result + aestheticScore.hashCode()
        result = 31 * result + textRatio.hashCode()
        result = 31 * result + (sceneVectors?.contentHashCode() ?: 0)
        result = 31 * result + (videoRepJpeg?.contentHashCode() ?: 0)
        result = 31 * result + (fortuna?.hashCode() ?: 0)
        return result
    }
}

/**
 * 主模型单次前向的完整输出（WP2 5.1）。
 *
 * 诊断、打标、GIF/视频多帧都必须用**本次调用返回的对象**，
 * 禁止再读共享可变字段推断"这一次"的结果。
 */
internal class StudentHeads(
    val probs: FloatArray,
    val scores: Map<String, Float>,
    val jtp: FloatArray,
    val gate: FloatArray,
    val aesthetic: Float,
    val semantic: FloatArray = FloatArray(0),
    val visual: FloatArray = FloatArray(0),
    /** 命运之轮侧挂分支输出；未启用/门控跳过时为 null。 */
    val fortuna: FortunaSideOutputs? = null,
)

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
    /** PP-OCRv4 识别出的文本行（当前仅用于诊断与后续漫画翻译，不参与打标打分）。 */
    val lines: List<String> = emptyList(),
)

private data class JtpTagEntry(
    val tag: String,
    val category: String,
    val implications: List<String>,
)

/** Serializes access to the mapped ONNX session and its release. */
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

    /** 正在使用该 Session 的推理数（资源终态判定用）。 */
    fun inFlightCount(): Int = guard.activeCount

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

    /**
     * Wave2：命运之轮（Fortuna）侧挂适配器会话。
     *
     * 14 MB，只在 448 档（`student_v3_2_2_fortuna_q8.onnx`）且门控通过时懒加载；
     * 吃主干的 s2/s3/s4/pooled 四个中间张量，产出 sp_14 + 三维解耦向量。
     */
    @Volatile private var fortunaSideSlot: ManagedOrtSession? = null

    // v2 student_pro_q8 的附加输出改为**单次推理返回值**（WP2 5.1）：
    // 以前用三个 @Volatile 字段共享，诊断与打标交错时会串图，
    // 且"分数相同"时无法判断本次是否真的产出新值。

    // Camie v2 可选插件（GPL-3.0，按需加载，用完可释放）
    @Volatile private var camieSlot: ManagedOrtSession? = null
    private var camieTagNames: List<String> = emptyList()
    private var camieHeadIndex: IntArray = IntArray(0)

    @Volatile private var animeRatingSlot: ManagedOrtSession? = null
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

    @Volatile private var magoTokenizer: MagoTokenizer.Model? = null

    @Volatile private var ppOcrDetSlot: ManagedOrtSession? = null
    @Volatile private var ppOcrRecSlot: ManagedOrtSession? = null
    @Volatile private var ppOcrKeys: List<String>? = null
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
    private var wdScoreColumns = IntArray(0)
    /** v3.2.2：mask_d=0（未参与蒸馏）与 R18 黑名单列一律强清零，避免脏 logits 出假标签。 */
    private var wdSuppressed: BooleanArray = BooleanArray(0)
    private var jtpEntries: List<JtpTagEntry> = emptyList()
    private var catalog: TagCatalog? = null

    private var modelStatus: String = "未加载"
    private var lastRawStats: String = ""
    /**
     * 打标参数快照。
     *
     * WP2 5.1：整份对象一次性替换（不可变 data class + @Volatile 引用），
     * 推理线程只会看到"上一份完整快照"或"这一份完整快照"，不会读到半更新的多字段组合。
     */
    @Volatile
    private var options: TaggingOptions = TaggingOptions()
    private val ratingThreshold get() = BinaryRating.threshold(options.thresholdOverrides)
    private var lastThreads: Int = 3
    private val experts = VisualExperts(
        open = { spec ->
            val mapped = requireMappedAsset("models/${spec.file}", spec.sha, spec.name)
            val session = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(session, mapped, session.inputNames.single())
        },
        readVocabulary = {
            val bytes = requireNotNull(readVerifiedAssetBytes(
                "models/wd-convnext-v3-tags.csv",
                "298633d94d0031d2081c0893f29c82eab7f0df00b08483ba8f29d1e979441217",
            )) { "动作识别词表校验失败" }
            String(bytes, Charsets.UTF_8)
        },
    )
    private val ratingPipeline = RatingPipeline(experts, ::ratingPass, { ratingThreshold })
    private var expertColumns: Set<String> = emptySet()
    private var sharedColumns: Set<String> = emptySet()
    private var subjectColumns: Set<String> = emptySet()
    private val crossCheck: Set<String>
        get() = if (visualEngineId == AiEngineRegistry.ID_FORTUNA_V1 && !options.repairSubjectsOnly)
            sharedColumns else subjectColumns
    private var detailIds: Set<String> = emptySet()
    @Volatile private var wdRegisteredProvider = TaggingAcceleration.CPU

    open fun configure(options: TaggingOptions) {
        this.options = options
        val requested = AiEngineRegistry.byId(options.visualEngineId)
            ?.takeIf { it.role == AiEngineRole.VISUAL }
            ?.id
            ?: AiEngineRegistry.ID_MATTO_V1
        if (requested != visualEngineId) {
            // 换引擎必须释放旧会话：否则会用旧模型继续推理，产出的向量与设置不一致。
            visualEngineId = requested
            runCatching { releaseWd14Session() }
            // 侧挂适配器绑定 448 档中间张量，换到别的档位就没有输入了，必须一起释放。
            runCatching { releaseFortunaSideSession() }
        }
    }

    /** 当前视觉引擎 id（默认「愚者 · 标准视觉」）。 */
    @Volatile
    internal var visualEngineId: String = AiEngineRegistry.ID_MATTO_V1
        private set

    /** 当前引擎的输入边长：384（极速档）/ 448（标准档）。 */
    internal val visualInputSide: Int
        get() = AiEngineRegistry.visualInputSide(AiEngineRegistry.byId(visualEngineId))

    /** 当前引擎的模型资产路径与期望哈希。 */
    private val wdAssetPath: String
        get() = AiEngineRegistry.byId(visualEngineId)?.assets?.firstOrNull()?.assetPath
            ?: ASSET_WD

    private val wdAssetSha: String
        get() = AiEngineRegistry.byId(visualEngineId)?.assets?.firstOrNull()
            ?.sha256?.takeIf { it.isNotBlank() }
            ?: WD_SHA256

    /**
     * 当前 in-flight 推理数（WP1 4.5）：资源终态必须以真实计数为准，
     * 不能用固定等待时间假装"已经释放"。
     */
    fun inFlightInferenceCount(): Int = listOfNotNull(
        wdSlot, camieSlot, animeRatingSlot, nsfwSlot, c2Slot, c4Slot,
        siglipVisionSlot, dinoSlot, jtpSlot, siglipTextSlot, fortunaSideSlot,
    ).sumOf { it.inFlightCount() } + experts.inFlight()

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

        val wdMapped = requireMappedAsset(wdAssetPath, wdAssetSha, "主识别模型（${visualEngineId}）")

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

        // 侧挂适配器绑定 448 档中间张量；当前档位用不上就顺手释放，别白占 14 MB。
        if (!FortunaTierGate.supportsSideAdapter(visualEngineId)) releaseFortunaSideSession()

        // v1.2.9：C4 动漫人脸模型已移除，人脸焦点检测降级为空结果（见 runC4AnimeFace）。
        val activeAux = ""
        modelStatus = "零拷贝内存映射 · Student v3.2.2 (${wdTagNames.size}词条)" +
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
        // v1.2.9：semantic_vision_q8 已移除，语义向量改用主模型 emb_sem(768)，
        // 因此这里只需要保证主模型在位，不再单独加载 Chinese-CLIP 视觉塔。
        return try {
            ensureLoaded(onStatus)
            wdSlot?.isActive == true
        } catch (_: Throwable) {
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
        releaseFortunaSideSession()
        releaseAnimeRatingSession()
        experts.release()
        releaseNsfwSession()
        releaseC2Session()
        releaseC4Session()
    }

    @Synchronized
    private fun ensureAnimeRatingLoaded(): ManagedOrtSession? {
        animeRatingSlot?.takeIf { it.isActive }?.let { return it }
        val mapped = mapAssetBuffer(
            "models/anime-rating-mobilenetv3.onnx",
            "76e5c44704421e2b6431a2dbb395f8943e205e59f415a5614b16f0601b55544d",
        ) ?: return null
        val created = createPlainSessionFromBuffer(mapped, lastThreads)
        return ManagedOrtSession(created, mapped, created.inputNames.first()).also { animeRatingSlot = it }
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

    /** PP-OCRv4 det 会话（懒加载；资产缺失时返回 null，链路按无文本处理）。 */
    private fun ensurePpOcrDetLoaded(): ManagedOrtSession? {
        ppOcrDetSlot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_PPOCR_DET, PPOCR_DET_SHA256)
            if (mapped == null) {
                if (ppOcrDetMissingLogged.compareAndSet(false, true)) {
                    AppLogger.w("AutoTagger", "event=ocr_unavailable asset=$ASSET_PPOCR_DET")
                    TaggingDiagnostics.workerEvent("ocr_unavailable", "det")
                }
                return null
            }
            val created = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { ppOcrDetSlot = it }
        }.onFailure { AppLogger.e("AutoTagger", "PP-OCR det 加载失败", it) }.getOrNull()
    }

    private val ppOcrDetMissingLogged = java.util.concurrent.atomic.AtomicBoolean(false)
    private val ppOcrRecMissingLogged = java.util.concurrent.atomic.AtomicBoolean(false)

    /** PP-OCRv4 rec 会话 + 词表（两者都就绪才返回）。 */
    private fun ensurePpOcrRecLoaded(): ManagedOrtSession? {
        if (ppOcrKeys == null) {
            ppOcrKeys = runCatching {
                context.assets.open(ASSET_PPOCR_KEYS).bufferedReader(Charsets.UTF_8).use {
                    PpOcr.parseKeys(it.readText())
                }
            }.getOrNull()
        }
        if (ppOcrKeys.isNullOrEmpty()) {
            if (ppOcrRecMissingLogged.compareAndSet(false, true)) {
                AppLogger.w("AutoTagger", "event=ocr_unavailable asset=$ASSET_PPOCR_KEYS")
                TaggingDiagnostics.workerEvent("ocr_unavailable", "keys")
            }
            return null
        }
        ppOcrRecSlot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_PPOCR_REC, PPOCR_REC_SHA256)
            if (mapped == null) {
                if (ppOcrRecMissingLogged.compareAndSet(false, true)) {
                    AppLogger.w("AutoTagger", "event=ocr_unavailable asset=$ASSET_PPOCR_REC")
                    TaggingDiagnostics.workerEvent("ocr_unavailable", "rec")
                }
                return null
            }
            val created = createPlainSessionFromBuffer(mapped, lastThreads)
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { ppOcrRecSlot = it }
        }.onFailure { AppLogger.e("AutoTagger", "PP-OCR rec 加载失败", it) }.getOrNull()
    }

    private fun releaseAnimeRatingSession() {
        val old = animeRatingSlot
        animeRatingSlot = null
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

    /**
     * 释放命运之轮侧挂适配器（14 MB）。
     *
     * 换视觉档位、Stage 1 整体释放、内存告警时都会走这里；正在推理的调用由
     * [ManagedCloseable] 的 in-flight 计数兜底，不会在推理中途关会话。
     */
    @Synchronized
    fun releaseFortunaSideSession() {
        val old = fortunaSideSlot
        fortunaSideSlot = null
        old?.requestClose()
    }

    /**
     * 懒加载侧挂适配器会话。
     *
     * 资产缺失、哈希不符或 ORT 建会话失败时返回 null 并释放半成品，
     * 调用方按"侧挂不可用"降级——绝不因为一个可选分支把整张图的打标搞失败。
     */
    @Synchronized
    private fun ensureFortunaSideLoaded(): ManagedOrtSession? {
        fortunaSideSlot?.takeIf { it.isActive }?.let { return it }
        return runCatching {
            val mapped = mapAssetBuffer(ASSET_FORTUNA_SIDE, FORTUNA_SIDE_SHA256) ?: return null
            // 侧挂只有 14 MB、算子少，2 线程足够；给主干留出线程预算。
            val created = createPlainSessionFromBuffer(mapped, lastThreads.coerceIn(1, 2))
            ManagedOrtSession(created, mapped, created.inputNames.first()).also { fortunaSideSlot = it }
        }.onFailure {
            AppLogger.e("AutoTagger", "Fortuna 侧挂适配器加载失败", it)
            releaseFortunaSideSession()
        }.getOrNull()
    }

    /** 当前温控状态（API < 29 或取不到时按 NONE 处理，不影响主链路）。 */
    private fun currentThermalStatus(): Int = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@runCatching ThermalThrottle.STATUS_NONE
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            ?: return@runCatching ThermalThrottle.STATUS_NONE
        pm.currentThermalStatus
    }.getOrDefault(ThermalThrottle.STATUS_NONE)

    /**
     * 本次打标是否应该跑命运之轮侧挂分支。
     *
     * 只看档位/内存/温控三条纯条件（[FortunaTierGate]），不看资产是否存在——
     * 资产缺失由 [ensureFortunaSideLoaded] 返回 null 兜底，两者职责分开才好测。
     */
    internal fun shouldRunFortunaSide(): Boolean {
        // hotfix.15 审查：侧挂输出目前没有标签/R18/落库/搜索消费者，暂停热路径。
        // 保留 FortunaTierGate 与资产，待有真实消费者后再打开。
        return false
    }

    /** 诊断页/日志用：侧挂分支当前为什么跑或不跑。 */
    internal fun fortunaSideStatus(): String {
        val reason = FortunaTierGate.skipReason(
            engineId = visualEngineId,
            memoryTierGb = options.memoryTierGb,
            thermalStatus = currentThermalStatus(),
        )
        return reason ?: "命运之轮侧挂已暂停（暂无消费者）"
    }

    /**
     * 把主干的 4 个中间张量喂给侧挂适配器。
     *
     * 主干输出名是图节点名而不是 `s2/s3/s4/pooled`，必须按契约映射；
     * 任何一个缺失就直接返回 null（说明当前档位根本没有这些张量）。
     */
    private fun runFortunaSideFrom(result: OrtSession.Result): FortunaSideOutputs? {
        val s2 = (result.get(FORTUNA_TAP_S2).orElse(null) as? OnnxTensor) ?: return null
        val s3 = (result.get(FORTUNA_TAP_S3).orElse(null) as? OnnxTensor) ?: return null
        val s4 = (result.get(FORTUNA_TAP_S4).orElse(null) as? OnnxTensor) ?: return null
        val pooled = (result.get(FORTUNA_TAP_POOLED).orElse(null) as? OnnxTensor) ?: return null
        val slot = ensureFortunaSideLoaded() ?: return null
        return runCatching {
            slot.useSession { session, _ ->
                session.run(
                    mapOf("s2" to s2, "s3" to s3, "s4" to s4, "pooled" to pooled),
                ).use { out ->
                    FortunaSideOutputs(
                        sp14 = readTensorFloats(out, "sp_14"),
                        embChar = readTensorFloats(out, "emb_char"),
                        embStyle = readTensorFloats(out, "emb_style"),
                        embComp = readTensorFloats(out, "emb_comp"),
                    )
                }
            }
        }.onFailure {
            AppLogger.e("AutoTagger", "Fortuna 侧挂推理失败", it)
        }.getOrNull()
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
            val table = readWdTagTable(csvBytes)
            require(table.names.size == WD_TAG_COUNT) {
                "主识别词表数量异常：${table.names.size}，应为 $WD_TAG_COUNT"
            }
            wdTagNames = table.names
            wdTagCategories = table.categories
            wdSuppressed = table.suppressed
            wdTagIndex = table.names.withIndex().associate { it.value to it.index }
        }
        if (catalog == null) {
            val loaded = TagCatalog.load(context)
            wdScoreColumns = loaded.scoreNames().mapNotNull { name ->
                wdTagIndex[name]?.takeUnless { wdSuppressed[it] }
            }.toIntArray()
            val missing = loaded.scoreNames().filterTo(HashSet()) { name ->
                wdTagIndex[name]?.let { wdSuppressed[it] } != false
            }
            val details = loaded.defs.filter { rule ->
                rule.tagType == "general" && (ActionRules.prioritize(rule) ||
                    rule.rules.any { group -> group.any(missing::contains) })
            }
            sharedColumns = loaded.scoreNames() - missing - RATING_NAMES
            subjectColumns = loaded.defs.asSequence().filter(SubjectPolicy::targets)
                .flatMap { it.rules.flatten() }.filter { it in sharedColumns }.toHashSet()
            detailIds = details.mapTo(HashSet()) { it.id } - RATING_NAMES
            expertColumns = missing + details.flatMap { it.rules.flatten() } +
                setOf("furry", "furry_male", "furry_female", "comic", "realistic", "photorealistic", "3d", "cosplay", "no_humans")
            catalog = loaded
        }
    }

    @Synchronized
    private fun ensureJtpMetadataLoaded() {
        if (jtpEntries.isNotEmpty()) return
        val bytes = readVerifiedAssetBytes(ASSET_JTP_TAGS, JTP_TAGS_SHA256)
            ?: throw IllegalStateException("JTP-3 词表校验失败")
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val arr = root.getJSONArray("tags")
        val list = ArrayList<JtpTagEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            val impsArr = row.optJSONArray(2)
            val imps = if (impsArr == null) {
                emptyList()
            } else {
                (0 until impsArr.length()).mapNotNull { j ->
                    impsArr.optString(j).takeIf { it.isNotBlank() }
                }
            }
            list += JtpTagEntry(
                tag = row.getString(0),
                category = row.optString(1, "general"),
                implications = imps,
            )
        }
        require(list.size == JTP_TAG_COUNT) {
            "JTP-3 词表数量异常：${list.size}，应为 $JTP_TAG_COUNT"
        }
        jtpEntries = list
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
        // Wave2：优先走魔术师（Mago）文本塔，768 维与图像 emb_sem 同空间。
        encodeWithMago(trimmed)?.let { vec ->
            textQueryCache.put(normalizedKey, vec)
            scheduleTextSessionIdleRelease()
            return vec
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

    /** 魔术师（Mago）文本塔编码；资产缺失或推理失败返回 null，由调用方降级为标签搜索。 */
    @Synchronized
    private fun encodeWithMago(query: String): FloatArray? {
        val model = magoTokenizer ?: MagoTokenizer.load(context)?.also { magoTokenizer = it } ?: return null
        val ids = MagoTokenizer.encode(model, query)
        val mask = MagoTokenizer.attentionMask(ids)
        return try {
            if (siglipTextSlot?.isActive != true) {
                val mapped = mapAssetBuffer(ASSET_MAGO_TEXT, MAGO_TEXT_SHA256) ?: return null
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                val created = createPlainSessionFromBuffer(mapped, threads)
                siglipTextSlot = ManagedOrtSession(created, mapped, "input_ids")
            }
            val slot = siglipTextSlot ?: return null
            slot.useSession { session, _ ->
                val idsTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(ids),
                    longArrayOf(1, ids.size.toLong()),
                )
                val maskTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(mask),
                    longArrayOf(1, mask.size.toLong()),
                )
                try {
                    session.run(
                        mapOf("input_ids" to idsTensor, "attention_mask" to maskTensor),
                        setOf("emb_sem"),
                    ).use { result ->
                        val outTensor = result.get("emb_sem").orElse(result.get(0)) as OnnxTensor
                        val buf = outTensor.floatBuffer
                        buf.rewind()
                        val vec = FloatArray(buf.remaining()).also { buf.get(it) }
                        // 模型输出已 L2 归一，这里再归一一次以抵消量化误差
                        AiFeatureCodec.l2Normalize(vec)
                    }
                } finally {
                    idsTensor.close()
                    maskTensor.close()
                }
            }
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

    /** 包一层耗时/异常日志，真正的识别逻辑在 [tagImageUnlogged]。 */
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
        val itemTraceId = if (RatingTrace.enabled) java.util.UUID.randomUUID().toString() else null
        val gifInfo = GifHeaderParser.inspect(file)
        if (gifInfo.isGif && gifInfo.frameCount > 1) {
            return tagAnimatedGif(file, displayName, gifInfo, onStage, itemTraceId)
        }
        onStage("正在解码图片…", TaggingStageWeights.DECODE)
        val rawDecoded = if (gifInfo.isGif) {
            decodeGifFrameAt(file, 0, 2048)
        } else {
            decodeBitmap(file)
        } ?: throw IllegalStateException("无法解码图片")
        val decoded = compositeOnWhite(rawDecoded)
        val bitmap = limitBitmap(decoded, 2048)
        return try {
            recordVisualModelConfig()
            TaggingDiagnostics.workerEvent("decode_end")
            onStage("正在识别主画面特征…", TaggingStageWeights.MAIN_MODEL)
            val wd = runWdConvNext(bitmap, includeFeatures = !options.repairSubjectsOnly)
            val wdProbs = wd.probs
            val fullScores = HashMap(wd.scores)
            val assessment = readRatingScore(bitmap, fullScores, traceId = itemTraceId, frameMs = 0L, cropId = "full")
            val studentGate = wd.gate
            // c6 已移除：直接复用 student_pro 自带的 aesthetic_score（同一路输出，精度不变）。
            val studentAesthetic = wd.aesthetic
            var fusedScores: MutableMap<String, Float> = fullScores
            var usedHigh = false

            val shouldRunTta = if (options.repairSubjectsOnly || !TaggingGates.shouldRunMultiCrop(options.mode, options.manualPrecise)) {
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
                            cropScores += detailScores(crop)
                        }
                    } finally {
                        crops.forEach { it.recycle() }
                    }
                    fusedScores = mergeMultiCropScores(fullScores, cropScores, subjectColumns)
                }
            }

            onStage("正在识别动作、场景并复核分级…", TaggingStageWeights.NUDE_DETECT)
            val rawRating = assessment.value
            val extra = predictSpecialists(wd, rawRating)
            val safetyScore = extra.rating ?: rawRating
            val safetyNsfw = safetyScore ?: 0f
            val nudeDetections = if (safetyNsfw > 0f) {
                NudeDetections(explicitMax = safetyNsfw)
            } else {
                NudeDetections()
            }
            applyNudeDetections(fusedScores, nudeDetections)

            onStage("正在分析文字气泡、人脸焦点与画质…", TaggingStageWeights.SIDE_MODELS)
            // 门控：文字检测只在可能含气泡/文字时才跑（普通图直接跳过）。
            val gateNow = studentGate
            val c2Result = if (!options.repairSubjectsOnly && TaggingGates.shouldRunTextDetector(gateNow, fusedScores)) {
                runC2TextDetector(bitmap)
            } else {
                C2TextResult()
            }
            val c4Result = runC4AnimeFace(bitmap)
            // 已移除 c6_aesthetic_q8：直接复用 student_pro 输出的美学分。
            val aestheticScore = studentAesthetic
            val blockSig = if (options.repairSubjectsOnly) null else AiFeatureCodec.computeBlockSignature(bitmap, c2Result.cellBoxes)

            onStage("正在汇总领域标签…", TaggingStageWeights.FINALIZE)
            val mapped = catalog!!.mapScoresDetailed(
                domain = assessment.subjectDomain,
                actions = extra.actions,
                scores = fusedScores,
                thresholdOverrides = options.thresholdOverrides,
                profile = options.profile,
                sensitivity = options.sensitivity,
                includeCharacterTags = options.includeCharacterTags,
                jtpScores = if (options.enableFurryJtp) buildJtpScoreMap(wd.jtp) else emptyMap(),
            )
            val gifMatches = if (gifInfo.isGif) {
                listOfNotNull(catalog!!.byId["animated_gif"]?.let { it to 0.96f })
            } else {
                emptyList()
            }
            val filenameMatches = filenameHints(displayName)
            val mergedPairs = mergeTagPairs(
                matches = gifMatches + filenameMatches + mapped.matched,
            )
            val isR18 = safetyNsfw >= ratingThreshold
            TaggingResult(
                tags = mergedPairs.map { it.first },
                isR18 = isR18,
                usedHighAccuracy = usedHigh,
                tagConfidences = mergedPairs.toMap(),
                memoryDowngraded = false,
                wdRawProbs = wdProbs,
                jtpRawProbs = wd.jtp.takeIf { options.enableFurryJtp && it.isNotEmpty() },
                semantic = wd.semantic.takeIf { it.isNotEmpty() },
                visual = wd.visual.takeIf { it.isNotEmpty() },
                ratingReview = safetyScore == null && !isR18,
                concepts = mapped.matched.associate { it.first.id to it.second },
                wdCategories = wdTagCategories,
                blockHash = blockSig,
                faceCenterX = c4Result.centerX,
                faceCenterY = c4Result.centerY,
                faceBoxNorm = c4Result.boxNorm,
                faceCount = c4Result.faceCount,
                aestheticScore = aestheticScore,
                textRatio = c2Result.textRatio,
                fortuna = wd.fortuna,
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
        traceId: String? = null,
    ): TaggingResult {
        val tagScores = HashMap<String, Float>()
        val tagHits = HashMap<String, Int>()
        val countSamples = ArrayList<TimedConcept>()
        var framesSeen = 0
        var positiveCount = 0
        var gifPeak = 0f
        var peakMs = 0L
        val seenSignatures = ArrayList<IntArray>()
        var usedHigh = false
        var lastSignature: IntArray? = null

        val sampledMs = ArrayList<Long>()
        val evidence = LinkedHashMap<String, TimedConcept>()
        var ratingAvailable = false
        var bestHeads: StudentHeads? = null
        var bestFrameBitmap: Bitmap? = null
        var bestFrameEnergy = -1f
        var bestFrameBlockHash: ByteArray? = null
        var bestFace = C4FaceResult()
        var bestAesthetic = 0f
        var bestTextRatio = 0f
        var repJpeg: ByteArray? = null

        val durationMs = gifInfo.totalDurationMs.coerceAtLeast(1).toLong()
        val scenes = SceneVectors()
        val sampleTimesMs = VideoSampling.frameTimesUs(durationMs).map { (it / 1000).toInt() }.distinct().toMutableList()
        val sampleCount = sampleTimesMs.size
        val primaryCount = sampleTimesMs.size
        var baseDecoded = 0
        var baseSkipped = 0
        var baseScored = 0
        var baseMissing = 0
        var extraPlanned = 0
        var extraScored = 0
        var extraMissing = 0
        var coverage = FrameCoverage(basePlanned = primaryCount)

        @Suppress("DEPRECATION")
        val movie = runCatching { android.graphics.Movie.decodeFile(file.absolutePath) }
            .getOrNull()
            ?.takeIf { it.width() > 0 && it.height() > 0 }
        var fallbackDecoded = false

        try {
            var position = 0
            while (position < sampleTimesMs.size || position == primaryCount) {
                if (position == primaryCount) {
                    if (movie == null) break
                    sampleTimesMs += FrameEvidence.detailProbesMs(
                        tagHits, evidence, detailIds, sampledMs, durationMs, 0.65f,
                    ).map { it.toInt() }
                    if (position == sampleTimesMs.size) break
                }
                val index = position++
                if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
                val baseFrac = 0.05f + 0.78f * index / (primaryCount + 2)
                onStage("读取动图关键帧 ${index + 1}/${sampleTimesMs.size}…", baseFrac)
                val frame = if (movie != null) {
                    drawMovieFrameAt(movie, sampleTimesMs[index], 640)
                } else {
                    if (fallbackDecoded) break
                    fallbackDecoded = true
                    decodeStaticGifFallback(file, 640) ?: break
                }
                if (index < primaryCount) baseDecoded++ else extraPlanned++
                val limited = limitBitmap(frame, 640)
                try {
                    val timeMs = sampleTimesMs[index].toLong()
                    sampledMs += timeMs
                    val sig = computeFrameSignature(limited)
                    val skip = shouldSkipVideoFrame(
                        isFlat = isFlatFrame(sig),
                        isNearDuplicate = framesSeen > 0 && isNearDuplicateFrame(sig, lastSignature),
                        framesAnalysed = framesSeen,
                        isLastSample = index == sampleTimesMs.lastIndex,
                    )
                    if (skip && (index < primaryCount || isFlatFrame(sig))) {
                        if (index < primaryCount) baseSkipped++
                        continue
                    }
                    // A loop or a detail probe can decode A again after B. Only distinct frames vote.
                    if (seenSignatures.any { it.contentEquals(sig) }) {
                        if (index < primaryCount) baseSkipped++
                        continue
                    }
                    seenSignatures.add(sig)
                    lastSignature = sig
                    framesSeen++

                    onStage("识别动图关键帧 ${index + 1}/${sampleTimesMs.size}…", baseFrac + 0.05f)
                    val frameWd = runWdConvNext(limited, includeFeatures = !options.repairSubjectsOnly)
                    scenes.add(timeMs, frameWd.semantic)
                    val fullScores = HashMap(frameWd.scores)
                    val assessment = readRatingScore(limited, fullScores, traceId = traceId, frameMs = timeMs, cropId = "gif")
                    val fusedScores: MutableMap<String, Float> = if (!options.repairSubjectsOnly && options.mode == TaggingMode.HIGH && framesSeen == 1) {
                        val crops = extractDetailCrops(limited, firstOnly = true)
                        if (crops.isNotEmpty()) {
                            usedHigh = true
                            val cropScores = try {
                                crops.map(::detailScores)
                            } finally {
                                crops.forEach { it.recycle() }
                            }
                            mergeMultiCropScores(fullScores, cropScores, subjectColumns)
                        } else {
                            HashMap(fullScores)
                        }
                    } else {
                        HashMap(fullScores)
                    }

                    val rawRating = assessment.value
                    val extra = predictSpecialists(frameWd, rawRating)
                    val score = extra.rating ?: rawRating
                    val safetyNsfw = score ?: 0f
                    if (score != null) {
                        ratingAvailable = true
                        if (index < primaryCount) baseScored++ else extraScored++
                    } else {
                        if (index < primaryCount) baseMissing++ else extraMissing++
                    }
                    val nudeDetections = if (safetyNsfw > 0f) {
                        NudeDetections(explicitMax = safetyNsfw)
                    } else {
                        NudeDetections()
                    }
                    applyNudeDetections(fusedScores, nudeDetections)

                    if (safetyNsfw >= ratingThreshold) {
                        gifPeak = maxOf(gifPeak, safetyNsfw)
                        positiveCount++
                        peakMs = timeMs
                    }

                    val mapped = catalog!!.mapScoresDetailed(
                        domain = assessment.subjectDomain,
                        actions = extra.actions,
                        scores = fusedScores,
                        thresholdOverrides = options.thresholdOverrides,
                        profile = options.profile,
                        sensitivity = options.sensitivity,
                        includeCharacterTags = options.includeCharacterTags,
                        jtpScores = if (options.enableFurryJtp) buildJtpScoreMap(frameWd.jtp) else emptyMap(),
                    )
                    for ((definition, confidence) in mapped.matched) {
                        if (definition.id in FrameEvidence.totalIds) {
                            countSamples += TimedConcept(definition.id, timeMs, confidence)
                        }
                        tagScores[definition.id] = maxOf(tagScores[definition.id] ?: 0f, confidence)
                        tagHits[definition.id] = (tagHits[definition.id] ?: 0) + 1
                        if (confidence > (evidence[definition.id]?.score ?: 0f)) {
                            evidence[definition.id] = TimedConcept(definition.id, timeMs, confidence)
                        }
                    }

                    val energy = mapped.matched.sumOf { it.second.toDouble() }.toFloat() +
                        mapped.matched.size * 0.04f
                    if (bestFrameBitmap == null || energy > bestFrameEnergy) {
                        bestFrameEnergy = energy
                        bestHeads = frameWd
                        bestAesthetic = frameWd.aesthetic
                        bestFrameBitmap?.recycle()
                        bestFrameBitmap = limited.copy(Bitmap.Config.ARGB_8888, false)
                    }
                } finally {
                    if (limited !== frame) frame.recycle()
                    limited.recycle()
                }
            }

            // A single rating peak requires evidence from a distinct adjacent frame.
            if (positiveCount == 1 && gifPeak < BinaryRating.STRONG && movie != null) {
                val step = (durationMs / (sampleCount * 2)).coerceIn(20L, 250L)
                for (time in listOf(peakMs - step, peakMs + step)) {
                    if (time !in 0 until durationMs || time in sampledMs) continue
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
                    val neighbor = drawMovieFrameAt(movie, time.toInt(), 640)
                    try {
                        sampledMs += time
                        val sig = computeFrameSignature(neighbor)
                        if (seenSignatures.any { it.contentEquals(sig) }) continue
                        seenSignatures.add(sig)
                        extraPlanned++
                        val neighborWd = runWdConvNext(neighbor, includeFeatures = true)
                        val raw = readRatingScore(
                            neighbor, HashMap(neighborWd.scores), traceId = traceId, frameMs = time,
                            cropId = "gif_neighbor",
                        ).value
                        val score = predictSpecialists(neighborWd, raw).rating ?: raw
                        if (score == null) {
                            extraMissing++
                            continue
                        }
                        extraScored++
                        ratingAvailable = true
                        if (score >= ratingThreshold) {
                            positiveCount++
                            break
                        }
                    } finally {
                        neighbor.recycle()
                    }
                }
            }
            val rep = bestFrameBitmap ?: throw IllegalStateException("无法解码动图帧")
            onStage("提取动图画质与特征…", 0.90f)
            val c2Result = if (options.repairSubjectsOnly) C2TextResult() else runC2TextDetector(rep)
            bestTextRatio = c2Result.textRatio
            bestFace = runC4AnimeFace(rep)
            if (bestAesthetic <= 0f) {
                bestAesthetic = studentAestheticOf(rep)
            }
            if (!options.repairSubjectsOnly) bestFrameBlockHash = AiFeatureCodec.computeBlockSignature(rep, c2Result.cellBoxes)
            if (!options.repairSubjectsOnly && bestHeads?.semantic?.isNotEmpty() != true) repJpeg = encodeRepresentativeFrame(rep)
            // Base frames that were never decoded (early break/fallback failure) are missing evidence.
            baseMissing += (primaryCount - baseDecoded).coerceAtLeast(0)
            coverage = FrameCoverage(
                basePlanned = primaryCount,
                baseDecoded = baseDecoded,
                baseSkipped = baseSkipped,
                baseScored = baseScored,
                baseMissing = baseMissing,
                extraPlanned = extraPlanned,
                extraScored = extraScored,
                extraMissing = extraMissing,
            )
            if (RatingTrace.enabled) RatingTrace.recordCoverage(traceId, coverage.toJson())
        } finally {
            bestFrameBitmap?.recycle()
        }

        onStage("汇总动图多帧标签…", 0.97f)
        val minHits = if (framesSeen >= 4) 2 else 1
        val dominant = FrameEvidence.dominantCount(countSamples, durationMs)
        val supported = tagScores.entries
            .filter { (id, confidence) ->
                id == dominant || (tagHits[id] ?: 0) >= minHits || confidence >= 0.65f
            }
            .mapNotNull { (id, confidence) ->
                catalog!!.byId[id]?.let { it to confidence }
            }
        val modelMatches = FrameEvidence.resolve(supported, dominant)
        val gifSelfTag = listOfNotNull(catalog!!.byId["animated_gif"]?.let { it to 0.98f })
        val mergedPairs = mergeTagPairs(
            matches = gifSelfTag + filenameHints(displayName) + modelMatches,
        )
        return TaggingResult(
            tags = mergedPairs.map { it.first },
            isR18 = positiveCount >= 2 || gifPeak >= BinaryRating.STRONG,
            usedHighAccuracy = usedHigh,
            tagConfidences = mergedPairs.toMap(),
            memoryDowngraded = false,
            wdRawProbs = bestHeads?.probs,
            jtpRawProbs = bestHeads?.jtp?.takeIf { options.enableFurryJtp && it.isNotEmpty() },
            semantic = bestHeads?.semantic?.takeIf { it.isNotEmpty() },
            sceneVectors = scenes.encode(),
            ratingReview = !ratingAvailable ||
                coverage.needsReview(positiveUnconfirmed = positiveCount == 1 && gifPeak < BinaryRating.STRONG) ||
                (positiveCount == 1 && gifPeak < BinaryRating.STRONG) ||
                fallbackDecoded,
            concepts = modelMatches.associate { it.first.id to it.second },
            sampledMs = sampledMs.sorted(),
            timedTags = modelMatches.mapNotNull { evidence[it.first.id] }
                .filterNot { it.id in FrameEvidence.totalIds } + countSamples,
            visual = bestHeads?.visual?.takeIf { it.isNotEmpty() },
            wdCategories = wdTagCategories,
            blockHash = bestFrameBlockHash,
            faceCenterX = bestFace.centerX,
            faceCenterY = bestFace.centerY,
            faceBoxNorm = bestFace.boxNorm,
            faceCount = bestFace.faceCount,
            aestheticScore = bestAesthetic,
            textRatio = bestTextRatio,
            videoRepJpeg = repJpeg,
            coverage = coverage,
        )
    }

    open fun tagVideo(
        file: File,
        displayName: String,
        fallbackDurationMs: Long?,
        checkpoint: ByteArray? = null,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在读取视频信息…", 0.02f)
            retriever.setDataSource(file.absolutePath)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, checkpoint, onStage)
        } finally {
            retriever.release()
        }
    }

    open fun tagVideoUri(
        uri: Uri,
        displayName: String,
        fallbackDurationMs: Long?,
        checkpoint: ByteArray? = null,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在读取视频信息…", 0.02f)
            retriever.setDataSource(context, uri)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, checkpoint, onStage)
        } finally {
            retriever.release()
        }
    }

    open fun tagVideoDataSource(
        dataSource: MediaDataSource,
        displayName: String,
        fallbackDurationMs: Long?,
        checkpoint: ByteArray? = null,
        onStage: (String, Float) -> Unit = { _, _ -> },
    ): TaggingResult {
        ensureLoaded {}
        val retriever = MediaMetadataRetriever()
        return try {
            onStage("正在流式解析视频帧…", 0.02f)
            retriever.setDataSource(dataSource)
            tagVideoFromRetriever(retriever, displayName, fallbackDurationMs, checkpoint, onStage)
        } finally {
            retriever.release()
        }
    }

    /** Stage 2: Extract 768-dim Float16 SigLIP2 vector from a cached 256px representative JPEG frame. */
    open fun extractSiglipForEncodedFrame(encodedBytes: ByteArray): ByteArray? {
        if (wdSlot?.isActive != true || encodedBytes.isEmpty()) return null
        val decoded = BitmapFactory.decodeByteArray(encodedBytes, 0, encodedBytes.size) ?: return null
        return try {
            runSiglipVision(decoded)?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
        } finally {
            decoded.recycle()
        }
    }

    /** B2：视觉/差分向量改为复用主模型 emb_vis(1024)，不再单独加载 DINOv2-Small。 */
    @Synchronized
    open fun ensureDinoVisionOnly(onStatus: (String) -> Unit = {}): Boolean {
        return try {
            ensureLoaded(onStatus)
            wdSlot?.isActive == true
        } catch (_: Throwable) {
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
        if (wdSlot?.isActive != true) return null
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

    internal fun extractPrimaryVectorsForImage(file: File): Pair<ByteArray?, ByteArray?>? {
        if (wdSlot?.isActive != true) return null
        val bitmap = decodeBitmap(file, maxSize = 2048) ?: return null
        try {
            val (semantic, visual) = runMainEmbedding(bitmap) ?: return null
            return Pair(
                semantic.takeIf { it.size == 768 }?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) },
                visual.takeIf { it.size == 1024 }?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) },
            )
        } finally {
            bitmap.recycle()
        }
    }

    /** Stage 2: Extract 512-dim Float16 semantic (Chinese-CLIP) vector from image file. */
    open fun extractSiglipForImage(file: File): ByteArray? {
        if (wdSlot?.isActive != true) return null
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
        if (wdSlot?.isActive != true) return null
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
        if (wdSlot?.isActive != true) return null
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
        if (wdSlot?.isActive != true) return null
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
    /** Never infer tags or ratings from normalized retrieval weights. */
    internal open fun extractSparseIndex(file: File): ByteArray? {
        val info = GifHeaderParser.inspect(file)
        val bitmap = if (info.isGif) {
            decodeGifFrameAt(file, (info.totalDurationMs * 0.45f).toInt(), 1536)
        } else decodeBitmap(file, maxSize = 1536)
        bitmap ?: return null
        return try {
            val output = runWdConvNext(bitmap)
            if (output.jtp.size != JTP_TAG_COUNT) return null
            AiFeatureCodec.encodeSparseTags(output.probs, output.jtp, wdTagCategories)
        } finally {
            bitmap.recycle()
        }
    }

    private fun tagVideoFromRetriever(
        retriever: MediaMetadataRetriever,
        displayName: String,
        fallbackDurationMs: Long?,
        checkpoint: ByteArray?,
        onStage: (String, Float) -> Unit,
    ): TaggingResult {
        val traceId = if (RatingTrace.enabled) java.util.UUID.randomUUID().toString() else null
        val tagScores = HashMap<String, Float>()
        val tagHits = HashMap<String, Int>()
        val countSamples = ArrayList<TimedConcept>()
        var framesSeen = 0
        val positiveTimesUs = ArrayList<Long>()
        val seenSignatures = ArrayList<IntArray>()
        var usedHigh = false
        var lastSignature: IntArray? = null

        val sampledMs = ArrayList<Long>()
        val evidence = LinkedHashMap<String, TimedConcept>()
        var ratingAvailable = false
        var bestHeads: StudentHeads? = null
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
        val uniform = VideoSampling.frameTimesUs(durationMs)
        val reducedFastPlan = uniform.size <= 6
        recordVisualModelConfig()
        if (reducedFastPlan) TaggingDiagnostics.workerEvent("video_plan", "fast_short_" + uniform.size)
        val segmented = checkpoint != null && durationMs >= VideoCheckpoint.LONG_VIDEO_MS
        val planId = "$visualEngineId:routed-14:${options.repairSubjectsOnly}:$ratingThreshold:${options.enableFurryJtp}:${options.sensitivity}:${options.profile}:${options.mode}:${options.includeCharacterTags}:${options.thresholdOverrides.hashCode()}"
        val saved = VideoCheckpoint.decode(checkpoint, planId, durationMs, uniform.size)
        val scenes = SceneVectors.decode(saved?.sceneVectors, durationMs) ?: SceneVectors()
        val frameTimes = (saved?.frameTimes?.takeIf { it.isNotEmpty() }
            ?: videoSamplePlan(retriever, durationMs, uniform, frameWidth, frameHeight)).toMutableList()
        val baseCount = frameTimes.size
        var ratingPeak = saved?.ratingPeak ?: 0f
        val start = saved?.nextFrame ?: 0
        var bestFrameUs = -1L
        if (saved != null) {
            sampledMs.addAll(saved.sampledMs)
            framesSeen = saved.framesSeen
            positiveTimesUs.addAll(saved.positiveTimesUs)
            ratingAvailable = saved.ratingAvailable
            usedHigh = saved.usedHigh
            lastSignature = saved.signature
            seenSignatures.addAll(saved.previousSignatures)
            saved.signature?.let { seenSignatures.add(it) }
            tagHits.putAll(saved.hits)
            countSamples.addAll(saved.countSamples)
            evidence.putAll(saved.evidence)
            saved.evidence.forEach { (id, hit) -> tagScores[id] = hit.score }
            bestFrameUs = saved.bestFrameUs
            bestFrameEnergy = saved.bestEnergy
            bestHeads = saved.bestHeads
            bestAesthetic = bestHeads?.aesthetic ?: 0f
        }

        var repJpeg: ByteArray? = null
        var primaryDecodedCount = 0
        var fastRatingUncertain = false
        var baseDecoded = 0
        var baseSkipped = 0
        var baseScored = 0
        var baseMissing = 0
        var scenePlanned = 0
        var sceneCovered = 0
        var extraScored = 0
        var extraMissing = 0
        val uniformSet = uniform.toHashSet()
        val ratingOnlyTimes = HashSet<Long>()
        val ratingHintKeys = setOf(
            "furry", "furry_male", "furry_female", "comic", "realistic",
            "photorealistic", "3d", "cosplay", "no_humans",
        )
        var ratingHints: Map<String, Float> = emptyMap()
        var coverage = FrameCoverage(basePlanned = baseCount)
        try {
            var position = start
            while (position < frameTimes.size || position == baseCount) {
                if (position == baseCount) {
                    if (positiveTimesUs.isNotEmpty() && durationMs > 0 &&
                        !BinaryRating.confirmed(ratingPeak, positiveTimesUs)
                    ) {
                        val stepUs = (durationMs * 1000 / 10).coerceIn(40_000L, 250_000L)
                        val neighbors = positiveTimesUs.take(3).flatMap { listOf(it - stepUs, it + stepUs) }
                        val added = neighbors.distinct().filter {
                            it in 0 until durationMs * 1000L && it !in frameTimes
                        }
                        frameTimes.addAll(added)
                        // Neighbour confirmation only needs the rating chain, not tags/vectors.
                        ratingOnlyTimes.addAll(added)
                    } else if (reducedFastPlan && (
                        fastRatingUncertain || framesSeen < 2 || primaryDecodedCount < baseCount
                    )) {
                        val added = fastVideoSupplementalTimesUs(uniform).filter { it !in frameTimes }
                        frameTimes.addAll(added)
                        ratingOnlyTimes.addAll(added)
                    }
                    val checkedMs = frameTimes.mapTo(HashSet()) { it / 1000L }
                    frameTimes.addAll(FrameEvidence.detailProbesMs(
                        tagHits, evidence, detailIds, checkedMs, durationMs, 0.68f,
                    ).map { it * 1000L })
                    if (position == frameTimes.size) break
                }
                if (segmented && position < baseCount && position - start >= VideoCheckpoint.SEGMENT_FRAMES) {
                    val segment = VideoCheckpoint(
                        position, sampledMs, framesSeen, positiveTimesUs, ratingAvailable, usedHigh,
                        lastSignature, tagHits, evidence, bestFrameUs, bestFrameEnergy, bestHeads,
                        countSamples, frameTimes, scenes.encode(), ratingPeak,
                        previousSignatures = seenSignatures.dropLast(1),
                    )
                    throw VideoSegmentReady(segment.encode(planId, durationMs, uniform.size))
                }
                val index = position++
                if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
                val timeUs = frameTimes[index]
                val isBase = index < baseCount
                val isScene = isBase && timeUs !in uniformSet
                val base = 0.05f + 0.80f * index / maxOf(baseCount + 2, frameTimes.size)
                onStage("读取视频关键帧 ${index + 1}/${frameTimes.size}…", base)
                val frame = extractVideoFrame(
                    retriever, timeUs, frameWidth, frameHeight,
                    exactTime = options.mode != TaggingMode.FAST || (reducedFastPlan && index == 0) ||
                        index >= baseCount - 1 || timeUs !in uniform,
                )
                if (frame == null) {
                    if (isBase) baseMissing++ else extraMissing++
                    continue
                }
                if (isBase) {
                    primaryDecodedCount++
                    baseDecoded++
                    if (isScene) scenePlanned++
                }
                val limited = limitBitmap(frame, 512)
                try {
                    val timeMs = timeUs / 1000
                    sampledMs += timeMs
                    val sig = computeFrameSignature(limited)
                    val skip = shouldSkipVideoFrame(
                        isFlat = isFlatFrame(sig),
                        isNearDuplicate = framesSeen > 0 && isNearDuplicateFrame(sig, lastSignature),
                        framesAnalysed = framesSeen,
                        isLastSample = index == baseCount - 1,
                    )
                    if (skip && (isBase || isFlatFrame(sig))) {
                        if (isBase) {
                            baseSkipped++
                            if (isScene) sceneCovered++
                        }
                        continue
                    }
                    // Keyframe fallback may return a previously analysed frame at a new timestamp.
                    if (seenSignatures.any { it.contentEquals(sig) }) {
                        if (isBase) {
                            baseSkipped++
                            if (isScene) sceneCovered++
                        }
                        continue
                    }
                    seenSignatures.add(sig)
                    lastSignature = sig

                    // Rating-only supplemental/neighbour frames skip the main model and vectors.
                    // Specialists need the main-model embeddings, so they keep the full path.
                    if (timeUs in ratingOnlyTimes && specialists == null) {
                        val assessment = readRatingScore(
                            limited, HashMap(ratingHints), traceId = traceId, frameMs = timeMs,
                            cropId = "rating_only",
                        )
                        val score = assessment.value
                        if (score != null) {
                            extraScored++
                            ratingAvailable = true
                        } else {
                            extraMissing++
                        }
                        if (reducedFastPlan && (score == null || abs(score - ratingThreshold) <= 0.10f)) {
                            fastRatingUncertain = true
                        }
                        if (score != null && score >= ratingThreshold) {
                            ratingPeak = maxOf(ratingPeak, score)
                            positiveTimesUs += timeUs
                        }
                        continue
                    }
                    framesSeen++

                    onStage("识别视频关键帧 ${index + 1}/${frameTimes.size}…", base + 0.04f)
                    val frameWd = runWdConvNext(limited, includeFeatures = !options.repairSubjectsOnly)
                    scenes.add(timeMs, frameWd.semantic)
                    val fullScores = HashMap(frameWd.scores)
                    val assessment = readRatingScore(limited, fullScores, traceId = traceId, frameMs = timeMs, cropId = "frame")
                    ratingHints = HashMap<String, Float>().also { hints ->
                        for (key in ratingHintKeys) fullScores[key]?.let { hints[key] = it }
                    }
                    val fusedScores: MutableMap<String, Float> = if (!options.repairSubjectsOnly && options.mode == TaggingMode.HIGH && framesSeen <= 2) {
                        val crops = extractDetailCrops(limited, firstOnly = true)
                        if (crops.isNotEmpty()) {
                            usedHigh = true
                            val cropScores = try {
                                crops.map(::detailScores)
                            } finally {
                                crops.forEach { it.recycle() }
                            }
                            mergeMultiCropScores(fullScores, cropScores, subjectColumns)
                        } else {
                            HashMap(fullScores)
                        }
                    } else {
                        HashMap(fullScores)
                    }

                    val rawRating = assessment.value
                    val extra = predictSpecialists(frameWd, rawRating)
                    val score = extra.rating ?: rawRating
                    val safetyNsfw = score ?: 0f
                    if (score != null) {
                        ratingAvailable = true
                        if (isBase) baseScored++ else extraScored++
                        if (isScene) sceneCovered++
                    } else {
                        if (isBase) baseMissing++ else extraMissing++
                    }
                    val nudeDetections = if (safetyNsfw > 0f) {
                        NudeDetections(explicitMax = safetyNsfw)
                    } else {
                        NudeDetections()
                    }
                    applyNudeDetections(fusedScores, nudeDetections)

                    if (reducedFastPlan && (
                        score == null || abs(score - ratingThreshold) <= 0.10f
                    )) fastRatingUncertain = true
                    if (safetyNsfw >= ratingThreshold) {
                        ratingPeak = maxOf(ratingPeak, safetyNsfw)
                        positiveTimesUs += timeUs
                    }

                    val mapped = catalog!!.mapScoresDetailed(
                        domain = assessment.subjectDomain,
                        actions = extra.actions,
                        scores = fusedScores,
                        thresholdOverrides = options.thresholdOverrides,
                        profile = options.profile,
                        sensitivity = options.sensitivity,
                        includeCharacterTags = options.includeCharacterTags,
                        jtpScores = if (options.enableFurryJtp) buildJtpScoreMap(frameWd.jtp) else emptyMap(),
                    )
                    for ((definition, confidence) in mapped.matched) {
                        if (definition.id in FrameEvidence.totalIds) {
                            countSamples += TimedConcept(definition.id, timeMs, confidence)
                        }
                        tagScores[definition.id] = maxOf(tagScores[definition.id] ?: 0f, confidence)
                        tagHits[definition.id] = (tagHits[definition.id] ?: 0) + 1
                        if (confidence > (evidence[definition.id]?.score ?: 0f)) {
                            evidence[definition.id] = TimedConcept(definition.id, timeMs, confidence)
                        }
                    }

                    val energy = mapped.matched.sumOf { it.second.toDouble() }.toFloat() +
                        mapped.matched.size * 0.04f
                    if (bestHeads == null || energy > bestFrameEnergy) {
                        bestFrameUs = timeUs
                        bestFrameEnergy = energy
                        bestHeads = frameWd
                        bestAesthetic = frameWd.aesthetic
                        bestFrameBitmap?.recycle()
                        bestFrameBitmap = limited.copy(Bitmap.Config.ARGB_8888, false)
                    }

                } finally {
                    if (limited !== frame) frame.recycle()
                    limited.recycle()
                }
            }

            coverage = FrameCoverage(
                basePlanned = baseCount,
                baseDecoded = baseDecoded,
                baseSkipped = baseSkipped,
                baseScored = baseScored,
                baseMissing = baseMissing,
                scenePlanned = scenePlanned,
                sceneCovered = sceneCovered,
                extraPlanned = (frameTimes.size - baseCount).coerceAtLeast(0),
                extraScored = extraScored,
                extraMissing = extraMissing,
            )
            if (RatingTrace.enabled) RatingTrace.recordCoverage(traceId, coverage.toJson())
            if (framesSeen == 0) throw IllegalArgumentException("视频没有可解码的帧")
            if (!options.repairSubjectsOnly && bestFrameBitmap == null && bestFrameUs >= 0L) {
                bestFrameBitmap = extractVideoFrame(retriever, bestFrameUs, frameWidth, frameHeight, exactTime = true)
            }
            if (!options.repairSubjectsOnly) bestFrameBitmap?.let { rep ->
                onStage("提取视频封面特征与画质评分…", 0.90f)
                if (bestAesthetic <= 0f) {
                    bestAesthetic = studentAestheticOf(rep)
                }
                bestFace = runC4AnimeFace(rep)
                bestFrameBlockHash = AiFeatureCodec.computeBlockSignature(rep, emptyList())
                if (!options.repairSubjectsOnly && bestHeads?.semantic?.isNotEmpty() != true) repJpeg = encodeRepresentativeFrame(rep)
            }
        } finally {
            bestFrameBitmap?.recycle()
        }

        onStage("正在汇总视频标签…", 0.97f)
        val minHits = if (framesSeen >= 4) 2 else 1
        val dominant = FrameEvidence.dominantCount(countSamples, durationMs)
        val supported = tagScores.entries
            .filter { (id, confidence) ->
                id == dominant || (tagHits[id] ?: 0) >= minHits || confidence >= 0.68f
            }
            .mapNotNull { (id, confidence) ->
                catalog!!.byId[id]?.let { it to confidence }
            }
        val modelMatches = FrameEvidence.resolve(supported, dominant)
        val mergedPairs = mergeTagPairs(
            matches = filenameHints(displayName) + modelMatches,
        )
        return TaggingResult(
            tags = mergedPairs.map { it.first },
            isR18 = BinaryRating.confirmed(ratingPeak, positiveTimesUs),
            usedHighAccuracy = usedHigh,
            tagConfidences = mergedPairs.toMap(),
            memoryDowngraded = false,
            wdRawProbs = bestHeads?.probs,
            jtpRawProbs = bestHeads?.jtp?.takeIf { options.enableFurryJtp && it.isNotEmpty() },
            semantic = bestHeads?.semantic?.takeIf { it.isNotEmpty() },
            sceneVectors = scenes.encode(),
            ratingReview = coverage.needsReview(
                positiveUnconfirmed = positiveTimesUs.isNotEmpty() &&
                    !BinaryRating.confirmed(ratingPeak, positiveTimesUs),
            ) || !ratingAvailable ||
                (positiveTimesUs.isEmpty() && if (reducedFastPlan) {
                    primaryDecodedCount < baseCount || fastRatingUncertain
                } else {
                    durationMs <= 0L || sampledMs.size < baseCount
                }),
            concepts = modelMatches.associate { it.first.id to it.second },
            sampledMs = sampledMs.distinct().sorted(),
            timedTags = modelMatches.mapNotNull { evidence[it.first.id] }
                .filterNot { it.id in FrameEvidence.totalIds } + countSamples,
            visual = bestHeads?.visual?.takeIf { it.isNotEmpty() },
            wdCategories = wdTagCategories,
            blockHash = bestFrameBlockHash,
            faceCenterX = bestFace.centerX,
            faceCenterY = bestFace.centerY,
            faceBoxNorm = bestFace.boxNorm,
            faceCount = bestFace.faceCount,
            aestheticScore = bestAesthetic,
            textRatio = 0f,
            videoRepJpeg = repJpeg,
            coverage = coverage,
        )
    }

    /**
     * LEGACY: no production caller since the routed rating pipeline (RatingPipeline/BinaryRating).
     * Kept only for old fixture tests; do not use for new rating logic.
     */
    @Deprecated("Legacy cached-score helper; production rating uses RatingPipeline/BinaryRating.")
    internal fun computeFusedR18(
        wdExplicit: Float,
        nudeExplicit: Float,
        legacyA6: Float = 0f,
    ): Boolean =
        BinaryRating.positive(wdExplicit, nudeExplicit) ||
            legacyA6 >= 0.72f ||
            (legacyA6 >= 0.48f && maxOf(wdExplicit, nudeExplicit) >= 0.30f)

    private fun extractVideoFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        frameWidth: Int,
        frameHeight: Int,
        exactTime: Boolean = false,
    ): Bitmap? {
        val preferred = if (exactTime) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val fallback = if (exactTime) MediaMetadataRetriever.OPTION_CLOSEST_SYNC else MediaMetadataRetriever.OPTION_CLOSEST
        if (frameWidth > 0 && frameHeight > 0) {
            retriever.getScaledFrameAtTime(
                timeUs,
                preferred,
                frameWidth,
                frameHeight,
            )?.let { return it }
            retriever.getScaledFrameAtTime(
                timeUs,
                fallback,
                frameWidth,
                frameHeight,
            )?.let { return it }
        }
        return retriever.getFrameAtTime(timeUs, preferred)
            ?: retriever.getFrameAtTime(timeUs, fallback)
    }

    private fun videoSamplePlan(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        uniform: List<Long>,
        width: Int,
        height: Int,
    ): List<Long> {
        if (durationMs < VideoCheckpoint.LONG_VIDEO_MS || width <= 0 || height <= 0) return uniform
        val probes = ArrayList<Pair<Long, IntArray>>()
        val scale = 96f / maxOf(width, height)
        // 1 fps sampling can produce up to 240 frames; keep the low-resolution scene probe
        // budget bounded (<= 120) instead of growing with the frame count.
        val probeCount = minOf(120, maxOf(8, uniform.size))
        for (time in sampleTimesUs(durationMs, probeCount)) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
            val frame = try {
                retriever.getScaledFrameAtTime(
                    time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    (scale * width).toInt().coerceAtLeast(1), (scale * height).toInt().coerceAtLeast(1),
                )
            } catch (_: IllegalArgumentException) {
                null
            } ?: continue
            try {
                probes += time to computeFrameSignature(frame)
            } finally {
                frame.recycle()
            }
        }
        return FrameEvidence.scenePlan(uniform, probes)
    }

    private fun sampleTimesUs(durationMs: Long, frameCount: Int): List<Long> {
        if (durationMs <= 0) return listOf(0L)
        val lastUs = (durationMs.coerceAtMost(Long.MAX_VALUE / 1000) * 1000 - 1).coerceAtLeast(0)
        return (0 until frameCount).map { index ->
            (index.toDouble() / (frameCount - 1).coerceAtLeast(1) * lastUs).toLong()
        }.distinct()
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
        fun make(cpuOnly: Boolean): Pair<OrtSession, TaggingAcceleration> {
            var registered = TaggingAcceleration.CPU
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
                            .onSuccess { registered = TaggingAcceleration.NNAPI }
                        TaggingAcceleration.QNN -> runCatching { addQnn(mapOf("backend_type" to "htp")) }
                            .onSuccess { registered = TaggingAcceleration.QNN }
                        TaggingAcceleration.CPU -> Unit
                    }
                }
            }
            return try {
                env.createSession(buffer.duplicate(), sessionOptions).also { sessionOptions.close() } to registered
            } catch (e: Throwable) {
                sessionOptions.close()
                throw e
            }
        }
        val label = "session(${buffer.remaining() / 1048576}MiB accel=${options.acceleration})"
        val started = SystemClock.elapsedRealtime()
        return try {
            make(cpuOnly = false).also { (_, provider) ->
                if (allowAccel) wdRegisteredProvider = provider
                AppLogger.model("AutoTagger", label, "load", SystemClock.elapsedRealtime() - started)
            }.first
        } catch (e: Throwable) {
            if (e is java.util.concurrent.CancellationException) throw e
            // 完整异常栈入日志：真机 NNAPI/QNN 回退与 ONNX 算子缺失都靠它定位。
            AppLogger.model("AutoTagger", label, "load_failed", SystemClock.elapsedRealtime() - started, e)
            make(cpuOnly = true).also { (_, provider) ->
                if (allowAccel) wdRegisteredProvider = provider
                AppLogger.model("AutoTagger", label, "load_cpu_fallback", SystemClock.elapsedRealtime() - started)
            }.first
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

    private class WdTagTable(
        val names: List<String>,
        val categories: IntArray,
        val suppressed: BooleanArray,
    )

    private fun readWdTagTable(csvBytes: ByteArray): WdTagTable {
        // v3.2.2: pictag_v322_wd_tags.json = {"count":22000,"r18":[..],"tags":[[name,active,catInt],..]}
        val root = JSONObject(String(csvBytes, Charsets.UTF_8))
        val arr = root.getJSONArray("tags")
        val r18 = HashSet<Int>(640)
        root.optJSONArray("r18")?.let { arr18 ->
            for (i in 0 until arr18.length()) r18 += arr18.getInt(i)
        }
        val names = ArrayList<String>(arr.length())
        val cats = IntArray(arr.length())
        val suppressed = BooleanArray(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            names += row.getString(0)
            cats[i] = row.optInt(2, 0)
            suppressed[i] = row.optInt(1, 1) == 0 || i in r18
        }
        return WdTagTable(names, cats, suppressed)
    }

    fun diagnoseImage(file: File, displayName: String): TagDiagnostics {
        ensureLoaded {}
        val decoded = decodeBitmap(file) ?: throw IllegalStateException("无法解码图片")
        val bitmap = limitBitmap(compositeOnWhite(decoded), 2048)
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
        val times = VideoSampling.frameTimesUs(durationMs)
        val timeUs = times[times.size / 2]
        val frame = extractVideoFrame(retriever, timeUs, 0, 0)
            ?: throw IllegalStateException("无法读取视频帧")
        val limited = limitBitmap(frame, 1280)
        return try {
            val result = diagnoseBitmap(limited, displayName)
            result.copy(rawStats = "视频单帧预览 $timeUs μs · " + result.rawStats)
        } finally {
            if (limited !== frame) frame.recycle()
            limited.recycle()
        }
    }

    private val specialists by lazy { SpecialistHeads.load(context) }
    // An unverified filename cannot override a trained visual head.
    private fun filenameHints(name: String): List<Pair<TagRule, Float>> {
        if (options.repairSubjectsOnly) return emptyList()
        val hints = catalog!!.filenameTags(name).filterNot {
            it.first.id in detailIds || SubjectPolicy.targets(it.first) || !SubjectPolicy.allow(it.first, RoutedRating.Domain.PHOTO)
        }
        val heads = specialists ?: return hints
        return hints.filterNot { heads.coversAction(wdAssetSha, it.first.id) }
    }

    private fun predictSpecialists(wd: StudentHeads, rating: Float?) =
        specialists?.predict(wdAssetSha, wd.semantic, wd.visual, rating) ?: SpecialistResult()

    private fun diagnoseBitmap(bitmap: Bitmap, displayName: String): TagDiagnostics {
        val wd = runWdConvNext(bitmap, includeAll = true, includeFeatures = true)
        val rawScores = wd.scores
        val mutableScores = HashMap(rawScores)
        val trace = StringBuilder()
        val assessment = readRatingScore(bitmap, mutableScores, trace)
        val rawRating = assessment.value
        val extra = predictSpecialists(wd, rawRating)
        val nudeDetections = NudeDetections(explicitMax = extra.rating ?: rawRating ?: 0f)
        applyNudeDetections(mutableScores, nudeDetections)
        val safetyNsfw = nudeDetections.explicitMax
        val c2 = runC2TextDetector(bitmap)
        val c4 = runC4AnimeFace(bitmap)
        val aes = wd.aesthetic

        val filenameMatches = filenameHints(displayName)
        val matches = catalog!!.mapScoresDetailed(
            domain = assessment.subjectDomain,
            actions = extra.actions,
            scores = mutableScores,
            jtpScores = if (options.enableFurryJtp) buildJtpScoreMap(wd.jtp) else emptyMap(),
            thresholdOverrides = options.thresholdOverrides,
            profile = options.profile,
            sensitivity = options.sensitivity,
            includeCharacterTags = options.includeCharacterTags,
        ).matched + filenameMatches

        val isR18 = safetyNsfw >= ratingThreshold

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
            rawStats = lastRawStats + " | " + (if (wd.fortuna != null) "Fortuna 已运行" else "Fortuna 未运行") +
                " | 专项分类头=" + SpecialistHeads.statusLabel(context) +
                " | 文字检测=" + if (ppOcrDetSlot?.isActive == true) "PP-OCRv4 已加载" else "PP-OCRv4 未加载/资源缺失" +
                " | 评分模型降级=" + experts.unavailableNames().ifEmpty { listOf("无") }.joinToString(",") +
                " | " + trace,
            thresholdSample = listOf("solo", "multiple", "gag", "white_pantyhose")
                .mapNotNull { id ->
                    catalog?.byId?.get(id)?.let { "${it.id}=${it.threshold}/${it.excludeThreshold}" }
                }
                .joinToString(", "),
            a6ExplicitScore = safetyNsfw,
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

    private fun recordVisualModelConfig() {
        if (!TaggingDiagnostics.enabled) return
        // ORT can still assign individual operations to CPU. This records registration, not placement.
        TaggingDiagnostics.workerEvent(
            "visual_config",
            "engine=" + visualEngineId + ";side=" + visualInputSide + ";threads=" + lastThreads +
                ";requested=" + options.acceleration + ";registered=" + wdRegisteredProvider,
        )
    }

    private fun runWdConvNext(
        bitmap: Bitmap,
        includeAll: Boolean = false,
        includeFeatures: Boolean = false,
    ): StudentHeads {
        val slot = wdSlot ?: throw IllegalStateException("ConvNeXt v3 未加载")
        val inputSide = visualInputSide
        val input = wdConvNextInputBuffer(bitmap, inputSide)
        var jtpOut: FloatArray = FloatArray(0)
        var aestheticOut: Float = 0f
        var semantic = FloatArray(0)
        var visual = FloatArray(0)
        // 门控在推理前判定一次：门控不过就不读中间张量、不加载侧挂会话。
        val fortunaWanted = (includeAll || includeFeatures) && shouldRunFortunaSide()
        var fortunaOut: FortunaSideOutputs? = null
        val startTime = SystemClock.elapsedRealtime()
        val view = if (includeFeatures) "full" else "detail"
        TaggingDiagnostics.workerEvent("model_start", view)
        val flat = slot.useSession { session, inputName ->
            val tensor = OnnxTensor.createTensor(
                env,
                input,
                longArrayOf(1, 3, inputSide.toLong(), inputSide.toLong()),
            )
            try {
                val available = session.outputNames
                val outputs = if (fortunaWanted) available else buildSet {
                    add(if ("logits_d" in available) "logits_d" else available.first())
                    if ((options.enableFurryJtp || includeAll) && "logits_j" in available) add("logits_j")
                    if ("aes" in available) add("aes")
                    if (includeFeatures) {
                        for (head in listOf("emb_sem", "emb_vis")) if (head in available) add(head)
                    }
                }
                session.run(mapOf(inputName to tensor), outputs).use { result ->
                    if (includeFeatures) {
                        semantic = readTensorFloats(result, "emb_sem")
                        visual = readTensorFloats(result, "emb_vis")
                    }
                    // v3.2.2 六输出：logits_d / logits_j / aes / emb_sem / emb_vis / sp_64
                    (result.get("logits_j").orElse(null) as? OnnxTensor)?.let { t ->
                        jtpOut = readProbabilityBuffer(t, null)
                    }
                    (result.get("aes").orElse(null) as? OnnxTensor)?.let { t ->
                        val output = t.floatBuffer
                        if (output.limit() > 0) aestheticOut = output.get(0)
                    }
                    // 命运之轮：同一份 Result 里顺带取 s2/s3/s4/pooled，喂给侧挂适配器。
                    if (fortunaWanted) fortunaOut = runFortunaSideFrom(result)
                    val output = (result.get("logits_d").orElse(null) as? OnnxTensor)
                        ?: (result.get(0) as OnnxTensor)
                    readProbabilityBuffer(output, wdSuppressed)
                }
            } finally {
                tensor.close()
            }
        } ?: throw InterruptedException("ConvNeXt v3 会话已关闭")
        TaggingDiagnostics.workerEvent("model_end", view, SystemClock.elapsedRealtime() - startTime)
        if (flat.size != wdTagNames.size) {
            throw IllegalStateException("ConvNeXt v3 输出 ${flat.size} 与词表 ${wdTagNames.size} 不一致")
        }
        val gate = deriveStudentGates(flat)
        var rawMax = -Float.MAX_VALUE
        var rawSum = 0.0
        for (value in flat) {
            if (value > rawMax) rawMax = value
            rawSum += value
        }
        val rawMean = rawSum / flat.size
        if (includeAll) {
            lastRawStats = String.format(
                java.util.Locale.US,
                "max=%.4f mean=%.6f active=%d",
                rawMax,
                rawMean,
                wdSuppressed.count { !it },
            )
        } else {
            if (rawMean.isNaN() || rawMax <= 0f) {
                throw IllegalStateException(
                    "识别输出异常（最高分 " +
                        String.format(java.util.Locale.US, "%.4f", rawMax) +
                        "），请到设置 → 模型诊断查看详细数据。",
                )
            }
        }
        val columnCount = if (includeAll) wdTagNames.size else 256
        val scores = HashMap<String, Float>(columnCount * 4 / 3 + 1)
        if (includeAll) {
            for (index in wdTagNames.indices) {
                if (wdSuppressed.getOrNull(index) == true) continue
                scores[wdTagNames[index]] = flat[index]
            }
        } else {
            for (index in wdScoreColumns) {
                val value = flat[index]
                if (value >= 0.10f) scores[wdTagNames[index]] = value
            }
        }
        return StudentHeads(
            probs = flat,
            scores = scores,
            jtp = jtpOut,
            gate = gate,
            aesthetic = aestheticOut,
            semantic = semantic,
            visual = visual,
            fortuna = fortunaOut,
        )
    }

    /** 读取一个 float 输出并就地做 sigmoid；[suppress] 命中的列强清零（mask_d=0 / R18 黑名单）。 */
    private fun readProbabilityBuffer(tensor: OnnxTensor, suppress: BooleanArray?): FloatArray {
        val buffer = tensor.floatBuffer
        buffer.rewind()
        val out = FloatArray(buffer.remaining())
        buffer.get(out)
        for (i in out.indices) {
            if (suppress != null && suppress.getOrNull(i) == true) {
                out[i] = 0f
            } else {
                out[i] = (1.0 / (1.0 + exp(-out[i].toDouble()))).toFloat()
            }
        }
        return out
    }

    /**
     * v3.2.2 学生模型不再单独输出 gate 头，这里用标签概率合成等价门控：
     * [0]=explicit（NSFW 门控）、[1]=文字/漫画门控、[2]=0（无不确定性门控）。
     */
    private fun deriveStudentGates(probs: FloatArray): FloatArray {
        fun at(name: String): Float = wdTagIndex[name]?.let { probs.getOrNull(it) } ?: 0f
        val nsfw = at("explicit")
        val text = maxOf(at("comic"), at("speech_bubble"), at("4koma"), at("text_focus"))
        return floatArrayOf(nsfw, text, 0f)
    }

    /** 三档路由：16G+ 全量融合；8G/12G 默认只在疑难样本上触发，开启串行高精后 100% 触发。 */
    internal fun shouldRunCamie(scores: Map<String, Float>): Boolean {
        // v1.2.9：Camie 模型（GPL-3.0）已从 assets 移除，二级补标关闭。
        return false
    }

    /** Camie v2 词表：pruned_index 必须连续，danbooru_head_index 用于把结果映射回学生词表。 */
    @Synchronized
    private fun ensureCamieLoaded(): Boolean {
        // v1.2.9：Camie 模型已移除，永远加载失败，调用方据此跳过补标。
        return false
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
        // v1.2.9：Camie 已移除，直接返回空补充结果。
        return null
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

    private fun detailScores(bitmap: Bitmap): Map<String, Float> {
        val scores = HashMap(runWdConvNext(bitmap).scores)
        experts.wd(bitmap, scores, expertColumns, crossCheck)
        return scores
    }

    private fun readRatingScore(
        bitmap: Bitmap,
        scores: MutableMap<String, Float>,
        trace: StringBuilder? = null,
        traceId: String? = null,
        frameMs: Long? = null,
        cropId: String? = null,
    ): FrameRating {
        val levels = experts.wd(bitmap, scores, expertColumns, crossCheck)
        val full = ratingPipeline.evaluate(bitmap, levels, scores, trace, traceId, frameMs, cropId)
        val long = maxOf(bitmap.width, bitmap.height)
        val short = minOf(bitmap.width, bitmap.height)
        val strip = long >= 2.2f * short
        if (short < 64 || (!strip && !full.checkRegion)) return full
        // A disputed regular image gets one centre probe. A strip uses independent panels.
        val count = if (strip) kotlin.math.ceil(long.toDouble() / short).toInt().coerceIn(2, 5) else 1
        val span = if (strip) maxOf(short, (long + count - 1) / count).coerceAtMost(long) else 0
        val panels = ArrayList<Float>(count)
        for (i in 0 until count) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
            val panel = if (strip) {
                val start = (long - span) * i / (count - 1)
                if (bitmap.height > bitmap.width) Bitmap.createBitmap(bitmap, 0, start, short, span)
                else Bitmap.createBitmap(bitmap, start, 0, span, short)
            } else {
                val edge = (short * 0.80f).toInt()
                Bitmap.createBitmap(bitmap, (bitmap.width - edge) / 2, (bitmap.height - edge) / 2, edge, edge)
            }
            try {
                val local = HashMap<String, Float>()
                val grades = experts.wd(panel, local, expertColumns)
                // hotfix.14: a single panel must not overturn subject evidence (furry / gender /
                // headcount / species) for the whole image. Only detail-style tags may merge.
                if (strip && !options.repairSubjectsOnly) mergeCropInto(scores, local, subjectColumns)
                if ((full.value ?: 0f) < BinaryRating.STRONG) {
                    val vote = ratingPipeline.evaluate(
                        panel, grades, local, null, traceId, frameMs,
                        cropId = (cropId ?: "full") + ":panel_$i",
                    ).value
                    if (vote != null) panels.add(vote)
                }
            } finally {
                if (panel !== bitmap) panel.recycle()
            }
        }
        trace?.append(", 局部复核=")?.append(panels)
        val finalValue = BinaryRating.withPanels(full.value, panels)
        if (panels.isNotEmpty()) {
            RatingTrace.recordPanelReview(traceId, frameMs, cropId, panels, finalValue, ratingThreshold)
        }
        return full.copy(
            value = finalValue,
            evidence = full.evidence?.copy(panels = panels),
            decision = full.decision?.copy(
                score = finalValue,
                isR18 = finalValue != null && finalValue >= ratingThreshold,
                review = finalValue == null,
                reason = when {
                    finalValue == null -> "missing_evidence"
                    finalValue >= ratingThreshold -> "at_or_above_threshold"
                    else -> "below_threshold"
                },
            ),
        )
    }

    private class RatingScratch(side: Int) {
        val pixels = IntArray(side * side)
        val input = FloatArray(3 * side * side)
    }
    private val safetyScratch = ThreadLocal<RatingScratch>()
    private val illustrationScratch = ThreadLocal<RatingScratch>()

    private fun ratingPass(bitmap: Bitmap, anime: Boolean): FloatArray? {
        try {
            val slot = (if (anime) ensureAnimeRatingLoaded() else ensureNsfwLoaded()) ?: return null
            val side = if (anime) 384 else NUDE_SIZE
            val local = if (anime) illustrationScratch else safetyScratch
            val scratch = local.get() ?: RatingScratch(side).also { local.set(it) }
            val scaled = Bitmap.createScaledBitmap(bitmap, side, side, true)
            try {
                scaled.getPixels(scratch.pixels, 0, side, 0, 0, side, side)
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
            val plane = side * side
            val data = scratch.input
            val multiplier = if (anime) 1f / 127.5f else 1f
            val offset = if (anime) -1f else 0f
            for (i in 0 until plane) {
                val px = scratch.pixels[i]
                data[i] = ((px ushr 16) and 255) * multiplier + offset
                data[plane + i] = ((px ushr 8) and 255) * multiplier + offset
                data[2 * plane + i] = (px and 255) * multiplier + offset
            }
            val flat = slot.useSession { session, inputName ->
                val shape = longArrayOf(1L, 3L, side.toLong(), side.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { result ->
                        val buffer = (result.get(0) as OnnxTensor).floatBuffer
                        buffer.rewind()
                        FloatArray(buffer.remaining()).also { buffer.get(it) }
                    }
                }
            } ?: return null
            // Raw 3-class output is returned so RatingPipeline can convert it and record it as evidence.
            return flat
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (failure: Exception) {
            TaggingDiagnostics.record(if (anime) "anime_rating_failed" else "rating_failed",
                TaggingSessionController.current(), failure.javaClass.simpleName)
            return null
        }
    }

    // Legacy two-logit fixtures only. Safety S never uses this decoder.
    internal fun nsfwProbability(flat: FloatArray): Float = BinaryRating.legacyProbability(flat) ?: 0f

    /** 兼容旧签名：解析后包装成 [NudeDetections]。 */
    internal fun parseNsfwLogits(flat: FloatArray): NudeDetections =
        NudeDetections(explicitMax = nsfwProbability(flat))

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
        if (detections.explicitMax >= ratingThreshold) {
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

    /** C2: DBNet ResNet18 text/bubble probability map -> global text ratio + 4x4 bubble cell boxes. */
    /**
     * 文字检测 + 识别（PP-OCRv4，替换原 C2 单阶段检测）。
     *
     * det：DB 后处理出框 → textRatio 取框覆盖面积比、cellBoxes 取 4×4 网格命中，
     * 与原 C2 的消费语义保持一致（漫画分镜与 blockSignature 不受影响）。
     * rec：对前若干框做 CTC 解码得到文本行，仅用于诊断与后续翻译链路。
     */
    private fun runC2TextDetector(bitmap: Bitmap, recognizeText: Boolean = false): C2TextResult {
        val det = ensurePpOcrDetLoaded() ?: return C2TextResult()
        return runCatching {
            val (rw, rh) = PpOcr.detInputSize(bitmap.width, bitmap.height)
            val input = PpOcr.detPreprocess(bitmap, rw, rh)
            val prob = det.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, rh.toLong(), rw.toLong()),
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
            if (prob.size < rw * rh) return@runCatching C2TextResult()

            val boxes = PpOcr.dbPostprocess(prob, rw, rh, bitmap.width, bitmap.height)
            val cells = PpOcr.gridCells(boxes, bitmap.width, bitmap.height).map { cell ->
                val bx = cell % 4
                val by = cell / 4
                RectF(bx * 0.25f, by * 0.25f, (bx + 1) * 0.25f, (by + 1) * 0.25f)
            }
            C2TextResult(
                textRatio = PpOcr.coverage(boxes, bitmap.width, bitmap.height),
                cellBoxes = cells,
                // Tagging only consumes textRatio/cellBoxes; rec is opt-in for future translation/diagnostics.
                lines = if (recognizeText) recognizeLines(bitmap, boxes) else emptyList(),
            )
        }.onFailure {
            AppLogger.w("AutoTagger", "PP-OCR 文字链路失败，按无文本处理: ${it.message}")
        }.getOrDefault(C2TextResult())
    }

    /** 对检测框做识别；失败或未装 rec 模型时返回空列表，不影响 textRatio。 */
    private fun recognizeLines(bitmap: Bitmap, boxes: List<PpOcr.Box>): List<String> {
        if (boxes.isEmpty()) return emptyList()
        val rec = ensurePpOcrRecLoaded() ?: return emptyList()
        val keys = ppOcrKeys ?: return emptyList()
        val out = ArrayList<String>(boxes.size.coerceAtMost(MAX_OCR_LINES))
        boxes.take(MAX_OCR_LINES).forEach { box ->
            runCatching {
                val w = box.right - box.left
                val h = box.bottom - box.top
                if (w < 4 || h < 4) return@runCatching
                val crop = Bitmap.createBitmap(bitmap, box.left, box.top, w, h)
                val (input, contentWidth) = PpOcr.recPreprocess(crop)
                if (crop !== bitmap) crop.recycle()
                val logits = rec.useSession { session, inputName ->
                    val tensor = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(input),
                        longArrayOf(1, 3, PpOcr.REC_HEIGHT.toLong(), PpOcr.REC_MAX_WIDTH.toLong()),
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
                } ?: return@runCatching
                val classes = keys.size + 1
                val steps = if (classes > 0) logits.size / classes else 0
                if (steps <= 0) return@runCatching
                val ids = PpOcr.argmaxPerStep(logits, steps, classes)
                val text = PpOcr.ctcDecode(ids, keys).trim()
                if (text.isNotEmpty() && contentWidth > 0) out += text
            }
        }
        return out
    }

    /** C4: YOLOv8n anime face detection with NMS and normalized focal center/box output. */
    private fun runC4AnimeFace(bitmap: Bitmap): C4FaceResult {
        // v1.2.9：c4_anime_face 已移除，anime_head_yv11s 的 YOLOv11 解码尚未接入，
        // 这里安全降级为空人脸结果（人脸焦点标签暂缺），保证不崩、不误判。
        return C4FaceResult()
    }

    /**
     * 取 student_pro 的美学分。
     *
     * c6_aesthetic_q8 已移除（约省 38 MB APK + 一次 36 MB 模型加载）：
     * student_pro_q8 的第二个输出本身就是 aesthetic_score，
     * 与 c6 的 7 档美学分布同源同精度，没必要再跑一个独立模型。
     */
    private fun studentAestheticOf(bitmap: Bitmap): Float =
        runCatching { runWdConvNext(bitmap).aesthetic }.getOrDefault(0f)


    /** v1.2.9：语义向量 = 主模型 emb_sem（768 维，已 L2 归一化）。 */
    private fun runSiglipVision(bitmap: Bitmap): FloatArray? = runMainEmbedding(bitmap)?.first

    /** v1.2.9：视觉/差分向量 = 主模型 emb_vis（1024 维，已 L2 归一化）。 */
    private fun runDinoVision(bitmap: Bitmap): FloatArray? = runMainEmbedding(bitmap)?.second

    /** 跑一次主模型，同时拿到 (emb_sem, emb_vis)。 */
    private fun runMainEmbedding(bitmap: Bitmap): Pair<FloatArray, FloatArray>? {
        val slot = wdSlot?.takeIf { it.isActive } ?: return null
        val input = wdConvNextInput(bitmap)
        return runCatching {
            slot.useSession { session, inputName ->
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, visualInputSide.toLong(), visualInputSide.toLong()),
                )
                try {
                    session.run(mapOf(inputName to tensor), setOf("emb_sem", "emb_vis")).use { res ->
                        val sem = readTensorFloats(res, "emb_sem")
                        val vis = readTensorFloats(res, "emb_vis")
                        if (sem.isEmpty() || vis.isEmpty()) null else sem to vis
                    }
                } finally {
                    tensor.close()
                }
            }
        }.getOrNull()
    }

    private fun readTensorFloats(res: OrtSession.Result, name: String): FloatArray {
        val t = res.get(name).orElse(null) as? OnnxTensor ?: return FloatArray(0)
        val buf = t.floatBuffer
        buf.rewind()
        return FloatArray(buf.remaining()).also { buf.get(it) }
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

    internal fun buildJtpScoreMap(probs: FloatArray): Map<String, Float> {
        if (probs.isEmpty()) return emptyMap()
        // The integrated prediction head can run before a standalone backfill ever loads its vocabulary.
        ensureJtpMetadataLoaded()
        require(probs.size == jtpEntries.size) { "兽人细节输出与词表长度不一致" }
        val scores = HashMap<String, Float>()
        val needed = (catalog ?: TagCatalog.load(context)).jtpScoreNames()
        for (idx in probs.indices) {
            val p = probs[idx].coerceIn(0f, 1f)
            if (p <= 0.05f) continue
            val name = jtpEntries[idx].tag
            if (name in needed) scores[name] = p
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

    // Only the fallback feature pass consumes a compressed representative frame.
    private fun encodeRepresentativeFrame(frame: Bitmap): ByteArray? = runCatching {
        val thumb = Bitmap.createScaledBitmap(frame, 256, 256, true)
        try {
            val bytes = ByteArrayOutputStream()
            if (thumb.compress(Bitmap.CompressFormat.JPEG, 85, bytes)) bytes.toByteArray() else null
        } finally {
            if (thumb !== frame) thumb.recycle()
        }
    }.getOrNull()

    private fun extractDetailCrops(bitmap: Bitmap, firstOnly: Boolean = false): List<Bitmap> {
        val w = bitmap.width
        val h = bitmap.height
        val minSide = minOf(w, h)
        if (minSide < 220) return emptyList()
        val crops = mutableListOf<Bitmap>()
        when {
            h > w * 1.28f -> {
                val side = minOf(w, h)
                crops += Bitmap.createBitmap(bitmap, 0, 0, side, side)
                if (!firstOnly) {
                    crops += Bitmap.createBitmap(bitmap, 0, h - side, side, side)
                    if (h > w * 1.9f) {
                        crops += Bitmap.createBitmap(bitmap, 0, (h - side) / 2, side, side)
                    }
                }
            }
            w > h * 1.28f -> {
                val side = minOf(w, h)
                crops += Bitmap.createBitmap(bitmap, 0, 0, side, side)
                if (!firstOnly) crops += Bitmap.createBitmap(bitmap, w - side, 0, side, side)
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

    private class WdInputScratch(val side: Int) {
        val pixels = IntArray(side * side)
        val values = FloatArray(3 * side * side)
        val tensor: FloatBuffer = ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
            .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
    }

    private val wdInputScratch = ThreadLocal<WdInputScratch>()

    /** This thread-local buffer is consumed synchronously before the next call on this thread. */
    internal fun wdConvNextInputBuffer(bitmap: Bitmap, side: Int = visualInputSide): FloatBuffer {
        val scratch = wdInputScratch.get()?.takeIf { it.side == side } ?: WdInputScratch(side).also {
            wdInputScratch.set(it)
        }
        fillWdConvNextInput(bitmap, side, scratch.pixels, scratch.values)
        return scratch.tensor.apply {
            clear()
            put(scratch.values)
            flip()
        }
    }

    internal fun wdConvNextInput(bitmap: Bitmap): FloatArray {
        val side = visualInputSide
        return FloatArray(3 * side * side).also { data ->
            fillWdConvNextInput(bitmap, side, IntArray(side * side), data)
        }
    }

    private fun fillWdConvNextInput(bitmap: Bitmap, side: Int, pixels: IntArray, data: FloatArray) {
        val width = bitmap.width
        val height = bitmap.height
        val sourceSide = maxOf(width, height).coerceAtLeast(1)
        bitmap.density = Bitmap.DENSITY_NONE
        val scaled = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        scaled.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(scaled)
        canvas.drawColor(Color.WHITE)
        val scale = side.toFloat() / sourceSide.toFloat()
        val drawW = width * scale
        val drawH = height * scale
        val left = (side - drawW) / 2f
        val top = (side - drawH) / 2f
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, width, height),
            RectF(left, top, left + drawW, top + drawH),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        try {
            scaled.getPixels(pixels, 0, side, 0, 0, side, side)
        } finally {
            scaled.recycle()
        }

        // NCHW、BGR、[-1,1]，白底等比居中（v3.2.2 与 Wave2 v2.1 契约一致，仅边长不同）
        val plane = side * side
        var offset = 0
        for (pixel in pixels) {
            data[offset] = (pixel and 0xFF) / 127.5f - 1f
            data[plane + offset] = ((pixel ushr 8) and 0xFF) / 127.5f - 1f
            data[plane * 2 + offset] = ((pixel ushr 16) and 0xFF) / 127.5f - 1f
            offset++
        }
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
        @Suppress("UNUSED_PARAMETER") maxTags: Int = 0,
    ): List<Pair<String, Float>> {
        val merged = LinkedHashMap<String, Float>()
        for ((definition, confidence) in FrameEvidence.resolve(matches)) {
            val label = catalog?.labelFor(definition) ?: definition.zh
            merged[label] = maxOf(merged[label] ?: 0f, confidence)
        }
        return merged.entries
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
        internal const val SAFETY_THRESHOLD = BinaryRating.THRESHOLD

        private const val NUDE_CLASSES = 22 // 旧 NudeNet 布局（保留解析兼容）
        /** Safety S outputs three probabilities. */
        private const val NUDE_SIZE = 224
        private const val WD_TAG_COUNT = 22000
        private const val JTP_TAG_COUNT = 8886
        private const val CASCADE_THRESHOLD = 0.62f

        // v3.2.2 蒸馏学生模型（Arcana-Matto v1）：6 输出头，448x448 BGR[-1,1] 白底居中
        private val RATING_NAMES = setOf("general", "sensitive", "questionable", "explicit")
        private const val ASSET_WD = "models/Arcana-Matto-v1-448-Q8.onnx"
        private const val WD_SHA256 =
            "478a2c0d0c746bdce18a40c17795dff8d46acc54b1e37fad96c28170236289c8"

        // Wave2 命运之轮（Fortuna）：同一 448 主干 + 14 MB Ladder Side-Adapter。
        // 主干把 s2/s3/s4/pooled 挂在 graph output 上，但输出名是图节点名，
        // 不能直接叫 "s2"——侧挂适配器的输入名才是 s2/s3/s4/pooled，两者在 runFortunaSideFrom 里映射。
        private const val ASSET_FORTUNA_SIDE = "models/Arcana-Fortuna-v1-Adapter-Q8.onnx"
        private const val FORTUNA_SIDE_SHA256 =
            "8eb6cb09a117093d7a8ab290b5843c1fea1e336aba9ed426ae81958941c6ac1b"
        private const val FORTUNA_TAP_S2 =
            "/stages/stages.2/downsample/downsample.0/Transpose_1_output_0"
        private const val FORTUNA_TAP_S3 =
            "/stages/stages.3/downsample/downsample.0/Transpose_1_output_0"
        private const val FORTUNA_TAP_S4 =
            "/stages/stages.3/blocks/blocks.2/Add_output_0"
        private const val FORTUNA_TAP_POOLED = "/head/flatten/Flatten_output_0"

        // v3.2.2 统一词表（taxonomy.json 冻结版）：[name, mask_d, category] + R18 黑名单
        private const val ASSET_WD_CSV = "models/pictag_v322_wd_tags.json"
        private const val WD_CSV_SHA256 =
            "32c34ce5cf4629238f7783fbf903bbd4f7ca2ba3b492236ef0dd7f7d0bfba382"

        private const val ASSET_A6 = "models/image-safety-classifier-s.onnx"
        private const val A6_SHA256 =
            "fef443ed68ae25ed693b6fef9e456071692ed3963cff4168acb39c3de6f017e7"

        private const val ASSET_C2 = "models/c2_text_det_q8.onnx"
        private const val C2_SHA256 =
            "ced9dbfa50d7191f6384ae94d43642b16b8c3b92fc747d2c4337e4cce9ebe1b2"

        private const val ASSET_CAMIE_TAGS = "models/camie_pruned_tags.json"
        private const val CAMIE_TAGS_SHA256 =
            "0195e04c54cf2aa9a64a4e2a50a800f33f315cac54d161730fc2993eb9dab2ca"
        private const val CAMIE_SIZE = 512

        private const val ASSET_SIGLIP_TEXT = "models/semantic_text_q8.onnx"
        // Wave2：PP-OCRv4（Apache-2.0），替换原 C2 单阶段文字检测
        private const val ASSET_PPOCR_DET = "models/ocr/det_infer.onnx"
        private const val ASSET_PPOCR_REC = "models/ocr/rec_infer.onnx"
        private const val ASSET_PPOCR_KEYS = "models/ocr/ppocr_keys_v1.txt"
        private const val PPOCR_DET_SHA256 =
            "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9"
        private const val PPOCR_REC_SHA256 =
            "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b"
        private const val MAX_OCR_LINES = 8

        // Wave2：魔术师文本塔（768 维，与图像 emb_sem 同空间）
        private const val ASSET_MAGO_TEXT = "models/Arcana-Mago-v1-Q8.onnx"
        private const val MAGO_TEXT_SHA256 =
            "038375cd97804a60ac2d543ba552ca3e14eeacfafe725bee396d5fa238ae72d4"
        private const val SIGLIP_TEXT_SHA256 =
            "217af5632fef11d24516aa1353d2d9953cab13e3a2bea3c87f3ed9907b1d0555"

        private const val ASSET_JTP3 = "models/jtp3_hydra_q4.onnx"
        private const val JTP3_SHA256 =
            "a69009a1e7272b0f469a18b32c18cc8fdc74165c41e22a137fb71a4c6f766085"

        private const val ASSET_JTP_TAGS = "models/pictag_v322_jtp_tags.json"
        private const val JTP_TAGS_SHA256 =
            "c748d46c2a969cb0a002b19bcf7e418366c4eecda292a73d5d81050b8345259e"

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
            deny: Set<String> = emptySet(),
        ): MutableMap<String, Float> {
            val fused = HashMap<String, Float>(fullScores)
            for (cropScores in cropScoresList) mergeCropInto(fused, cropScores, deny)
            return fused
        }

        private fun mergeCropInto(
            fused: MutableMap<String, Float>,
            crop: Map<String, Float>,
            deny: Set<String> = emptySet(),
        ) {
            for ((tag, score) in crop) {
                if (isFullImageOnly(tag) || tag in deny) continue
                val attenuated = score * CROP_SCORE_ATTENUATION
                if (attenuated > (fused[tag] ?: 0f)) fused[tag] = attenuated
            }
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
