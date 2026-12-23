package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.ImportTaggingJournal
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagRule
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.toTaggingOptions
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagDensityDataTest {
    @Test fun oldPresetDoesNotBecomeAnExplicitLimitWhenDensityChanges() {
        for ((density, preset) in listOf(
            TaggingSensitivity.STRICT to 18,
            TaggingSensitivity.BALANCED to 26,
            TaggingSensitivity.RECALL to 34,
        )) {
            assertEquals(0, density.resolveAutomaticLimit(null, preset))
            assertEquals(13, density.resolveAutomaticLimit(null, 13))
            assertEquals(preset, density.resolveAutomaticLimit(preset, 13))
            assertEquals(0, density.resolveAutomaticLimit(0, 13))
        }
        assertEquals(18, TaggingSensitivity.BALANCED.resolveAutomaticLimit(null, 18))
        assertEquals(26, TaggingSensitivity.STRICT.resolveAutomaticLimit(null, 26))
    }

    @Test fun queuedJobsKeepTheirOwnDensityAfterLaterChangesAndRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(context)
        val previous = repo.settings.first().toTaggingOptions()
        val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
        val journal = ImportTaggingJournal(context, CryptoManager(context, masterKeyOverride = key))
        val scores = mapOf("test_high" to 0.82f, "test_mid" to 0.52f, "test_low" to 0.48f)
        val catalog = TagCatalog(scores.keys.map { name ->
            TagRule(name, name, name, "test", listOf(listOf(name)), 0.50f, emptyList(), 0.4f, emptyList())
        })
        try {
            repo.setTaggingDefaults(TaggingOptions(automaticTagLimit = 18))
            val jobs = TaggingSensitivity.entries.associateWith { density ->
                repo.updateTaggingDefaults { it.copy(sensitivity = density) }
                repo.updateTaggingDefaults { it.copy(videoKeyframes = !it.videoKeyframes) }
                val fresh = SettingsRepository(context).settings.first().toTaggingOptions()
                assertEquals(density, fresh.sensitivity)
                assertEquals(18, fresh.automaticTagLimit)
                journal.encodeForDatabase(fresh)
            }
            repo.updateTaggingDefaults { it.copy(sensitivity = TaggingSensitivity.BALANCED, automaticTagLimit = 0) }
            val expected = mapOf(
                TaggingSensitivity.STRICT to setOf("test_high"),
                TaggingSensitivity.BALANCED to setOf("test_high", "test_mid"),
                TaggingSensitivity.RECALL to scores.keys,
            )
            for ((density, bytes) in jobs) {
                val restored = journal.decodeFromDatabase(bytes)
                assertEquals(density, restored.sensitivity)
                assertEquals(18, restored.automaticTagLimit)
                val matches = catalog.mapScores(scores, sensitivity = restored.sensitivity)
                assertEquals(expected.getValue(density), matches.map { it.first.id }.toSet())
            }
        } finally {
            repo.setTaggingDefaults(previous)
        }
    }
}
