package com.pictag.app.data

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import com.pictag.app.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

data class OnlineVlmConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
) {
    val isConfigured: Boolean
        get() = enabled &&
            baseUrl.isNotBlank() &&
            model.isNotBlank() &&
            (apiKey.isNotBlank() || OnlineVlmTranslator.isLocalBaseUrl(baseUrl))
}

enum class OnlineVlmRegion(val label: String) {
    DOMESTIC("国内直连"),
    OVERSEAS("海外接口"),
    LOCAL("本地 / 自定义"),
}

data class OnlineVlmPreset(
    val id: String,
    val name: String,
    val region: OnlineVlmRegion,
    val baseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val requiresApiKey: Boolean = true,
    val note: String = "",
)

data class OnlineVlmResult(
    val blocks: List<TranslatedBlock>?,
    val errorMessage: String? = null,
)

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val httpCode: Int = 0,
    val message: String,
    val detail: String = "",
)

data class BalanceResult(
    val supported: Boolean,
    val success: Boolean,
    val summary: String,
    val detail: String = "",
)

/**
 * 可选的在线 OpenAI 兼容多模态视觉翻译客户端。
 *
 * 仅在用户主动在设置页开启并填写接口后才会发起网络请求；
 * 任何网络异常、超时或解析失败都会返回 null，由 [ImageTranslator] 自动回退到内置离线模型。
 */
object OnlineVlmTranslator {

    private const val TAG = "OnlineVlm"
    private val THINK_REGEX = Regex("(?s)<think>.*?</think>")

    /** 最小 1×1 合法 PNG（用于连通性测试校验接口视觉识图能力）。 */
    private const val TEST_PNG_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4//8/AAX+Av4N70a4AAAAAElFTkSuQmCC"

    val PRESETS: List<OnlineVlmPreset> = listOf(
        OnlineVlmPreset(
            id = "deepseek",
            name = "DeepSeek (官方视觉)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-flash",
            suggestedModels = listOf("deepseek-flash"),
            note = "支持原生视觉识图与余额查询；注意 deepseek-chat 为纯文本模型，识图请用 deepseek-flash。",
        ),
        OnlineVlmPreset(
            id = "minimax",
            name = "MiniMax (海螺视觉)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://api.minimaxi.com/v1",
            defaultModel = "MiniMax-M3.1-Flash",
            suggestedModels = listOf("MiniMax-M3.1-Flash", "MiniMax-M4", "MiniMax-M3"),
            note = "国内直连多模态视觉模型（海外账号请改用 https://api.minimax.io/v1）。",
        ),
        OnlineVlmPreset(
            id = "dashscope",
            name = "阿里云百炼 (Qwen-VL)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModel = "qwen-vl-max-latest",
            suggestedModels = listOf("qwen-vl-max-latest", "qwen-vl-plus-latest", "qwen2.5-vl-72b-instruct"),
            note = "国内直连稳定，日漫与中文嵌字效果优秀。",
        ),
        OnlineVlmPreset(
            id = "siliconflow",
            name = "硅基流动 (SiliconFlow)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://api.siliconflow.cn/v1",
            defaultModel = "Qwen/Qwen2.5-VL-72B-Instruct",
            suggestedModels = listOf("Qwen/Qwen2.5-VL-72B-Instruct", "Qwen/Qwen2.5-VL-7B-Instruct"),
            note = "国内直连，支持余额查询与多种开源 Qwen-VL 视觉模型。",
        ),
        OnlineVlmPreset(
            id = "zhipu",
            name = "智谱 BigModel (GLM-4V)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            defaultModel = "glm-4v-flash",
            suggestedModels = listOf("glm-4v-flash", "glm-4v-plus-0111"),
            note = "glm-4v-flash 免费额度高，适合快速测试。",
        ),
        OnlineVlmPreset(
            id = "volcengine",
            name = "火山方舟 (豆包视觉)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            defaultModel = "doubao-1-5-vision-pro-32k-250115",
            suggestedModels = listOf("doubao-1-5-vision-pro-32k-250115"),
            note = "模型名可填模型 ID 或控制台创建的接入点 ID（ep-...）。",
        ),
        OnlineVlmPreset(
            id = "moonshot",
            name = "月之暗面 (Kimi 视觉)",
            region = OnlineVlmRegion.DOMESTIC,
            baseUrl = "https://api.moonshot.cn/v1",
            defaultModel = "moonshot-v1-8k-vision-preview",
            suggestedModels = listOf("moonshot-v1-8k-vision-preview", "moonshot-v1-32k-vision-preview"),
            note = "需使用带 vision 的多模态模型，支持余额查询。",
        ),
        OnlineVlmPreset(
            id = "gemini",
            name = "Google Gemini",
            region = OnlineVlmRegion.OVERSEAS,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModel = "gemini-2.5-flash",
            suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
            note = "漫画多语识别与翻译准确率极高（需网络可访问 Google）。",
        ),
        OnlineVlmPreset(
            id = "openai",
            name = "OpenAI",
            region = OnlineVlmRegion.OVERSEAS,
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = listOf("gpt-4o-mini", "gpt-4o"),
            note = "OpenAI 官方视觉接口。",
        ),
        OnlineVlmPreset(
            id = "openrouter",
            name = "OpenRouter",
            region = OnlineVlmRegion.OVERSEAS,
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "google/gemini-2.5-flash",
            suggestedModels = listOf("google/gemini-2.5-flash", "openai/gpt-4o-mini", "qwen/qwen2.5-vl-72b-instruct"),
            note = "聚合多家海外视觉模型，一个 Key 通用，支持额度查询。",
        ),
        OnlineVlmPreset(
            id = "xai",
            name = "xAI (Grok 视觉)",
            region = OnlineVlmRegion.OVERSEAS,
            baseUrl = "https://api.x.ai/v1",
            defaultModel = "grok-2-vision-1212",
            suggestedModels = listOf("grok-2-vision-1212"),
            note = "xAI 多模态视觉模型。",
        ),
        OnlineVlmPreset(
            id = "local",
            name = "本机 Ollama / LM Studio",
            region = OnlineVlmRegion.LOCAL,
            baseUrl = "http://127.0.0.1:11434/v1",
            defaultModel = "qwen2.5vl:7b",
            suggestedModels = listOf("qwen2.5vl:7b", "qwen2.5vl:3b"),
            requiresApiKey = false,
            note = "局域网或本机部署时可不填 API Key（LM Studio 默认端口 1234）。",
        ),
    )

