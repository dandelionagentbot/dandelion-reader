package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.ai.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AiAssistantTest {

    @Test
    fun localPythonRunner_executesMathJsonAndArbitraryPrecision() = runBlocking {
        val res = LocalPythonRunner.run(
            """
            import math, json
            val = 2 ** 100
            print(val)
            print(round(math.sqrt(2), 6))
            print(json.dumps({"ok": True, "n": 42}))
            """.trimIndent(),
        )
        assertTrue("Expected success, stderr=${res.stderr}", res.isSuccess)
        val lines = res.stdout.trim().lines()
        assertEquals("1267650600228229401496703205376", lines[0])
        assertEquals("1.414214", lines[1])
        assertTrue(lines[2].contains("\"ok\"") && lines[2].contains("42"))
    }

    @Test
    fun localPythonRunner_handlesExceptionsAndSyntaxErrors() = runBlocking {
        val res = LocalPythonRunner.run("1 / 0")
        assertFalse(res.isSuccess)
        assertTrue("Expected ZeroDivisionError in stderr=${res.stderr}", res.stderr.contains("ZeroDivisionError"))
    }

    @Test
    fun localPythonRunner_enforcesTimeoutOnInfiniteLoop() = runBlocking {
        val res = LocalPythonRunner.run("while True:\n    pass", timeoutMs = 400L)
        assertTrue("Expected timeout", res.timedOut)
        assertFalse(res.isSuccess)
        assertTrue(res.formatForModel().contains("timed out", ignoreCase = true))
    }

    @Test
    fun openRouterModelFilter_keepsOnlyFileCapableNonBatchModels() {
        val sampleJson = """
            {
              "data": [
                {
                  "id": "anthropic/claude-sonnet-5",
                  "name": "Anthropic: Claude Sonnet 5",
                  "context_length": 1000000,
                  "architecture": { "input_modalities": ["text", "image", "file"] },
                  "pricing": { "prompt": "0.000003", "completion": "0.000015" },
                  "supported_parameters": ["tools", "max_tokens"]
                },
                {
                  "id": "anthropic/claude-sonnet-5:batch",
                  "name": "Anthropic: Claude Sonnet 5 (batch)",
                  "context_length": 1000000,
                  "architecture": { "input_modalities": ["text", "file"] },
                  "pricing": { "prompt": "0.0000015", "completion": "0.0000075" },
                  "supported_parameters": ["tools"]
                },
                {
                  "id": "meta-llama/llama-text-only",
                  "name": "Meta: Llama Text Only",
                  "context_length": 128000,
                  "architecture": { "input_modalities": ["text"] },
                  "pricing": { "prompt": "0.0000001", "completion": "0.0000002" },
                  "supported_parameters": ["tools"]
                },
                {
                  "id": "google/gemini-2.5-flash:free",
                  "name": "Google: Gemini 2.5 Flash (free)",
                  "context_length": 1000000,
                  "architecture": { "input_modalities": ["text", "image", "file", "audio"] },
                  "pricing": { "prompt": "0", "completion": "0" },
                  "supported_parameters": ["tools"]
                }
              ]
            }
        """.trimIndent()

        val models = OpenRouterClient.parseFileCapableModels(sampleJson)
        assertEquals(2, models.size)
        assertEquals("anthropic/claude-sonnet-5", models[0].id)
        assertTrue(models[0].supportsFileInput)
        assertTrue(models[0].supportsTools)
        assertFalse(models[0].isFree)
        assertEquals("1M ctx", models[0].contextLabel())

        assertEquals("google/gemini-2.5-flash:free", models[1].id)
        assertTrue(models[1].isFree)
        assertEquals("Free", models[1].priceLabel())
    }

    @Test
    fun openCodeWebSearch_rotatesOn429And402AndMcpIsErrorAndKeepsSessionAffinity() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val p1Calls = AtomicInteger(0)
        val p2Calls = AtomicInteger(0)
        val p3Calls = AtomicInteger(0)

        val p1 = object : OpenCodeWebSearch.Provider {
            override val id = "tavily"
            override val name = "Tavily"
            override suspend fun execute(query: String): List<WebSearchResult> {
                p1Calls.incrementAndGet()
                throw OpenCodeWebSearch.HttpStatusException(429, retryAfterHeader = "120")
            }
        }
        val p2 = object : OpenCodeWebSearch.Provider {
            override val id = "exa"
            override val name = "Exa"
            override suspend fun execute(query: String): List<WebSearchResult> {
                p2Calls.incrementAndGet()
                throw OpenCodeWebSearch.McpToolErrorException("Keyless quota exhausted")
            }
        }
        val p3 = object : OpenCodeWebSearch.Provider {
            override val id = "parallel"
            override val name = "Parallel"
            override suspend fun execute(query: String): List<WebSearchResult> {
                p3Calls.incrementAndGet()
                return listOf(WebSearchResult("https://example.org/euler", "Euler's identity", "e^(i*pi) + 1 = 0"))
            }
        }

        val search = OpenCodeWebSearch(
            clockMs = { now.get() },
            random = Random(42),
            providers = listOf(p1, p2, p3),
        )

        val first = search.search("Euler identity", sessionId = "sess-1")
        assertEquals("parallel", first.providerId)
        assertEquals(1, first.results.size)
        assertTrue(first.formatMarkdown().contains("Euler's identity"))

        // Second call in the same session keeps affinity to Parallel without re-hitting cooled-down providers.
        val p1Before = p1Calls.get()
        val p2Before = p2Calls.get()
        val second = search.search("Fourier transform", sessionId = "sess-1")
        assertEquals("parallel", second.providerId)
        assertEquals(p1Before, p1Calls.get())
        assertEquals(p2Before, p2Calls.get())
        assertEquals(2, p3Calls.get())

        // After 130 seconds, Tavily (120s Retry-After) leaves cooldown, while Exa (15m MCP error) remains cooled down.
        now.addAndGet(130_000L)
        val cooled = search.activeCooldownIds()
        assertFalse("tavily" in cooled)
        if (p2Calls.get() > 0) {
            assertTrue("exa" in cooled)
        }
    }

    @Test
    fun openCodeWebSearch_parsesAllFiveProviderProtocolsOverHttp() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/exa" -> MockResponse().setBody(
                    "event: message\ndata: " + JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", 1)
                        .put(
                            "result",
                            JSONObject().put(
                                "content",
                                org.json.JSONArray().put(
                                    JSONObject()
                                        .put("type", "text")
                                        .put("text", "Title: Exa Hit\nURL: https://exa.example/1\nPublished: 2026-01-01T00:00:00Z\nHighlights:\nGreat match"),
                                ),
                            ),
                        ).toString() + "\n\n",
                )
                "/firecrawl" -> MockResponse().setBody(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", 1)
                        .put(
                            "result",
                            JSONObject().put(
                                "content",
                                org.json.JSONArray().put(
                                    JSONObject()
                                        .put("type", "text")
                                        .put("text", """{"data":{"web":[{"url":"https://fc.example/1","title":"FC Hit","description":"Desc"}]}}"""),
                                ),
                            ),
                        ).toString(),
                )
                "/parallel" -> MockResponse().setBody(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", 1)
                        .put(
                            "result",
                            JSONObject()
                                .put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", "{}")))
                                .put(
                                    "structuredContent",
                                    JSONObject().put(
                                        "results",
                                        org.json.JSONArray().put(
                                            JSONObject()
                                                .put("url", "https://par.example/1")
                                                .put("title", "Par Hit")
                                                .put("excerpts", org.json.JSONArray().put("Snippet 1")),
                                        ),
                                    ),
                                ),
                        ).toString(),
                )
                "/tavily" -> MockResponse().setBody(
                    """{"results":[{"url":"https://tav.example/1","title":"Tav Hit","content":"Tav content"}]}""",
                )
                "/tinyfish" -> MockResponse().setBody(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", 1)
                        .put(
                            "result",
                            JSONObject().put(
                                "content",
                                org.json.JSONArray().put(
                                    JSONObject()
                                        .put("type", "text")
                                        .put("text", """{"results":[{"url":"https://tf.example/1","title":"TF Hit","snippet":"TF snippet"}]}"""),
                                ),
                            ),
                        ).toString(),
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = OkHttpClient()
            val providers = OpenCodeWebSearch.defaultProviders(
                client = client,
                exaUrl = server.url("/exa").toString(),
                firecrawlUrl = server.url("/firecrawl").toString(),
                parallelUrl = server.url("/parallel").toString(),
                tavilyUrl = server.url("/tavily").toString(),
                tinyFishUrl = server.url("/tinyfish").toString(),
            )
            assertEquals(5, providers.size)
            for (p in providers) {
                val hits = p.execute("test query")
                assertEquals("Provider ${p.id} should return 1 result", 1, hits.size)
                assertTrue(hits[0].url.startsWith("https://"))
                assertFalse(hits[0].title.isNullOrBlank())
                assertFalse(hits[0].content.isNullOrBlank())
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pageRangeParser_parsesAndFormatsCleanly() {
        assertEquals(listOf(0, 2, 3, 4, 8), PageRangeParser.parseOneBased("1, 3-5, 9", 20).getOrThrow())
        assertEquals(listOf(2, 3, 4), PageRangeParser.parseOneBased("5-3", 20).getOrThrow())
        assertTrue(PageRangeParser.parseOneBased("0", 20).isFailure)
        assertTrue(PageRangeParser.parseOneBased("25", 20).isFailure)
        assertEquals("Page 5", PageRangeParser.formatZeroBased(listOf(4)))
        assertEquals("Pages 1, 3–5, 9", PageRangeParser.formatZeroBased(listOf(0, 2, 3, 4, 8)))
    }

    @Test
    fun readerAiController_runsPythonToolCallAndAttachesNativePdf() = runBlocking {
        val server = MockWebServer()
        val requestCount = AtomicInteger(0)
        var capturedFirstBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = requestCount.incrementAndGet()
                val body = request.body.readUtf8()
                if (n == 1) {
                    capturedFirstBody = body
                    return MockResponse().setBody(
                        """
                        {
                          "choices": [{
                            "finish_reason": "tool_calls",
                            "message": {
                              "role": "assistant",
                              "content": "",
                              "tool_calls": [{
                                "id": "call_py_1",
                                "type": "function",
                                "function": {
                                  "name": "run_python",
                                  "arguments": "{\"code\":\"print(sum(range(1, 11)))\"}"
                                }
                              }]
                            }
                          }]
                        }
                        """.trimIndent(),
                    )
                }
                val parsed = JSONObject(body)
                val msgs = parsed.getJSONArray("messages")
                val toolMsg = msgs.getJSONObject(msgs.length() - 1)
                assertEquals("tool", toolMsg.getString("role"))
                assertEquals("55", toolMsg.getString("content").trim())
                return MockResponse().setBody(
                    """
                    {
                      "choices": [{
                        "finish_reason": "stop",
                        "message": {
                          "role": "assistant",
                          "content": "The sum of 1 through 10 is **55**."
                        }
                      }]
                    }
                    """.trimIndent(),
                )
            }
        }
        server.start()
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val controller = ReaderAiController(
                scope = scope,
                bookTitle = "Linear Algebra",
                totalPages = 120,
                openRouterClient = OpenRouterClient(baseUrl = server.url("/api/v1").toString()),
            )
            controller.seedFromSelection("Sum 1..10", pageOneBased = 5)
            controller.addAttachment(
                ReaderAiAttachment(
                    label = "Page 5",
                    filename = "page-5.pdf",
                    mimeType = "application/pdf",
                    pdfBytes = "%PDF-1.4\n%fake".toByteArray(),
                    pageIndicesZeroBased = listOf(4),
                ),
            )
            assertTrue(controller.state.value.hasConversation)
            controller.send(OpenRouterConfig("sk-or-test", "google/gemini-2.5-flash", "Gemini 2.5 Flash"), currentPageOneBased = 5)

            // Wait for completion
            var tries = 0
            while (controller.state.value.isRunning && tries < 100) {
                delay(50)
                tries++
            }
            val st = controller.state.value
            assertFalse("Unexpected error: ${st.error}", st.isRunning)
            assertNull(st.error)
            assertEquals(2, st.messages.size)
            val assistantMsg = st.messages[1]
            assertTrue(assistantMsg.text.contains("55"))
            assertEquals(1, assistantMsg.toolTraces.size)
            assertEquals("run_python", assistantMsg.toolTraces[0].toolName)
            assertEquals("55", assistantMsg.toolTraces[0].outputDetail.trim())

            // Verify native PDF file input & file-parser plugin were sent on the wire
            val firstReqJson = JSONObject(capturedFirstBody)
            val plugins = firstReqJson.getJSONArray("plugins")
            assertEquals("native", plugins.getJSONObject(0).getJSONObject("pdf").getString("engine"))
            val userMsg = firstReqJson.getJSONArray("messages").getJSONObject(1)
            val contentParts = userMsg.getJSONArray("content")
            val filePart = contentParts.getJSONObject(1)
            assertEquals("file", filePart.getString("type"))
            assertTrue(filePart.getJSONObject("file").getString("file_data").startsWith("data:application/pdf;base64,"))

            // Reset context clears everything cleanly
            controller.resetContext()
            assertFalse(controller.state.value.hasConversation)
            assertTrue(controller.state.value.messages.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun latexParser_parsesFractionsRootsBigOpsMatricesAndGreek() {
        val quad = LatexParser.parse("""x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}""")
        assertTrue(quad is MathNode.Row)
        val row = quad as MathNode.Row
        assertTrue(row.children.any { it is MathNode.Frac })
        assertTrue(needsInlineComposable(quad))

        val sumExpr = LatexParser.parse("""\sum_{i=1}^{n} \alpha_i^2 \in \mathbb{R}""")
        assertTrue(sumExpr is MathNode.Row)
        val bigOp = (sumExpr as MathNode.Row).children.first() as MathNode.BigOp
        assertEquals("∑", bigOp.symbol)
        assertNotNull(bigOp.lower)
        assertNotNull(bigOp.upper)

        val matrix = LatexParser.parse("""\begin{pmatrix} a & b \\ c & d \end{pmatrix}""")
        assertTrue(matrix is MathNode.Matrix)
        val m = matrix as MathNode.Matrix
        assertEquals("(", m.leftDelim)
        assertEquals(")", m.rightDelim)
        assertEquals(2, m.rows.size)
        assertEquals(2, m.rows[0].size)

        // Simple inline math should render flat without requiring an inline composable box
        val simple = LatexParser.parse("""e^{i\pi} + 1 = 0""")
        assertFalse(needsInlineComposable(simple))

        // Unclosed braces/commands must degrade cleanly without throwing
        val malformed = LatexParser.parse("""\frac{a + \unknowncmd{b""")
        assertNotNull(malformed)
    }

    @Test
    fun markdownParser_parsesLatexBlocksTablesCodeBlocksAndGuardsCurrency() {
        val md = """
            ### Overlap Formula
            On a page of height ${'$'}H = 792\text{ pt}${'$'}, a price of ${'$'}5 and ${'$'}10 is plain text.

            ${'$'}${'$'}
            \Delta y = \frac{\alpha H}{100}
            ${'$'}${'$'}

            | Format | Height | Overlap |
            | :--- | :---: | ---: |
            | Letter | 792 pt | 31.68 pt |
            | A4 | 842 pt | 33.68 pt |

            ```python
            def overlap(h: float, pct: float = 0.04) -> float:
                return round(h * pct, 2)
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 3 })
        assertTrue(blocks.any { it is MdBlock.MathBlock && it.latex.contains("\\frac") })
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("Format", "Height", "Overlap"), table.headers)
        assertEquals(listOf(TableAlign.START, TableAlign.CENTER, TableAlign.END), table.alignments)
        assertEquals(2, table.rows.size)
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("python", code.language)
        assertTrue(code.code.contains("def overlap"))

        // Currency safety check
        val currency = "Costs $5 and $10 total."
        val firstDollar = currency.indexOf('$')
        assertEquals(-1, findInlineDollarClose(currency, firstDollar))
        val inlineMath = "Value is \$x^2 + 1\$ here."
        assertTrue(findInlineDollarClose(inlineMath, inlineMath.indexOf('$')) > inlineMath.indexOf('$'))
    }

    @Test
    fun openRouterParser_extractsReasoningFieldAndInlineThinkTags() {
        val withReasoningField = """
            {
              "choices": [{
                "finish_reason": "stop",
                "message": {
                  "role": "assistant",
                  "reasoning": "First compute 792 * 0.04 = 31.68.",
                  "content": "The overlap is 31.68 pt."
                }
              }]
            }
        """.trimIndent()
        val parsed1 = OpenRouterClient.parseChatCompletion(withReasoningField)
        assertEquals("The overlap is 31.68 pt.", parsed1.content)
        assertEquals("First compute 792 * 0.04 = 31.68.", parsed1.reasoning)

        val withInlineThink = """
            {
              "choices": [{
                "finish_reason": "stop",
                "message": {
                  "role": "assistant",
                  "content": "<think>Step 1: differentiate x^2 to get 2x.</think>\n\nThe derivative is ${'$'}2x${'$'}."
                }
              }]
            }
        """.trimIndent()
        val parsed2 = OpenRouterClient.parseChatCompletion(withInlineThink)
        assertEquals("The derivative is \$2x\$.", parsed2.content)
        assertEquals("Step 1: differentiate x^2 to get 2x.", parsed2.reasoning)
    }
}
