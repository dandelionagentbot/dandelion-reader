package app.dandelion.reader.ai

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.dandelion.reader.ui.Ink
import kotlin.math.max

internal enum class MathSymbolKind {
    VARIABLE,
    NUMBER,
    OPERATOR,
    PUNCTUATION,
    FUNCTION,
    TEXT,
    BOLD,
    MONOSPACE,
    SPACE,
}

internal enum class MathAccentKind {
    HAT,
    BAR,
    UNDERLINE,
    VEC,
    TILDE,
    DOT,
    DDOT,
    CANCEL,
}

internal sealed interface MathNode {
    data class Row(val children: List<MathNode>) : MathNode
    data class Symbol(val text: String, val kind: MathSymbolKind) : MathNode
    data class Frac(val numerator: MathNode, val denominator: MathNode, val drawLine: Boolean = true) : MathNode
    data class Sqrt(val radicand: MathNode, val index: MathNode? = null) : MathNode
    data class Scripts(val base: MathNode, val sup: MathNode? = null, val sub: MathNode? = null) : MathNode
    data class BigOp(val symbol: String, val isWord: Boolean = false, val lower: MathNode? = null, val upper: MathNode? = null) : MathNode
    data class Delimited(val left: String, val right: String, val content: MathNode) : MathNode
    data class Accent(val kind: MathAccentKind, val body: MathNode) : MathNode
    data class Boxed(val body: MathNode) : MathNode
    data class Matrix(
        val rows: List<List<MathNode>>,
        val leftDelim: String,
        val rightDelim: String,
        val leftAligned: Boolean = false,
        val alignPairs: Boolean = false,
    ) : MathNode
}

/**
 * Pure-Kotlin recursive-descent LaTeX math parser supporting fractions, roots, scripts,
 * big operators with limits, matrices/cases/aligned environments, scalable delimiters,
 * accents, Greek & Blackboard/Calligraphic symbols, and graceful fallback on partial input.
 */
internal object LatexParser {

    fun parse(input: String): MathNode {
        val cleaned = input.trim()
        if (cleaned.isEmpty()) return MathNode.Row(emptyList())
        return ParserState(cleaned).parseRow(stopTokens = emptySet())
    }

    private class ParserState(private val src: String) {
        var pos: Int = 0
        private val len: Int = src.length

