package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 依赖许可白名单（`ZeroGplAssetsTest` 只覆盖 assets，这里补 AAR / Gradle 依赖）。
 *
 * 两条防回退：
 * 1. `app/libs` 下每一个 `.aar` 都必须在 `THIRD_PARTY_LICENSES.md` 里有条目；
 * 2. 关键依赖（SQLCipher / ONNX Runtime / ML Kit）与「专有但可商用」分区必须存在。
 *
 * 只读文本，不联网、不加载 AAR。
 */
@RunWith(RobolectricTestRunner::class)
class DependencyLicenseWhitelistTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun licenseText(): String =
        context.assets.open("models/THIRD_PARTY_LICENSES.md")
            .bufferedReader()
            .use { it.readText() }

    @Test
    fun everyBundledAarIsListedInLicenseFile() {
        val text = licenseText()
        val libs = findLibsDir()
        if (libs == null) {
            // 拿不到目录时不假装通过：改为断言已知 AAR 必须在清单里
            listOf("llama-android", "onnxruntime-android").forEach { name ->
                assertTrue("$name 必须在许可清单中", text.contains(name, ignoreCase = true))
            }
            return
        }
        val aars = libs.listFiles { f -> f.isFile && f.name.endsWith(".aar", ignoreCase = true) }
            ?: emptyArray()
        assertTrue("app/libs 下应当至少有一个 AAR", aars.isNotEmpty())
        aars.forEach { aar ->
            val stem = aar.name.substringBeforeLast('.')
            assertTrue(
                "${aar.name} 未在 THIRD_PARTY_LICENSES.md 登记（AAR 也随 APK 分发，必须列许可）",
                text.contains(stem, ignoreCase = true),
            )
        }
    }

    @Test
    fun proprietaryButCommerciallyUsableSectionExists() {
        val text = licenseText()
        assertTrue("必须有『专有但可商用』分区", text.contains("专有但可商用"))
        assertTrue("ML Kit 日文识别必须单列", text.contains("text-recognition-japanese"))
        assertTrue("ML Kit 必须标注条款来源", text.contains("ML Kit 服务条款"))
        // 专有组件不得被误写成开源许可
        val mlKitLine = text.lineSequence().firstOrNull { it.contains("text-recognition-japanese") }
            ?: error("找不到 ML Kit 条目")
        assertFalse("ML Kit 不能被标成 Apache/MIT 开源许可", mlKitLine.contains("Apache-2.0") || mlKitLine.contains("MIT"))
    }

    @Test
    fun criticalBinaryDependenciesAreListedWithTheirLicense() {
        val text = licenseText()
        val expectations = listOf(
            "llama-android" to "MIT",
            "llama.cpp" to "MIT",
            "onnxruntime-android" to "MIT",
            "sqlcipher" to "BSD-3-Clause",
        )
        expectations.forEach { (name, license) ->
            assertTrue("$name 必须在许可清单中", text.contains(name, ignoreCase = true))
            assertTrue("$name 的许可应写明 $license", text.contains(license, ignoreCase = true))
        }
    }

    /** 当前工作目录可能是仓库根或 app 模块，两种都试。 */
    private fun findLibsDir(): File? {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return listOf(
            File(cwd, "libs"),
            File(cwd, "app/libs"),
            File(cwd.parentFile ?: cwd, "app/libs"),
        ).firstOrNull { it.isDirectory }
    }
}
