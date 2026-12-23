package com.pictag.app.data

import android.content.Context

/**
 * 「关于与帮助」里的离线模型清单。
 *
 * 设置页已经删掉「本地 AI 引擎」大卡片：面向用户的只需要知道
 * **用了哪些模型、各自干什么、什么许可**，不需要看 F1 对比、语料声明、归档备注。
 * 这里就是那份精简清单的唯一来源（顺序、文案固定，单测逐条钉住）。
 */
object OfflineModelCatalog {

    data class Row(
        val name: String,
        val detail: String,
        val license: String,
        /** 模型不在 APK 内，需要用户外置推送（当前只有漫画翻译 GGUF）。 */
        val external: Boolean = false,
    )

    val rows: List<Row> = listOf(
        Row("Arcana-Matto", "视觉标签与语义检索主力", "Apache-2.0"),
        Row("Arcana-Matto Lite", "轻量快速视觉标签", "Apache-2.0"),
        Row("Arcana-Fortuna", "解耦视觉特征适配（侧挂计算已暂停）", "Apache-2.0"),
        Row("Arcana-Mago", "离线文本检索", "MIT / Apache-2.0"),
        Row("Comic Text & Bubble Detector", "漫画气泡与文字区域检测", "Apache-2.0"),
        Row("Baberu OCR", "离线日/英/中漫画文字识别", "Apache-2.0"),
        Row("OwenElliott Safety S", "通用内容初筛", "MIT / Apache-2.0"),
        Row("DeepGHS Anime Rating MobileNetV3", "插画分级初筛", "MIT"),
        Row("DeepGHS Anime Rating CAFormer S36", "插画分级复核", "MIT"),
        Row("WD ConvNeXt V3", "动作、偏好标签与四级内容识别", "Apache-2.0"),
        Row("Anime / Real ResNet18", "真人与绘画分流", "Apache-2.0"),
        Row("DeepGHS Anime Classification", "漫画、动画、插画和 3D 识别", "MIT"),
        Row("Viddexa NSFW Detection 2 Mini", "区分性暗示与露骨内容", "Apache-2.0"),
        Row("Marqo NSFW 384", "仅在 Viddexa 不可用时备用", "Apache-2.0"),
        Row("Depth Anything V2 Small", "3D 景深视差估计", "Apache-2.0"),
        Row("Qwen3 Manga Translate", "离线漫画翻译", "Apache-2.0 / MIT", external = true),
    )

    /** 外置模型当前的安装状态（「已就绪」/「未安装」）。 */
    fun externalStatus(context: Context): String =
        if (MangaGgufTranslator.isInstalled(context)) {
            MangaGgufTranslator.State.READY.label
        } else {
            MangaGgufTranslator.State.MISSING.label
        }

    /**
     * 单行展示文案：`名称 · 说明 · 许可`。
     *
     * 外置模型的安装状态写进括号里，例如
     * `Qwen3 Manga Translate · 离线漫画日译中（外置 · 已就绪） · MIT`。
     */
    fun label(context: Context, row: Row): String = if (row.external) {
        if (MangaGgufTranslator.hasBundledLightAsset(context) &&
            MangaGgufTranslator.resolveVariant(context) == null
        ) {
            "${row.name} · ${row.detail}（内置 · 已就绪） · ${row.license}"
        } else {
            "${row.name} · ${row.detail}（外置 · ${externalStatus(context)}） · ${row.license}"
        }
    } else {
        "${row.name} · ${row.detail} · ${row.license}"
    }
}
