package com.pictag.app.data

import android.net.Uri
import java.util.concurrent.atomic.AtomicBoolean

/**
 * P0 #1 — 导入唯一互斥锁。
 *
 * 只保存“是否已有导入批次在跑”这一状态，不持有协程/Activity 引用，便于 JVM 单测。
 * 连续点击导入时第二个请求直接被拒绝（UI 提示“已有导入任务进行中”），不会启动
 * 第二条协程去踩同一批文件。每次导入结束必须 [release]，建议配合 try/finally。
 */
class ImportCoordinator {
    private val running = AtomicBoolean(false)

    fun tryAcquire(source: String = ""): Boolean {
        val acquired = running.compareAndSet(false, true)
        return acquired
    }

    fun release() {
        running.set(false)
    }

    fun isRunning(): Boolean = running.get()

    companion object {
        /** #2：每落库 8 张就把 mediaId 推给打标队列，不等整批导入完成。 */
        const val TAGGING_BATCH_SIZE = 8

        /** #14：进度卡片 200 ms 节流，避免每张图都触发整屏 Compose 重组。 */
        const val PROGRESS_THROTTLE_MS = 200L

        /** #3/#7：扫描计数每 25 个文件刷新一次，同时保证第一次点击立即有反馈。 */
        const val SCAN_REPORT_STEP = 25

        /**
         * 合并两批待导入 URI 并保持顺序、按 URI 去重。
         * 用于“追加到待导入清单”，避免同一个文件被选中两次。
         */
        fun mergeUris(existing: Collection<Uri>, incoming: Collection<Uri>): List<Uri> {
            val seen = LinkedHashSet<Uri>()
            seen.addAll(existing)
            seen.addAll(incoming)
            return seen.toList()
        }
    }
}
