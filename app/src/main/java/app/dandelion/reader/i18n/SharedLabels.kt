package app.dandelion.reader.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import app.dandelion.reader.network.ShelfmarkQueueBucket
import app.dandelion.reader.network.SuwayomiAuthMode
import java.util.Locale

object SharedLabels {
    fun readingMode(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "CONTINUOUS" -> tr("Continuous", "Continuo", lang)
        "BOOK" -> tr("Paged", "Paginado", lang)
        "PAPER" -> tr("Paper", "Artículo", lang)
        "DOUBLE_PAGE" -> tr("Double Page", "Doble página", lang)
        else -> enumName
    }

    fun appTheme(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "GREEN" -> tr("Green", "Verde", lang)
        "PURPLE" -> tr("Purple", "Morado", lang)
        "OLED_BLACK" -> tr("OLED Black", "Negro OLED", lang)
        "DARK" -> tr("Dark", "Oscuro", lang)
        "OCEAN_DARK" -> tr("Ocean Dark", "Océano oscuro", lang)
        "LIGHT" -> tr("Light", "Claro", lang)
        else -> enumName
    }

    fun pageTheme(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "ORIGINAL" -> tr("Original", "Original", lang)
        "SEPIA" -> tr("Sepia", "Sepia", lang)
        "DARK" -> tr("Dark", "Oscuro", lang)
        "NIGHT" -> tr("Night", "Noche", lang)
        else -> enumName
    }

    fun bookSort(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "ALPHABETICAL" -> tr("Alphabetical", "Alfabético", lang)
        "LAST_READ" -> tr("Last read", "Última lectura", lang)
        "RECENTLY_ADDED" -> tr("Recently added", "Añadidos recientemente", lang)
        "AUTHOR" -> tr("Author", "Autor", lang)
        "SERIES" -> tr("Series", "Serie", lang)
        "UNREAD_FIRST" -> tr("Unread first", "Sin leer primero", lang)
        else -> enumName
    }

    fun bookStatusFilter(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "ALL" -> tr("All", "Todos", lang)
        "READING" -> tr("Reading", "Leyendo", lang)
        "UNREAD" -> tr("Unread", "Sin leer", lang)
        "FINISHED" -> tr("Finished", "Terminados", lang)
        else -> enumName
    }

    fun appMode(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "BOOKS" -> tr("Books", "Libros", lang)
        "MANGA" -> tr("Manga", "Manga", lang)
        else -> enumName
    }

    fun mangaReaderMode(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "WEBTOON" -> tr("Webtoon", "Webtoon", lang)
        "PAGED_RTL" -> tr("Paged (RTL)", "Paginado (D→I)", lang)
        "PAGED_LTR" -> tr("Paged (LTR)", "Paginado (I→D)", lang)
        "DOUBLE_PAGE" -> tr("Double Page", "Doble página", lang)
        else -> enumName
    }

    fun mangaReaderModeShort(enumName: String?, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        null -> tr("Auto", "Auto", lang)
        "WEBTOON" -> tr("Webtoon", "Webtoon", lang)
        "PAGED_RTL" -> tr("RTL", "D→I", lang)
        "PAGED_LTR" -> tr("LTR", "I→D", lang)
        "DOUBLE_PAGE" -> tr("2-Page", "2 pág.", lang)
        else -> enumName
    }

    fun mangaBackground(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "INK" -> tr("Match Theme", "Seguir tema", lang)
        "DARK_INK" -> tr("Dark Ink", "Tinta oscura", lang)
        "BLACK" -> tr("OLED Black", "Negro OLED", lang)
        "GRAY" -> tr("Soft Gray", "Gris suave", lang)
        else -> enumName
    }

    fun mangaSort(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "LAST_READ" -> tr("Last read", "Última lectura", lang)
        "LATEST_CHAPTER" -> tr("Latest chapter", "Último capítulo", lang)
        "UNREAD_COUNT" -> tr("Unread count", "Sin leer", lang)
        "ALPHABETICAL" -> tr("Alphabetical", "Alfabético", lang)
        "TOTAL_CHAPTERS" -> tr("Total chapters", "Total de capítulos", lang)
        else -> enumName
    }

    fun mangaStatusFilter(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "ALL" -> tr("All", "Todos", lang)
        "ONGOING" -> tr("Ongoing", "En curso", lang)
        "COMPLETED" -> tr("Completed", "Completados", lang)
        else -> enumName
    }

