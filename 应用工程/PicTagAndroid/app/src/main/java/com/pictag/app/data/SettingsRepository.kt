package com.pictag.app.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private val Context.settingsDataStore by preferencesDataStore(name = "pic_tag_settings")

enum class PinVerifyResult {
    INVALID,
    REAL,
    DECOY,
}

@Immutable
data class AppSettings(
    val darkTheme: Boolean = true,
    val layout: String = "grid",
    val gridColumns: Int = 3,
    val sortBy: String = "time",
    val sortAsc: Boolean = false,
    val lockEnabled: Boolean = false,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    val decoyPinHash: String? = null,
    val decoyPinSalt: String? = null,
    val pinFailedAttempts: Int = 0,
    val pinLockedUntilMs: Long = 0L,
    val flagSecure: Boolean = true,
    val tagThresholds: Map<String, Float> = emptyMap(),
    val taggingMode: String = TaggingMode.FAST.name,
    val taggingAcceleration: String = TaggingAcceleration.CPU.name,
    val taggingOptimizeGraph: Boolean = true,
    val taggingVideoKeyframes: Boolean = true,
    val taggingProfile: String = TaggingProfile.AUTO.name,
    val taggingSensitivity: String = TaggingSensitivity.BALANCED.name,
    val taggingMaxTags: Int = 0,
    val taggingIncludeCharacters: Boolean = false,
    val touchParticlesEnabled: Boolean = true,
    val biometricUnlockEnabled: Boolean = false,
    val ignoredSeriesSignatures: Set<String> = emptySet(),
    val trashRetentionDays: Int = 30,
    /** hotfix.14: opt-in; the bundled e621 head is unreliable on ordinary illustrations. */
    val enableFurryJtp: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val albumLayout: String = "grid",
    /**
     * 旧版「图片 3D 空间效果」开关的持久化位。
     *
     * **已废弃**：3D 只由看图页顶部「3D 空间」按钮（`spatialEnabledIds`）控制，
     * 陀螺仪视差并入同一开关，默认视图必须是完全静止的原图。
     * 字段保留只为不改 DataStore schema（删 key 会触发迁移风险），任何 UI 都不再读写它。
     */
    val gyro3dEnabled: Boolean = false,
    val serialHighPrecision: Boolean = false,
    /**
     * 性能分级：`auto` / `low` / `mid` / `high`。
     *
     * - `auto`：按设备总内存自动匹配（13.5 GiB→high(16G)、9.5 GiB→mid(12G)、其余→low(8G)）；
     * - 其余三项是用户手动锁定，忽略设备探测值。
     *
     * 落库为字符串而不是 Int，是为了以后加减档位不会把老用户的值读成别的档。
     */
    val performanceTier: String = PerformanceTier.AUTO.key,

    /**
     * 视觉引擎选择（见 [AiEngineRegistry]）。空串 = 该角色默认档。
     *
     * 存 id 而不是下标，档位增删不会把老用户的值读成别的引擎。
     */
    val visualEngineId: String = "",

    /** 文本塔选择。空串 = 默认（当前即 Mago v1）。 */
    val textEngineId: String = "",
    /** 相册主列表排版模式：grid / list。 */
    val albumsMainLayout: String = "grid",
    /** 相册主列表列数：1 列表 / 2~4 网格。 */
    val albumsGridColumns: Int = 2,
    /** 用户自定义文件夹顺序；空表示按 createdAt DESC。 */
    val albumOrderIds: List<Long> = emptyList(),
    /** 首页自动堆叠总开关（），默认开启。 */
    val autoStackAlbumsInGallery: Boolean = true,
    /** 单个文件夹显式关闭首页堆叠的 id 集合。 */
    val albumStackDisabledIds: Set<Long> = emptySet(),
    /** 网格卡片快捷喜欢按钮（），默认关闭以避免误触。 */
    val gridQuickFavorite: Boolean = false,
    /** 可选在线视觉翻译 API（默认关闭，纯离线）。 */
    val translateApiEnabled: Boolean = false,
    val translateApiBaseUrl: String = "",
    val translateApiKey: String = "",
    val translateApiModel: String = "",
    val translateApiSavedKeys: Map<String, String> = emptyMap(),
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val DARK = booleanPreferencesKey("dark_theme")
        val LAYOUT = stringPreferencesKey("layout")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val SORT_BY = stringPreferencesKey("sort_by")
        val SORT_ASC = booleanPreferencesKey("sort_asc")
        val LOCK_ENABLED = booleanPreferencesKey("lock_enabled")
        val PIN_HASH = stringPreferencesKey("pin_hash")
        val PIN_SALT = stringPreferencesKey("pin_salt")
        val DECOY_PIN_HASH = stringPreferencesKey("decoy_pin_hash")
        val DECOY_PIN_SALT = stringPreferencesKey("decoy_pin_salt")
        val PIN_FAILED_ATTEMPTS = intPreferencesKey("pin_failed_attempts")
        val PIN_LOCKED_UNTIL_MS = longPreferencesKey("pin_locked_until_ms")
        val FLAG_SECURE = booleanPreferencesKey("flag_secure")
        val TAG_THRESHOLDS = stringPreferencesKey("tag_thresholds_json")
        val TAGGING_MODE = stringPreferencesKey("tagging_mode")
        val TAGGING_ACCELERATION = stringPreferencesKey("tagging_acceleration")
        val TAGGING_OPTIMIZE_GRAPH = booleanPreferencesKey("tagging_optimize_graph")
        val TAGGING_VIDEO_KEYFRAMES = booleanPreferencesKey("tagging_video_keyframes")
        val TAGGING_PROFILE = stringPreferencesKey("tagging_profile")
        val TRANSLATE_API_ENABLED = booleanPreferencesKey("translate_api_enabled")
        val TRANSLATE_API_BASE_URL = stringPreferencesKey("translate_api_base_url")
        val TRANSLATE_API_KEY = stringPreferencesKey("translate_api_key")
        val TRANSLATE_API_MODEL = stringPreferencesKey("translate_api_model")
        val TRANSLATE_API_SAVED_KEYS = stringPreferencesKey("translate_api_saved_keys_json")
        val TAGGING_SENSITIVITY = stringPreferencesKey("tagging_sensitivity")
        val TAGGING_MAX_TAGS = intPreferencesKey("tagging_max_tags")
        val AUTOMATIC_TAG_LIMIT = intPreferencesKey("automatic_tag_limit")
        val TAGGING_INCLUDE_CHARACTERS = booleanPreferencesKey("tagging_include_characters")
        val TOUCH_PARTICLES_ENABLED = booleanPreferencesKey("touch_particles_enabled")
        val BIOMETRIC_UNLOCK_ENABLED = booleanPreferencesKey("biometric_unlock_enabled")
        val IGNORED_SERIES_SIGNATURES = stringPreferencesKey("ignored_series_signatures_json")
        val TRASH_RETENTION_DAYS = intPreferencesKey("trash_retention_days")
        // hotfix.14: new key so an old persisted `true` (default before this release) falls
        // back to the safe `false` instead of silently re-enabling the noisy e621 head.
        val ENABLE_FURRY_JTP = booleanPreferencesKey("enable_furry_jtp_v2")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")
        val ALBUM_LAYOUT = stringPreferencesKey("album_layout")
        val GYRO_3D_ENABLED = booleanPreferencesKey("gyro_3d_enabled")
        val SERIAL_HIGH_PRECISION = booleanPreferencesKey("serial_high_precision")
        val PERFORMANCE_TIER = stringPreferencesKey("performance_tier")
        val ALBUMS_MAIN_LAYOUT = stringPreferencesKey("albums_main_layout")
        val ALBUMS_GRID_COLUMNS = intPreferencesKey("albums_grid_columns")
        val ALBUM_ORDER_IDS = stringPreferencesKey("album_order_ids")
        val AUTO_STACK_ALBUMS = booleanPreferencesKey("auto_stack_albums_in_gallery")
        val ALBUM_STACK_DISABLED_IDS = stringPreferencesKey("album_stack_disabled_ids")
        val GRID_QUICK_FAVORITE = booleanPreferencesKey("grid_quick_favorite")
        val VISUAL_ENGINE_ID = stringPreferencesKey("visual_engine_id")
        val TEXT_ENGINE_ID = stringPreferencesKey("text_engine_id")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val resolvedSens = TaggingSensitivity.fromStored(prefs[Keys.TAGGING_SENSITIVITY])
        val rawAlbumLayout = prefs[Keys.ALBUM_LAYOUT] ?: "grid"
            val rawAlbumsMainLayout = prefs[Keys.ALBUMS_MAIN_LAYOUT] ?: "grid"
            AppSettings(
            darkTheme = prefs[Keys.DARK] ?: true,
            layout = prefs[Keys.LAYOUT] ?: "grid",
            gridColumns = (prefs[Keys.GRID_COLUMNS] ?: 3).coerceIn(2, 4),
            sortBy = prefs[Keys.SORT_BY] ?: "time",
            sortAsc = prefs[Keys.SORT_ASC] ?: false,
            lockEnabled = prefs[Keys.LOCK_ENABLED] ?: false,
            pinHash = prefs[Keys.PIN_HASH],
            pinSalt = prefs[Keys.PIN_SALT],
            decoyPinHash = prefs[Keys.DECOY_PIN_HASH],
            decoyPinSalt = prefs[Keys.DECOY_PIN_SALT],
            pinFailedAttempts = prefs[Keys.PIN_FAILED_ATTEMPTS] ?: 0,
            pinLockedUntilMs = prefs[Keys.PIN_LOCKED_UNTIL_MS] ?: 0L,
            flagSecure = prefs[Keys.FLAG_SECURE] ?: true,
            tagThresholds = parseThresholds(prefs[Keys.TAG_THRESHOLDS]),
            taggingMode = prefs[Keys.TAGGING_MODE] ?: TaggingMode.FAST.name,
            taggingAcceleration = prefs[Keys.TAGGING_ACCELERATION]
                ?: TaggingAcceleration.CPU.name,
            taggingOptimizeGraph = prefs[Keys.TAGGING_OPTIMIZE_GRAPH] ?: true,
            taggingVideoKeyframes = prefs[Keys.TAGGING_VIDEO_KEYFRAMES] ?: true,
            taggingProfile = prefs[Keys.TAGGING_PROFILE] ?: TaggingProfile.AUTO.name,
            taggingSensitivity = resolvedSens.name,
            taggingMaxTags = resolvedSens.resolveAutomaticLimit(prefs[Keys.AUTOMATIC_TAG_LIMIT], prefs[Keys.TAGGING_MAX_TAGS]),
            taggingIncludeCharacters = prefs[Keys.TAGGING_INCLUDE_CHARACTERS] ?: false,
            touchParticlesEnabled = prefs[Keys.TOUCH_PARTICLES_ENABLED] ?: true,
            biometricUnlockEnabled = prefs[Keys.BIOMETRIC_UNLOCK_ENABLED] ?: false,
            ignoredSeriesSignatures = SeriesClusterDetector.decodeIgnoredSignatures(
                prefs[Keys.IGNORED_SERIES_SIGNATURES],
            ),
            trashRetentionDays = (prefs[Keys.TRASH_RETENTION_DAYS] ?: 30).coerceIn(1, 365),
            enableFurryJtp = prefs[Keys.ENABLE_FURRY_JTP] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            disclaimerAccepted = prefs[Keys.DISCLAIMER_ACCEPTED] ?: false,
            albumLayout = if (rawAlbumLayout in setOf("grid", "staggered", "list")) rawAlbumLayout else "grid",
            // 「图片 3D 空间效果」已并入看图页顶部「3D 空间」按钮：key 从未写入过时按 false 处理
            // （老用户遗留的 `true` 不再被任何渲染路径读取，见字段注释）。
            gyro3dEnabled = prefs[Keys.GYRO_3D_ENABLED] ?: false,
            serialHighPrecision = prefs[Keys.SERIAL_HIGH_PRECISION] ?: false,
            performanceTier = PerformanceTier.fromKey(prefs[Keys.PERFORMANCE_TIER]).key,
            albumsMainLayout = if (rawAlbumsMainLayout in setOf("grid", "list")) rawAlbumsMainLayout else "grid",
            albumsGridColumns = (prefs[Keys.ALBUMS_GRID_COLUMNS] ?: 2).coerceIn(1, 4),
            albumOrderIds = decodeIds(prefs[Keys.ALBUM_ORDER_IDS]),
            autoStackAlbumsInGallery = prefs[Keys.AUTO_STACK_ALBUMS] ?: true,
            albumStackDisabledIds = decodeIds(prefs[Keys.ALBUM_STACK_DISABLED_IDS]).toSet(),
            gridQuickFavorite = prefs[Keys.GRID_QUICK_FAVORITE] ?: false,
            visualEngineId = prefs[Keys.VISUAL_ENGINE_ID] ?: "",
            textEngineId = prefs[Keys.TEXT_ENGINE_ID] ?: "",
            translateApiEnabled = prefs[Keys.TRANSLATE_API_ENABLED] ?: false,
            translateApiBaseUrl = prefs[Keys.TRANSLATE_API_BASE_URL] ?: "",
            translateApiKey = prefs[Keys.TRANSLATE_API_KEY] ?: "",
            translateApiModel = prefs[Keys.TRANSLATE_API_MODEL] ?: "",
            translateApiSavedKeys = run {
                val parsed = parseStringMap(prefs[Keys.TRANSLATE_API_SAVED_KEYS]).toMutableMap()
                val curUrl = OnlineVlmTranslator.normalizeBaseUrl(prefs[Keys.TRANSLATE_API_BASE_URL] ?: "")
                val curKey = (prefs[Keys.TRANSLATE_API_KEY] ?: "").trim()
                if (curUrl.isNotBlank() && curKey.isNotBlank() && curUrl !in parsed) {
                    parsed[curUrl] = curKey
                }
                parsed
            },
        )
    }

    suspend fun setAlbumLayout(value: String) {
        val safe = if (value in setOf("grid", "staggered", "list")) value else "grid"
        context.settingsDataStore.edit { it[Keys.ALBUM_LAYOUT] = safe }
    }

    suspend fun setPerformanceTier(value: String) {
        val safe = PerformanceTier.fromKey(value).key
        context.settingsDataStore.edit { it[Keys.PERFORMANCE_TIER] = safe }
    }

    /** 切换视觉引擎。只接受注册表里真实存在且可切换的 id，其余写入空串（回落默认档）。 */
    suspend fun setVisualEngineId(engineId: String) {
        val safe = AiEngineRegistry.byId(engineId)
            ?.takeIf { it.role == AiEngineRole.VISUAL && it.selectable }
            ?.id
            ?: ""
        context.settingsDataStore.edit { it[Keys.VISUAL_ENGINE_ID] = safe }
    }

    suspend fun setTextEngineId(engineId: String) {
        val safe = AiEngineRegistry.byId(engineId)
            ?.takeIf { it.role == AiEngineRole.TEXT }
            ?.id
            ?: ""
        context.settingsDataStore.edit { it[Keys.TEXT_ENGINE_ID] = safe }
    }

    suspend fun setSerialHighPrecision(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SERIAL_HIGH_PRECISION] = enabled }
    }

    /**
     * 旧版「图片 3D 空间效果」写入入口。
     *
     * 已废弃：设置页开关已移除，3D（含陀螺仪视差）只由图页顶部按钮控制。
     * 保留方法仅为兼容旧调用方与 DataStore 里的历史 key，新代码不得调用。
     */
    @Deprecated("3D 效果只看图页顶部按钮控制，请改用 spatialEnabledIds")
    suspend fun setGyro3dEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.GYRO_3D_ENABLED] = enabled }
    }

    suspend fun setEnableFurryJtp(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ENABLE_FURRY_JTP] = enabled }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.settingsDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setDisclaimerAccepted(accepted: Boolean) {
        context.settingsDataStore.edit { it[Keys.DISCLAIMER_ACCEPTED] = accepted }
    }

    suspend fun setTrashRetentionDays(days: Int) {
        context.settingsDataStore.edit {
            it[Keys.TRASH_RETENTION_DAYS] = days.coerceIn(1, 365)
        }
    }

    suspend fun ignoreSeriesSignature(signature: String) = ignoreSeriesSignatures(setOf(signature))

    suspend fun ignoreSeriesSignatures(signatures: Set<String>) {
        if (signatures.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val current = SeriesClusterDetector.decodeIgnoredSignatures(
                prefs[Keys.IGNORED_SERIES_SIGNATURES],
            ).toMutableSet()
            if (current.addAll(signatures.filter(String::isNotBlank))) {
                prefs[Keys.IGNORED_SERIES_SIGNATURES] =
                    SeriesClusterDetector.encodeIgnoredSignatures(current)
            }
        }
    }

    suspend fun clearIgnoredSeriesSignatures() {
        context.settingsDataStore.edit { it.remove(Keys.IGNORED_SERIES_SIGNATURES) }
    }

    suspend fun setTouchParticlesEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.TOUCH_PARTICLES_ENABLED] = enabled }
    }

    suspend fun setBiometricUnlockEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.BIOMETRIC_UNLOCK_ENABLED] = enabled }
    }

    suspend fun setDarkTheme(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.DARK] = value }
    }

    suspend fun setLayout(value: String) {
        context.settingsDataStore.edit { it[Keys.LAYOUT] = value }
    }

    suspend fun setGridColumns(value: Int) {
        context.settingsDataStore.edit {
            it[Keys.GRID_COLUMNS] = value.coerceIn(2, 4)
        }
    }

    suspend fun setAlbumsMainLayout(value: String) {
        val safe = if (value in setOf("grid", "list")) value else "grid"
        context.settingsDataStore.edit {
            it[Keys.ALBUMS_MAIN_LAYOUT] = safe
        }
    }

    suspend fun setAlbumsGridColumns(value: Int) {
        context.settingsDataStore.edit {
            it[Keys.ALBUMS_GRID_COLUMNS] = value.coerceIn(1, 4)
        }
    }

    suspend fun setAlbumOrderIds(ids: List<Long>) {
        context.settingsDataStore.edit {
            it[Keys.ALBUM_ORDER_IDS] = encodeIds(ids)
        }
    }

    suspend fun prependAlbumOrderId(id: Long) {
        if (id <= 0) return
        context.settingsDataStore.edit { prefs ->
            val existing = decodeIds(prefs[Keys.ALBUM_ORDER_IDS]).toMutableList()
            existing.remove(id)
            existing.add(0, id)
            prefs[Keys.ALBUM_ORDER_IDS] = encodeIds(existing)
        }
    }

    suspend fun setAutoStackAlbumsInGallery(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_STACK_ALBUMS] = enabled }
    }

    suspend fun setAlbumStackDisabled(albumId: Long, disabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            val ids = decodeIds(prefs[Keys.ALBUM_STACK_DISABLED_IDS]).toMutableSet()
            if (disabled) ids += albumId else ids -= albumId
            prefs[Keys.ALBUM_STACK_DISABLED_IDS] = encodeIds(ids)
        }
    }

    suspend fun setGridQuickFavorite(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.GRID_QUICK_FAVORITE] = enabled }
    }

    suspend fun setTranslateApi(
        enabled: Boolean,
        baseUrl: String,
        apiKey: String,
        model: String,
    ) {
        val normUrl = OnlineVlmTranslator.normalizeBaseUrl(baseUrl)
        val cleanKey = apiKey.trim()
        context.settingsDataStore.edit {
            it[Keys.TRANSLATE_API_ENABLED] = enabled
            it[Keys.TRANSLATE_API_BASE_URL] = normUrl
            it[Keys.TRANSLATE_API_KEY] = cleanKey
            it[Keys.TRANSLATE_API_MODEL] = model.trim()
            if (normUrl.isNotBlank() && cleanKey.isNotBlank()) {
                val saved = parseStringMap(it[Keys.TRANSLATE_API_SAVED_KEYS]).toMutableMap()
                saved[normUrl] = cleanKey
                it[Keys.TRANSLATE_API_SAVED_KEYS] = encodeStringMap(saved)
            }
        }
    }

    suspend fun removeSavedTranslateApiKey(baseUrl: String) {
        val normUrl = OnlineVlmTranslator.normalizeBaseUrl(baseUrl)
        if (normUrl.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val saved = parseStringMap(prefs[Keys.TRANSLATE_API_SAVED_KEYS]).toMutableMap()
            saved.remove(normUrl)
            prefs[Keys.TRANSLATE_API_SAVED_KEYS] = encodeStringMap(saved)
        }
    }

    private fun encodeIds(ids: Collection<Long>): String =
        ids.joinToString(",") { it.toString() }

    private fun decodeIds(raw: String?): List<Long> = raw
        ?.split(',')
        ?.mapNotNull { it.trim().toLongOrNull() }
        ?: emptyList()

    suspend fun setSort(by: String, asc: Boolean) {
        context.settingsDataStore.edit {
            it[Keys.SORT_BY] = by
            it[Keys.SORT_ASC] = asc
        }
    }

    suspend fun setTaggingDefaults(options: TaggingOptions) {
        context.settingsDataStore.edit { it.writeTaggingDefaults(options) }
    }

    /** Merge each UI change into the latest disk state, rather than replaying an older UI snapshot. */
    suspend fun updateTaggingDefaults(transform: (TaggingOptions) -> TaggingOptions) {
        context.settingsDataStore.edit { prefs ->
            val density = TaggingSensitivity.fromStored(prefs[Keys.TAGGING_SENSITIVITY])
            val current = AppSettings(
                taggingMode = prefs[Keys.TAGGING_MODE] ?: TaggingMode.FAST.name,
                taggingAcceleration = prefs[Keys.TAGGING_ACCELERATION] ?: TaggingAcceleration.CPU.name,
                taggingOptimizeGraph = prefs[Keys.TAGGING_OPTIMIZE_GRAPH] ?: true,
                taggingVideoKeyframes = prefs[Keys.TAGGING_VIDEO_KEYFRAMES] ?: true,
                taggingProfile = prefs[Keys.TAGGING_PROFILE] ?: TaggingProfile.AUTO.name,
                taggingSensitivity = density.name,
                taggingMaxTags = density.resolveAutomaticLimit(prefs[Keys.AUTOMATIC_TAG_LIMIT], prefs[Keys.TAGGING_MAX_TAGS]),
                taggingIncludeCharacters = prefs[Keys.TAGGING_INCLUDE_CHARACTERS] ?: false,
                enableFurryJtp = prefs[Keys.ENABLE_FURRY_JTP] ?: false,
            ).toTaggingOptions()
            prefs.writeTaggingDefaults(transform(current))
        }
    }

    private fun MutablePreferences.writeTaggingDefaults(options: TaggingOptions) {
        this[Keys.TAGGING_MODE] = options.mode.name
        this[Keys.TAGGING_ACCELERATION] = options.acceleration.name
        this[Keys.TAGGING_OPTIMIZE_GRAPH] = options.optimizeGraph
        this[Keys.TAGGING_VIDEO_KEYFRAMES] = options.videoKeyframes
        this[Keys.TAGGING_PROFILE] = options.profile.name
        this[Keys.TAGGING_SENSITIVITY] = options.sensitivity.name
        this[Keys.AUTOMATIC_TAG_LIMIT] = options.automaticTagLimit.asAutomaticTagLimit()
        this[Keys.TAGGING_INCLUDE_CHARACTERS] = options.includeCharacterTags
        this[Keys.ENABLE_FURRY_JTP] = options.enableFurryJtp
    }

    suspend fun setPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = salt.toHex()
        val hash = hashPin(pin, salt)
        context.settingsDataStore.edit {
            it[Keys.PIN_SALT] = saltHex
            it[Keys.PIN_HASH] = hash
            it[Keys.LOCK_ENABLED] = true
            it[Keys.PIN_FAILED_ATTEMPTS] = 0
            it[Keys.PIN_LOCKED_UNTIL_MS] = 0L
        }
    }

    suspend fun clearPin() {
        context.settingsDataStore.edit {
            it.remove(Keys.PIN_HASH)
            it.remove(Keys.PIN_SALT)
            it.remove(Keys.DECOY_PIN_HASH)
            it.remove(Keys.DECOY_PIN_SALT)
            it[Keys.PIN_FAILED_ATTEMPTS] = 0
            it[Keys.PIN_LOCKED_UNTIL_MS] = 0L
            it[Keys.LOCK_ENABLED] = false
            it[Keys.BIOMETRIC_UNLOCK_ENABLED] = false
        }
    }

    suspend fun recordPinFailure(nowMs: Long = System.currentTimeMillis()): Pair<Int, Long> {
        var nextAttempts = 0
        var nextLockUntil = 0L
        context.settingsDataStore.edit { prefs ->
            nextAttempts = (prefs[Keys.PIN_FAILED_ATTEMPTS] ?: 0) + 1
            val durationMs = calculatePinLockoutDurationMs(nextAttempts)
            nextLockUntil = if (durationMs > 0L) {
                maxOf(prefs[Keys.PIN_LOCKED_UNTIL_MS] ?: 0L, nowMs + durationMs)
            } else {
                0L
            }
            prefs[Keys.PIN_FAILED_ATTEMPTS] = nextAttempts
            prefs[Keys.PIN_LOCKED_UNTIL_MS] = nextLockUntil
        }
        return nextAttempts to nextLockUntil
    }

    suspend fun resetPinFailures() {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.PIN_FAILED_ATTEMPTS] = 0
            prefs[Keys.PIN_LOCKED_UNTIL_MS] = 0L
        }
    }

    suspend fun setDecoyPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = salt.toHex()
        val hash = hashPin(pin, salt)
        context.settingsDataStore.edit {
            it[Keys.DECOY_PIN_SALT] = saltHex
            it[Keys.DECOY_PIN_HASH] = hash
        }
    }

    suspend fun clearDecoyPin() {
        context.settingsDataStore.edit {
            it.remove(Keys.DECOY_PIN_HASH)
            it.remove(Keys.DECOY_PIN_SALT)
        }
    }

    suspend fun setFlagSecure(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.FLAG_SECURE] = enabled }
    }

    suspend fun setTagThreshold(tagId: String, threshold: Float?) {
        context.settingsDataStore.edit { prefs ->
            val current = parseThresholds(prefs[Keys.TAG_THRESHOLDS]).toMutableMap()
            if (threshold == null) {
                current.remove(tagId)
            } else {
                current[tagId] = threshold.coerceIn(0.10f, 0.95f)
            }
            if (current.isEmpty()) {
                prefs.remove(Keys.TAG_THRESHOLDS)
            } else {
                val json = JSONObject()
                current.forEach { (k, v) -> json.put(k, v.toDouble()) }
                prefs[Keys.TAG_THRESHOLDS] = json.toString()
            }
        }
    }

    suspend fun adjustTagThreshold(
        tagId: String,
        defaultThreshold: Float,
        delta: Float,
    ): Float {
        var updated = defaultThreshold
        context.settingsDataStore.edit { prefs ->
            val current = parseThresholds(prefs[Keys.TAG_THRESHOLDS]).toMutableMap()
            val base = current[tagId] ?: defaultThreshold.coerceIn(0.10f, 0.95f)
            updated = (base + delta).coerceIn(0.12f, 0.92f)
            current[tagId] = updated
            val json = JSONObject()
            current.forEach { (k, v) -> json.put(k, v.toDouble()) }
            prefs[Keys.TAG_THRESHOLDS] = json.toString()
        }
        return updated
    }

    suspend fun clearTagThresholds() {
        context.settingsDataStore.edit { it.remove(Keys.TAG_THRESHOLDS) }
    }

    suspend fun mergeTagThresholds(incoming: Map<String, Float>) {
        if (incoming.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val current = parseThresholds(prefs[Keys.TAG_THRESHOLDS]).toMutableMap()
            incoming.forEach { (k, v) ->
                if (v in 0.10f..0.95f && k !in current) {
                    current[k] = v
                }
            }
            if (current.isNotEmpty()) {
                val json = JSONObject()
                current.forEach { (k, v) -> json.put(k, v.toDouble()) }
                prefs[Keys.TAG_THRESHOLDS] = json.toString()
            }
        }
    }

    fun verifyPin(pin: String, settings: AppSettings): Boolean =
        verifyHash(pin, settings.pinSalt, settings.pinHash)

    fun verifyDecoyPin(pin: String, settings: AppSettings): Boolean =
        verifyHash(pin, settings.decoyPinSalt, settings.decoyPinHash)

    fun verifyPinMode(pin: String, settings: AppSettings): PinVerifyResult = when {
        verifyHash(pin, settings.pinSalt, settings.pinHash) -> PinVerifyResult.REAL
        verifyHash(pin, settings.decoyPinSalt, settings.decoyPinHash) -> PinVerifyResult.DECOY
        else -> PinVerifyResult.INVALID
    }

    private fun verifyHash(pin: String, salt: String?, expected: String?): Boolean {
        if (salt.isNullOrBlank() || expected.isNullOrBlank() || salt.length % 2 != 0) return false
        val saltBytes = runCatching {
            salt.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }.getOrNull() ?: return false
        val actual = hashPin(pin, saltBytes)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.US_ASCII),
            actual.toByteArray(Charsets.US_ASCII),
        )
    }

    private fun parseThresholds(raw: String?): Map<String, Float> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, Float>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optDouble(key, Double.NaN)
                if (!value.isNaN() && value > 0.0 && value < 1.0) {
                    result[key] = value.toFloat()
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun hashPin(pin: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 150_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
                .toHex()
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        internal fun parseStringMap(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val out = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "").trim()
                    if (k.isNotBlank() && v.isNotBlank()) out[k] = v
                }
                out
            }.getOrDefault(emptyMap())
        }

        internal fun encodeStringMap(map: Map<String, String>): String {
            val obj = JSONObject()
            map.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) obj.put(k, v)
            }
            return obj.toString()
        }

        fun calculatePinLockoutDurationMs(failedAttempts: Int): Long = when {
            failedAttempts < 5 -> 0L
            failedAttempts <= 6 -> 30_000L
            failedAttempts <= 8 -> 120_000L
            else -> 300_000L
        }
    }
}
