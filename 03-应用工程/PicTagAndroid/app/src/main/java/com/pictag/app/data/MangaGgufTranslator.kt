package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Qwen3 漫画翻译（外置 GGUF + llama.cpp，MIT）。
 *
 * 模型不进 APK（0.6b 378 MB / 1.7b 1.03 GB），放 App 私有外部目录
 * `/sdcard/Android/data/<pkg>/files/models/`，由 `scripts/push_manga_gguf.*` 推送。
 *
 * Prompt 契约来自 P3b 训练侧 `manga_prompt_contract.json`（v=p3b-chat-v1），
 * 不是猜的：system 固定、user 分「有前文/无前文」两种布局、thinking 关闭、
 * max_new_tokens=96 为**下界**（长句按 `clamp(字数×2, 96, 320)` 动态放宽）、
 * stop=["<|im_end|>","<|endoftext|>"]、temperature=0/top_k=1。
 */
object MangaGgufTranslator {

    const val FILE_LIGHT = "arcana_manga_qwen3_0.6b_q4_k_m.gguf"
    const val FILE_HQ = "arcana_manga_qwen3_1.7b_q4_k_m.gguf"

    /** 小于该体积视为「没推完/推坏了」，面板显示未安装而不是假装可用。 */
    const val MIN_LIGHT_BYTES = 100L * 1024 * 1024
    const val MIN_HQ_BYTES = 300L * 1024 * 1024

    /** 外置 GGUF 的安装/加载状态，设置页与诊断页共用同一套措辞。 */
    enum class State(val label: String) {
        MISSING("未安装"),
        READY("已就绪"),
        LOADING("加载中"),
        LOADED("已加载"),
    }

    /**
     * 生成上限的下界（P3b 契约 `max_new_tokens=96`）。
     *
     * 短句仍按 96 给足余量；长句按输入字数动态放宽到 [MAX_NEW_TOKENS_CEIL]，
     * 否则 200 字的台词会被 96 token 硬截断成半句话。
     */
    private const val MAX_NEW_TOKENS = 96
    private const val MAX_NEW_TOKENS_CEIL = 320
    private const val MAX_CONTEXT_TOKENS = 768
    private const val MAX_TAGS = 6
    private const val IDLE_RELEASE_MS = 30_000L

    /** P3b 契约：system 提示词，逐字对齐训练侧。 */
    private const val SYSTEM_PROMPT =
        "你是专业日漫汉化翻译。结合画面标签与前文语境，将当前日文气泡台词翻译为自然、符合角色语气的简体中文。仅输出译文，不要解释。"

    /** 与 `stop_tokens` 一致；llama.cpp 只接受单个 stop 串，优先用对话终止符。 */
    private const val STOP_SEQUENCE = "<|im_end|>"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var model: LlamaModel? = null

    @Volatile
    private var loadedFile: String? = null

    @Volatile
    private var releaseJob: kotlinx.coroutines.Job? = null

    /** 正在 loadModel（首次推理预热，几百 MB 需要几秒）。设置页据此显示「加载中」。 */
    @Volatile
    private var loading: Boolean = false

