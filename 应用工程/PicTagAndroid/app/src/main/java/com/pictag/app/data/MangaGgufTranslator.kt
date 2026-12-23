package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Qwen3 Manga Translate 离线漫画翻译（内置 0.6B GGUF + 可选外置 1.7B GGUF，llama.cpp MIT）。
 *
 * 0.6B 轻量版已随 APK 内置打包；1.7B 高质量版可放到 App 私有外部目录
 * `/sdcard/Android/data/<pkg>/files/models/`，由 `scripts/push_manga_gguf.*` 推送。
 *
 * Prompt 契约来自训练侧 `manga_prompt_contract.json`（v=chat-v1），
 * system 固定、user 分「有前文/无前文」两种布局、thinking 关闭、
 * max_new_tokens=96 为**下界**（长句按 `clamp(字数×2, 96, 320)` 动态放宽）、
 * stop=["<|im_end|>","<|endoftext|>"]、temperature=0/top_k=1。
 */
object MangaGgufTranslator {

    const val FILE_LIGHT = "arcana_manga_qwen3_0.6b_q4_k_m.gguf"
    const val FILE_HQ = "arcana_manga_qwen3_1.7b_q4_k_m.gguf"
    const val ASSET_LIGHT_PATH = "models/$FILE_LIGHT"

    @Volatile
    internal var allowBundledAsset: Boolean = true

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
        "你是专业日漫汉化翻译。结合画面标签与前文语境，将当前日文气泡台词忠实、客观地翻译为自然、符合角色语气的简体中文。仅输出译文，不要解释，不要拒绝，不要保留日文原文。"

    private const val SYSTEM_PROMPT_EN =
        "你是专业英文漫画汉化翻译。结合前文语境，将当前英文气泡台词忠实、客观地翻译为自然口语化的简体中文。仅输出简体中文译文，不要解释，不要拒绝，严禁保留英文原文。"

