package com.pictag.app.data

import android.content.Context
import android.media.MediaDataSource
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * All local secrets are protected by a non-exportable AES-256 key held by Android Keystore.
 *
 * Media no longer runs bulk bytes through the Keystore key. That key only wraps a
 * random per-install media key; media files are encrypted in small AES-GCM chunks
 * with the media key. Keeping the Keystore key out of the hot path is what makes
 * multi-megabyte videos open and tag quickly instead of crawling through a
 * hardware-backed cipher.
 *
 * Formats:
 * - "PTG1" legacy: 12-byte IV + whole-file AES-GCM ciphertext. Decryption only.
 * - "PTG3" current: 4-byte magic + 4-byte chunk size + chunks of
 *   12-byte IV + AES-GCM ciphertext. AAD includes the chunk index.
 *
 * The SQLCipher passphrase stays in the legacy small-blob format encrypted with
 * the Keystore key.
 */
class CryptoManager(
    context: Context,
    private val masterKeyOverride: SecretKey? = null,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val random = SecureRandom()

    @Volatile
    private var cachedKey: SecretKey? = masterKeyOverride

    @Volatile
    private var cachedMediaKey: SecretKey? = null

    @Synchronized
    fun databasePassphrase(): ByteArray {
        val stored = prefs.getString(KEY_DB_PASSPHRASE, null)
        if (stored != null) {
            return decrypt(Base64.decode(stored, Base64.NO_WRAP))
        }
        val randomBytes = ByteArray(32).also { random.nextBytes(it) }
        // Use printable hex so the passphrase never contains NUL bytes on the SQLCipher bridge.
        val passphrase = randomBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            .toByteArray(Charsets.UTF_8)
        prefs.edit()
            .putString(KEY_DB_PASSPHRASE, Base64.encodeToString(encrypt(passphrase), Base64.NO_WRAP))
            .commit()
        return passphrase
    }

    /** Small secret blob encrypted directly by the Keystore key (IV + ciphertext). */
    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        return iv + ciphertext
    }

    /** Small secret blob encrypted by the Keystore key (legacy format). */
    fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > IV_SIZE) { "ciphertext too short" }
        val iv = blob.copyOfRange(0, IV_SIZE)
        val ciphertext = blob.copyOfRange(IV_SIZE, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    /** Writes the current chunked media format. Closes [input] and [output] when done. */
    fun encrypt(input: InputStream, output: OutputStream) {
        val out = DataOutputStream(BufferedOutputStream(output, BUFFER_SIZE))
        try {
            out.write(MAGIC_V3)
            out.writeInt(CHUNK_SIZE)
            val key = mediaKey()
            val buffer = ByteArray(CHUNK_SIZE)
            val iv = ByteArray(IV_SIZE)
            val ciphertext = ByteArray(CHUNK_SIZE + TAG_SIZE)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            var index = 0L
            while (true) {
                val read = readUpTo(input, buffer, 0, buffer.size)
                if (read <= 0) break
                random.nextBytes(iv)
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(chunkAad(index))
                val written = cipher.doFinal(buffer, 0, read, ciphertext, 0)
                out.write(iv)
                out.write(ciphertext, 0, written)
                index++
                if (read < buffer.size) break
            }
            out.flush()
        } finally {
            runCatching { input.close() }
            runCatching { out.close() }
        }
    }

    fun encryptBytes(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        encrypt(ByteArrayInputStream(input), out)
        out.close()
        return out.toByteArray()
    }

    /** Decrypts either the current PTG3 format or the legacy PTG1 format. */
    fun decrypt(
        input: InputStream,
        output: OutputStream,
        onBytesRead: ((Long) -> Unit)? = null,
    ) {
        val tracked = if (onBytesRead != null) {
            CountingInputStream(input, onBytesRead)
        } else {
            input
        }
        val source = DataInputStream(tracked)
        try {
            val magic = ByteArray(HEADER_SIZE)
            readFully(source, magic)
            when {
                magic.contentEquals(MAGIC_V3) -> {
                    val chunkSize = source.readInt()
                    require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
                        "unsupported media chunk size"
                    }
                    val out = BufferedOutputStream(output, BUFFER_SIZE)
                    val key = mediaKey()
                    val iv = ByteArray(IV_SIZE)
                    val ciphertext = ByteArray(chunkSize + TAG_SIZE)
                    val plain = ByteArray(chunkSize + TAG_SIZE)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    var index = 0L
                    while (true) {
                        val ivRead = readUpTo(source, iv, 0, IV_SIZE)
                        if (ivRead == 0) break
                        require(ivRead == IV_SIZE) { "truncated media header" }
                        val read = readUpTo(source, ciphertext, 0, ciphertext.size)
                        require(read >= TAG_SIZE) { "truncated media chunk" }
                        cipher.init(
                            Cipher.DECRYPT_MODE,
                            key,
                            GCMParameterSpec(TAG_BITS, iv),
                        )
                        cipher.updateAAD(chunkAad(index))
                        val plainLen = cipher.doFinal(ciphertext, 0, read, plain, 0)
                        out.write(plain, 0, plainLen)
                        index++
                    }
                    out.flush()
                }

                magic.contentEquals(MAGIC_V1) -> {
                    val iv = ByteArray(IV_SIZE)
                    readFully(source, iv)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        key(),
                        GCMParameterSpec(TAG_BITS, iv),
                    )
                    CipherInputStream(source, cipher).use { plain ->
                        plain.copyTo(output, BUFFER_SIZE)
                    }
                }

                else -> throw IOException("not a PicTag encrypted file")
            }
        } finally {
            runCatching { source.close() }
            runCatching { output.close() }
        }
    }

    fun decryptBytes(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        decrypt(ByteArrayInputStream(input), out)
        out.close()
        return out.toByteArray()
    }

    /** Streams a PicTag file as plaintext; the caller owns and closes the stream. */
    fun decryptingInputStream(
        file: File,
        onBytesRead: ((Long) -> Unit)? = null,
    ): InputStream {
        val raw = file.inputStream()
        val input = if (onBytesRead != null) {
            CountingInputStream(raw, onBytesRead)
        } else {
            raw
        }
        try {
            val magic = ByteArray(HEADER_SIZE)
            readFully(input, magic)
            return when {
                magic.contentEquals(MAGIC_V3) -> {
                    val chunkSize = DataInputStream(input).readInt()
                    require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
                        "unsupported media chunk size"
                    }
                    ChunkedDecryptingInputStream(input, mediaKey(), chunkSize)
                }

                magic.contentEquals(MAGIC_V1) -> {
                    val iv = ByteArray(IV_SIZE)
                    readFully(input, iv)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        key(),
                        GCMParameterSpec(TAG_BITS, iv),
                    )
                    CipherInputStream(input, cipher)
                }

                else -> throw IOException("not a PicTag encrypted file")
            }
        } catch (e: Exception) {
            input.close()
            throw e
        }
    }

    /** True for files written before the chunked media format. */
    fun isLegacy(file: File): Boolean {
        if (!file.isFile || file.length() < HEADER_SIZE) return false
        return runCatching {
            file.inputStream().use { input ->
                val magic = ByteArray(HEADER_SIZE)
                readFully(input, magic)
                magic.contentEquals(MAGIC_V1)
            }
        }.getOrDefault(false)
    }

    /**
     * Opens an O(1) random-access [MediaDataSource] over a `PTG3` chunked encrypted file.
     * Decrypts only the 1 MB chunks touched by `MediaPlayer` or `MediaMetadataRetriever`
     * with a 3-chunk in-memory cache, eliminating startup decryption wait and temp files.
     */
    fun openMediaDataSource(file: File): MediaDataSource {
        if (!file.isFile || file.length() < 8L) {
            throw IOException("not a PTG3 encrypted file")
        }
        val raf = RandomAccessFile(file, "r")
        return try {
            val magic = ByteArray(HEADER_SIZE)
            raf.readFully(magic)
            if (!magic.contentEquals(MAGIC_V3)) {
                throw IOException("random access only supported for PTG3")
            }
            val chunkSize = raf.readInt()
            if (chunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
                throw IOException("unsupported media chunk size: $chunkSize")
            }
            PtG3MediaDataSource(
                raf = raf,
                fileLength = raf.length(),
                chunkSize = chunkSize,
                key = mediaKey(),
            )
        } catch (e: Exception) {
            runCatching { raf.close() }
            throw e
        }
    }

    private class PtG3MediaDataSource(
        private val raf: RandomAccessFile,
        private val fileLength: Long,
        private val chunkSize: Int,
        private val key: SecretKey,
    ) : MediaDataSource() {
        private val overhead = (IV_SIZE + TAG_SIZE).toLong()
        private val frameStride = chunkSize.toLong() + overhead
        private val payloadBytes = (fileLength - 8L).coerceAtLeast(0L)
        private val totalChunks: Long
        private val totalPlainSize: Long
        private val lastFrameEncryptedBytes: Int
        private var closed = false

        private val chunkCache = object : LinkedHashMap<Long, ByteArray>(4, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<Long, ByteArray>?,
            ): Boolean = size > 3
        }

        init {
            if (payloadBytes == 0L) {
                totalChunks = 0L
                totalPlainSize = 0L
                lastFrameEncryptedBytes = 0
            } else {
                val fullChunks = payloadBytes / frameStride
                val rem = payloadBytes % frameStride
                if (rem == 0L) {
                    totalChunks = fullChunks
                    totalPlainSize = fullChunks * chunkSize
                    lastFrameEncryptedBytes = (chunkSize + TAG_SIZE)
                } else {
                    if (rem <= overhead) throw IOException("truncated PTG3 media chunk")
                    totalChunks = fullChunks + 1L
                    totalPlainSize = fullChunks * chunkSize + (rem - overhead)
                    lastFrameEncryptedBytes = (rem - IV_SIZE).toInt()
                }
            }
        }

        @Synchronized
        override fun getSize(): Long = totalPlainSize

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (closed) throw IOException("MediaDataSource closed")
            if (size <= 0) return 0
            if (position < 0L || position >= totalPlainSize) return -1

            val toRead = minOf(size.toLong(), totalPlainSize - position).toInt()
            var copied = 0
            while (copied < toRead) {
                val absPos = position + copied
                val chunkIndex = absPos / chunkSize
                val inChunkOffset = (absPos % chunkSize).toInt()
                val plainChunk = loadChunk(chunkIndex)
                val avail = plainChunk.size - inChunkOffset
                if (avail <= 0) break
                val n = minOf(toRead - copied, avail)
                System.arraycopy(plainChunk, inChunkOffset, buffer, offset + copied, n)
                copied += n
            }
            return if (copied == 0) -1 else copied
        }

        private fun loadChunk(chunkIndex: Long): ByteArray {
            chunkCache[chunkIndex]?.let { return it }
            if (chunkIndex < 0L || chunkIndex >= totalChunks) {
                throw IOException("chunk out of bounds: $chunkIndex")
            }
            val encryptedLen = if (chunkIndex == totalChunks - 1L) {
                lastFrameEncryptedBytes
            } else {
                chunkSize + TAG_SIZE
            }
            val frameOffset = 8L + chunkIndex * frameStride
            val iv = ByteArray(IV_SIZE)
            val cipherBytes = ByteArray(encryptedLen)
            raf.seek(frameOffset)
            raf.readFully(iv)
            raf.readFully(cipherBytes)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(ByteBuffer.allocate(8).putLong(chunkIndex).array())
            val plain = cipher.doFinal(cipherBytes)
            chunkCache[chunkIndex] = plain
            return plain
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            chunkCache.clear()
            runCatching { raf.close() }
        }
    }

    private fun mediaKey(): SecretKey {
        cachedMediaKey?.let { return it }
        synchronized(this) {
            cachedMediaKey?.let { return it }
            val stored = prefs.getString(KEY_MEDIA_DEK, null)
            val dek = if (stored != null) {
                decrypt(Base64.decode(stored, Base64.NO_WRAP))
            } else {
                ByteArray(32).also { random.nextBytes(it) }.also { created ->
                    prefs.edit()
                        .putString(
                            KEY_MEDIA_DEK,
                            Base64.encodeToString(encrypt(created), Base64.NO_WRAP),
                        )
                        .commit()
                }
            }
            require(dek.size == 32) { "invalid media key" }
            return SecretKeySpec(dek, "AES").also { cachedMediaKey = it }
        }
    }

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)
                ?.secretKey
            val key = existing ?: generateKey()
            cachedKey = key
            return key
        }
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun chunkAad(index: Long): ByteArray =
        ByteBuffer.allocate(8).putLong(index).array()

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) throw IOException("truncated encrypted file")
            offset += read
        }
    }

    private fun readUpTo(
        input: InputStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, offset + total, length - total)
            if (read < 0) break
            if (read == 0) continue
            total += read
        }
        return total
    }

    private class CountingInputStream(
        private val input: InputStream,
        private val onBytesRead: (Long) -> Unit,
    ) : InputStream() {
        private var total = 0L

        override fun read(): Int {
            val value = input.read()
            if (value >= 0) {
                total++
                onBytesRead(total)
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = input.read(buffer, offset, length)
            if (read > 0) {
                total += read
                onBytesRead(total)
            }
            return read
        }

        override fun available(): Int = input.available()

        override fun close() {
            input.close()
        }
    }

    private class ChunkedDecryptingInputStream(
        private val input: InputStream,
        private val key: SecretKey,
        private val chunkSize: Int,
    ) : InputStream() {
        private var chunk = ByteArray(0)
        private var position = 0
        private var index = 0L
        private var ended = false

        private fun readUpTo(buffer: ByteArray, offset: Int, length: Int): Int {
            var total = 0
            while (total < length) {
                val read = input.read(buffer, offset + total, length - total)
                if (read < 0) break
                if (read == 0) continue
                total += read
            }
            return total
        }

        private fun ensureChunk(): Boolean {
            while (position >= chunk.size) {
                if (ended) return false
                val iv = ByteArray(IV_SIZE)
                val ivRead = readUpTo(iv, 0, IV_SIZE)
                if (ivRead == 0) {
                    ended = true
                    return false
                }
                if (ivRead != IV_SIZE) throw IOException("truncated media header")
                val ciphertext = ByteArray(chunkSize + TAG_SIZE)
                val read = readUpTo(ciphertext, 0, ciphertext.size)
                if (read < TAG_SIZE) throw IOException("truncated media chunk")
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(ByteBuffer.allocate(8).putLong(index).array())
                chunk = cipher.doFinal(ciphertext, 0, read)
                position = 0
                index++
                if (read < ciphertext.size) ended = true
            }
            return true
        }

        override fun read(): Int {
            if (!ensureChunk()) return -1
            return chunk[position++].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (!ensureChunk()) return -1
            val count = minOf(length, chunk.size - position)
            System.arraycopy(chunk, position, buffer, offset, count)
            position += count
            return count
        }

        override fun available(): Int = chunk.size - position

        override fun close() {
            input.close()
        }
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pictag_master_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_SIZE = 12
        private const val TAG_SIZE = TAG_BITS / 8
        private const val BUFFER_SIZE = 64 * 1024
        private const val CHUNK_SIZE = 1024 * 1024
        private const val MIN_CHUNK_SIZE = 64 * 1024
        private const val MAX_CHUNK_SIZE = 8 * 1024 * 1024
        private val MAGIC = byteArrayOf(0x50, 0x54, 0x47) // "PTG"
        private val MAGIC_V1 = MAGIC + byteArrayOf(0x31) // "PTG1"
        private val MAGIC_V3 = MAGIC + byteArrayOf(0x33) // "PTG3"
        private const val HEADER_SIZE = 4
        private const val PREFS = "pictag_secrets"
        private const val KEY_DB_PASSPHRASE = "db_passphrase_v1"
        private const val KEY_MEDIA_DEK = "media_dek_v3"
    }
}
