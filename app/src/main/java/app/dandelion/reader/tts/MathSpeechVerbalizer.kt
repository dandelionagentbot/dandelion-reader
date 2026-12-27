package app.dandelion.reader.tts

import app.dandelion.reader.ai.LatexParser
import app.dandelion.reader.ai.MathAccentKind
import app.dandelion.reader.ai.MathNode
import app.dandelion.reader.ai.MathSymbolKind
import java.util.Locale

data class TtsSpeechChunk(
    val displayText: String,
    val spokenText: String,
)

/**
 * Cleans PDF/EPUB prose, verbalizes inline & display LaTeX (reusing Dandelion's [LatexParser]
 * AST) as well as compiled PDF math glyphs/superscripts/subscripts/Unicode symbols, and expands
 * numbers into natural English or Spanish words for crisp Supertonic 3 narration.
 */
object MathSpeechVerbalizer {

    private val displayDollarRegex = Regex("""\$\$(.+?)\$\$""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val displayBracketRegex = Regex("""\\\[(.+?)\\\]""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val inlineParenRegex = Regex("""\\\((.+?)\\\)""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val inlineDollarRegex = Regex("""(?<!\\)\$(?!\$)(?!\s)([^\$\n]+?)(?<!\s)(?<!\\)\$""")
    // Caret/underscore inline expressions reconstructed from PDFBox TextPosition baseline offsets
    private val pdfSuperRegex = Regex("""([A-Za-z0-9\u0370-\u03FF\)\]])\^\{([^}]{1,24})\}""")
    private val pdfSubRegex = Regex("""([A-Za-z\u0370-\u03FF])_\{([^}]{1,16})\}""")
    private val pdfSimpleSuperRegex = Regex("""([A-Za-z\u0370-\u03FF\)])\^(-?[0-9A-Za-z])(?![A-Za-z0-9])""")
    private val pdfSimpleSubRegex = Regex("""([A-Za-z\u0370-\u03FF])_([0-9A-Za-z])(?![A-Za-z0-9])""")
    private val rawLatexCommandRegex = Regex("""\\(?:frac|sqrt|sum|int|prod|lim|sin|cos|tan|log|ln|exp|alpha|beta|gamma|delta|theta|lambda|mu|pi|sigma|omega|infty|leq|geq|neq|approx|in|to|rightarrow|cdot|times|pm|partial|nabla|mathbb|mathrm|text|hat|bar|vec|tilde)\b""")

    private val unicodeSuperscripts = mapOf(
        '⁰' to '0', '¹' to '1', '²' to '2', '³' to '3', '⁴' to '4',
        '⁵' to '5', '⁶' to '6', '⁷' to '7', '⁸' to '8', '⁹' to '9',
        '⁺' to '+', '⁻' to '-', 'ⁿ' to 'n', 'ⁱ' to 'i',
    )

    private val unicodeSubscripts = mapOf(
        '₀' to '0', '₁' to '1', '₂' to '2', '₃' to '3', '₄' to '4',
        '₅' to '5', '₆' to '6', '₇' to '7', '₈' to '8', '₉' to '9',
        'ᵢ' to 'i', 'ⱼ' to 'j', 'ₙ' to 'n', 'ₖ' to 'k', 'ₓ' to 'x',
    )

    private val unicodeFractionsEn = mapOf(
        '½' to " one half ", '⅓' to " one third ", '⅔' to " two thirds ",
        '¼' to " one quarter ", '¾' to " three quarters ", '⅕' to " one fifth ",
        '⅛' to " one eighth ",
    )

    private val unicodeFractionsEs = mapOf(
        '½' to " un medio ", '⅓' to " un tercio ", '⅔' to " dos tercios ",
        '¼' to " un cuarto ", '¾' to " tres cuartos ", '⅕' to " un quinto ",
        '⅛' to " un octavo ",
    )

    private val symbolNamesEn: Map<String, String> = mapOf(
        "α" to "alpha", "β" to "beta", "γ" to "gamma", "δ" to "delta", "ε" to "epsilon",
        "ϵ" to "epsilon", "ζ" to "zeta", "η" to "eta", "θ" to "theta", "ϑ" to "theta",
        "ι" to "iota", "κ" to "kappa", "λ" to "lambda", "μ" to "mu", "ν" to "nu",
        "ξ" to "xi", "π" to "pi", "ρ" to "rho", "σ" to "sigma", "ς" to "sigma",
        "τ" to "tau", "υ" to "upsilon", "φ" to "phi", "ϕ" to "phi", "χ" to "chi",
        "ψ" to "psi", "ω" to "omega",
        "Γ" to "Gamma", "Δ" to "Delta", "Θ" to "Theta", "Λ" to "Lambda", "Ξ" to "Xi",
        "Π" to "Pi", "Σ" to "Sigma", "Φ" to "Phi", "Ψ" to "Psi", "Ω" to "Omega",
        "∑" to "the sum of", "∏" to "the product of", "∫" to "the integral of",
        "∬" to "the double integral of", "∮" to "the contour integral of",
        "∂" to "partial", "∇" to "nabla", "√" to "square root of",
        "∞" to "infinity", "±" to "plus or minus", "∓" to "minus or plus",
        "×" to "times", "·" to "times", "⋅" to "times", "÷" to "divided by",
        "≤" to "less than or equal to", "≥" to "greater than or equal to",
        "≠" to "not equal to", "≈" to "approximately equal to", "≡" to "equivalent to",
        "∼" to "distributed as", "∝" to "proportional to",
        "∈" to "in", "∉" to "not in", "⊂" to "subset of", "⊆" to "subset or equal to",
        "⊃" to "superset of", "∪" to "union", "∩" to "intersection", "∅" to "the empty set",
        "∀" to "for all", "∃" to "there exists", "¬" to "not", "∧" to "and", "∨" to "or",
        "→" to "to", "⇒" to "implies", "⇔" to "if and only if", "↦" to "maps to", "←" to "from",
        "ℝ" to "the real numbers", "ℕ" to "the natural numbers", "ℤ" to "the integers",
        "ℚ" to "the rational numbers", "ℂ" to "the complex numbers", "𝔼" to "the expectation",
        "ℙ" to "probability",
        "=" to "equals", "+" to "plus", "−" to "minus", "<" to "less than", ">" to "greater than",
    )

    private val symbolNamesEs: Map<String, String> = mapOf(
        "α" to "alfa", "β" to "beta", "γ" to "gamma", "δ" to "delta", "ε" to "épsilon",
        "ϵ" to "épsilon", "ζ" to "dseta", "η" to "eta", "θ" to "teta", "ϑ" to "teta",
        "ι" to "iota", "κ" to "kappa", "λ" to "lambda", "μ" to "mu", "ν" to "nu",
        "ξ" to "xi", "π" to "pi", "ρ" to "ro", "σ" to "sigma", "ς" to "sigma",
        "τ" to "tau", "υ" to "ípsilon", "φ" to "fi", "ϕ" to "fi", "χ" to "ji",
        "ψ" to "psi", "ω" to "omega",
        "Γ" to "Gamma", "Δ" to "Delta", "Θ" to "Teta", "Λ" to "Lambda", "Ξ" to "Xi",
        "Π" to "Pi", "Σ" to "Sigma", "Φ" to "Fi", "Ψ" to "Psi", "Ω" to "Omega",
        "∑" to "el sumatorio de", "∏" to "el producto de", "∫" to "la integral de",
        "∬" to "la integral doble de", "∮" to "la integral cerrada de",
        "∂" to "derivada parcial", "∇" to "nabla", "√" to "raíz cuadrada de",
        "∞" to "infinito", "±" to "más o menos", "∓" to "menos o más",
        "×" to "por", "·" to "por", "⋅" to "por", "÷" to "dividido entre",
        "≤" to "menor o igual que", "≥" to "mayor o igual que",
        "≠" to "distinto de", "≈" to "aproximadamente igual a", "≡" to "equivalente a",
        "∼" to "se distribuye como", "∝" to "proporcional a",
        "∈" to "pertenece a", "∉" to "no pertenece a", "⊂" to "subconjunto de",
        "⊆" to "subconjunto o igual a", "⊃" to "superconjunto de",
        "∪" to "unión", "∩" to "intersección", "∅" to "el conjunto vacío",
        "∀" to "para todo", "∃" to "existe", "¬" to "no", "∧" to "y", "∨" to "o",
        "→" to "tiende a", "⇒" to "implica", "⇔" to "si y solo si", "↦" to "se aplica en", "←" to "desde",
        "ℝ" to "los números reales", "ℕ" to "los números naturales", "ℤ" to "los números enteros",
        "ℚ" to "los números racionales", "ℂ" to "los números complejos", "𝔼" to "la esperanza",
        "ℙ" to "la probabilidad",
        "=" to "es igual a", "+" to "más", "−" to "menos", "<" to "menor que", ">" to "mayor que",
    )

    private val functionNamesEn = mapOf(
        "sin" to "sine", "cos" to "cosine", "tan" to "tangent",
        "csc" to "cosecant", "sec" to "secant", "cot" to "cotangent",
        "arcsin" to "arc sine", "arccos" to "arc cosine", "arctan" to "arc tangent",
        "sinh" to "hyperbolic sine", "cosh" to "hyperbolic cosine", "tanh" to "hyperbolic tangent",
        "log" to "log", "ln" to "natural log", "exp" to "exponential of",
        "lim" to "the limit", "max" to "maximum", "min" to "minimum",
        "sup" to "supremum", "inf" to "infimum", "det" to "determinant",
        "arg" to "argument", "argmax" to "arg max", "argmin" to "arg min",
        "Pr" to "probability",
    )

    private val functionNamesEs = mapOf(
        "sin" to "seno", "cos" to "coseno", "tan" to "tangente",
        "csc" to "cosecante", "sec" to "secante", "cot" to "cotangente",
        "arcsin" to "arcoseno", "arccos" to "arcocoseno", "arctan" to "arcotangente",
        "sinh" to "seno hiperbólico", "cosh" to "coseno hiperbólico", "tanh" to "tangente hiperbólica",
        "log" to "logaritmo", "ln" to "logaritmo neperiano", "exp" to "exponencial de",
        "lim" to "el límite", "max" to "máximo", "min" to "mínimo",
        "sup" to "supremo", "inf" to "ínfimo", "det" to "determinante",
        "arg" to "argumento", "argmax" to "arg máx", "argmin" to "arg mín",
        "Pr" to "probabilidad",
    )

    /**
     * Converts raw LaTeX expression (without surrounding `$` delimiters) into spoken English or Spanish.
     */
    fun verbalizeLatex(rawLatex: String, lang: String): String {
        val isEs = lang.lowercase(Locale.ROOT).startsWith("es")
        val cleaned = rawLatex.trim()
        if (cleaned.isEmpty()) return ""
        val ast = runCatching { LatexParser.parse(cleaned) }.getOrNull()
            ?: return normalizeUnicodeMath(cleaned, isEs)
        val spoken = speakNode(ast, isEs)
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([,;:.])"), "$1")
            .trim()
        return expandNumbers(spoken, isEs)
    }

    /**
     * Prepares a paragraph/block of PDF or EPUB text for natural speech:
     * 1. Joins hyphenated line breaks and normalizes whitespace.
     * 2. Verbalizes inline/display LaTeX (`$...$`, `$$...$$`, `\(...\)`, `\[...\]`).
     * 3. Verbalizes compiled PDF math (`x^{2}`, `a_{i}`, Unicode Greek & math symbols, `f(x)`).
     * 4. Expands years/integers/decimals/percentages into spoken EN/ES words.
     */
    fun prepareForSpeech(rawText: String, lang: String): String {
        val isEs = lang.lowercase(Locale.ROOT).startsWith("es")
        var text = cleanProseForDisplay(rawText)
        if (text.isBlank()) return ""

        // 1. Delimited LaTeX blocks
        text = displayDollarRegex.replace(text) { m -> " ${verbalizeLatex(m.groupValues[1], lang)}, " }
        text = displayBracketRegex.replace(text) { m -> " ${verbalizeLatex(m.groupValues[1], lang)}, " }
        text = inlineParenRegex.replace(text) { m -> " ${verbalizeLatex(m.groupValues[1], lang)} " }
        text = inlineDollarRegex.replace(text) { m ->
            val inner = m.groupValues[1]
            // Avoid mistaking currency like "$50 and $60" for inline LaTeX
            if (inner.firstOrNull()?.isDigit() == true && inner.none { it in "\\^_={}+-<>αβγδεθλμπσω" }) {
                m.value
            } else {
                " ${verbalizeLatex(inner, lang)} "
            }
        }

        // 2. Unwrapped LaTeX commands (e.g., if a PDF or EPUB contains literal \frac{a}{b} without $)
        if (rawLatexCommandRegex.containsMatchIn(text)) {
            text = verbalizeUnwrappedLatexTokens(text, lang)
        }

        // 3. Reconstructed PDF superscripts/subscripts & Unicode math
        text = normalizePdfMathScripts(text, isEs)
        text = normalizeUnicodeMath(text, isEs)

        // 4. Common function patterns in prose: f(x) -> "f of x" / "f de x"
        text = Regex("""\b([fghFGH])\s*\(\s*([xyztnXYZT])\s*\)""").replace(text) { m ->
            val fn = m.groupValues[1]
            val arg = m.groupValues[2]
            if (isEs) "${speakLatinVarEs(fn)} de ${speakLatinVarEs(arg)}" else "$fn of $arg"
        }

        // 5. Expand numbers cleanly (especially important for Spanish years & equations)
        text = expandNumbers(text, isEs)

        return text
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([,;:.!?])"), "$1")
            .trim()
    }

    /**
     * Cleans raw PDF/EPUB text for readable UI display (rejoins hyphenation, collapses line breaks).
     */
    fun cleanProseForDisplay(rawText: String): String {
        if (rawText.isBlank()) return ""
        return rawText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            // Rejoin soft-hyphenated words split across PDF lines
            .replace(Regex("""(\p{L})-\s*\n\s*(\p{Ll})"""), "$1$2")
            .replace("\u00AD", "")
            // Preserve paragraph breaks, fold single line wraps into spaces
            .replace(Regex("""[ \t]*\n[ \t]*\n[ \t]*"""), "\n\n")
            .replace(Regex("""(?<!\n)\n(?!\n)"""), " ")
            .replace(Regex("""[ \t]+"""), " ")
            .trim()
    }

    /**
     * Splits a page/chapter into bite-sized sentence chunks (~120–240 chars) pairing clean display
     * text with speech-ready text so Read Aloud starts quickly and allows sentence skipping.
     */
    fun splitIntoSpeechChunks(rawText: String, lang: String, maxChunkChars: Int = 220): List<TtsSpeechChunk> {
        val display = cleanProseForDisplay(rawText)
        if (display.isBlank()) return emptyList()

        val rawSentences = splitSentences(display)
        val merged = ArrayList<String>()
        val buf = StringBuilder()

        for (sentence in rawSentences) {
            val s = sentence.trim()
            if (s.isEmpty()) continue
            if (s.length > maxChunkChars) {
                if (buf.isNotEmpty()) {
                    merged += buf.toString().trim()
                    buf.setLength(0)
                }
                merged += splitLongSentence(s, maxChunkChars)
                continue
            }
            if (buf.isNotEmpty() && buf.length + 1 + s.length > maxChunkChars) {
                merged += buf.toString().trim()
                buf.setLength(0)
            }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(s)
        }
        if (buf.isNotEmpty()) merged += buf.toString().trim()

        return merged.mapNotNull { disp ->
            val spoken = prepareForSpeech(disp, lang)
            if (spoken.isBlank() || spoken.none { it.isLetterOrDigit() }) null
            else TtsSpeechChunk(displayText = disp, spokenText = spoken)
        }
    }

    private fun splitSentences(text: String): List<String> {
        val result = ArrayList<String>()
        val paragraphs = text.split(Regex("""\n\s*\n"""))
        val abbrevs = setOf(
            "dr.", "mr.", "mrs.", "ms.", "prof.", "sr.", "sra.", "srta.", "jr.", "st.",
            "fig.", "eq.", "sec.", "ch.", "vol.", "no.", "pp.", "et al.", "e.g.", "i.e.",
            "vs.", "etc.", "cap.", "pág.", "núm.", "ed.", "art.",
        )
        for (para in paragraphs) {
            val trimmed = para.trim()
            if (trimmed.isEmpty()) continue
            var start = 0
            var i = 0
            while (i < trimmed.length) {
                val c = trimmed[i]
                val isEndPunct = c == '.' || c == '!' || c == '?' || c == '…'
                if (isEndPunct) {
                    // Consume trailing closing quotes/brackets
                    var end = i + 1
                    while (end < trimmed.length && trimmed[end] in "\"'”’»)]") end++
                    val atEnd = end >= trimmed.length
                    val followedBySpace = !atEnd && trimmed[end].isWhitespace()
                    if (atEnd || followedBySpace) {
                        val candidate = trimmed.substring(start, end).trim()
                        val lastWord = candidate.substringAfterLast(' ').lowercase(Locale.ROOT)
                        val isDecimal = c == '.' && i > 0 && i + 1 < trimmed.length &&
                            trimmed[i - 1].isDigit() && trimmed[i + 1].isDigit()
                        if (!isDecimal && lastWord !in abbrevs && (atEnd || candidate.length >= 16)) {
                            result += candidate
                            start = end
                            while (start < trimmed.length && trimmed[start].isWhitespace()) start++
                            i = start
                            continue
                        }
                    }
                }
                i++
            }
            if (start < trimmed.length) {
                val tail = trimmed.substring(start).trim()
                if (tail.isNotEmpty()) result += tail
            }
        }
        return result
    }

    private fun splitLongSentence(sentence: String, maxLen: Int): List<String> {
        val parts = ArrayList<String>()
        var remaining = sentence.trim()
        while (remaining.length > maxLen) {
            var cut = remaining.lastIndexOf(';', maxLen)
            if (cut < maxLen / 3) cut = remaining.lastIndexOf(':', maxLen)
            if (cut < maxLen / 3) cut = remaining.lastIndexOf(',', maxLen)
            if (cut < maxLen / 3) cut = remaining.lastIndexOf(' ', maxLen)
            if (cut <= 0) cut = maxLen
            else cut += 1
            parts += remaining.substring(0, cut).trim()
            remaining = remaining.substring(cut).trim()
        }
        if (remaining.isNotEmpty()) parts += remaining
        return parts
    }

    private fun verbalizeUnwrappedLatexTokens(text: String, lang: String): String {
        // Match standalone LaTeX phrases like \frac{1}{2} or \alpha + \beta
        val exprRegex = Regex("""(\\[A-Za-z]+(?:\{[^{}]*\}|\^\{[^{}]*\}|_\{[^{}]*\}|\^[A-Za-z0-9]|_[A-Za-z0-9]|\([^()]*\))*)""")
        return exprRegex.replace(text) { m -> " ${verbalizeLatex(m.value, lang)} " }
    }

    private fun normalizePdfMathScripts(input: String, isEs: Boolean): String {
        var text = input
        // Convert Unicode superscript runs (e.g. x² or 10⁻³) into ^{...}
        text = convertUnicodeScriptRuns(text, unicodeSuperscripts, '^')
        text = convertUnicodeScriptRuns(text, unicodeSubscripts, '_')

        text = pdfSuperRegex.replace(text) { m ->
            val base = m.groupValues[1]
            val sup = m.groupValues[2].trim()
            speakBaseWithSup(base, sup, isEs)
        }
        text = pdfSimpleSuperRegex.replace(text) { m ->
            speakBaseWithSup(m.groupValues[1], m.groupValues[2], isEs)
        }
        text = pdfSubRegex.replace(text) { m ->
            val base = m.groupValues[1]
            val sub = m.groupValues[2].trim()
            if (isEs) "$base sub $sub" else "$base sub $sub"
        }
        text = pdfSimpleSubRegex.replace(text) { m ->
            "${m.groupValues[1]} sub ${m.groupValues[2]}"
        }
        return text
    }

    private fun convertUnicodeScriptRuns(input: String, table: Map<Char, Char>, marker: Char): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val mapped = table[input[i]]
            if (mapped != null) {
                val run = StringBuilder()
                while (i < input.length && input[i] in table) {
                    run.append(table[input[i]])
                    i++
                }
                sb.append(marker).append('{').append(run).append('}')
            } else {
                sb.append(input[i])
                i++
            }
        }
        return sb.toString()
    }

    private fun speakBaseWithSup(base: String, supRaw: String, isEs: Boolean): String {
        val sup = supRaw.replace("−", "-").trim()
        return when (sup) {
            "2" -> if (isEs) "$base al cuadrado" else "$base squared"
            "3" -> if (isEs) "$base al cubo" else "$base cubed"
            "-1" -> if (isEs) "$base a la menos uno" else "$base to the minus one"
            else -> {
                val spokenSup = if (sup.startsWith("-")) {
                    val rest = sup.removePrefix("-")
                    if (isEs) "menos $rest" else "minus $rest"
                } else sup
                if (isEs) "$base elevado a $spokenSup" else "$base to the power of $spokenSup"
            }
        }
    }

    private fun normalizeUnicodeMath(input: String, isEs: Boolean): String {
        val fracTable = if (isEs) unicodeFractionsEs else unicodeFractionsEn
        val symTable = if (isEs) symbolNamesEs else symbolNamesEn
        val sb = StringBuilder(input.length + 16)
        for (idx in input.indices) {
            val ch = input[idx]
            val frac = fracTable[ch]
            if (frac != null) {
                sb.append(frac)
                continue
            }
            val key = ch.toString()
            val mapped = symTable[key]
            if (mapped != null) {
                // Only verbalize ASCII '=', '+', '<', '>' when used mathematically (not inside tags or URLs)
                if (ch in setOf('=', '+', '<', '>')) {
                    val prev = input.getOrNull(idx - 1)
                    val next = input.getOrNull(idx + 1)
                    val mathContext = (prev == null || prev.isWhitespace() || prev.isLetterOrDigit() || prev == ')') &&
                        (next == null || next.isWhitespace() || next.isLetterOrDigit() || next == '(' || next == '-')
                    if (mathContext) {
                        sb.append(' ').append(mapped).append(' ')
                    } else {
                        sb.append(ch)
                    }
                } else {
                    sb.append(' ').append(mapped).append(' ')
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun speakNode(node: MathNode, isEs: Boolean): String = when (node) {
        is MathNode.Row -> speakRow(node.children, isEs)
        is MathNode.Symbol -> speakSymbol(node, isEs)
        is MathNode.Frac -> {
            val n = speakNode(node.numerator, isEs)
            val d = speakNode(node.denominator, isEs)
            if (isEs) "$n sobre $d" else "$n over $d"
        }
        is MathNode.Sqrt -> {
            val body = speakNode(node.radicand, isEs)
            val idx = node.index?.let { speakNode(it, isEs).trim() }
            when {
                idx == null -> if (isEs) "la raíz cuadrada de $body" else "the square root of $body"
                idx == "3" -> if (isEs) "la raíz cúbica de $body" else "the cube root of $body"
                else -> if (isEs) "la raíz $idx de $body" else "the $idx-th root of $body"
            }
        }
        is MathNode.Scripts -> {
            val baseStr = speakNode(node.base, isEs)
            val subStr = node.sub?.let { speakNode(it, isEs).trim() }?.takeIf { it.isNotEmpty() }
            val supStr = node.sup?.let { speakNode(it, isEs).trim() }?.takeIf { it.isNotEmpty() }
            buildString {
                append(baseStr)
                if (subStr != null) {
                    append(" sub ").append(subStr)
                }
                if (supStr != null) {
                    append(' ')
                    when (supStr) {
                        "2" -> append(if (isEs) "al cuadrado" else "squared")
                        "3" -> append(if (isEs) "al cubo" else "cubed")
                        "′", "'" -> append(if (isEs) "prima" else "prime")
                        "″", "''" -> append(if (isEs) "doble prima" else "double prime")
                        else -> append(if (isEs) "elevado a $supStr" else "to the $supStr")
                    }
                }
            }
        }
        is MathNode.BigOp -> {
            val opSpoken = when (node.symbol) {
                "∑" -> if (isEs) "el sumatorio" else "the sum"
                "∏" -> if (isEs) "el producto" else "the product"
                "∫" -> if (isEs) "la integral" else "the integral"
                "∬" -> if (isEs) "la integral doble" else "the double integral"
                "∮" -> if (isEs) "la integral cerrada" else "the contour integral"
                "lim" -> if (isEs) "el límite" else "the limit"
                else -> (if (isEs) functionNamesEs[node.symbol] else functionNamesEn[node.symbol]) ?: node.symbol
            }
            val lower = node.lower?.let { speakNode(it, isEs).trim() }?.takeIf { it.isNotEmpty() }
            val upper = node.upper?.let { speakNode(it, isEs).trim() }?.takeIf { it.isNotEmpty() }
            buildString {
                append(opSpoken)
                if (lower != null) {
                    if (node.symbol == "lim") {
                        append(if (isEs) " cuando $lower" else " as $lower")
                    } else {
                        append(if (isEs) " desde $lower" else " from $lower")
                    }
                }
                if (upper != null) {
                    append(if (isEs) " hasta $upper" else " to $upper")
                }
                if (lower != null || upper != null) {
                    append(if (isEs) " de" else " of")
                }
            }
        }
        is MathNode.Delimited -> {
            val inner = speakNode(node.content, isEs)
            when {
                node.left == "|" && node.right == "|" ->
                    if (isEs) "valor absoluto de $inner" else "absolute value of $inner"
                node.left == "‖" && node.right == "‖" ->
                    if (isEs) "norma de $inner" else "norm of $inner"
                else -> inner
            }
        }
        is MathNode.Accent -> {
            val body = speakNode(node.body, isEs)
            when (node.kind) {
                MathAccentKind.HAT -> if (isEs) "$body circunflejo" else "$body hat"
                MathAccentKind.BAR -> if (isEs) "$body barra" else "$body bar"
                MathAccentKind.VEC -> if (isEs) "vector $body" else "vector $body"
                MathAccentKind.TILDE -> if (isEs) "$body tilde" else "$body tilde"
                MathAccentKind.DOT -> if (isEs) "$body punto" else "$body dot"
                MathAccentKind.DDOT -> if (isEs) "$body doble punto" else "$body double dot"
                MathAccentKind.UNDERLINE -> body
                MathAccentKind.CANCEL -> body
            }
        }
        is MathNode.Boxed -> speakNode(node.body, isEs)
        is MathNode.Matrix -> {
            val rowCount = node.rows.size
            val colCount = node.rows.maxOfOrNull { it.size } ?: 0
            if (rowCount > 3 || colCount > 3) {
                if (isEs) "una matriz de $rowCount por $colCount" else "a $rowCount by $colCount matrix"
            } else {
                node.rows.joinToString(if (isEs) "; siguiente fila, " else "; next row, ") { row ->
                    row.joinToString(", ") { speakNode(it, isEs) }
                }
            }
        }
    }

    private fun speakRow(children: List<MathNode>, isEs: Boolean): String {
        val parts = ArrayList<String>(children.size)
        for (i in children.indices) {
            val cur = children[i]
            val prev = children.getOrNull(i - 1)
            val next = children.getOrNull(i + 1)

            // Speak "sin(theta)" or "f(x)" with "of / de"
            if (cur is MathNode.Delimited && cur.left == "(" && cur.right == ")") {
                val prevIsFnOrVar = (prev is MathNode.Symbol && (prev.kind == MathSymbolKind.FUNCTION || (prev.kind == MathSymbolKind.VARIABLE && prev.text.length == 1))) ||
                    (prev is MathNode.Scripts && prev.base is MathNode.Symbol && prev.base.kind == MathSymbolKind.FUNCTION)
                if (prevIsFnOrVar) {
                    parts += if (isEs) "de ${speakNode(cur.content, true)}" else "of ${speakNode(cur.content, false)}"
                    continue
                }
            }
            // Unary minus at start or after operator
            if (cur is MathNode.Symbol && (cur.text == "-" || cur.text == "−")) {
                val unary = prev == null || (prev is MathNode.Symbol && prev.kind == MathSymbolKind.OPERATOR)
                if (unary && next != null) {
                    parts += if (isEs) "menos" else "minus"
                    continue
                }
            }
            val spoken = speakNode(cur, isEs).trim()
            if (spoken.isNotEmpty()) parts += spoken
        }
        return parts.joinToString(" ")
    }

    private fun speakSymbol(sym: MathNode.Symbol, isEs: Boolean): String {
        val t = sym.text.trim()
        if (t.isEmpty()) return ""
        if (sym.kind == MathSymbolKind.FUNCTION) {
            return (if (isEs) functionNamesEs[t] else functionNamesEn[t]) ?: t
        }
        val mapped = (if (isEs) symbolNamesEs[t] else symbolNamesEn[t])
        if (mapped != null) return mapped
        return when (t) {
            "-" -> if (isEs) "menos" else "minus"
            "!" -> if (isEs) "factorial" else "factorial"
            "," -> ","
            else -> if (isEs && sym.kind == MathSymbolKind.VARIABLE && t.length == 1) speakLatinVarEs(t) else t
        }
    }

    private fun speakLatinVarEs(v: String): String = when (v.lowercase(Locale.ROOT)) {
        "x" -> "equis"
        "y" -> "i griega"
        "f" -> "efe"
        else -> v
    }

    // -------------------------------------------------------------------------
    // Clean English & Spanish number-to-words expansion (years, integers, decimals, %)
    // -------------------------------------------------------------------------

    private val numberRegex = Regex("""(?<![\p{L}_])(\d{1,6})(?:([.,])(\d{1,4}))?(%?)(?![\p{L}_])""")

    internal fun expandNumbers(text: String, isEs: Boolean): String = numberRegex.replace(text) { m ->
        val intPart = m.groupValues[1]
        val sep = m.groupValues[2]
        val fracPart = m.groupValues[3]
        val pct = m.groupValues[4]
        val n = intPart.toIntOrNull() ?: return@replace m.value

        val spoken = when {
            fracPart.isNotEmpty() -> {
                // Distinguish 4-digit/thousands grouping like 1,000 vs decimals like 3.14
                if (sep == "," && fracPart.length == 3 && !isEs) {
                    val combined = (intPart + fracPart).toIntOrNull()
                    if (combined != null) numberToWordsEn(combined) else m.value
                } else {
                    val head = if (isEs) numberToWordsEs(n) else numberToWordsEn(n)
                    val wordSep = if (isEs) "coma" else "point"
                    val digits = fracPart.map { d ->
                        val v = d - '0'
                        if (isEs) numberToWordsEs(v) else numberToWordsEn(v)
                    }.joinToString(" ")
                    "$head $wordSep $digits"
                }
            }
            // Spoken years (1500..2099) without %
            pct.isEmpty() && intPart.length == 4 && n in 1500..2099 -> {
                if (isEs) numberToWordsEs(n) else yearToWordsEn(n)
            }
            else -> if (isEs) numberToWordsEs(n) else numberToWordsEn(n)
        }
        if (pct == "%") {
            if (isEs) "$spoken por ciento" else "$spoken percent"
        } else {
            spoken
        }
    }

    private fun yearToWordsEn(year: Int): String {
        val hi = year / 100
        val lo = year % 100
        return when {
            year in 2000..2009 -> "two thousand" + if (lo > 0) " ${numberToWordsEn(lo)}" else ""
            lo == 0 -> "${numberToWordsEn(hi)} hundred"
            lo < 10 -> "${numberToWordsEn(hi)} oh ${numberToWordsEn(lo)}"
            else -> "${numberToWordsEn(hi)} ${numberToWordsEn(lo)}"
        }
    }

    private val enOnes = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val enTens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    internal fun numberToWordsEn(n: Int): String {
        if (n < 0) return "minus ${numberToWordsEn(-n)}"
        if (n < 20) return enOnes[n]
        if (n < 100) {
            val t = enTens[n / 10]
            val r = n % 10
            return if (r == 0) t else "$t-${enOnes[r]}"
        }
        if (n < 1000) {
            val h = "${enOnes[n / 100]} hundred"
            val r = n % 100
            return if (r == 0) h else "$h ${numberToWordsEn(r)}"
        }
        if (n < 1_000_000) {
            val th = "${numberToWordsEn(n / 1000)} thousand"
            val r = n % 1000
            return if (r == 0) th else "$th ${numberToWordsEn(r)}"
        }
        return n.toString()
    }

    private val esUnder30 = arrayOf(
        "cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve",
        "diez", "once", "doce", "trece", "catorce", "quince", "dieciséis", "diecisiete", "dieciocho", "diecinueve",
        "veinte", "veintiuno", "veintidós", "veintitrés", "veinticuatro", "veinticinco", "veintiséis", "veintisiete", "veintiocho", "veintinueve",
    )
    private val esTens = arrayOf("", "", "", "treinta", "cuarenta", "cincuenta", "sesenta", "setenta", "ochenta", "noventa")
    private val esHundreds = arrayOf(
        "", "ciento", "doscientos", "trescientos", "cuatrocientos",
        "quinientos", "seiscientos", "setecientos", "ochocientos", "novecientos",
    )

    internal fun numberToWordsEs(n: Int): String {
        if (n < 0) return "menos ${numberToWordsEs(-n)}"
        if (n < 30) return esUnder30[n]
        if (n < 100) {
            val t = esTens[n / 10]
            val r = n % 10
            return if (r == 0) t else "$t y ${esUnder30[r]}"
        }
        if (n == 100) return "cien"
        if (n < 1000) {
            val h = esHundreds[n / 100]
            val r = n % 100
            return if (r == 0) h else "$h ${numberToWordsEs(r)}"
        }
        if (n < 1_000_000) {
            val k = n / 1000
            val r = n % 1000
            val prefix = when (k) {
                1 -> "mil"
                else -> {
                    val kw = numberToWordsEs(k)
                    val apoc = if (kw.endsWith("uno")) kw.dropLast(1) + "ún" else kw
                    "$apoc mil"
                }
            }
            return if (r == 0) prefix else "$prefix ${numberToWordsEs(r)}"
        }
        return n.toString()
    }
}