        private fun skipSpaces() {
            while (pos < len && src[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? = if (pos < len) src[pos] else null

        private fun matchLiteral(s: String): Boolean {
            if (src.startsWith(s, pos)) {
                pos += s.length
                return true
            }
            return false
        }

        fun parseRow(stopTokens: Set<String>): MathNode {
            val items = ArrayList<MathNode>()
            while (pos < len) {
                skipSpaces()
                if (pos >= len) break
                val ch = src[pos]
                if (ch == '}' && "}" in stopTokens) break
                if (ch == ']' && "]" in stopTokens) break
                if (ch == '&' && "&" in stopTokens) break
                if (ch == '\\') {
                    if ("\\\\" in stopTokens && src.startsWith("\\\\", pos)) break
                    if ("\\right" in stopTokens && isCommandAhead("right")) break
                    if ("\\end" in stopTokens && isCommandAhead("end")) break
                    if (isCommandAhead("over") || isCommandAhead("choose")) {
                        val isOver = isCommandAhead("over")
                        readCommandName()
                        val numer = wrapRow(items.toList())
                        items.clear()
                        val denom = parseRow(stopTokens)
                        val node = if (isOver) {
                            MathNode.Frac(numer, denom, drawLine = true)
                        } else {
                            MathNode.Delimited("(", ")", MathNode.Frac(numer, denom, drawLine = false))
                        }
                        items += node
                        break
                    }
                }
                val atom = parseScriptedAtom()
                if (atom != null) items += atom
            }
            return wrapRow(items)
        }

        private fun isCommandAhead(name: String): Boolean {
            if (pos >= len || src[pos] != '\\') return false
            val start = pos + 1
            val end = start + name.length
            if (end > len) return false
            if (!src.regionMatches(start, name, 0, name.length)) return false
            return end == len || !src[end].isLetter()
        }

        private fun readCommandName(): String {
            if (pos >= len || src[pos] != '\\') return ""
            pos++ // consume '\'
            if (pos >= len) return ""
            val first = src[pos]
            if (!first.isLetter()) {
                pos++
                return first.toString()
            }
            val start = pos
            while (pos < len && src[pos].isLetter()) pos++
            // Optional trailing * on environment/command names like \operatorname*
            if (pos < len && src[pos] == '*') pos++
            return src.substring(start, pos)
        }

        private fun parseScriptedAtom(): MathNode? {
            val base = parsePrimaryAtom() ?: return null
            var sup: MathNode? = null
            var sub: MathNode? = null
            var primeCount = 0

            while (pos < len) {
                skipSpaces()
                if (pos >= len) break
                when (src[pos]) {
                    '\'' -> {
                        pos++
                        primeCount++
                    }
                    '^' -> {
                        pos++
                        val s = parseGroupOrSingle()
                        sup = if (sup == null) s else MathNode.Row(listOf(sup, s))
                    }
                    '_' -> {
                        pos++
                        val s = parseGroupOrSingle()
                        sub = if (sub == null) s else MathNode.Row(listOf(sub, s))
                    }
                    '\\' -> {
                        if (isCommandAhead("limits") || isCommandAhead("nolimits")) {
                            readCommandName()
                        } else {
                            break
                        }
                    }
                    else -> break
                }
            }

            if (primeCount > 0) {
                val primeText = when (primeCount) {
                    1 -> "′"
                    2 -> "″"
                    3 -> "‴"
                    else -> "′".repeat(primeCount)
                }
                val primeNode = MathNode.Symbol(primeText, MathSymbolKind.OPERATOR)
                sup = if (sup == null) primeNode else MathNode.Row(listOf(primeNode, sup))
            }

            if (sup == null && sub == null) return base
            return when (base) {
                is MathNode.BigOp -> base.copy(
                    lower = sub ?: base.lower,
                    upper = sup ?: base.upper,
                )
                else -> MathNode.Scripts(base = base, sup = sup, sub = sub)
            }
        }

        private fun parseGroupOrSingle(): MathNode {
            skipSpaces()
            if (pos >= len) return MathNode.Row(emptyList())
            if (src[pos] == '{') {
                pos++
                val content = parseRow(setOf("}"))
                if (pos < len && src[pos] == '}') pos++
                return content
            }
            return parsePrimaryAtom() ?: MathNode.Row(emptyList())
        }

        private fun parseOptionalBracketArg(): MathNode? {
            skipSpaces()
            if (pos < len && src[pos] == '[') {
                pos++
                val content = parseRow(setOf("]"))
                if (pos < len && src[pos] == ']') pos++
                return content
            }
            return null
        }

        private fun readRawBraceText(): String {
            skipSpaces()
            if (pos >= len) return ""
            if (src[pos] != '{') {
                val c = src[pos++]
                return c.toString()
            }
            pos++ // '{'
            var depth = 1
            val start = pos
            while (pos < len && depth > 0) {
                when (src[pos]) {
                    '\\' -> pos += 2
                    '{' -> { depth++; pos++ }
                    '}' -> { depth--; if (depth > 0) pos++ }
                    else -> pos++
                }
            }
            val end = pos.coerceAtMost(len)
            if (pos < len && src[pos] == '}') pos++
            return src.substring(start, end)
        }

        private fun readDelimiterToken(): String {
            skipSpaces()
            if (pos >= len) return ""
            if (src[pos] == '\\') {
                val cmd = readCommandName()
                return when (cmd) {
                    "{", "lbrace" -> "{"
                    "}", "rbrace" -> "}"
                    "|", "Vert", "lVert", "rVert" -> "‖"
                    "vert", "lvert", "rvert" -> "|"
                    "langle" -> "⟨"
                    "rangle" -> "⟩"
                    "lfloor" -> "⌊"
                    "rfloor" -> "⌋"
                    "lceil" -> "⌈"
                    "rceil" -> "⌉"
                    "backslash" -> "\\"
                    else -> cmd
                }
            }
            val c = src[pos++]
            return if (c == '.') "" else c.toString()
        }

        private fun parsePrimaryAtom(): MathNode? {
            skipSpaces()
            if (pos >= len) return null
            val ch = src[pos]
            return when {
                ch == '{' -> {
                    pos++
                    val inner = parseRow(setOf("}"))
                    if (pos < len && src[pos] == '}') pos++
                    inner
                }
                ch == '}' -> {
                    pos++
                    null
                }
                ch == '~' -> {
                    pos++
                    MathNode.Symbol(" ", MathSymbolKind.SPACE)
                }
                ch == '\\' -> parseCommand()
                ch.isDigit() -> {
                    val start = pos
                    while (pos < len && (src[pos].isDigit() || (src[pos] == '.' && pos + 1 < len && src[pos + 1].isDigit()))) {
                        pos++
                    }
                    MathNode.Symbol(src.substring(start, pos), MathSymbolKind.NUMBER)
                }
                ch.isLetter() -> {
                    pos++
                    MathNode.Symbol(ch.toString(), MathSymbolKind.VARIABLE)
                }
                ch == '-' -> {
                    pos++
                    MathNode.Symbol("−", MathSymbolKind.OPERATOR)
                }
                ch == '+' || ch == '=' || ch == '<' || ch == '>' || ch == ':' || ch == '|' -> {
                    pos++
                    MathNode.Symbol(ch.toString(), MathSymbolKind.OPERATOR)
                }
                ch == ',' || ch == ';' -> {
                    pos++
                    MathNode.Symbol(ch.toString(), MathSymbolKind.PUNCTUATION)
                }
                else -> {
                    pos++
                    MathNode.Symbol(ch.toString(), MathSymbolKind.TEXT)
                }
            }
        }

        private fun parseCommand(): MathNode? {
            val cmd = readCommandName()
            if (cmd.isEmpty()) return null

            return when (cmd) {
                // Fractions & binomials
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    val num = parseGroupOrSingle()
                    val den = parseGroupOrSingle()
                    MathNode.Frac(num, den, drawLine = true)
                }
                "binom", "dbinom", "tbinom" -> {
                    val n = parseGroupOrSingle()
                    val k = parseGroupOrSingle()
                    MathNode.Delimited("(", ")", MathNode.Frac(n, k, drawLine = false))
                }
                // Roots
                "sqrt" -> {
                    val idx = parseOptionalBracketArg()
                    val body = parseGroupOrSingle()
                    MathNode.Sqrt(body, idx)
                }
                // Scalable delimiters
                "left" -> {
                    val leftDelim = readDelimiterToken()
                    val inner = parseRow(setOf("\\right", "}", "\\end"))
                    var rightDelim = ""
                    if (isCommandAhead("right")) {
                        readCommandName()
                        rightDelim = readDelimiterToken()
                    }
                    MathNode.Delimited(leftDelim, rightDelim, inner)
                }
                "right" -> null
                "big", "Big", "bigg", "Bigg", "bigl", "Bigl", "biggl", "Biggl",
                "bigr", "Bigr", "biggr", "Biggr", "bigm", "Bigm" -> {
                    val d = readDelimiterToken()
                    if (d.isEmpty()) null else MathNode.Symbol(d, MathSymbolKind.TEXT)
                }
                // Environments (matrices, cases, aligned, gather, array)
                "begin" -> parseEnvironment()
                "end" -> {
                    readRawBraceText()
                    null
                }
                // Accents & decorations
                "hat", "widehat" -> MathNode.Accent(MathAccentKind.HAT, parseGroupOrSingle())
                "bar", "overline" -> MathNode.Accent(MathAccentKind.BAR, parseGroupOrSingle())
                "underline" -> MathNode.Accent(MathAccentKind.UNDERLINE, parseGroupOrSingle())
                "vec", "overrightarrow" -> MathNode.Accent(MathAccentKind.VEC, parseGroupOrSingle())
                "tilde", "widetilde" -> MathNode.Accent(MathAccentKind.TILDE, parseGroupOrSingle())
                "dot" -> MathNode.Accent(MathAccentKind.DOT, parseGroupOrSingle())
                "ddot" -> MathNode.Accent(MathAccentKind.DDOT, parseGroupOrSingle())
                "cancel", "bcancel", "xcancel" -> MathNode.Accent(MathAccentKind.CANCEL, parseGroupOrSingle())
                "boxed" -> MathNode.Boxed(parseGroupOrSingle())
                "abs" -> MathNode.Delimited("|", "|", parseGroupOrSingle())
                "norm" -> MathNode.Delimited("‖", "‖", parseGroupOrSingle())
                // Text & font styles
                "text", "textrm", "textup", "textnormal", "mbox", "hbox" -> {
                    val raw = readRawBraceText()
                    MathNode.Symbol(raw, MathSymbolKind.TEXT)
                }
                "textbf" -> MathNode.Symbol(readRawBraceText(), MathSymbolKind.BOLD)
                "textit", "emph" -> MathNode.Symbol(readRawBraceText(), MathSymbolKind.VARIABLE)
                "texttt", "mathtt" -> MathNode.Symbol(readRawBraceText(), MathSymbolKind.MONOSPACE)
                "mathrm", "mathsf" -> transformLeaves(parseGroupOrSingle(), MathSymbolKind.TEXT)
                "mathit" -> transformLeaves(parseGroupOrSingle(), MathSymbolKind.VARIABLE)
                "mathbf", "boldsymbol", "bm", "bf" -> transformLeaves(parseGroupOrSingle(), MathSymbolKind.BOLD)
                "operatorname", "operatorname*" -> MathNode.Symbol(readRawBraceText(), MathSymbolKind.FUNCTION)
                "mathbb" -> MathNode.Symbol(toBlackboardBold(readRawBraceText()), MathSymbolKind.TEXT)
                "mathcal", "mathscr" -> MathNode.Symbol(toCalligraphic(readRawBraceText()), MathSymbolKind.VARIABLE)
                "mathfrak" -> MathNode.Symbol(toFraktur(readRawBraceText()), MathSymbolKind.TEXT)
                "color", "textcolor" -> {
                    readRawBraceText() // consume color name
                    if (cmd == "textcolor") parseGroupOrSingle() else null
                }
                "phantom", "hphantom", "vphantom" -> {
                    parseGroupOrSingle()
                    MathNode.Symbol(" ", MathSymbolKind.SPACE)
                }
                // Layout directives (ignore gracefully)
                "displaystyle", "textstyle", "scriptstyle", "scriptscriptstyle",
                "limits", "nolimits", "nonumber", "notag" -> null
                "tag" -> {
                    val label = readRawBraceText()
                    MathNode.Row(
                        listOf(
                            MathNode.Symbol("   ", MathSymbolKind.SPACE),
                            MathNode.Symbol("($label)", MathSymbolKind.TEXT),
                        ),
                    )
                }
                // Spacing
                ",", "thinspace" -> MathNode.Symbol(" ", MathSymbolKind.SPACE)
                ":", ">", "medspace" -> MathNode.Symbol(" ", MathSymbolKind.SPACE)
                ";", "thickspace", " " -> MathNode.Symbol(" ", MathSymbolKind.SPACE)
                "!" -> null
                "quad" -> MathNode.Symbol("  ", MathSymbolKind.SPACE)
                "qquad" -> MathNode.Symbol("    ", MathSymbolKind.SPACE)
                "\\", "newline" -> MathNode.Symbol(" ", MathSymbolKind.SPACE)
                // Escaped punctuation
                "{", "}" -> MathNode.Symbol(cmd, MathSymbolKind.TEXT)
                "%", "$", "&", "#", "_" -> MathNode.Symbol(cmd, MathSymbolKind.TEXT)
                // Big operators
                "sum" -> MathNode.BigOp("∑")
                "prod" -> MathNode.BigOp("∏")
                "coprod" -> MathNode.BigOp("∐")
                "int" -> MathNode.BigOp("∫")
                "iint" -> MathNode.BigOp("∬")
                "iiint" -> MathNode.BigOp("∭")
                "oint" -> MathNode.BigOp("∮")
                "bigcup" -> MathNode.BigOp("⋃")
                "bigcap" -> MathNode.BigOp("⋂")
                "bigoplus" -> MathNode.BigOp("⨁")
                "bigotimes" -> MathNode.BigOp("⨂")
                "bigvee" -> MathNode.BigOp("⋁")
                "bigwedge" -> MathNode.BigOp("⋀")
                "lim" -> MathNode.BigOp("lim", isWord = true)
                "limsup" -> MathNode.BigOp("lim sup", isWord = true)
                "liminf" -> MathNode.BigOp("lim inf", isWord = true)
                "sup" -> MathNode.BigOp("sup", isWord = true)
                "inf" -> MathNode.BigOp("inf", isWord = true)
                "max" -> MathNode.BigOp("max", isWord = true)
                "min" -> MathNode.BigOp("min", isWord = true)
                "argmax" -> MathNode.BigOp("arg max", isWord = true)
                "argmin" -> MathNode.BigOp("arg min", isWord = true)
                "pmod" -> {
                    val m = parseGroupOrSingle()
                    MathNode.Row(
                        listOf(
                            MathNode.Symbol(" ", MathSymbolKind.SPACE),
                            MathNode.Symbol("(mod ", MathSymbolKind.TEXT),
                            m,
                            MathNode.Symbol(")", MathSymbolKind.TEXT),
                        ),
                    )
                }
                "bmod" -> MathNode.Symbol("mod", MathSymbolKind.OPERATOR)
                "not" -> {
                    val next = parsePrimaryAtom()
                    val negated = when ((next as? MathNode.Symbol)?.text) {
                        "=" -> "≠"
                        "∈" -> "∉"
                        "⊂" -> "⊄"
                        "⊆" -> "⊈"
                        "≡" -> "≢"
                        "≈" -> "≉"
                        "<" -> "≮"
                        ">" -> "≯"
                        else -> null
                    }
                    if (negated != null) MathNode.Symbol(negated, MathSymbolKind.OPERATOR)
                    else MathNode.Symbol("¬", MathSymbolKind.OPERATOR)
                }
                else -> {
                    // Check named functions, Greek letters, and math symbols
                    FUNCTION_NAMES[cmd]?.let { return MathNode.Symbol(it, MathSymbolKind.FUNCTION) }
                    GREEK_LOWER[cmd]?.let { return MathNode.Symbol(it, MathSymbolKind.VARIABLE) }
                    GREEK_UPPER[cmd]?.let { return MathNode.Symbol(it, MathSymbolKind.TEXT) }
                    OPERATOR_SYMBOLS[cmd]?.let { return MathNode.Symbol(it, MathSymbolKind.OPERATOR) }
                    MISC_SYMBOLS[cmd]?.let { return MathNode.Symbol(it, MathSymbolKind.TEXT) }
                    // Unknown command: degrade gracefully as upright text rather than crashing
                    MathNode.Symbol(cmd, MathSymbolKind.TEXT)
                }
            }
        }

        private fun parseEnvironment(): MathNode {
            val env = readRawBraceText().trim()
            // Consume optional column spec for \begin{array}{ccc}
            if (env == "array") {
                readRawBraceText()
            }
            val rows = ArrayList<List<MathNode>>()
            var currentRow = ArrayList<MathNode>()

            while (pos < len) {
                skipSpaces()
                if (isCommandAhead("end")) {
                    readCommandName()
                    readRawBraceText()
                    break
                }
                val cell = parseRow(setOf("&", "\\\\", "\\end"))
                currentRow += cell
                skipSpaces()
                when {
                    pos < len && src[pos] == '&' -> {
                        pos++
                    }
                    src.startsWith("\\\\", pos) -> {
                        pos += 2
                        // Optional spacing arg \\[4pt]
                        if (pos < len && src[pos] == '[') parseOptionalBracketArg()
                        rows += currentRow
                        currentRow = ArrayList()
                    }
                    isCommandAhead("end") -> {
                        readCommandName()
                        readRawBraceText()
                        break
                    }
                    else -> break
                }
            }
            if (currentRow.isNotEmpty() && (currentRow.size > 1 || !isEmptyNode(currentRow[0]))) {
                rows += currentRow
            }

            val (leftD, rightD, leftAligned, alignPairs) = when (env) {
                "pmatrix" -> EnvStyle("(", ")", false, false)
                "bmatrix" -> EnvStyle("[", "]", false, false)
                "Bmatrix" -> EnvStyle("{", "}", false, false)
                "vmatrix" -> EnvStyle("|", "|", false, false)
                "Vmatrix" -> EnvStyle("‖", "‖", false, false)
                "cases", "dcases", "rcases" -> EnvStyle(if (env == "rcases") "" else "{", if (env == "rcases") "}" else "", true, false)
                "aligned", "align", "align*", "split", "eqnarray", "eqnarray*" -> EnvStyle("", "", false, true)
                "gather", "gather*", "multline", "multline*" -> EnvStyle("", "", false, false)
                else -> EnvStyle("", "", false, false)
            }
            return MathNode.Matrix(
                rows = rows,
                leftDelim = leftD,
                rightDelim = rightD,
                leftAligned = leftAligned,
                alignPairs = alignPairs,
            )
        }

        private data class EnvStyle(
            val left: String,
            val right: String,
            val leftAligned: Boolean,
            val alignPairs: Boolean,
        )

        private fun isEmptyNode(node: MathNode): Boolean =
            node is MathNode.Row && node.children.isEmpty()

        private fun wrapRow(items: List<MathNode>): MathNode = when (items.size) {
            0 -> MathNode.Row(emptyList())
            1 -> items[0]
            else -> MathNode.Row(items)
        }

        private fun transformLeaves(node: MathNode, kind: MathSymbolKind): MathNode = when (node) {
            is MathNode.Symbol -> if (node.kind == MathSymbolKind.SPACE) node else node.copy(kind = kind)
            is MathNode.Row -> MathNode.Row(node.children.map { transformLeaves(it, kind) })
            else -> node
        }
    }

    private val FUNCTION_NAMES = mapOf(
        "sin" to "sin", "cos" to "cos", "tan" to "tan", "cot" to "cot",
        "sec" to "sec", "csc" to "csc", "arcsin" to "arcsin", "arccos" to "arccos",
        "arctan" to "arctan", "sinh" to "sinh", "cosh" to "cosh", "tanh" to "tanh",
        "coth" to "coth", "log" to "log", "ln" to "ln", "lg" to "lg", "exp" to "exp",
        "det" to "det", "dim" to "dim", "gcd" to "gcd", "hom" to "hom", "ker" to "ker",
        "deg" to "deg", "Pr" to "Pr", "arg" to "arg", "tr" to "tr", "rank" to "rank",
        "sgn" to "sgn", "Var" to "Var", "Cov" to "Cov", "mod" to "mod",
    )

    private val GREEK_LOWER = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ϵ", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ",
        "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ",
        "upsilon" to "υ", "phi" to "ϕ", "varphi" to "φ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω",
    )

