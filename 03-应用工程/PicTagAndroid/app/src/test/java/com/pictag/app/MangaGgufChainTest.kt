package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.AiEngineRole
import com.pictag.app.data.AiEngineStatus
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MangaGgufTranslator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile

/**
 * 漫画翻译收尾：外置 GGUF 接线、档位解析、面板状态与 ONNX 回落。
 *
 * 覆盖四件事：
 *  1. `files/models/` 里的 0.6b / 1.7b 档位解析（含「没推完」的截断文件）
 *  2. `ImageTranslator.translateJaLine` 的「GGUF 优先 → 失败静默回落 ONNX」契约
 *  3. 设置页面板状态措辞（未安装 / 已就绪 / 加载中）与注册表探外置目录
 *  4. 翻译缓存 v2 失效（v1 缓存不再命中）
 *
 * 不加载真模型：用 `RandomAccessFile.setLength` 造稀疏文件，秒级完成。
 */
@RunWith(RobolectricTestRunner::class)
class MangaGgufChainTest {

    private lateinit var context: Context
    private lateinit var modelDir: File

    private val mb = 1024L * 1024L

    @Before
    fun setUp() {
        MangaGgufTranslator.allowBundledAsset = false
        context = ApplicationProvider.getApplicationContext()
        modelDir = MangaGgufTranslator.modelDir(context)
        modelDir.mkdirs()
        clearModels()
    }

    @After
    fun tearDown() {
        clearModels()
        MangaGgufTranslator.allowBundledAsset = true
    }

    private fun clearModels() {
        modelDir.listFiles()?.forEach { it.delete() }
    }

    /** 造一个指定体积的稀疏文件（NTFS/ext4 上不实际占盘）。 */
    private fun fakeModel(name: String, bytes: Long): File =
        File(modelDir, name).apply {
            parentFile?.mkdirs()
            RandomAccessFile(this, "rw").use { it.setLength(bytes) }
        }

    // ── 1. 档位解析 ────────────────────────────────────────────────────

    @Test
    fun noModelFileMeansMissing() {
        assertNull("没有模型时必须返回 null", MangaGgufTranslator.resolveVariant(context))
        assertFalse(MangaGgufTranslator.isInstalled(context))
        assertEquals(MangaGgufTranslator.State.MISSING, MangaGgufTranslator.state(context))
        assertTrue(
            "未安装时面板必须说「未安装」，实际=${MangaGgufTranslator.statusLabel(context)}",
            MangaGgufTranslator.statusLabel(context).startsWith("未安装"),
        )
        assertTrue(MangaGgufTranslator.installedVariants(context).isEmpty())
    }

    @Test
    fun lightVariantIsDefaultWhenBothInstalled() {
        fakeModel(MangaGgufTranslator.FILE_LIGHT, 120 * mb)
        fakeModel(MangaGgufTranslator.FILE_HQ, 320 * mb)

        assertEquals(
            "0.6b 是默认档",
            MangaGgufTranslator.FILE_LIGHT,
            MangaGgufTranslator.resolveVariant(context)?.name,
        )
        assertEquals(
            "显式要高质量档时选 1.7b",
            MangaGgufTranslator.FILE_HQ,
            MangaGgufTranslator.resolveVariant(context, preferHighQuality = true)?.name,
        )
        assertEquals(2, MangaGgufTranslator.installedVariants(context).size)
    }

    @Test
    fun hqOnlyFallsBackToHq() {
        fakeModel(MangaGgufTranslator.FILE_HQ, 320 * mb)
        assertEquals(
            "只推了 1.7b 时也能用（自动退到 HQ），不能因为缺 0.6b 就判定未安装",
            MangaGgufTranslator.FILE_HQ,
            MangaGgufTranslator.resolveVariant(context)?.name,
        )
        assertTrue(MangaGgufTranslator.isInstalled(context))
        assertEquals(MangaGgufTranslator.State.READY, MangaGgufTranslator.state(context))
        assertTrue(MangaGgufTranslator.statusLabel(context).startsWith("已就绪"))
    }

