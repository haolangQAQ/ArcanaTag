package com.pictag.app

import com.pictag.app.data.OnlineVlmConfig
import com.pictag.app.data.OnlineVlmRegion
import com.pictag.app.data.OnlineVlmTranslator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class OnlineVlmTranslatorTest {

    @Test
    fun resolveEndpointAppendsChatCompletionsAndFixesCommonTypos() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            OnlineVlmTranslator.resolveEndpoint("https://api.openai.com/v1"),
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            OnlineVlmTranslator.resolveEndpoint("https://api.openai.com/v1/"),
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            OnlineVlmTranslator.resolveEndpoint("https://api.openai.com/v1/chat/completions"),
        )
        assertEquals(
            "https://deepseek.com/chat/completions",
            OnlineVlmTranslator.resolveEndpoint("https//deepseek.com"),
        )
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            OnlineVlmTranslator.resolveEndpoint("127.0.0.1:11434/v1"),
        )
    }

    @Test
    fun presetsCoverDomesticOverseasAndLocalProviders() {
        val regions = OnlineVlmTranslator.PRESETS.map { it.region }.toSet()
        assertTrue(OnlineVlmRegion.DOMESTIC in regions)
        assertTrue(OnlineVlmRegion.OVERSEAS in regions)
        assertTrue(OnlineVlmRegion.LOCAL in regions)
        assertTrue(OnlineVlmTranslator.PRESETS.all { it.baseUrl.isNotBlank() && it.defaultModel.isNotBlank() })
        assertTrue(OnlineVlmTranslator.PRESETS.any { it.id == "deepseek" && it.defaultModel == "deepseek-flash" })
        assertTrue(OnlineVlmTranslator.PRESETS.any { it.id == "minimax" && it.baseUrl == "https://api.minimaxi.com/v1" })
    }

    @Test
    fun parseResponseBlocksSalvagesTruncatedJsonArray() {
        val truncated = """
            [
              {"box":[100,200,500,600],"lang":"EN","source":"HELLO","translation":"你好"},
              {"box":[600,100,900,400],"lang":"JA","source":"待って","translation":"等等"
        """.trimIndent()
        val blocks = OnlineVlmTranslator.parseResponseBlocks(truncated, 1000, 1000)
        assertEquals(1, blocks.size)
        assertEquals("你好", blocks[0].translation)
    }

    @Test
    fun safetyFilterAndBalanceResponsesAreParsed() {
        assertTrue(
            OnlineVlmTranslator.isSafetyBlockedResponse("""{"choices":[{"finish_reason":"content_filter","message":{"content":""}}]}"""),
        )
        val ds = OnlineVlmTranslator.parseBalanceResponse(
            "api.deepseek.com",
            """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00","granted_balance":"10.00","topped_up_balance":"100.00"}]}""",
        )
        assertTrue(ds != null && ds.success && ds.summary.contains("110.00"))

        val sf = OnlineVlmTranslator.parseBalanceResponse(
            "api.siliconflow.cn",
            """{"code":20000,"status":true,"data":{"balance":"0.88","chargeBalance":"88.00","totalBalance":"88.88"}}""",
        )
        assertTrue(sf != null && sf.success && sf.summary.contains("88.88"))
    }

    @Test
    fun parseResponseBlocksStripsThinkAndMarkdownAndMapsCoordinates() {
        val raw = """
            <think>thinking</think>
            ```json
            [
              {"box":[100,200,500,600],"lang":"EN","source":"WHAT?!","translation":"什么？！"},
              {"box":[0.6,0.1,0.9,0.4],"lang":"JA","source":"待って","translation":"等等"}
            ]
            ```
        """.trimIndent()
        val blocks = OnlineVlmTranslator.parseResponseBlocks(raw, 1000, 2000)
        assertEquals(2, blocks.size)
        assertEquals(100, blocks[0].left)
        assertEquals(400, blocks[0].top)
        assertEquals(500, blocks[0].right)
        assertEquals(1200, blocks[0].bottom)
        assertEquals("EN", blocks[0].lang)
        assertEquals("什么？！", blocks[0].translation)
        assertEquals(600, blocks[1].left)
        assertEquals(200, blocks[1].top)
        assertEquals(900, blocks[1].right)
        assertEquals(800, blocks[1].bottom)
        assertEquals("JA", blocks[1].lang)
        assertEquals("等等", blocks[1].translation)
    }

    @Test
    fun parseResponseBlocksReturnsEmptyOnMalformedPayload() {
        assertTrue(OnlineVlmTranslator.parseResponseBlocks("not json", 500, 500).isEmpty())
    }

    @Test
    fun testConnectionReportsSuccessAndHttpErrors() = runBlocking {
        var status = 200
        var body = """{"choices":[{"message":{"content":"OK"}}]}"""
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val r = reader.read(buf, read, contentLen - read)
                                if (r <= 0) break
                                read += r
                            }
                        }
                        val payload = body.toByteArray(Charsets.UTF_8)
                        val header = "HTTP/1.1 $status OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().use { os ->
                            os.write(header.toByteArray(Charsets.US_ASCII))
                            os.write(payload)
                            os.flush()
                        }
                    }
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
            val cfg = OnlineVlmConfig(enabled = true, baseUrl = baseUrl, apiKey = "", model = "qwen2.5vl:7b")

            val ok = OnlineVlmTranslator.testConnection(cfg)
            assertTrue(ok.success)
            assertEquals(200, ok.httpCode)

            status = 401
            body = """{"error":{"message":"invalid api key"}}"""
            val unauth = OnlineVlmTranslator.testConnection(cfg)
            assertFalse(unauth.success)
            assertEquals(401, unauth.httpCode)
            assertTrue(unauth.message.contains("鉴权失败"))

            status = 404
            body = """{"error":{"message":"model not found"}}"""
            val notFound = OnlineVlmTranslator.testConnection(cfg)
            assertFalse(notFound.success)
            assertEquals(404, notFound.httpCode)

            status = 400
            body = """{"error":{"message":"image_url is not supported"}}"""
            val badReq = OnlineVlmTranslator.testConnection(cfg)
            assertFalse(badReq.success)
            assertEquals(400, badReq.httpCode)
            assertTrue(badReq.message.contains("视觉识图"))
        } finally {
            runCatching { server.close() }
            worker.interrupt()
        }
    }
}
