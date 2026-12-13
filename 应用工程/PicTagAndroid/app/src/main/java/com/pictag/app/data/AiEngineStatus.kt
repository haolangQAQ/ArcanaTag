package com.pictag.app.data

import android.content.Context
import java.util.Locale

/**
 * 引擎状态的**唯一措辞来源**（设置页 / 诊断页共用）。
 *
 * 为什么单独抽出来：内置资产探 `assets`，外置模型探 `files/models/`，
 * 两套判据写在不同文件里很容易出现「面板说已就绪、链路却说没有」的分裂。
 * 这里把「哪个角色探哪里」集中一次，UI 只负责渲染。
 */
object AiEngineStatus {

    const val MISSING = "未安装"
    const val READY = "已就绪"
    const val LOADING = "加载中"
    const val LOADED = "已加载"

    /** 外置模型引擎（模型不进 APK，状态完全由外部目录决定）。 */
    fun isExternal(engine: AiEngine): Boolean =
        engine.role == AiEngineRole.TRANSLATE && engine.assets.isEmpty()

    /** 是否可参与计算（面板的单选可用性、摘要计数都用它）。 */
    fun isReady(context: Context, engine: AiEngine, assetInstalled: Boolean): Boolean =
        if (isExternal(engine)) MangaGgufTranslator.isInstalled(context) else assetInstalled

    /**
     * 面板展示的状态串。
     *
     * 外置 GGUF 走 [MangaGgufTranslator.statusLabel]，能区分
     * 「未安装 / 已就绪 / 加载中 / 已加载」四种；内置资产只有「已就绪 / 未安装」。
     */
    fun label(context: Context, engine: AiEngine, assetInstalled: Boolean): String = when {
        isExternal(engine) -> MangaGgufTranslator.statusLabel(context)
        assetInstalled -> READY
        else -> MISSING
    }

    /** 体积串：外置模型读真实文件大小，内置模型读清单登记值。 */
    fun sizeLabel(context: Context, engine: AiEngine): String {
        if (!isExternal(engine)) return engine.sizeLabel
        val file = MangaGgufTranslator.resolveVariant(context) ?: return "—"
        return String.format(Locale.US, "%.0f MB", file.length() / 1048576.0)
    }
}
