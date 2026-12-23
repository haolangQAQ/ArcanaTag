package com.pictag.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pictag.app.data.TaggingRuntime
import com.pictag.app.data.TaggingDiagnostics
import com.pictag.app.data.TaggingSessionController
import com.pictag.app.data.activeWorkFraction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Keeps the process alive while auto-tagging continues in the background and
 * publishes a single, monotonic progress notification without OEM focus-island
 * extras that cause HyperOS SystemUI to drop and re-insert the card.
 */
class TaggingService : Service() {
    private var recoveryJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaggingDiagnostics.record("fgs_command", TaggingSessionController.current())
        val action = intent?.action
        if (action == ACTION_TOGGLE_PAUSE || action == ACTION_STOP_TAGGING) {
            runCatching { TaggingRuntime.handleServiceAction(action) }
            return START_STICKY
        }
        // Android 12+ 起，若服务在后台被拉起，startForeground 会抛
        // ForegroundServiceStartNotAllowedException；Android 14+ 还可能抛
        // SecurityException（缺 dataSync 权限声明）。这里绝不能让它冒到主线程 ——
        // 那正是「导入刚结束就闪退」的一条真实路径。
        val ok = runCatching {
            synchronized(Companion) {
                if (sessionWhenMs == 0L) {
                    resetSessionState()
                }
                val snapshot = lastSnapshot ?: computeSnapshot(
                    processed = 0,
                    total = 0,
                    fraction = 0f,
                    etaText = null,
                    preparing = true,
                    stage = "正在准备…",
                    paused = false,
                    phase = "prepare",
                ).also { lastSnapshot = it }
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotificationFromSnapshot(this, snapshot),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else {
                        0
                    },
                )
                activeInstance = this
                startRequested = true
                foregroundState = ForegroundState.STARTED
                AppLogger.i("TaggingService", "event=fgs_started")
                TaggingDiagnostics.record("fgs_started", TaggingSessionController.current())
                if (!snapshot.paused) acquireWakeLock(this)
            }
        }.onFailure { e ->
            TaggingDiagnostics.record("fgs_failed", TaggingSessionController.current(), e.javaClass.simpleName)
            AppLogger.w("TaggingService", "event=fgs_failed type=${e.javaClass.simpleName}")
        }.isSuccess
        if (!ok) {
            synchronized(Companion) {
                startRequested = false
                foregroundState = ForegroundState.FAILED
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent == null && recoveryJob == null) {
            recoveryJob = TaggingSessionController.scope.launch(Dispatchers.Main.immediate) {
                val app = application as PicTagApplication
                val state = app.container.initState.first { it != AppInitState.INITIALIZING }
                val running = if (state == AppInitState.READY) {
                    TaggingSessionController.bind(app, app.container.repository)
                    TaggingSessionController.restoreInterruptedImports()
                } else {
                    false
                }
                if (!running && !TaggingSessionController.hasActiveSession()) stopSelf(startId)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        recoveryJob?.cancel()
        synchronized(Companion) {
            if (activeInstance === this) {
                activeInstance = null
                startRequested = false
                foregroundState = ForegroundState.IDLE
            }
            releaseWakeLock()
        }
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }.onFailure { e ->
            AppLogger.w("TaggingService", "stopForeground 失败: ${e.message}")
        }
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogger.w("TaggingService", "dataSync FGS 达到系统时长上限 (startId=$startId type=$fgsType)，安全暂停打标")
        TaggingDiagnostics.record("fgs_timeout", TaggingSessionController.current())
        runCatching { TaggingSessionController.pauseForServiceTimeout() }
        synchronized(Companion) {
            if (activeInstance === this) {
                activeInstance = null
                startRequested = false
                foregroundState = ForegroundState.IDLE
            }
            releaseWakeLock()
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf(startId) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 部分 CPU 唤醒锁：灭屏后继续打标，打标结束立刻释放，不常驻耗电。 */
    @Volatile
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var acquiredAt = 0L

    private fun acquireWakeLock(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (wakeLock?.isHeld == true && now - acquiredAt < 15 * 60 * 1000L) return
        releaseWakeLock()
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                ?: return
            val lock = pm.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "pictag:tagging",
            )
            lock.setReferenceCounted(false)
            lock.acquire(20 * 60 * 1000L)
            wakeLock = lock
            acquiredAt = now
        }.onFailure { e ->
            AppLogger.w("TaggingService", "acquireWakeLock 失败: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }.onFailure { e ->
            AppLogger.w("TaggingService", "releaseWakeLock 失败: ${e.message}")
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "pictag_tagging_v4"
        private const val NOTIFICATION_ID = 4102
        private const val CHANNEL_NAME = "后台打标"

        const val ACTION_TOGGLE_PAUSE = "com.pictag.app.action.TOGGLE_PAUSE_TAGGING"
        const val ACTION_STOP_TAGGING = "com.pictag.app.action.STOP_TAGGING"

        @Volatile
        private var cachedLargeIconKey: String? = null

        @Volatile
        private var cachedLargeIcon: Bitmap? = null

        @Volatile
        private var cachedPauseIntent: PendingIntent? = null

        @Volatile
        private var cachedStopIntent: PendingIntent? = null

        @Volatile
        private var cachedContentIntent: PendingIntent? = null

        @Volatile
        private var sessionWhenMs: Long = 0L

        @Volatile
        private var hasEnteredDeterminate: Boolean = false

        @Volatile
        private var highWaterPercent: Int = 0

        @Volatile
        private var lastSnapshot: NotificationSnapshot? = null

        @Volatile
        private var activeInstance: TaggingService? = null

        private var startRequested = false

        internal enum class ForegroundState { IDLE, REQUESTED, STARTED, FAILED }

        @Volatile
        internal var foregroundState = ForegroundState.IDLE
            private set

        @Volatile
        private var channelReady: Boolean = false

        internal data class NotificationSnapshot(
            val title: String,
            val content: String,
            val percent: Int,
            val indeterminate: Boolean,
            val paused: Boolean,
            val failedCount: Int = 0,
        )

        internal fun resetSessionState(nowMs: Long = System.currentTimeMillis()) {
            synchronized(this) {
                sessionWhenMs = nowMs
                hasEnteredDeterminate = false
                highWaterPercent = 0
                lastSnapshot = null
            }
        }

        private fun clearSessionState() {
            synchronized(this) {
                sessionWhenMs = 0L
                hasEnteredDeterminate = false
                highWaterPercent = 0
                lastSnapshot = null
            }
        }

        /**
         * 启动前台服务。
         *
         * 一个会话只调用一次（由 TaggingSessionController 负责）：
         * 不再"每 8 张小批重置一次会话时间戳/高水位"，避免通知跳动。
         */
        fun start(context: Context) {
            synchronized(this) {
                resetSessionState()
                ensureForeground(context)
            }
        }

        fun ensureForeground(context: Context) {
            synchronized(this) {
                if (startRequested) return
                startRequested = true
                foregroundState = ForegroundState.REQUESTED
                AppLogger.i("TaggingService", "event=fgs_requested")
                TaggingDiagnostics.record("fgs_requested", TaggingSessionController.current())
                runCatching {
                    ContextCompat.startForegroundService(context, Intent(context, TaggingService::class.java))
                }.onFailure { e ->
                    startRequested = false
                    foregroundState = ForegroundState.FAILED
                    AppLogger.w("TaggingService", "event=fgs_failed type=${e.javaClass.simpleName}")
                    TaggingDiagnostics.record("fgs_failed", TaggingSessionController.current(), e.javaClass.simpleName)
                }
            }
        }

        @Synchronized
        fun setWorking(working: Boolean) {
            val service = activeInstance ?: return
            if (working) service.acquireWakeLock(service) else service.releaseWakeLock()
        }

        fun updateProgress(
            context: Context,
            processed: Int,
            total: Int,
            @Suppress("UNUSED_PARAMETER") fileName: String,
            fraction: Float,
            etaText: String?,
            preparing: Boolean,
            stage: String = "",
            paused: Boolean = false,
            phase: String = "",
            failedCount: Int = 0,
        ) {
            runCatching {
                ensureChannel(context)
                synchronized(this) {
                    if (sessionWhenMs == 0L) return@runCatching
                    val service = activeInstance
                    if (service != null) {
                        if (paused || phase == "retry" || phase == "waiting") service.releaseWakeLock() else service.acquireWakeLock(service)
                    }
                    val snapshot = computeSnapshot(
                        processed = processed,
                        total = total,
                        fraction = fraction,
                        etaText = etaText,
                        preparing = preparing,
                        stage = stage,
                        paused = paused,
                        phase = phase,
                        failedCount = failedCount,
                    )
                    if (snapshot == lastSnapshot) {
                        return@runCatching
                    }
                    lastSnapshot = snapshot
                    if (service != null && NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                        NotificationManagerCompat.from(context).notify(
                            NOTIFICATION_ID,
                            buildNotificationFromSnapshot(context, snapshot),
                        )
                    }
                }
            }
        }

        fun stop(context: Context) {
            synchronized(this) {
                clearSessionState()
                startRequested = false
                foregroundState = ForegroundState.IDLE
                activeInstance?.releaseWakeLock()
                activeInstance = null
                runCatching { context.stopService(Intent(context, TaggingService::class.java)) }
            }
        }

        private fun resolveLargeIcon(context: Context): Bitmap? {
            val cacheKey = "${LauncherIconManager.currentKey(context)}|${LauncherIconManager.customName(context)}|" +
                LauncherIconManager.customIconFile(context).lastModified()
            cachedLargeIcon?.takeIf { !it.isRecycled && cachedLargeIconKey == cacheKey }?.let { return it }
            return LauncherIconManager.loadActiveAppIconBitmap(context, 128)?.also { bmp ->
                cachedLargeIconKey = cacheKey
                cachedLargeIcon = bmp
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (channelReady && manager.getNotificationChannel(CHANNEL_ID) != null) return
                runCatching { manager.deleteNotificationChannel("pictag_tagging") }
                runCatching { manager.deleteNotificationChannel("pictag_tagging_v2") }
                runCatching { manager.deleteNotificationChannel("pictag_tagging_v3") }
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    manager.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID,
                            CHANNEL_NAME,
                            NotificationManager.IMPORTANCE_LOW,
                        ).apply {
                            description = "导入后在后台识别标签（静默进度条，不弹窗闪烁）"
                            setShowBadge(false)
                            enableVibration(false)
                            setSound(null, null)
                        },
                    )
                }
                channelReady = true
            }
        }

        internal fun computeSnapshot(
            processed: Int,
            total: Int,
            fraction: Float,
            etaText: String?,
            preparing: Boolean,
            stage: String,
            paused: Boolean,
            phase: String = "",
            failedCount: Int = 0,
        ): NotificationSnapshot {
            if (!preparing && total > 0) {
                hasEnteredDeterminate = true
            }
            val effectivePreparing = (preparing || total <= 0) && !hasEnteredDeterminate
            val cancelling = phase == "cancelling"
            val indeterminate = !paused && !cancelling && effectivePreparing
            val rawPercent = (activeWorkFraction(fraction) * 100f).toInt()
            val effectivePercent = if (hasEnteredDeterminate) {
                maxOf(highWaterPercent, rawPercent).also { highWaterPercent = it }
            } else {
                0
            }
            val failSuffix = if (failedCount > 0) " · 失败${failedCount}项" else ""
            val title = when {
                cancelling -> "正在停止打标$failSuffix"
                paused && total > 0 && phase != "stage2" && phase != "stage3" -> "打标已暂停 $processed/$total$failSuffix"
                paused && hasEnteredDeterminate -> "打标已暂停 ($effectivePercent%)$failSuffix"
                paused -> "打标已暂停$failSuffix"
                effectivePreparing -> if (preparing) "正在准备打标" else "正在打标$failSuffix"
                phase == "stage2" -> if (processed > 0 && total > 0) {
                    "正在打标 · 语义索引 $processed/$total$failSuffix"
                } else {
                    "正在打标 · 准备语义索引$failSuffix"
                }
                phase == "stage3" -> if (processed > 0 && total > 0) {
                    "正在打标 · 细节增强 $processed/$total$failSuffix"
                } else {
                    "正在打标 · 准备细节增强$failSuffix"
                }
                else -> "正在打标 $processed/$total$failSuffix"
            }
            val content = when {
                cancelling -> stage.ifBlank { "正在安全收尾，请稍候…" }
                paused -> "点击「继续」恢复后台识别"
                effectivePreparing -> stage.ifBlank { "正在加载本地模型，请稍候…" }
                else -> buildString {
                    append(stage.ifBlank { "正在处理…" })
                    if (etaText != null && phase != "stage2" && phase != "stage3") {
                        append(" · 预计 $etaText")
                    }
                }
            }
            return NotificationSnapshot(
                title = title,
                content = content,
                percent = effectivePercent,
                indeterminate = indeterminate,
                paused = paused,
                failedCount = failedCount,
            )
        }

        internal fun buildNotification(
            context: Context,
            processed: Int,
            total: Int,
            @Suppress("UNUSED_PARAMETER") fileName: String = "",
            fraction: Float,
            etaText: String? = null,
            preparing: Boolean,
            stage: String = "",
            paused: Boolean = false,
            phase: String = "",
            failedCount: Int = 0,
        ): Notification {
            val snapshot = synchronized(this) {
                if (sessionWhenMs == 0L) {
                    sessionWhenMs = System.currentTimeMillis()
                }
                computeSnapshot(
                    processed = processed,
                    total = total,
                    fraction = fraction,
                    etaText = etaText,
                    preparing = preparing,
                    stage = stage,
                    paused = paused,
                    phase = phase,
                    failedCount = failedCount,
                )
            }
            return buildNotificationFromSnapshot(context, snapshot)
        }

        private fun buildNotificationFromSnapshot(
            context: Context,
            snapshot: NotificationSnapshot,
        ): Notification {
            val appCtx = context.applicationContext ?: context
            val pausePendingIntent = cachedPauseIntent ?: PendingIntent.getService(
                appCtx,
                101,
                Intent(appCtx, TaggingService::class.java).setAction(ACTION_TOGGLE_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { cachedPauseIntent = it }
            val stopPendingIntent = cachedStopIntent ?: PendingIntent.getService(
                appCtx,
                102,
                Intent(appCtx, TaggingService::class.java).setAction(ACTION_STOP_TAGGING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { cachedStopIntent = it }
            val contentIntent = cachedContentIntent ?: PendingIntent.getActivity(
                appCtx,
                0,
                Intent(appCtx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { cachedContentIntent = it }

            val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_pictag)
                .setContentTitle(snapshot.title)
                .setContentText(snapshot.content)
                .setProgress(100, snapshot.percent, snapshot.indeterminate)
                .setWhen(if (sessionWhenMs > 0L) sessionWhenMs else System.currentTimeMillis())
                .setShowWhen(false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(
                    0,
                    if (snapshot.paused) "继续" else "暂停",
                    pausePendingIntent,
                )
                .addAction(
                    0,
                    "结束",
                    stopPendingIntent,
                )
                .setContentIntent(contentIntent)
            runCatching { resolveLargeIcon(appCtx) }.getOrNull()?.let { large ->
                builder.setLargeIcon(large)
            }
            return builder.build()
        }
    }
}
