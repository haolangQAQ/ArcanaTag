package com.pictag.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/**
 * #24 抽屉内滚动保护。
 *
 * 把「内容区继续向下滑」的残余位移与惯性全部吃掉，不让它冒泡到
 * ModalBottomSheet 的 drag-to-dismiss：
 * - 列表已经滚到顶，再往下滑 = 用户想把列表拉回顶部，不是想关掉抽屉；
 * - 抽屉只保留「拖拽句柄 / 返回键 / 遮罩点击」三条关闭路径，杜绝误返回。
 *
 * 用法：挂在抽屉里**可滚动内容**的 modifier 链上，且必须在 scrollable 之前：
 * `Modifier.nestedScroll(rememberConsumeSheetNestedScroll()).verticalScroll(state)`
 */
@Composable
internal fun rememberConsumeSheetNestedScroll(): NestedScrollConnection = remember {
    object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset = if (available.y > 0f) Offset(0f, available.y) else Offset.Zero

        override suspend fun onPostFling(
            consumed: Velocity,
            available: Velocity,
        ): Velocity = if (available.y > 0f) Velocity(0f, available.y) else Velocity.Zero
    }
}

internal fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

internal fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("PicTag Sync", text))
}
