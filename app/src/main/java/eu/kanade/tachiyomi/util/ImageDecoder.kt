package eu.kanade.tachiyomi.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.IOException
import java.io.InputStream

@Suppress("UNUSED")
object ImageDecoder {
    fun decode(stream: InputStream): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeStream(stream, null, options)
            ?: throw IOException("Failed to decode image stream.")
    }
}
