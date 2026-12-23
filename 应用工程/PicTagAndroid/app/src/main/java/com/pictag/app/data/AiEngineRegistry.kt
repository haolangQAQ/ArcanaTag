package com.pictag.app.data

import android.content.Context

/**
 * 本地 AI 引擎注册表（Wave2）。
 *
 * 设计约束：
 * 1. **唯一事实来源**：设置页「本地 AI 引擎」面板、诊断页、打标/检索链路都从这里读，
 * 不允许再在业务代码里散落 `student_v3_2_2`、`P0/P1/P2/P3a` 这类内部代号；
 * 2. **命名对外用塔罗体系**：愚者（Matto 视觉）、魔术师（Mago 文本）、
 * 命运之轮（Fortuna 角色）、世界（Mondo 桌面旗舰）；
 * 3. **资产可缺失**：`assets` 为空或文件不存在时必须显式显示「未安装」，不能假装可用；
 * 4. **许可必须写清**：面板要能直接回答「这个包里有 GPL 吗」。
 */
enum class AiEngineRole(val label: String) {
    VISUAL("视觉引擎"),
    TEXT("文本引擎"),
    OCR("文字识别"),
    NSFW("内容安全"),
    FACE("人脸焦点"),
    DEPTH("景深"),
    TRANSLATE("漫画翻译"),
}

/**
 * 一个引擎需要的资产文件。
 *
 * [bytes] 用于面板展示体积，[sha256] 用于发布前核对（为空表示尚未登记）。
 */
data class EngineAsset(
    val assetPath: String,
    val bytes: Long,
    val sha256: String = "",
)

/**
 * 引擎描述。全部为不可变静态数据，可在 Compose 里直接渲染。
 */
data class AiEngine(
    val id: String,
    val tarotName: String,
    val displayName: String,
    val role: AiEngineRole,
    val version: String,
    val license: String,
    val inputSpec: String,
    val outputSpec: String,
    val assets: List<EngineAsset>,
    /** 是否允许用户在设置页切换（只有同角色、同向量空间的引擎才可切）。 */
    val selectable: Boolean = false,
    /** 该角色的默认引擎。 */
    val isDefault: Boolean = false,
    /** 已知限制 / 未验证项，面板原样展示，不允许藏起来。 */
    val limitations: List<String> = emptyList(),
) {
    val totalBytes: Long get() = assets.sumOf { it.bytes }

    val sizeLabel: String
        get() = if (totalBytes <= 0) "—" else String.format(java.util.Locale.US, "%.1f MB", totalBytes / 1048576.0)
}

/**
 * Wave2 引擎清单。
 *
 * 资产哈希与 `docs/Wave2-模型契约扫描.md` 一致；未产出的资产在这里登记为空 assets，
 * 面板会显示「未安装（待补）」，不会因为缺失而崩溃。
 */
object AiEngineRegistry {

    // ── 视觉 ────────────────────────────────────────────────────────────────
    const val ID_MATTO_V1 = "matto_v1_v322_q8"
    const val ID_MATTO_V21 = "matto_v21_q8"
    const val ID_FORTUNA_V1 = "fortuna_v1_q8"

    /** 侧挂适配器文件名（与 [fortunaV1] 的第二个资产一致）。 */
    const val FORTUNA_SIDE_ADAPTER_FILE = "Arcana-Fortuna-v1-Adapter-Q8.onnx"

    // ── 文本 ────────────────────────────────────────────────────────────────
    const val ID_MAGO_V1 = "mago_v1_q8"

    // ── 其他角色 ────────────────────────────────────────────────────────────
    const val ID_PPOCR_V4 = "ppocr_v4"
    const val ID_COMIC_BUBBLE_DET = "comic_bubble_det_int8"
    const val ID_BABERU_OCR = "baberu_ocr_v12"
    const val ID_NSFW_CURRENT = "safety_s_68667681"
    const val ID_FACE_YV11S = "face_yv11s_q8"
    const val ID_DEPTH_V2 = "depth_v2_small_q8"
    const val ID_MANGA_GGUF = "manga_qwen3_gguf"

