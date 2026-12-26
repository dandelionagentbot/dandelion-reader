package app.dandelion.reader.ai

import app.dandelion.reader.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

enum class ReaderAiRole { USER, ASSISTANT }

data class ReaderAiAttachment(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val filename: String,
    val mimeType: String,
    val pdfBytes: ByteArray? = null,
    val textContent: String? = null,
    val pageIndicesZeroBased: List<Int> = emptyList(),
) {
    val sizeBytes: Int
        get() = pdfBytes?.size ?: textContent?.toByteArray(Charsets.UTF_8)?.size ?: 0
}

data class ReaderAiToolTrace(
    val id: String,
    val toolName: String,
    val inputSummary: String,
    val inputDetail: String,
    val outputDetail: String = "",
    val providerName: String? = null,
    val durationMs: Long = 0L,
    val isError: Boolean = false,
    val running: Boolean = false,
)

data class ReaderAiMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ReaderAiRole,
    val text: String,
    val reasoning: String? = null,
    val attachmentLabels: List<String> = emptyList(),
    val toolTraces: List<ReaderAiToolTrace> = emptyList(),
    val error: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class ReaderAiState(
    val messages: List<ReaderAiMessage> = emptyList(),
    val draftPrompt: String = "",
    val pendingAttachments: List<ReaderAiAttachment> = emptyList(),
    val isRunning: Boolean = false,
    val statusLabel: String? = null,
    val error: String? = null,
) {
    val hasConversation: Boolean
        get() = messages.isNotEmpty() || pendingAttachments.isNotEmpty() || draftPrompt.isNotBlank() || isRunning
}

object PageRangeParser {
    const val MAX_ATTACHED_PAGES = 20

    /**
     * Parses 1-based page/chapter specs like `"5"`, `"3-7"`, `"1, 4-6, 10"` into sorted distinct 0-based indices.
     */
    fun parseOneBased(spec: String, totalCount: Int, maxItems: Int = MAX_ATTACHED_PAGES): Result<List<Int>> {
        if (totalCount <= 0) {
            return Result.failure(IllegalArgumentException(tr("Document has no pages.", "El documento no tiene páginas.")))
        }
        val cleaned = spec
            .replace(Regex("(?i)\\b(?:pp?\\.?|pages?|págs?\\.?|ch\\.?|cap\\.?)\\b"), "")
            .replace('–', '-')
            .replace('—', '-')
            .trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException(tr("Enter a page or range (e.g. 4 or 3-5).", "Introduce una página o rango (p. ej. 4 o 3-5).")))
        }
        val selected = LinkedHashSet<Int>()
        val parts = cleaned.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts) {
            if ('-' in part) {
                val bounds = part.split('-').map { it.trim() }
                if (bounds.size != 2) {
                    return Result.failure(IllegalArgumentException(tr("Invalid range: $part", "Rango no válido: $part")))
                }
                val a = bounds[0].toIntOrNull()
                    ?: return Result.failure(IllegalArgumentException(tr("Invalid page number: ${bounds[0]}", "Número de página no válido: ${bounds[0]}")))
                val b = bounds[1].toIntOrNull()
                    ?: return Result.failure(IllegalArgumentException(tr("Invalid page number: ${bounds[1]}", "Número de página no válido: ${bounds[1]}")))
                val start = minOf(a, b)
                val end = maxOf(a, b)
                if (start < 1 || end > totalCount) {
                    return Result.failure(IllegalArgumentException(tr("Pages must be between 1 and $totalCount.", "Las páginas deben estar entre 1 y $totalCount.")))
                }
                for (p in start..end) {
                    selected += (p - 1)
                    if (selected.size > maxItems) {
                        return Result.failure(IllegalArgumentException(tr("Attach at most $maxItems pages at once.", "Adjunta como máximo $maxItems páginas a la vez.")))
                    }
                }
            } else {
                val p = part.toIntOrNull()
                    ?: return Result.failure(IllegalArgumentException(tr("Invalid page number: $part", "Número de página no válido: $part")))
                if (p < 1 || p > totalCount) {
                    return Result.failure(IllegalArgumentException(tr("Pages must be between 1 and $totalCount.", "Las páginas deben estar entre 1 y $totalCount.")))
                }
                selected += (p - 1)
                if (selected.size > maxItems) {
                    return Result.failure(IllegalArgumentException(tr("Attach at most $maxItems pages at once.", "Adjunta como máximo $maxItems páginas a la vez.")))
                }
            }
        }
        if (selected.isEmpty()) {
            return Result.failure(IllegalArgumentException(tr("No valid pages specified.", "No se especificaron páginas válidas.")))
        }
        return Result.success(selected.sorted())
    }

    fun formatZeroBased(pages: List<Int>, isChapter: Boolean = false): String {
        val sorted = pages.distinct().sorted()
        if (sorted.isEmpty()) return ""
        val runs = ArrayList<String>()
        var start = sorted[0]
        var prev = sorted[0]
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (cur == prev + 1) {
                prev = cur
            } else {
                runs += if (start == prev) "${start + 1}" else "${start + 1}–${prev + 1}"
                start = cur
                prev = cur
            }
        }
        runs += if (start == prev) "${start + 1}" else "${start + 1}–${prev + 1}"
        val single = sorted.size == 1
        val prefix = if (isChapter) {
            if (single) tr("Ch.", "Cap.") else tr("Ch.", "Caps.")
        } else {
            if (single) tr("Page", "Pág.") else tr("Pages", "Págs.")
        }
        return "$prefix ${runs.joinToString(", ")}"
    }
}