    private val GREEK_UPPER = mapOf(
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    )

    private val OPERATOR_SYMBOLS = mapOf(
        "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷",
        "cdot" to "·", "ast" to "∗", "star" to "⋆", "circ" to "∘", "bullet" to "•",
        "oplus" to "⊕", "ominus" to "⊖", "otimes" to "⊗", "odot" to "⊙",
        "cap" to "∩", "cup" to "∪", "setminus" to "∖", "sqcap" to "⊓", "sqcup" to "⊔",
        "vee" to "∨", "lor" to "∨", "wedge" to "∧", "land" to "∧",
        "le" to "≤", "leq" to "≤", "leqslant" to "⩽",
        "ge" to "≥", "geq" to "≥", "geqslant" to "⩾",
        "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡",
        "cong" to "≅", "sim" to "∼", "simeq" to "≃", "propto" to "∝",
        "ll" to "≪", "gg" to "≫", "prec" to "≺", "succ" to "≻",
        "preceq" to "⪯", "succeq" to "⪰", "perp" to "⊥", "parallel" to "∥",
        "mid" to "∣", "nmid" to "∤", "coloneqq" to "≔", "eqqcolon" to "≕",
        "triangleq" to "≜", "doteq" to "≐",
        "in" to "∈", "notin" to "∉", "ni" to "∋",
        "subset" to "⊂", "supset" to "⊃", "subseteq" to "⊆", "supseteq" to "⊇",
        "nsubseteq" to "⊈", "nsupseteq" to "⊉", "subsetneq" to "⊊",
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
        "Leftrightarrow" to "⇔", "implies" to "⟹", "impliedby" to "⟸", "iff" to "⟺",
        "mapsto" to "↦", "longmapsto" to "⟼", "longrightarrow" to "⟶", "longleftarrow" to "⟵",
        "Longrightarrow" to "⟹", "Longleftarrow" to "⟸",
        "uparrow" to "↑", "downarrow" to "↓", "updownarrow" to "↕",
        "nearrow" to "↗", "searrow" to "↘", "hookrightarrow" to "↪",
        "models" to "⊨", "vdash" to "⊢", "dashv" to "⊣",
    )