    val mattoV1 = AiEngine(
        id = ID_MATTO_V1,
        tarotName = "愚者",
        displayName = "Arcana-Matto（愚者 · 视觉主力）",
        role = AiEngineRole.VISUAL,
        version = "v1",
        license = "Apache-2.0（wd-convnext-tagger-v3 蒸馏学生）",
        inputSpec = "448×448 BGR，白底等比居中，[-1,1]",
        outputSpec = "logits_d 22000 / logits_j 8886 / aes 1 / emb_sem 768 / emb_vis 1024 / sp_64",
        assets = listOf(
            EngineAsset(
                // v1 与 Fortuna 共用同一份带中间层引出的图，避免重复打包 138 MB
                assetPath = "models/Arcana-Matto-v1-448-Q8.onnx",
                bytes = 138235070L,
                sha256 = "478a2c0d0c746bdce18a40c17795dff8d46acc54b1e37fad96c28170236289c8",
            ),
        ),
        selectable = true,
        isDefault = true,
    )

    val mattoV21 = AiEngine(
        id = ID_MATTO_V21,
        tarotName = "愚者",
        displayName = "Arcana-Matto Lite（愚者 · 轻量快速）",
        role = AiEngineRole.VISUAL,
        version = "v2.1",
        license = "Apache-2.0",
        inputSpec = "384×384 BGR，白底等比居中，[-1,1]",
        outputSpec = "logits_d 22000 / logits_j 8886 / aes 1 / emb_sem 768 / emb_vis 1024 / sp_64",
        assets = listOf(
            EngineAsset(
                assetPath = "models/Arcana-Matto-Lite-v2.1-384-Q8.onnx",
                bytes = 32_192_094L,
                sha256 = "b7cd8b1965bf49bebed2cd5fb7cd18897d09e81f35fec33afb373c51fa817838",
            ),
        ),
        selectable = true,
        limitations = listOf(
            "同协议 F1 尚未追上 Arcana-Matto 标准版（0.30362 vs 0.63386），仅供低内存/极速场景手动切换",
            "输入 384×384，与标准档的 448×448 不同，切换后语义/视觉向量需重算",
        ),
    )

    /**
     * 命运之轮（Arcana-Fortuna）：Arcana-Matto 主干 + 14 MB Ladder Side-Adapter。
     *
     * 主干比标准档多暴露 4 个中间输出（s2 256×56×56 / s3 512×28×28 / s4 1024×14×14 / pooled 1024），
     * 侧挂适配器吃这 4 个张量，产出 `sp_14` 局部空间特征 + 角色/画风/构图三个 128-d 解耦向量。
     */
    val fortunaV1 = AiEngine(
        id = ID_FORTUNA_V1,
        tarotName = "命运之轮",
        displayName = "Arcana-Fortuna（命运之轮 · 解耦视觉适配）",
        role = AiEngineRole.VISUAL,
        version = "v1",
        license = "Apache-2.0（Arcana-Matto 主干 + Ladder Side-Adapter）",
        inputSpec = "448×448 BGR，白底等比居中，[-1,1]（与标准档同一套预处理）",
        outputSpec = "主干 10 输出（含 s2/s3/s4/pooled 中间张量）+ 侧挂 sp_14 64×14×14 / " +
            "emb_char 128 / emb_style 128 / emb_comp 128（均 L2 归一，sp_14 未归一）",
        assets = listOf(
            EngineAsset(
                assetPath = "models/Arcana-Matto-v1-448-Q8.onnx",
                bytes = 138_235_070L,
                sha256 = "478a2c0d0c746bdce18a40c17795dff8d46acc54b1e37fad96c28170236289c8",
            ),
            EngineAsset(
                assetPath = "models/Arcana-Fortuna-v1-Adapter-Q8.onnx",
                bytes = 13_990_158L,
                sha256 = "8eb6cb09a117093d7a8ab290b5843c1fea1e336aba9ed426ae81958941c6ac1b",
            ),
        ),
        selectable = true,
        limitations = listOf(
            "标签/语义向量与标准档同源，切换只为拿到 4 个中间张量与三维解耦向量，不提升标签精度",
            "侧挂适配器只支持 448 档；极速档（v2.1 384）不暴露 s2/s3/s4/pooled，门控会自动跳过",
            "OC 白化矩阵（W_char 32 KB）与图文融合头未接入，角色/构图向量当前只做诊断输出",
            "hotfix.16：侧挂输出暂无标签/分级/检索消费者，计算热路径已暂停，资产保留",
        ),
    )