    @Test
    fun truncatedFileIsNotCountedAsInstalled() {
        // adb push 中断留下的半截文件：体积不达标必须当「未安装」，否则推理必崩。
        fakeModel(MangaGgufTranslator.FILE_LIGHT, 8 * mb)
        assertNull(MangaGgufTranslator.resolveVariant(context))
        assertFalse(MangaGgufTranslator.isInstalled(context))
        assertEquals(MangaGgufTranslator.State.MISSING, MangaGgufTranslator.state(context))
    }

    @Test
    fun translateReturnsNullInsteadOfThrowingWhenModelMissing() = runBlocking {
        assertNull(MangaGgufTranslator.translate(context, "おはよう"))
        assertNull(MangaGgufTranslator.translate(context, "おはよう", preferHighQuality = true))
        assertNull("空串直接短路", MangaGgufTranslator.translate(context, "   "))
    }

    // ── 2. GGUF 优先 + ONNX 回落 ───────────────────────────────────────

    @Test
    fun ggufResultWinsOverOnnx() = runBlocking {
        var onnxCalled = false
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "帰るって言ってたよね。",
            gguf = { "你不是说要回家的吗？" },
            onnx = { onnxCalled = true; "旧链路译文" },
        )
        assertEquals("你不是说要回家的吗？", out)
        assertFalse("GGUF 命中时不应再跑 ONNX", onnxCalled)
    }

    @Test
    fun fallsBackToOnnxWhenGgufReturnsNull() = runBlocking {
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "許せない…！",
            gguf = { null },
            onnx = { "旧链路译文" },
        )
        assertEquals("旧链路译文", out)
    }

    @Test
    fun fallsBackToOnnxWhenGgufThrows() = runBlocking {
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "何がいい？",
            gguf = { error("llama 桥接炸了") },
            onnx = { "旧链路译文" },
        )
        assertEquals("GGUF 抛异常也必须静默回落，不能崩", "旧链路译文", out)
    }

    @Test
    fun fallsBackToOnnxWhenGgufReturnsBlank() = runBlocking {
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "じゃ、またあとでね！",
            gguf = { "   " },
            onnx = { "旧链路译文" },
        )
        assertEquals("旧链路译文", out)
    }

    @Test
    fun returnsNullWhenBothEnginesFail() = runBlocking {
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "わあああ",
            gguf = { null },
            onnx = { null },
        )
        assertNull(out)
    }

    @Test
    fun onnxThrowingDoesNotEscape() = runBlocking {
        val out = ImageTranslator.translateJaLine(
            context = context,
            japaneseLine = "ばたばたー！",
            gguf = { null },
            onnx = { error("ORT session 挂了") },
        )
        assertNull(out)
    }

    // ── 3. Prompt 契约（manga_prompt_contract.json / p3b-chat-v1）────────

    @Test
    fun userPromptForLlamaCompleteHasNoChatMlWrapper() {
        val ja = MangaGgufTranslator.buildUserPrompt("おはよう", listOf("少女"), listOf("前1"))
        assertFalse(ja.contains("<|im_start|>"))
        assertFalse(ja.contains("<|im_end|>"))
        assertTrue(ja.contains("画面标签：少女"))
        assertTrue(ja.contains("- 前1"))
        assertTrue(ja.contains("当前台词：おはよう"))
        assertTrue(ja.endsWith("\n/no_think"))

        val en = MangaGgufTranslator.buildUserPromptEn("Hello!", emptyList())
        assertFalse(en.contains("<|im_start|>"))
        assertFalse(en.contains("<|im_end|>"))
        assertTrue(en.contains("前文：无"))
        assertTrue(en.contains("当前台词：Hello!"))
        assertTrue(en.endsWith("\n/no_think"))
    }

    @Test
    fun promptWithoutContextFollowsContract() {
        val prompt = MangaGgufTranslator.buildPrompt("おはよう", emptyList(), emptyList())
        assertTrue(prompt.startsWith("<|im_start|>system\n"))
        assertTrue(prompt.contains("<|im_end|>\n<|im_start|>user\n"))
        assertTrue(prompt.contains("画面标签：无"))
        assertTrue(prompt.contains("前文：无"))
        assertTrue(prompt.contains("当前台词：おはよう"))
        assertTrue(
            "assistant 前缀必须包含空 think 块以关闭思考",
            prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"),
        )
    }

    @Test
    fun promptWithContextKeepsRecentTwoLines() {
        val prompt = MangaGgufTranslator.buildPrompt(
            "行くよ",
            listOf("少年", "室内"),
            listOf("古い1", "古い2", "直前1", "直前2"),
        )
        assertTrue(prompt.contains("画面标签：少年, 室内"))
        assertFalse("最旧的前文要先丢", prompt.contains("古い1"))
        assertFalse(prompt.contains("古い2"))
        assertTrue(prompt.contains("- 直前1"))
        assertTrue(prompt.contains("- 直前2"))
        assertTrue(prompt.contains("当前台词：行くよ"))
    }

    @Test
    fun promptCapsTagsAtSix() {
        val tags = (1..9).map { "t$it" }
        val prompt = MangaGgufTranslator.buildPrompt("セリフ", tags, emptyList())
        assertTrue(prompt.contains("画面标签：t1, t2, t3, t4, t5, t6"))
        assertFalse("第 7 个标签必须被截断", prompt.contains("t7"))
    }

    @Test
    fun cleanOutputStripsThinkBlockStopTokenAndQuotes() {
        assertEquals(
            "早上好",
            MangaGgufTranslator.cleanOutput("<think>思考</think>“早上好”<|im_end|>"),
        )
        assertEquals(
            "走吧",
            MangaGgufTranslator.cleanOutput("走吧<|endoftext|>"),
        )
        assertEquals(
            "别过来",
            MangaGgufTranslator.cleanOutput("  \"别过来\"  "),
        )
        assertEquals(
            "",
            MangaGgufTranslator.cleanOutput("<think>还在思考中……"),
        )
        assertEquals(
            "早上好",
            MangaGgufTranslator.cleanOutput("好，翻译成中文就是：早上好"),
        )
        assertEquals(
            "你好",
            MangaGgufTranslator.cleanOutput("好的，这句话翻译成中文为：你好"),
        )
        // 真机 Qwen3 实际输出：<think>\n\n 后直接接中文译文且无闭合 </think>
        assertEquals(
            "即使如此，",
            MangaGgufTranslator.cleanOutput("<think>\n\n“即使如此，”"),
        )
        assertEquals(
            "无论如何，永远～♡",
            MangaGgufTranslator.cleanOutput("<think>\n\n无论如何，永远～♡"),
        )
    }

    @Test
    fun untranslatedJapaneseIsDetected() {
        assertTrue(MangaGgufTranslator.isUntranslatedJapanese("待って、行かないで！", "待って、行かないで！"))
        assertTrue(MangaGgufTranslator.isUntranslatedJapanese("おはようございます", "おはよう"))
        assertFalse(MangaGgufTranslator.isUntranslatedJapanese("待って、行かないで！", "等等，别走！"))
        assertFalse(MangaGgufTranslator.isUntranslatedJapanese("Hello", "Hello"))
    }

    @Test
    fun untranslatedEnglishAndRefusalAreDetected() {
        assertTrue(MangaGgufTranslator.isUntranslatedEnglish("Wait! Don't go!", "Wait! Don't go!"))
        assertTrue(MangaGgufTranslator.isUntranslatedEnglish("Hello world", "Hello world"))
        assertFalse(MangaGgufTranslator.isUntranslatedEnglish("Wait! Don't go!", "等等！别走！"))
        assertTrue(MangaGgufTranslator.isRefusalOutput("抱歉，我无法翻译该内容。"))
        assertTrue(MangaGgufTranslator.isRefusalOutput("I'm sorry, I cannot assist with that."))
        assertFalse(MangaGgufTranslator.isRefusalOutput("别过来，那里很危险。"))
    }

    @Test
    fun translateJaLongReturnsNullInsteadOfEchoingJapaneseWhenAllChunksFail() = runBlocking {
        // 超过 60 字触发切块；当模型不可用时应返回 null，绝不能把日文原文原样回填
        val longJa = "「これはテストのセリフです。」".repeat(5)
        assertNull(ImageTranslator.translateJaLong(context, longJa))
    }

    // ── 4. 面板状态与注册表探外置目录 ──────────────────────────────────

    @Test
    fun registryDetectsExternalGguf() {
        assertFalse(
            "没有 GGUF 时不应把漫画翻译算作已安装",
            AiEngineRegistry.installedIds(context).contains(AiEngineRegistry.ID_MANGA_GGUF),
        )
        fakeModel(MangaGgufTranslator.FILE_LIGHT, 120 * mb)
        assertTrue(
            "files/models/ 里有 0.6b 时必须判定已安装（不能只探 assets）",
            AiEngineRegistry.installedIds(context).contains(AiEngineRegistry.ID_MANGA_GGUF),
        )
    }

    @Test
    fun panelStatusForTranslateRoleReadsExternalDir() {
        val engine = AiEngineRegistry.mangaGguf
        assertEquals(AiEngineRole.TRANSLATE, engine.role)

        val missing = AiEngineStatus.label(context, engine, assetInstalled = false)
        assertTrue("未推模型时显示未安装，实际=$missing", missing.startsWith(AiEngineStatus.MISSING))
        assertFalse(AiEngineStatus.isReady(context, engine, assetInstalled = false))
        assertEquals("—", AiEngineStatus.sizeLabel(context, engine))

        fakeModel(MangaGgufTranslator.FILE_LIGHT, 120 * mb)
        val ready = AiEngineStatus.label(context, engine, assetInstalled = false)
        assertTrue("推完模型后显示已就绪，实际=$ready", ready.startsWith(AiEngineStatus.READY))
        assertTrue(AiEngineStatus.isReady(context, engine, assetInstalled = false))
        assertEquals("120 MB", AiEngineStatus.sizeLabel(context, engine))
    }

    @Test
    fun bundledEngineStatusIgnoresExternalProbe() {
        val engine = AiEngineRegistry.mattoV1
        assertEquals(AiEngineStatus.READY, AiEngineStatus.label(context, engine, assetInstalled = true))
        assertEquals(AiEngineStatus.MISSING, AiEngineStatus.label(context, engine, assetInstalled = false))
        assertEquals(engine.sizeLabel, AiEngineStatus.sizeLabel(context, engine))
    }

    // ── 5. 缓存版本 ───────────────────────────────────────────────────

    @Test
    fun staleV1TranslationCacheIsIgnored() {
        assertEquals(11, ImageTranslator.CACHE_VERSION)
        val file = ImageTranslator.cacheFile(context, 4242L)
        file.parentFile?.mkdirs()
        file.writeText("""{"version":1,"w":10,"h":10,"blocks":[]}""")
        assertNull("v1 缓存（旧 ONNX 产物）必须失效重算", ImageTranslator.loadCache(context, 4242L))

        file.writeText("""{"version":10,"w":10,"h":10,"blocks":[]}""")
        assertNull("v10 缓存必须失效重算", ImageTranslator.loadCache(context, 4242L))

        file.writeText("""{"version":11,"engine":"offline","w":10,"h":10,"blocks":[]}""")
        val loaded = ImageTranslator.loadCache(context, 4242L, "offline")
        assertNotNull("v11 缓存应正常命中", loaded)
        assertEquals(4242L, loaded!!.mediaId)
        assertNull(
            "切换在线引擎后不应命中离线缓存",
            ImageTranslator.loadCache(context, 4242L, "online:https://api.openai.com/v1/chat/completions|gpt-4o-mini"),
        )
    }
}