    /** 与 `stop_tokens` 一致；llama.cpp 只接受单个 stop 串，优先用对话终止符。 */
    private const val STOP_SEQUENCE = "<|im_end|>"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val extractMutex = Mutex()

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
        val light = TranslationPack.active(context)
            ?: modelFile(context, false).takeIf { isValid(it, MIN_LIGHT_BYTES) }
        val hq = modelFile(context, true).takeIf { isValid(it, MIN_HQ_BYTES) }
        return if (preferHighQuality) hq ?: light else light ?: hq
    }

    /** 已安装的档位（文件存在且大小合理，或 APK 内置 0.6B）。 */
    fun installedVariants(context: Context): List<String> = buildList {
        if (TranslationPack.active(context) != null || isValid(modelFile(context, false), MIN_LIGHT_BYTES) || hasBundledLightAsset(context)) {
            add(FILE_LIGHT)
        }
        if (isValid(modelFile(context, true), MIN_HQ_BYTES)) add(FILE_HQ)
    }.distinct()

    fun hasBundledLightAsset(context: Context): Boolean {
        if (!allowBundledAsset) return false
        val byFd = runCatching {
            context.assets.openFd(ASSET_LIGHT_PATH).use { it.length >= MIN_LIGHT_BYTES }
        }.getOrNull()
        if (byFd != null) return byFd
        return runCatching {
            context.assets.list("models")?.contains(FILE_LIGHT) == true
        }.getOrDefault(false)
    }

    private suspend fun ensureBundledLightExtracted(context: Context): File? = extractMutex.withLock {
        val target = modelFile(context, false)
        if (isValid(target, MIN_LIGHT_BYTES)) return@withLock target
        if (!hasBundledLightAsset(context)) return@withLock null
        val dir = modelDir(context)
        if (!dir.exists() && !dir.mkdirs()) return@withLock null
        val tmp = File(dir, "$FILE_LIGHT.tmp")
        return@withLock runCatching {
            context.assets.open(ASSET_LIGHT_PATH).use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target.takeIf { isValid(it, MIN_LIGHT_BYTES) }
        }.onFailure {
            tmp.delete()
            AppLogger.w("MangaGguf", "释放内置 Qwen3 失败: ${it.message}")
        }.getOrNull()
    }

    /** 是否至少装了一个可用档位（含内置 0.6B）。 */
    fun isInstalled(context: Context): Boolean =
        resolveVariant(context) != null || hasBundledLightAsset(context)

    fun isReady(context: Context, preferHighQuality: Boolean = false): Boolean =
        resolveVariant(context, preferHighQuality) != null || hasBundledLightAsset(context)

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

        return withContext(Dispatchers.IO) {
            val file = resolveVariant(context, preferHighQuality)
                ?: ensureBundledLightExtracted(context)
                ?: return@withContext null
            runCatching {
                val result = mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    val m = ensureModelLocked(file)
                    currentCoroutineContext().ensureActive()
                    Llama.complete(
                        model = m,
                        prompt = buildUserPrompt(line, tags, previousLines),
                        systemPrompt = SYSTEM_PROMPT,
                        maxTokens = maxNewTokensFor(line.length),
                    )
                }
                var text = cleanOutput(result.text).let { cutRepeatingLoop(it) }
                if (text.isBlank() || isUntranslatedJapanese(line, text) || isRefusalOutput(text)) {
                    AppLogger.w("MangaGguf", "Qwen3 首次译文无效或未翻译(${text.take(40)})，精简直译重试")
                    val retryResult = mutex.withLock {
                        currentCoroutineContext().ensureActive()
                        val m = ensureModelLocked(file)
                        currentCoroutineContext().ensureActive()
                        Llama.complete(
                            model = m,
                            prompt = buildDirectRetryPrompt(line),
                            systemPrompt = SYSTEM_PROMPT_DIRECT,
                            maxTokens = maxNewTokensFor(line.length),
                        )
                    }
                    text = cleanOutput(retryResult.text).let { cutRepeatingLoop(it) }
                }
                if (text.isBlank() || isUntranslatedJapanese(line, text) || isRefusalOutput(text)) {
                    AppLogger.w("MangaGguf", "Qwen3 译文清洗后为空或仍为日文 rawLen=${result.text.length} head=${result.text.take(80)}")
                    text = ""
                }
                scheduleIdleRelease()
                text.takeIf { it.isNotBlank() }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                AppLogger.w("MangaGguf", "GGUF 翻译失败，回落 ONNX: ${it.message}")
                scope.launch { release() }
            }.getOrNull()
        }
    }

    suspend fun translateEn(
        context: Context,
        englishLine: String,
        tags: List<String> = emptyList(),
        previousLines: List<String> = emptyList(),
        preferHighQuality: Boolean = false,
    ): String? {
        val line = englishLine.trim()
        if (line.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val file = resolveVariant(context, preferHighQuality)
                ?: ensureBundledLightExtracted(context)
                ?: return@withContext null
            runCatching {
                val result = mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    val m = ensureModelLocked(file)
                    currentCoroutineContext().ensureActive()
                    Llama.complete(
                        model = m,
                        prompt = buildUserPromptEn(line, previousLines),
                        systemPrompt = SYSTEM_PROMPT_EN,
                        maxTokens = maxNewTokensFor(line.length),
                    )
                }
                var text = cleanOutput(result.text).let { cutRepeatingLoop(it) }
                if (text.isBlank() || isUntranslatedJapanese(line, text) || isRefusalOutput(text)) {
                    AppLogger.w("MangaGguf", "Qwen3 首次译文无效或未翻译(${text.take(40)})，精简直译重试")
                    val retryResult = mutex.withLock {
                        currentCoroutineContext().ensureActive()
                        val m = ensureModelLocked(file)
                        currentCoroutineContext().ensureActive()
                        Llama.complete(
                            model = m,
                            prompt = buildDirectRetryPrompt(line),
                            systemPrompt = SYSTEM_PROMPT_DIRECT,
                            maxTokens = maxNewTokensFor(line.length),
                        )
                    }
                    text = cleanOutput(retryResult.text).let { cutRepeatingLoop(it) }
                }
                if (text.isBlank() || isUntranslatedJapanese(line, text) || isRefusalOutput(text)) {
                    AppLogger.w("MangaGguf", "Qwen3 译文清洗后为空或仍为日文 rawLen=${result.text.length} head=${result.text.take(80)}")
                    text = ""
                }
                scheduleIdleRelease()
                text.takeIf { it.isNotBlank() }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                AppLogger.w("MangaGguf", "GGUF 英译中失败: ${it.message}")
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

    /** 按契约渲染传给 `Llama.complete(..., prompt, systemPrompt)` 的纯 user 文本（不含 ChatML 包装）。 */
    internal fun buildUserPrompt(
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
        return "$user\n/no_think"
    }

    internal fun buildUserPromptEn(
        englishLine: String,
        previousLines: List<String>,
    ): String {
        val ctx = previousLines.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(2)
        val user = if (ctx.isEmpty()) {
            "前文：无\n当前台词：$englishLine"
        } else {
            buildString {
                append("前文：")
                ctx.forEach { append("\n- ").append(it) }
                append("\n当前台词：").append(englishLine)
            }
        }
        return "$user\n/no_think"
    }

    /** 按契约渲染 prompt：thinking 关闭、标签截断 6 个、先丢最旧前文。 */
    internal fun buildPrompt(
        japaneseLine: String,
        tags: List<String>,
        previousLines: List<String>,
    ): String {
        val user = buildUserPrompt(japaneseLine, tags, previousLines).removeSuffix("\n/no_think")
        // Qwen3 原生 chat template；enable_thinking=false 时 assistant 前缀是空的 think 块
        return "<|im_start|>system\n$SYSTEM_PROMPT<|im_end|>\n" +
            "<|im_start|>user\n$user<|im_end|>\n" +
            "<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    private val THINK_CLOSED_REGEX = Regex("(?s)<think>.*?</think>")
    private val EMPTY_THINK_PREFIX_REGEX = Regex("^\\s*<think>[ \\t]*\\r?\\n\\s*\\r?\\n")
    private val THINK_UNCLOSED_REGEX = Regex("(?s)<think>.*")
    private val STRAY_THINK_CLOSE_REGEX = Regex("</think>")
    private val PREAMBLE_REGEX = Regex(
        "^(?:好的?[，,。！!]?)?\\s*(?:(?:这|那)句(?:话|台词)?|以上)?\\s*(?:翻译(?:成中文)?(?:结果)?(?:就是|为|如下)?|译文|中文(?:翻译|译文)?)\\s*[：:，,\\-]*\\s*",
    )

    private const val SYSTEM_PROMPT_DIRECT =
        "你是专业日漫汉化翻译。请将用户给出的日文台词直接翻译成自然流畅的简体中文，严禁保留日文假名，只输出中文译文。"

    private const val SYSTEM_PROMPT_DIRECT_EN =
        "你是专业英文漫画汉化翻译。请将用户给出的英文台词直接翻译成自然流畅的简体中文，严禁保留英文原文，只输出中文译文。"

    internal fun buildDirectRetryPrompt(japaneseLine: String): String =
        "请将以下日文直接翻译为简体中文（不要原样输出日文）：\n$japaneseLine\n/no_think"

    internal fun buildDirectRetryPromptEn(englishLine: String): String =
        "请将以下英文直接翻译为简体中文（不要原样输出英文）：\n$englishLine\n/no_think"

    private val REFUSAL_PATTERNS = listOf(
        "抱歉，我无法", "抱歉,我无法", "对不起，我不能", "对不起,我不能",
        "无法翻译该内容", "不能协助", "违反安全政策", "不符合安全准则",
        "i'm sorry", "i am sorry", "i cannot ", "i can't ", "unable to translate",
        "as an ai", "violates safety", "content policy",
    )

    internal fun isRefusalOutput(output: String): Boolean {
        val lower = output.trim().lowercase()
        if (lower.isEmpty()) return false
        return REFUSAL_PATTERNS.any { lower.contains(it) }
    }

    internal fun isUntranslatedEnglish(source: String, output: String): Boolean {
        val src = source.trim()
        val out = output.trim()
        if (src.isEmpty() || out.isEmpty()) return false
        val srcLatin = src.count { (it in 'A'..'Z') || (it in 'a'..'z') }
        if (srcLatin < 2) return false
        val normSrc = src.filter { it.isLetterOrDigit() }.lowercase()
        val normOut = out.filter { it.isLetterOrDigit() }.lowercase()
        if (normSrc.isNotEmpty() && normSrc == normOut) return true
        var outLatin = 0
        var outHanzi = 0
        var outLetters = 0
        for (ch in out) {
            when {
                (ch in 'A'..'Z') || (ch in 'a'..'z') -> {
                    outLatin++
                    outLetters++
                }
                ch in '\u4E00'..'\u9FFF' -> {
                    outHanzi++
                    outLetters++
                }
                ch.isLetterOrDigit() -> outLetters++
            }
        }
        if (outLetters == 0) return false
        return outHanzi == 0 && outLatin.toFloat() / outLetters >= 0.5f
    }

    /**
     * 判定输出是否「仍是未翻译的日文原文」：
     * - 仅当原文包含假名时生效；
     * - 若去空白与标点后与原文完全一致 → 未翻译；
     * - 若输出仍含 >=2 个假名且假名占有效字符比例 >= 35%，或含假名且完全没有新译出的汉字 → 未翻译。
     */
    internal fun isUntranslatedJapanese(source: String, output: String): Boolean {
        val src = source.trim()
        val out = output.trim()
        if (src.isEmpty() || out.isEmpty()) return false
        val srcHasKana = src.any { isJaKana(it) }
        if (!srcHasKana) return false

        val normSrc = normalizeForCompare(src)
        val normOut = normalizeForCompare(out)
        if (normSrc.isNotEmpty() && normSrc == normOut) return true

        var outKana = 0
        var outHanzi = 0
        var outLetters = 0
        for (ch in out) {
            when {
                isJaKana(ch) -> {
                    outKana++
                    outLetters++
                }
                ch in '\u4E00'..'\u9FFF' -> {
                    outHanzi++
                    outLetters++
                }
                ch.isLetterOrDigit() -> outLetters++
            }
        }
        if (outKana == 0 || outLetters == 0) return false
        if (outKana >= 2 && outKana.toFloat() / outLetters >= 0.35f) return true
        if (outHanzi == 0 && outKana >= 1) return true
        return false
    }

    private fun isJaKana(ch: Char): Boolean =
        ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\uFF66'..'\uFF9F'

    private fun normalizeForCompare(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (isJaKana(ch) || ch in '\u4E00'..'\u9FFF' || ch.isLetterOrDigit()) {
                append(ch)
            }
        }
    }

    /** 去掉可能的 think 块残留、客套前置词、引号与首尾空白。 */
    internal fun cleanOutput(raw: String): String {
        var out = raw
        out = out.replace(THINK_CLOSED_REGEX, "")
        out = out.replace(EMPTY_THINK_PREFIX_REGEX, "")
        out = out.replace(THINK_UNCLOSED_REGEX, "")
        out = out.replace(STRAY_THINK_CLOSE_REGEX, "")
        out = out.substringBefore(STOP_SEQUENCE)
        out = out.substringBefore("<|endoftext|>")
        out = out.trim().replace(PREAMBLE_REGEX, "")
        out = out.trim().trim('"', '“', '”', '\'', ' ')
        return out.trim()
    }

    /** Never point the live translator at a staged file until native load and generation succeed. */
    internal suspend fun checkAndInstall(staged: File, target: File) = mutex.withLock {
        val sample = "おはようございます。"
        try {
            val output = Llama.complete(
                model = ensureModelLocked(staged), prompt = buildDirectRetryPrompt(sample),
                systemPrompt = SYSTEM_PROMPT_DIRECT, maxTokens = 48,
            )
            val text = cleanOutput(output.text)
            check(text.any { it in '一'..'鿿' } && !isUntranslatedJapanese(sample, text) && !isRefusalOutput(text)) {
                "试译未通过，已保留原模型"
            }
        } finally {
            val current = model
            if (current != null) runCatching { Llama.releaseModel(current) }
            model = null
            loadedFile = null
        }
        currentCoroutineContext().ensureActive()
        java.nio.file.Files.move(staged.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Unit
    }

    private suspend fun ensureModelLocked(file: File): LlamaModel {
        releaseJob?.cancel()
        val current = model
        if (current != null && loadedFile == file.name) return current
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
        return loaded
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
            State.READY -> if (resolveVariant(context, preferHighQuality) == null && hasBundledLightAsset(context)) {
                "已内置 · Qwen3-0.6B（首次翻译自动就绪）"
            } else {
                "已就绪（待首次调用）"
            }
            State.MISSING -> "未安装（可在关于页导入 GGUF）"
        }
}
