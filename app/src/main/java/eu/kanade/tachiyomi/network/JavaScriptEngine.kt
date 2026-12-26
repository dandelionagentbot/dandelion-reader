package eu.kanade.tachiyomi.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeJavaObject
import org.mozilla.javascript.Undefined

/**
 * Pure-JVM / Android-compatible JavaScript evaluator (backed by Mozilla Rhino)
 * for Mihon extensions that invoke [JavaScriptEngine.evaluate].
 */
@Suppress("UNUSED", "UNCHECKED_CAST")
class JavaScriptEngine(private val context: Context? = null) {

    suspend fun <T> evaluate(script: String): T = withContext(Dispatchers.Default) {
        val cx = RhinoContext.enter()
        try {
            // Interpreted mode works seamlessly on both Android ART and Desktop JVM.
            cx.isInterpretedMode = true
            cx.languageVersion = RhinoContext.VERSION_ES6
            val scope = cx.initSafeStandardObjects()
            val raw = cx.evaluateString(scope, script, "extension.js", 1, null)
            unwrapJsValue(raw) as T
        } finally {
            RhinoContext.exit()
        }
    }

    private fun unwrapJsValue(value: Any?): Any? = when (value) {
        null, is Undefined -> null
        is NativeJavaObject -> value.unwrap()
        is Double -> {
            val asInt = value.toInt()
            if (value == asInt.toDouble()) asInt else value
        }
        is NativeArray -> Array(value.size) { idx -> unwrapJsValue(value[idx]) }
        else -> value
    }
}
