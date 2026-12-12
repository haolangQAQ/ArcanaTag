package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import com.pictag.app.TaggingAlertKind
import com.pictag.app.TaggingAlertState
import com.pictag.app.TaggingService
import com.pictag.app.TransferUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 打标会话阶段（WP1 4.2）。
 *
 * ```
 * Idle → Preparing → Running ↔ Paused
 *                        ├→ Cancelling → Draining → Cancelled
 *                        ├→ Completed
 *                        └→ Failed
 * ```
 *
 * [DRAINING] 只有在 worker 与 in-flight 推理都结束后才允许进入终态。
 */
enum class TaggingPhase {
    IDLE,
    PREPARING,
    RUNNING,
    PAUSED,
    CANCELLING,
    DRAINING,
    CANCELLED,
    COMPLETED,
    FAILED,
    ;

    val isTerminal: Boolean
        get() = this == CANCELLED || this == COMPLETED || this == FAILED

    val isActive: Boolean
        get() = !isTerminal && this != IDLE
}

/**
 * 原生资源状态：与业务状态**分离**（WP1 4.2）。
 *
 * 不再用一个 `running` 同时表达"业务在跑"和"原生资源已释放"。
 */
enum class TaggingWorkerState {
    NONE,
    WORKER_ACTIVE,
    WORKER_STOPPED,
    SESSIONS_CLOSING,
    SESSIONS_CLOSED,

    /** 原生调用不可中断：禁止启动使用同一资源的新会话，并提示用户。 */
    RESOURCE_STUCK,
}

/** 会话的不可变快照：UI、通知、诊断只读它，不读可变字段。 */
data class TaggingSessionSnapshot(
    val sessionId: Long,
    val generation: Long,
    val phase: TaggingPhase,
    val totalKnown: Int,
    val total: Int,
    val completed: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    /** null = 不确定进度（发现阶段 / 总量未知），不得伪造百分比。 */
    val fraction: Float?,
    val etaMs: Long?,
    val cancelRequested: Boolean,
    val workerState: TaggingWorkerState,
    val terminalError: String? = null,
    val stage: String = "",
    /** 内部阶段标签（prepare / stage2 / stage3 / cancelling…），仅用于通知分组。 */
    val phaseLabel: String = "prepare",
    val paused: Boolean = false,
    /** 当前文件名只用于诊断日志，禁止出现在 HUD / 通知（WP1 4.7）。 */
    val currentFileName: String = "",
) {
    val determinate: Boolean get() = fraction != null
}

/**
 * 单个打标会话（WP1 4.2）。
 *
 * 设计约束：
 * - **单一写者**：进度与阶段只由执行打标的那条协程写入；
 * - 对外只暴露 [snapshot]（不可变），UI / 通知 / 诊断都读快照；
 * - `sessionId` + `generation` 用于阻断"取消后又被旧批次续跑"；
 * - 进度口径见 [TaggingProgressTracker]：发现阶段不确定，冻结后单调不回退。
 */
