package com.pictag.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.DepthEstimator
import com.pictag.app.data.MarianTranslator
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.TaggingSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.SystemClock

/** 应用启动初始化状态（WP2 5.3）：明确 Initializing / Ready / Failed，而不是"悄悄在后台跑一个线程"。 */
enum class AppInitState {
    INITIALIZING,
    READY,
    FAILED,
}

@Suppress("DEPRECATION")
internal fun cacheTrimForMemoryLevel(level: Int): Boolean? = when {
    level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> null
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> true
    level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> false
    else -> null
}

class PicTagApplication : Application() {
    lateinit var container: AppContainer
        private set

    /** 应用级后台 scope：只用于初始化预热与一次性维护，不承载界面任务。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        LauncherIconManager.applyStored(this)
        System.loadLibrary("sqlcipher")
        container = AppContainer(this)
        // Keystore 建密钥、数据库口令读取与首次打开都不在主线程（WP2 5.3）。
        container.prewarm(appScope)
        registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    val evictAll = cacheTrimForMemoryLevel(level) ?: return
                    appScope.launch {
                        container.trimImageCaches(evictAll = evictAll)
                        if (evictAll) {
                            TaggingSessionController.trimIdleModels { container.releaseTaggingMemory() }
                        }
                        DepthEstimator.releaseSession()
                        MarianTranslator.release()
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() {
                    appScope.launch {
                        TaggingSessionController.trimIdleModels { container.releaseTaggingMemory() }
                        container.trimImageCaches(evictAll = true)
                        DepthEstimator.releaseSession()
                        MarianTranslator.release()
                    }
                }
            },
        )
        val startedAt = System.currentTimeMillis()
        appScope.launch {
            cacheDir.listFiles()?.forEach { file ->
                if (file.lastModified() < startedAt && file.isFile && (
                    file.name.startsWith("full_") || file.name.startsWith("video_") ||
                        file.name.startsWith("tag_") || file.name.startsWith("compat_video_")
                    )) file.delete()
            }
            // Preserve manually installed GGUF files when external app storage is unavailable.
            java.io.File(filesDir, "models").listFiles()?.forEach { file ->
                if (file.isFile && file.name in setOf("wd14.onnx", "jtp3.onnx") &&
                    file.lastModified() < startedAt) file.delete()
            }
        }
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val crypto = CryptoManager(appContext)
    private val database: AppDatabase by lazy {
        AppDatabase.open(appContext, crypto.databasePassphrase())
    }
    private val autoTaggerLazy = lazy { AutoTagger(appContext) }
    private val autoTagger: AutoTagger by autoTaggerLazy

    // ── 启动初始化状态机（WP2 5.3）────────────────────────────────────
    private val _initState = MutableStateFlow(AppInitState.INITIALIZING)
    val initState: StateFlow<AppInitState> = _initState.asStateFlow()

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    private val initMutex = Mutex()

    @Volatile
    private var initJob: Job? = null

    /**
     * 预热：读取 Keystore 包装的数据库口令并真实打开数据库。
     *
     * 多个调用方共享同一个结果；重复调用不会重复初始化。
     */
    fun prewarm(scope: CoroutineScope) {
        if (initJob?.isActive == true) return
        if (_initState.value == AppInitState.READY) return
        initJob = scope.launch { runInit(scope) }
    }

    /** 预热失败后的显式重试（界面提供重试入口）。 */
    fun retryPrewarm(scope: CoroutineScope) {
        if (initJob?.isActive == true) return
        _initState.value = AppInitState.INITIALIZING
        _initError.value = null
        initJob = scope.launch { runInit(scope) }
    }

    private suspend fun runInit(scope: CoroutineScope) {
        initMutex.withLock {
            if (_initState.value == AppInitState.READY) return
            val started = SystemClock.elapsedRealtime()
            try {
                // 1) Keystore 建密钥 / 解包数据库口令（首次最慢）。
                crypto.databasePassphrase()
                // 2) 真实打开数据库，触发 Room/SQLCipher 初始化与迁移检查。
                database.openHelper.writableDatabase
                val cutoff = System.currentTimeMillis() - 86_400_000L
                _initState.value = AppInitState.READY
                _initError.value = null
                scope.launch(Dispatchers.IO) {
                    // hotfix.15: one-time reconciliation of legacy tagsJson-only manual tags.
                    runCatching { repositoryLazy.value.reconcileLegacyManualTagsIfNeeded() }
                        .onFailure { AppLogger.w("Startup", "老标签对账失败 ${it.message}") }
                    kotlinx.coroutines.delay(3_000L)
                    runCatching { repositoryLazy.value.reconcileOrphanMediaFiles(cutoff) }
                        .onFailure { AppLogger.w("Startup", "文件核对失败 ${it.message}") }
                    runCatching { repositoryLazy.value.tagJobs.pruneFinished(cutoff - 6 * 86_400_000L) }
                        .onFailure { AppLogger.w("Startup", "任务清理失败 ${it.message}") }
                }
                AppLogger.i(
                    "Startup",
                    "初始化完成 elapsed=${SystemClock.elapsedRealtime() - started}ms",
                )
            } catch (e: Throwable) {
                val message = e.message ?: e.javaClass.simpleName
                AppLogger.e("Startup", "初始化失败：$message", e)
                AppLogger.flush()
                _initError.value = message
                _initState.value = AppInitState.FAILED
            }
        }
    }

    fun releaseTaggingMemory() {
        if (autoTaggerLazy.isInitialized()) autoTagger.releaseAllSessions()
    }

    private val repositoryLazy = lazy {
        MediaRepository(
            context = appContext,
            database = database,
            crypto = crypto,
            autoTagger = autoTagger,
        )
    }

    val repository: MediaRepository by repositoryLazy

    fun trimImageCaches(evictAll: Boolean) {
        if (repositoryLazy.isInitialized()) {
            repositoryLazy.value.trimImageCaches(evictAll)
        }
    }
}