    val magoV1 = AiEngine(
        id = ID_MAGO_V1,
        tarotName = "魔术师",
        displayName = "Arcana-Mago（魔术师 · 离线文本检索）",
        role = AiEngineRole.TEXT,
        version = "v1",
        license = "MIT（intfloat/multilingual-e5-small 学生）+ Apache-2.0（fg-clip2-base 教师）",
        inputSpec = "input_ids / attention_mask int64，T ≤ 64",
        outputSpec = "emb_sem 768（已 L2 归一，与图像 emb_sem 同空间）",
        assets = listOf(
            EngineAsset(
                assetPath = "models/Arcana-Mago-v1-Q8.onnx",
                bytes = 37_994_454L,
                sha256 = "038375cd97804a60ac2d543ba552ca3e14eeacfafe725bee396d5fa238ae72d4",
            ),
            EngineAsset(assetPath = "models/tokenizer.json", bytes = 2_837_126L),
            EngineAsset(assetPath = "models/mago_top8k_emb.bin", bytes = 6_176_012L),
            EngineAsset(assetPath = "models/mago_top8k_tags.txt", bytes = 102_358L),
        ),
        selectable = false,
        isDefault = true,
        limitations = listOf(
            "语料为英文 Danbooru 标签及其组合；上游 corpus_stats 明确 multilingual_claim = NOT CLAIMED",
            "中文/日文自然语言检索为实验性，未跑 cross-modal R@10",
        ),
    )

    val comicBubbleDet = AiEngine(
        id = ID_COMIC_BUBBLE_DET,
        tarotName = "—",
        displayName = "Comic Text & Bubble Detector · 漫画气泡与文字区域检测",
        role = AiEngineRole.OCR,
        version = "rt-detr-v2-int8",
        license = "Apache-2.0（ogkalu/comic-text-and-bubble-detector）",
        inputSpec = "640×640 RGB",
        outputSpec = "bubble / text_bubble / text_free",
        assets = listOf(EngineAsset(assetPath = "models/comic_bubble_det_int8.onnx", bytes = 11_100_000L)),
        isDefault = true,
    )

    val baberuOcr = AiEngine(
        id = ID_BABERU_OCR,
        tarotName = "—",
        displayName = "Baberu OCR · 离线日/英/中漫画文字识别",
        role = AiEngineRole.OCR,
        version = "v1.2",
        license = "Apache-2.0（genshiai-daichi/baberu-ocr）",
        inputSpec = "224×224 RGB",
        outputSpec = "日/英/中多语漫画文本",
        assets = listOf(
            EngineAsset(assetPath = "models/baberu_ocr/vision_int4.onnx", bytes = 5_220_000L),
            EngineAsset(assetPath = "models/baberu_ocr/decoder_prefill_int8.onnx", bytes = 3_510_000L),
            EngineAsset(assetPath = "models/baberu_ocr/decoder_step_int8.onnx", bytes = 3_470_000L),
            EngineAsset(assetPath = "models/baberu_ocr/vocab.json", bytes = 130_000L),
        ),
        isDefault = true,
    )

    val ppocrV4 = AiEngine(
        id = ID_PPOCR_V4,
        tarotName = "—",
        displayName = "PP-OCRv4 · 通用文字识别（已由 Comic Bubble + Baberu OCR 替代）",
        role = AiEngineRole.OCR,
        version = "v4",
        license = "Apache-2.0（PaddleOCR / RapidOCR）",
        inputSpec = "det 动态 NCHW / rec 动态高×宽 / cls 动态 NCHW",
        outputSpec = "det sigmoid 概率图 / rec softmax 6625 类 CTC / cls 2 类",
        assets = listOf(
            EngineAsset(assetPath = "models/ocr/det_infer.onnx", bytes = 4_745_517L),
            EngineAsset(assetPath = "models/ocr/rec_infer.onnx", bytes = 10_857_958L),
            EngineAsset(assetPath = "models/ocr/cls_infer.onnx", bytes = 585_532L),
            EngineAsset(assetPath = "models/ocr/ppocr_keys_v1.txt", bytes = 26_250L),
        ),
        isDefault = false,
        limitations = listOf(
            "日文竖排评测 0 框（end_to_end_pass = false），竖排依赖专用链路",
            "中文横排 / 描边漫画字 / 大图 字符召回均为 1.0",
        ),
    )