class TaggingSession(
    val sessionId: Long,
    val generation: Long,
    /** 导入会话的分母在生产者结束前是动态的；手动/回填会话启动即冻结。 */
    val dynamicTotal: Boolean = false,
) {
    private val lock = Any()
    private val tracker = TaggingProgressTracker()

    private var phase: TaggingPhase = TaggingPhase.PREPARING
    private var workerState: TaggingWorkerState = TaggingWorkerState.NONE
    private var cancelRequested = false
    private var paused = false
    private var stage: String = "正在准备…"
    private var phaseLabel: String = "prepare"
    private var etaMs: Long? = null
    private var terminalError: String? = null
    private var currentFileName: String = ""

    val isCancelRequested: Boolean
        get() = synchronized(lock) { cancelRequested }

    val isPaused: Boolean
        get() = synchronized(lock) { paused }

    val currentPhase: TaggingPhase
        get() = synchronized(lock) { phase }

    /** 已得到终态的项数（轻量读取，避免每次进度都分配快照）。 */
    val completedCount: Int
        get() = synchronized(lock) { tracker.completed }

    val totalCount: Int
        get() = synchronized(lock) { tracker.total }

    val failedCount: Int
        get() = synchronized(lock) { tracker.failed }

    fun snapshot(): TaggingSessionSnapshot = synchronized(lock) {
        val frozenFraction = if (tracker.frozen && tracker.total > 0) tracker.fraction else null
        TaggingSessionSnapshot(
            sessionId = sessionId,
            generation = generation,
            phase = phase,
            totalKnown = tracker.totalKnown,
            total = tracker.total,
            completed = tracker.completed,
            succeeded = tracker.succeeded,
            failed = tracker.failed,
            skipped = tracker.skipped,
            fraction = frozenFraction,
            etaMs = etaMs,
            cancelRequested = cancelRequested,
            workerState = workerState,
            terminalError = terminalError,
            stage = stage,
            phaseLabel = phaseLabel,
            paused = paused,
            currentFileName = currentFileName,
        )
    }

    fun setPhase(next: TaggingPhase) {
        synchronized(lock) { phase = next }
    }

    fun setWorkerState(next: TaggingWorkerState) {
        synchronized(lock) { workerState = next }
    }

    fun setStage(text: String, label: String? = null) {
        synchronized(lock) {
            stage = text
            if (label != null) phaseLabel = label
        }
    }

    fun setPaused(value: Boolean) {
        synchronized(lock) {
            paused = value
            if (value) {
                phase = TaggingPhase.PAUSED
            } else if (phase == TaggingPhase.PAUSED) {
                phase = TaggingPhase.RUNNING
            }
        }
    }

    fun setEta(value: Long?) {
        synchronized(lock) { etaMs = value }
    }

    fun setCurrentFileName(name: String) {
        synchronized(lock) { currentFileName = name }
    }

    fun setTerminalError(message: String?) {
        synchronized(lock) { terminalError = message }
    }

    /** 原子设置取消请求；返回是否由本次调用首次置位。 */
    fun requestCancel(): Boolean = synchronized(lock) {
        if (cancelRequested) return false
        cancelRequested = true
        if (!phase.isTerminal) phase = TaggingPhase.CANCELLING
        stage = "正在停止打标…"
        true
    }

    fun discover(known: Int) = synchronized(lock) { tracker.discover(known) }

    fun freezeTotal(atTotal: Int) = synchronized(lock) { tracker.freeze(atTotal) }

    fun onItemStart(name: String) {
        synchronized(lock) {
            currentFileName = name
            if (phase == TaggingPhase.PREPARING) phase = TaggingPhase.RUNNING
        }
    }

    fun onItemProgress(itemFraction: Float): Float = synchronized(lock) {
        tracker.onItemProgress(itemFraction)
    }

    fun onItemFinished(outcome: TaggingItemOutcome): Float = synchronized(lock) {
        tracker.onItemFinished(outcome)
    }

    fun finishAll(): Float = synchronized(lock) { tracker.finish() }

    /** 转入 Draining：worker / in-flight 尚未确认结束。 */
    fun beginDraining() {
        synchronized(lock) {
            if (phase.isTerminal) return
            phase = TaggingPhase.DRAINING
            stage = if (cancelRequested) "正在停止打标…" else "正在收尾…"
        }
    }

    fun markWorker(state: TaggingWorkerState) {
        synchronized(lock) { workerState = state }
    }

    companion object {
        private val counter = AtomicLong(0L)
        private val generationCounter = AtomicLong(0L)

        fun create(dynamicTotal: Boolean = false): TaggingSession = TaggingSession(
            sessionId = counter.incrementAndGet(),
            generation = generationCounter.incrementAndGet(),
            dynamicTotal = dynamicTotal,
        )

        fun nextGeneration(): Long = generationCounter.incrementAndGet()
    }
}

/** 打标入口类型：所有入口共用同一会话所有权（WP1 4.2）。 */
enum class TaggingEntryKind {
    MANUAL,
    IMPORT,
    BACKFILL,
}

