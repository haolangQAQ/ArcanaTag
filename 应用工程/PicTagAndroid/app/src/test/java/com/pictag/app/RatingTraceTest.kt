package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.RatingTrace
import com.pictag.app.data.RoutedRating
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** hotfix.15 / stage 4: local structured R18 rating trace (opt-in, scores only, exportable/clearable). */
@RunWith(RobolectricTestRunner::class)
class RatingTraceTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RatingTrace.clear(context)
        RatingTrace.configure(context, false)
    }

    @After
    fun tearDown() {
        RatingTrace.configure(context, false)
    }

    @Test
    fun disabledTraceWritesNothingAndEnabledTraceIsStructuredAndClearable() {
        RatingTrace.record(
            domain = RoutedRating.Domain.DRAWING,
            subject = RoutedRating.Domain.DRAWING,
            real = 0.1f,
            wd = floatArrayOf(0.6f, 0.2f, 0.15f, 0.05f),
            safety = 0.2f,
            anime = 0.3f,
            s36 = null,
            explicit = null,
            explicitSource = "not_run_drawing",
            score = 0.3f,
            conflict = false,
            missing = listOf("s36", "explicit"),
        )
        assertNull(RatingTrace.exportFile(context))

        RatingTrace.configure(context, true)
        RatingTrace.record(
            domain = RoutedRating.Domain.DRAWING,
            subject = RoutedRating.Domain.DRAWING,
            real = 0.1f,
            wd = floatArrayOf(0.6f, 0.2f, 0.15f, 0.05f),
            safety = 0.2f,
            anime = 0.3f,
            s36 = null,
            explicit = null,
            explicitSource = "not_run_drawing",
            score = 0.3f,
            conflict = false,
            missing = listOf("s36", "explicit"),
        )
        val file = RatingTrace.exportFile(context)
        assertNotNull(file)
        val lines = file!!.readLines()
        assertTrue(lines.size == 1)
        val line = lines.single()
        assertTrue(line.contains("\"domain\":\"DRAWING\""))
        assertTrue(line.contains("\"review\":false"))
        assertTrue(line.contains("\"missing\":[\"s36\",\"explicit\"]"))
        val json = org.json.JSONObject(line)
        val wd = json.getJSONArray("wd")
        assertTrue(wd.length() == 4)
        assertTrue(kotlin.math.abs(wd.getDouble(0) - 0.6) < 1e-4)
        assertTrue("不得记录文件名/路径等隐私字段", !line.contains("path") && !line.contains("name"))

        RatingTrace.clear(context)
        assertNull(RatingTrace.exportFile(context))
    }
}
