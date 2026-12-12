# Arcana-Matto v1 手机端侧真机 ADB 自动化实测方案

本方案面向 **Windows 电脑 + USB/无线 ADB 直连小米真机（HyperOS / MIUI，`arm64-v8a`）**，在不修改 `PicTagAndroid` 正式业务代码的前提下，直接复用工程内现有的 **ONNX Runtime 1.23.2**，在真机上完成 **冷启动耗时、单图延迟（P50/P90/P99）、线程与后端扫参、峰值内存、100 张连扫温控降频、以及 ARM64 vs PC 数值一致性** 的全自动闭环测试。

## 1. 方案架构与核心优势

相比在 PC 上开 Android 模拟器（x86_64 模拟 ARM64 NEON 速度失真 5–10 倍，且无法测真实内存和温控），**方案 1（PC 总控 + ADB 真机 Instrumented Benchmark）** 的工作流如下：

1. **PC 端准备**：Python 脚本用与 Phase 4 严格一致的预处理生成测试输入张量 `sample_input.bin`，并用 PC 端 `Arcana-Mondo v1`（FP32）和 `Arcana-Matto v1`（Q8）跑出基准参考输出 `pc_ref.npz`。

2. **ADB 推送**：通过 `adb push` 将 `student_v3_2_2_q8.onnx`（131.83 MB）与测试输入推送到手机 App 私有目录（无需把 131 MB 模型打进 APK，秒级替换模型）。

3. **真机原生执行**：PC 触发 `gradlew connectedDebugAndroidTest`，在小米真机上直接调用线上同款 `onnxruntime-android:1.23.2`（ARM64 NEON / XNNPACK）运行基准测试，零 NDK 交叉编译。

4. **PC 自动采集与验真**：PC 端自动采集 `logcat` 延迟数据、`dumpsys meminfo` 峰值内存与 `dumpsys battery` 温度变化，拉回手机端推理输出与 PC 端做余弦相似度校验，输出一份量化验收报告。

## 2. 模型 I/O 契约（实测必须严格对齐）

以下契约直接对应 Phase 4 导出的 `student_v3_2_2_q8.onnx`（`opset=17`，`conv_integer_count=0`，`fp16_cast_count=0`）：

| 项目 | 规范值 | 说明 | 
| ----- | ----- | ----- | 
| 模型文件 | `student_v3_2_2_q8.onnx`（131.83 MB） | Per-Channel QInt8（仅量化 MatMul/Gemm，排除 stem/head_a/head_spatial） | 
| 输入张量名 | `input` | `float32`，Shape `[batch, 3, 448, 448]` | 
| 图像预处理 | 白色 `(255,255,255)` 居中补齐正方形 → `BICUBIC` 缩放到 `448×448` | 通道顺序必须为 **BGR**，排布 **NCHW** | 
| 数值归一化 | `(uint8 / 127.5) - 1.0` | 值域严格落在 `[-1.0, 1.0]` | 
| 输出 1：`logits_d` | `[batch, V_d]`（`float32`） | Danbooru 主标签 Logits（Sigmoid 后按阈值出标） | 
| 输出 2：`logits_j` | `[batch, V_j]`（`float32`） | JTP-3 补充标签 Logits | 
| 输出 3：`aes` | `[batch]`（`float32`） | 美学评分 | 
| 输出 4：`emb_sem` | `[batch, 768]`（`float32`） | 已 L2 归一化的语义向量 | 
| 输出 5：`emb_vis` | `[batch, 1024]`（`float32`） | 已 L2 归一化的视觉向量 | 
| 输出 6：`sp_64` | `[batch, 64, 7, 7]`（`float32`） | 空间局部特征图 | 

## 3. 前置准备（约 5 分钟）

### 3.1 小米手机端设置（HyperOS / MIUI 必查）

1. 打开 **开发者选项**，勾选：

   * **USB 调试**

   * **USB 调试（安全设置）**（小米机型必开，否则 `adb` 安装测试 APK 或注入命令会报 `INSTALL_FAILED_USER_RESTRICTED`）

   * **充电时屏幕保持唤醒**（避免连跑 100 张时息屏触发后台调度降频）

2. 连接 USB 数据线，在 Windows PowerShell 中确认设备在线：