/**
 * 打标会话控制器：进程内唯一协调者（WP1 4.2）。
 *
 * 持有 `sessionId` / `generation` / 会话根 Job / 生产者 / 消费者 / 当前 item / 前台服务句柄；
 * UI 只读取 [state] 与 [snapshot]，不再自己 launch 打标任务。
 */
object TaggingSessionController {

    private val supervisor = SupervisorJob()

    /** 打标专用 scope：进程级，不与界面同生共死。 */
    val scope: CoroutineScope = CoroutineScope(supervisor + Dispatchers.Default)

    /** 全局唯一打标互斥锁：同一时刻只允许一条打标链路。 */
    val mutex: Mutex = Mutex()

    private val _snapshot = MutableStateFlow<TaggingSessionSnapshot?>(null)
    val snapshot: StateFlow<TaggingSessionSnapshot?> = _snapshot.asStateFlow()

    private val _alert = MutableStateFlow<TaggingAlertState?>(null)
    val alert: StateFlow<TaggingAlertState?> = _alert.asStateFlow()

    /** 兼容旧 UI：HUD 仍读 [TransferUiState]。 */
    private val _uiState = MutableStateFlow<TransferUiState?>(null)
    val uiState: StateFlow<TransferUiState?> = _uiState.asStateFlow()

    @Volatile
    private var context: Context? = null

    @Volatile
    private var repository: MediaRepository? = null

    @Volatile
    private var activeSession: TaggingSession? = null

    @Volatile
    private var rootJob: Job? = null

    /** 导入批次通道：整个导入共用一条通道，不再"每 8 张新建会话"。 */
    private var importChannel: Channel<List<Long>>? = null

    @Volatile
    private var lastNotifyAt = 0L

    @Volatile
    private var lastNotifyKey: String = ""

    fun bind(appContext: Context, repo: MediaRepository) {
        context = appContext.applicationContext
        repository = repo
    }

    fun current(): TaggingSessionSnapshot? = _snapshot.value

    /** 当前会话代际；无会话时返回 0。取消/结束后自增，用于阻断旧批次。 */
    fun currentGeneration(): Long = activeSession?.generation ?: lastGeneration.get()

    private val lastGeneration = AtomicLong(0L)

    fun isRunning(): Boolean = activeSession?.currentPhase?.isActive == true

    fun hasActiveSession(): Boolean = activeSession != null

    fun publishAlert(alert: TaggingAlertState?) {
        _alert.value = alert
    }

    fun clearAlert() {
        _alert.value = null
    }

    fun clearState() {
        if (activeSession == null) {
            _snapshot.value = null
            _uiState.value = null
        }
    }

    /**
     * 启动一个手动 / 回填会话。已有会话时**返回 null**（明确拒绝，不并行重启）。
     */
    fun startManual(
        options: TaggingOptions,
        targetIds: Set<Long>?,
        includeBackfill: Boolean,
        retryFailed: Boolean,
        onPrepare: suspend () -> Unit = {},
        onSummary: (TaggingSummary) -> Unit = {},
    ): Job? {
        val repo = repository ?: return null
        if (activeSession != null) return null
        val session = TaggingSession.create()
        activeSession = session
        session.setWorkerState(TaggingWorkerState.WORKER_ACTIVE)
        publish(session)
        var lastSummary = TaggingSummary(0, 0, emptyList())
        val job = scope.launch {
            mutex.withLock {
                lastSummary = runSession(session, options, onPrepare) {
                    repo.tagPending(
                        options = options,
                        targetIds = targetIds,
                        includeBackfill = includeBackfill,
                        retryFailed = retryFailed,
                        onProgress = { progress -> onProgress(session, progress) },
                        session = session,
                    )
                }
            }
        }
        rootJob = job
        job.invokeOnCompletion {
            finishSession(session, lastSummary)
            onSummary(lastSummary)
        }
        return job
    }

