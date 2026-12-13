package com.pictag.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

/**
 * Android does not let a normal app change its launcher label/icon at runtime.
 * The supported workaround is a set of <activity-alias> components with fixed
 * labels/icons; exactly one is enabled at a time. All of this works offline.
 */
object LauncherIconManager {
    private const val PREFS = "pictag_launcher"
    private const val KEY_ALIAS = "alias"
    private const val KEY_CUSTOM_NAME = "custom_name"
    private const val CUSTOM_SHORTCUT_ID = "pictag_custom_launcher"
    private const val CUSTOM_ICON_NAME = "custom_launcher_icon.png"
    const val DEFAULT_KEY = "default"

    enum class PinResult {
        PINNED,
        UPDATED,
        UNSUPPORTED,
        FAILED,
    }

    data class Preset(
        val key: String,
        val alias: String,
        val labelRes: Int,
        val iconRes: Int,
        val description: String,
    )

    val presets = listOf(
        Preset(
            key = DEFAULT_KEY,
            alias = "LauncherDefault",
            labelRes = R.string.app_name,
            iconRes = R.drawable.ic_launcher_v5_preview,
            description = "默认的图库外观",
        ),
        Preset(
            key = "album",
            alias = "LauncherAlbum",
            labelRes = R.string.launcher_album,
            iconRes = R.drawable.ic_launcher_album,
            description = "中性相册图标",
        ),
        Preset(
            key = "files",
            alias = "LauncherFiles",
            labelRes = R.string.launcher_files,
            iconRes = R.drawable.ic_launcher_folder,
            description = "看起来像文件管理器",
        ),
        Preset(
            key = "toolbox",
            alias = "LauncherToolbox",
            labelRes = R.string.launcher_toolbox,
            iconRes = R.drawable.ic_launcher_tools,
            description = "中性工具箱外观",
        ),
        Preset(
            key = "notes",
            alias = "LauncherNotes",
            labelRes = R.string.launcher_notes,
            iconRes = R.drawable.ic_launcher_note,
            description = "看起来像备忘录",
        ),
        Preset(
            key = "calculator",
            alias = "LauncherCalculator",
            labelRes = R.string.launcher_calculator,
            iconRes = R.drawable.ic_launcher_calculator,
            description = "看起来像计算器",
        ),
        Preset(
            key = "weather",
            alias = "LauncherWeather",
            labelRes = R.string.launcher_weather,
            iconRes = R.drawable.ic_launcher_weather,
            description = "看起来像天气应用",
        ),
        Preset(
            key = "music",
            alias = "LauncherMusic",
            labelRes = R.string.launcher_music,
            iconRes = R.drawable.ic_launcher_music,
            description = "看起来像音乐播放器",
        ),
    )

    fun currentKey(context: Context): String {
        val stored = prefs(context).getString(KEY_ALIAS, DEFAULT_KEY)
        return presets.firstOrNull { it.key == stored }?.key ?: DEFAULT_KEY
    }

    fun currentPreset(context: Context): Preset =
        presets.firstOrNull { it.key == currentKey(context) } ?: presets.first()

    fun activeAppLabel(context: Context): String {
        val custom = customName(context)
        if (custom.isNotBlank()) return custom
        return context.getString(currentPreset(context).labelRes)
    }

