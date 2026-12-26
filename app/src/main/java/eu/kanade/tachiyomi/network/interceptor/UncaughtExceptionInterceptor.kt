package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Catches any uncaught non-IO exceptions thrown in the interceptor chain and wraps them
 * in an [IOException] so OkHttp's async dispatcher doesn't crash the process.
 *
 * Keiyoushi v1.6+ extensions also locate this interceptor by class name inside
 * `NetworkHelper.client.interceptors` when configuring compression and host interceptors.
 */
class UncaughtExceptionInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        return try {
            chain.proceed(chain.request())
        } catch (e: Exception) {
            if (e is IOException) {
                throw e
            } else {
                throw IOException(e)
            }
        }
    }
}
