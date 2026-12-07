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

class PicTagApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        LauncherIconManager.applyStored(this)
        System.loadLibrary("sqlcipher")
        container = AppContainer(this)
        registerComponentCallbacks(
            object : ComponentCallbacks2 {
                @Suppress("DEPRECATION")
                override fun onTrimMemory(level: Int) {
                    val taggingActive = com.pictag.app.data.TaggingRuntime.isRunning()
                    if (taggingActive) {
                        // 后台打标运行时绝不能释放正在推理的主模型会话；仅释放闲置深度/翻译/辅助会话与大图缓存。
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
                    // #9 深度模型 Session 也占内存（26 MB 模型 + 激活），
                    // 内存紧张时立刻释放，避免 8G/12G 机型被拖垮。
                    if (level >= TRIM_MEMORY_RUNNING_LOW) {
                        DepthEstimator.releaseSession()
                        MarianTranslator.release()
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() {
                    if (com.pictag.app.data.TaggingRuntime.isRunning()) {
                        container.releaseAuxTaggingMemory()
                    } else {
                        container.releaseTaggingMemory(all = true)
                    }
                    container.trimImageCaches(evictAll = true)
                    DepthEstimator.releaseSession()
                    MarianTranslator.release()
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