    /** Renders the currently active desktop/disguise icon as a Bitmap for notification cards. */
    fun loadActiveAppIconBitmap(context: Context, sizePx: Int = 128): Bitmap? = runCatching {
        val customName = customName(context)
        val custom = if (customName.isNotBlank()) loadCustomIcon(context) else null
        if (custom != null) {
            return@runCatching if (custom.width == sizePx && custom.height == sizePx) {
                custom
            } else {
                Bitmap.createScaledBitmap(custom, sizePx, sizePx, true).also {
                    if (it !== custom) custom.recycle()
                }
            }
        }
        val preset = currentPreset(context)
        val resId = if (preset.key == DEFAULT_KEY) R.mipmap.ic_launcher_v4 else preset.iconRes
        val drawable = ContextCompat.getDrawable(context, resId)
            ?: ContextCompat.getDrawable(context, preset.iconRes)
            ?: return@runCatching null
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
        }
    }.getOrNull()

    /** Applies the saved alias. Called once when the app process starts. */
    fun applyStored(context: Context) {
        apply(context, currentKey(context), persist = false)
    }

    /**
     * Enables the chosen alias first, then disables the others. If a launcher
     * needs a moment, the icon/name updates without killing the running task.
     */
    fun apply(context: Context, key: String, persist: Boolean = true): Boolean {
        val target = presets.firstOrNull { it.key == key } ?: presets.first()
        // Persist synchronously BEFORE touching components. Enabling an alias can
        // make some launchers restart the process; if the write were asynchronous
        // the restart would read the old key and revert the icon.
        if (persist) {
            prefs(context).edit().putString(KEY_ALIAS, target.key).commit()
        }
        val pm = context.packageManager
        val targetEnabled = runCatching {
            setAliasState(pm, context, target, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            true
        }.getOrDefault(false)
        if (!targetEnabled) return false
        presets.filter { it.key != target.key }.forEach { preset ->
            runCatching {
                setAliasState(
                    pm,
                    context,
                    preset,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                )
            }
        }
        return true
    }

    fun customName(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_NAME, "").orEmpty()

    fun saveCustomName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_CUSTOM_NAME, name.trim()).commit()
    }

    fun clearCustomShortcutData(context: Context) {
        customIconFile(context).delete()
        prefs(context).edit().remove(KEY_CUSTOM_NAME).commit()
        runCatching {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return@runCatching
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.removeLongLivedShortcuts(listOf(CUSTOM_SHORTCUT_ID))
            } else {
                manager.removeDynamicShortcuts(listOf(CUSTOM_SHORTCUT_ID))
            }
        }
    }

    fun customIconFile(context: Context): File =
        File(context.filesDir, CUSTOM_ICON_NAME)

    fun loadCustomIcon(context: Context): Bitmap? = runCatching {
        val file = customIconFile(context)
        if (!file.exists()) null else BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull()

    /**
     * Saves a square, sampled copy of the picked image in app-private storage.
     * Returns the bitmap for the settings preview.
     */
    fun saveCustomIcon(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val side = minOf(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(
            decoded,
            (decoded.width - side) / 2,
            (decoded.height - side) / 2,
            side,
            side,
        )
        val scaled = Bitmap.createScaledBitmap(square, 512, 512, true)
        val output = customIconFile(context)
        return try {
            FileOutputStream(output).use { stream ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            scaled
        } catch (_: Exception) {
            scaled.recycle()
            null
        } finally {
            if (square !== decoded) decoded.recycle()
            if (scaled !== square) square.recycle()
        }
    }

    /**
     * MIUI/HyperOS gates requestPinShortcut behind a custom "桌面快捷方式"
     * app-op. This opens its "other permissions" editor when possible and
     * falls back to the standard app-details page.
     */
    fun openShortcutPermissionSettings(context: Context) {
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity",
            )
            putExtra("extra_pkgname", context.packageName)
            putExtra("extra_type", 1)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(miui); true }.getOrDefault(false)) return
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(details) }
    }

    fun isPinShortcutSupported(context: Context): Boolean = runCatching {
        context.getSystemService(ShortcutManager::class.java)
            ?.isRequestPinShortcutSupported == true
    }.getOrDefault(false)

    /**
     * Android does not expose a runtime "change the app icon" API. A pinned
     * launcher shortcut is the supported offline way to get an arbitrary name
     * and image; presets above remain the app's actual launcher aliases.
     */
    fun pinCustomShortcut(context: Context, name: String): PinResult {
        val manager = context.getSystemService(ShortcutManager::class.java)
            ?: return PinResult.UNSUPPORTED
        if (!manager.isRequestPinShortcutSupported) return PinResult.UNSUPPORTED
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val builder = ShortcutInfo.Builder(context, CUSTOM_SHORTCUT_ID)
            .setShortLabel(name.take(40))
            .setLongLabel(name)
            .setIntent(launch)
        val iconFile = customIconFile(context)
        if (iconFile.exists()) {
            BitmapFactory.decodeFile(iconFile.absolutePath)?.let { bitmap ->
                builder.setIcon(Icon.createWithAdaptiveBitmap(bitmap))
            }
        }
        val shortcut = builder.build()
        val wasPinned = runCatching {
            manager.pinnedShortcuts.any { it.id == CUSTOM_SHORTCUT_ID }
        }.getOrDefault(false)
        if (wasPinned) {
            return if (runCatching {
                    manager.updateShortcuts(listOf(shortcut))
                    true
                }.getOrDefault(false)
            ) {
                PinResult.UPDATED
            } else {
                PinResult.FAILED
            }
        }
        return if (runCatching {
                manager.requestPinShortcut(shortcut, null)
            }.getOrDefault(false)
        ) {
            PinResult.PINNED
        } else {
            PinResult.FAILED
        }
    }

    private fun setAliasState(
        pm: PackageManager,
        context: Context,
        preset: Preset,
        state: Int,
    ) {
        val component = ComponentName(
            context.packageName,
            "${context.packageName}.${preset.alias}",
        )
        pm.setComponentEnabledSetting(
            component,
            state,
            PackageManager.DONT_KILL_APP,
        )
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