    private val MISC_SYMBOLS = mapOf(
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "hbar" to "ℏ",
        "ell" to "ℓ", "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "wp" to "℘",
        "emptyset" to "∅", "varnothing" to "∅",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄",
        "neg" to "¬", "lnot" to "¬", "top" to "⊤", "bot" to "⊥",
        "therefore" to "∴", "because" to "∵",
        "dots" to "…", "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
        "angle" to "∠", "triangle" to "△", "square" to "□", "blacksquare" to "■",
        "diamond" to "◇", "degree" to "°", "prime" to "′",
        "dagger" to "†", "ddagger" to "‡", "checkmark" to "✓",
        "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊", "rfloor" to "⌋",
        "lceil" to "⌈", "rceil" to "⌉", "lvert" to "|", "rvert" to "|",
        "lVert" to "‖", "rVert" to "‖", "vert" to "|", "Vert" to "‖",
        "lbrace" to "{", "rbrace" to "}", "backslash" to "\\",
    )

    private fun toBlackboardBold(s: String): String = buildString {
        for (c in s) {
            append(
                when (c) {
                    'C' -> "ℂ"
                    'H' -> "ℍ"
                    'N' -> "ℕ"
                    'P' -> "ℙ"
                    'Q' -> "ℚ"
                    'R' -> "ℝ"
                    'Z' -> "ℤ"
                    in 'A'..'Z' -> String(Character.toChars(0x1D538 + (c - 'A')))
                    in '0'..'9' -> String(Character.toChars(0x1D7D8 + (c - '0')))
                    else -> c.toString()
                },
            )
        }
    }