    /** 模型目录：App 私有外部目录，卸载即清。 */
    fun modelDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "models")

    fun modelFile(context: Context, preferHighQuality: Boolean): File =
        File(modelDir(context), if (preferHighQuality) FILE_HQ else FILE_LIGHT)

    private fun isValid(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes

    /**
     * 选定实际要加载的档位：0.6b 默认，缺失时用 1.7b；
     * [preferHighQuality] 为 true 时反过来优先 1.7b，但任一侧缺失都会自动退到另一侧。
     * 两侧都不可用返回 null（调用方回落到 ONNX）。
     */
    fun resolveVariant(context: Context, preferHighQuality: Boolean = false): File? {
        val light = modelFile(context, false).takeIf { isValid(it, MIN_LIGHT_BYTES) }
        val hq = modelFile(context, true).takeIf { isValid(it, MIN_HQ_BYTES) }
        return if (preferHighQuality) hq ?: light else light ?: hq
    }

    /** 已安装的档位（文件存在且大小合理）。 */
    fun installedVariants(context: Context): List<String> = buildList {
        if (isValid(modelFile(context, false), MIN_LIGHT_BYTES)) add(FILE_LIGHT)
        if (isValid(modelFile(context, true), MIN_HQ_BYTES)) add(FILE_HQ)
    }

    /** 是否至少装了一个可用档位（设置页「未安装 / 已就绪」的唯一判据）。 */
    fun isInstalled(context: Context): Boolean = resolveVariant(context) != null

    fun isReady(context: Context, preferHighQuality: Boolean = false): Boolean =
        resolveVariant(context, preferHighQuality) != null

    fun state(context: Context, preferHighQuality: Boolean = false): State = when {
        loadedFile != null -> State.LOADED
        loading -> State.LOADING
        isReady(context, preferHighQuality) -> State.READY
        else -> State.MISSING
    }

    /**
     * 翻译一句台词。返回 null 表示「不可用或失败」，调用方应回落到旧 ONNX 翻译链路。
     *
     * 绝不抛异常：模型缺失、加载失败、推理失败都只记日志并返回 null。
     */
    suspend fun translate(
        context: Context,
        japaneseLine: String,
        tags: List<String> = emptyList(),
        previousLines: List<String> = emptyList(),
        preferHighQuality: Boolean = false,
    ): String? {
        val line = japaneseLine.trim()
        if (line.isEmpty()) return null
        val file = resolveVariant(context, preferHighQuality) ?: return null

        return withContext(Dispatchers.IO) {
            runCatching {
                val m = ensureModel(file)
                val prompt = buildPrompt(line, tags, previousLines)
                val result = Llama.complete(
                    m,
                    prompt,
                    STOP_SEQUENCE,
                    maxNewTokensFor(line.length),
                )
                val text = cleanOutput(result.text).let { cutRepeatingLoop(it) }
                scheduleIdleRelease()
                text.takeIf { it.isNotBlank() }
            }.onFailure {
                AppLogger.w("MangaGguf", "GGUF 翻译失败，回落 ONNX: ${it.message}")
                scope.launch { release() }
            }.getOrNull()
        }
    }

    /**
     * 按输入长度动态放宽生成上限：`clamp(字数 × 2, 96, 320)`。
     *
     * 中文译文长度约为日文原文的 0.6~1.0 倍，但 token 数按 BPE 算通常更多，
     * 乘 2 是留足余量的经验系数。纯函数，单测直接钉住边界。
     */
    internal fun maxNewTokensFor(inputChars: Int): Int =
        (inputChars * 2).coerceIn(MAX_NEW_TOKENS, MAX_NEW_TOKENS_CEIL)

    /**
     * 输出复读检测：把「同一短语连续重复 3 次以上」的尾巴砍掉。
     *
     * Qwen3 0.6b 在长输入上偶尔会陷入「和继续和继续和继续…」，
     * 这类输出比截断更糟（整块译文不可读）。这里只砍重复尾巴，不猜内容。
     */
    internal fun cutRepeatingLoop(text: String): String {
        val n = text.length
        if (n < 12) return text
        // 从短到长试重复单元（2~16 字），找到「连续重复 >= 3 次且延续到结尾」的最长匹配
        var bestStart = n
        for (unit in 2..16) {
            if (unit * 3 > n) break
            val tail = text.substring(n - unit)
            if (tail.isBlank()) continue
            var start = n - unit
            var repeats = 1
            while (start - unit >= 0 && text.regionMatches(start - unit, text, start, unit)) {
                start -= unit
                repeats++
            }
            if (repeats >= 3 && start < bestStart) bestStart = start
        }
        if (bestStart >= n) return text
        return text.substring(0, bestStart).trimEnd('、', '，', ',', ' ', '和', '、')
    }

    /** 按契约渲染 prompt：thinking 关闭、标签截断 6 个、先丢最旧前文。 */
    internal fun buildPrompt(
        japaneseLine: String,
        tags: List<String>,
        previousLines: List<String>,
    ): String {
        val tagText = tags.map { it.trim() }.filter { it.isNotEmpty() }
            .take(MAX_TAGS)
            .joinToString(", ")
        val context = previousLines.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(2)
        val user = if (context.isEmpty()) {
            "画面标签：${tagText.ifEmpty { "无" }}\n前文：无\n当前台词：$japaneseLine"
        } else {
            buildString {
                append("画面标签：${tagText.ifEmpty { "无" }}\n前文：")
                context.forEach { append("\n- ").append(it) }
                append("\n当前台词：").append(japaneseLine)
            }
        }
        // Qwen3 原生 chat template；enable_thinking=false 时 assistant 前缀是空的 think 块
        return "<|im_start|>system\n$SYSTEM_PROMPT<|im_end|>\n" +
            "<|im_start|>user\n$user<|im_end|>\n" +
            "<|im_start|>assistant\n"
    }

    /** 去掉可能的 think 块残留、引号与首尾空白。 */
    internal fun cleanOutput(raw: String): String {
        var out = raw
        out = out.substringAfter("</think>", out)
        out = out.substringBefore(STOP_SEQUENCE)
        out = out.substringBefore("<|endoftext|>")
        out = out.trim().trim('"', '“', '”', '\'', ' ')
        return out.trim()
    }

    private suspend fun ensureModel(file: File): LlamaModel = mutex.withLock {
        releaseJob?.cancel()
        val current = model
        if (current != null && loadedFile == file.name) return@withLock current
        if (current != null) {
            runCatching { Llama.releaseModel(current) }
            model = null
            loadedFile = null
        }
        val config = LlamaConfig(
            /* contextSize = */ MAX_CONTEXT_TOKENS,
            /* threads = */ Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            /* gpuLayers = */ 0,
            /* temperature = */ 0.0f,
            /* topP = */ 1.0f,
            /* topK = */ 1,
            /* seed = */ 42,
        )
        loading = true
        val loaded = try {
            Llama.loadModel(file.absolutePath, config)
        } finally {
            loading = false
        }
        model = loaded
        loadedFile = file.name
        AppLogger.i("MangaGguf", "已加载 ${file.name} (${file.length() / 1048576}MB)")
        loaded
    }

    private fun scheduleIdleRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(IDLE_RELEASE_MS)
            release()
        }
    }

    /** 主动释放（设置页「卸载模型」或进程退出前调用）。 */
    suspend fun release() = mutex.withLock {
        val current = model ?: return@withLock
        runCatching { Llama.releaseModel(current) }
        model = null
        loadedFile = null
        AppLogger.i("MangaGguf", "空闲释放完成")
    }

    fun statusLabel(context: Context, preferHighQuality: Boolean = false): String =
        when (state(context, preferHighQuality)) {
            State.LOADED -> "已加载 · $loadedFile"
            State.LOADING -> "加载中（首次推理预热，请稍候）"
            State.READY -> "已就绪（待首次调用）"
            State.MISSING -> "未安装（请推送 GGUF）"
        }
}