    /**
     * 启动导入会话。导入的落库小批只是**入队**，不再创建新的用户会话。
     */
    fun startImport(
        options: TaggingOptions,
        onPrepare: suspend () -> Unit = {},
        onSummary: (TaggingSummary) -> Unit = {},
    ): Boolean {
        val repo = repository ?: return false
        if (activeSession != null) return false
        val session = TaggingSession.create(dynamicTotal = true)
        activeSession = session
        session.setWorkerState(TaggingWorkerState.WORKER_ACTIVE)
        session.setStage("正在准备加密文件…", "prepare")
        val channel = Channel<List<Long>>(Channel.UNLIMITED)
        importChannel = channel
        publish(session)
        var lastSummary = TaggingSummary(0, 0, emptyList())
        val job = scope.launch {
            mutex.withLock {
                lastSummary = runSession(session, options, onPrepare) {
                    var last: TaggingSummary? = null
                    // 逐批消费，但**同一个会话**：分母、通知、服务、取消标志都不重置。
                    for (batch in channel) {
                        if (batch.isEmpty()) continue
                        if (session.isCancelRequested) break
                        val summary = repo.tagImported(
                            mediaIds = batch,
                            options = options,
                            onProgress = { progress -> onProgress(session, progress) },
                            session = session,
                        )
                        last = summary
                        if (summary.abortedByConsecutiveFailures) break
                    }
                    last ?: TaggingSummary(0, 0, emptyList())
                }.also(onSummary)
            }
        }
        rootJob = job
        job.invokeOnCompletion {
            importChannel = null
            finishSession(session, lastSummary)
            onSummary(lastSummary)
        }
        return true
    }

    /** 导入落库小批入队；会话已取消或不存在时直接丢弃。 */
    fun enqueueImport(ids: List<Long>): Boolean {
        val session = activeSession ?: return false
        if (session.isCancelRequested) return false
        val channel = importChannel ?: return false
        session.discover(session.snapshot().totalKnown + ids.size)
        return channel.trySend(ids).isSuccess
    }

    /** 生产者结束：关闭入队通道并冻结分母。 */
    fun endImportProducer() {
        val session = activeSession ?: return
        val channel = importChannel
        importChannel = null
        channel?.close()
        val snap = session.snapshot()
        session.freezeTotal(maxOf(snap.total, snap.totalKnown, snap.completed))
        publish(session)
    }

    /** 暂停 / 继续（通知栏与界面共用）。 */
    fun togglePause() {
        val session = activeSession ?: return
        if (session.currentPhase.isTerminal) return
        val next = !session.isPaused
        repository?.taggingPaused = next
        session.setPaused(next)
        session.setStage(if (next) "已暂停" else "正在识别中…")
        publish(session)
        pushNotification(session, force = true)
    }

    /**
     * 取消协议（WP1 4.4）：
     * 1. 原子置位 cancelRequested，进入 Cancelling，立即显示"正在停止"；
     * 2. 关闭入队通道，禁止新 item / 新小批 / 新服务；
     * 3. 取消生产者、消费者与子协程；
     * 4. 等 worker 与 in-flight 归零后才进入终态。
     */
    fun cancel() {
        val session = activeSession ?: return
        if (session.currentPhase.isTerminal) return
        val first = session.requestCancel()
        if (!first) return
        AppLogger.i("Tagging", "用户请求停止打标 session=${session.sessionId}")
        repository?.taggingPaused = false
        repository?.taggingCancelled = true
        importChannel?.close()
        importChannel = null
        publish(session)
        pushNotification(session, force = true)
        rootJob?.cancel()
    }

    fun handleServiceAction(action: String) {
        when (action) {
            TaggingService.ACTION_TOGGLE_PAUSE -> togglePause()
            TaggingService.ACTION_STOP_TAGGING -> cancel()
        }
    }

