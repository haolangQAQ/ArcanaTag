package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.pictag.app.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 第 6 批 · 纯 Kotlin 的 SentencePiece BPE 编码器（Marian 源端）。
 *
 * 为什么不用现成库：sentencepiece 只有 native 库（体积大、ABI 多），
 * 而 Marian 源端只需要「BPE 合并」这一条路径。这里把 `.spm` 在构建期解析成
 * `ja_sp.json`（pieces + scores），运行期复刻同一套贪心合并算法，
 * 结果由 `TranslateTokenizerTest` 与 Python 侧逐 id 对拍。
 */
class SentencePieceBpe private constructor(
    private val pieceToId: HashMap<String, Int>,
    private val pieceScore: HashMap<String, Float>,
    private val idToPiece: Array<String>,
    val eosId: Int,
    val padId: Int,
    val unkId: Int,
    val decoderStartId: Int,
) {

    /**
     * 编码。与 Python `sp.EncodeAsIds(text) + [eos]` 等价。
     *
     * @param prefixIds 多目标 Marian 的语言标记（如 `>>cmn_Hans<<`），放在最前
     */
    fun encode(text: String, prefixIds: IntArray = IntArray(0), appendEos: Boolean = true): LongArray {
        val ids = ArrayList<Long>(64)
        prefixIds.forEach { ids.add(it.toLong()) }
        segment(text).forEach { piece ->
            ids.add((pieceToId[piece] ?: unkId).toLong())
        }
        if (appendEos) ids.add(eosId.toLong())
        return ids.toLongArray()
    }

    /** 把文本切成 piece 串（贪心 BPE：反复合并当前得分最高的相邻对）。 */
    fun segment(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        // add_dummy_prefix = true：句首补一个 "▁"，空格统一替换为 "▁"
        val normalized = "\u2581" + normalizeForSp(text).replace(' ', '\u2581')
        val pieces = normalized.map { it.toString() }.toMutableList()
        if (pieces.isEmpty()) return emptyList()

        while (pieces.size > 1) {
            var bestScore = Float.NEGATIVE_INFINITY
            var bestIndex = -1
            var bestMerged: String? = null
            for (i in 0 until pieces.size - 1) {
                val merged = pieces[i] + pieces[i + 1]
                val score = pieceScore[merged] ?: continue
                if (score > bestScore) {
                    bestScore = score
                    bestIndex = i
                    bestMerged = merged
                }
            }
            if (bestIndex < 0 || bestMerged == null) break
            pieces[bestIndex] = bestMerged
            pieces.removeAt(bestIndex + 1)
        }
        // 单字符片段不在词表里 → 标记为 unk（用 unkId 表示）
        return pieces.map { if (pieceToId.containsKey(it)) it else UNK_PIECE }
    }

    /** id 序列还原成文本（目标端解码用）。 */
    fun decode(ids: LongArray): String {
        val sb = StringBuilder()
        for (id in ids) {
            if (id == eosId.toLong() || id == padId.toLong()) continue
            val idx = id.toInt()
            if (idx < 0 || idx >= idToPiece.size) continue
            sb.append(idToPiece[idx])
        }
        return sb.toString()
            .replace('\u2581', ' ')
            .trim()
    }

    companion object {
        private const val UNK_PIECE = "\uFFFD"

        /**
         * sentencepiece 的 nmt_nfkc 归一化的可落地子集。
         *
         * 日漫文本里最常见的差异是**全角标点**：`！？（）ＡＢＣ` 等，
         * SP 会把它们折叠成半角；不折叠就会出现「词表里没有 → unk → 编码与 Python 不一致」。
         * 这里只做两张表：
         * - U+FF01..U+FF5E 全角 ASCII → 半角（整体减 0xFEE0）
         * - U+3000 全角空格 → 普通空格
         * 汉字与「、」「。」「「」」等正文标点**保持原样**（它们在词表里本就是独立 piece）。
         */
        fun normalizeForSp(text: String): String {
            val sb = StringBuilder(text.length + 4)
            for (ch in text) {
                when {
                    ch.code in 0xFF01..0xFF5E -> sb.append((ch.code - 0xFEE0).toChar())
                    ch.code == 0x3000 -> sb.append(' ')
                    // nmt_nfkc 会把省略号展开成三个点，不折叠就会变成 unk
                    ch.code == 0x2026 -> sb.append("...")
                    ch.code == 0x00A0 -> sb.append(' ')
                    ch.code == 0x2018 || ch.code == 0x2019 -> sb.append('\'')
                    ch.code == 0x201C || ch.code == 0x201D -> sb.append('"')
                    ch.code == 0x2013 || ch.code == 0x2014 -> sb.append('-')
                    ch.code == 0x2025 || ch.code == 0x22EF -> sb.append("..")
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        /** 从 assets 加载 `models/translate/{lang}_sp.json` + `{lang}_id2piece.json`。 */
        fun load(context: Context, lang: String): SentencePieceBpe? = runCatching {
            val spJson = JSONObject(
                context.assets.open("models/translate/${lang}_sp.json")
                    .bufferedReader().use { it.readText() }
            )
            val pieces = spJson.getJSONArray("pieces")
            val scores = spJson.getJSONArray("scores")
            // 关键：piece id 必须用 sentencepiece 的真实 id（ids 数组），
            // 不能用「过滤后的数组下标」——跳过 control/unk 片会让 id 整体偏移，
            // 实测会导致编码结果与 Python 差 2，解码直接跑偏。
            val realIds = spJson.optJSONArray("ids")
            val pieceToId = HashMap<String, Int>(pieces.length() * 2)
            val pieceScore = HashMap<String, Float>(pieces.length() * 2)
            for (i in 0 until pieces.length()) {
                val p = pieces.getString(i)
                pieceToId[p] = realIds?.optInt(i, i) ?: i
                pieceScore[p] = scores.getDouble(i).toFloat()
            }
            val idArr = JSONArray(
                context.assets.open("models/translate/${lang}_id2piece.json")
                    .bufferedReader().use { it.readText() }
            )
            val idToPiece = Array(idArr.length()) { idArr.optString(it, "") }
            SentencePieceBpe(
                pieceToId = pieceToId,
                pieceScore = pieceScore,
                idToPiece = idToPiece,
                eosId = spJson.getInt("eos_id"),
                padId = spJson.getInt("pad_id"),
                unkId = spJson.getInt("unk_id"),
                decoderStartId = spJson.optInt("decoder_start_id", 65000),
            )
        }.onFailure {
            AppLogger.e("Translate", "分词模型加载失败 lang=$lang", it)
        }.getOrNull()
    }
}

/** 一次翻译请求的产出。 */
data class TranslateOutput(
    val text: String,
    val tokens: Int,
    val elapsedMs: Long,
)

/**
 * 第 6 批 · 端侧 Marian 翻译引擎（日→中）。
 *
 * 结构：encoder（input_ids + attention_mask → last_hidden_state）+ decoder（逐 token 重跑）。
 * 内存纪律：**按需懒加载**，空闲 60s 或 onTrimMemory 立即释放两个 Session。
 *
 * 为什么不启用 KV 缓存：Marian 的解码器是 6 层 512 维，句子长度 < 96，
 * 无缓存重跑一轮约 30~60ms，换来的是「零状态管理」和极低的出错概率；
 * 端侧会话内存才是瓶颈，速度不是。
 */
object MarianTranslator {

    private const val TAG = "Translate"
    /**
     * 生成上限的**下界**（短句仍给足 96 token 余量）。
     *
     * 长句必须按 [maxNewTokensFor] 动态放宽，否则切块后仍可能被硬截断成半句。
     * 与 [MangaGgufTranslator.maxNewTokensFor] 同一口径：`clamp(字数 × 2, 96, 320)`。
     */
    const val MAX_NEW_TOKENS = 96
    private const val MAX_NEW_TOKENS_CEIL = 320

    /** 按输入字数动态放宽生成上限，口径与 GGUF 侧完全一致（纯函数，可单测）。 */
    fun maxNewTokensFor(inputChars: Int): Int =
        (inputChars * 2).coerceIn(MAX_NEW_TOKENS, MAX_NEW_TOKENS_CEIL)
    const val IDLE_RELEASE_MS = 60_000L
    private const val REPEAT_NGRAM = 4

    private class ManagedBundle(
        val encoder: OrtSession,
        val decoder: OrtSession,
        @Suppress("unused") val encoderBuffer: ByteBuffer?,
        @Suppress("unused") val decoderBuffer: ByteBuffer?,
        val tokenizer: SentencePieceBpe,
    ) {
        private val guard = ManagedCloseable {
            runCatching { encoder.close() }
            runCatching { decoder.close() }
        }

        val isActive: Boolean
            get() = guard.isActive

        fun requestClose() {
            guard.requestClose()
        }

        inline fun <T> useIfActive(block: () -> T): T? = guard.useIfActive(block)
    }

    @Volatile
    private var activeBundle: ManagedBundle? = null

    @Volatile
    private var lastUsedAt: Long = 0L

    /** 仅保护 activeBundle / pendingRelease 指针交换，微秒级持有，绝不阻塞主线程 onTrimMemory。 */
    private val stateLock = Any()

    /** 串行化后台加载与推理，不与 release() 抢同一把锁。 */
    private val inferLock = Any()

    private val idleExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "pictag-translate-idle").apply { isDaemon = true }
    }
    private var pendingRelease: ScheduledFuture<*>? = null

    @Volatile
    private var appContext: Context? = null

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    fun isReady(): Boolean = synchronized(stateLock) { activeBundle?.isActive == true }

    private fun scheduleIdleRelease() {
        synchronized(stateLock) {
            pendingRelease?.cancel(false)
            pendingRelease = idleExecutor.schedule(
                { release() },
                IDLE_RELEASE_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    /** 非阻塞安全释放（空闲超时 / onTrimMemory / 设置页清理）：不阻塞主线程，等待推理自然收尾后关闭原生句柄。 */
    fun release() {
        val toClose = synchronized(stateLock) {
            pendingRelease?.cancel(false)
            pendingRelease = null
            val detached = activeBundle
            activeBundle = null
            lastUsedAt = 0L
            detached
        } ?: return
        idleExecutor.execute {
            toClose.requestClose()
            AppLogger.i(TAG, "sessions released")
        }
    }

    private fun mapAssetOrRead(context: Context, asset: String): Pair<ByteBuffer?, ByteArray?> {
        val mapped = runCatching {
            context.assets.openFd(asset).use { afd ->
                val len = afd.declaredLength
                if (len <= 0L) return@use null
                afd.createInputStream().use { fis ->
                    fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, len)
                }
            }
        }.getOrNull()
        if (mapped != null) return mapped to null
        val bytes = context.assets.open(asset).use { it.readBytes() }
        return null to bytes
    }

    private fun createSession(env: OrtEnvironment, mapped: ByteBuffer?, bytes: ByteArray?): OrtSession {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setMemoryPatternOptimization(true)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
        }
        return try {
            if (mapped != null) {
                env.createSession(mapped.duplicate(), opts)
            } else {
                env.createSession(bytes!!, opts)
            }
        } finally {
            opts.close()
        }
    }

    private fun obtainBundle(context: Context): ManagedBundle? {
        synchronized(stateLock) {
            activeBundle?.takeIf { it.isActive }?.let { existing ->
                lastUsedAt = System.currentTimeMillis()
                pendingRelease?.cancel(false)
                pendingRelease = null
                return existing
            }
        }
        var encSession: OrtSession? = null
        var decSession: OrtSession? = null
        return runCatching {
            val env = OrtEnvironment.getEnvironment()
            val (encBuf, encBytes) = mapAssetOrRead(context, "models/translate/ja_zh_encoder_q8.onnx")
            val (decBuf, decBytes) = mapAssetOrRead(context, "models/translate/ja_zh_decoder_q8.onnx")
            encSession = createSession(env, encBuf, encBytes)
            decSession = createSession(env, decBuf, decBytes)
            val tok = SentencePieceBpe.load(context, "ja")
                ?: error("分词模型加载失败")
            val bundle = ManagedBundle(
                encoder = encSession!!,
                decoder = decSession!!,
                encoderBuffer = encBuf,
                decoderBuffer = decBuf,
                tokenizer = tok,
            )
            val stale = synchronized(stateLock) {
                val old = activeBundle
                activeBundle = bundle
                lastUsedAt = System.currentTimeMillis()
                old
            }
            if (stale != null && stale !== bundle) {
                idleExecutor.execute { stale.requestClose() }
            }
            scheduleIdleRelease()
            AppLogger.i(TAG, "sessions loaded (mmap=${encBuf != null && decBuf != null})")
            bundle
        }.onFailure { err ->
            AppLogger.e(TAG, "翻译模型加载失败", err)
            runCatching { encSession?.close() }
            runCatching { decSession?.close() }
            release()
        }.getOrNull()
    }

    /**
     * 日→中翻译。失败返回 null（调用方降级为只显示原文）。
     */
    fun translateJaToZh(text: String): TranslateOutput? {
        val context = appContext ?: return null
        if (text.isBlank()) return null
        synchronized(inferLock) {
            val started = System.currentTimeMillis()
            for (attempt in 0..1) {
                val bundle = obtainBundle(context) ?: return null
                var ran = false
                val result = bundle.useIfActive {
                    ran = true
                    runCatching {
                        val tokenizer = bundle.tokenizer
                        val encoder = bundle.encoder
                        val decoder = bundle.decoder
                        val srcIds = tokenizer.encode(text)
                        val batch = 1
                        val srcLen = srcIds.size
                        val env = OrtEnvironment.getEnvironment()

                        val idsTensor = OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(srcIds),
                            longArrayOf(batch.toLong(), srcLen.toLong()),
                        )
                        val maskArray = LongArray(srcLen) { 1L }
                        val maskTensor = OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(maskArray),
                            longArrayOf(batch.toLong(), srcLen.toLong()),
                        )
                        maskTensor.use { mask ->
                            val hidden = idsTensor.use { ids ->
                                encoder.run(
                                    mapOf(
                                        "input_ids" to ids,
                                        "attention_mask" to mask,
                                    )
                                ).use { out ->
                                    val outTensor = out.get(0) as OnnxTensor
                                    val shape = outTensor.info.shape
                                    outTensor.floatBuffer.let { buf ->
                                        buf.rewind()
                                        FloatArray(buf.remaining()).also { buf.get(it) }
                                    } to shape
                                }
                            }

                            // Marian 解码输入始终以 decoderStartId 开头：[decoderStartId, tok0, tok1, ...]
                            // 上限按原文长度动态放宽（长句不再被 96 token 硬截断）。
                            val maxNewTokens = maxNewTokensFor(text.length)
                            val decSeq = ArrayList<Long>(maxNewTokens + 1).apply {
                                add(tokenizer.decoderStartId.toLong())
                            }
                            val generated = ArrayList<Long>(maxNewTokens)
                            val (hiddenData, hiddenShape) = hidden
                            OnnxTensor.createTensor(
                                env,
                                FloatBuffer.wrap(hiddenData),
                                hiddenShape,
                            ).use { hiddenTensor ->
                                for (step in 0 until maxNewTokens) {
                                    val nxt = runDecoderStep(decoder, hiddenTensor, mask, decSeq.toLongArray())
                                    if (nxt == null) break
                                    if (nxt == tokenizer.eosId.toLong()) break
                                    decSeq.add(nxt)
                                    generated.add(nxt)
                                    if (hasRepeatingNgram(generated, REPEAT_NGRAM)) break
                                }
                            }
                            val textOut = tokenizer.decode(generated.toLongArray())
                            TranslateOutput(
                                text = textOut,
                                tokens = generated.size,
                                elapsedMs = System.currentTimeMillis() - started,
                            )
                        }
                    }.onFailure {
                        AppLogger.e(TAG, "翻译失败 len=${text.length}", it)
                    }.getOrNull()
                }
                if (ran) {
                    synchronized(stateLock) { lastUsedAt = System.currentTimeMillis() }
                    scheduleIdleRelease()
                    return result
                }
            }
            return null
        }
    }

    private fun runDecoderStep(
        decoder: OrtSession,
        hiddenTensor: OnnxTensor,
        maskTensor: OnnxTensor,
        decoderInputIds: LongArray,
    ): Long? = runCatching {
        val env = OrtEnvironment.getEnvironment()
        val decTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(decoderInputIds),
            longArrayOf(1L, decoderInputIds.size.toLong()),
        )
        decTensor.use { dec ->
            decoder.run(
                mapOf(
                    "encoder_attention_mask" to maskTensor,
                    "input_ids" to dec,
                    "encoder_hidden_states" to hiddenTensor,
                )
            ).use { out ->
                val logits = out.get(0) as OnnxTensor
                val buf = logits.floatBuffer
                buf.rewind()
                val vocab = logits.info.shape.lastOrNull()?.toInt()?.takeIf { it > 0 } ?: 65001
                val total = buf.remaining()
                if (total < vocab) return@use null
                val lastRow = (total / vocab - 1).coerceAtLeast(0) * vocab
                var best = 0
                var bestVal = Float.NEGATIVE_INFINITY
                for (i in 0 until vocab) {
                    val v = buf.get(lastRow + i)
                    if (v > bestVal) {
                        bestVal = v
                        best = i
                    }
                }
                best.toLong()
            }
        }
    }.onFailure {
        AppLogger.e(TAG, "decoder step 失败", it)
    }.getOrNull()

    /**
     * 重复 n-gram 防死循环：末尾 4-gram 重复出现 3 次即判定复读，立即停止。
     * （模型若没正确收到 EOS，会输出「和继续和继续…」这种无限循环。）
     */
    fun hasRepeatingNgram(ids: List<Long>, n: Int = REPEAT_NGRAM): Boolean {
        if (ids.size < n * 3) return false
        val last = ids.subList(ids.size - n, ids.size)
        var count = 0
        var i = 0
        while (i <= ids.size - n) {
            if (ids.subList(i, i + n) == last) count++
            i++
        }
        return count >= 3
    }
}
