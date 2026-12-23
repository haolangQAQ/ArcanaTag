package com.pictag.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pictag.app.data.AppSettings
import com.pictag.app.data.DepthEstimator
import com.pictag.app.data.PinVerifyResult
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.TaggingSessionController
import com.pictag.app.ui.AntigravityTouchOrbitLayer
import com.pictag.app.ui.BiometricHelper
import com.pictag.app.ui.LockScreen
import com.pictag.app.ui.PicTagApp
import com.pictag.app.ui.theme.PicTagTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingSharedUris = MutableStateFlow<List<Uri>>(emptyList())

    override fun onStop() {
        super.onStop()
        com.pictag.app.data.TaggingDiagnostics.record("ui_hidden", TaggingSessionController.current())
    }

    override fun onResume() {
        super.onResume()
        TaggingSessionController.ensureForeground()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) TaggingSessionController.ensureForeground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestMaxRefreshRate()
        requestNotificationPermissionIfNeeded()
        if (savedInstanceState == null) {
            extractSharedUris(intent).takeIf { it.isNotEmpty() }?.let {
                pendingSharedUris.value = it
            }
        }
        val repo = SettingsRepository(applicationContext)
        val container = (application as PicTagApplication).container
        val bootPrefs = getSharedPreferences("pictag_boot", MODE_PRIVATE)
        setContent {
            val settings by repo.settings.collectAsStateWithLifecycle<AppSettings?>(
                initialValue = null,
            )
            val sharedUris by pendingSharedUris.collectAsStateWithLifecycle()
            val initState by container.initState.collectAsStateWithLifecycle()
            val initError by container.initError.collectAsStateWithLifecycle()
            val initRetryScope = rememberCoroutineScope()
            val loaded = settings
            if (initState != AppInitState.READY) {
                // WP2 5.3：数据库/Keystore 未就绪时绝不进入主界面，
                // 避免界面在主线程重复触发初始化；失败时给出明确原因与重试入口。
                PicTagTheme(darkTheme = bootPrefs.getBoolean("dark_theme", true)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(32.dp),
                        ) {
                            if (initState == AppInitState.FAILED) {
                                Text(
                                    text = "初始化失败",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = initError ?: "数据库无法打开",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(16.dp))
                                Button(
                                    onClick = { container.retryPrewarm(initRetryScope) },
                                ) {
                                    Text("重试")
                                }
                            } else {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "正在安全初始化图库…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else if (loaded == null) {
                PicTagTheme(darkTheme = bootPrefs.getBoolean("dark_theme", true)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                }
            } else {
                val scope = rememberCoroutineScope()
                var unlocked by remember {
                    mutableStateOf(!(loaded.lockEnabled && loaded.pinHash != null))
                }
                var decoyMode by remember { mutableStateOf(false) }
                val lifecycleOwner = LocalLifecycleOwner.current
                val biometricSignal = remember { arrayOfNulls<CancellationSignal>(1) }

                DisposableEffect(lifecycleOwner, loaded.lockEnabled, loaded.pinHash) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_STOP &&
                            loaded.lockEnabled &&
                            loaded.pinHash != null &&
                            !PickerGuard.active
                        ) {
                            biometricSignal[0]?.cancel()
                            biometricSignal[0] = null
                            unlocked = false
                            decoyMode = false
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        biometricSignal[0]?.cancel()
                        biometricSignal[0] = null
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                SideEffect {
                    bootPrefs.edit().putBoolean("dark_theme", loaded.darkTheme).apply()
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = !loaded.darkTheme
                    controller.isAppearanceLightNavigationBars = !loaded.darkTheme
                    if (loaded.flagSecure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

                PicTagTheme(darkTheme = loaded.darkTheme) {
                    AntigravityTouchOrbitLayer(enabled = loaded.touchParticlesEnabled) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                        if (!loaded.disclaimerAccepted) {
                            com.pictag.app.ui.FirstLaunchDisclaimerScreen(
                                onAgree = {
                                    scope.launch { repo.setDisclaimerAccepted(true) }
                                },
                                onDisagree = {
                                    finishAndRemoveTask()
                                    finishAffinity()
                                },
                            )
                        } else if (loaded.lockEnabled && loaded.pinHash != null && !unlocked) {
                            LockScreen(
                                failedAttempts = loaded.pinFailedAttempts,
                                lockedUntilMs = loaded.pinLockedUntilMs,
                                biometricEnabled = loaded.biometricUnlockEnabled &&
                                    BiometricHelper.isBiometricAvailable(this@MainActivity),
                                onBiometricRequest = {
                                    if (System.currentTimeMillis() < loaded.pinLockedUntilMs) return@LockScreen
                                    biometricSignal[0]?.cancel()
                                    biometricSignal[0] = BiometricHelper.promptBiometric(
                                        context = this@MainActivity,
                                        onSuccess = {
                                            decoyMode = false
                                            unlocked = true
                                            scope.launch { repo.resetPinFailures() }
                                        },
                                    )
                                },
                            ) { pin ->
                                if (System.currentTimeMillis() < loaded.pinLockedUntilMs) {
                                    return@LockScreen false
                                }
                                when (repo.verifyPinMode(pin, loaded)) {
                                    PinVerifyResult.REAL -> {
                                        decoyMode = false
                                        unlocked = true
                                        scope.launch { repo.resetPinFailures() }
                                        true
                                    }
                                    PinVerifyResult.DECOY -> {
                                        decoyMode = true
                                        unlocked = true
                                        scope.launch { repo.resetPinFailures() }
                                        true
                                    }
                                    PinVerifyResult.INVALID -> {
                                        scope.launch { repo.recordPinFailure() }
                                        false
                                    }
                                }
                            }
                        } else {
                            PicTagApp(
                                settings = loaded,
                                isDecoyMode = decoyMode,
                                incomingShareUris = sharedUris,
                                onConsumeShareUris = { pendingSharedUris.value = emptyList() },
                                onDarkThemeChange = { scope.launch { repo.setDarkTheme(it) } },
                                onLayoutChange = { scope.launch { repo.setLayout(it) } },
                                onGridColumnsChange = {
                                    scope.launch { repo.setGridColumns(it) }
                                },
                                onSortChange = { by, asc -> scope.launch { repo.setSort(by, asc) } },
                                onTouchParticlesChange = {
                                    scope.launch { repo.setTouchParticlesEnabled(it) }
                                },
                                onBiometricUnlockChange = {
                                    scope.launch { repo.setBiometricUnlockEnabled(it) }
                                },
                                onTaggingDefaultsChange = { transform ->
                                    scope.launch { repo.updateTaggingDefaults(transform) }
                                },
                                onFlagSecureChange = { scope.launch { repo.setFlagSecure(it) } },
                                onSetPin = { pin -> scope.launch { repo.setPin(pin) } },
                                onClearPin = {
                                    decoyMode = false
                                    scope.launch { repo.clearPin() }
                                },
                                onSetDecoyPin = { pin -> scope.launch { repo.setDecoyPin(pin) } },
                                onClearDecoyPin = { scope.launch { repo.clearDecoyPin() } },
                                onSetTagThreshold = { tagId, threshold ->
                                    scope.launch { repo.setTagThreshold(tagId, threshold) }
                                },
                                onAdjustTagThreshold = { tagId, defaultThreshold, delta ->
                                    scope.launch {
                                        repo.adjustTagThreshold(tagId, defaultThreshold, delta)
                                    }
                                },
                                onClearTagThresholds = { scope.launch { repo.clearTagThresholds() } },
                                onMergeTagThresholds = { incoming ->
                                    scope.launch { repo.mergeTagThresholds(incoming) }
                                },
                                onIgnoreSeriesSignatures = repo::ignoreSeriesSignatures,
                                onClearIgnoredSeriesSignatures = repo::clearIgnoredSeriesSignatures,
                                onTrashRetentionDaysChange = { days ->
                                    scope.launch { repo.setTrashRetentionDays(days) }
                                },
                                onOnboardingCompletedChange = { done ->
                                    scope.launch { repo.setOnboardingCompleted(done) }
                                },
                                onAlbumLayoutChange = { value ->
                                    scope.launch { repo.setAlbumLayout(value) }
                                },
                                onSerialHighPrecisionChange = { enabled ->
                                    scope.launch { repo.setSerialHighPrecision(enabled) }
                                },
                                onClearDepthCache = {
                                    val freed = DepthEstimator.clearCache(this)
                                    DepthEstimator.releaseSession()
                                    Toast.makeText(
                                        this,
                                        if (freed > 0) {
                                            "已清空 3D 景深缓存，释放 ${"%.1f".format(freed / 1024f / 1024f)} MB"
                                        } else {
                                            "3D 景深缓存本来就是空的"
                                        },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    freed
                                },
                                onPerformanceTierChange = { tier ->
                                    scope.launch { repo.setPerformanceTier(tier) }
                                },
                                onAlbumsMainLayoutChange = { layout ->
                                    scope.launch { repo.setAlbumsMainLayout(layout) }
                                },
                                onAlbumsGridColumnsChange = { columns ->
                                    scope.launch { repo.setAlbumsGridColumns(columns) }
                                },
                                onAlbumOrderIdsChange = { ids ->
                                    scope.launch { repo.setAlbumOrderIds(ids) }
                                },
                                onPrependAlbumOrderId = { id ->
                                    scope.launch { repo.prependAlbumOrderId(id) }
                                },
                                onAutoStackAlbumsInGalleryChange = { enabled ->
                                    scope.launch { repo.setAutoStackAlbumsInGallery(enabled) }
                                },
                                onAlbumStackDisabledChange = { id, disabled ->
                                    scope.launch { repo.setAlbumStackDisabled(id, disabled) }
                                },
                                onGridQuickFavoriteChange = { enabled ->
                                    scope.launch { repo.setGridQuickFavorite(enabled) }
                                },
                                onTranslateApiChange = { enabled, baseUrl, apiKey, model ->
                                    scope.launch { repo.setTranslateApi(enabled, baseUrl, apiKey, model) }
                                },
                            )
                        }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedUris(intent).takeIf { it.isNotEmpty() }?.let { incoming ->
            pendingSharedUris.value = incoming
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val result = LinkedHashSet<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (stream != null) result += stream
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                streams?.forEach { result += it }
            }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { result += it }
            }
        }
        return result.toList()
    }

    /**
     * Adaptive 60Hz–144Hz high-refresh display mode selector:
     * Queries Android 11+ `display?.supportedModes` (with legacy fallback) and locks onto the
     * highest native-resolution refresh rate (e.g. 144Hz / 120Hz / 90Hz) while remaining completely
     * compatible with standard 60Hz displays.
     */
    @Suppress("DEPRECATION")
    private fun requestMaxRefreshRate() {
        runCatching {
            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: windowManager.defaultDisplay
            } else {
                windowManager.defaultDisplay
            }
            val current = activeDisplay.mode
            val best = activeDisplay.supportedModes
                .asSequence()
                .filter {
                    it.physicalWidth == current.physicalWidth &&
                        it.physicalHeight == current.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = best.modeId
                preferredRefreshRate = best.refreshRate
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
            .launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