    private suspend fun runSession(
        session: TaggingSession,
        options: TaggingOptions,
        onPrepare: suspend () -> Unit = {},
        block: suspend () -> TaggingSummary,
    ): TaggingSummary {
        val ctx = context
        repository?.taggingPaused = false
        repository?.taggingCancelled = false
        _alert.value = null
        if (ctx != null) TaggingService.start(ctx)
        publish(session)
        var summary = TaggingSummary(0, 0, emptyList())
        try {
            runCatching { onPrepare() }.onFailure { error ->
                if (error is CancellationException) throw error
                AppLogger.w("Tagging", "会话准备阶段失败（继续打标）: ${error.message}")
            }
            summary = block()
            if (session.isCancelRequested || summary.cancelled) {
                session.beginDraining()
                publish(session)
            } else if (summary.abortedByConsecutiveFailures) {
                session.setTerminalError("连续 ${summary.consecutiveFailures} 项失败已停止")
            }
            return summary
        } catch (e: CancellationException) {
            session.beginDraining()
            publish(session)
            throw e
        } catch (e: Throwable) {
            session.setTerminalError(e.message ?: e.javaClass.simpleName)
            session.setPhase(TaggingPhase.FAILED)
            AppLogger.e("TaggingErrorReport", "打标会话异常结束", e)
            AppLogger.flush()
            _alert.value = TaggingAlertState(
                kind = TaggingAlertKind.FATAL_ERROR,
                title = "自动打标遇到异常",
                message = "打标过程遇到异常已安全停止：${e.message ?: e.javaClass.simpleName}\n\n" +
                    "详细错误报告已写入诊断日志，软件不会退出。你可以稍后重试。",
                canRetryFailed = false,
                errorReportLogged = true,
            )
            return TaggingSummary(0, 0, emptyList())
        } finally {
            // 只有真正结束（worker 已停 / Session 已关）才收尾服务与资源。
            val stuck = summary.resourceStuck
            session.markWorker(
                when {
                    stuck -> TaggingWorkerState.RESOURCE_STUCK
                    summary.workerTerminated -> TaggingWorkerState.SESSIONS_CLOSED
                    else -> TaggingWorkerState.RESOURCE_STUCK
                },
            )
            repository?.taggingPaused = false
            repository?.taggingCancelled = false
        }
    }

    private fun finishSession(session: TaggingSession, summary: TaggingSummary) {
        val snap = session.snapshot()
        val finalPhase = when {
            snap.phase == TaggingPhase.FAILED -> TaggingPhase.FAILED
            snap.cancelRequested -> TaggingPhase.CANCELLED
            snap.terminalError != null -> TaggingPhase.FAILED
            else -> TaggingPhase.COMPLETED
        }
        session.setPhase(finalPhase)
        if (finalPhase == TaggingPhase.CANCELLED) {
            session.setStage("打标已停止")
        }
        publish(session)
        lastGeneration.set(session.generation)
        activeSession = null
        rootJob = null
        context?.let { TaggingService.stop(it) }
        val finalSnap = session.snapshot()
        _uiState.value = TransferUiState(
            running = false,
            paused = false,
            fraction = finalSnap.fraction ?: 1f,
            processed = finalSnap.completed,
            total = finalSnap.total,
            failedCount = summary.failed,
            stage = finalSnap.stage,
            message = finalSnap.terminalError,
        )
    }

    /** 单一写者：把仓库进度写入会话并推给 UI / 通知。 */
    fun onProgress(session: TaggingSession, progress: TaggingProgress) {
        if (activeSession !== session) return
        session.discover(progress.total)
        session.setStage(progress.stage.ifBlank { "正在识别中…" }, progress.phase)
        session.setCurrentFileName(progress.fileName)
        session.setEta(progress.etaMs)
        publish(session)
        pushNotification(session)
    }

    private fun publish(session: TaggingSession) {
        if (activeSession !== session) return
        val snap = session.snapshot()
        _snapshot.value = snap
        _uiState.value = snap.toTransferUiState()
    }