    private fun toCalligraphic(s: String): String = buildString {
        for (c in s) {
            append(
                when (c) {
                    'B' -> "ℬ"
                    'E' -> "ℰ"
                    'F' -> "ℱ"
                    'H' -> "ℋ"
                    'I' -> "ℐ"
                    'L' -> "ℒ"
                    'M' -> "ℳ"
                    'R' -> "ℛ"
                    in 'A'..'Z' -> String(Character.toChars(0x1D49C + (c - 'A')))
                    else -> c.toString()
                },
            )
        }
    }

    private fun toFraktur(s: String): String = buildString {
        for (c in s) {
            append(
                when (c) {
                    'C' -> "ℭ"
                    'H' -> "ℌ"
                    'I' -> "ℑ"
                    'R' -> "ℜ"
                    'Z' -> "ℨ"
                    in 'A'..'Z' -> String(Character.toChars(0x1D504 + (c - 'A')))
                    in 'a'..'z' -> String(Character.toChars(0x1D51E + (c - 'a')))
                    else -> c.toString()
                },
            )
        }
    }
}

/**
 * Returns true if the parsed inline math AST needs an embedded Compose [InlineTextContent]
 * (stacked fraction, root, matrix, boxed, big operator with limits, or multi-char accent).
 */
internal fun needsInlineComposable(node: MathNode): Boolean = when (node) {
    is MathNode.Frac -> true
    is MathNode.Matrix -> true
    is MathNode.Boxed -> true
    is MathNode.BigOp -> node.lower != null || node.upper != null
    is MathNode.Sqrt -> node.index != null || !isSimpleLeaf(node.radicand)
    is MathNode.Accent -> node.kind == MathAccentKind.CANCEL || node.kind == MathAccentKind.UNDERLINE || !isSingleCharLeaf(node.body)
    is MathNode.Delimited -> needsInlineComposable(node.content)
    is MathNode.Scripts -> needsInlineComposable(node.base) ||
        (node.sup != null && needsInlineComposable(node.sup)) ||
        (node.sub != null && needsInlineComposable(node.sub))
    is MathNode.Row -> node.children.any(::needsInlineComposable)
    is MathNode.Symbol -> false
}

private fun isSimpleLeaf(node: MathNode): Boolean = when (node) {
    is MathNode.Symbol -> node.text.length <= 3
    is MathNode.Row -> node.children.size <= 2 && node.children.all { it is MathNode.Symbol && it.text.length <= 2 }
    else -> false
}

private fun isSingleCharLeaf(node: MathNode): Boolean =
    node is MathNode.Symbol && node.text.length == 1

/**
 * Appends a flat/scripted inline LaTeX AST directly into an [AnnotatedString.Builder]
 * using serif math typography, italic variables, and proper super/subscripts.
 */
internal fun AnnotatedString.Builder.appendFlatInlineMath(
    node: MathNode,
    baseFontSize: TextUnit,
) {
    when (node) {
        is MathNode.Row -> node.children.forEach { appendFlatInlineMath(it, baseFontSize) }
        is MathNode.Symbol -> {
            val style = when (node.kind) {
                MathSymbolKind.VARIABLE -> SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)
                MathSymbolKind.NUMBER -> SpanStyle(fontFamily = FontFamily.Serif)
                MathSymbolKind.OPERATOR -> SpanStyle(fontFamily = FontFamily.Serif)
                MathSymbolKind.PUNCTUATION -> SpanStyle(fontFamily = FontFamily.Serif)
                MathSymbolKind.FUNCTION -> SpanStyle(fontFamily = FontFamily.Serif)
                MathSymbolKind.TEXT -> SpanStyle(fontFamily = FontFamily.Serif)
                MathSymbolKind.BOLD -> SpanStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                MathSymbolKind.MONOSPACE -> SpanStyle(fontFamily = FontFamily.Monospace)
                MathSymbolKind.SPACE -> SpanStyle()
            }
            pushStyle(style)
            when (node.kind) {
                MathSymbolKind.OPERATOR -> {
                    val pad = node.text !in setOf("|", "‖", "′", "″", "‴", ":")
                    if (pad) append(" ")
                    append(node.text)
                    if (pad) append(" ")
                }
                MathSymbolKind.PUNCTUATION -> {
                    append(node.text)
                    append(" ")
                }
                MathSymbolKind.FUNCTION -> {
                    append(node.text)
                    append(" ")
                }
                else -> append(node.text)
            }
            pop()
        }
        is MathNode.Scripts -> {
            appendFlatInlineMath(node.base, baseFontSize)
            val scriptSize = (baseFontSize.value * 0.74f).sp
            if (node.sub != null) {
                pushStyle(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Subscript))
                appendFlatInlineMath(node.sub, scriptSize)
                pop()
            }
            if (node.sup != null) {
                pushStyle(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Superscript))
                appendFlatInlineMath(node.sup, scriptSize)
                pop()
            }
        }
        is MathNode.Sqrt -> {
            pushStyle(SpanStyle(fontFamily = FontFamily.Serif))
            append("√")
            pop()
            appendFlatInlineMath(node.radicand, baseFontSize)
        }
        is MathNode.Delimited -> {
            pushStyle(SpanStyle(fontFamily = FontFamily.Serif))
            append(node.left)
            pop()
            appendFlatInlineMath(node.content, baseFontSize)
            pushStyle(SpanStyle(fontFamily = FontFamily.Serif))
            append(node.right)
            pop()
        }
        is MathNode.BigOp -> {
            pushStyle(SpanStyle(fontFamily = FontFamily.Serif))
            append(node.symbol)
            if (node.isWord) append(" ")
            pop()
        }
        is MathNode.Accent -> {
            appendFlatInlineMath(node.body, baseFontSize)
            val combining = when (node.kind) {
                MathAccentKind.HAT -> "\u0302"
                MathAccentKind.BAR -> "\u0304"
                MathAccentKind.VEC -> "\u20D7"
                MathAccentKind.TILDE -> "\u0303"
                MathAccentKind.DOT -> "\u0307"
                MathAccentKind.DDOT -> "\u0308"
                else -> ""
            }
            if (combining.isNotEmpty()) append(combining)
        }
        else -> Unit
    }
}

/**
 * Appends an inline LaTeX AST into an [AnnotatedString.Builder], splitting flat sibling
 * spans from individual vertical constructs (`\frac`, `\sqrt`, `\sum`, `\int`, matrices)
 * so text wraps naturally and inline math boxes never clip horizontally.
 */
internal fun AnnotatedString.Builder.appendInlineLatex(
    latex: String,
    baseFontSize: TextUnit,
    textColor: Color,
    inlineContents: MutableMap<String, InlineTextContent>,
) {
    val ast = LatexParser.parse(latex)
    appendInlineMathAst(ast, baseFontSize, textColor, inlineContents)
}