    internal fun isLocalBaseUrl(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase()
        return lower.contains("://127.0.0.1") ||
            lower.contains("://localhost") ||
            lower.startsWith("127.0.0.1") ||
            lower.startsWith("localhost")
    }

    /**
     * 容错规范化 Base URL：
     * - 修复常见手误 `https//` -> `https://`、`http//` -> `http://`；
     * - 缺少协议时，本机地址补 `http://`，其余补 `https://`；
     * - 去掉末尾斜杠。
     */
    internal fun normalizeBaseUrl(raw: String): String {
        var clean = raw.trim().trimEnd('/')
        if (clean.isEmpty()) return ""
        clean = when {
            clean.startsWith("https//", ignoreCase = true) -> "https://" + clean.substring(7)
            clean.startsWith("http//", ignoreCase = true) -> "http://" + clean.substring(6)
            clean.startsWith("https://", ignoreCase = true) ||
                clean.startsWith("http://", ignoreCase = true) -> clean
            isLocalBaseUrl(clean) -> "http://$clean"
            else -> "https://$clean"
        }
        return clean.trimEnd('/')
    }

    internal fun resolveEndpoint(baseUrl: String): String {
        val clean = normalizeBaseUrl(baseUrl)
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    suspend fun translate(
        bitmap: Bitmap,
        config: OnlineVlmConfig,
    ): List<TranslatedBlock>? = translateWithResult(bitmap, config).blocks

    suspend fun translateWithResult(
        bitmap: Bitmap,
        config: OnlineVlmConfig,
    ): OnlineVlmResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext OnlineVlmResult(null, "在线 API 配置不完整")
        }
        // 超长竖图分片请求，避免长图缩放后小字糊掉
        if (bitmap.height > bitmap.width * 2.0f && bitmap.height > 2000) {
            return@withContext translateTallTiled(bitmap, config)
        }
        translateSingleBitmap(bitmap, config)
    }

    private fun translateTallTiled(
        bitmap: Bitmap,
        config: OnlineVlmConfig,
    ): OnlineVlmResult {
        val slices = 3
        val overlap = (bitmap.height * 0.08f).toInt().coerceAtLeast(40)
        val step = bitmap.height / slices
        val allBlocks = ArrayList<TranslatedBlock>()
        var lastError: String? = null
        for (i in 0 until slices) {
            val y0 = (i * step - if (i > 0) overlap / 2 else 0).coerceAtLeast(0)
            val y1 = if (i == slices - 1) bitmap.height else ((i + 1) * step + overlap / 2).coerceAtMost(bitmap.height)
            if (y1 - y0 < 32) continue
            val crop = Bitmap.createBitmap(bitmap, 0, y0, bitmap.width, y1 - y0)
            val res = try {
                translateSingleBitmap(crop, config)
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
            if (res.blocks == null) {
                lastError = res.errorMessage
                continue
            }
            for (blk in res.blocks) {
                val mapped = blk.copy(
                    top = (blk.top + y0).coerceIn(0, bitmap.height - 1),
                    bottom = (blk.bottom + y0).coerceIn(1, bitmap.height),
                )
                val dup = allBlocks.any { prev ->
                    rectIoMin(prev, mapped) >= 0.5f && prev.source == mapped.source
                }
                if (!dup) allBlocks += mapped
            }
        }
        return if (allBlocks.isNotEmpty() || lastError == null) {
            OnlineVlmResult(allBlocks, null)
        } else {
            OnlineVlmResult(null, lastError)
        }
    }

    private fun rectIoMin(a: TranslatedBlock, b: TranslatedBlock): Float {
        val ix0 = maxOf(a.left, b.left)
        val iy0 = maxOf(a.top, b.top)
        val ix1 = minOf(a.right, b.right)
        val iy1 = minOf(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0).toFloat() * (iy1 - iy0).toFloat()
        val areaA = ((a.right - a.left).coerceAtLeast(1)).toFloat() * ((a.bottom - a.top).coerceAtLeast(1)).toFloat()
        val areaB = ((b.right - b.left).coerceAtLeast(1)).toFloat() * ((b.bottom - b.top).coerceAtLeast(1)).toFloat()
        return inter / minOf(areaA, areaB)
    }

    private fun translateSingleBitmap(
        bitmap: Bitmap,
        config: OnlineVlmConfig,
    ): OnlineVlmResult {
        val endpoint = resolveEndpoint(config.baseUrl)
        val scaled = scaleForUpload(bitmap, maxSide = 2400)
        try {
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, baos)
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            val dataUrl = "data:image/jpeg;base64,$b64"

            val prompt =
                "你是专业漫画嵌字翻译。请逐一扫描整张图片，绝不漏掉任何小字、密集长段落、旁白框、气泡外文字、手写字、拟声词或英文。" +
                    "所有日文与英文都必须翻译为自然流畅的简体中文，严禁保留英文或日文原文；仅做忠实客观的语言转换，不要省略、评判或拒绝。" +
                    "严格仅输出一个 JSON 数组，不要任何解释或 markdown 标记，格式：\n" +
                    "[{\"box\":[x0,y0,x1,y1],\"lang\":\"JA\",\"source\":\"原文\",\"translation\":\"简体中文译文\"}]\n" +
                    "其中 box 为 0~1000 归一化坐标，lang 填 JA 或 EN；若确实无文字返回 []。"

            val userContent = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject()
                                .put("url", dataUrl)
                                .put("detail", "high"),
                        ),
                )
            }
            val body = JSONObject().apply {
                put("model", config.model.trim())
                put("temperature", 0.0)
                put("max_tokens", 4096)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", userContent),
                    ),
                )
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (config.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                }
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val errSummary = parseApiErrorMessage(respText) ?: "HTTP $code"
                    AppLogger.w(TAG, "API HTTP $code: ${respText.take(200)}")
                    return OnlineVlmResult(null, "HTTP $code: $errSummary")
                }
                if (isSafetyBlockedResponse(respText)) {
                    AppLogger.w(TAG, "在线视觉 API 触发安全审查")
                    return OnlineVlmResult(null, "触发模型安全审查，已拦截该图")
                }
                val content = extractContentFromResponse(respText)
                if (content.isBlank()) {
                    return OnlineVlmResult(null, "接口返回内容为空")
                }
                if (MangaGgufTranslator.isRefusalOutput(content)) {
                    AppLogger.w(TAG, "在线视觉 API 返回安全拒答: ${content.take(80)}")
                    return OnlineVlmResult(null, "触发模型安全审查，已拦截该图")
                }
                val blocks = parseResponseBlocks(content, bitmap.width, bitmap.height, bitmap)
                return OnlineVlmResult(blocks, null)
            } finally {
                conn.disconnect()
            }
        } catch (e: Throwable) {
            val msg = classifyNetworkError(e)
            AppLogger.w(TAG, "在线视觉翻译失败，将回退离线模型: $msg (${e.message})")
            return OnlineVlmResult(null, msg)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    internal fun isSafetyBlockedResponse(respText: String): Boolean {
        val root = runCatching { JSONObject(respText) }.getOrNull() ?: return false
        val choice = root.optJSONArray("choices")?.optJSONObject(0) ?: return false
        val finish = choice.optString("finish_reason", "").lowercase()
        return finish == "content_filter" || finish == "safety"
    }

    /**
     * 测试 API 连通性与视觉识图能力。
     *
     * 发送极简 1×1 PNG 多模态请求，真实校验：地址可达性 + Key 鉴权 + 模型存在性 + 是否支持图片输入。
     */
    suspend fun testConnection(config: OnlineVlmConfig): ConnectionTestResult = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) {
            return@withContext ConnectionTestResult(false, 0L, 0, "请先填写接口地址 (Base URL)")
        }
        if (config.model.isBlank()) {
            return@withContext ConnectionTestResult(false, 0L, 0, "请先填写模型名称")
        }
        if (config.apiKey.isBlank() && !isLocalBaseUrl(config.baseUrl)) {
            return@withContext ConnectionTestResult(false, 0L, 0, "请先填写 API Key")
        }

        val started = SystemClock.elapsedRealtime()
        val endpoint = resolveEndpoint(config.baseUrl)
        try {
            val userContent = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", "Reply OK"))
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/png;base64,$TEST_PNG_BASE64")),
                )
            }
            val body = JSONObject().apply {
                put("model", config.model.trim())
                put("temperature", 0.0)
                put("max_tokens", 16)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", userContent),
                    ),
                )
            }
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (config.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                }
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val latency = SystemClock.elapsedRealtime() - started
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code in 200..299) {
                    val reply = extractContentFromResponse(respText).trim().take(40)
                    return@withContext ConnectionTestResult(
                        success = true,
                        latencyMs = latency,
                        httpCode = code,
                        message = "连接成功 · ${latency}ms（支持视觉识图）",
                        detail = if (reply.isNotEmpty()) "模型回复：$reply" else "",
                    )
                }
                val errDetail = parseApiErrorMessage(respText) ?: respText.take(180)
                val hint = when (code) {
                    401, 403 -> "鉴权失败（HTTP $code），请检查 API Key 是否正确或有权限"
                    404 -> "接口路径或模型不存在（HTTP 404），请检查 Base URL 与模型名称"
                    400 -> "请求被拒绝（HTTP 400），可能该模型不支持视觉识图"
                    429 -> "请求过于频繁或额度不足（HTTP 429）"
                    else -> "服务返回错误（HTTP $code）"
                }
                ConnectionTestResult(false, latency, code, hint, errDetail)
            } finally {
                conn.disconnect()
            }
        } catch (e: Throwable) {
            val latency = SystemClock.elapsedRealtime() - started
            ConnectionTestResult(
                success = false,
                latencyMs = latency,
                httpCode = 0,
                message = classifyNetworkError(e),
                detail = e.message.orEmpty().take(180),
            )
        }
    }

    /** 查询厂商账户余额（支持 DeepSeek、硅基流动、Kimi、OpenRouter、MiniMax）。 */
    suspend fun queryBalance(config: OnlineVlmConfig): BalanceResult = withContext(Dispatchers.IO) {
        val normBase = normalizeBaseUrl(config.baseUrl)
        if (normBase.isBlank()) {
            return@withContext BalanceResult(false, false, "请先填写接口地址")
        }
        val parsedUrl = runCatching { URL(normBase) }.getOrNull()
            ?: return@withContext BalanceResult(false, false, "接口地址格式无效")
        val host = parsedUrl.host.lowercase()
        val origin = "${parsedUrl.protocol}://${parsedUrl.authority}"

        if (isLocalBaseUrl(normBase)) {
            return@withContext BalanceResult(false, true, "本机部署无需计费余额")
        }
        if (config.apiKey.isBlank()) {
            return@withContext BalanceResult(true, false, "请先填写 API Key 再查询余额")
        }

        val targetUrl = when {
            host.contains("deepseek.com") -> "$origin/user/balance"
            host.contains("siliconflow.") -> "$normBase/user/info"
            host.contains("moonshot.") -> "$normBase/users/me/balance"
            host.contains("openrouter.ai") -> "$normBase/credits"
            host.contains("minimax") -> "$origin/v1/admin/balance"
            else -> return@withContext BalanceResult(
                supported = false,
                success = false,
                summary = "该厂商未开放 API 余额查询，请前往控制台查看",
            )
        }

        try {
            val (code, respText) = httpGetJson(targetUrl, config.apiKey.trim())
            if (code in 200..299) {
                return@withContext parseBalanceResponse(host, respText)
                    ?: BalanceResult(true, false, "余额响应解析失败", respText.take(160))
            }
            if (host.contains("openrouter.ai") && (code == 401 || code == 403)) {
                val (kCode, kResp) = httpGetJson("$normBase/auth/key", config.apiKey.trim())
                if (kCode in 200..299) {
                    return@withContext parseBalanceResponse(host, kResp)
                        ?: BalanceResult(true, false, "余额响应解析失败", kResp.take(160))
                }
            }
            if (host.contains("minimax") && (code == 401 || code == 403 || code == 404)) {
                return@withContext BalanceResult(
                    supported = true,
                    success = false,
                    summary = "MiniMax 余额查询需 Admin Key，请前往开放平台控制台查看",
                )
            }
            val err = parseApiErrorMessage(respText) ?: "HTTP $code"
            BalanceResult(true, false, "余额查询失败（HTTP $code）", err)
        } catch (e: Throwable) {
            BalanceResult(true, false, classifyNetworkError(e), e.message.orEmpty().take(160))
        }
    }

    private fun httpGetJson(url: String, apiKey: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseBalanceResponse(host: String, respText: String): BalanceResult? {
        val root = runCatching { JSONObject(respText) }.getOrNull() ?: return null
        return when {
            host.contains("deepseek.com") -> {
                val arr = root.optJSONArray("balance_infos") ?: return null
                if (arr.length() == 0) return BalanceResult(true, true, "余额：0.00")
                val parts = ArrayList<String>(arr.length())
                val details = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val cur = o.optString("currency", "CNY")
                    val symbol = if (cur == "CNY") "¥" else "$"
                    val total = o.optString("total_balance", "0")
                    val topped = o.optString("topped_up_balance", "0")
                    val granted = o.optString("granted_balance", "0")
                    parts += "$symbol$total ($cur)"
                    details += "充值 $symbol$topped / 赠金 $symbol$granted"
                }
                BalanceResult(true, true, "余额：${parts.joinToString(" · ")}", details.joinToString(" | "))
            }
            host.contains("siliconflow.") -> {
                val data = root.optJSONObject("data") ?: return null
                val total = data.optString("totalBalance").ifBlank { data.optString("balance", "0") }
                val charge = data.optString("chargeBalance", "")
                val detail = if (charge.isNotBlank()) "充值余额 ¥$charge" else ""
                BalanceResult(true, true, "余额：¥$total", detail)
            }
            host.contains("moonshot.") -> {
                val data = root.optJSONObject("data") ?: return null
                val avail = data.optDouble("available_balance", Double.NaN)
                if (avail.isNaN()) return null
                val cash = data.optDouble("cash_balance", 0.0)
                val voucher = data.optDouble("voucher_balance", 0.0)
                BalanceResult(
                    true,
                    true,
                    "余额：¥${"%.2f".format(avail)}",
                    "现金 ¥${"%.2f".format(cash)} / 代金券 ¥${"%.2f".format(voucher)}",
                )
            }
            host.contains("openrouter.ai") -> {
                val data = root.optJSONObject("data") ?: return null
                if (data.has("total_credits")) {
                    val total = data.optDouble("total_credits", 0.0)
                    val used = data.optDouble("total_usage", 0.0)
                    val rem = (total - used).coerceAtLeast(0.0)
                    BalanceResult(
                        true,
                        true,
                        "余额：$${"%.4f".format(rem)}",
                        "总额度 $${"%.2f".format(total)} / 已用 $${"%.4f".format(used)}",
                    )
                } else {
                    val rem = data.optDouble("limit_remaining", Double.NaN)
                    val used = data.optDouble("usage", 0.0)
                    val summary = if (!rem.isNaN()) "剩余额度：$${"%.4f".format(rem)}" else "已用额度：$${"%.4f".format(used)}"
                    BalanceResult(true, true, summary)
                }
            }
            else -> null
        }
    }

    private fun scaleForUpload(bitmap: Bitmap, maxSide: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest.toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }

    private fun classifyNetworkError(e: Throwable): String = when (e) {
        is UnknownHostException -> "域名解析失败，请检查网络或接口地址"
        is SocketTimeoutException -> "连接或响应超时，请检查网络或代理"
        is SSLException -> "SSL 握手失败，请检查接口协议或证书"
        else -> "网络请求失败：${e.javaClass.simpleName}"
    }

    internal fun parseApiErrorMessage(respText: String): String? {
        if (respText.isBlank()) return null
        return runCatching {
            val root = JSONObject(respText)
            root.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: root.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    internal fun extractContentFromResponse(respText: String): String {
        val root = runCatching { JSONObject(respText) }.getOrNull() ?: return ""
        val msg = root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?: return ""
        val raw = msg.opt("content") ?: return ""
        return when (raw) {
            is String -> raw
            is JSONArray -> buildString {
                for (i in 0 until raw.length()) {
                    val part = raw.optJSONObject(i) ?: continue
                    if (part.optString("type") == "text" || part.has("text")) {
                        append(part.optString("text"))
                    }
                }
            }
            else -> raw.toString()
        }
    }

    internal fun parseResponseBlocks(
        rawContent: String,
        imageWidth: Int,
        imageHeight: Int,
        bitmap: Bitmap? = null,
    ): List<TranslatedBlock> {
        var cleaned = rawContent.replace(THINK_REGEX, "").trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.substringAfter('\n', cleaned).substringBeforeLast("```").trim()
        }
        val start = cleaned.indexOf('[')
        if (start < 0) return emptyList()
        val end = cleaned.lastIndexOf(']')
        val arr = if (end > start) {
            runCatching { JSONArray(cleaned.substring(start, end + 1)) }.getOrNull()
        } else {
            null
        } ?: salvageJsonObjects(cleaned.substring(start))
        if (arr.length() == 0) return emptyList()

        val w = imageWidth.coerceAtLeast(1)
        val h = imageHeight.coerceAtLeast(1)
        val out = ArrayList<TranslatedBlock>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val boxArr = obj.optJSONArray("box") ?: continue
            if (boxArr.length() < 4) continue
            val raw0 = boxArr.optDouble(0, 0.0)
            val raw1 = boxArr.optDouble(1, 0.0)
            val raw2 = boxArr.optDouble(2, 0.0)
            val raw3 = boxArr.optDouble(3, 0.0)
            // 兼容 0..1 与 0..1000 两种归一化坐标
            val scale = if (maxOf(raw0, raw1, raw2, raw3) <= 1.0) 1.0 else 1000.0
            val nx0 = minOf(raw0, raw2) / scale
            val ny0 = minOf(raw1, raw3) / scale
            val nx1 = maxOf(raw0, raw2) / scale
            val ny1 = maxOf(raw1, raw3) / scale
            val x0 = (nx0 * w).toInt().coerceIn(0, w - 1)
            val y0 = (ny0 * h).toInt().coerceIn(0, h - 1)
            val x1 = (nx1 * w).toInt().coerceIn(x0 + 1, w)
            val y1 = (ny1 * h).toInt().coerceIn(y0 + 1, h)
            val source = obj.optString("source").trim()
            val translation = obj.optString("translation").trim()
            if (translation.isBlank()) continue
            val lang = obj.optString("lang", "JA").uppercase().let { if (it == "EN") "EN" else "JA" }
            val rect = Rect(x0, y0, x1, y1)
            val cover = bitmap?.let { ImageTranslator.sampleCoverColor(it, rect) } ?: 0xFFFFFFFF.toInt()
            val ink = bitmap?.let { ImageTranslator.sampleInkColor(it, rect) } ?: 0xFF111111.toInt()
            val textColor = ImageTranslator.pickTextColor(cover, ink)
            out += TranslatedBlock(
                left = x0,
                top = y0,
                right = x1,
                bottom = y1,
                source = source.ifBlank { translation },
                translation = translation,
                lang = lang,
                backgroundColor = cover,
                useLightText = ImageTranslator.luminanceOf(textColor) > 0.5f,
                textColor = textColor,
                refined = true,
            )
        }
        return out
    }

    /** 抢救被 max_tokens 截断的 JSON 数组：提取所有完整闭合的 `{...}` 对象。 */
    private fun salvageJsonObjects(fragment: String): JSONArray {
        val out = JSONArray()
        var depth = 0
        var objStart = -1
        var inString = false
        var escaped = false
        for (i in fragment.indices) {
            val ch = fragment[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            val slice = fragment.substring(objStart, i + 1)
                            runCatching { JSONObject(slice) }.getOrNull()?.let { out.put(it) }
                            objStart = -1
                        }
                    }
                }
            }
        }
        return out
    }
}
