package com.pictag.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.BuildConfig
import com.pictag.app.LauncherIconManager
import com.pictag.app.PickerGuard
import com.pictag.app.TransferUiState
import com.pictag.app.data.AppSettings
import com.pictag.app.data.OfflineModelCatalog
import com.pictag.app.data.PerformanceTier
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.StorageSlimPreview
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagRule
import com.pictag.app.data.TaggingAcceleration
import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingProfile
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.VaultStats
import com.pictag.app.data.displayFraction
import com.pictag.app.data.toTaggingOptions
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import com.pictag.app.ui.theme.spectralTextBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt

internal const val APP_VERSION_LABEL = BuildConfig.VERSION_NAME

private enum class SlimTaskKind {
    THUMBS,
    LARGE_PNG,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    settings: AppSettings,
    isDecoyMode: Boolean,
    tagCatalog: TagCatalog?,
    onDarkThemeChange: (Boolean) -> Unit,
    onLayoutChange: (String) -> Unit,
    onGridColumnsChange: (Int) -> Unit,
    onSortChange: (String, Boolean) -> Unit,
    onReshuffle: () -> Unit = {},
    onTouchParticlesChange: (Boolean) -> Unit = {},
    onClearDepthCache: () -> Long = { 0L },
    onSerialHighPrecisionChange: (Boolean) -> Unit = {},
    onPerformanceTierChange: (String) -> Unit = {},
    onBiometricUnlockChange: (Boolean) -> Unit = {},
    onFlagSecureChange: (Boolean) -> Unit,
    onSetPin: (String) -> Unit,
    onClearPin: () -> Unit,
    onSetDecoyPin: (String) -> Unit,
    onClearDecoyPin: () -> Unit,
    onTagPending: (TaggingSensitivity) -> Unit,
    onRetryFailedTagging: (TaggingSensitivity) -> Unit,
    taggingRunning: Boolean,
    taggingState: TransferUiState = TransferUiState(),
    onTaggingDefaultsChange: ((TaggingOptions) -> TaggingOptions) -> Unit,
    onSetTagThreshold: (String, Float?) -> Unit,
    onClearTagThresholds: () -> Unit,
    onDiagnose: () -> Unit,
    onClearDiagnostics: () -> Unit,
    diagnostics: String?,
    onResetAndRetag: (TaggingSensitivity, Boolean, Boolean) -> Unit,
    onRepairSubjects: (TaggingSensitivity) -> Unit = {},
    onResetAutoRating: () -> Unit = {},
    bottomNavSpace: Dp,
    isActivePage: Boolean = true,
    scrollToTopRequest: Int,
    onExportBackup: (Uri) -> Unit,
    vaultArchiveState: TransferUiState = TransferUiState(),
    onClearVaultArchiveMessage: () -> Unit = {},
    onExportVaultArchive: ((Uri, String) -> Unit)? = null,
    onRestoreVaultArchive: ((Uri, String) -> Unit)? = null,
    onOpenDuplicateScan: () -> Unit,
    vaultStats: VaultStats = VaultStats(),
    trashCount: Int = 0,
    onEmptyTrash: () -> Unit = {},
    onTrashRetentionDaysChange: (Int) -> Unit = {},
    maintenanceState: TransferUiState = TransferUiState(),
    onSlimHistoricalThumbs: () -> Unit = {},
    onArchiveLargePngs: () -> Unit = {},
    onLoadSlimPreview: (suspend () -> StorageSlimPreview)? = null,
    onBackfillMissingAiFeatures: () -> Unit = {},
    missingSearchCount: Int? = null,
    onReplayOnboarding: () -> Unit = {},
    autoStackAlbumsInGallery: Boolean = true,
    gridQuickFavorite: Boolean = false,
    onAutoStackAlbumsInGalleryChange: (Boolean) -> Unit = {},
    onGridQuickFavoriteChange: (Boolean) -> Unit = {},
    onTranslateApiChange: (Boolean, String, String, String) -> Unit = { _, _, _, _ -> },
) {
    val context = LocalContext.current
    val settingsRepo = remember(context) { SettingsRepository(context) }
    val taggingDefaults = remember(settings) { settings.toTaggingOptions() }
    var pendingDensity by remember(isDecoyMode) { mutableStateOf<TaggingSensitivity?>(null) }
    val selectedDensity = pendingDensity ?: taggingDefaults.sensitivity
    LaunchedEffect(taggingDefaults.sensitivity) {
        if (pendingDensity == taggingDefaults.sensitivity) pendingDensity = null
    }
    val audioPrefs = remember {
        context.getSharedPreferences("pictag_player", Context.MODE_PRIVATE)
    }
    var audioMode by remember {
        mutableStateOf(audioPrefs.getString("audio_mode", "mute") ?: "mute")
    }
    var showPinDialog by remember { mutableStateOf(false) }
    var showDecoyPinDialog by remember { mutableStateOf(false) }
    var showRemoveDialog by remember { mutableStateOf(false) }
    var showRemoveDecoyDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var resetClearMode by remember { mutableStateOf(false) }
    var resetClearManual by remember { mutableStateOf(false) }
    // Step 2 of the strong confirmation lives inside the same AlertDialog (never stack two dialogs).
    var resetConfirmStep by remember { mutableStateOf(false) }
    var showRepairDialog by remember { mutableStateOf(false) }
    var showResetAutoRatingDialog by remember { mutableStateOf(false) }
    var showLauncherDialog by remember { mutableStateOf(false) }
    var showThresholdManager by remember { mutableStateOf(false) }
    var showLocalAliases by remember(isDecoyMode) { mutableStateOf(false) }
    var launcherKey by remember { mutableStateOf(LauncherIconManager.currentKey(context)) }
    var showCustomShortcutDialog by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customIconUri by remember { mutableStateOf<Uri?>(null) }
    var customIconBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var customIconSaving by remember { mutableStateOf(false) }
    var customShortcutError by remember { mutableStateOf<String?>(null) }

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        PickerGuard.active = false
        if (uri != null) onExportBackup(uri)
    }

    var showExportVaultDialog by remember { mutableStateOf(false) }
    var vaultPass1 by remember { mutableStateOf("") }
    var vaultPass2 by remember { mutableStateOf("") }
    var vaultPassError by remember { mutableStateOf<String?>(null) }
    var pendingExportPass by remember { mutableStateOf("") }

    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var lastFailedRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var restorePass by remember { mutableStateOf("") }
    var restorePassError by remember { mutableStateOf<String?>(null) }
    var showExportVaultPwd by remember { mutableStateOf(false) }
    var showRestoreVaultPwd by remember { mutableStateOf(false) }
    LaunchedEffect(vaultArchiveState.running, vaultArchiveState.message) {
        if (vaultArchiveState.running) return@LaunchedEffect
        val msg = vaultArchiveState.message ?: return@LaunchedEffect
        val uri = lastFailedRestoreUri ?: return@LaunchedEffect
        if (msg.contains("密码") && (msg.contains("失败") || msg.contains("错误") || msg.contains("不正确"))) {
            lastFailedRestoreUri = null
            restorePass = ""
            restorePassError = msg
            pendingRestoreUri = uri
        } else if (msg.contains("成功") || (msg.contains("恢复") && !msg.contains("失败") && !msg.contains("错误"))) {
            lastFailedRestoreUri = null
        }
    }
    var showEmptyTrashDialog by remember { mutableStateOf(false) }
    var activeSlimSheet by remember { mutableStateOf<SlimTaskKind?>(null) }
    var showDiagnosticLog by remember { mutableStateOf(false) }
    var showFullDisclaimer by remember { mutableStateOf(false) }
    var depthCacheCleared by remember { mutableStateOf(0L) }

    val vaultExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        PickerGuard.active = false
        val pass = pendingExportPass
        pendingExportPass = ""
        if (uri != null && pass.isNotEmpty() && onExportVaultArchive != null) {
            onExportVaultArchive(uri, pass)
        }
    }
    val vaultRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        PickerGuard.active = false
        if (uri != null) {
            restorePass = ""
            restorePassError = null
            lastFailedRestoreUri = null
            pendingRestoreUri = uri
        }
    }
    val customIconPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) customIconUri = uri
    }
    LaunchedEffect(customIconUri) {
        val uri = customIconUri ?: return@LaunchedEffect
        customIconSaving = true
        val bitmap = withContext(Dispatchers.IO) {
            LauncherIconManager.saveCustomIcon(context, uri)
        }
        if (bitmap != null) customIconBitmap = bitmap
        customIconSaving = false
    }
    var pin1 by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var decoy1 by remember { mutableStateOf("") }
    var decoy2 by remember { mutableStateOf("") }
    var decoyError by remember { mutableStateOf<String?>(null) }

    val settingsListState = rememberLazyListState()
    val smoothParallax = rememberSmoothScrollParallax()
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest > 0) settingsListState.animateScrollToItem(0)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactPageHeader(title = "设置", activeParticles = isActivePage)
        LazyColumn(
            state = settingsListState,
            contentPadding = PaddingValues(
                start = PicTagTokens.l,
                top = PicTagTokens.s,
                end = PicTagTokens.l,
                bottom = bottomNavSpace,
            ),
            verticalArrangement = Arrangement.spacedBy(PicTagTokens.m),
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 840.dp)
                .fillMaxWidth()
                .weight(1f)
                .nestedScroll(smoothParallax.connection)
                .testTag("settings-page"),
        ) {
            item(key = "overview") {
                VaultOverview(
                    stats = vaultStats,
                    isActivePage = isActivePage,
                    retagging = taggingState.running && taggingState.retagging,
                    retagProcessed = taggingState.processed,
                    retagTotal = taggingState.total,
                )
            }

            item(key = "appearance_player") {
                val layoutShort = when (settings.layout) {
                    "grid" -> "方格 ${settings.gridColumns}列"
                    "list" -> "列表"
                    else -> "瀑布流 ${settings.gridColumns}列"
                }
                val audioShort = when (audioMode) {
                    "sound" -> "有声"
                    "last" -> "记忆"
                    else -> "静音"
                }
                CollapsibleSettingsCard(
                    icon = Icons.Default.Palette,
                    title = "外观与播放",
                    summary = "${if (settings.darkTheme) "深色" else "浅色"} · $layoutShort · 视频$audioShort",
                ) {
                    SettingsSwitchRow(
                        title = "深色模式",
                        subtitle = null,
                        checked = settings.darkTheme,
                        onCheckedChange = onDarkThemeChange,
                    )
                    SettingsSwitchRow(
                        title = "触控粒子动效",
                        subtitle = null,
                        checked = settings.touchParticlesEnabled,
                        onCheckedChange = onTouchParticlesChange,
                    )
                    SettingsSwitchRow(
                        title = "首页折叠相册",
                        subtitle = "同一相册的图片合成一叠",
                        checked = autoStackAlbumsInGallery,
                        onCheckedChange = onAutoStackAlbumsInGalleryChange,
                    )
                    SettingsSwitchRow(
                        title = "网格快捷收藏",
                        subtitle = "在卡片上显示收藏按钮",
                        checked = gridQuickFavorite,
                        onCheckedChange = onGridQuickFavoriteChange,
                    )
                    Text(
                        "视频默认声音",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                    )
                    AntigravitySegmentedTrack(
                        options = listOf(
                            "mute" to "静音",
                            "sound" to "有声",
                            "last" to "记忆上次",
                        ),
                        selected = audioMode,
                        onSelect = {
                            audioMode = it
                            audioPrefs.edit().putString("audio_mode", it).apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item(key = "security") {
                CollapsibleSettingsCard(
                    icon = Icons.Default.Lock,
                    title = "密码与隐私",
                    summary = "${if (settings.lockEnabled) "启动锁已开" else "未设密码"} · ${if (settings.flagSecure) "防截屏已开" else "允许截屏"}",
                ) {
                    SettingsSwitchRow(
                        title = "防截屏与后台模糊",
                        subtitle = "禁止截屏和录屏，隐藏后台预览",
                        checked = settings.flagSecure,
                        onCheckedChange = onFlagSecureChange,
                    )
                    if (!isDecoyMode) {
                        SettingsNavRow(
                            icon = Icons.Default.Lock,
                            title = if (settings.lockEnabled) "修改启动密码" else "设置启动密码",
                            subtitle = if (settings.lockEnabled) {
                                "每次打开或切回需验证"
                            } else {
                                "点击开启密码保护"
                            },
                            onClick = { showPinDialog = true },
                        )
                        if (settings.lockEnabled) {
                            val hasBiometric = remember(context) { BiometricHelper.isBiometricAvailable(context) }
                            if (hasBiometric) {
                                SettingsSwitchRow(
                                    title = "指纹 / 面容解锁",
                                    subtitle = "仅进入真实图库",
                                    checked = settings.biometricUnlockEnabled,
                                    onCheckedChange = onBiometricUnlockChange,
                                )
                            }
                            SettingsNavRow(
                                icon = Icons.Default.Security,
                                title = if (settings.decoyPinHash != null) "修改伪装密码" else "设置伪装密码",
                                subtitle = if (settings.decoyPinHash != null) {
                                    "输入伪装密码进入空白图库"
                                } else {
                                    "紧急时输入假密码打开空图库"
                                },
                                onClick = { showDecoyPinDialog = true },
                            )
                            Row(
                                modifier = Modifier.padding(start = 44.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(onClick = { showRemoveDialog = true }) {
                                    Text("关闭启动密码", color = MaterialTheme.colorScheme.error)
                                }
                                if (settings.decoyPinHash != null) {
                                    TextButton(onClick = { showRemoveDecoyDialog = true }) {
                                        Text("清除伪装密码")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!isDecoyMode) {
                item(key = "auto_tagging") {
                    val modeShort = when (taggingDefaults.mode) {
                        TaggingMode.FAST -> "快速"
                        TaggingMode.HIGH -> "精细"
                        TaggingMode.CASCADE -> "智能"
                    }
                    val profileShort = when (taggingDefaults.profile) {
                        TaggingProfile.AUTO -> "自动"
                        TaggingProfile.FURRY -> "兽人"
                        TaggingProfile.ANIME -> "二次元"
                    }
                    val activeTagging = taggingRunning || taggingState.running
                    val pct = taggingState.displayFraction?.let { (it * 100f).toInt() }
                    val percentLabel = pct?.let { "$it%" } ?: "估算中"
                    val statusShort = when {
                        activeTagging && taggingState.paused && taggingState.failedCount > 0 ->
                            "已暂停 · 失败 ${taggingState.failedCount}"
                        activeTagging && taggingState.paused -> "已暂停"
                        activeTagging && taggingState.failedCount > 0 -> "打标中 · $percentLabel · 失败 ${taggingState.failedCount}"
                        activeTagging -> "打标中 · $percentLabel"
                        vaultStats.pendingCount > 0 -> "待处理 ${vaultStats.pendingCount}"
                        else -> "已就绪"
                    }
                    CollapsibleSettingsCard(
                        icon = Icons.Default.AutoAwesome,
                        title = "AI 自动打标",
                        summary = "$modeShort · $profileShort · ${selectedDensity.densityLabel()} · $statusShort",
                    ) {
                    // ── 性能分级：自动 / 低 / 中 / 高 ────────────────────────────
                    val activeTier = remember(settings.performanceTier) {
                        PerformanceTier.fromKey(settings.performanceTier)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "性能分级",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        // 档位 → 模型展示名（Arcana-Matto Lite / Arcana-Matto / +Fortuna）
                        Text(
                            activeTier.displayName(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AntigravitySegmentedTrack(
                        options = PerformanceTier.ordered.map { it.key to it.label },
                        selected = activeTier.key,
                        onSelect = { key -> onPerformanceTierChange(key) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = activeTier.description(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (activeTier == PerformanceTier.AUTO) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
                    )
                    // 二级补标模型（Camie，GPL-3.0）已在 1.2.9 移除，"串行高精"开关不再产生任何行为，
                    // 这里只保留设置项以兼容老用户，不再展示无效开关。
                        val failSuffix = if (taggingState.failedCount > 0) {
                            " · 失败 ${taggingState.failedCount} 项"
                        } else {
                            ""
                        }
                        PrismaticActionButton(
                            text = when {
                                activeTagging && taggingState.paused -> "打标已暂停$failSuffix"
                                activeTagging -> if (taggingState.total > 0) {
                                    "正在打标 ${taggingState.processed}/${taggingState.total} ($percentLabel)$failSuffix"
                                } else {
                                    "正在加载模型与识别…$failSuffix"
                                }
                                vaultStats.pendingCount > 0 -> "开始打标（${vaultStats.pendingCount} 项待处理）"
                                else -> "检查并打标未识别作品"
                            },
                            onClick = { onTagPending(selectedDensity) },
                            enabled = !activeTagging,
                            activeOrbit = isActivePage,
                            modifier = Modifier.fillMaxWidth().testTag("start-settings-tagging"),
                        )
                        if (vaultStats.failedCount > 0) {
                            TextButton(onClick = { onRetryFailedTagging(selectedDensity) }, enabled = !activeTagging) {
                                Text("重试 ${vaultStats.failedCount} 项打标失败作品")
                            }
                        }
                        if (activeTagging) {
                            Spacer(Modifier.height(10.dp))
                            AntigravityProgressBar(
                                progress = taggingState.displayFraction,
                                paused = taggingState.paused,
                                height = 8.dp,
                            )
                            val baseStage = taggingState.stage.ifBlank { taggingState.label.ifBlank { "正在离线处理…" } }
                            val progressNote = if (taggingState.failedCount > 0 && "失败" !in baseStage) {
                                "$baseStage · 失败 ${taggingState.failedCount} 项（已跳过，继续打标）"
                            } else {
                                baseStage
                            }
                            Text(
                                text = progressNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        val lifecycleOwner = LocalLifecycleOwner.current
                        val pm = remember(context) {
                            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        }
                        var ignoringBatteryOpt by remember(context) {
                            mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true)
                        }
                        DisposableEffect(lifecycleOwner, context) {
                            val observer = LifecycleEventObserver { _, event ->
                                if (event == Lifecycle.Event.ON_RESUME) {
                                    ignoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
                                }
                            }
                            lifecycleOwner.lifecycle.addObserver(observer)
                            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                        }
                        val isXiaomiDevice = remember(context) { isXiaomiFamilyDevice(context) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isXiaomiDevice && ignoringBatteryOpt ->
                                            "已解除系统限制，仍需放行小米省电策略"
                                        isXiaomiDevice ->
                                            "受小米省电限制，切后台可能暂停"
                                        ignoringBatteryOpt ->
                                            "允许后台打标"
                                        else ->
                                            "受省电限制，锁屏可能中断"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        isXiaomiDevice -> MaterialTheme.colorScheme.tertiary
                                        ignoringBatteryOpt -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.error
                                    },
                                )
                                if (isXiaomiDevice) {
                                    Text(
                                        text = "选择「省电策略 → 无限制」，再锁定最近任务里的应用卡片。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                            TextButton(
                                onClick = { openBatteryUnrestrictedSettings(context, isXiaomiDevice) },
                            ) {
                                Text(
                                    when {
                                        isXiaomiDevice -> "去设置"
                                        ignoringBatteryOpt -> "省电设置"
                                        else -> "去设置"
                                    },
                                )
                            }
                        }
                        Text(
                            "识别模式",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                        )
                        AntigravitySegmentedTrack(
                            options = listOf(
                                TaggingMode.FAST to "快速",
                                TaggingMode.CASCADE to "智能",
                                TaggingMode.HIGH to "精细",
                            ),
                            selected = taggingDefaults.mode,
                            onSelect = { choice -> onTaggingDefaultsChange { it.copy(mode = choice) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SettingsHint(
                            when (taggingDefaults.mode) {
                                TaggingMode.FAST -> "仅识别全图，速度最快"
                                TaggingMode.CASCADE -> "长图或识别不确定时补看细节"
                                TaggingMode.HIGH -> "多看局部，细节更准"
                            },
                        )

                        Text(
                            "画风偏好",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                        )
                        AntigravitySegmentedTrack(
                            options = listOf(
                                TaggingProfile.AUTO to "自动",
                                TaggingProfile.FURRY to "兽人",
                                TaggingProfile.ANIME to "二次元",
                            ),
                            selected = taggingDefaults.profile,
                            onSelect = { choice -> onTaggingDefaultsChange { it.copy(profile = choice) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (taggingDefaults.profile == TaggingProfile.FURRY) {
                            SettingsHint("优先识别物种和毛色")
                        }

                        TagDensitySelector(
                            selected = selectedDensity,
                            onSelect = { choice ->
                                if (choice != selectedDensity) {
                                    pendingDensity = choice
                                    onTaggingDefaultsChange { it.copy(sensitivity = choice) }
                                }
                            },
                        )

                        AnimatedTagCountSlider(
                            value = taggingDefaults.automaticTagLimit,
                            onValueChange = { choice -> onTaggingDefaultsChange { it.copy(automaticTagLimit = choice) } },
                            modifier = Modifier.padding(top = 10.dp),
                        )
                        SettingsSwitchRow(
                            title = "兽人细节增强",
                            subtitle = "兽人图库专用（实验）；普通插画库建议保持关闭",
                            checked = taggingDefaults.enableFurryJtp,
                            onCheckedChange = { choice ->
                                onTaggingDefaultsChange { it.copy(enableFurryJtp = choice) }
                            },
                        )
                        SettingsSwitchRow(
                            title = "识别动漫角色名",
                            subtitle = "关闭可减少对原创角色的误认",
                            checked = taggingDefaults.includeCharacterTags,
                            onCheckedChange = { choice ->
                                onTaggingDefaultsChange { it.copy(includeCharacterTags = choice) }
                            },
                        )

                        ExpandableSection(
                            title = "高级与排错",
                            subtitle = "阈值、加速、重打标签",
                        ) {
                            if (!isDecoyMode && tagCatalog != null) {
                                SettingsNavRow(
                                    icon = Icons.Default.Tune,
                                    title = "本地搜索别名",
                                    subtitle = "添加、撤销或导出常用叫法",
                                    onClick = { showLocalAliases = true },
                                )
                            }
                            SettingsNavRow(
                                icon = Icons.Default.Tune,
                                title = "单标签灵敏度",
                                subtitle = if (settings.tagThresholds.isEmpty()) {
                                    "调整特定标签出现难易度"
                                } else {
                                    "已微调 ${settings.tagThresholds.size} 个标签"
                                },
                                onClick = { showThresholdManager = true },
                            )
                            Text(
                                "R18 判定灵敏度", style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                            AntigravitySegmentedTrack(
                                options = listOf(0.65f to "减少误判", 0.50f to "均衡", 0.40f to "减少漏判"),
                                selected = com.pictag.app.data.BinaryRating.threshold(settings.tagThresholds),
                                onSelect = { threshold ->
                                    onSetTagThreshold(com.pictag.app.data.BinaryRating.SETTING, threshold.takeUnless { it == 0.5f })
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "按真人、插画、漫画和 3D 等画面类型分流复核，视频会检查相邻帧。旧作品需重新打标，手动分级会保留。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                            OutlinedButton(
                                onClick = { showResetAutoRatingDialog = true },
                                enabled = !taggingRunning,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("重置自动分级") }
                            Text(
                                "清除全库自动 R18 判定并恢复为全年龄；手动分级、标签、屏蔽词、收藏和相册不受影响。之后可重新打标生成新结果。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                            )
                            Text(
                                "芯片加速",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                            )
                            AntigravitySegmentedTrack(
                                options = listOf(
                                    TaggingAcceleration.CPU to "标准兼容",
                                    TaggingAcceleration.NNAPI to "系统加速",
                                    TaggingAcceleration.QNN to "骁龙加速",
                                ),
                                selected = taggingDefaults.acceleration,
                                onSelect = { choice ->
                                    onTaggingDefaultsChange { it.copy(acceleration = choice) }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SettingsSwitchRow(
                                title = "多线程提速",
                                subtitle = "多核并行处理（推荐开启）",
                                checked = taggingDefaults.optimizeGraph,
                                onCheckedChange = { choice ->
                                    onTaggingDefaultsChange { it.copy(optimizeGraph = choice) }
                                },
                            )
                            Text(
                                "视频抽帧",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Text(
                                "固定按每秒 1 帧采样：极短素材至少 3 帧，长视频最多 240 个基础帧；长视频还会按场景变化补充少量帧。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                            Text(
                                when {
                                    taggingRunning -> "任务进行中，完成后会更新索引状态"
                                    missingSearchCount == null -> "空闲时会自动检查并补全已打标项目的搜图索引"
                                    missingSearchCount == 0 -> "已打标项目的搜图索引已完整"
                                    else -> "还有 $missingSearchCount 项待补全，原有标签和分级会保留"
                                }, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onBackfillMissingAiFeatures,
                                    enabled = !taggingRunning,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp),
                                ) {
                                    Text("补全搜图索引", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = onDiagnose,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp),
                                ) {
                                    Text("诊断最近一项", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            OutlinedButton(
                                onClick = { showRepairDialog = true },
                                enabled = !taggingRunning,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) { Text("仅修复分级、人物和物种") }
                            DangerZone(
                                description = "逐项更新自动标签，保留人工标签、屏蔽词和手动分级。",
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        resetClearMode = false
                                        resetClearManual = false
                                        resetConfirmStep = false
                                        showResetDialog = true
                                    },
                                    enabled = !taggingRunning,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 44.dp),
                                ) { Text("重新自动打标全部") }
                            }
                        }
                    }
                }
            }

            item(key = "launcher_icon") {
                val currentPreset = LauncherIconManager.presets
                    .firstOrNull { it.key == launcherKey }
                    ?: LauncherIconManager.presets.first()
                val presetName = context.getString(currentPreset.labelRes)
                CollapsibleSettingsCard(
                    icon = Icons.Default.Apps,
                    title = "桌面图标伪装",
                    summary = "当前：$presetName",
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(currentPreset.iconRes),
                            contentDescription = null,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                "当前显示：$presetName",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "仅改桌面外观，不影响图库内容",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { showLauncherDialog = true },
                            shape = CircleShape,
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        ) { Text("更换预设") }
                        OutlinedButton(
                            onClick = {
                                customName = LauncherIconManager.customName(context)
                                customIconBitmap = LauncherIconManager.loadCustomIcon(context)
                                customIconUri = null
                                customShortcutError = null
                                showCustomShortcutDialog = true
                            },
                            shape = CircleShape,
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        ) { Text("自定义图标") }
                    }
                }
            }

            if (!isDecoyMode) {
                item(key = "data_cleanup") {
                    CollapsibleSettingsCard(
                        icon = Icons.Default.Storage,
                        title = "备份与空间清理",
                        summary = if (trashCount > 0) "换机备份 · 回收站 $trashCount 项" else "换机备份 · 去重 · 空间瘦身",
                    ) {
                        Text(
                            "换机加密备份 (.ptvault)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "用密码打包全部媒体、标签与收藏夹",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        if (vaultArchiveState.running) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp),
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        vaultArchiveState.label.ifBlank { "正在处理加密归档…" },
                                        style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                    )
                                    AntigravityProgressBar(
                                        progress = vaultArchiveState.displayFraction,
                                        height = 6.dp,
                                    )
                                }
                            }
                        }
                        vaultArchiveState.message?.let { msg ->
                            val isArchiveError = msg.contains("失败") || msg.contains("错误") || msg.contains("不正确")
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp),
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = if (isArchiveError) {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isArchiveError) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = onClearVaultArchiveMessage) {
                                        Text("关闭")
                                    }
                                }
                            }
                        }
                        if (onExportVaultArchive != null && onRestoreVaultArchive != null) {
                            Spacer(Modifier.height(10.dp))
                            PrismaticActionButton(
                                text = "导出整库加密备份",
                                enabled = !vaultArchiveState.running,
                                activeOrbit = isActivePage,
                                onClick = {
                                    vaultPass1 = ""
                                    vaultPass2 = ""
                                    vaultPassError = null
                                    showExportVaultDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        PickerGuard.active = true
                                        vaultRestoreLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = !vaultArchiveState.running,
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                ) {
                                    Text("从备份包恢复", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = {
                                        PickerGuard.active = true
                                        backupLauncher.launch("pictag-tags-${System.currentTimeMillis()}.json")
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                ) {
                                    Text("仅导出标签 JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Text(
                                "电脑 USB 传输包位于 Download/PicTagUSB 目录（.ptvault）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        } else {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    PickerGuard.active = true
                                    backupLauncher.launch("pictag-tags-${System.currentTimeMillis()}.json")
                                },
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text("仅导出标签 JSON")
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        Text(
                            "空间清理与无损瘦身",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        if (maintenanceState.running) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    maintenanceState.label.ifBlank { "正在优化本地存储…" },
                                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                )
                                AntigravityProgressBar(
                                    progress = maintenanceState.displayFraction,
                                    height = 6.dp,
                                )
                            }
                        } else if (!maintenanceState.message.isNullOrBlank()) {
                            Text(
                                maintenanceState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsActionCard(
                                icon = Icons.Default.ContentCopy,
                                title = "精确查重",
                                subtitle = "查看字节或规范化像素一致的作品",
                                onClick = onOpenDuplicateScan,
                            )
                            SettingsActionCard(
                                icon = Icons.Default.BugReport,
                                title = "诊断日志",
                                subtitle = "查看最近 200 行 / 复制 / 分享 .log / 清空",
                                onClick = { showDiagnosticLog = true },
                            )
                            SettingsActionCard(
                                icon = Icons.Default.ViewInAr,
                                title = "清空 3D 景深缓存",
                                subtitle = "删除已生成的深度图缓存（下次开启 3D 空间会重新计算）",
                                onClick = { depthCacheCleared = onClearDepthCache() },
                            )
                            SettingsActionCard(
                                icon = Icons.Default.PhotoLibrary,
                                title = "旧缩略图瘦身",
                                subtitle = "压缩列表预览小图，原图与视频不变",
                                enabled = !maintenanceState.running,
                                onClick = { activeSlimSheet = SlimTaskKind.THUMBS },
                            )
                            SettingsActionCard(
                                icon = Icons.Default.Image,
                                title = "大图省空间转 WebP",
                                subtitle = "将 ≥2 MB 的 PNG 原图转为高画质 WebP",
                                enabled = !maintenanceState.running,
                                onClick = { activeSlimSheet = SlimTaskKind.LARGE_PNG },
                            )
                        }

                        Spacer(Modifier.height(14.dp))
                        Text(
                            "回收站自动清理",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        val selectedRetention = when {
                            settings.trashRetentionDays <= 7 -> 7
                            settings.trashRetentionDays <= 15 -> 15
                            else -> 30
                        }
                        AntigravitySegmentedTrack(
                            options = listOf(
                                7 to "7 天",
                                15 to "15 天",
                                30 to "30 天",
                            ),
                            selected = selectedRetention,
                            onSelect = onTrashRetentionDaysChange,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (trashCount > 0) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { showEmptyTrashDialog = true },
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text(
                                    "立即清空回收站 ($trashCount 项)",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "translate_api") {
                var apiEnabled by remember(settings.translateApiEnabled) { mutableStateOf(settings.translateApiEnabled) }
                var apiBaseUrl by remember(settings.translateApiBaseUrl) { mutableStateOf(settings.translateApiBaseUrl) }
                var apiKey by remember(settings.translateApiKey) { mutableStateOf(settings.translateApiKey) }
                var apiModel by remember(settings.translateApiModel) { mutableStateOf(settings.translateApiModel) }
                var showApiKey by remember { mutableStateOf(false) }
                var testingConnection by remember { mutableStateOf(false) }
                var testResult by remember { mutableStateOf<com.pictag.app.data.ConnectionTestResult?>(null) }
                var queryingBalance by remember { mutableStateOf(false) }
                var balanceResult by remember { mutableStateOf<com.pictag.app.data.BalanceResult?>(null) }
                var translateCacheBytes by remember {
                    mutableStateOf(com.pictag.app.data.ImageTranslator.cacheSize(context))
                }
                val draftKeysByUrl = remember {
                    androidx.compose.runtime.mutableStateMapOf<String, String>()
                }
                LaunchedEffect(settings.translateApiSavedKeys) {
                    settings.translateApiSavedKeys.forEach { (k, v) ->
                        if (k !in draftKeysByUrl) draftKeysByUrl[k] = v
                    }
                }
                val apiScope = rememberCoroutineScope()
                val matchedPreset = remember(apiBaseUrl) {
                    val norm = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                    com.pictag.app.data.OnlineVlmTranslator.PRESETS.firstOrNull {
                        norm.isNotEmpty() && it.baseUrl.equals(norm, ignoreCase = true)
                    }
                }

                CollapsibleSettingsCard(
                    icon = Icons.Default.AutoAwesome,
                    title = "在线视觉翻译 API（可选）",
                    summary = if (settings.translateApiEnabled && settings.translateApiModel.isNotBlank()) {
                        "已开启 · ${settings.translateApiModel}"
                    } else {
                        "已关闭 · 默认纯离线"
                    },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "开启后将完全由在线视觉模型直接识图并翻译（DeepSeek 请选 deepseek-flash，MiniMax 请选 MiniMax-M3.1-Flash / M4）。各厂商 API Key 会按接口地址自动分别保存在本机，切换模型/厂商时自动回填，无需重复去官网生成。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp,
                        )
                        SettingsSwitchRow(
                            title = "启用在线视觉翻译 API",
                            subtitle = "仅在看图页点击翻译时请求所填接口",
                            checked = apiEnabled,
                            onCheckedChange = {
                                apiEnabled = it
                                onTranslateApiChange(
                                    it,
                                    com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl),
                                    apiKey,
                                    apiModel,
                                )
                            },
                        )

                        Text(
                            "快捷选择厂商（支持视觉识图）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        com.pictag.app.data.OnlineVlmRegion.entries.forEach { region ->
                            val presets = com.pictag.app.data.OnlineVlmTranslator.PRESETS.filter { it.region == region }
                            if (presets.isNotEmpty()) {
                                Text(
                                    region.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    presets.forEach { preset ->
                                        val selected = matchedPreset?.id == preset.id
                                        val hasSavedKey = (draftKeysByUrl[preset.baseUrl]
                                            ?: settings.translateApiSavedKeys[preset.baseUrl])?.isNotBlank() == true
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                val prevNorm = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                                                if (prevNorm.isNotBlank() && apiKey.isNotBlank()) {
                                                    draftKeysByUrl[prevNorm] = apiKey.trim()
                                                }
                                                apiBaseUrl = preset.baseUrl
                                                apiModel = preset.defaultModel
                                                apiKey = draftKeysByUrl[preset.baseUrl]
                                                    ?: settings.translateApiSavedKeys[preset.baseUrl]
                                                    ?: ""
                                                testResult = null
                                                balanceResult = null
                                            },
                                            label = {
                                                Text(
                                                    if (hasSavedKey) "${preset.name} · 已存" else preset.name,
                                                    fontSize = 12.sp,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        matchedPreset?.note?.takeIf { it.isNotBlank() }?.let { note ->
                            Text(
                                note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        OutlinedTextField(
                            value = apiBaseUrl,
                            onValueChange = {
                                apiBaseUrl = it
                                testResult = null
                                balanceResult = null
                            },
                            label = { Text("接口地址 (Base URL)") },
                            placeholder = { Text("例如 https://api.deepseek.com/v1") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = {
                                apiKey = it
                                val norm = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                                if (norm.isNotBlank()) {
                                    draftKeysByUrl[norm] = it.trim()
                                }
                                testResult = null
                                balanceResult = null
                            },
                            label = {
                                Text(
                                    if (matchedPreset?.requiresApiKey == false ||
                                        com.pictag.app.data.OnlineVlmTranslator.isLocalBaseUrl(apiBaseUrl)
                                    ) {
                                        "API Key（本机服务可留空）"
                                    } else {
                                        "API Key"
                                    },
                                )
                            },
                            placeholder = { Text("sk-...") },
                            singleLine = true,
                            visualTransformation = if (showApiKey) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                TextButton(onClick = { showApiKey = !showApiKey }) {
                                    Text(if (showApiKey) "隐藏" else "显示", fontSize = 12.sp)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = apiModel,
                            onValueChange = {
                                apiModel = it
                                testResult = null
                            },
                            label = { Text("模型名称") },
                            placeholder = { Text("例如 deepseek-flash / MiniMax-M3.1-Flash") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        matchedPreset?.suggestedModels?.takeIf { it.size > 1 }?.let { models ->
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                models.forEach { m ->
                                    FilterChip(
                                        selected = apiModel.trim() == m,
                                        onClick = {
                                            apiModel = m
                                            testResult = null
                                        },
                                        label = { Text(m, fontSize = 11.sp) },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (testingConnection) return@OutlinedButton
                                    val normalized = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                                    if (normalized.isNotBlank()) apiBaseUrl = normalized
                                    testingConnection = true
                                    testResult = null
                                    apiScope.launch {
                                        val cfg = com.pictag.app.data.OnlineVlmConfig(
                                            enabled = true,
                                            baseUrl = normalized,
                                            apiKey = apiKey.trim(),
                                            model = apiModel.trim(),
                                        )
                                        val res = com.pictag.app.data.OnlineVlmTranslator.testConnection(cfg)
                                        testResult = res
                                        testingConnection = false
                                        if (res.success) {
                                            queryingBalance = true
                                            balanceResult = com.pictag.app.data.OnlineVlmTranslator.queryBalance(cfg)
                                            queryingBalance = false
                                        }
                                    }
                                },
                                enabled = !testingConnection,
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            ) {
                                if (testingConnection) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("测试中…", maxLines = 1)
                                } else {
                                    Text("测试连通性", maxLines = 1)
                                }
                            }
                            Button(
                                onClick = {
                                    val normalized = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                                    apiBaseUrl = normalized
                                    if (normalized.isNotBlank() && apiKey.isNotBlank()) {
                                        draftKeysByUrl[normalized] = apiKey.trim()
                                    }
                                    onTranslateApiChange(apiEnabled, normalized, apiKey, apiModel)
                                    Toast.makeText(context, "已保存翻译 API 配置", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            ) {
                                Text("保存配置", maxLines = 1)
                            }
                        }

                        testResult?.let { res ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = if (res.success) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                                },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = res.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = if (res.success) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        },
                                    )
                                    if (res.detail.isNotBlank()) {
                                        Text(
                                            text = res.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (res.success) {
                                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                            },
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        // ── 余额查询与显示 ──
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = when {
                                            queryingBalance -> "正在查询账户余额…"
                                            balanceResult != null -> balanceResult!!.summary
                                            else -> "账户余额：点击右侧查询（支持 DeepSeek / 硅基流动 / Kimi / OpenRouter）"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (balanceResult?.success == true) FontWeight.Medium else FontWeight.Normal,
                                        color = when {
                                            balanceResult?.success == true -> MaterialTheme.colorScheme.primary
                                            balanceResult != null && balanceResult!!.supported && !balanceResult!!.success ->
                                                MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    balanceResult?.detail?.takeIf { it.isNotBlank() }?.let { d ->
                                        Text(
                                            text = d,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                TextButton(
                                    enabled = !queryingBalance,
                                    onClick = {
                                        val normalized = com.pictag.app.data.OnlineVlmTranslator.normalizeBaseUrl(apiBaseUrl)
                                        if (normalized.isNotBlank()) apiBaseUrl = normalized
                                        queryingBalance = true
                                        apiScope.launch {
                                            balanceResult = com.pictag.app.data.OnlineVlmTranslator.queryBalance(
                                                com.pictag.app.data.OnlineVlmConfig(
                                                    enabled = true,
                                                    baseUrl = normalized,
                                                    apiKey = apiKey.trim(),
                                                    model = apiModel.trim(),
                                                ),
                                            )
                                            queryingBalance = false
                                        }
                                    },
                                ) {
                                    Text(if (queryingBalance) "查询中" else "查余额", fontSize = 12.sp)
                                }
                            }
                        }

                        // ── 已保存的 API Key 列表（换模型/换厂商无需重新生成）──
                        if (settings.translateApiSavedKeys.isNotEmpty()) {
                            Text(
                                "已保存的 API Key（点击可快速切换）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                settings.translateApiSavedKeys.forEach { (savedUrl, savedKey) ->
                                    val presetMatch = com.pictag.app.data.OnlineVlmTranslator.PRESETS.firstOrNull {
                                        it.baseUrl.equals(savedUrl, ignoreCase = true)
                                    }
                                    val masked = if (savedKey.length <= 10) {
                                        "••••"
                                    } else {
                                        "${savedKey.take(5)}••••${savedKey.takeLast(4)}"
                                    }
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = presetMatch?.name ?: savedUrl.removePrefix("https://").removePrefix("http://"),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = masked,
                                                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            TextButton(
                                                onClick = {
                                                    apiBaseUrl = savedUrl
                                                    apiKey = savedKey
                                                    if (presetMatch != null) {
                                                        apiModel = presetMatch.defaultModel
                                                    }
                                                    draftKeysByUrl[savedUrl] = savedKey
                                                    testResult = null
                                                    balanceResult = null
                                                },
                                            ) {
                                                Text("选用", fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    draftKeysByUrl.remove(savedUrl)
                                                    apiScope.launch {
                                                        settingsRepo.removeSavedTranslateApiKey(savedUrl)
                                                    }
                                                },
                                            ) {
                                                Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ── 清除翻译缓存 ──
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "翻译缓存：${android.text.format.Formatter.formatShortFileSize(context, translateCacheBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "清除后下次查看图片将重新识别并翻译",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    val freed = com.pictag.app.data.ImageTranslator.clearCache(context)
                                    translateCacheBytes = com.pictag.app.data.ImageTranslator.cacheSize(context)
                                    val freedText = android.text.format.Formatter.formatShortFileSize(context, freed)
                                    Toast.makeText(context, "已清除翻译缓存（释放 $freedText）", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                            ) {
                                Text("清除翻译缓存", fontSize = 12.sp)
                            }
                        }

                        Text(
                            text = AppLegalContent.TRANSLATE_SAFETY_NOTICE,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 16.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            item(key = "about_help") {
                CollapsibleSettingsCard(
                    icon = Icons.Default.Info,
                    title = "关于与帮助",
                    summary = "v$APP_VERSION_LABEL · 默认纯离线",
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "· 默认 100% 本机离线运行；仅在手动开启「在线视觉翻译 API」后，才会在点击翻译时请求你填写的接口",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        )
                        Text(
                            "· 媒体与数据库均在本机加密存储，支持中英与拼音首字母搜标签",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        )
                        Text(
                            "· 当前版本 v$APP_VERSION_LABEL 正式版（Build ${BuildConfig.VERSION_CODE}），支持直接覆盖升级",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        )
                    }
                    // 离线 AI 模型清单：只列「名称 · 作用 · 许可」，不放任何内部评测备注。
                    TranslationPackSettings()
                    val modelRows = remember { OfflineModelCatalog.rows }
                    val externalStatus by produceState(
                        initialValue = OfflineModelCatalog.externalStatus(context),
                        context,
                    ) {
                        while (true) {
                            value = OfflineModelCatalog.externalStatus(context)
                            delay(2_000)
                        }
                    }
                    Text(
                        "离线 AI 模型",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        modelRows.forEach { row ->
                            val text = if (row.external) {
                                // 引用 externalStatus 确保外置 GGUF 状态变化时触发重组
                                @Suppress("UNUSED_VARIABLE")
                                val live = externalStatus
                                OfflineModelCatalog.label(context, row)
                            } else {
                                OfflineModelCatalog.label(context, row)
                            }
                            Text(
                                text = text,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                    if (!isDecoyMode) {
                        OutlinedButton(
                            onClick = onReplayOnboarding,
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .heightIn(min = 44.dp),
                        ) {
                            Text("重新查看新手引导")
                        }
                    }

                    // ── GitHub 开源项目与 Star 引导 ──
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        onClick = {
                            val opened = runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(AppLegalContent.GITHUB_URL))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                                true
                            }.getOrDefault(false)
                            if (!opened) {
                                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(
                                    android.content.ClipData.newPlainText("github", AppLegalContent.GITHUB_URL),
                                )
                                Toast.makeText(context, "已复制 GitHub 项目链接", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = AppLegalContent.GITHUB_STAR_TITLE,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    text = AppLegalContent.GITHUB_URL,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }

                    // ── 免责声明 ──
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = AppLegalContent.ABOUT_DISCLAIMER,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { showFullDisclaimer = true },
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Text("查看完整免责声明", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (showFullDisclaimer) {
        FullDisclaimerReadonlyDialog(onDismiss = { showFullDisclaimer = false })
    }

    if (showExportVaultDialog) {
        AlertDialog(
            onDismissRequest = { showExportVaultDialog = false },
            title = { Text("创建整库加密迁移包") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "请设置本次迁移包的独立主密码（至少 8 位字符，避免纯重复/纯数字）。换机恢复时需输入此密码解密；请务必牢记。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = vaultPass1,
                        onValueChange = {
                            vaultPass1 = it.take(64)
                            vaultPassError = null
                        },
                        label = { Text("迁移密码") },
                        singleLine = true,
                        visualTransformation = if (showExportVaultPwd) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showExportVaultPwd = !showExportVaultPwd }) {
                                Icon(
                                    imageVector = if (showExportVaultPwd) {
                                        Icons.Default.VisibilityOff
                                    } else {
                                        Icons.Default.Visibility
                                    },
                                    contentDescription = if (showExportVaultPwd) "隐藏密码" else "显示密码",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = vaultPass2,
                        onValueChange = {
                            vaultPass2 = it.take(64)
                            vaultPassError = null
                        },
                        label = { Text("再次确认密码") },
                        singleLine = true,
                        visualTransformation = if (showExportVaultPwd) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showExportVaultPwd = !showExportVaultPwd }) {
                                Icon(
                                    imageVector = if (showExportVaultPwd) {
                                        Icons.Default.VisibilityOff
                                    } else {
                                        Icons.Default.Visibility
                                    },
                                    contentDescription = if (showExportVaultPwd) "隐藏密码" else "显示密码",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    vaultPassError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            vaultPass1.length < com.pictag.app.data.VaultArchiveManager.MIN_PASSWORD_LENGTH ->
                                vaultPassError = "密码至少需要 ${com.pictag.app.data.VaultArchiveManager.MIN_PASSWORD_LENGTH} 位字符"
                            vaultPass1 != vaultPass2 -> vaultPassError = "两次密码输入不一致"
                            else -> {
                                // 与后端同一份强度规则，避免"这里能过、导出时才失败"。
                                val weak = runCatching {
                                    com.pictag.app.data.VaultArchiveManager.validatePasswordStrength(vaultPass1)
                                }.exceptionOrNull()
                                if (weak != null) {
                                    vaultPassError = weak.message ?: "密码强度不足"
                                } else {
                                    pendingExportPass = vaultPass1
                                    vaultPass1 = ""
                                    vaultPass2 = ""
                                    showExportVaultDialog = false
                                    PickerGuard.active = true
                                    vaultExportLauncher.launch("PicTag-Vault-${System.currentTimeMillis()}.ptvault")
                                }
                            }
                        }
                    },
                ) { Text("选择保存位置") }
            },
            dismissButton = {
                TextButton(onClick = { showExportVaultDialog = false }) { Text("取消") }
            },
        )
    }

    pendingRestoreUri?.let { restoreUri ->
        val restoreMeta by produceState<Pair<String?, Long?>?>(initialValue = null, restoreUri) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.query(
                        restoreUri,
                        arrayOf(
                            android.provider.OpenableColumns.DISPLAY_NAME,
                            android.provider.OpenableColumns.SIZE,
                        ),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                            val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                            val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                            name to size
                        } else {
                            null
                        }
                    }
                }.getOrNull()
            }
        }
        AlertDialog(
            onDismissRequest = {
                lastFailedRestoreUri = null
                pendingRestoreUri = null
            },
            title = { Text("恢复整库加密迁移包") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    restoreMeta?.let { (displayName, fileSize) ->
                        if (!displayName.isNullOrBlank()) {
                            val sizeLabel = fileSize?.takeIf { it > 0L }?.let { bytes ->
                                android.text.format.Formatter.formatShortFileSize(context, bytes)
                            }
                            Text(
                                text = if (sizeLabel != null) "已选文件：$displayName（$sizeLabel）" else "已选文件：$displayName",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Text(
                        "输入导出该 .ptvault 归档时设置的密码。已存在的同哈希媒体会自动合并标签与收藏，不会产生重复文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = restorePass,
                        onValueChange = {
                            restorePass = it.take(64)
                            restorePassError = null
                        },
                        label = { Text("迁移密码") },
                        singleLine = true,
                        visualTransformation = if (showRestoreVaultPwd) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showRestoreVaultPwd = !showRestoreVaultPwd }) {
                                Icon(
                                    imageVector = if (showRestoreVaultPwd) {
                                        Icons.Default.VisibilityOff
                                    } else {
                                        Icons.Default.Visibility
                                    },
                                    contentDescription = if (showRestoreVaultPwd) "隐藏密码" else "显示密码",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    restorePassError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (restorePass.length < 4) {
                            restorePassError = if (restorePass.isEmpty()) "请输入迁移密码" else ""
                        } else {
                            val pass = restorePass
                            restorePass = ""
                            lastFailedRestoreUri = restoreUri
                            pendingRestoreUri = null
                            onRestoreVaultArchive?.invoke(restoreUri, pass)
                        }
                    },
                ) { Text("开始解密恢复") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        lastFailedRestoreUri = null
                        pendingRestoreUri = null
                    },
                ) { Text("取消") }
            },
        )
    }

    if (showEmptyTrashDialog) {
        AlertDialog(
            onDismissRequest = { showEmptyTrashDialog = false },
            title = { Text("立即清空回收站？") },
            text = { Text("将彻底删除回收站中的 $trashCount 项加密媒体与缩略图，释放空间且不可恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyTrashDialog = false
                        onEmptyTrash()
                    },
                ) { Text("彻底删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashDialog = false }) { Text("取消") }
            },
        )
    }

    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text(if (settings.lockEnabled) "修改启动密码" else "设置启动密码") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    OutlinedTextField(
                        value = pin1,
                        onValueChange = {
                            pin1 = it.filter(Char::isDigit).take(12)
                            pinError = null
                        },
                        label = { Text("自定义新密码（4–12 位数字）") },
                        supportingText = {
                            Text(
                                "本应用没有默认密码，也不存在 1234 之类的初始密码；请自行设定并牢记，忘记后无法找回（只能清空加密空间重来）",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        isError = pinError != null,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                    )
                    OutlinedTextField(
                        value = pin2,
                        onValueChange = {
                            pin2 = it.filter(Char::isDigit).take(12)
                            pinError = null
                        },
                        label = { Text("再次输入") },
                        isError = pinError != null,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                    pinError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            pin1.length < 4 -> pinError = "至少 4 位数字"
                            pin1 != pin2 -> pinError = "两次输入不一致"
                            settings.decoyPinHash != null && settingsRepo.verifyDecoyPin(pin1, settings) ->
                                pinError = "不能与伪装密码相同"
                            else -> {
                                onSetPin(pin1)
                                pin1 = ""
                                pin2 = ""
                                showPinDialog = false
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) { Text("取消") }
            },
        )
    }

    if (showDecoyPinDialog) {
        AlertDialog(
            onDismissRequest = { showDecoyPinDialog = false },
            title = { Text(if (settings.decoyPinHash != null) "修改伪装密码" else "设置伪装密码") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "在锁屏界面输入此密码，将打开一个空白的伪装图库，保护真实内容不被看到。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    OutlinedTextField(
                        value = decoy1,
                        onValueChange = {
                            decoy1 = it.filter(Char::isDigit).take(12)
                            decoyError = null
                        },
                        label = { Text("自定义伪装密码（4–12 位数字）") },
                        supportingText = {
                            Text(
                                "伪装密码用于应急打开一个空白图库，同样没有默认值",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        isError = decoyError != null,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                    )
                    OutlinedTextField(
                        value = decoy2,
                        onValueChange = {
                            decoy2 = it.filter(Char::isDigit).take(12)
                            decoyError = null
                        },
                        label = { Text("再次输入伪装密码") },
                        isError = decoyError != null,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                    decoyError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            decoy1.length < 4 -> decoyError = "至少 4 位数字"
                            decoy1 != decoy2 -> decoyError = "两次输入不一致"
                            settingsRepo.verifyPin(decoy1, settings) ->
                                decoyError = "不能与真实启动密码相同"
                            else -> {
                                onSetDecoyPin(decoy1)
                                decoy1 = ""
                                decoy2 = ""
                                showDecoyPinDialog = false
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showDecoyPinDialog = false }) { Text("取消") }
            },
        )
    }

    if (showRemoveDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveDialog = false },
            title = { Text("关闭启动密码") },
            text = { Text("关闭后再次打开软件将不会要求输入密码（伪装密码也会一并清除）。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearPin()
                        showRemoveDialog = false
                    },
                ) { Text("关闭") }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDialog = false }) { Text("取消") }
            },
        )
    }

    if (showRemoveDecoyDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveDecoyDialog = false },
            title = { Text("清除伪装密码") },
            text = { Text("清除后仅保留真实启动密码。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearDecoyPin()
                        showRemoveDecoyDialog = false
                    },
                ) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDecoyDialog = false }) { Text("取消") }
            },
        )
    }

    if (showLocalAliases && tagCatalog != null && !isDecoyMode) {
        LocalAliasesDialog(tagCatalog) { showLocalAliases = false }
    }

    if (showThresholdManager && tagCatalog != null) {
        TagThresholdManagerDialog(
            tagCatalog = tagCatalog,
            thresholds = settings.tagThresholds,
            onSetThreshold = onSetTagThreshold,
            onClearAll = onClearTagThresholds,
            onDismiss = { showThresholdManager = false },
        )
    }

    if (showResetAutoRatingDialog) {
        AlertDialog(
            onDismissRequest = { showResetAutoRatingDialog = false },
            title = { Text("重置自动分级？") },
            text = {
                Text(
                    "将清除全库自动 R18 判定并恢复为全年龄；手动分级（人工锁定）会保留，标签、屏蔽词、收藏和相册不受影响。\n\n" +
                        "重置后不会自动重新打标，需要时可再手动重新打标。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetAutoRatingDialog = false
                        onResetAutoRating()
                    },
                ) { Text("确认重置") }
            },
            dismissButton = {
                TextButton(onClick = { showResetAutoRatingDialog = false }) { Text("取消") }
            },
        )
    }

    if (showRepairDialog) {
        AlertDialog(
            onDismissRequest = { showRepairDialog = false },
            title = { Text("修复已打标作品") },
            text = {
                Text("按当前设置复查已打标的图片、动图和视频，仅更新自动分级、人物和物种。保留其他标签、手动分级、屏蔽词和搜图索引。可暂停后继续，取消时保留已完成的修复。")
            },
            confirmButton = {
                TextButton(
                    enabled = !taggingRunning,
                    onClick = {
                        showRepairDialog = false
                        onRepairSubjects(selectedDensity)
                    },
                ) { Text("开始修复") }
            },
            dismissButton = {
                TextButton(onClick = { showRepairDialog = false }) { Text("取消") }
            },
        )
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = {
                showResetDialog = false
                resetConfirmStep = false
            },
            title = { Text(if (resetConfirmStep) "确认清空并重新打标？" else "重新自动打标全部") },
            text = {
                if (resetConfirmStep) {
                    Text(
                        "将先清空全库的自动标签、自动分级与自动概念索引" +
                            if (resetClearManual) {
                                "，并永久删除你的手动标签、屏蔽词和手动分级。"
                            } else {
                                "；人工标签、屏蔽词和手动分级会保留。"
                            } +
                            "清空后重新识别失败的项目不会恢复旧标签，将标记为失败。\n\n" +
                            "此操作不可恢复，建议先导出备份。",
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "默认模式：逐项重新识别图库内的图片和视频，每项识别成功后才替换自动标签，保留人工标签、屏蔽词和手动分级。",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = resetClearMode,
                                    role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        resetClearMode = checked
                                        if (!checked) resetClearManual = false
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = resetClearMode, onCheckedChange = null)
                            Column(modifier = Modifier.weight(1f)) {
                                Text("清空后重打（先清空自动标签再识别）")
                                Text(
                                    "排队前清空自动标签、自动分级和自动概念索引；识别失败的项目不会恢复旧标签，将标记为失败。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (resetClearMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = resetClearManual,
                                        role = Role.Checkbox,
                                        onValueChange = { resetClearManual = it },
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = resetClearManual, onCheckedChange = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("同时删除我的手动标签、屏蔽词和手动分级")
                                    Text(
                                        "默认不勾选。勾选后这些数据会被永久删除且不可恢复，建议先备份。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (resetConfirmStep) {
                    TextButton(
                        onClick = {
                            showResetDialog = false
                            resetConfirmStep = false
                            onResetAndRetag(selectedDensity, true, resetClearManual)
                        },
                    ) { Text("确认清空并开始") }
                } else {
                    TextButton(
                        onClick = {
                            if (resetClearMode) {
                                resetConfirmStep = true
                            } else {
                                showResetDialog = false
                                onResetAndRetag(selectedDensity, false, false)
                            }
                        },
                    ) { Text(if (resetClearMode) "下一步：确认清空" else "开始重新打标") }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (resetConfirmStep) {
                            resetConfirmStep = false
                        } else {
                            showResetDialog = false
                        }
                    },
                ) { Text(if (resetConfirmStep) "返回" else "取消") }
            },
        )
    }

    if (showCustomShortcutDialog) {
        AlertDialog(
            onDismissRequest = { showCustomShortcutDialog = false },
            title = { Text("自定义桌面图片和名字") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val preview = customIconBitmap
                        if (preview != null) {
                            Image(
                                bitmap = preview.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(16.dp)),
                            )
                        } else {
                            Image(
                                painter = painterResource(
                                    LauncherIconManager.currentPreset(context).iconRes,
                                ),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(16.dp)),
                            )
                        }
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Button(
                                onClick = { customIconPicker.launch("image/*") },
                                enabled = !customIconSaving,
                            ) {
                                Text(if (customIconSaving) "正在处理图片…" else "选择图片")
                            }
                            Text(
                                "建议正方形；桌面可能会自动裁切。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it.take(40) },
                        label = { Text("桌面显示名称") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                    )
                    Text(
                        "Android 不允许普通应用直接替换应用抽屉里的任意名称/图片。" +
                            "自定义会以桌面快捷方式添加：显示你选的图片和名字，点击同样进入 App。" +
                            "图片只保存在 App 私有目录，不会上传。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Text(
                        "小米/HyperOS 如果添加失败：请打开权限设置，在“其他权限”里把" +
                            "“桌面快捷方式”改为“始终允许”，再回来重试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    TextButton(
                        onClick = {
                            LauncherIconManager.openShortcutPermissionSettings(context)
                        },
                    ) {
                        Text("打开桌面快捷方式权限设置")
                    }
                    customShortcutError?.let { error ->
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (LauncherIconManager.customName(context).isNotBlank() ||
                        customIconBitmap != null
                    ) {
                        TextButton(
                            onClick = {
                                LauncherIconManager.clearCustomShortcutData(context)
                                customName = ""
                                customIconBitmap = null
                                customIconUri = null
                                customShortcutError = null
                                Toast.makeText(
                                    context,
                                    "已清除保存的自定义图标/名字；桌面上的旧快捷方式请长按删除。",
                                    Toast.LENGTH_LONG,
                                ).show()
                            },
                        ) {
                            Text("清除已保存的自定义图标/名字")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = customName.isNotBlank() && !customIconSaving,
                    onClick = {
                        val name = customName.trim()
                        if (name.isNotEmpty()) {
                            LauncherIconManager.saveCustomName(context, name)
                            val result = LauncherIconManager.pinCustomShortcut(context, name)
                            val message = when (result) {
                                LauncherIconManager.PinResult.PINNED ->
                                    "请在系统弹窗里确认添加「$name」到桌面。"
                                LauncherIconManager.PinResult.UPDATED ->
                                    "已更新桌面上的自定义快捷方式。"
                                LauncherIconManager.PinResult.UNSUPPORTED ->
                                    "当前桌面不支持添加快捷方式，请换一个桌面或使用预设图标。"
                                LauncherIconManager.PinResult.FAILED ->
                                    "添加失败：系统没有接受请求。小米/HyperOS 请打开权限设置，" +
                                        "把“桌面快捷方式”改为“始终允许”后重试。"
                            }
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            if (result == LauncherIconManager.PinResult.PINNED ||
                                result == LauncherIconManager.PinResult.UPDATED
                            ) {
                                customShortcutError = null
                                showCustomShortcutDialog = false
                            } else {
                                customShortcutError = message
                            }
                        }
                    },
                ) {
                    Text("添加到桌面")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomShortcutDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showLauncherDialog) {
        val choose: (LauncherIconManager.Preset) -> Unit = { preset ->
            val ok = LauncherIconManager.apply(context, preset.key)
            if (ok) {
                launcherKey = preset.key
                Toast.makeText(
                    context,
                    "已切换为「${context.getString(preset.labelRes)}」；" +
                        "如果桌面没刷新，请稍等几秒或重新进入桌面。",
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                Toast.makeText(
                    context,
                    "切换失败：系统没有接受组件状态修改。",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        AlertDialog(
            onDismissRequest = { showLauncherDialog = false },
            title = { Text("桌面图标和名称") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "选择一个离线预设。只改变桌面显示，不改变 App 内的数据。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    LauncherIconManager.presets.forEach { preset ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { choose(preset) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Image(
                                painter = painterResource(preset.iconRes),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 10.dp),
                            ) {
                                Text(
                                    context.getString(preset.labelRes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    preset.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            RadioButton(
                                selected = launcherKey == preset.key,
                                onClick = { choose(preset) },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLauncherDialog = false }) {
                    Text("完成")
                }
            },
        )
    }

    val diag = diagnostics
    if (diag != null) {
        AlertDialog(
            onDismissRequest = onClearDiagnostics,
            title = { Text("打标诊断") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        diag,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onClearDiagnostics) { Text("关闭") }
            },
            dismissButton = {
                TextButton(onClick = { copyToClipboard(context, diag) }) {
                    Text("复制诊断")
                }
            },
        )
    }

    if (showDiagnosticLog) {
        DiagnosticLogSheet(onDismiss = { showDiagnosticLog = false })
    }

    activeSlimSheet?.let { slimKind ->
        StorageSlimSecondarySheet(
            kind = slimKind,
            running = maintenanceState.running,
            onLoadPreview = onLoadSlimPreview,
            onDismiss = { activeSlimSheet = null },
            onConfirm = {
                activeSlimSheet = null
                when (slimKind) {
                    SlimTaskKind.THUMBS -> onSlimHistoricalThumbs()
                    SlimTaskKind.LARGE_PNG -> onArchiveLargePngs()
                }
            },
        )
    }
}

@Composable
private fun SettingsActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StorageSlimSecondarySheet(
    kind: SlimTaskKind,
    running: Boolean,
    onLoadPreview: (suspend () -> StorageSlimPreview)?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val preview by produceState<StorageSlimPreview?>(
        initialValue = if (onLoadPreview == null) StorageSlimPreview() else null,
        kind,
        onLoadPreview,
    ) {
        if (onLoadPreview != null) {
            value = runCatching { onLoadPreview() }.getOrDefault(StorageSlimPreview())
        }
    }

    val isThumbs = kind == SlimTaskKind.THUMBS
    val title = if (isThumbs) "旧缩略图瘦身" else "大图省空间转 WebP"
    val icon = if (isThumbs) Icons.Default.PhotoLibrary else Icons.Default.Image
    val bullets = if (isThumbs) {
        listOf(
            "仅重压早期体积偏大的列表缩略图（最长边 448px · 80% WebP）",
            "已是新版小巧 WebP 的缩略图会自动跳过，速度快",
            "原图、原视频、标签和收藏夹完全不受影响",
        )
    } else {
        listOf(
            "只处理 ≥2 MB 的本地加密 PNG 大图（外链图与视频不改动）",
            "采用 92% 高画质有损 WebP 重新加密，肉眼几乎无差",
            "转换后将替换原 PNG 加密副本以释放空间，操作不可撤回",
        )
    }
    val canStart = !running && (isThumbs || (preview?.largePngCount ?: 0) > 0)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (isThumbs) "清理列表预览缓存冗余体积" else "高画质 PNG 大图无感压缩",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    val currentPreview = preview
                    if (currentPreview == null) {
                        Text(
                            "正在扫描图库可优化项目…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (isThumbs) {
                        Text(
                            "可扫描缩略图：${currentPreview.thumbCandidates} 项",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "目标规格：448px · 80% WebP（已优化项自动跳过）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    } else {
                        Text(
                            if (currentPreview.largePngCount > 0) {
                                "可优化 PNG 大图：${currentPreview.largePngCount} 张（共 ${formatBytes(currentPreview.largePngBytes)}）"
                            } else {
                                "当前图库没有 ≥2 MB 的 PNG 原图"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (currentPreview.largePngCount > 0) {
                            val estSaved = (currentPreview.largePngBytes * 0.55).toLong()
                            Text(
                                "预计可释放约 ${formatBytes(estSaved)} 手机空间",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                bullets.forEach { line ->
                    Text(
                        "· $line",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text("取消")
                }
                PrismaticActionButton(
                    text = if (isThumbs) "开始瘦身" else "开始转换",
                    enabled = canStart,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1.6f),
                )
            }
        }
    }
}

@Composable
private fun TagThresholdManagerDialog(
    tagCatalog: TagCatalog,
    thresholds: Map<String, Float>,
    onSetThreshold: (String, Float?) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var editingRule by remember { mutableStateOf<TagRule?>(null) }
    val customizedRules = remember(thresholds, tagCatalog) {
        thresholds.keys.mapNotNull { tagCatalog.byId[it] }
    }
    val matches by produceState<List<TagRule>>(initialValue = emptyList(), query, tagCatalog) {
        if (query.isBlank()) {
            value = emptyList()
            return@produceState
        }
        delay(80)
        value = withContext(Dispatchers.Default) {
            tagCatalog.search(query, limit = 30)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义标签识别阈值") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索中文、英文或拼音首字母") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(16.dp))
                            }
                        }
                    } else null,
                    singleLine = true,
                    shape = CircleShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                val shown = if (query.isBlank()) customizedRules else matches
                if (shown.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            if (query.isBlank()) {
                                "还没有自定义阈值的标签。在上方搜索标签名，或从标签筛选面板的菜单中调整。"
                            } else {
                                "没有找到匹配标签"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        shown.forEach { rule ->
                            val custom = thresholds[rule.id]
                            val defaultVal = rule.threshold.takeIf { it > 0f } ?: TagCatalog.WD14_THRESHOLD
                            Surface(
                                onClick = { editingRule = rule },
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = if (custom != null) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
                                },
                                border = if (custom != null) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                                } else null,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(rule.zh, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(
                                            rule.en.replace('_', ' '),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = if (custom != null) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                    ) {
                                        Text(
                                            if (custom != null) {
                                                "自定义 ${String.format(Locale.US, "%.2f", custom)}"
                                            } else {
                                                "默认 ${String.format(Locale.US, "%.2f", defaultVal)}"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = if (custom != null) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (custom != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
        dismissButton = {
            if (thresholds.isNotEmpty()) {
                TextButton(onClick = onClearAll) { Text("全部恢复默认") }
            }
        },
    )

    editingRule?.let { rule ->
        val defaultVal = (rule.threshold.takeIf { it > 0f } ?: TagCatalog.WD14_THRESHOLD).coerceIn(0.12f, 0.92f)
        val currentCustom = thresholds[rule.id]
        var draft by remember(rule.id, currentCustom) { mutableStateOf(currentCustom ?: defaultVal) }
        AlertDialog(
            onDismissRequest = { editingRule = null },
            title = { Text("调整「${rule.zh}」阈值") },
            text = {
                Column {
                    Text(
                        "当前：${String.format(Locale.US, "%.2f", draft)}（默认 ${String.format(Locale.US, "%.2f", defaultVal)}）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Slider(
                        value = draft.coerceIn(0.12f, 0.92f),
                        onValueChange = { draft = it },
                        valueRange = 0.12f..0.92f,
                        steps = 15,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rounded = (round(draft * 20f) / 20f).coerceIn(0.12f, 0.92f)
                        onSetThreshold(rule.id, rounded)
                        editingRule = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                Row {
                    if (currentCustom != null) {
                        TextButton(
                            onClick = {
                                onSetThreshold(rule.id, null)
                                editingRule = null
                            },
                        ) { Text("恢复默认") }
                    }
                    TextButton(onClick = { editingRule = null }) { Text("取消") }
                }
            },
        )
    }
}

private fun TaggingSensitivity.densityLabel(): String = when (this) {
    TaggingSensitivity.STRICT -> "精简"
    TaggingSensitivity.BALANCED -> "均衡"
    TaggingSensitivity.RECALL -> "丰富"
}

@Composable
internal fun TagDensitySelector(
    selected: TaggingSensitivity,
    onSelect: (TaggingSensitivity) -> Unit,
    forImport: Boolean = false,
) {
    Text(
        "标签密度",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TaggingSensitivity.entries.forEach { density ->
            val isSelected = selected == density
            Row(
                modifier = Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainer,
                    )
                    .testTag((if (forImport) "import-tag-density-" else "tag-density-") + density.name)
                    .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(density) },
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isSelected) Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    density.densityLabel(),
                    style = PicTagType.condensedPill,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    val effect = when (selected) {
        TaggingSensitivity.STRICT -> "仅保留更有把握的标签"
        TaggingSensitivity.BALANCED -> "平衡标签数量与准确度"
        TaggingSensitivity.RECALL -> "纳入更多可能匹配的标签"
    }
    SettingsHint(if (forImport) "$effect · 仅本次导入生效" else "$effect · 旧作品需重新打标，数量上限单独设置")
}

@Composable
private fun VaultOverview(
    stats: VaultStats,
    isActivePage: Boolean,
    retagging: Boolean = false,
    retagProcessed: Int = 0,
    retagTotal: Int = 0,
) {
    val accents = LocalPicTagAccents.current
    val retagDenominator = if (retagTotal > 0) retagTotal else stats.totalCount
    val coverageFraction = if (retagging) {
        if (retagDenominator > 0) {
            (retagProcessed.toFloat() / retagDenominator.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    } else if (stats.totalCount > 0) {
        (stats.taggedCount.toFloat() / stats.totalCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val coveragePercent = (coverageFraction * 100f).toInt()
    val failedCount = stats.failedCount
    val overviewLabel = if (retagging) "重新打标中" else "已打标"
    val overviewValue = if (retagging) {
        "$retagProcessed / $retagDenominator ($coveragePercent%)"
    } else {
        "${stats.taggedCount} / ${stats.totalCount} ($coveragePercent%)"
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Keep the live bubble backdrop behind the library summary only while this tab is active.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(PicTagTokens.radiusLarge),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.2.dp, prismaticBorderBrush(0.82f)),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                AntigravityParticleField(
                    modifier = Modifier.matchParentSize(),
                    intensity = 0.85f,
                    active = isActivePage,
                    interactive = true,
                )
                Column(modifier = Modifier.padding(PicTagTokens.lg)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                "图库概览",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = accents.glass,
                            border = BorderStroke(1.dp, accentBorderBrush(0.75f)),
                        ) {
                            Text(
                                formatBytes(stats.totalBytes),
                                style = PicTagType.monoNumber,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stats.totalCount.toString(),
                            style = MaterialTheme.typography.displayMedium.copy(
                                fontFeatureSettings = "tnum",
                                brush = spectralTextBrush(),
                            ),
                        )
                        Text(
                            text = if (stats.totalCount == 0) "项作品 · 可从首页导入" else "项作品",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            overviewLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            overviewValue,
                            style = PicTagType.monoNumber,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        if (coverageFraction > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(coverageFraction)
                                    .height(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                accents.particleBlue,
                                                accents.particleViolet,
                                                accents.particleCyan,
                                            ),
                                        ),
                                    ),
                            )
                        }
                    }

                    if (failedCount > 0) {
                        SettingsHint("$failedCount 项打标失败")
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "标签关联",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "${stats.tagLinkCount} 条",
                            style = PicTagType.monoNumber,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaultStatCell("图片", stats.imageCount, accents.particleBlue, Modifier.weight(1f))
            VaultStatCell("视频", stats.videoCount, accents.particleCyan, Modifier.weight(1f))
            VaultStatCell("收藏", stats.favoriteCount, accents.favorite, Modifier.weight(1f))
            VaultStatCell("待打标", stats.pendingCount, accents.particleViolet, Modifier.weight(1f))
        }
    }
}

@Composable
private fun VaultStatCell(
    label: String,
    value: Int,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accentBorderBrush(0.60f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                value.toString(),
                style = PicTagType.monoNumber.copy(fontSize = 18.sp, lineHeight = 24.sp),
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun CollapsibleSettingsCard(
    icon: ImageVector,
    title: String,
    summary: String,
    defaultExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(defaultExpanded) }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(PicTagTokens.motionStandard),
        label = "settingsCardArrow",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            0.75.dp,
            if (expanded) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)
            },
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = PicTagTokens.lg, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = rotation },
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.75.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    )
                    Column(
                        modifier = Modifier.padding(
                            start = PicTagTokens.lg,
                            end = PicTagTokens.lg,
                            top = PicTagTokens.m,
                            bottom = PicTagTokens.lg,
                        ),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsSection(
    title: String,
    kicker: String? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
    ) {
        Column(modifier = Modifier.padding(PicTagTokens.lg)) {
            if (!kicker.isNullOrBlank()) {
                Text(
                    text = kicker,
                    style = PicTagType.monoKicker,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccentBar()
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Spacer(Modifier.height(PicTagTokens.m))
            content()
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .heightIn(min = 56.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = PicTagType.MediumSans),
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                },
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.55f),
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsChoiceRow(label: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { content() }
    }
}

@Composable
internal fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 20.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = PicTagType.MediumSans))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun SettingsHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
internal fun ExpandableSection(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .padding(top = 12.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { expanded = !expanded }
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val rotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = tween(PicTagTokens.motionStandard),
                label = "expandArrow",
            )
            Icon(
                Icons.Default.ExpandMore,
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier.graphicsLayer { rotationZ = rotation },
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                content()
            }
        }
    }
}

@Composable
internal fun ExpandableHint(text: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier = Modifier.padding(top = 4.dp)) {
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(if (expanded) "收起说明" else "查看说明", style = MaterialTheme.typography.labelLarge)
        }
        AnimatedVisibility(visible = expanded) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun DangerZone(description: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .padding(top = 20.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f))
            .border(
                1.dp,
                MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
                MaterialTheme.shapes.medium,
            )
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
            Text(
                "危险操作",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        content()
    }
}

private fun isXiaomiFamilyDevice(context: Context): Boolean {
    val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
    val brand = Build.BRAND.orEmpty().lowercase()
    if ("xiaomi" in manufacturer || "redmi" in manufacturer || "poco" in manufacturer ||
        "xiaomi" in brand || "redmi" in brand || "poco" in brand
    ) {
        return true
    }
    val miuiPowerIntent = Intent().setComponent(
        ComponentName(
            "com.miui.powerkeeper",
            "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
        ),
    )
    return runCatching {
        context.packageManager.resolveActivity(miuiPowerIntent, 0) != null
    }.getOrDefault(false)
}

private fun openBatteryUnrestrictedSettings(context: Context, isXiaomi: Boolean) {
    val appLabel = runCatching {
        context.applicationInfo.loadLabel(context.packageManager).toString()
    }.getOrDefault("ArcanaTag")
    val candidates = buildList {
        if (isXiaomi) {
            add(
                Intent()
                    .setComponent(
                        ComponentName(
                            "com.miui.powerkeeper",
                            "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                        ),
                    )
                    .putExtra("package_name", context.packageName)
                    .putExtra("package_label", appLabel)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            add(
                Intent()
                    .setComponent(
                        ComponentName(
                            "com.miui.securitycenter",
                            "com.miui.permcenter.autostart.AutoStartManagementActivity",
                        ),
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        add(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        add(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    for (intent in candidates) {
        val resolvable = runCatching {
            context.packageManager.resolveActivity(intent, 0) != null
        }.getOrDefault(false)
        if (!resolvable) continue
        val launched = runCatching { context.startActivity(intent) }.isSuccess
        if (launched) return
    }
    // 最终兜底：即使 resolveActivity 返回空，也安全尝试打开应用详情页，绝不抛未捕获异常。
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}


@Composable
private fun LocalAliasesDialog(catalog: TagCatalog, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dictionary = remember(catalog) { com.pictag.app.data.ConceptDictionary.load(context, catalog) }
    var entries by remember { mutableStateOf(dictionary.aliases) }
    var alias by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun update(key: String, value: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { dictionary.updateAlias(context, key, value) }
                entries = dictionary.aliases
                alias = ""
                target = ""
                feedback = if (value == null) "已撤销" else "已保存"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                feedback = failure.message ?: "保存失败"
            } finally {
                busy = false
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        PickerGuard.active = false
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val json = dictionary.exportAliases()
                    checkNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(json) }
                }
                feedback = "已导出"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = "导出失败，请检查目标位置"
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本地搜索别名") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                item {
                    OutlinedTextField(
                        value = alias, onValueChange = { alias = it }, singleLine = true,
                        label = { Text("常用叫法") }, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = target, onValueChange = { target = it }, singleLine = true,
                        label = { Text("内置标签名或英文 ID") }, modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        enabled = !busy && alias.isNotBlank() && target.isNotBlank(),
                        onClick = { update(alias, target) },
                    ) { Text("保存别名") }
                    if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)
                }
                val keys = entries.keys.sorted()
                items(keys.size, key = { keys[it] }) { index ->
                    val key = keys[index]
                    val id = entries.getValue(key)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$key → " + (catalog.byId[id]?.zh ?: id), modifier = Modifier.weight(1f))
                        TextButton(enabled = !busy, onClick = { update(key, null) }) { Text("撤销") }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy && entries.isNotEmpty(),
                onClick = {
                    PickerGuard.active = true
                    export.launch("ArcanaTag-aliases.json")
                },
            ) { Text("导出 JSON") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}
