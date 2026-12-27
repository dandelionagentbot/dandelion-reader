package app.dandelion.reader.tts

import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import java.util.Locale

/**
 * All 10 bilingual voices included with Supertonic 3 (each speaks English, Spanish, and 29 other languages).
 */
enum class SupertonicVoice(
    val id: String,
    val labelEn: String,
    val labelEs: String,
    val subtitleEn: String,
    val subtitleEs: String,
    val isFemale: Boolean,
) {
    M5("M5", "Warm Male", "Hombre cálido", "Audiobook narrator", "Narrador de audiolibro", false),
    F1("F1", "Calm Female", "Mujer serena", "Steady & composed", "Serena y pausada", true),
    M2("M2", "Deep Male", "Hombre grave", "Documentary tone", "Tono documental", false),
    F3("F3", "Clear Female", "Mujer clara", "Articulate & crisp", "Clara y articulada", true),
    M4("M4", "Soft Male", "Hombre suave", "Friendly & gentle", "Cercano y suave", false),
    F5("F5", "Gentle Female", "Mujer suave", "Soft & relaxed", "Suave y relajada", true),
    M1("M1", "Lively Male", "Hombre dinámico", "Upbeat & clear", "Vivo y claro", false),
    F2("F2", "Bright Female", "Mujer viva", "Expressive & bright", "Expresiva y ágil", true),
    M3("M3", "Formal Male", "Hombre formal", "Authoritative", "Firme y formal", false),
    F4("F4", "Crisp Female", "Mujer firme", "Confident delivery", "Firme y expresiva", true);

    val styleRelativePath: String get() = "voice_styles/$id.json"

    fun localizedName(lang: AppLanguage = AppI18n.currentLanguage): String =
        if (lang == AppLanguage.SPANISH_ES) labelEs else labelEn

    fun localizedSubtitle(lang: AppLanguage = AppI18n.currentLanguage): String =
        if (lang == AppLanguage.SPANISH_ES) subtitleEs else subtitleEn

    companion object {
        val DEFAULT: SupertonicVoice = M5

        fun fromStored(raw: String?): SupertonicVoice =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

enum class TtsLanguageMode(val code: String) {
    AUTO("auto"),
    ENGLISH("en"),
    SPANISH("es");

    fun localizedLabel(lang: AppLanguage = AppI18n.currentLanguage): String = when (this) {
        AUTO -> if (lang == AppLanguage.SPANISH_ES) "Auto" else "Auto"
        ENGLISH -> if (lang == AppLanguage.SPANISH_ES) "Inglés" else "English"
        SPANISH -> if (lang == AppLanguage.SPANISH_ES) "Español" else "Spanish"
    }

    companion object {
        fun fromStored(raw: String?): TtsLanguageMode = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "en", "eng", "english" -> ENGLISH
            "es", "spa", "spanish", "español" -> SPANISH
            else -> AUTO
        }
    }
}

/**
 * Lightweight, zero-dependency language detector distinguishing Spanish vs English prose
 * (with optional book metadata hint when text is very short).
 */
object TtsLanguageDetector {
    private val spanishChars = setOf('á', 'é', 'í', 'ó', 'ú', 'ü', 'ñ', '¿', '¡')
    private val spanishWords = setOf(
        "el", "la", "los", "las", "de", "del", "que", "en", "y", "con", "por", "para",
        "una", "uno", "unos", "unas", "como", "pero", "más", "mas", "su", "sus", "al",
        "entre", "sobre", "también", "tambien", "desde", "hasta", "donde", "cuando",
        "porque", "este", "esta", "estos", "estas", "ese", "esa", "son", "está", "esta",
        "fue", "había", "habia", "puede", "todo", "todos", "sin", "muy", "cada", "según",
        "capítulo", "capitulo", "página", "pagina", "ecuación", "ecuacion", "teorema",
    )
    private val englishWords = setOf(
        "the", "and", "that", "with", "from", "this", "have", "they", "were", "which",
        "their", "would", "there", "about", "could", "other", "into", "more", "these",
        "than", "then", "some", "what", "when", "where", "while", "been", "being",
        "through", "between", "under", "after", "before", "because", "should", "shall",
        "chapter", "page", "equation", "theorem", "proof", "where", "however", "therefore",
    )

    fun resolveLanguage(
        mode: TtsLanguageMode,
        sampleText: String,
        bookLanguageHint: String = "",
        fallbackAppLang: AppLanguage = AppI18n.currentLanguage,
    ): String = when (mode) {
        TtsLanguageMode.ENGLISH -> "en"
        TtsLanguageMode.SPANISH -> "es"
        TtsLanguageMode.AUTO -> detect(sampleText, bookLanguageHint, fallbackAppLang)
    }

    fun detect(
        sampleText: String,
        bookLanguageHint: String = "",
        fallbackAppLang: AppLanguage = AppI18n.currentLanguage,
    ): String {
        val text = sampleText.trim()
        var esScore = 0
        var enScore = 0

        val hint = bookLanguageHint.trim().lowercase(Locale.ROOT)
        if (hint.startsWith("es") || hint.startsWith("spa") || hint.contains("spanish") || hint.contains("español")) {
            esScore += 3
        } else if (hint.startsWith("en") || hint.startsWith("eng") || hint.contains("english") || hint.contains("inglés")) {
            enScore += 3
        }

        if (text.isNotEmpty()) {
            val lower = text.lowercase(Locale.ROOT)
            for (ch in lower) {
                if (ch in spanishChars) esScore += 2
            }
            val words = lower.split(Regex("[^\\p{L}']+")).filter { it.length >= 2 }
            for (w in words) {
                if (w in spanishWords) esScore += 2
                if (w in englishWords) enScore += 2
            }
        }

        return when {
            esScore > enScore -> "es"
            enScore > esScore -> "en"
            else -> if (fallbackAppLang == AppLanguage.SPANISH_ES) "es" else "en"
        }
    }
}
