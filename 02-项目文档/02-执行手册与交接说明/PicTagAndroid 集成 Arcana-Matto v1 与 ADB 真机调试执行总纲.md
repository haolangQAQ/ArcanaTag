# PicTagAndroid 新 AI 接手指令：集成 Arcana-Matto v1、按模型调整表瘦身并 ADB 真机调试

> **给接手 AI 的执行总纲**：你正在接手 Windows 本地的 Android 工程 `C:\PicTagWorkspace\PicTagAndroid`。你的任务是严格按照用户提供的《工作簿1.xlsx（主要模型）》调整表，把新蒸馏完成的 **`Arcana-Matto v1`（`student_v3_2_2_q8.onnx`，131.83 MB）** 集成进最新 APK，清理被替代的旧模型并修通所有 Kotlin 代码引用，然后通过 `adb` 安装到小米真机完成启动、打标、搜图、内存与耗时调试。
> **请逐条按顺序执行，不要跳步、不要凭空猜测文件名或维度、不要擅自改动本文档标明“本期不动”的模块。**

## 0. 必须遵守的 6 条防呆铁律

1. **先备份、先只读盘点，再动手改代码**：动手前必须先在 `C:\PicTagWorkspace\PicTagAndroid` 跑 `git status` 并新建分支或提交备份点。**绝对禁止修改或删除 `D:\PicTagArchive\PicTagAndroid`**（归档备份目录）。
2. **预处理严禁写错**：`student_v3_2_2_q8.onnx` 的输入必须是 **白底 `(255,255,255)` 居中补齐正方形 → 缩放到 `448×448` → 通道顺序 BGR（不是 RGB！）→ NCHW → `(x / 127.5f) - 1.0f`**。写错通道或归一化会导致标签全乱。
3. **严禁启用 Android NNAPI**：本模型采用 Per-Channel 动态量化（`DynamicQuantizeLinear` + `MatMulInteger`），在手机端开 NNAPI 会频繁回退 CPU 拖慢速度或报错。ONNX Runtime 必须固定走 **CPU 4 线程**（或尝试 **XNNPACK 4 线程**，失败自动回退 CPU）。
4. **严禁不同维度的向量直接算点积**：新模型 `emb_sem` 为 **768 维**（FG-CLIP2-Base），`emb_vis` 为 **1024 维**（DINOv2-Large）。旧数据库里可能残留 384 维或 512 维向量，旧 `semantic_text_q8.onnx` 也可能是 512 维——**所有向量点积前必须做长度相等校验**，维度不匹配时优雅跳过或触发重建索引，严禁崩溃。
5. **合规文件同步更新**：按《工作簿1.xlsx》要求，在 `README` / `Model Card` / `THIRD_PARTY_LICENSES.md` 中保留学生底座（`SmilingWolf/wd-convnext-tagger-v3`）与数据集（Danbooru 词表）的版权声明与 Apache-2.0 许可说明，并注明“基于 `wd-convnext-tagger-v3` 底座、使用多教师蒸馏”。
6. **遇错不盲猜**：编译或运行报错时，先读完整堆栈（Gradle 报错或 `adb logcat` 的 `AndroidRuntime:E` / `onnxruntime` 日志），定位到具体文件与行号再改；同一个错连续修 2 次未解决时立刻停手，把完整日志原文发给用户。

## 1. 工程路径与待集成文件检查