private fun AnnotatedString.Builder.appendInlineMathAst(
    node: MathNode,
    baseFontSize: TextUnit,
    textColor: Color,
    inlineContents: MutableMap<String, InlineTextContent>,
) {
    if (!needsInlineComposable(node)) {
        appendFlatInlineMath(node, baseFontSize)
        return
    }
    if (node is MathNode.Row) {
        for (child in node.children) {
            appendInlineMathAst(child, baseFontSize, textColor, inlineContents)
        }
        return
    }
    val id = "latex_${inlineContents.size}"
    val (widthEm, heightEm) = estimateMathBoxEm(node)
    appendInlineContent(id, "math")
    inlineContents[id] = InlineTextContent(
        placeholder = Placeholder(
            width = widthEm.em,
            height = heightEm.em,
            placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
        ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            RenderMathNode(
                node = node,
                fontSize = baseFontSize,
                textColor = textColor,
                displayMode = false,
            )
        }
    }
}

private fun estimateMathBoxEm(node: MathNode): Pair<Float, Float> {
    val w = (estimateWidthEm(node) * 1.12f + 0.65f).coerceIn(1.4f, 24f)
    val h = (estimateHeightEm(node) * 1.08f).coerceIn(1.5f, 4.4f)
    return w to h
}

private fun estimateWidthEm(node: MathNode): Float = when (node) {
    is MathNode.Row -> node.children.sumOf { estimateWidthEm(it).toDouble() }.toFloat()
    is MathNode.Symbol -> when (node.kind) {
        MathSymbolKind.OPERATOR -> node.text.length * 0.68f + 0.52f
        MathSymbolKind.FUNCTION -> node.text.length * 0.62f + 0.35f
        MathSymbolKind.PUNCTUATION -> node.text.length * 0.45f + 0.25f
        MathSymbolKind.SPACE -> node.text.length * 0.35f
        else -> node.text.length * 0.66f
    }
    is MathNode.Frac -> max(estimateWidthEm(node.numerator), estimateWidthEm(node.denominator)) * 0.88f + 0.75f
    is MathNode.Sqrt -> estimateWidthEm(node.radicand) + 1.15f + (node.index?.let { estimateWidthEm(it) * 0.55f } ?: 0f)
    is MathNode.Scripts -> {
        val baseW = estimateWidthEm(node.base)
        val supW = node.sup?.let { estimateWidthEm(it) * 0.76f } ?: 0f
        val subW = node.sub?.let { estimateWidthEm(it) * 0.76f } ?: 0f
        baseW + max(supW, subW) + 0.14f
    }
    is MathNode.BigOp -> {
        val opW = if (node.isWord) node.symbol.length * 0.62f else 1.15f
        val limW = max(node.lower?.let { estimateWidthEm(it) * 0.74f } ?: 0f, node.upper?.let { estimateWidthEm(it) * 0.74f } ?: 0f)
        opW + limW + 0.35f
    }
    is MathNode.Delimited -> estimateWidthEm(node.content) + (if (node.left.isNotEmpty()) 0.62f else 0f) + (if (node.right.isNotEmpty()) 0.62f else 0f)
    is MathNode.Accent -> estimateWidthEm(node.body) + 0.25f
    is MathNode.Boxed -> estimateWidthEm(node.body) + 0.8f
    is MathNode.Matrix -> {
        val maxRowW = node.rows.maxOfOrNull { row ->
            row.sumOf { estimateWidthEm(it).toDouble() }.toFloat() + (row.size - 1).coerceAtLeast(0) * 0.85f
        } ?: 1.8f
        maxRowW + 1.2f
    }
}

private fun estimateHeightEm(node: MathNode): Float = when (node) {
    is MathNode.Row -> node.children.maxOfOrNull(::estimateHeightEm) ?: 1.3f
    is MathNode.Frac -> (estimateHeightEm(node.numerator) + estimateHeightEm(node.denominator)) * 0.86f + 0.45f
    is MathNode.Sqrt -> estimateHeightEm(node.radicand) + 0.4f
    is MathNode.Scripts -> estimateHeightEm(node.base) + (if (node.sup != null) 0.32f else 0f) + (if (node.sub != null) 0.26f else 0f)
    is MathNode.BigOp -> 1.55f + (if (node.upper != null) 0.5f else 0f) + (if (node.lower != null) 0.5f else 0f)
    is MathNode.Delimited -> estimateHeightEm(node.content) + 0.2f
    is MathNode.Accent -> estimateHeightEm(node.body) + 0.35f
    is MathNode.Boxed -> estimateHeightEm(node.body) + 0.45f
    is MathNode.Matrix -> node.rows.sumOf { row -> (row.maxOfOrNull(::estimateHeightEm) ?: 1.25f).toDouble() }.toFloat()
    is MathNode.Symbol -> 1.3f
}

/**
 * Centered display-mode LaTeX equation block (`$$...$$` or `\[...\]`).
 */
@Composable
fun LatexFormulaBlock(
    latex: String,
    modifier: Modifier = Modifier,
    textColor: Color = Ink.Text,
    fontSize: TextUnit = 16.sp,
) {
    val ast = remember(latex) { LatexParser.parse(latex) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        RenderMathNode(
            node = ast,
            fontSize = fontSize,
            textColor = textColor,
            displayMode = true,
        )
    }
}