    fun mangaStatus(raw: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (raw.uppercase(Locale.ROOT)) {
        "ONGOING" -> tr("Ongoing", "En curso", lang)
        "COMPLETED" -> tr("Completed", "Completado", lang)
        "LICENSED" -> tr("Licensed", "Licenciado", lang)
        "PUBLISHING_FINISHED" -> tr("Publishing finished", "Publicación finalizada", lang)
        "CANCELLED" -> tr("Cancelled", "Cancelado", lang)
        "ON_HIATUS" -> tr("On hiatus", "En pausa", lang)
        else -> tr("Unknown", "Desconocido", lang)
    }

    fun chapterNumber(chapterNumber: Float, lang: AppLanguage = AppI18n.currentLanguage): String {
        if (chapterNumber < 0f) return ""
        val prefix = tr("Ch.", "Cap.", lang)
        val intPart = chapterNumber.toInt()
        return if (chapterNumber == intPart.toFloat()) "$prefix $intPart"
        else "$prefix ${"%.1f".format(Locale.US, chapterNumber)}"
    }

    fun suwayomiAuthLabel(mode: SuwayomiAuthMode, lang: AppLanguage = AppI18n.currentLanguage): String = when (mode) {
        SuwayomiAuthMode.NONE -> tr("None", "Ninguna", lang)
        SuwayomiAuthMode.BASIC -> tr("Basic Auth", "Auth básica", lang)
        SuwayomiAuthMode.SIMPLE_LOGIN -> tr("UI Login (JWT)", "Inicio UI (JWT)", lang)
        SuwayomiAuthMode.COOKIE_LOGIN -> tr("Simple Login (Cookie)", "Inicio simple (Cookie)", lang)
        SuwayomiAuthMode.BEARER -> tr("Bearer Token", "Token Bearer", lang)
    }

    fun suwayomiAuthHelper(mode: SuwayomiAuthMode, lang: AppLanguage = AppI18n.currentLanguage): String = when (mode) {
        SuwayomiAuthMode.NONE -> tr(
            "No authentication — open LAN or reverse-proxy protected server.",
            "Sin autenticación: red local abierta o servidor protegido por proxy inverso.",
            lang,
        )
        SuwayomiAuthMode.BASIC -> tr(
            "HTTP Basic auth (Suwayomi BASIC_AUTH mode).",
            "Autenticación HTTP básica (modo BASIC_AUTH de Suwayomi).",
            lang,
        )
        SuwayomiAuthMode.SIMPLE_LOGIN -> tr(
            "GraphQL JWT login/refresh tokens (Suwayomi UI_LOGIN mode).",
            "Inicio con tokens JWT de GraphQL (modo UI_LOGIN de Suwayomi).",
            lang,
        )
        SuwayomiAuthMode.COOKIE_LOGIN -> tr(
            "Form/session cookie auth via /login.html (Suwayomi SIMPLE_LOGIN mode).",
            "Autenticación por cookie de sesión mediante /login.html (modo SIMPLE_LOGIN de Suwayomi).",
            lang,
        )
        SuwayomiAuthMode.BEARER -> tr(
            "Static access token sent in the Authorization header.",
            "Token de acceso estático enviado en la cabecera Authorization.",
            lang,
        )
    }

    fun shelfmarkQueueBucket(bucket: ShelfmarkQueueBucket, lang: AppLanguage = AppI18n.currentLanguage): String = when (bucket) {
        ShelfmarkQueueBucket.QUEUED -> tr("Queued", "En cola", lang)
        ShelfmarkQueueBucket.RESOLVING -> tr("Resolving", "Resolviendo", lang)
        ShelfmarkQueueBucket.LOCATING -> tr("Locating", "Localizando", lang)
        ShelfmarkQueueBucket.DOWNLOADING -> tr("Downloading", "Descargando", lang)
        ShelfmarkQueueBucket.COMPLETE -> tr("Complete", "Completado", lang)
        ShelfmarkQueueBucket.ERROR -> tr("Failed", "Error", lang)
        ShelfmarkQueueBucket.CANCELLED -> tr("Cancelled", "Cancelado", lang)
    }

    fun shelfmarkSortOption(value: String, fallbackLabel: String, lang: AppLanguage = AppI18n.currentLanguage): String =
        when (value.lowercase(Locale.ROOT)) {
            "relevance" -> tr("Most relevant", "Más relevantes", lang)
            "popularity" -> tr("Most popular", "Más populares", lang)
            "rating" -> tr("Highest rated", "Mejor valorados", lang)
            "newest" -> tr("Newest", "Más recientes", lang)
            else -> fallbackLabel
        }

    fun shelfmarkReleaseSort(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "PDF_FIRST" -> tr("PDF first", "PDF primero", lang)
        "SEEDERS" -> tr("Most seeders", "Más semillas", lang)
        "SIZE_ASC" -> tr("Smallest", "Más pequeños", lang)
        "SIZE_DESC" -> tr("Largest", "Más grandes", lang)
        else -> enumName
    }

    fun serverDownloadItemState(rawState: String, lang: AppLanguage = AppI18n.currentLanguage): String =
        when (rawState.uppercase(Locale.ROOT)) {
            "QUEUED" -> tr("Queued", "En cola", lang)
            "DOWNLOADING" -> tr("Downloading", "Descargando", lang)
            "FINISHED" -> tr("Finished", "Completado", lang)
            "ERROR" -> tr("Error", "Error", lang)
            else -> rawState.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
        }

    fun desktopSidebarItem(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "NAV_BOOKS_LIBRARY" -> tr("Library", "Biblioteca", lang)
        "NAV_BOOKS_READING" -> tr("Reading", "Leyendo", lang)
        "NAV_BOOKS_BROWSE" -> tr("Browse", "Explorar", lang)
        "NAV_BOOKS_DOWNLOADED" -> tr("Downloaded", "Descargados", lang)
        "NAV_MANGA_LIBRARY" -> tr("Library", "Biblioteca", lang)
        "NAV_MANGA_UPDATES" -> tr("Updates", "Novedades", lang)
        "NAV_MANGA_BROWSE" -> tr("Browse", "Explorar", lang)
        "NAV_MANGA_DOWNLOADED" -> tr("Downloaded", "Descargados", lang)
        "ACTION_SYNC" -> tr("Refresh", "Actualizar", lang)
        "ACTION_IMPORT_PDF" -> tr("Open local book", "Abrir libro local", lang)
        "ACTION_ADD_FOLDER" -> tr("Add local folder", "Añadir carpeta local", lang)
        "ACTION_IMPORT_COMIC" -> tr("Import local comic", "Importar cómic local", lang)
        "ACTION_ADD_COMIC_FOLDER" -> tr("Add comic folder", "Añadir carpeta de cómics", lang)
        "ACTION_FILTERS" -> tr("Filter", "Filtrar", lang)
        "ACTION_INCOGNITO" -> tr("Incognito", "Incógnito", lang)
        "ACTION_OPEN_DOWNLOADS" -> tr("Downloads folder", "Carpeta de descargas", lang)
        "UTIL_STATS" -> tr("Reading history", "Historial de lectura", lang)
        "UTIL_SERVERS" -> tr("Servers", "Servidores", lang)
        "UTIL_SETTINGS" -> tr("Settings", "Ajustes", lang)
        else -> enumName
    }

    fun desktopSidebarSection(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "NAVIGATION" -> tr("Browse", "Navegación", lang)
        "ACTIONS" -> tr("Actions", "Acciones", lang)
        "UTILITIES" -> tr("Workspace", "Espacio de trabajo", lang)
        else -> enumName
    }

    fun desktopSidebarWidth(enumName: String, lang: AppLanguage = AppI18n.currentLanguage): String = when (enumName) {
        "COMPACT" -> tr("Compact", "Compacto", lang)
        "STANDARD" -> tr("Standard", "Estándar", lang)
        "WIDE" -> tr("Wide", "Ancho", lang)
        else -> enumName
    }
}

@Composable
@ReadOnlyComposable
fun SuwayomiAuthMode.localizedLabel(): String = SharedLabels.suwayomiAuthLabel(this, LocalAppLanguage.current)

@Composable
@ReadOnlyComposable
fun SuwayomiAuthMode.localizedHelper(): String = SharedLabels.suwayomiAuthHelper(this, LocalAppLanguage.current)

@Composable
@ReadOnlyComposable
fun ShelfmarkQueueBucket.localizedLabel(): String = SharedLabels.shelfmarkQueueBucket(this, LocalAppLanguage.current)
