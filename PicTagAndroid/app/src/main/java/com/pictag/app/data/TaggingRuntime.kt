package com.pictag.app.data

import com.pictag.app.TransferUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
 *  - `state` 保存最后一次进度，界面重建后可立刻恢复显示（重新订阅 StateFlow）。
 *
 * 进程存活由前台服务 [com.pictag.app.TaggingService] + 部分 WakeLock 保障。
 */
object TaggingRuntime {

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

    fun publish(state: TransferUiState) {
        _state.value = state
    }

    fun latest(): TransferUiState? = _state.value

    fun isRunning(): Boolean = _state.value?.running == true

    fun attach(job: Job?) {
        currentJob = job
    }

    fun currentJob(): Job? = currentJob

    /** 主动取消当前队列（用户点「结束打标」时可强制中断卡死的推理）。 */
    fun cancelCurrent() {
        currentJob?.cancel()
        currentJob = null
    }

    fun clearState() {
        _state.value = null
    }
}
