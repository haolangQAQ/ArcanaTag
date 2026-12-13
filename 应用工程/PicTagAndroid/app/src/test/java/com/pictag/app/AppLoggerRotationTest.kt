package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** P0 #4：`filesDir/logs/pictag.log` 3 MiB 上限 + 2 份轮转 + 最近 N 行。 */
@RunWith(RobolectricTestRunner::class)
class AppLoggerRotationTest {
    private lateinit var context: Context
    private lateinit var dir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.filesDir, "logs")
        AppLogger.init(context)
        AppLogger.clear()
        AppLogger.flush()
    }

    @Test
    fun rotatesAtThreeMiBAndKeepsTwoBackups() {
        val payload = "x".repeat(64 * 1024)
        repeat(110) { AppLogger.writeLineForTest(payload) }
        AppLogger.flush()

        val current = File(dir, "pictag.log")
        val one = File(dir, "pictag.1.log")
        val two = File(dir, "pictag.2.log")
        // 写盘是异步的：并发跑整套用例时 flush() 返回后落盘可能还差一拍，
        // 这里给轮转文件一个有界等待，避免用固定时序断言异步行为。
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && !two.exists()) {
            AppLogger.flush()
            Thread.sleep(20)
        }
        assertTrue("当前日志必须存在", current.exists())
        assertTrue("必须产生第一份轮转", one.exists())
        assertTrue("必须产生第二份轮转", two.exists())
        assertTrue(
            "单文件不得超过 3 MiB + 一行",
            current.length() <= 3L * 1024 * 1024 + 64L * 1024,
        )
        assertTrue(one.length() <= 3L * 1024 * 1024 + 64L * 1024)
        assertFalseFile(File(dir, "pictag.3.log"))
    }

    @Test
    fun recentLinesHonorsLimitAndClearRemovesAllFiles() {
        repeat(5) { AppLogger.writeLineForTest("line_$it") }
        AppLogger.flush()
        assertEquals(listOf("line_2", "line_3", "line_4"), AppLogger.recentLines(3))
        assertEquals(5, AppLogger.recentLines(200).size)

        AppLogger.clear()
        AppLogger.flush()
        assertTrue(AppLogger.recentLines(200).isEmpty())
    }

    private fun assertFalseFile(file: File) {
        assertTrue("不应产生第 3 份轮转：${file.name}", !file.exists())
    }
}