/**
 * In-memory per-reader-session AI conversation controller.
 * Reset automatically when the reader closes, or manually via [resetContext].
 */
class ReaderAiController(
    private val scope: CoroutineScope,
    private val bookTitle: String,
    private val bookAuthor: String = "",
    private val totalPages: Int = 0,
    private val isEpub: Boolean = false,
    private val openRouterClient: OpenRouterClient = OpenRouterClient(),
    private val webSearch: OpenCodeWebSearch = OpenCodeWebSearch(),
    private val pythonRunner: suspend (String) -> PythonExecutionResult = { code -> LocalPythonRunner.run(code) },
) {
    private val _state = MutableStateFlow(ReaderAiState())
    val state: StateFlow<ReaderAiState> = _state.asStateFlow()

    private var sessionId: String = UUID.randomUUID().toString()
    private val history = ArrayList<JSONObject>()
    private var conversationHasPdfFiles = false
    private var toolsSupportedForModel = true
    private var lastModelSlug: String? = null
    private var activeJob: Job? = null

    fun updateDraft(text: String) {
        _state.update { it.copy(draftPrompt = text, error = null) }
    }

    fun seedFromSelection(selectedText: String, pageOneBased: Int? = null) {
        val cleaned = selectedText.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return
        val locationHint = when {
            pageOneBased != null && isEpub -> tr(" (Ch. $pageOneBased)", " (Cap. $pageOneBased)")
            pageOneBased != null -> tr(" (p. $pageOneBased)", " (pág. $pageOneBased)")
            else -> ""
        }
        val prompt = tr(
            "Explain this passage$locationHint:\n\n\"$cleaned\"",
            "Explica este pasaje$locationHint:\n\n\"$cleaned\"",
        )
        _state.update { it.copy(draftPrompt = prompt, error = null) }
    }

    fun addAttachment(attachment: ReaderAiAttachment) {
        _state.update { cur ->
            val filtered = cur.pendingAttachments.filterNot {
                it.pageIndicesZeroBased.isNotEmpty() && it.pageIndicesZeroBased == attachment.pageIndicesZeroBased
            }
            cur.copy(pendingAttachments = filtered + attachment, error = null)
        }
    }

    fun removeAttachment(id: String) {
        _state.update { cur ->
            cur.copy(pendingAttachments = cur.pendingAttachments.filterNot { it.id == id })
        }
    }

    fun stop() {
        activeJob?.cancel()
        activeJob = null
        _state.update { it.copy(isRunning = false, statusLabel = null) }
    }

    fun resetContext() {
        activeJob?.cancel()
        activeJob = null
        webSearch.clearSession(sessionId)
        sessionId = UUID.randomUUID().toString()
        history.clear()
        conversationHasPdfFiles = false
        toolsSupportedForModel = true
        lastModelSlug = null
        _state.value = ReaderAiState()
    }

    fun send(
        config: OpenRouterConfig,
        currentPageOneBased: Int? = null,
        totalPagesOverride: Int? = null,
    ) {
        val current = _state.value
        if (current.isRunning) return
        val prompt = current.draftPrompt.trim()
        val attachments = current.pendingAttachments
        if (prompt.isEmpty() && attachments.isEmpty()) return
        if (!config.isConfigured) {
            _state.update {
                it.copy(error = tr("Configure your OpenRouter API key and model first.", "Configura primero tu clave API de OpenRouter y el modelo."))
            }
            return
        }

        if (lastModelSlug != config.modelSlug) {
            toolsSupportedForModel = true
            lastModelSlug = config.modelSlug
        }

        val effectivePrompt = prompt.ifBlank {
            tr("Explain the attached pages.", "Explica las páginas adjuntas.")
        }

        val userUiMessage = ReaderAiMessage(
            role = ReaderAiRole.USER,
            text = effectivePrompt,
            attachmentLabels = attachments.map { it.label },
        )
        val assistantPlaceholderId = UUID.randomUUID().toString()

        _state.update {
            it.copy(
                messages = it.messages + userUiMessage + ReaderAiMessage(
                    id = assistantPlaceholderId,
                    role = ReaderAiRole.ASSISTANT,
                    text = "",
                ),
                draftPrompt = "",
                pendingAttachments = emptyList(),
                isRunning = true,
                statusLabel = tr("Thinking…", "Pensando…"),
                error = null,
            )
        }

        activeJob = scope.launch {
            try {
                if (history.isEmpty()) {
                    history += JSONObject()
                        .put("role", "system")
                        .put("content", buildSystemPrompt(currentPageOneBased, totalPagesOverride ?: totalPages))
                }
                history += buildUserApiMessage(effectivePrompt, attachments)
                if (attachments.any { it.pdfBytes != null }) {
                    conversationHasPdfFiles = true
                }

                val toolsJson = buildToolsSchema()
                val collectedTraces = ArrayList<ReaderAiToolTrace>()
                val collectedReasoning = ArrayList<String>()

                var finalText = ""
                var rounds = 0
                while (rounds < MAX_TOOL_ROUNDS) {
                    rounds++
                    _state.update { it.copy(statusLabel = tr("Thinking…", "Pensando…")) }
                    val messagesArr = JSONArray().apply { history.forEach(::put) }

                    val response = try {
                        openRouterClient.chatCompletion(
                            apiKey = config.apiKey,
                            modelSlug = config.modelSlug,
                            messages = messagesArr,
                            tools = if (toolsSupportedForModel) toolsJson else null,
                            includeNativePdfPlugin = conversationHasPdfFiles,
                        )
                    } catch (_: OpenRouterToolsUnsupportedException) {
                        toolsSupportedForModel = false
                        openRouterClient.chatCompletion(
                            apiKey = config.apiKey,
                            modelSlug = config.modelSlug,
                            messages = messagesArr,
                            tools = null,
                            includeNativePdfPlugin = conversationHasPdfFiles,
                        )
                    }

                    response.reasoning?.takeIf { it.isNotBlank() }?.let { collectedReasoning += it }

                    if (response.toolCalls.isEmpty()) {
                        finalText = response.content.trim()
                        history += JSONObject()
                            .put("role", "assistant")
                            .put("content", finalText)
                        updateAssistantMessage(
                            id = assistantPlaceholderId,
                            text = finalText,
                            reasoning = collectedReasoning.joinToString("\n\n").takeIf { it.isNotBlank() },
                            traces = collectedTraces.toList(),
                            error = null,
                        )
                        break
                    }

                    // Preserve assistant tool-call envelope in OpenRouter conversation history.
                    history += response.rawMessageJson

                    for (tc in response.toolCalls) {
                        val trace = executeToolCall(tc, assistantPlaceholderId, collectedTraces)
                        history += JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", tc.id)
                            .put("content", trace.outputDetail)
                    }

                    if (rounds >= MAX_TOOL_ROUNDS) {
                        // One final completion without tools so the model can synthesize its answer.
                        _state.update { it.copy(statusLabel = tr("Summarizing…", "Resumiendo…")) }
                        val finalArr = JSONArray().apply { history.forEach(::put) }
                        val synthesis = openRouterClient.chatCompletion(
                            apiKey = config.apiKey,
                            modelSlug = config.modelSlug,
                            messages = finalArr,
                            tools = null,
                            includeNativePdfPlugin = conversationHasPdfFiles,
                        )
                        synthesis.reasoning?.takeIf { it.isNotBlank() }?.let { collectedReasoning += it }
                        finalText = synthesis.content.trim()
                        history += JSONObject().put("role", "assistant").put("content", finalText)
                        updateAssistantMessage(
                            id = assistantPlaceholderId,
                            text = finalText,
                            reasoning = collectedReasoning.joinToString("\n\n").takeIf { it.isNotBlank() },
                            traces = collectedTraces.toList(),
                            error = null,
                        )
                    }
                }

                _state.update { it.copy(isRunning = false, statusLabel = null) }
            } catch (e: CancellationException) {
                // Keep partial traces if any, remove blank placeholder if nothing was emitted.
                _state.update { cur ->
                    val cleaned = cur.messages.filterNot {
                        it.id == assistantPlaceholderId && it.text.isBlank() && it.toolTraces.isEmpty()
                    }
                    cur.copy(messages = cleaned, isRunning = false, statusLabel = null)
                }
                throw e
            } catch (e: Exception) {
                val errMsg = e.message?.takeIf { it.isNotBlank() } ?: tr("Request failed.", "Error en la solicitud.")
                // Roll back the failed trailing user/tool messages from API history if no assistant response completed.
                while (history.isNotEmpty() && history.last().optString("role") != "assistant" && history.last().optString("role") != "system") {
                    history.removeAt(history.lastIndex)
                }
                updateAssistantMessage(assistantPlaceholderId, "", null, null, errMsg)
                _state.update { it.copy(isRunning = false, statusLabel = null, error = errMsg) }
            }
        }
    }

    private suspend fun executeToolCall(
        tc: OpenRouterToolCall,
        assistantMessageId: String,
        traces: MutableList<ReaderAiToolTrace>,
    ): ReaderAiToolTrace {
        val args = runCatching { JSONObject(tc.argumentsJson) }.getOrElse { JSONObject() }
        val started = System.currentTimeMillis()
        return when (tc.name) {
            TOOL_RUN_PYTHON -> {
                val code = args.optString("code").trim()
                val firstLine = code.lineSequence().firstOrNull { it.isNotBlank() }?.take(64).orEmpty()
                val runningTrace = ReaderAiToolTrace(
                    id = tc.id,
                    toolName = TOOL_RUN_PYTHON,
                    inputSummary = firstLine.ifBlank { tr("Python snippet", "Código Python") },
                    inputDetail = code,
                    running = true,
                )
                traces += runningTrace
                _state.update { it.copy(statusLabel = tr("Running Python…", "Ejecutando Python…")) }
                updateAssistantMessage(assistantMessageId, "", null, traces.toList(), null)

                val result = pythonRunner(code)
                val finishedTrace = runningTrace.copy(
                    outputDetail = result.formatForModel(),
                    durationMs = result.durationMs.coerceAtLeast(System.currentTimeMillis() - started),
                    isError = !result.isSuccess,
                    running = false,
                )
                replaceTrace(traces, finishedTrace)
                updateAssistantMessage(assistantMessageId, "", null, traces.toList(), null)
                finishedTrace
            }
            TOOL_WEB_SEARCH -> {
                val query = args.optString("query").trim()
                val runningTrace = ReaderAiToolTrace(
                    id = tc.id,
                    toolName = TOOL_WEB_SEARCH,
                    inputSummary = query.take(80),
                    inputDetail = query,
                    running = true,
                )
                traces += runningTrace
                _state.update { it.copy(statusLabel = tr("Searching web…", "Buscando en la web…")) }
                updateAssistantMessage(assistantMessageId, "", null, traces.toList(), null)

                val finishedTrace = try {
                    val res = webSearch.search(
                        query = query,
                        sessionId = sessionId,
                        onProviderAttempt = { _, providerName ->
                            _state.update {
                                it.copy(statusLabel = tr("Searching via $providerName…", "Buscando en $providerName…"))
                            }
                        },
                    )
                    runningTrace.copy(
                        outputDetail = res.formatMarkdown(),
                        providerName = res.providerName,
                        durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                        isError = false,
                        running = false,
                    )
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    runningTrace.copy(
                        outputDetail = "Web search failed: ${e.message ?: "unknown error"}",
                        durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L),
                        isError = true,
                        running = false,
                    )
                }
                replaceTrace(traces, finishedTrace)
                updateAssistantMessage(assistantMessageId, "", null, traces.toList(), null)
                finishedTrace
            }
            else -> {
                val errTrace = ReaderAiToolTrace(
                    id = tc.id,
                    toolName = tc.name,
                    inputSummary = tc.name,
                    inputDetail = tc.argumentsJson,
                    outputDetail = "Unknown tool: ${tc.name}",
                    isError = true,
                    running = false,
                )
                traces += errTrace
                updateAssistantMessage(assistantMessageId, "", null, traces.toList(), null)
                errTrace
            }
        }
    }

    private fun replaceTrace(traces: MutableList<ReaderAiToolTrace>, updated: ReaderAiToolTrace) {
        val idx = traces.indexOfFirst { it.id == updated.id }
        if (idx >= 0) traces[idx] = updated else traces += updated
    }

    private fun updateAssistantMessage(
        id: String,
        text: String,
        reasoning: String?,
        traces: List<ReaderAiToolTrace>?,
        error: String?,
    ) {
        _state.update { cur ->
            cur.copy(
                messages = cur.messages.map { msg ->
                    if (msg.id != id) msg
                    else msg.copy(
                        text = if (text.isNotEmpty()) text else msg.text,
                        reasoning = reasoning ?: msg.reasoning,
                        toolTraces = traces ?: msg.toolTraces,
                        error = error,
                    )
                },
            )
        }
    }

    private fun buildSystemPrompt(currentPageOneBased: Int?, effectiveTotalPages: Int): String = buildString {
        append("You are an expert, concise reading assistant embedded in Dandelion Reader. ")
        append("The user is reading ")
        if (bookTitle.isNotBlank()) {
            append("\"").append(bookTitle).append("\"")
            if (bookAuthor.isNotBlank()) append(" by ").append(bookAuthor)
        } else {
            append("a document")
        }
        if (effectiveTotalPages > 0) {
            append(if (isEpub) " ($effectiveTotalPages chapters" else " ($effectiveTotalPages pages")
            if (currentPageOneBased != null) {
                append(if (isEpub) ", currently on chapter $currentPageOneBased" else ", currently on page $currentPageOneBased")
            }
            append(")")
        }
        append(".\n")
        append("Help the user understand passages, terminology, proofs, diagrams, and concepts clearly and accurately. ")
        append("Use any attached pages as primary context. ")
        append("You have two optional tools: `run_python` (sandboxed local Python 3 / MicroPython interpreter with math, cmath, json, re, collections, random, etc.—use `print(...)` to display results for calculations, numerical checks, or derivations) and `web_search` (for external definitions, references, or current facts). ")
        append("Use tools only when genuinely helpful; answer directly otherwise. ")
        append("Reply in the same language as the user's message. Format responses with clean Markdown, fenced code blocks with language tags, and LaTeX math (\$...\$ for inline formulas and \$\$...\$\$ for display equations).")
    }

    private fun buildUserApiMessage(prompt: String, attachments: List<ReaderAiAttachment>): JSONObject {
        val pdfAttachments = attachments.filter { it.pdfBytes != null }
        val textAttachments = attachments.filter { !it.textContent.isNullOrBlank() }

        val fullPrompt = if (textAttachments.isEmpty()) {
            prompt
        } else {
            buildString {
                append(prompt)
                for (att in textAttachments) {
                    append("\n\n--- Attached context: ").append(att.label).append(" ---\n")
                    append(att.textContent!!.take(28_000))
                }
            }
        }

        if (pdfAttachments.isEmpty()) {
            return JSONObject()
                .put("role", "user")
                .put("content", fullPrompt)
        }

        val contentArray = JSONArray()
        contentArray.put(JSONObject().put("type", "text").put("text", fullPrompt))
        for (att in pdfAttachments) {
            val b64 = Base64.getEncoder().encodeToString(att.pdfBytes!!)
            contentArray.put(
                JSONObject()
                    .put("type", "file")
                    .put(
                        "file",
                        JSONObject()
                            .put("filename", att.filename)
                            .put("file_data", "data:${att.mimeType};base64,$b64"),
                    ),
            )
        }
        return JSONObject()
            .put("role", "user")
            .put("content", contentArray)
    }

    companion object {
        const val TOOL_RUN_PYTHON = "run_python"
        const val TOOL_WEB_SEARCH = "web_search"
        private const val MAX_TOOL_ROUNDS = 8

        fun buildToolsSchema(): JSONArray = JSONArray()
            .put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", TOOL_RUN_PYTHON)
                            .put(
                                "description",
                                "Execute Python 3 code locally in a sandboxed MicroPython WASI runtime (supports math, cmath, json, re, collections, heapq, random, hashlib, struct, arbitrary-precision integers). Always use print(...) to output computed results.",
                            )
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject().put(
                                            "code",
                                            JSONObject()
                                                .put("type", "string")
                                                .put("description", "Python 3 source code to run."),
                                        ),
                                    )
                                    .put("required", JSONArray().put("code")),
                            ),
                    ),
            )
            .put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", TOOL_WEB_SEARCH)
                            .put(
                                "description",
                                "Search the web for definitions, references, papers, or up-to-date information beyond training knowledge.",
                            )
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put(
                                        "properties",
                                        JSONObject().put(
                                            "query",
                                            JSONObject()
                                                .put("type", "string")
                                                .put("description", "Web search query."),
                                        ),
                                    )
                                    .put("required", JSONArray().put("query")),
                            ),
                    ),
            )
    }
}
