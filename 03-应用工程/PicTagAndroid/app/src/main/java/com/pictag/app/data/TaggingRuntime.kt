package com.pictag.app.data

import android.content.Context
import com.pictag.app.TaggingAlertState
import com.pictag.app.TransferUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * 进程级打标运行时（门面）。
 *
 * v1.3.0（WP1）起真正的所有权在 [TaggingSessionController]：
 * 会话 ID、代际、生产者/消费者、当前 item、worker 与前台服务都由它统一持有。
 *
 * 这里只保留**进程级 scope / 互斥锁 / 状态流**的稳定入口，
 * 供前台服务、Application 内存回调与旧 UI 读取，避免各处再自己 launch 打标任务。
 */
object TaggingRuntime {

    /** 打标专用 scope：进程级，不与界面同生共死。 */
    val scope: CoroutineScope
        get() = TaggingSessionController.scope

    /** 全局唯一打标互斥锁：同一时刻只允许一条打标链路。 */
    val mutex: Mutex
        get() = TaggingSessionController.mutex

    /** 最近一次会话的 HUD 状态；界面重建后据此恢复。 */
    val state: StateFlow<TransferUiState?>
        get() = TaggingSessionController.uiState

    /** 进程级结果/熔断弹窗状态。 */
    val alert: StateFlow<TaggingAlertState?>
        get() = TaggingSessionController.alert

    fun bind(context: Context, repository: MediaRepository) {
        TaggingSessionController.bind(context, repository)
    }

    fun isRunning(): Boolean = TaggingSessionController.isRunning()

    fun latest(): TransferUiState? = TaggingSessionController.uiState.value

    fun latestAlert(): TaggingAlertState? = TaggingSessionController.alert.value

    fun publishAlert(alert: TaggingAlertState?) = TaggingSessionController.publishAlert(alert)

    fun clearAlert() = TaggingSessionController.clearAlert()

    fun clearState() = TaggingSessionController.clearState()

    /** 切换暂停/继续，并同步刷新进程状态与前台通知栏。 */
    fun togglePause() = TaggingSessionController.togglePause()

    /** 立即请求安全停止当前打标会话（取消协议见 WP1 4.4）。 */
    fun stopNow() = TaggingSessionController.cancel()

    /** 处理前台服务通知栏按钮。 */
    fun handleServiceAction(action: String) = TaggingSessionController.handleServiceAction(action)

    /** 会话代际：取消后自增，旧批次不得再续跑。 */
    fun queueGeneration(): Long = TaggingSessionController.currentGeneration()

    /**
     * 兼容旧调用点：HUD 与通知现在完全由会话快照驱动。
     * 外部写入不再生效，避免两套状态互相覆盖。
     */
    @Deprecated("HUD 由 TaggingSessionController 的会话快照驱动")
    fun publish(@Suppress("UNUSED_PARAMETER") state: TransferUiState) = Unit

    @Deprecated("通知快照由 TaggingSessionController 统一管理")
    fun updateNotifySnapshot(
        @Suppress("UNUSED_PARAMETER") processed: Int,
        @Suppress("UNUSED_PARAMETER") total: Int,
        @Suppress("UNUSED_PARAMETER") fraction: Float,
        @Suppress("UNUSED_PARAMETER") stage: String,
        @Suppress("UNUSED_PARAMETER") phase: String,
        @Suppress("UNUSED_PARAMETER") failedCount: Int = 0,
    ) = Unit

    @Deprecated("会话 Job 由 TaggingSessionController 持有")
    fun attach(@Suppress("UNUSED_PARAMETER") job: Job?) = Unit

    @Deprecated("会话 Job 由 TaggingSessionController 持有")
    fun currentJob(): Job? = null
}
