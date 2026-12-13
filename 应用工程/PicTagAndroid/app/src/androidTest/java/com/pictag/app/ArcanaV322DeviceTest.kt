package com.pictag.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pictag.app.data.AutoTagger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 真机验收：Arcana-Matto v1（student_v3_2_2_q8）在 App 内是否真的装好了。
 *
 * 只读测试图 `files/arcana_test/test_0.png`（adb push 的纯合成图，不含任何用户照片），
 * 输出全部走 logcat 的 `ARCANA_TEST` tag，不做任何截屏或相册访问。
 */
@RunWith(AndroidJUnit4::class)
class ArcanaV322DeviceTest {

    companion object {
        private const val TAG = "ARCANA_TEST"
        private const val ASSET_MODEL = "models/student_v3_2_2_q8.onnx"
        private const val ASSET_WD_TAGS = "models/pictag_v322_wd_tags.json"
        private const val INPUT_SIZE = 448
        private const val PLANE = INPUT_SIZE * INPUT_SIZE
    }

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun testImage(): File {
        val dir = File(ctx.getExternalFilesDir(null), "arcana_test")
        val file = File(dir, "test_0.png")
        assertTrue("缺少测试图：${file.absolutePath}", file.exists() && file.length() > 0)
        return file
    }

    private fun modelFile(): File {
        val cache = File(ctx.cacheDir, "arcana_bench_model.onnx")
        if (!cache.exists() || cache.length() < 100L * 1024 * 1024) {
            val t0 = System.nanoTime()
            ctx.assets.open(ASSET_MODEL).use { input ->
                cache.outputStream().use { out -> input.copyTo(out, 1 shl 20) }
            }
            Log.i(TAG, "MODEL_COPY_MS=${"%.0f".format((System.nanoTime() - t0) / 1e6)}")
        }
        return cache
    }

    /** 1) 模型能加载 + I/O 契约与 Phase 4 导出严格一致 */
    @Test
    fun a_modelContractMatchesPhase4() {
        val file = modelFile()
        Log.i(TAG, "MODEL size_mb=${"%.2f".format(file.length() / 1048576.0)}")

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val t0 = System.nanoTime()
        val session = env.createSession(file.absolutePath, opts)
        val loadMs = (System.nanoTime() - t0) / 1e6

        val inputs = session.inputNames
        val outputs = session.outputInfo
        Log.i(TAG, "LOAD_MS=${"%.1f".format(loadMs)} inputs=$inputs")
        outputs.forEach { (name, info) -> Log.i(TAG, "OUTPUT $name -> ${info.info}") }

        assertEquals("模型应只有一个输入", 1, inputs.size)
        assertTrue("输入名必须是 input", inputs.contains("input"))
        assertEquals("v3.2.2 应为 6 个输出", 6, outputs.size)
        for (name in listOf("logits_d", "logits_j", "aes", "emb_sem", "emb_vis", "sp_64")) {
            assertTrue("缺少输出 $name", outputs.containsKey(name))
        }
        session.close()
        opts.close()
    }

