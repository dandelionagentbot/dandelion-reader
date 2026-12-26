package eu.kanade.tachiyomi

import app.dandelion.reader.BuildConfig
import eu.kanade.tachiyomi.source.model.SManga

/**
 * Host application info exposed to Mihon/Tachiyomi extensions.
 */
@Suppress("UNUSED")
object AppInfo {
    fun getVersionCode(): Int = BuildConfig.VERSION_CODE

    fun getVersionName(): String = BuildConfig.VERSION_NAME

    fun getSupportedImageMimeTypes(): List<String> = listOf(
        "image/jpeg",
        "image/png",
        "image/gif",
        "image/webp",
        "image/avif",
        "image/heif",
    )

    fun getMaxContentRating(): SManga.ContentRating = SManga.ContentRating.Adults
}
