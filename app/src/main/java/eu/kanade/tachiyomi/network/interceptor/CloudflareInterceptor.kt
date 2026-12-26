package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Placeholder Cloudflare interceptor matching Mihon's default client interceptor pipeline.
 * Keiyoushi v1.6+ extensions require `UncaughtExceptionInterceptor`, `UserAgentInterceptor`,
 * and `CloudflareInterceptor` to be present by class simple name on `NetworkHelper.client`.
 */
class CloudflareInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        return chain.proceed(chain.request())
    }
}
