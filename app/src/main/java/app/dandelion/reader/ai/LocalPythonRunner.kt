package app.dandelion.reader.ai

import com.dylibso.chicory.log.Logger
import com.dylibso.chicory.runtime.HostFunction
import com.dylibso.chicory.runtime.ImportValues
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.WasmFunctionHandle
import com.dylibso.chicory.wasi.WasiExitException
import com.dylibso.chicory.wasi.WasiOptions
import com.dylibso.chicory.wasi.WasiPreview1
import com.dylibso.chicory.wasm.Parser
import com.dylibso.chicory.wasm.WasmModule
import com.dylibso.chicory.wasm.types.FunctionType
import com.dylibso.chicory.wasm.types.MemoryLimits
import com.dylibso.chicory.wasm.types.ValType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

data class PythonExecutionResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
) {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut

    fun formatForModel(): String = buildString {
        if (timedOut) {
            append("Execution timed out.")
            if (stdout.isNotBlank()) append("\n\nPartial stdout:\n").append(stdout)
            if (stderr.isNotBlank()) append("\n\nStderr:\n").append(stderr)
            return@buildString
        }
        if (stdout.isNotBlank()) {
            append(stdout.trimEnd())
        }
        if (stderr.isNotBlank()) {
            if (isNotEmpty()) append("\n\n")
            append("Stderr:\n").append(stderr.trimEnd())
        }
        if (isEmpty()) {
            append(if (exitCode == 0) "(no output)" else "Exited with code $exitCode")
        } else if (exitCode != 0) {
            append("\n(exit code ").append(exitCode).append(")")
        }
    }
}

/**
 * Sandboxed local Python 3 execution engine backed by MicroPython compiled to WASI (`micropython-wasi.wasm`)
 * running inside Chicory's pure-Java WebAssembly runtime.
 *
 * - 100% pure JVM/Android bytecode (zero JNI, zero native architecture matrix, Android API 28+ & Desktop JVM).
 * - Fresh isolated Wasm instance per run: no host filesystem access, no network capability.
 * - Enforces memory limits, bounded stdout/stderr, and wall-clock/step timeout protection.
 */
object LocalPythonRunner {
    private const val WASM_RESOURCE_PATH = "/ai/micropython-wasi.wasm"
    private const val MAX_OUTPUT_BYTES = 32 * 1024
    private const val MAX_MEMORY_PAGES = 512 // 512 * 64 KiB = 32 MiB
    const val DEFAULT_TIMEOUT_MS = 8_000L

    private class ExecutionTimedOutException : RuntimeException("Python execution timed out")

    private val silentLogger = object : Logger {
        override fun log(level: Logger.Level, msg: String, throwable: Throwable?) = Unit
        override fun isLoggable(level: Logger.Level): Boolean = false
    }

    private val wasmModule: WasmModule by lazy {
        val stream = LocalPythonRunner::class.java.getResourceAsStream(WASM_RESOURCE_PATH)
            ?: error("Missing embedded Python WASI runtime at $WASM_RESOURCE_PATH")
        stream.use { Parser.parse(it) }
    }

    suspend fun run(
        code: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): PythonExecutionResult = withContext(Dispatchers.Default) {
        runBlockingInternal(code, timeoutMs)
    }

    internal fun runBlockingInternal(
        code: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): PythonExecutionResult {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            return PythonExecutionResult(stdout = "", stderr = "", exitCode = 0, durationMs = 0L)
        }
        val startNanos = System.nanoTime()
        val deadlineNanos = startNanos + timeoutMs.coerceIn(200L, 60_000L) * 1_000_000L
        val stdoutBuf = BoundedOutputStream(MAX_OUTPUT_BYTES)
        val stderrBuf = BoundedOutputStream(MAX_OUTPUT_BYTES)

        val wasiOptions = WasiOptions.builder()
            .withArguments(listOf("micropython", "-c", code))
            .withStdout(stdoutBuf)
            .withStderr(stderrBuf)
            .withStdin(ByteArrayInputStream(ByteArray(0)))
            .build()

