package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import com.pictag.app.TaggingService
import com.pictag.app.TransferUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicLong

/**
 * P0 #3 — 进程级打标运行时。
 *
 * 打标绝不能挂在 `viewModelScope` 上：那个 scope 在 Activity finish（用户上滑清后台、
 * 按返回退出）时会被 cancel，正在跑的队列直接腰斩；Activity 重建时又会变成一个
 * 全新的 ViewModel，丢失进度。
 *
 * 这里改成**进程级**：
 *  - `scope` 用 SupervisorJob，不随任何界面生命周期取消；
 *  - `mutex` 也放在这里，保证即使新旧两个 ViewModel 同时存在，打标队列仍串行；
 *  - `state` 保存最后一次进度，界面重建后可立刻恢复显示（重新订阅 StateFlow）；
 *  - 暂停/停止控制信号也收归于此，通知栏动作直接操作进程级状态，不再通过静态回调持有 ViewModel。
 *
 * 进程存活由前台服务 [com.pictag.app.TaggingService] + 部分 WakeLock 保障。
 */
object TaggingRuntime {

    data class NotifySnapshot(
        val processed: Int = 0,
        val total: Int = 0,
        val fraction: Float = 0f,
        val stage: String = "",
        val phase: String = "",
    )

    private val supervisor = SupervisorJob()

    /** 打标专用 scope：进程级，不与界面同生共死。 */
    val scope: CoroutineScope = CoroutineScope(supervisor + Dispatchers.Default)

    /** 全局唯一打标互斥锁：同一时刻只允许一条打标链路。 */
    val mutex: Mutex = Mutex()

    private val _state = MutableStateFlow<TransferUiState?>(null)

    /** 最近一次打标进度；界面重建后据此恢复。 */
    val state: StateFlow<TransferUiState?> = _state.asStateFlow()

    @Volatile
    private var currentJob: Job? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var repository: MediaRepository? = null

    @Volatile
    private var lastNotify: NotifySnapshot = NotifySnapshot()

    private val queueGenerationCounter = AtomicLong(0L)

    /** 绑定进程级 Application Context 与单例 Repository（绝不持有 Activity/ViewModel 引用）。 */
    fun bind(context: Context, repository: MediaRepository) {
        this.appContext = context.applicationContext
        this.repository = repository
    }

    fun queueGeneration(): Long = queueGenerationCounter.get()

    fun updateNotifySnapshot(
        processed: Int,
        total: Int,
        fraction: Float,
        stage: String,
        phase: String,
    ) {
        lastNotify = NotifySnapshot(
            processed = processed,
            total = total,
            fraction = fraction,
            stage = stage,
            phase = phase,
        )
    }

    fun publish(state: TransferUiState) {
        _state.value = state
    }

    fun latest(): TransferUiState? = _state.value

    fun isRunning(): Boolean = _state.value?.running == true

    fun attach(job: Job?) {
        currentJob = job
    }

    fun currentJob(): Job? = currentJob

    /** 切换暂停/继续，并同步刷新进程状态与前台通知栏。 */
    fun togglePause() {
        val current = _state.value ?: return
        if (!current.running) return
        val nextPaused = !current.paused
        repository?.taggingPaused = nextPaused
        val snap = lastNotify
        publish(
            current.copy(
                paused = nextPaused,
                stage = if (nextPaused) "已暂停" else snap.stage,
            )
        )
        val ctx = appContext ?: return
        TaggingService.updateProgress(
            context = ctx,
            processed = snap.processed,
            total = snap.total,
            fileName = "",
            fraction = snap.fraction,
            etaText = null,
            preparing = snap.total <= 0,
            stage = snap.stage,
            paused = nextPaused,
            phase = snap.phase,
        )
    }

    /** 立即请求安全停止当前打标队列。 */
    fun stopNow() {
        val current = _state.value ?: return
        if (!current.running) return
        AppLogger.i("Tagging", "用户请求停止打标 (${current.processed}/${current.total})")
        queueGenerationCounter.incrementAndGet()
        repository?.taggingCancelled = true
        repository?.taggingPaused = false
        publish(
            current.copy(
                paused = false,
                stage = "正在安全停止打标…",
                label = "正在安全停止打标…",
            )
        )
        cancelCurrent()
    }

    /** 处理前台服务通知栏按钮或超时触发的动作。 */
    fun handleServiceAction(action: String) {
        when (action) {
            TaggingService.ACTION_TOGGLE_PAUSE -> togglePause()
            TaggingService.ACTION_STOP_TAGGING -> stopNow()
        }
    }

    /** 主动取消当前队列（用户点「结束打标」时可强制中断卡死的推理）。 */
    fun cancelCurrent() {
        currentJob?.cancel()
        currentJob = null
    }

    fun clearState() {
        _state.value = null
    }
}
