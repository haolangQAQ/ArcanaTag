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
                @Suppress("DEPRECATION")
                override fun onTrimMemory(level: Int) {
                    // WP2 5.3：onTrimMemory 运行在主线程，这里只**发释放请求**，
                    // 真正的 Session close 调度到受控后台执行器（只执行一次）。
                    val taggingActive = com.pictag.app.data.TaggingRuntime.isRunning()
                    appScope.launch {
                        if (taggingActive) {
                            // 后台打标运行时绝不能释放正在推理的主模型会话；
                            // 仅释放闲置深度/翻译/辅助会话与大图缓存。
                            if (level >= TRIM_MEMORY_RUNNING_LOW) {
                                container.releaseAuxTaggingMemory()
                            }
                        } else {
                            if (level >= TRIM_MEMORY_BACKGROUND) {
                                container.releaseTaggingMemory(all = true)
                            } else if (level >= TRIM_MEMORY_RUNNING_LOW) {
                                container.releaseTaggingMemory(all = false)
                            }
                        }
                        if (level >= TRIM_MEMORY_BACKGROUND) {
                            container.trimImageCaches(evictAll = true)
                        } else if (level >= TRIM_MEMORY_RUNNING_LOW) {
                            container.trimImageCaches(evictAll = false)
                        }
                        // #9 深度模型 Session 也占内存（26 MB 模型 + 激活）。
                        if (level >= TRIM_MEMORY_RUNNING_LOW) {
                            DepthEstimator.releaseSession()
                            MarianTranslator.release()
                        }
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() {
                    appScope.launch {
                        if (com.pictag.app.data.TaggingRuntime.isRunning()) {
                            container.releaseAuxTaggingMemory()
                        } else {
                            container.releaseTaggingMemory(all = true)
                        }
                        container.trimImageCaches(evictAll = true)
                        DepthEstimator.releaseSession()
                        MarianTranslator.release()
                    }
                }
            },
        )
        cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("full_") ||
                file.name.startsWith("video_") ||
                file.name.startsWith("tag_")
            ) {
                file.delete()
            }
        }
        // Clean up duplicate ~203 MB extracted ONNX files left by older app versions;
        // models are now memory-mapped directly from uncompressed APK assets.
        Thread(
            {
                runCatching {
                    java.io.File(filesDir, "models").deleteRecursively()
                }
            },
            "pictag-reclaim-models",
        ).apply {
            isDaemon = true
            start()
        }
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val crypto = CryptoManager(appContext)
    private val database: AppDatabase by lazy {
        AppDatabase.open(appContext, crypto.databasePassphrase())
    }
    private val autoTagger: AutoTagger by lazy { AutoTagger(appContext) }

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
        initJob = scope.launch { runInit() }
    }

    /** 预热失败后的显式重试（界面提供重试入口）。 */
    fun retryPrewarm(scope: CoroutineScope) {
        if (initJob?.isActive == true) return
        _initState.value = AppInitState.INITIALIZING
        _initError.value = null
        initJob = scope.launch { runInit() }
    }

    private suspend fun runInit() {
        initMutex.withLock {
            if (_initState.value == AppInitState.READY) return
            val started = SystemClock.elapsedRealtime()
            try {
                // 1) Keystore 建密钥 / 解包数据库口令（首次最慢）。
                crypto.databasePassphrase()
                // 2) 真实打开数据库，触发 Room/SQLCipher 初始化与迁移检查。
                database.openHelper.writableDatabase
                // 3) 导入耐久性：隔离未登记的加密/临时文件（先隔离，不删除）。
                runCatching { repositoryLazy.value.reconcileOrphanMediaFiles() }
                    .onFailure { AppLogger.w("Startup", "reconcileOrphanMediaFiles 失败: ${it.message}") }
                _initState.value = AppInitState.READY
                _initError.value = null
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

    fun releaseTaggingMemory(all: Boolean) {
        if (all) autoTagger.releaseAllSessions() else autoTagger.releaseHighSession()
    }

    fun releaseAuxTaggingMemory() {
        autoTagger.releaseAuxSessionsOnly()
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
