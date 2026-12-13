package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.VaultArchiveManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 矩阵 T23：日志隐私与归档弱口令。
 *
 * 发布门槛 13.3 要求「日志默认不包含私人文件名、URI、密码或媒体内容」，
 * 13.1 要求弱口令被拒绝。这里固定住脱敏口径与密码强度下限。
 */
@RunWith(RobolectricTestRunner::class)
class LogPrivacyTest {

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppLogger.init(context)
        AppLogger.clear()
        AppLogger.flush()
    }

    @Test
    fun fileNamesUrisAndFullHashesAreRedacted() {
        val redacted = AppLogger.redact(
            "失败 file=/sdcard/DCIM/私人照片_2026.jpg uri=content://media/external/images/media/42 " +
                "hash=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        )
        assertFalse("不得保留原始文件名", redacted.contains("私人照片_2026.jpg"))
        assertTrue("文件名应替换为占位符", redacted.contains("<file>"))
        assertFalse("不得保留原始 URI", redacted.contains("content://media/external/images/media/42"))
        assertTrue(redacted.contains("<uri>"))
        assertFalse(
            "哈希全文不得进入日志",
            redacted.contains("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"),
        )
        assertTrue("保留前 8 位便于对账", redacted.contains("01234567…"))
    }

    @Test
    fun plainTextIsLeftIntact() {
        assertEquals("识别完成 已处理 12 张", AppLogger.redact("识别完成 已处理 12 张"))
        assertEquals("mediaId=88 stage=3", AppLogger.redact("mediaId=88 stage=3"))
    }

    @Test
    fun weakArchivePasswordsAreRejected() {
        assertEquals(8, VaultArchiveManager.MIN_PASSWORD_LENGTH)
        assertRejected("1234") { "4 位弱口令必须拒绝" }
        assertRejected("1234567") { "不足 8 位必须拒绝" }
        assertRejected("123456789") { "纯数字不足 10 位必须拒绝" }
        assertRejected("aaaaaaaa") { "重复字符必须拒绝" }
        // 合规样本：8 位以上、至少 3 种字符；纯数字需 10 位以上
        VaultArchiveManager.validatePasswordStrength("pictag2026")
        VaultArchiveManager.validatePasswordStrength("1234567890")
    }

    private fun assertRejected(password: String, message: () -> String) {
        val threw = runCatching { VaultArchiveManager.validatePasswordStrength(password) }.isFailure
        assertTrue(message(), threw)
    }
}