```
adb devices
# 预期输出：<序列号>    device

```

### 3.2 电脑端文件准备

在 `C:\Users\chx27\Desktop\pictag\bench_arcana\` 下放入从 Google Drive 下载的 Phase 4 产物：

* `student_v3_2_2_q8.onnx`（`Arcana-Matto v1`）

* `student_v3_2_2_fp32.onnx`（可选，用于 PC 端 FP32 基准比对）

* `taxonomy.json`（可选，用于把 Top-K 标签名打印出来做肉眼抽检）

* 准备 5–10 张本地二次元测试图放在 `sample_images\` 目录中。

确认电脑端 Python 已安装基础依赖：

```
pip install onnxruntime numpy pillow

```

## 4. 真机端零侵入测试类（Android Instrumented Test）

在 `C:\PicTagWorkspace\PicTagAndroid\app\src\androidTest\java\com\pictag\bench\`（包名请按你项目 `applicationId` 对应调整）新增 `ArcanaMobileBenchTest.kt`。

> 说明：`androidTest` 目录下的代码**不会被打入正式 Release APK**，完全不影响主工程业务。

```
package com.pictag.bench

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ArcanaMobileBenchTest {

    companion object {
        private const val TAG = "ARCANA_BENCH"
        private const val MODEL_NAME = "student_v3_2_2_q8.onnx"
        private const val INPUT_BIN = "sample_input.bin"
        private const val INPUT_FLOATS = 1 * 3 * 448 * 448
    }

    @Test
    fun runFullMobileBenchmark() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // 使用应用外部私有目录，adb push 免 root 直接可读写
        val benchDir = File(ctx.getExternalFilesDir(null), "arcana_bench")
        val modelFile = File(benchDir, MODEL_NAME)
        val inputFile = File(benchDir, INPUT_BIN)

        require(modelFile.exists()) { "Missing model: ${modelFile.absolutePath}" }
        require(inputFile.exists()) { "Missing input: ${inputFile.absolutePath}" }

        val inputArray = loadFloatBin(inputFile, INPUT_FLOATS)
        val env = OrtEnvironment.getEnvironment()

        Log.i(TAG, "=== DEVICE_START model=${modelFile.name} size_mb=${"%.2f".format(modelFile.length() / 1048576.0)} ===")

        // 1. 线程数与后端扫参（CPU 2/4/6 线程 + XNNPACK 4 线程）
        val configs = listOf(
            Triple("CPU_2T", 2, false),
            Triple("CPU_4T", 4, false),
            Triple("CPU_6T", 6, false),
            Triple("XNNPACK_4T", 4, true)
        )

        var bestLabel = "CPU_4T"
        var bestP50 = Double.MAX_VALUE
        var bestThreads = 4
        var bestXnnpack = false

        for ((label, threads, useXnnpack) in configs) {
            val res = benchSingleConfig(env, modelFile, inputArray, label, threads, useXnnpack, warmup = 3, runs = 15, dumpOutDir = null)
            if (res != null && res < bestP50) {
                bestP50 = res
                bestLabel = label
                bestThreads = threads
                bestXnnpack = useXnnpack
            }
        }

        Log.i(TAG, "BEST_CONFIG label=$bestLabel p50_ms=${"%.1f".format(bestP50)}")

        // 2. 使用最优配置执行：数值落盘 + 100 张连续扫描温控稳定性压测
        benchSingleConfig(
            env = env,
            modelFile = modelFile,
            inputArray = inputArray,
            label = "${bestLabel}_THERMAL_100",
            threads = bestThreads,
            useXnnpack = bestXnnpack,
            warmup = 3,
            runs = 100,
            dumpOutDir = benchDir
        )

        Log.i(TAG, "=== DEVICE_DONE ===")
    }

    private fun benchSingleConfig(
        env: OrtEnvironment,
        modelFile: File,
        inputArray: FloatArray,
        label: String,
        threads: Int,
        useXnnpack: Boolean,
        warmup: Int,
        runs: Int,
        dumpOutDir: File?
    ): Double? {
        return try {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (useXnnpack) {
                    addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                }
            }

            val tLoad0 = System.nanoTime()
            val session = env.createSession(modelFile.absolutePath, opts)
            val loadMs = (System.nanoTime() - tLoad0) / 1e6

            val shape = longArrayOf(1, 3, 448, 448)
            val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputArray), shape)
            val inputs = mapOf("input" to inputTensor)

            // Warmup
            repeat(warmup) {
                session.run(inputs).use { }
            }

            // 正式计时
            val latencies = DoubleArray(runs)
            var dumped = false
            for (i in 0 until runs) {
                val t0 = System.nanoTime()
                session.run(inputs).use { outputs ->
                    val dt = (System.nanoTime() - t0) / 1e6
                    latencies[i] = dt

                    // 第 1 次正式推理落盘输出，供 PC 做余弦一致性校验
                    if (!dumped && dumpOutDir != null) {
                        dumpFloatArray(File(dumpOutDir, "phone_logits_d.bin"), flatten2D(outputs.get("logits_d").get().value))
                        dumpFloatArray(File(dumpOutDir, "phone_emb_sem.bin"), flatten2D(outputs.get("emb_sem").get().value))
                        dumpFloatArray(File(dumpOutDir, "phone_emb_vis.bin"), flatten2D(outputs.get("emb_vis").get().value))
                        dumped = true
                    }
                }
                // 每 20 张打一次分段均耗，便于观察热降频趋势
                if (runs >= 50 && (i + 1) % 20 == 0) {
                    val sliceAvg = latencies.sliceArray((i - 19)..i).average()
                    val nativeMb = Debug.getNativeHeapAllocatedSize() / 1048576.0
                    Log.i(TAG, "PROGRESS cfg=$label step=${i + 1}/$runs window20_avg_ms=${"%.1f".format(sliceAvg)} native_heap_mb=${"%.1f".format(nativeMb)}")
                }
            }

            val sorted = latencies.sorted()
            val p50 = sorted[(runs * 0.50).roundToInt().coerceAtMost(runs - 1)]
            val p90 = sorted[(runs * 0.90).roundToInt().coerceAtMost(runs - 1)]
            val p99 = sorted[(runs * 0.99).roundToInt().coerceAtMost(runs - 1)]
            val avg = latencies.average()
            val nativeMb = Debug.getNativeHeapAllocatedSize() / 1048576.0

            Log.i(
                TAG,
                "RESULT cfg=$label load_ms=${"%.1f".format(loadMs)} avg_ms=${"%.1f".format(avg)} " +
                    "p50_ms=${"%.1f".format(p50)} p90_ms=${"%.1f".format(p90)} p99_ms=${"%.1f".format(p99)} " +
                    "ips=${"%.2f".format(1000.0 / avg)} native_heap_mb=${"%.1f".format(nativeMb)}"
            )

            inputTensor.close()
            session.close()
            opts.close()
            p50
        } catch (e: Throwable) {
            Log.e(TAG, "CONFIG_FAILED cfg=$label err=${e.message}")
            null
        }
    }

    private fun loadFloatBin(file: File, count: Int): FloatArray {
        val bytes = FileInputStream(file).use { it.readBytes() }
        require(bytes.size == count * 4) { "Expected ${count * 4} bytes, got ${bytes.size}" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(count)
        buf.get(out)
        return out
    }

    private fun flatten2D(value: Any?): FloatArray {
        return when (value) {
            is Array<*> -> (value[0] as FloatArray)
            is FloatArray -> value
            else -> error("Unexpected tensor type: ${value?.javaClass}")
        }
    }

    private fun dumpFloatArray(file: File, arr: FloatArray) {
        val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        arr.forEach { bb.putFloat(it) }
        FileOutputStream(file).use { it.write(bb.array()) }
    }
}

