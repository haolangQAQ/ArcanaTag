package com.pictag.app.data

import android.content.Context
import com.pictag.app.AppLogger
import com.pictag.app.TaggingAlertKind
import com.pictag.app.TaggingAlertState
import com.pictag.app.TaggingService
import com.pictag.app.TransferUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * 打标会话阶段（WP1 4.2）。
 *
 * ```
 * Idle → Preparing → Running ↔ Paused
 * ├→ Cancelling → Draining → Cancelled
 * ├→ Completed
 * └→ Failed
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
    val runToken: String = "",
    val retries: Int = 0,
    /** hotfix.15: true for an explicit retag job, so the vault overview can say "重新打标中 x/N". */
    val retag: Boolean = false,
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
    internal val jobId: String? = null,
) {
    private val lock = Any()
    private val tracker = TaggingProgressTracker()
    private val runToken = jobId?.let { UUID.nameUUIDFromBytes(it.toByteArray()).toString() } ?: UUID.randomUUID().toString()
    @Volatile internal var retries = 0
    internal val leaseId: String = UUID.randomUUID().toString()

    private var phase: TaggingPhase = TaggingPhase.PREPARING
    private var workerState: TaggingWorkerState = TaggingWorkerState.NONE
    private var cancelRequested = false
    private var paused = false
    private var stage: String = "正在准备…"
    private var phaseLabel: String = "prepare"
    private val recognitionEta = SessionRecognitionEta()
    private var terminalError: String? = null
    private var currentFileName: String = ""
    @Volatile private var retag: Boolean = false
    // The single consumer resets the streak on success, never at an import batch boundary.
    private var failureKind: String? = null
    internal var failureStreak: Int = 0
        private set

    internal fun recordFailure(kind: String?): Int {
        failureStreak = when {
            kind == null -> 0
            kind == failureKind -> failureStreak + 1
            else -> 1
        }
        failureKind = kind
        return failureStreak
    }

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
        val healthyCompletion = phase == TaggingPhase.COMPLETED &&
            tracker.failed == 0 && tracker.completed >= tracker.totalKnown
        val frozenFraction = when {
            healthyCompletion -> 1f
            tracker.frozen && tracker.total > 0 -> activeWorkFraction(tracker.fraction)
            else -> null
        }
        val etaMs = if (tracker.frozen && phase.isActive && !paused && !cancelRequested &&
            phaseLabel !in setOf("prepare", "retry", "stage2", "stage3", "cancelling", "draining")
        ) recognitionEta.estimate(tracker.total - tracker.completed) else null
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
            runToken = runToken,
            retries = retries,
            retag = retag,
        )
    }

    fun markRetag() {
        retag = true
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

    internal fun setRemainingRecognitionWork(work: TagRecognitionWork?) {
        synchronized(lock) { recognitionEta.setRemaining(work) }
    }

    internal fun recordRecognitionSample(mediaType: String, durationMs: Long?, elapsedMs: Long) {
        synchronized(lock) { recognitionEta.record(mediaType, durationMs, elapsedMs) }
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

    fun finishRecognitionBatch(): Float = synchronized(lock) {
        if (dynamicTotal) tracker.fraction else tracker.finish()
    }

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

        fun create(dynamicTotal: Boolean = false, jobId: String? = null): TaggingSession = TaggingSession(
            sessionId = counter.incrementAndGet(),
            generation = generationCounter.incrementAndGet(),
            dynamicTotal = dynamicTotal,
            jobId = jobId,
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

    private val pauseWrites = Mutex()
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

    internal class ImportQueue(
        val options: TaggingOptions,
        val onPrepare: suspend () -> Unit,
        val onSummary: (TaggingSummary) -> Unit,
        val token: String = "${System.currentTimeMillis()}-${UUID.randomUUID()}",
    ) {
        val session = TaggingSession.create(dynamicTotal = true, jobId = token)
        val ready = Channel<Unit>(Channel.CONFLATED)
        @Volatile var accepting = true
        @Volatile var persisted = false
        var creation: Deferred<TagJobRow>? = null
        var manualPlan: TagJobRow? = null
        val discoveredIds = HashSet<Long>()
        var retryFailed = false
        var includeBackfill = false
    }

    private var activeImport: ImportQueue? = null
    private val waitingImports = ArrayDeque<ImportQueue>()
    private val importsCreatedHere = HashSet<String>()
    private var recoveredImports = false
    private var resourcesBlocked = false
    private val importRecoveryMutex = Mutex()

    @Volatile
    private var pendingNotification: Job? = null
    private var lastNotifyAt = 0L

    @Volatile
    private var lastNotifyKey: String = ""

    fun bind(appContext: Context, repo: MediaRepository) {
        val firstBind = context == null
        context = appContext.applicationContext
        repository = repo
        TaggingDiagnostics.bind(appContext)
        RatingTrace.bind(appContext)
        if (firstBind) scope.launch(Dispatchers.IO) { TaggingDiagnostics.recordPreviousExit() }
    }

    fun current(): TaggingSessionSnapshot? = _snapshot.value

    /** 当前会话代际；无会话时返回 0。取消/结束后自增，用于阻断旧批次。 */
    fun currentGeneration(): Long = activeSession?.generation ?: lastGeneration.get()

    private val lastGeneration = AtomicLong(0L)

    fun isRunning(): Boolean = activeSession?.currentPhase?.isActive == true

    fun hasActiveSession(): Boolean = activeSession != null

    internal suspend fun <T> withIdleModels(block: suspend () -> T): T {
        check(mutex.tryLock()) { "打标或诊断进行中，请稍后再试" }
        try {
            check(!hasActiveSession() && !resourcesBlocked) { "模型正在使用，暂时无法诊断" }
            return block()
        } finally {
            mutex.unlock()
        }
    }

    internal fun trimIdleModels(release: () -> Unit) {
        if (!mutex.tryLock()) return
        try {
            if (activeSession == null) release()
        } finally {
            mutex.unlock()
        }
    }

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
    @Synchronized
    fun startManual(
        options: TaggingOptions,
        targetIds: Set<Long>?,
        includeBackfill: Boolean,
        retryFailed: Boolean,
        retag: Boolean = false,
        onPrepare: suspend () -> Unit = {},
        onSummary: (TaggingSummary) -> Unit = {},
    ): Job? {
        val repo = repository ?: return null
        if (activeSession != null || resourcesBlocked) return null
        val queue = ImportQueue(options, onPrepare, onSummary)
        queue.retryFailed = retryFailed
        queue.includeBackfill = includeBackfill
        queue.accepting = false
        queue.ready.close()
        if (retag) queue.session.markRetag()
        importsCreatedHere += queue.token
        return launchImport(repo, queue) {
            val mode = when {
                options.repairSubjectsOnly -> "repair"
                retag -> "retag"
                includeBackfill -> "features"
                retryFailed -> "failed"
                targetIds != null -> "selection"
                else -> "library"
            }
            queue.manualPlan = repo.createManualTagJob(
                queue.token, mode, options, targetIds, retryFailed, includeBackfill,
            )
            if (queue.session.isPaused) repo.tagJobs.setPaused(queue.token, true)
        }
    }

    /**
     * 启动导入会话。导入的落库小批只是**入队**，不再创建新的用户会话。
     */
    @Synchronized
    internal fun startImport(
        options: TaggingOptions,
        onPrepare: suspend () -> Unit = {},
        onSummary: (TaggingSummary) -> Unit = {},
    ): ImportQueue? {
        val repo = repository ?: return null
        if (resourcesBlocked) return null
        val queue = ImportQueue(options, onPrepare, onSummary)
        queue.creation = scope.async(Dispatchers.IO) {
            val job = repo.tagJob(queue.token, options, "import")
            repo.tagJobs.insert(job)
            if (queue.session.isCancelRequested) repo.tagJobs.closeJob(job.id, "cancelled")
            else if (queue.session.isPaused) repo.tagJobs.setPaused(job.id, true)
            job
        }
        importsCreatedHere += queue.token
        if (activeSession == null) {
            launchImport(repo, queue)
        } else {
            waitingImports.addLast(queue)
        }
        return queue
    }

    suspend fun restoreInterruptedImports(): Boolean = withContext(Dispatchers.IO) {
        val repo = repository ?: return@withContext false
        importRecoveryMutex.withLock {
            val needed = synchronized(this@TaggingSessionController) { !recoveredImports && !resourcesBlocked }
            if (needed) {
                repo.importLegacyTagJobs()
                val saved = repo.tagJobs.openJobs()
                val recovered = saved.mapNotNull { job ->
                    val isLocal = synchronized(this@TaggingSessionController) { job.id in importsCreatedHere }
                    if (isLocal) return@mapNotNull null
                    try {
                        val options = repo.importTaggingJournal.decodeFromDatabase(job.options)
                        check((job.mode == "repair") == options.repairSubjectsOnly)
                        repo.tagJobs.release(job.id)
                        val resumePlanning = !job.producerClosed && job.mode != "import"
                        if (!resumePlanning) repo.tagJobs.closeProducer(job.id)
                        val count = repo.tagJobs.count(job.id)
                        val queue = ImportQueue(options, {}, {}, job.id)
                        if (job.mode == "retag") queue.session.markRetag()
                        queue.retryFailed = job.retryFailed
                        queue.includeBackfill = job.includeBackfill
                        queue.session.discover(count)
                        if (resumePlanning) queue.manualPlan = job else queue.session.freezeTotal(count)
                        val previous = mapOf(
                            "done" to TaggingItemOutcome.TAGGED,
                            "failed" to TaggingItemOutcome.FAILED,
                            "needs_permission" to TaggingItemOutcome.FAILED,
                            "skipped" to TaggingItemOutcome.SKIPPED,
                        )
                        for ((state, outcome) in previous) {
                            repeat(repo.tagJobs.countState(job.id, state)) { queue.session.onItemFinished(outcome) }
                        }
                        queue.session.setPaused(job.paused)
                        queue.accepting = false
                        queue.ready.close()
                        queue
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        AppLogger.w("Tagging", "恢复作业失败 (${failure.javaClass.simpleName})")
                        null
                    }
                }
                addRecovered(repo, recovered)
            }
            hasActiveSession()
        }
    }

    @Synchronized
    private fun addRecovered(repo: MediaRepository, recovered: List<ImportQueue>) {
        recoveredImports = true
        for (queue in recovered) {
            if (!importsCreatedHere.add(queue.token)) continue
            if (activeSession == null) launchImport(repo, queue) else waitingImports.addLast(queue)
        }
    }

    private fun launchImport(
        repo: MediaRepository,
        queue: ImportQueue,
        initialize: suspend () -> Unit = {},
    ): Job {
        val session = queue.session
        activeImport = queue
        session.setStage("正在准备加密文件…", "prepare")
        beginSession(session)
        var lastSummary = TaggingSummary(0, 0, emptyList())
        val job = scope.launch(start = CoroutineStart.LAZY) {
            mutex.withLock {
                lastSummary = runSession(session) {
                    initialize()
                    queue.creation?.await()
                    queue.persisted = true
                    TaggingDiagnostics.record("intent_persisted", session.snapshot())
                    if (!session.isPaused && !session.isCancelRequested) context?.let { TaggingService.start(it) }
                    if (!awaitUnpaused(session)) return@runSession TaggingSummary(0, 0, emptyList(), cancelled = true)
                    queue.manualPlan?.let { plan ->
                        session.setStage(if (queue.options.repairSubjectsOnly) "正在查找已打标作品…" else "正在确认本次打标范围…", "prepare")
                        publish(session)
                        val count = repo.completeManualTagJob(plan, queue.options) {
                            if (!awaitUnpaused(session)) throw CancellationException("打标已取消")
                        }
                        session.discover(count)
                        session.freezeTotal(count)
                        publish(session)
                        pushNotification(session, force = true)
                    }
                    queue.onPrepare()
                    val errors = mutableListOf<String>()
                    val failures = mutableListOf<TaggingFailureItem>()
                    var timedOut = 0
                    var memoryDowngraded = false
                    var syncWorkIn = 0
                    var last = TaggingSummary(0, 0, emptyList())
                    try {
                        while (awaitUnpaused(session)) {
                            val producerClosed = !queue.accepting
                            val batch = repo.tagJobs.nextBatch(queue.token, ImportCoordinator.TAGGING_BATCH_SIZE)
                            if (batch.isEmpty()) {
                                TaggingService.setWorking(false)
                                val retryAt = repo.tagJobs.nextRetry(queue.token)
                                if (retryAt != null) {
                                    val remaining = (retryAt - System.currentTimeMillis()).coerceIn(1L, 120_000L)
                                    session.setStage("等待重试 · 剩余 ${(remaining + 999) / 1000} 秒", "retry")
                                    publish(session)
                                    pushNotification(session)
                                    if (producerClosed) kotlinx.coroutines.delay(remaining.coerceAtMost(1_000L))
                                    else kotlinx.coroutines.withTimeoutOrNull(remaining.coerceAtMost(1_000L)) {
                                        queue.ready.receiveCatching()
                                    }
                                } else if (producerClosed) {
                                    break
                                } else {
                                    queue.ready.receiveCatching()
                                }
                                continue
                            }
                            // The session subtracts each completed item. Reconcile periodically instead of
                            // summing the entire remaining SQL queue on every small worker batch.
                            if (!producerClosed || queue.includeBackfill) {
                                syncWorkIn = 0
                                session.setRemainingRecognitionWork(null)
                            } else if (syncWorkIn-- <= 0) {
                                session.setRemainingRecognitionWork(repo.tagJobs.recognitionWork(queue.token))
                                syncWorkIn = 31
                            }
                            TaggingService.setWorking(true)
                            session.markWorker(TaggingWorkerState.WORKER_ACTIVE)
                            val summary = if (queue.includeBackfill) {
                                repo.backfillJobBatch(queue.token, batch, queue.options, session) { onProgress(session, it) }
                            } else if (queue.retryFailed) {
                                repo.tagPending(
                                    targetIds = batch.toSet(), options = queue.options,
                                    retryFailed = queue.retryFailed, includeBackfill = queue.includeBackfill,
                                    session = session, onProgress = { onProgress(session, it) },
                                )
                            } else {
                                repo.tagImported(
                                    mediaIds = batch, options = queue.options, session = session,
                                    onProgress = { onProgress(session, it) }, keepModelsLoaded = true,
                                )
                            }
                            if (summary.failed > 0 || summary.skipped > 0) syncWorkIn = 0
                            publish(session)
                            pushNotification(session)
                            last = summary
                            errors += summary.errors
                            failures += summary.failures
                            timedOut += summary.timedOut
                            memoryDowngraded = memoryDowngraded || summary.memoryDowngraded
                            if (summary.cancelled || summary.abortedByConsecutiveFailures || summary.resourceStuck) break
                        }
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { repo.releaseTaggingModels() }
                    }
                    val final = session.snapshot()
                    last.copy(
                        tagged = final.succeeded,
                        failed = final.failed,
                        skipped = final.skipped,
                        errors = errors,
                        failures = failures,
                        timedOut = timedOut,
                        memoryDowngraded = memoryDowngraded,
                    )
                }
            }
        }
        rootJob = job
        job.invokeOnCompletion {
            finishSession(session, lastSummary, queue.onSummary)
        }
        job.start()
        return job
    }

    /** 导入落库小批入队；会话已取消或不存在时直接丢弃。 */
    @Synchronized
    internal fun enqueueImport(queue: ImportQueue, ids: List<Long>): Boolean {
        val session = queue.session
        if (!queue.accepting || session.isCancelRequested || ids.isEmpty()) return false
        val accepted = queue.ready.trySend(Unit).isSuccess
        if (accepted) {
            queue.discoveredIds.addAll(ids)
            session.discover(queue.discoveredIds.size)
            TaggingDiagnostics.record("media_committed_and_enqueued", session.snapshot())
        }
        if (activeSession === session) {
            publish(session)
            pushNotification(session)
        }
        return accepted
    }

    /** 生产者结束：关闭入队通道并冻结分母。 */
    @Synchronized
    internal fun endImportProducer(queue: ImportQueue) {
        if (!queue.accepting) return
        queue.accepting = false
        val session = queue.session
        session.freezeTotal(queue.discoveredIds.size)
        queue.discoveredIds.clear()
        TaggingDiagnostics.record("producer_closed", session.snapshot())
        if (activeSession === session) {
            publish(session)
            pushNotification(session, force = true)
        }
        queue.ready.close()
        scope.launch(Dispatchers.IO) { repository?.tagJobs?.closeProducer(queue.token) }
    }

    /** 暂停 / 继续（通知栏与界面共用）。 */
    @Synchronized
    fun togglePause() {
        val session = activeSession
        if (session == null) scope.launch(Dispatchers.IO) { restoreInterruptedImports() }
        else setPaused(session, !session.isPaused)
    }

    @Synchronized
    fun pauseForServiceTimeout() {
        val session = activeSession ?: return
        if (!session.isPaused) setPaused(session, true)
    }

    @Synchronized
    fun ensureForeground() {
        val session = activeSession ?: return
        if (activeImport?.persisted == true && !session.isCancelRequested && !session.isPaused && session.currentPhase.isActive) {
            context?.let { TaggingService.ensureForeground(it) }
        }
    }

    private fun setPaused(session: TaggingSession, paused: Boolean) {
        if (session.currentPhase.isTerminal || session.isCancelRequested) return
        repository?.taggingPaused = paused
        session.setPaused(paused)
        TaggingDiagnostics.record(if (paused) "paused" else "resumed", session.snapshot())
        session.jobId?.let { jobId ->
            scope.launch(Dispatchers.IO) {
                pauseWrites.withLock { repository?.tagJobs?.setPaused(jobId, session.isPaused) }
            }
        }
        session.setStage(if (paused) "已暂停" else "正在识别中…")
        if (!paused) ensureForeground()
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
    @Synchronized
    fun cancel() {
        val session = activeSession ?: return
        if (session.currentPhase.isTerminal) return
        val first = session.requestCancel()
        if (!first) return
        AppLogger.i("Tagging", "用户请求停止打标 session=${session.sessionId}")
        repository?.taggingPaused = false
        repository?.taggingCancelled = true
        activeImport?.let { queue ->
            queue.accepting = false
            queue.ready.cancel()
        }
        publish(session)
        pushNotification(session, force = true)
        session.jobId?.let { jobId ->
            scope.launch(Dispatchers.IO) { repository?.tagJobs?.closeJob(jobId, "cancelled") }
        }
        rootJob?.cancel()
    }

    fun handleServiceAction(action: String) {
        when (action) {
            TaggingService.ACTION_TOGGLE_PAUSE -> togglePause()
            TaggingService.ACTION_STOP_TAGGING -> cancel()
        }
    }

    private fun beginSession(session: TaggingSession) {
        activeSession = session
        session.setWorkerState(TaggingWorkerState.WORKER_ACTIVE)
        repository?.taggingPaused = session.isPaused
        repository?.taggingCancelled = false
        _alert.value = null
        TaggingDiagnostics.record("job_created", session.snapshot())
        publish(session)
        pushNotification(session, force = true)
    }

    private suspend fun runSession(
        session: TaggingSession,
        block: suspend () -> TaggingSummary,
    ): TaggingSummary {
        var summary = TaggingSummary(0, 0, emptyList())
        val monitor = scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(5_000)
                TaggingDiagnostics.record("heartbeat", session.snapshot(), TaggingService.foregroundState.name)
                runCatching { TaggingDiagnostics.flush() }
            }
        }
        try {
            summary = block()
            TaggingDiagnostics.record("job_drained", session.snapshot())
            if (session.isCancelRequested || summary.cancelled) {
                session.beginDraining()
                publish(session)
            } else if (summary.abortedByConsecutiveFailures) {
                session.setTerminalError("连续 ${summary.consecutiveFailures} 项失败已停止")
            }
            return summary
        } catch (e: CancellationException) {
            if (session.isCancelRequested) session.beginDraining()
            else {
                session.setTerminalError("打标已中断，待办已保留")
                session.setPhase(TaggingPhase.FAILED)
            }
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
            monitor.cancel()
            // 只有真正结束（worker 已停 / Session 已关）才收尾服务与资源。
            val stuck = summary.resourceStuck ||
                session.snapshot().workerState == TaggingWorkerState.RESOURCE_STUCK
            session.markWorker(
                when {
                    stuck -> TaggingWorkerState.RESOURCE_STUCK
                    summary.workerTerminated -> TaggingWorkerState.SESSIONS_CLOSED
                    else -> TaggingWorkerState.RESOURCE_STUCK
                },
            )
            session.jobId?.let { jobId ->
                withContext(NonCancellable + Dispatchers.IO) {
                    val dao = repository?.tagJobs ?: return@withContext
                    dao.release(jobId, session.leaseId)
                    if (session.isCancelRequested) {
                        dao.closeJob(jobId, "cancelled")
                        dao.clearCheckpoints(jobId)
                    } else if (summary.abortedByConsecutiveFailures) {
                        dao.setPaused(jobId, true)
                        TaggingDiagnostics.record("blocked_model", session.snapshot())
                    } else if (session.currentPhase != TaggingPhase.FAILED && !summary.abortedByConsecutiveFailures &&
                        !stuck && (activeImport?.accepting != true) && dao.remaining(jobId) == 0
                    ) {
                        dao.closeJob(jobId, "complete")
                        TaggingDiagnostics.record("job_completed", session.snapshot())
                    }
                }
            }
            withContext(NonCancellable + Dispatchers.IO) { runCatching { TaggingDiagnostics.flush() } }
            repository?.taggingPaused = false
            repository?.taggingCancelled = false
        }
    }

    @Synchronized
    private fun finishSession(
        session: TaggingSession,
        summary: TaggingSummary,
        onSummary: (TaggingSummary) -> Unit,
    ) {
        if (activeSession !== session) return
        activeImport?.let { queue ->
            queue.accepting = false
            queue.ready.cancel()
        }
        activeImport = null
        session.jobId?.let(importsCreatedHere::remove)
        val snap = session.snapshot()
        val workerStuck = snap.workerState == TaggingWorkerState.RESOURCE_STUCK || summary.resourceStuck
        if (workerStuck) {
            resourcesBlocked = true
            // 保留已排队的生产者和数据库清单，待旧工作线程真正退出或下次进程恢复。
            session.setTerminalError("打标资源未完全释放")
        }
        val finalPhase = when {
            snap.phase == TaggingPhase.FAILED -> TaggingPhase.FAILED
            snap.cancelRequested -> TaggingPhase.CANCELLED
            workerStuck || snap.terminalError != null -> TaggingPhase.FAILED
            else -> TaggingPhase.COMPLETED
        }
        session.setPhase(finalPhase)
        if (finalPhase == TaggingPhase.CANCELLED) {
            session.setStage("打标已停止")
        } else if (finalPhase == TaggingPhase.FAILED) {
            val remaining = (snap.totalKnown - snap.completed).coerceAtLeast(0)
            session.setStage("打标已中断 · 剩余 $remaining 项")
            if (!workerStuck) recoveredImports = false
        } else if (snap.totalKnown == 0) {
            session.setStage("没有需要打标的文件")
        } else {
            session.setStage("已提交 ${snap.succeeded} 项 · 失败 ${snap.failed} 项 · 跳过 ${snap.skipped} 项")
        }
        publish(session)
        pendingNotification?.cancel()
        pendingNotification = null
        lastGeneration.set(session.generation)
        val finalSnap = session.snapshot()
        _uiState.value = TransferUiState(
            running = false,
            paused = false,
            fraction = finalSnap.fraction ?: 0f,
            progressKnown = finalSnap.determinate,
            processed = finalSnap.completed,
            total = finalSnap.total,
            failedCount = summary.failed,
            stage = finalSnap.stage,
            message = finalSnap.terminalError,
            retagging = finalSnap.retag,
        )
        runCatching { onSummary(if (workerStuck) summary.copy(resourceStuck = true) else summary) }
            .onFailure { AppLogger.w("Tagging", "发布打标结果失败: ${it.message}") }
        val repo = repository
        if (repo != null && !resourcesBlocked && waitingImports.isNotEmpty()) {
            launchImport(repo, waitingImports.removeFirst())
        } else {
            activeSession = null
            rootJob = null
            context?.let { TaggingService.stop(it) }
        }
    }

    /** 单一写者：把仓库进度写入会话并推给 UI / 通知。 */
    @Synchronized
    fun onProgress(session: TaggingSession, progress: TaggingProgress) {
        if (activeSession !== session || session.isCancelRequested) return
        if (!session.dynamicTotal) session.discover(progress.total)
        session.setStage(progress.stage.ifBlank { progress.fileName.ifBlank { "正在识别中…" } }, progress.phase)
        session.setCurrentFileName(progress.fileName)
        publish(session)
        pushNotification(session)
    }

    @Synchronized
    private fun publish(session: TaggingSession) {
        if (activeSession !== session) return
        val snap = session.snapshot()
        _snapshot.value = snap
        _uiState.value = snap.toTransferUiState()
    }

    private fun TaggingSessionSnapshot.toTransferUiState(): TransferUiState {
        val failNote = if (failed > 0) " · 失败 $failed 项" else ""
        val progressText = when {
            phase == TaggingPhase.CANCELLING || phase == TaggingPhase.DRAINING -> stage
            phase.isTerminal -> stage
            phaseLabel == "stage2" || phaseLabel == "stage3" || phaseLabel == "retry" ->
                if (fraction == null) "已处理 $completed 项 · $stage" else stage
            phase == TaggingPhase.PREPARING && completed == 0 -> stage
            fraction == null -> "已处理 $completed 项 · 已发现 $totalKnown 项$failNote"
            completed >= total -> "正在收尾 · 已处理 $completed/$total$failNote"
            else -> "已处理 $completed/$total（${(fraction * 100).toInt()}%）$failNote"
        }
        val etaText = etaMs?.takeIf { it > 0L }?.let { ms ->
            val roundedSeconds = ((ms - 1L) / 1000L) + 1L
            val minutes = roundedSeconds / 60L
            val seconds = roundedSeconds % 60L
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
            running = phase.isActive,
            paused = paused,
            fraction = fraction ?: 0f,
            label = "$label · $progressText",
            stage = progressText,
            phase = if (cancelRequested) "cancelling" else phaseLabel,
            currentFileName = "",
            processed = completed,
            total = if (determinate) total else 0,
            etaText = if (!determinate || paused || cancelRequested) null else etaText,
            failedCount = failed,
            progressKnown = determinate,
            retagging = retag,
        )
    }

    /** One latest snapshot for both displays. A burst always ends with a trailing refresh. */
    @Synchronized
    private fun pushNotification(session: TaggingSession, force: Boolean = false) {
        val ctx = context ?: return
        if (activeSession !== session) return
        val snap = _snapshot.value?.takeIf { it.sessionId == session.sessionId && !it.phase.isTerminal } ?: return
        val key = "${snap.sessionId}|${snap.phase}|${snap.phaseLabel}|${snap.paused}|${snap.failed}|${snap.determinate}"
        val now = android.os.SystemClock.elapsedRealtime()
        val delayMs = 450L - (now - lastNotifyAt)
        if (!force && key == lastNotifyKey && delayMs > 0L) {
            if (pendingNotification?.isActive != true) pendingNotification = scope.launch {
                kotlinx.coroutines.delay(delayMs)
                if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) {
                    pushNotification(session, force = true)
                }
            }
            return
        }
        pendingNotification?.cancel()
        pendingNotification = null
        lastNotifyAt = now
        lastNotifyKey = key
        val etaText = snap.toTransferUiState().etaText
        val stage = when {
            snap.phase == TaggingPhase.PREPARING -> snap.stage
            snap.phase == TaggingPhase.CANCELLING || snap.phase == TaggingPhase.DRAINING -> "正在停止打标…"
            snap.paused -> "已暂停，点击「继续」恢复"
            snap.fraction == null -> "已处理 ${snap.completed} 项 · 已发现 ${snap.totalKnown} 项"
            snap.phaseLabel == "stage2" || snap.phaseLabel == "stage3" ->
                "${snap.stage} · 已处理 ${snap.completed}/${snap.total}"
            snap.completed >= snap.total -> "正在收尾 · 已处理 ${snap.completed}/${snap.total}"
            else -> "已处理 ${snap.completed}/${snap.total}" +
                (snap.failed.takeIf { it > 0 }?.let { " · 失败 $it 项" } ?: "")
        }
        runCatching {
            TaggingService.updateProgress(
                context = ctx,
                processed = snap.completed,
                total = if (snap.determinate) snap.total else 0,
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
            val foreground = TaggingService.foregroundState
            if (!paused && (session == null || context == null ||
                    foreground == TaggingService.Companion.ForegroundState.STARTED)
            ) return true
            if (!paused && session != null) {
                val stage = if (foreground == TaggingService.Companion.ForegroundState.FAILED) {
                    "前台服务启动失败，回到应用后可继续"
                } else {
                    "等待前台服务确认"
                }
                if (session.snapshot().stage != stage) {
                    session.setStage(stage, "prepare")
                    publish(session)
                }
            }
            kotlinx.coroutines.delay(150)
        }
    }
}
