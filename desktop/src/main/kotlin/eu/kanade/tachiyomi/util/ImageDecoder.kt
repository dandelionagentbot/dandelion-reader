package eu.kanade.tachiyomi.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.IOException
import java.io.InputStream

@Suppress("UNUSED")
object ImageDecoder {
    fun decode(stream: InputStream): Bitmap {
        return BitmapFactory.decodeStream(stream)
            ?: throw IOException("Failed to decode image stream.")
    }
}