        var exitCode = 0
        var timedOut = false

        try {
            WasiPreview1.builder()
                .withLogger(silentLogger)
                .withOptions(wasiOptions)
                .build()
                .use { wasi ->
                    val hostResultCap = HostFunction(
                        "micropython_wasm",
                        "host_result_cap",
                        FunctionType.returning(ValType.I32),
                        WasmFunctionHandle { _, _ -> longArrayOf(0L) },
                    )
                    val hostCall = HostFunction(
                        "micropython_wasm",
                        "host_call",
                        FunctionType.of(
                            listOf(ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32),
                            listOf(ValType.I32),
                        ),
                        WasmFunctionHandle { _, _ -> longArrayOf(-1L) },
                    )
                    val imports = ImportValues.builder()
                        .addFunction(*wasi.toHostFunctions())
                        .addFunction(hostResultCap, hostCall)
                        .build()

                    val moduleMemLimits = wasmModule.memorySection()
                        .map { section ->
                            if (section.memoryCount() > 0) {
                                val declared = section.getMemory(0).limits()
                                val initial = declared.initialPages().coerceAtLeast(1)
                                val maximum = minOf(declared.maximumPages().coerceAtLeast(initial), MAX_MEMORY_PAGES).coerceAtLeast(initial)
                                MemoryLimits(initial, maximum)
                            } else null
                        }
                        .orElse(null)

                    var stepCounter = 0
                    val instanceBuilder = Instance.builder(wasmModule)
                        .withImportValues(imports)
                        .withStart(false)
                        .withUnsafeExecutionListener { _, _ ->
                            stepCounter++
                            if ((stepCounter and 4095) == 0) {
                                if (System.nanoTime() > deadlineNanos || Thread.currentThread().isInterrupted) {
                                    throw ExecutionTimedOutException()
                                }
                            }
                        }
                    if (moduleMemLimits != null) {
                        instanceBuilder.withMemoryLimits(moduleMemLimits)
                    }
                    val instance = instanceBuilder.build()

                    instance.export("_start").apply()
                }
        } catch (e: WasiExitException) {
            exitCode = e.exitCode()
        } catch (_: ExecutionTimedOutException) {
            timedOut = true
            exitCode = 124
        } catch (e: Throwable) {
            if (findCause<ExecutionTimedOutException>(e) != null) {
                timedOut = true
                exitCode = 124
            } else {
                val exitEx = findCause<WasiExitException>(e)
                if (exitEx != null) {
                    exitCode = exitEx.exitCode()
                } else {
                    exitCode = 1
                    val msg = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
                    stderrBuf.appendString("\nRuntime error: $msg")
                }
            }
        }

        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        return PythonExecutionResult(
            stdout = stdoutBuf.readUtf8(),
            stderr = stderrBuf.readUtf8(),
            exitCode = exitCode,
            timedOut = timedOut,
            durationMs = durationMs,
        )
    }

    private inline fun <reified T : Throwable> findCause(t: Throwable): T? {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 16) {
            if (cur is T) return cur
            cur = cur.cause
            depth++
        }
        return null
    }

    private class BoundedOutputStream(private val maxBytes: Int) : OutputStream() {
        private val out = ByteArrayOutputStream()
        private var truncated = false

        override fun write(b: Int) {
            if (out.size() < maxBytes) {
                out.write(b)
            } else {
                truncated = true
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val remaining = maxBytes - out.size()
            if (remaining <= 0) {
                truncated = true
                return
            }
            val toWrite = minOf(len, remaining)
            out.write(b, off, toWrite)
            if (toWrite < len) truncated = true
        }

        fun appendString(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            write(bytes, 0, bytes.size)
        }

        fun readUtf8(): String {
            val base = out.toString(Charsets.UTF_8.name())
            return if (truncated) "$base\n…[output truncated at ${maxBytes / 1024} KB]" else base
        }
    }
}
