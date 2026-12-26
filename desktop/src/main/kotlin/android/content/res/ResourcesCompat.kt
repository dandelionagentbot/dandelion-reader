package android.content.res

import android.util.DisplayMetrics
import java.io.ByteArrayInputStream
import java.io.InputStream

open class Resources {
    private val metrics = DisplayMetrics()

    open fun getDisplayMetrics(): DisplayMetrics = metrics

    companion object {
        private val systemResources = Resources()

        @JvmStatic
        fun getSystem(): Resources = systemResources
    }
}

open class AssetManager {
    open fun open(fileName: String): InputStream {
        val stream = Thread.currentThread().contextClassLoader?.getResourceAsStream("assets/$fileName")
            ?: AssetManager::class.java.classLoader?.getResourceAsStream("assets/$fileName")
        return stream ?: ByteArrayInputStream(ByteArray(0))
    }

    open fun list(path: String): Array<String> = emptyArray()
}
