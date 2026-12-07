package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.CryptoManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class CryptoManagerTest {
    private lateinit var context: Context
    private lateinit var masterKey: SecretKey
    private lateinit var crypto: CryptoManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        masterKey = SecretKeySpec(keyBytes, "AES")
        crypto = CryptoManager(context, masterKeyOverride = masterKey)
    }

    @Test
    fun smallBlobRoundTrip() {
        val plain = "pictag-secret-blob-测试".toByteArray(Charsets.UTF_8)
        val encrypted = crypto.encrypt(plain)
        val decrypted = crypto.decrypt(encrypted)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun databasePassphraseIsStableAndPrintableHex() {
        val first = crypto.databasePassphrase()
        val second = crypto.databasePassphrase()
        assertArrayEquals(first, second)
        assertEquals(64, first.size)
        assertTrue(String(first, Charsets.UTF_8).all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun ptg3MultiChunkEncryptDecryptRoundTrip() {
        // 2.3 MB spans 3 chunks (1 MB + 1 MB + 0.3 MB) to exercise chunk index AADs.
        val payload = ByteArray(2_350_000) { (it * 31 + 7).toByte() }
        val out = ByteArrayOutputStream()
        crypto.encrypt(ByteArrayInputStream(payload), out)
        val ciphertext = out.toByteArray()

        assertTrue(ciphertext.copyOfRange(0, 4).contentEquals("PTG3".toByteArray()))

        val decryptedOut = ByteArrayOutputStream()
        crypto.decrypt(ByteArrayInputStream(ciphertext), decryptedOut)
        assertArrayEquals(payload, decryptedOut.toByteArray())

        // Also test streaming decryption from file.
        val temp = File(context.cacheDir, "test_ptg3.bin")
        try {
            temp.writeBytes(ciphertext)
            assertFalse(crypto.isLegacy(temp))
            val streamed = crypto.decryptingInputStream(temp).use { it.readBytes() }
            assertArrayEquals(payload, streamed)
        } finally {
            temp.delete()
        }
    }

    @Test(expected = Exception::class)
    fun ptg3RejectsTamperedCiphertext() {
        val payload = ByteArray(4096) { it.toByte() }
        val encrypted = crypto.encryptBytes(payload)
        encrypted[encrypted.lastIndex] = (encrypted[encrypted.lastIndex].toInt() xor 0xFF).toByte()
        crypto.decryptBytes(encrypted)
    }

    @Test
    fun ptg1LegacyDetectAndDecryptRoundTrip() {
        val plain = "legacy-ptg1-media-bytes-1234567890".toByteArray(Charsets.UTF_8)
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        val body = cipher.doFinal(plain)

        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            dos.write("PTG1".toByteArray(Charsets.US_ASCII))
            dos.write(iv)
            dos.write(body)
        }
        val legacyBytes = baos.toByteArray()
        val temp = File(context.cacheDir, "test_ptg1.bin")
        try {
            temp.writeBytes(legacyBytes)
            assertTrue(crypto.isLegacy(temp))
            val out = ByteArrayOutputStream()
            crypto.decrypt(temp.inputStream(), out)
            assertArrayEquals(plain, out.toByteArray())

            val streamed = crypto.decryptingInputStream(temp).use { it.readBytes() }
            assertArrayEquals(plain, streamed)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun ptg3RandomAccessMediaDataSourceReadsAcrossChunksAndBounds() {
        val payload = ByteArray(2_400_000) { ((it * 17 + 3) and 0xFF).toByte() }
        val temp = File(context.cacheDir, "test_ptg3_ds.bin")
        try {
            temp.outputStream().use { out ->
                crypto.encrypt(ByteArrayInputStream(payload), out)
            }
            crypto.openMediaDataSource(temp).use { ds ->
                assertEquals(payload.size.toLong(), ds.size)

                // Read spanning the 1 MB chunk boundary (1,048,576 bytes).
                val crossBuf = ByteArray(100_000)
                val crossRead = ds.readAt(1_000_000L, crossBuf, 0, crossBuf.size)
                assertEquals(crossBuf.size, crossRead)
                assertArrayEquals(
                    payload.copyOfRange(1_000_000, 1_100_000),
                    crossBuf,
                )

                // Read at tail and clamp near EOF.
                val tailBuf = ByteArray(10_000)
                val tailOffset = payload.size - 1234
                val tailRead = ds.readAt(tailOffset.toLong(), tailBuf, 0, tailBuf.size)
                assertEquals(1234, tailRead)
                assertArrayEquals(
                    payload.copyOfRange(tailOffset, payload.size),
                    tailBuf.copyOfRange(0, 1234),
                )

                // Seek backwards to chunk 0 after reading chunk 2.
                val headBuf = ByteArray(512)
                val headRead = ds.readAt(64L, headBuf, 0, headBuf.size)
                assertEquals(512, headRead)
                assertArrayEquals(payload.copyOfRange(64, 64 + 512), headBuf)

                assertEquals(-1, ds.readAt(payload.size.toLong(), tailBuf, 0, 16))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun ptg3MultiChunkEncryptBytesAndDecryptBytesExactLengths() {
        // Exercise reused Cipher and chunk buffers across >256 KB boundaries.
        val sizes = listOf(0, 1, 262_143, 262_144, 262_145, 700_000)
        for (size in sizes) {
            val payload = ByteArray(size) { ((it * 131 + 17) and 0xFF).toByte() }
            val encrypted = crypto.encryptBytes(payload)
            val decrypted = crypto.decryptBytes(encrypted)
            assertEquals("length mismatch for size=$size", size, decrypted.size)
            assertArrayEquals("content mismatch for size=$size", payload, decrypted)
        }
    }
}