    val nsfwCurrent = AiEngine(
        id = ID_NSFW_CURRENT,
        tarotName = "—",
        displayName = "离线分流识别 · 全年龄 / R18",
        role = AiEngineRole.NSFW,
        version = "13",
        license = "MIT / Apache-2.0",
        inputSpec = "分流与通用识别 224，Viddexa 380，画风与插画分级 384，WD 动作与分级 448",
        outputSpec = "区分暗示与露骨内容，按画面类型复核全年龄或 R18，另提供动作、道具及场景标签",
        assets = listOf(
            EngineAsset("models/image-safety-classifier-s.onnx", 23_701_765L,
                "fef443ed68ae25ed693b6fef9e456071692ed3963cff4168acb39c3de6f017e7"),
            EngineAsset("models/anime-rating-mobilenetv3.onnx", 16_827_558L,
                "76e5c44704421e2b6431a2dbb395f8943e205e59f415a5614b16f0601b55544d"),
            EngineAsset("models/anime-rating-caformer-s36.onnx", 149_582_900L,
                "020d981e27abb1f62c3d987626633e1268a5b0bb8c0ca185bbc9f078a9dc7f60"),
            EngineAsset("models/viddexa-nsfw-mini.onnx", 70_176_784L,
                "a7414414111eef3441137a310c0fc6ea82aa4183e7b15543fe3abb91bc0dd9f0"),
            EngineAsset("models/wd-convnext-tagger-v3-quint8.onnx", 111_103_266L,
                "1de64bf089c186a342a27c7a48c17390e5bed0bc4aed8ae0450f356c6af05bca"),
            EngineAsset("models/wd-convnext-v3-tags.csv", 308_468L,
                "298633d94d0031d2081c0893f29c82eab7f0df00b08483ba8f29d1e979441217"),
            EngineAsset("models/anime-real-resnet18-w8.onnx", 11_224_246L,
                "abc950f1bcdec120635bfbc1a2acb78f96a6d223af6ae7cd4e3a96a4e1f54da6"),
            EngineAsset("models/anime-classification-mobilenetv3.onnx", 16_836_527L,
                "ea8f4497b0e3ee86f43b6a6fd38884e25f960979a1debb5c4e1ee6a22e80d111"),
            EngineAsset("models/marqo_nsfw_384_q8.onnx", 6_823_013L,
                "916f610fd7f706f85669f020a2e2e2f22b1b14c86b23c544dadeb14be26ad850"),
        ),
        isDefault = true,
        limitations = listOf("画风和遮挡会影响自动分级，可手动更正"),
    )

    val faceYv11s = AiEngine(
        id = ID_FACE_YV11S,
        tarotName = "—",
        displayName = "人脸焦点 · 已移除（AGPL）",
        role = AiEngineRole.FACE,
        version = "v11s（已下架）",
        license = "AGPL-3.0（Ultralytics）—— 已从 assets 移除并归档到 _archive/agpl-models/",
        inputSpec = "—（不再加载）",
        outputSpec = "—（不再推理）",
        // 空资产：面板显示「未安装」，且不会被任何链路加载。
        assets = emptyList(),
        isDefault = true,
        limitations = listOf(
            "为零 GPL/AGPL 合规，模型已移出 APK；人脸焦点恒为空结果，裁剪走默认居中",
            "恢复需法务复核 + 补齐 YOLOv11 解码，仅放回文件不会生效",
        ),
    )

    val depthV2 = AiEngine(
        id = ID_DEPTH_V2,
        tarotName = "—",
        displayName = "Depth Anything V2 Small · 3D 景深视差估计",
        role = AiEngineRole.DEPTH,
        version = "v2-small",
        license = "Apache-2.0",
        inputSpec = "动态 NCHW（14 的倍数对齐）",
        outputSpec = "predicted_depth 单通道",
        assets = listOf(EngineAsset(assetPath = "models/depth_anything_v2_small_q8.onnx", bytes = 27_285_044L)),
        isDefault = true,
    )

    /**
     * Qwen3 漫画翻译（MIT）。模型不进 APK，放 App 私有外部目录，
     * 体积字段用 0 表示「不占包体」，安装状态由 [MangaGgufTranslator] 探测。
     */
    val mangaGguf = AiEngine(
        id = ID_MANGA_GGUF,
        tarotName = "—",
        displayName = "Qwen3 Manga Translate · 离线漫画翻译（0.6B）",
        role = AiEngineRole.TRANSLATE,
        version = "qwen3-0.6b/1.7b q4_k_m",
        license = "Apache-2.0 / MIT（llama.cpp Android 封装 dev.ffmpegkit-maintained:llama-android 0.1.1）",
        inputSpec = "chat-v1 模板：system + 画面标签/前文/当前台词，thinking 关闭，max_new_tokens 96",
        outputSpec = "简体中文译文（stop: <|im_end|> / <|endoftext|>）",
        assets = emptyList(),
        isDefault = true,
        limitations = listOf(
            "完整版含 0.6B，基础版可在关于页导入，1.7B 可放入 files/models/",
            "未安装或推理失败时自动回落备选离线翻译链路",
        ),
    )