```

## 5. PC 端一键总控脚本（`run_phone_bench.py`）

将以下脚本保存为 `C:\Users\chx27\Desktop\pictag\bench_arcana\run_phone_bench.py`。每次想测新模型（包括后续的 `Arcana-Matto v2` 或 `Arcana-Fortuna`），在电脑上执行这一条脚本即可自动跑完全流程。

```
#!/usr/bin/env python3
"""
PC 端一键控制小米真机实测 Arcana-Matto ONNX：
1. 生成严格对齐 Phase 4 的输入张量 sample_input.bin 并跑 PC 端基准
2. 通过 ADB 推送模型与输入张量到手机 App 私有目录
3. 调用 gradlew connectedDebugAndroidTest 在真机跑扫参 + 100 张温控压测
4. 采集手机温度、PSS 内存、logcat 延迟报告
5. 拉回手机推理输出，计算 ARM64 vs PC (x86) 余弦相似度与 Top-15 Tag 抽检
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image


def run_cmd(cmd: list[str], cwd: Path | None = None, check: bool = True) -> subprocess.CompletedProcess:
    print(f"[CMD] {' '.join(cmd)}")
    return subprocess.run(cmd, cwd=str(cwd) if cwd else None, text=True, capture_output=True, check=check)


def pad_resize_rgb(img: Image.Image, size: int = 448) -> Image.Image:
    w, h = img.size
    m = max(w, h)
    canvas = Image.new("RGB", (m, m), (255, 255, 255))
    canvas.paste(img, ((m - w) // 2, (m - h) // 2))
    return canvas.resize((size, size), Image.BICUBIC)


def preprocess_image(img_path: Path) -> np.ndarray:
    with Image.open(img_path) as im:
        im = pad_resize_rgb(im.convert("RGB"), 448)
    arr = np.asarray(im, dtype=np.uint8)
    # BGR + NCHW + [-1, 1]
    bgr = np.ascontiguousarray(arr[:, :, ::-1].transpose(2, 0, 1))
    x = (bgr.astype(np.float32) / 127.5) - 1.0
    return x[None, ...]  # [1, 3, 448, 448]


def get_battery_temp_c() -> float | None:
    res = run_cmd(["adb", "shell", "dumpsys", "battery"], check=False)
    for line in res.stdout.splitlines():
        if "temperature:" in line:
            try:
                return int(line.split(":")[-1].strip()) / 10.0
            except ValueError:
                return None
    return None


def cos_sim(a: np.ndarray, b: np.ndarray) -> float:
    a = a.reshape(-1).astype(np.float64)
    b = b.reshape(-1).astype(np.float64)
    denom = (np.linalg.norm(a) * np.linalg.norm(b)) + 1e-12
    return float(np.dot(a, b) / denom)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--android-proj", default=r"C:\PicTagWorkspace\PicTagAndroid", help="PicTagAndroid 工程根目录")
    ap.add_argument("--app-id", default="com.pictag.app", help="Android applicationId（请按 build.gradle 实际值修改）")
    ap.add_argument("--test-class", default="com.pictag.bench.ArcanaMobileBenchTest", help="测试类全名")
    ap.add_argument("--model", required=True, help="student_v3_2_2_q8.onnx 路径")
    ap.add_argument("--image", required=True, help="测试样图路径")
    ap.add_argument("--taxonomy", default="", help="可选 taxonomy.json 路径，用于打印 Top-15 标签")
    ap.add_argument("--skip-push-model", action="store_true", help="手机上已有同名模型时跳过推送")
    args = ap.parse_args()

    model_path = Path(args.model).resolve()
    img_path = Path(args.image).resolve()
    proj_dir = Path(args.android_proj).resolve()
    work_dir = model_path.parent / "_bench_tmp"
    work_dir.mkdir(exist_ok=True)

    # 0. 检查 ADB 连接
    dev_out = run_cmd(["adb", "devices"]).stdout
    lines = [l for l in dev_out.splitlines()[1:] if l.strip().endswith("\tdevice")]
    if not lines:
        sys.exit("未检测到已授权的 ADB 设备，请检查 USB 连接与小米 USB 调试授权。")
    print(f"[ADB] 已连接设备: {lines[0]}")

    # 1. 预处理并生成 PC 参考输出
    x = preprocess_image(img_path)
    in_bin = work_dir / "sample_input.bin"
    x.astype("<f4").tofile(in_bin)

    sess = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
    t0 = time.perf_counter()
    pc_ld, pc_sem, pc_vis = sess.run(["logits_d", "emb_sem", "emb_vis"], {"input": x})
    pc_ms = (time.perf_counter() - t0) * 1000.0
    print(f"[PC_REF] PC 单图推理耗时={pc_ms:.1f} ms | logits_d={pc_ld.shape} emb_sem={pc_sem.shape} emb_vis={pc_vis.shape}")

    # 2. 推送到手机 App 外部私有目录
    phone_dir = f"/sdcard/Android/data/{args.app_id}/files/arcana_bench"
    run_cmd(["adb", "shell", "mkdir", "-p", phone_dir])
    if not args.skip_push_model:
        print("[ADB] 正在推送模型（约 132 MB）...")
        run_cmd(["adb", "push", str(model_path), f"{phone_dir}/student_v3_2_2_q8.onnx"])
    run_cmd(["adb", "push", str(in_bin), f"{phone_dir}/sample_input.bin"])

    # 3. 清空旧 logcat，记录起始温度，触发真机测试
    run_cmd(["adb", "logcat", "-c"])
    temp_before = get_battery_temp_c()
    print(f"[THERMAL] 压测前电池温度: {temp_before} °C")

    gradle_cmd = [
        str(proj_dir / "gradlew.bat"),
        ":app:connectedDebugAndroidTest",
        f"-Pandroid.testInstrumentationRunnerArguments.class={args.test_class}",
    ]
    print("[GRADLE] 正在真机执行基准与 100 张温控压测（约 1–3 分钟）...")
    t_run0 = time.perf_counter()
    proc = run_cmd(gradle_cmd, cwd=proj_dir, check=False)
    print(f"[GRADLE] 执行结束，总耗时 {time.perf_counter() - t_run0:.1f}s，returncode={proc.returncode}")
    if proc.returncode != 0:
        print(proc.stdout[-1500:])
        print(proc.stderr[-1500:])
        sys.exit("真机测试未通过，请检查上方 Gradle/Instrumentation 日志。")

    temp_after = get_battery_temp_c()
    print(f"[THERMAL] 压测后电池温度: {temp_after} °C（温升: {None if (temp_before is None or temp_after is None) else round(temp_after - temp_before, 1)} °C）")

    # 4. 导出 logcat 里的 ARCANA_BENCH 报告
    log_res = run_cmd(["adb", "logcat", "-d", "-s", "ARCANA_BENCH:I", "ARCANA_BENCH:E"])
    print("\n================ 真机实测日志 ================")
    print(log_res.stdout)

    # 5. 拉回手机输出并与 PC 做数值一致性校验
    for name in ("phone_logits_d.bin", "phone_emb_sem.bin", "phone_emb_vis.bin"):
        run_cmd(["adb", "pull", f"{phone_dir}/{name}", str(work_dir / name)])

    ph_ld = np.fromfile(work_dir / "phone_logits_d.bin", dtype="<f4")
    ph_sem = np.fromfile(work_dir / "phone_emb_sem.bin", dtype="<f4")
    ph_vis = np.fromfile(work_dir / "phone_emb_vis.bin", dtype="<f4")

    c_ld = cos_sim(pc_ld, ph_ld)
    c_sem = cos_sim(pc_sem, ph_sem)
    c_vis = cos_sim(pc_vis, ph_vis)
    max_abs = float(np.max(np.abs(pc_ld.reshape(-1) - ph_ld)))

    print("================ ARM64 vs PC 数值一致性 ================")
    print(f"logits_d cos = {c_ld:.6f} | max_abs_diff = {max_abs:.6f}")
    print(f"emb_sem  cos = {c_sem:.6f}")
    print(f"emb_vis  cos = {c_vis:.6f}")
    print(f"NaN 检查     = logits:{np.isnan(ph_ld).any()} sem:{np.isnan(ph_sem).any()} vis:{np.isnan(ph_vis).any()}")

    # 6. 可选：打印 Top-15 预测标签肉眼核验
    if args.taxonomy and Path(args.taxonomy).exists():
        tax = json.loads(Path(args.taxonomy).read_text(encoding="utf-8"))
        idx_to_name = {int(t["idx"]): t["name"] for t in tax["tags"]}
        probs = 1.0 / (1.0 + np.exp(-ph_ld))
        top_idx = np.argsort(-probs)[:15]
        print("\n================ 手机端 Top-15 标签抽检 ================")
        for idx in top_idx:
            print(f"  {idx_to_name.get(int(idx), idx):32s}  {probs[idx]:.4f}")


if __name__ == "__main__":
    main()

```

### 运行命令示例（Windows PowerShell）

```
python C:\Users\chx27\Desktop\pictag\bench_arcana\run_phone_bench.py `
  --android-proj C:\PicTagWorkspace\PicTagAndroid `
  --app-id com.pictag.app `
  --model C:\Users\chx27\Desktop\pictag\bench_arcana\student_v3_2_2_q8.onnx `
  --image C:\Users\chx27\Desktop\pictag\bench_arcana\sample_images\test01.jpg `
  --taxonomy C:\Users\chx27\Desktop\pictag\bench_arcana\taxonomy.json

```

> 提示：请先把 `--app-id` 替换为 `PicTagAndroid/app/build.gradle.kts` 中实际的 `applicationId`；后续复测时加上 `--skip-push-model` 可跳过 132 MB 推送。

## 6. 端侧上线验收标准（Go / No-Go 门禁）

| 验收维度 | 指标项 | 合格线（可上线） | 预警线（需调优或降级） | 
| ----- | ----- | ----- | ----- | 
| 延迟表现 | 最优配置单图 P50 延迟 | `<= 450 ms/img`（中高端骁龙/天玑） | `> 700 ms/img`（需确认是否误用过多线程或未开 XNNPACK） | 
| 冷启动 | Session 创建耗时 | `<= 2,500 ms` | `> 4,500 ms`（建议启用 ORT 图缓存 `setOptimizedModelFilePath`） | 
| 内存占用 | Native Heap 峰值增量 | `<= 420 MB` | `> 600 MB`（存在 OOM 风险，需检查 `arena` 内存策略） | 
| 温控稳定性 | 100 张连扫末段 vs 首段延迟增幅 | 衰减 `<= 25%`，温升 `<= 6 °C` | 衰减 `> 40%`（后台批量扫描需加每张 `50–100 ms` 间隔冷却） | 
| 跨架构精度 | ARM64 vs PC Q8 余弦相似度 | `logits_d / emb_sem / emb_vis >= 0.9995` 且 0 NaN | `< 0.999` 或出现 NaN（立即排查 XNNPACK 算子兼容性，退回纯 CPU） | 

## 7. 小米真机 & ORT 常见排雷清单

1. **为什么不优先开 NNAPI？**
   `student_v3_2_2_q8.onnx` 使用了 Per-Channel 动态量化（`DynamicQuantizeLinear` + `MatMulInteger`）。Android NNAPI 对动态量化支持碎片化严重，经常在图切分后频繁做 CPU↔NPU 拷贝，反而比纯 **CPU 4 线程 / XNNPACK 4 线程** 慢 2–3 倍。因此本方案直接重点测 `CPU 2/4/6T` 与 `XNNPACK 4T`。

2. **线程数并不是越多越好**
   手机是大中小核异构架构（例如 1+3+4）。开到 8 线程容易把计算分到低频小核上拖慢整体屏障同步，实测通常是 **4 线程**（刚好占满大核 + 中核）P50 最稳、发热最低。

3. **HyperOS 安装测试包被拦截**
   若 Gradle 报错 `INSTALL_FAILED_USER_RESTRICTED`，进小米手机 **开发者选项 → 开启「USB 调试（安全设置）」** 并关闭 **「监控 ADB 安装应用」**，重新插拔即可。

4. **想跳过 Gradle、纯命令行极速测延迟（备选）**
   如果只想花 10 秒看纯引擎延迟而不测数值对齐，也可从 ONNX Runtime 官方 Release 下载预编译 `onnxruntime_perf_test`（`android-arm64-v8a`），直接 `adb push` 到 `/data/local/tmp/` 后运行：

   ```
   adb shell chmod +x /data/local/tmp/onnxruntime_perf_test
   adb shell /data/local/tmp/onnxruntime_perf_test -m times -r 30 -x 4 -o 99 /data/local/tmp/student_v3_2_2_q8.onnx
   
   ```

   但日常迭代仍强烈推荐上面的 `ArcanaMobileBenchTest` + `run_phone_bench.py`，因为它直接测的是你 App 里实际打包的 ORT 1.23.2 和真实图像张量。