    private fun TaggingSessionSnapshot.toTransferUiState(): TransferUiState {
        val failNote = if (failed > 0) " · 失败 $failed 项" else ""
        val progressText = when {
            phase == TaggingPhase.PREPARING -> stage
            fraction == null -> "已处理 $completed 项 · 已发现 $totalKnown 项$failNote"
            else -> "已处理 $completed/$total（${(fraction * 100).toInt()}%）$failNote"
        }
        val etaText = etaMs?.takeIf { it > 0L }?.let { ms ->
            val minutes = ms / 60_000L
            val seconds = (ms % 60_000L) / 1000L
            if (minutes > 0) "${minutes}分${seconds}秒" else "${seconds}秒"
        }
        val label = when {
            phase == TaggingPhase.PAUSED -> "打标已暂停"
            phase == TaggingPhase.CANCELLING || phase == TaggingPhase.DRAINING -> "正在停止打标…"
            phase == TaggingPhase.COMPLETED -> "打标完成"
            phase == TaggingPhase.CANCELLED -> "打标已停止"
            phase == TaggingPhase.FAILED -> "打标异常结束"
            else -> "自动打标"
        }
        return TransferUiState(
            running = phase.isActive && phase != TaggingPhase.CANCELLING && phase != TaggingPhase.DRAINING,
            paused = paused,
            fraction = fraction ?: 0f,
            label = "$label · $progressText",
            stage = progressText,
            phase = phaseLabel,
            currentFileName = "",
            processed = completed,
            total = total,
            etaText = if (phase == TaggingPhase.PAUSED) null else etaText,
            failedCount = failed,
        )
    }

    /**
     * 通知刷新：状态变化立即推，普通进度按 1.5s 节流。
     * 整个会话只保留一个 `sessionWhenMs`，不因每批当前时间重排。
     */
    private fun pushNotification(session: TaggingSession, force: Boolean = false) {
        val ctx = context ?: return
        val snap = session.snapshot()
        val key = "${snap.phase}|${snap.paused}|${snap.failed}|${snap.completed}/${snap.total}"
        val now = System.currentTimeMillis()
        val stateChanged = force || key != lastNotifyKey
        if (!stateChanged && now - lastNotifyAt < 1_500L) return
        lastNotifyAt = now
        lastNotifyKey = key
        val etaText = snap.etaMs?.takeIf { it > 0L }?.let { ms ->
            val minutes = ms / 60_000L
            val seconds = (ms % 60_000L) / 1000L
            if (minutes > 0) "${minutes}分${seconds}秒" else "${seconds}秒"
        }
        val stage = when {
            snap.phase == TaggingPhase.PREPARING -> snap.stage
            snap.phase == TaggingPhase.CANCELLING || snap.phase == TaggingPhase.DRAINING -> "正在停止打标…"
            snap.paused -> "已暂停，点击「继续」恢复"
            snap.fraction == null -> "已处理 ${snap.completed} 项 · 已发现 ${snap.totalKnown} 项"
            else -> "已处理 ${snap.completed}/${snap.total}" +
                (snap.failed.takeIf { it > 0 }?.let { " · 失败 $it 项" } ?: "") +
                (etaText?.let { " · 预计 $it" } ?: " · 正在估算剩余时间")
        }
        runCatching {
            TaggingService.updateProgress(
                context = ctx,
                processed = snap.completed,
                total = snap.total,
                fileName = "",
                fraction = snap.fraction ?: 0f,
                etaText = etaText,
                preparing = snap.fraction == null && snap.phase == TaggingPhase.PREPARING,
                stage = stage,
                paused = snap.paused,
                phase = when (snap.phase) {
                    TaggingPhase.CANCELLING, TaggingPhase.DRAINING -> "cancelling"
                    TaggingPhase.PAUSED -> "paused"
                    else -> snap.phaseLabel
                },
                failedCount = snap.failed,
            )
        }
    }

    /** 供仓库在阻塞等待时判断"本次取消是否属于当前会话"。 */
    fun isCancelRequestedFor(session: TaggingSession?): Boolean =
        session?.isCancelRequested == true || (session == null && repository?.taggingCancelled == true)

    suspend fun awaitUnpaused(session: TaggingSession?): Boolean {
        while (true) {
            val paused = session?.isPaused ?: (repository?.taggingPaused == true)
            val cancelled = isCancelRequestedFor(session)
            if (cancelled) return false
            if (!paused) return true
            withContext(Dispatchers.Default) { kotlinx.coroutines.delay(150) }
        }
    }
}
