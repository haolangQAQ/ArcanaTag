package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.AppLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 第 4 批 P0-5：诊断日志不再被 import skip 刷屏淹没。
 *
 * 覆盖：
 *  1. E 级错误单独环形保留（默认 50 条），再多的 I 级日志也冲不掉；
 *  2. 超过 50 条后按 LRU 淘汰最旧的；
 *  3. 仅看错误(W/E)筛选能正确聚合多行异常栈、不把栈拆散；
 *  4. 清空后错误缓冲也归零。
 */
@RunWith(RobolectricTestRunner::class)
class AppLoggerErrorRingTest {

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppLogger.init(context)
        AppLogger.clear()
        AppLogger.flush()
    }

    @Test
    fun `errors survive a flood of info logs`() {
        AppLogger.e("Tag", "真正的报错 A")
        // 模拟导入大批量刷屏：2000 条 I 级日志
        repeat(2000) { AppLogger.i("Import", "noise $it") }
        AppLogger.flush()

        val errors = AppLogger.recentErrorEntries()
        assertTrue("错误缓冲不应被 I 日志冲掉", errors.isNotEmpty())
        assertTrue(
            "必须仍能找到那条真实报错",
            errors.any { it.contains("真正的报错 A") },
        )
    }

    @Test
    fun `error ring keeps at most fifty entries`() {
        repeat(80) { AppLogger.e("Tag", "err-$it") }
        AppLogger.flush()
        val errors = AppLogger.recentErrorEntries(AppLogger.MAX_ERROR_ENTRIES)
        assertEquals("错误缓冲上限必须是 50", AppLogger.MAX_ERROR_ENTRIES, AppLogger.errorCount())
        assertEquals(50, errors.size)
        assertTrue("应保留最新的", errors.last().contains("err-79"))
        assertTrue("最旧的应被淘汰", errors.none { it.contains("err-0") })
    }

    @Test
    fun `clear also resets the error ring`() {
        repeat(5) { AppLogger.e("Tag", "boom-$it") }
        AppLogger.flush()
        assertTrue(AppLogger.errorCount() > 0)
        AppLogger.clear()
        AppLogger.flush()
        assertEquals(0, AppLogger.errorCount())
    }

    @Test
    fun `problem entries keep multi line stack traces together`() {
        AppLogger.e(
            "Tagging",
            "打标失败 name=broken.webp mime=image/webp video=false",
            IllegalStateException("decode failed"),
        )
        AppLogger.i("Import", "普通信息")
        AppLogger.flush()

        val problems = AppLogger.recentProblemEntries(50)
        assertTrue("应至少筛出 1 条 W/E", problems.isNotEmpty())
        val entry = problems.last()
        // WP6 日志隐私：文件名默认脱敏为 <file>，不再原样落盘/入环。
        assertTrue("文件名必须脱敏", entry.contains("<file>"))
        assertFalse("不得出现原始文件名", entry.contains("broken.webp"))
        assertTrue("异常栈必须与条目连在一起，不能被拆散", entry.contains("IllegalStateException"))
        assertTrue("普通 I 日志必须被过滤掉", problems.none { it.contains("普通信息") })
    }
}