    /** 2) 单图：预处理 + 延迟 + 内存 + 输出维度 + Top-5 标签 */
    @Test
    fun b_singleImageLatencyTop5AndMemory() {
        val tagger = AutoTagger(ctx)
        val bitmap = BitmapFactory.decodeFile(testImage().absolutePath)
        assertNotNull("测试图解码失败", bitmap)

        val input = tagger.wdConvNextInput(bitmap!!)
        bitmap.recycle()
        assertEquals("预处理张量必须是 3*448*448", 3 * PLANE, input.size)
        // BGR + [-1,1] 契约自检：通道值必须落在 [-1,1]
        var min = Float.MAX_VALUE
        var max = -Float.MAX_VALUE
        for (v in input) {
            if (v < min) min = v
            if (v > max) max = v
        }
        Log.i(TAG, "PREPROCESS min=$min max=$max")
        assertTrue("预处理值越界：min=$min", min >= -1.001f)
        assertTrue("预处理值越界：max=$max", max <= 1.001f)

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val session = env.createSession(modelFile().absolutePath, opts)
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()))
        val feeds = mapOf("input" to tensor)

        val nativeBefore = Debug.getNativeHeapAllocatedSize()
        repeat(3) { session.run(feeds).use { } }

        val lat = DoubleArray(10)
        var logitsD = FloatArray(0)
        var logitsJ = FloatArray(0)
        var aes = 0f
        var embSemNorm = 0f
        var embVisNorm = 0f
        var spShape = ""
        for (i in lat.indices) {
            val t0 = System.nanoTime()
            session.run(feeds).use { res ->
                lat[i] = (System.nanoTime() - t0) / 1e6
                if (i == 0) {
                    logitsD = readFloats(res, "logits_d")
                    logitsJ = readFloats(res, "logits_j")
                    aes = readFloats(res, "aes").firstOrNull() ?: 0f
                    val sem = readFloats(res, "emb_sem")
                    val vis = readFloats(res, "emb_vis")
                    embSemNorm = sqrt(sem.fold(0.0) { acc, v -> acc + v.toDouble() * v }).toFloat()
                    embVisNorm = sqrt(vis.fold(0.0) { acc, v -> acc + v.toDouble() * v }).toFloat()
                    val sp = res.get("sp_64").orElse(null) as? OnnxTensor
                    spShape = sp?.info?.shape?.joinToString(",") ?: "?"
                }
            }
        }
        val nativeAfter = Debug.getNativeHeapAllocatedSize()
        val sorted = lat.sorted()
        val p50 = sorted[sorted.size / 2]
        val avg = lat.average()

        Log.i(
            TAG,
            "LATENCY avg_ms=${"%.1f".format(avg)} p50_ms=${"%.1f".format(p50)} " +
                "min_ms=${"%.1f".format(sorted.first())} max_ms=${"%.1f".format(sorted.last())} " +
                "native_heap_mb=${"%.1f".format((nativeAfter - nativeBefore) / 1048576.0)}",
        )
        Log.i(
            TAG,
            "DIMS logits_d=${logitsD.size} logits_j=${logitsJ.size} aes=1 emb_sem=768 emb_vis=1024 sp_64=[$spShape]",
        )
        assertEquals("logits_d 维度必须是 22000", 22000, logitsD.size)
        assertEquals("logits_j 维度必须是 8886", 8886, logitsJ.size)
        assertTrue("emb_sem 必须 L2 归一化，实际=$embSemNorm", kotlin.math.abs(embSemNorm - 1f) < 0.02f)
        assertTrue("emb_vis 必须 L2 归一化，实际=$embVisNorm", kotlin.math.abs(embVisNorm - 1f) < 0.02f)
        assertTrue("aes 应落在 [1,10]，实际=$aes", aes in 1f..10f)

        // Top-5 标签（按 App 词表反查，mask_d=0 与 R18 列一律跳过）
        val vocab = JSONObject(ctx.assets.open(ASSET_WD_TAGS).use { it.readBytes().toString(Charsets.UTF_8) })
        val rows = vocab.getJSONArray("tags")
        val r18 = HashSet<Int>()
        vocab.optJSONArray("r18")?.let { for (i in 0 until it.length()) r18 += it.getInt(i) }
        val probs = FloatArray(logitsD.size) { i ->
            val active = rows.getJSONArray(i).optInt(1, 1) != 0
            if (!active || i in r18) 0f else (1.0 / (1.0 + exp(-logitsD[i].toDouble()))).toFloat()
        }
        val top = probs.indices.sortedByDescending { probs[it] }.take(5)
        Log.i(TAG, "AES=${"%.3f".format(aes)} n_gt_035=${probs.count { it > 0.35f }}")
        top.forEachIndexed { rank, idx ->
            Log.i(TAG, "TOP${rank + 1} ${rows.getJSONArray(idx).getString(0)} = ${"%.4f".format(probs[idx])}")
        }
        assertTrue("Top-1 置信度过低，模型可能没正确加载", probs[top[0]] > 0.30f)

        tensor.close()
        session.close()
        opts.close()
    }

    /** 3) 端到端：走 App 真实打标链路（词表解析 + 门控 + 中文标签映射） */
    @Test
    fun c_endToEndTagImage() {
        val tagger = AutoTagger(ctx)
        val t0 = System.nanoTime()
        val result = tagger.tagImage(testImage(), "test_0.png")
        val totalMs = (System.nanoTime() - t0) / 1e6
        Log.i(TAG, "E2E_MS=${"%.0f".format(totalMs)} isR18=${result.isR18} aesthetic=${"%.3f".format(result.aestheticScore)}")
        Log.i(TAG, "E2E_TAGS n=${result.tags.size} ${result.tags.joinToString(" / ")}")
        Log.i(TAG, "E2E_RAW wdProbs=${result.wdRawProbs?.size} categories=${result.wdCategories?.size}")
        assertTrue("端到端打标没有产出任何标签", result.tags.isNotEmpty())
        assertEquals("wdProbs 应为 22000 维", 22000, result.wdRawProbs?.size ?: 0)
        assertTrue("美学分应落在 [1,10]，实际=${result.aestheticScore}", result.aestheticScore in 1f..10f)
    }

    /** 4) 线程数与后端扫参：找出这台机器上 P50 最低的配置 */
    @Test
    fun d_threadAndBackendSweep() {
        val tagger = AutoTagger(ctx)
        val bitmap = BitmapFactory.decodeFile(testImage().absolutePath)!!
        val input = tagger.wdConvNextInput(bitmap)
        bitmap.recycle()

        val env = OrtEnvironment.getEnvironment()
        val configs = listOf(
            Triple("CPU_2T", 2, false),
            Triple("CPU_4T", 4, false),
            Triple("CPU_6T", 6, false),
            Triple("CPU_8T", 8, false),
            Triple("XNNPACK_4T", 4, true),
        )
        var bestLabel = ""
        var bestP50 = Double.MAX_VALUE
        for ((label, threads, useXnnpack) in configs) {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (useXnnpack) {
                    runCatching { addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
                        .onFailure { Log.w(TAG, "XNNPACK 不可用：${it.message}") }
                }
            }
            try {
                val session = env.createSession(modelFile().absolutePath, opts)
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
                )
                val feeds = mapOf("input" to tensor)
                repeat(2) { session.run(feeds).use { } }
                val lat = DoubleArray(8)
                for (i in lat.indices) {
                    val t0 = System.nanoTime()
                    session.run(feeds).use { }
                    lat[i] = (System.nanoTime() - t0) / 1e6
                }
                val p50 = lat.sorted()[lat.size / 2]
                Log.i(TAG, "SWEEP cfg=$label p50_ms=${"%.1f".format(p50)} avg_ms=${"%.1f".format(lat.average())}")
                if (p50 < bestP50) {
                    bestP50 = p50
                    bestLabel = label
                }
                tensor.close()
                session.close()
            } catch (e: Throwable) {
                Log.e(TAG, "SWEEP cfg=$label FAILED ${e.message}")
            } finally {
                opts.close()
            }
        }
        Log.i(TAG, "SWEEP_BEST label=$bestLabel p50_ms=${"%.1f".format(bestP50)}")
        assertTrue("没有任何后端配置跑通", bestLabel.isNotEmpty())
    }

    private fun readFloats(res: OrtSession.Result, name: String): FloatArray {
        val t = res.get(name).orElse(null) as? OnnxTensor ?: return FloatArray(0)
        val buf = t.floatBuffer
        buf.rewind()
        val out = FloatArray(buf.remaining())
        buf.get(out)
        return out
    }
}