@Composable
internal fun RenderMathNode(
    node: MathNode,
    fontSize: TextUnit,
    textColor: Color,
    displayMode: Boolean,
) {
    val scaled = fontSize.value.coerceAtLeast(8.5f).sp
    when (node) {
        is MathNode.Row -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                for (child in node.children) {
                    RenderMathNode(child, scaled, textColor, displayMode)
                }
            }
        }

        is MathNode.Symbol -> {
            val hPad = when (node.kind) {
                MathSymbolKind.OPERATOR -> if (node.text in setOf("|", "‖", "′", "″", "‴")) 0.dp else 3.dp
                else -> 0.dp
            }
            val endPad = when (node.kind) {
                MathSymbolKind.PUNCTUATION -> 3.dp
                MathSymbolKind.FUNCTION -> 3.dp
                else -> 0.dp
            }
            Text(
                text = node.text,
                color = textColor,
                fontSize = scaled,
                lineHeight = (scaled.value * 1.22f).sp,
                fontFamily = if (node.kind == MathSymbolKind.MONOSPACE) FontFamily.Monospace else FontFamily.Serif,
                fontStyle = if (node.kind == MathSymbolKind.VARIABLE) FontStyle.Italic else FontStyle.Normal,
                fontWeight = if (node.kind == MathSymbolKind.BOLD) FontWeight.Bold else FontWeight.Normal,
                softWrap = false,
                modifier = Modifier.padding(start = hPad, end = if (hPad > endPad) hPad else endPad),
            )
        }

        is MathNode.Frac -> {
            val childSize = (scaled.value * if (displayMode) 0.86f else 0.78f).coerceAtLeast(9f).sp
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .padding(horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RenderMathNode(node.numerator, childSize, textColor, displayMode = false)
                }
                if (node.drawLine) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                    ) {
                        val y = size.height / 2f
                        drawLine(
                            color = textColor.copy(alpha = 0.9f),
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                } else {
                    Spacer(Modifier.height(2.dp))
                }
                Box(
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RenderMathNode(node.denominator, childSize, textColor, displayMode = false)
                }
            }
        }

        is MathNode.Sqrt -> {
            val radicalW = (scaled.value * 0.62f).dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (node.index != null) {
                    Box(
                        modifier = Modifier.padding(bottom = (scaled.value * 0.45f).dp),
                        contentAlignment = Alignment.BottomEnd,
                    ) {
                        RenderMathNode(
                            node = node.index,
                            fontSize = (scaled.value * 0.62f).coerceAtLeast(8.5f).sp,
                            textColor = textColor,
                            displayMode = false,
                        )
                    }
                }
                Box(
                    modifier = Modifier.padding(horizontal = 1.dp),
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val stroke = (scaled.value * 0.068f).dp.toPx().coerceAtLeast(1f)
                        val rw = radicalW.toPx()
                        val topY = stroke * 1.1f
                        val bottomY = size.height - stroke * 1.2f
                        val midY = size.height * 0.56f
                        val path = Path().apply {
                            moveTo(0f, midY)
                            lineTo(rw * 0.22f, midY - stroke * 0.8f)
                            lineTo(rw * 0.48f, bottomY)
                            lineTo(rw * 0.92f, topY)
                            lineTo(size.width, topY)
                        }
                        drawPath(
                            path = path,
                            color = textColor,
                            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                    Box(
                        modifier = Modifier.padding(
                            start = radicalW + 1.dp,
                            top = 3.dp,
                            end = 2.dp,
                            bottom = 1.dp,
                        ),
                    ) {
                        RenderMathNode(node.radicand, scaled, textColor, displayMode)
                    }
                }
            }
        }

        is MathNode.Scripts -> {
            val scriptSize = (scaled.value * 0.72f).coerceAtLeast(8.5f).sp
            Row(verticalAlignment = Alignment.CenterVertically) {
                RenderMathNode(node.base, scaled, textColor, displayMode)
                when {
                    node.sup != null && node.sub != null -> {
                        Column(
                            modifier = Modifier.padding(start = 1.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            RenderMathNode(node.sup, scriptSize, textColor, displayMode = false)
                            RenderMathNode(node.sub, scriptSize, textColor, displayMode = false)
                        }
                    }
                    node.sup != null -> {
                        Box(modifier = Modifier.padding(start = 0.5.dp, bottom = (scaled.value * 0.58f).dp)) {
                            RenderMathNode(node.sup, scriptSize, textColor, displayMode = false)
                        }
                    }
                    node.sub != null -> {
                        Box(modifier = Modifier.padding(start = 0.5.dp, top = (scaled.value * 0.48f).dp)) {
                            RenderMathNode(node.sub, scriptSize, textColor, displayMode = false)
                        }
                    }
                }
            }
        }

        is MathNode.BigOp -> {
            val opSize = if (node.isWord) {
                scaled
            } else {
                (scaled.value * if (displayMode) 1.55f else 1.18f).sp
            }
            val limSize = (scaled.value * 0.68f).coerceAtLeast(8.5f).sp
            if (displayMode && (node.lower != null || node.upper != null)) {
                Column(
                    modifier = Modifier.padding(horizontal = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (node.upper != null) {
                        RenderMathNode(node.upper, limSize, textColor, displayMode = false)
                    }
                    Text(
                        text = node.symbol,
                        color = textColor,
                        fontSize = opSize,
                        lineHeight = (opSize.value * 1.05f).sp,
                        fontFamily = FontFamily.Serif,
                        softWrap = false,
                    )
                    if (node.lower != null) {
                        RenderMathNode(node.lower, limSize, textColor, displayMode = false)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = node.symbol,
                        color = textColor,
                        fontSize = opSize,
                        lineHeight = (opSize.value * 1.1f).sp,
                        fontFamily = FontFamily.Serif,
                        softWrap = false,
                    )
                    if (node.upper != null || node.lower != null) {
                        Column(modifier = Modifier.padding(start = 1.dp)) {
                            if (node.upper != null) RenderMathNode(node.upper, limSize, textColor, displayMode = false)
                            if (node.lower != null) RenderMathNode(node.lower, limSize, textColor, displayMode = false)
                        }
                    }
                }
            }
        }

        is MathNode.Delimited -> {
            Row(
                modifier = Modifier.height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (node.left.isNotEmpty()) {
                    ScalableDelimiter(symbol = node.left, fontSize = scaled, color = textColor)
                }
                Box(modifier = Modifier.padding(horizontal = 1.dp)) {
                    RenderMathNode(node.content, scaled, textColor, displayMode)
                }
                if (node.right.isNotEmpty()) {
                    ScalableDelimiter(symbol = node.right, fontSize = scaled, color = textColor)
                }
            }
        }

        is MathNode.Accent -> {
            when (node.kind) {
                MathAccentKind.UNDERLINE -> {
                    Column(
                        modifier = Modifier.width(IntrinsicSize.Max),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RenderMathNode(node.body, scaled, textColor, displayMode)
                        Canvas(modifier = Modifier.fillMaxWidth().height(2.dp)) {
                            drawLine(
                                color = textColor,
                                start = Offset(0f, size.height / 2f),
                                end = Offset(size.width, size.height / 2f),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    }
                }
                MathAccentKind.CANCEL -> {
                    Box {
                        RenderMathNode(node.body, scaled, textColor, displayMode)
                        Canvas(modifier = Modifier.matchParentSize()) {
                            drawLine(
                                color = textColor.copy(alpha = 0.85f),
                                start = Offset(0f, size.height * 0.85f),
                                end = Offset(size.width, size.height * 0.15f),
                                strokeWidth = 1.1.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.width(IntrinsicSize.Max),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp),
                        ) {
                            val stroke = 1.1.dp.toPx()
                            val w = size.width
                            val h = size.height
                            when (node.kind) {
                                MathAccentKind.BAR -> {
                                    drawLine(textColor, Offset(1f, h * 0.65f), Offset(w - 1f, h * 0.65f), stroke, StrokeCap.Round)
                                }
                                MathAccentKind.HAT -> {
                                    val path = Path().apply {
                                        moveTo(w * 0.12f, h * 0.85f)
                                        lineTo(w * 0.5f, h * 0.15f)
                                        lineTo(w * 0.88f, h * 0.85f)
                                    }
                                    drawPath(path, textColor, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                                MathAccentKind.VEC -> {
                                    val y = h * 0.55f
                                    drawLine(textColor, Offset(1f, y), Offset(w - 1.5f, y), stroke, StrokeCap.Round)
                                    val arrow = Path().apply {
                                        moveTo(w - 4.5f, y - 2.5f)
                                        lineTo(w - 1f, y)
                                        lineTo(w - 4.5f, y + 2.5f)
                                    }
                                    drawPath(arrow, textColor, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                                MathAccentKind.TILDE -> {
                                    val path = Path().apply {
                                        moveTo(w * 0.1f, h * 0.7f)
                                        cubicTo(w * 0.35f, h * 0.1f, w * 0.65f, h * 1.1f, w * 0.9f, h * 0.45f)
                                    }
                                    drawPath(path, textColor, style = Stroke(stroke, cap = StrokeCap.Round))
                                }
                                MathAccentKind.DOT -> {
                                    drawCircle(textColor, radius = 1.25.dp.toPx(), center = Offset(w * 0.5f, h * 0.55f))
                                }
                                MathAccentKind.DDOT -> {
                                    val r = 1.15.dp.toPx()
                                    val dx = 2.2.dp.toPx()
                                    drawCircle(textColor, radius = r, center = Offset(w * 0.5f - dx, h * 0.55f))
                                    drawCircle(textColor, radius = r, center = Offset(w * 0.5f + dx, h * 0.55f))
                                }
                                else -> Unit
                            }
                        }
                        RenderMathNode(node.body, scaled, textColor, displayMode)
                    }
                }
            }
        }

        is MathNode.Boxed -> {
            Box(
                modifier = Modifier
                    .border(0.9.dp, textColor.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            ) {
                RenderMathNode(node.body, scaled, textColor, displayMode)
            }
        }

        is MathNode.Matrix -> {
            val colCount = node.rows.maxOfOrNull { it.size } ?: 0
            val cellSize = if (node.rows.size > 1 && !displayMode) (scaled.value * 0.84f).sp else scaled
            Row(
                modifier = Modifier.height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (node.leftDelim.isNotEmpty()) {
                    ScalableDelimiter(symbol = node.leftDelim, fontSize = scaled, color = textColor)
                }
                Column(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    horizontalAlignment = if (node.leftAligned) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    for (row in node.rows) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (node.alignPairs) 4.dp else 12.dp),
                        ) {
                            for (c in 0 until colCount) {
                                val cell = row.getOrNull(c) ?: MathNode.Row(emptyList())
                                val align = when {
                                    node.leftAligned -> Alignment.CenterStart
                                    node.alignPairs -> if (c % 2 == 0) Alignment.CenterEnd else Alignment.CenterStart
                                    else -> Alignment.Center
                                }
                                Box(contentAlignment = align) {
                                    RenderMathNode(cell, cellSize, textColor, displayMode = displayMode && node.alignPairs)
                                }
                            }
                        }
                    }
                }
                if (node.rightDelim.isNotEmpty()) {
                    ScalableDelimiter(symbol = node.rightDelim, fontSize = scaled, color = textColor)
                }
            }
        }
    }
}

@Composable
private fun ScalableDelimiter(
    symbol: String,
    fontSize: TextUnit,
    color: Color,
) {
    val widthDp = when (symbol) {
        "|", "‖" -> 6.dp
        "{", "}" -> 10.dp
        else -> 8.dp
    }
    Canvas(
        modifier = Modifier
            .width(widthDp)
            .fillMaxHeight()
            .defaultMinSize(minHeight = (fontSize.value * 1.25f).dp),
    ) {
        val stroke = (fontSize.value * 0.072f).dp.toPx().coerceAtLeast(1.1f)
        val w = size.width
        val h = size.height
        val pad = stroke
        when (symbol) {
            "(" -> {
                val p = Path().apply {
                    moveTo(w * 0.82f, pad)
                    cubicTo(w * 0.14f, h * 0.26f, w * 0.14f, h * 0.74f, w * 0.82f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            ")" -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, pad)
                    cubicTo(w * 0.86f, h * 0.26f, w * 0.86f, h * 0.74f, w * 0.18f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            "[" -> {
                val p = Path().apply {
                    moveTo(w * 0.82f, pad)
                    lineTo(w * 0.28f, pad)
                    lineTo(w * 0.28f, h - pad)
                    lineTo(w * 0.82f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Miter))
            }
            "]" -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, pad)
                    lineTo(w * 0.72f, pad)
                    lineTo(w * 0.72f, h - pad)
                    lineTo(w * 0.18f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Miter))
            }
            "{" -> {
                val mid = h * 0.5f
                val p = Path().apply {
                    moveTo(w * 0.82f, pad)
                    cubicTo(w * 0.35f, pad, w * 0.52f, mid - h * 0.08f, w * 0.15f, mid)
                    cubicTo(w * 0.52f, mid + h * 0.08f, w * 0.35f, h - pad, w * 0.82f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "}" -> {
                val mid = h * 0.5f
                val p = Path().apply {
                    moveTo(w * 0.18f, pad)
                    cubicTo(w * 0.65f, pad, w * 0.48f, mid - h * 0.08f, w * 0.85f, mid)
                    cubicTo(w * 0.48f, mid + h * 0.08f, w * 0.65f, h - pad, w * 0.18f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "|" -> {
                drawLine(color, Offset(w * 0.5f, pad), Offset(w * 0.5f, h - pad), stroke, StrokeCap.Round)
            }
            "‖" -> {
                drawLine(color, Offset(w * 0.32f, pad), Offset(w * 0.32f, h - pad), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.68f, pad), Offset(w * 0.68f, h - pad), stroke, StrokeCap.Round)
            }
            "⟨" -> {
                val p = Path().apply {
                    moveTo(w * 0.82f, pad)
                    lineTo(w * 0.22f, h * 0.5f)
                    lineTo(w * 0.82f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "⟩" -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, pad)
                    lineTo(w * 0.78f, h * 0.5f)
                    lineTo(w * 0.18f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "⌊" -> {
                val p = Path().apply {
                    moveTo(w * 0.3f, pad)
                    lineTo(w * 0.3f, h - pad)
                    lineTo(w * 0.82f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            "⌋" -> {
                val p = Path().apply {
                    moveTo(w * 0.7f, pad)
                    lineTo(w * 0.7f, h - pad)
                    lineTo(w * 0.18f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            "⌈" -> {
                val p = Path().apply {
                    moveTo(w * 0.82f, pad)
                    lineTo(w * 0.3f, pad)
                    lineTo(w * 0.3f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            "⌉" -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, pad)
                    lineTo(w * 0.7f, pad)
                    lineTo(w * 0.7f, h - pad)
                }
                drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            else -> {
                drawLine(color, Offset(w * 0.5f, pad), Offset(w * 0.5f, h - pad), stroke, StrokeCap.Round)
            }
        }
    }
}