- **Android 工程目录**：`C:\PicTagWorkspace\PicTagAndroid`
- **目标架构与运行时**：Android `arm64-v8a`，Room v11（SQLCipher 4.6.1），ONNX Runtime `1.23.2`
- **真机环境**：小米手机（HyperOS / MIUI），USB 连接电脑通过 `adb` 调试
- **必需的外部输入文件**（先在 `C:\Users\chx27\Desktop\pictag\`、`C:\Users\chx27\Desktop\`、`C:\Users\chx27\Downloads\` 查找；找不到立刻询问用户路径，严禁造假文件）：
  1. `student_v3_2_2_q8.onnx`（必须约 **131.83 MB / 138,234,745 字节**，`Arcana-Matto v1`）
  2. `taxonomy.json`（22,000 类 Danbooru 词表，对应 `logits_d` 下标 `0..21999`）
  3. `model_io_contract.json`（I/O 契约核对文件）
- **可选的外部替换文件**（如果本地已有就一起替换，没有就按第 2 节降级方案处理，不要卡死流程）：
  - `marqo_nsfw_384_q8.onnx`（用于 1 个模型同时替代 `nsfw_mobilenet_v2.onnx` + `nudenet_640m_q8.onnx`）
  - `fg_clip2_text_q8.onnx`（768 维文本编码器，用于替代 512 维 `semantic_text_q8.onnx`）
  - `jtp3_vocab.json`（8,886 类 JTP-3 词表，对应 `logits_j`）

## 2. App 内模型栈调整总表（严格对照《工作簿1.xlsx》）

请严格按以下逐行指令操作 `app\src\main\assets\models\` 及对应 Kotlin 代码（整包预计从旧栈大幅瘦身并清空 GPL/AGPL）：

| 所属模块 | 原模型文件（原体积） | 本次执行动作 | 替代文件 / 精确代码改造要求 |
| :--- | :--- | :--- | :--- |
| 核心打标与美学 | `student_pro_q8.onnx`（117.78 MB） | **删除并替换** | 替换为 **`student_v3_2_2_q8.onnx`**（131.83 MB）；更新 `AutoTagger.kt` 及词表为 22,000 类 `taxonomy.json`，改为解析 6 个输出张量；更新 `THIRD_PARTY_LICENSES.md` 声明 |
| 高精度补标 | `camie_v2_pruned_q8q4.onnx`（105.56 MB，GPL-3.0） | **彻底删除** | 已由 `student_v3_2_2_q8.onnx`（多教师融合 `pixai + wd-eva02-2026 + kagami-24k + haruka`）替代；删除级联补标加载代码与多余开关，避免找不到文件闪退 |
| R18 / 安全检测 | `nsfw_mobilenet_v2.onnx`（9.84 MB）+ `nudenet_640m_q8.onnx`（25.00 MB） | **二合一替换为 `marqo_nsfw_384_q8.onnx`** | **若本地已有 `marqo_nsfw_384_q8.onnx`**：删除上述两个旧模型，统一接入 `marqo_nsfw_384_q8.onnx`（384×384）。**若本地尚无该文件**：先删除 `nudenet_640m_q8.onnx` 并清理其调用，暂留 `nsfw_mobilenet_v2.onnx` 兜底并在报告中标注待替换 |
| 画面结构分析（文字） | `c2_text_det_q8.onnx`（11.82 MB） | **本期保留不动** | 表格标注“可选换成 `ppocrv4/v5_mobile_det.onnx`”，本期不强求替换，保持现有调用 |
| 画面结构分析（人脸/头部） | `c4_anime_face_q8.onnx`（5.29 MB）与 `anime_head_yv11s_q8.onnx`（9.35 MB，MIT） | **切换启用 `anime_head_yv11s_q8.onnx` 并删除 `c4_anime_face_q8.onnx`** | 按表格优化方向：将 `AutoTagger.kt` 中的 `ASSET_C4` 切到 `assets/models/` 里现成的 `anime_head_yv11s_q8.onnx`（640×640，MIT 合规），先核对原 `model_io_contract.json` 的输出解析逻辑确保人脸框正常，再删除 `c4_anime_face_q8.onnx` |
| 语义搜图（图像侧） | `semantic_vision_q8.onnx`（83.78 MB） | **彻底删除** | 已由 `student_v3_2_2_q8.onnx` 直接输出的 `emb_sem`（768 维，FG-CLIP2-Base 蒸馏）替代；图像入库直接取主模型 `emb_sem`，不再单独跑视觉 CLIP |
| 语义搜图（文本侧） | `semantic_text_q8.onnx`（93.02 MB） | **替换为 `fg_clip2_text_q8.onnx`** | **若本地已有 `fg_clip2_text_q8.onnx`**：替换模型与词表，文搜图维度从 512 改为 **768**。**若本地尚无该文件**：暂留原文件，但在文搜图处加维度保护（`textVec.size != imgVec.size` 时降级为标签搜索，严禁崩溃） |
| 视觉相似与聚类 | `dinov2_small_q8.onnx`（23.30 MB） | **彻底删除** | 已由 `student_v3_2_2_q8.onnx` 直接输出的 `emb_vis`（1024 维，DINOv2-Large 蒸馏）替代；以图找相似/聚类直接读取主模型 `emb_vis`（维度从旧 384 升为 **1024**） |
| 3D 空间视差 | `depth_anything_v2_small_q8.onnx`（26.02 MB） | **本期保留不动** | 表格中的双向视差 / `STEPS=16` / POM / 抠图+MI-GAN 属于独立渲染优化，本期先不动 `DepthEstimator.kt`，避免与核心模型替换耦合排错 |
| 图内日译中 | `translate/ja_zh_encoder_q8.onnx`（82.20 MB）& `ja_zh_decoder_q8.onnx`（88.58 MB） | **本期保留不动** | `MarianTranslator.kt` 保持不动（Qwen3 GGUF 属于后续迭代） |

## 3. 新主模型 `student_v3_2_2_q8.onnx` 精确 I/O 契约

以下代码与维度直接取自 Phase 4 正式导出的 `model_io_contract.json`，**逐字对齐，不可改动**：

| 方向 | 张量名 | 数据类型 | Shape | 端侧处理规范 |
| :--- | :--- | :--- | :--- | :--- |
| **Input** | `input` | `float32` | `[1, 3, 448, 448]` | 白色 `(255,255,255)` 居中补齐正方形 → `448×448` → **BGR** → NCHW → `(v / 127.5f) - 1.0f` |
| **Output 1** | `logits_d` | `float32` | `[1, 22000]` | Danbooru 主标签 Logits，先做 `sigmoid(x) = 1f / (1f + exp(-x))`，默认阈值 **`0.35f`** |
| **Output 2** | `logits_j` | `float32` | `[1, 8886]` | JTP-3 兽人/补充标签 Logits，需 `sigmoid`（如本地有 `jtp3_vocab.json` 则接入，否则可先不消费） |
| **Output 3** | `aes` | `float32` | `[1]` | 美学评分标量（直接取 float，无需 Sigmoid） |
| **Output 4** | `emb_sem` | `float32` | `[1, 768]` | 已 L2 归一化的 FG-CLIP2-Base 语义向量（单位向量） |
| **Output 5** | `emb_vis` | `float32` | `[1, 1024]` | 已 L2 归一化的 DINOv2-Large 视觉向量（单位向量） |
| **Output 6** | `sp_64` | `float32` | `[1, 64, 7, 7]` | 7×7×64 局部空间特征图（本期可先不落库） |

### Kotlin 预处理标准模板（直接复用，严禁改成 RGB）

```kotlin
fun padResize448(src: Bitmap): Bitmap {
    val w = src.width
    val h = src.height
    val m = maxOf(w, h)
    val square = Bitmap.createBitmap(m, m, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(square)
    canvas.drawColor(Color.WHITE)
    canvas.drawBitmap(src, (m - w) / 2f, (m - h) / 2f, null)
    val resized = Bitmap.createScaledBitmap(square, 448, 448, true)
    if (square != resized) square.recycle()
    return resized
}

fun bitmapToBgrNchwFloatArray(bmp448: Bitmap): FloatArray {
    val size = 448
    val area = size * size
    val pixels = IntArray(area)
    bmp448.getPixels(pixels, 0, size, 0, 0, size, size)
    val out = FloatArray(3 * area)
    for (i in 0 until area) {
        val p = pixels[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        out[i] = (b / 127.5f) - 1.0f          // Channel 0 = B
        out[area + i] = (g / 127.5f) - 1.0f   // Channel 1 = G
        out[2 * area + i] = (r / 127.5f) - 1.0f // Channel 2 = R
    }
    return out
}
```

### ORT SessionOptions 标准配置（严禁调用 `addNnapi()`）

```kotlin
val opts = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(4)
    setInterOpNumThreads(1)
    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    try {
        addXnnpack(mapOf("intra_op_num_threads" to "4"))
    } catch (_: Throwable) {
        // 回退默认 CPUExecutionProvider
    }
}
```

## 4. 傻瓜式分步执行剧本（Step 1 → Step 6）

### Step 1：只读盘点与备份（先不改任何文件）

```powershell
cd C:\PicTagWorkspace\PicTagAndroid
git status
# 1. 列出当前所有内置模型
Get-ChildItem -Recurse app\src\main\assets\models | Select-Object FullName, Length
# 2. 全局检索所有旧模型文件名、旧词表长度与旧向量维度
Select-String -Path "app\src\main\**\*.kt" -Pattern "student_pro|camie_v2|dinov2_small|semantic_vision|semantic_text|nudenet|nsfw_mobilenet|c4_anime_face|anime_head_yv11s|ASSET_C4|10866|3715|384|512"
```

同时打开 `app/build.gradle` 或 `app/build.gradle.kts`，记下：
- 真实的 `applicationId`（记作 `<APP_ID>`）
- 确认 `noCompress` 包含 `"onnx"`（防止 APK 压缩 `.onnx` 导致加载内存翻倍）

### Step 2：按第 2 节总表替换与清理 `assets/models/`

1. 复制 `student_v3_2_2_q8.onnx` 到 `app\src\main\assets\models\student_v3_2_2_q8.onnx`，核对字节数为 `138234745` 左右。
2. 先打印 `taxonomy.json` 前 30 行确认真实 JSON 字段（核心为 `tags` 数组，元素含 `idx` 和 `name`），再复制到原词表目录。
3. 删除已替代旧模型：`student_pro_q8.onnx`、`camie_v2_pruned_q8q4.onnx`、`semantic_vision_q8.onnx`、`dinov2_small_q8.onnx`、`nudenet_640m_q8.onnx`。
4. 按本地是否已有 `marqo_nsfw_384_q8.onnx`、`fg_clip2_text_q8.onnx` 执行第 2 节对应的替换或暂留策略。
5. 人脸/头部模型：先确认 `anime_head_yv11s_q8.onnx` 在 `assets/models/` 中存在且契约可读，待 Step 3 改完 `AutoTagger.kt` 的 `ASSET_C4` 后，删除 `c4_anime_face_q8.onnx`。

### Step 3：改造 Kotlin 代码并完成本地编译

逐条检查并修改以下 6 处：
1. **主推理器（`AutoTagger.kt` 等）**：切换模型名到 `student_v3_2_2_q8.onnx`，替换预处理为 BGR 448，一次前向按名称读取 `logits_d`、`logits_j`、`aes`、`emb_sem`、`emb_vis`，动态使用 `logits_d.size`（22,000）替代写死的旧长度 `10866`。在每次推理后打印一行验收日志：
   ```kotlin
   Log.i("ARCANA_APP", "infer_ok ms=$elapsedMs top5=$top5Tags aes=${"%.2f".format(aes)} semDim=${embSem.size} visDim=${embVis.size}")
   ```
2. **移除已删模型的初始化与推理调用**：
   - `camie_v2_pruned_q8q4.onnx` → 彻底移除级联补标调用。
   - `dinov2_small_q8.onnx` → 以图找相似/聚类直接复用主模型返回的 `emb_vis`（1024 维）。
   - `semantic_vision_q8.onnx` → 语义入库直接复用主模型返回的 `emb_sem`（768 维）。
   - `nudenet_640m_q8.onnx` → 若有 `marqo_nsfw_384_q8.onnx` 则统一走 Marqo；否则移除 NudeNet 调用，先由 `nsfw_mobilenet_v2.onnx` 兜底。
3. **切换头部检测**：将 `AutoTagger.kt` 的 `ASSET_C4` 切换到 `anime_head_yv11s_q8.onnx`（按项目原有 `model_io_contract.json` 对齐 640×640 输入与 YOLOv11 输出框解码）。
4. **维度安全防崩溃**：检查 Room / 向量索引读写处，凡是做余弦相似度或点积的地方必须加 `if (a.size != b.size) continue / return null`，避免旧库 384/512 维向量或旧 `semantic_text_q8.onnx` 引发 `IndexOutOfBoundsException`。
5. **更新许可声明**：更新 `THIRD_PARTY_LICENSES.md` / `README`，移除 GPL-3.0（Camie v2）与 AGPL-3.0（NudeNet）条目，补充 `SmilingWolf/wd-convnext-tagger-v3`（Apache-2.0）、Danbooru 词表与多教师蒸馏来源说明。
6. **编译验证**：
   ```powershell
   cd C:\PicTagWorkspace\PicTagAndroid
   .\gradlew.bat assembleDebug
   ```
   必须看到 `BUILD SUCCESSFUL` 才能进入 Step 4。

### Step 4：检查 APK 资产清单（防漏打模型或残留 GPL）

```powershell
$apk = "C:\PicTagWorkspace\PicTagAndroid\app\build\outputs\apk\debug\app-debug.apk"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($apk)
$zip.Entries | Where-Object { $_.FullName -like "assets/models/*" } | Select-Object FullName, Length, CompressedLength | Format-Table -AutoSize
$zip.Dispose()
```

**必须同时满足**：
- 存在 `assets/models/student_v3_2_2_q8.onnx`，且 `Length ≈ 138234745`、`Length == CompressedLength`（未压缩）。
- `student_pro_q8.onnx`、`camie_v2_pruned_q8q4.onnx`、`dinov2_small_q8.onnx`、`semantic_vision_q8.onnx`、`nudenet_640m_q8.onnx`、`c4_anime_face_q8.onnx` 均已不在列表中。

### Step 5：ADB 安装到小米真机并抓日志调试

```powershell
# 1. 确认手机在线（必须是 device，不能是 unauthorized）
adb devices

# 2. 安装 Debug APK
adb install -r -t "C:\PicTagWorkspace\PicTagAndroid\app\build\outputs\apk\debug\app-debug.apk"

# 3. 清空日志并启动 App（替换 <APP_ID>）
adb logcat -c
adb shell monkey -p <APP_ID> -c android.intent.category.LAUNCHER 1

# 4. 实时监控崩溃与推理日志
adb logcat -v time AndroidRuntime:E onnxruntime:W ARCANA_APP:I *:S
```

**小米真机常见报错处理**：
- `INSTALL_FAILED_USER_RESTRICTED` → 提醒用户在手机 **开发者选项** 开启 **「USB 调试（安全设置）」** 并关闭 **「监控 ADB 安装应用」**。
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE` → 手机上原装的是 Release 签名包，**严禁擅自卸载清空用户数据**，先询问用户是否卸载旧包或改打已签名 Release 包。

### Step 6：真机端到端验收与汇报

在手机上导入/扫描至少 5 张测试图片，核验以下 5 项并采集内存：

```powershell
adb shell dumpsys meminfo <APP_ID> | Select-String "TOTAL PSS|Native Heap"
```

验收完成后，严格按以下清单向用户汇报（严禁编造数字）：
1. **文件改动清单**：列出增/删/改的模型文件与 Kotlin 源码文件。
2. **APK 体积与资产核验**：贴出 Step 4 的 `assets/models/` 列表。
3. **真机实测数据**：
   - App 冷启动是否 0 崩溃；
   - 5 张图平均单图推理耗时（`ms`）与峰值 `Native Heap` / `TOTAL PSS`（`MB`）；
   - 至少 2 张测试图的 `top5` 标签与美学分 `aes`（确认标签语义准确、无 BGR/RGB 错乱）；
   - `emb_vis`（1024 维）以图找相似、`emb_sem`（768 维）维度保护与 `anime_head_yv11s_q8.onnx` 人脸检测是否均正常。
4. **未就绪的外部文件提醒**：如本次本地缺少 `marqo_nsfw_384_q8.onnx`、`fg_clip2_text_q8.onnx` 或 `jtp3_vocab.json`，明确说明当前已做的安全兜底方式。