    fun all(): List<AiEngine> = listOf(
        mattoV1,
        mattoV21,
        fortunaV1,
        magoV1,
        comicBubbleDet,
        baberuOcr,
        ppocrV4,
        nsfwCurrent,
        faceYv11s,
        depthV2,
        mangaGguf,
    )

    fun byId(id: String?): AiEngine? = all().firstOrNull { it.id == id }

    fun forRole(role: AiEngineRole): List<AiEngine> = all().filter { it.role == role }

    fun defaultOf(role: AiEngineRole): AiEngine? =
        forRole(role).firstOrNull { it.isDefault } ?: forRole(role).firstOrNull()

    /** 该角色的可选档位（面板只在多于一个时显示切换器）。 */
    fun selectableOf(role: AiEngineRole): List<AiEngine> = forRole(role).filter { it.selectable }

    /**
     * 解析用户选择：未设置、或指向不存在/未安装的引擎时回落到该角色默认档。
     *
     * 这条回落必须存在——用户切换后删了资产、或老版本存了已下线的 id，都不能让打标直接崩。
     */
    fun resolve(role: AiEngineRole, selectedId: String?, installed: Set<String>): AiEngine? {
        val candidate = byId(selectedId)?.takeIf { it.role == role && it.id in installed }
        if (candidate != null) return candidate
        val fallback = defaultOf(role) ?: return null
        return fallback.takeIf { it.id in installed } ?: forRole(role).firstOrNull { it.id in installed }
    }

    /** 视觉输入边长：不同档位输入尺寸不同，预处理必须读这里而不是写死常量。 */
    fun visualInputSide(engine: AiEngine?): Int = when (engine?.id) {
        ID_MATTO_V21 -> 384
        else -> 448
    }

    /**
     * 该引擎的主干是否暴露 Fortuna 侧挂所需的 4 个中间张量（s2/s3/s4/pooled）。
     *
     * 只有 [ID_FORTUNA_V1] 的 `Arcana-Matto-v1-448-Q8.onnx` 把它们挂在 graph output 上；
     * 标准档与 Lite 档都没有，因此侧挂分支必须靠这里判定，不能只看"资产是否存在"。
     */
    fun exposesFortunaTaps(engine: AiEngine?): Boolean = engine?.id == ID_FORTUNA_V1

    /** 侧挂适配器资产（未登记时返回 null，链路按"不可用"降级）。 */
    fun fortunaSideAdapterAsset(): EngineAsset? =
        byId(ID_FORTUNA_V1)?.assets?.firstOrNull { it.assetPath.endsWith(FORTUNA_SIDE_ADAPTER_FILE) }

    /**
     * 探测资产是否真的在包内。
     *
     * 只做一次 `open` 探测，不读内容；缺失的引擎在面板显示「未安装」。
     *
     * 例外：`TRANSLATE` 角色的模型**不进 APK**（GGUF 放 `files/models/`），
     * 资产列表本就是空的，必须改探外部目录，否则面板永远显示「未安装」。
     */
    fun installedIds(context: Context): Set<String> {
        val assets = context.assets
        val listings = HashMap<String, Set<String>>()
        fun entriesOf(dir: String): Set<String> = listings.getOrPut(dir) {
            runCatching { assets.list(dir)?.toSet() ?: emptySet() }.getOrDefault(emptySet())
        }
        // 只做目录列举，不 open：assets 里现在有 450MB+ 模型，逐个 open 会把测试 JVM 拖进 OOM。
        fun exists(path: String): Boolean {
            val slash = path.lastIndexOf('/')
            val dir = if (slash >= 0) path.substring(0, slash) else ""
            val name = if (slash >= 0) path.substring(slash + 1) else path
            return name in entriesOf(dir)
        }
        val bundled = all().filter { engine ->
            engine.assets.isNotEmpty() && engine.assets.all { exists(it.assetPath) }
        }.mapTo(HashSet()) { it.id }
        val externalReady = all()
            .filter { it.role == AiEngineRole.TRANSLATE && it.assets.isEmpty() }
            .any { MangaGgufTranslator.isInstalled(context) }
        if (externalReady) {
            bundled += all()
                .filter { it.role == AiEngineRole.TRANSLATE && it.assets.isEmpty() }
                .map { it.id }
        }
        return bundled
    }
}
