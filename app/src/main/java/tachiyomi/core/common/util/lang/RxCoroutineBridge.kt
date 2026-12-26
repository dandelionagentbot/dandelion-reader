package tachiyomi.core.common.util.lang

import kotlinx.coroutines.suspendCancellableCoroutine
import rx.Observable
import rx.Subscriber
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Bridges RxJava 1 [Observable] (used by legacy extensions-lib 1.3–1.5 sources) to Kotlin coroutines.
 */
suspend fun <T> Observable<T>.awaitSingle(): T = suspendCancellableCoroutine { cont ->
    var hasValue = false
    var value: T? = null
    val subscription = subscribe(object : Subscriber<T>() {
        override fun onNext(t: T) {
            if (!hasValue) {
                hasValue = true
                value = t
            }
        }

        override fun onError(e: Throwable) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onCompleted() {
            if (!cont.isActive) return
            if (hasValue) {
                @Suppress("UNCHECKED_CAST")
                cont.resume(value as T)
            } else {
                cont.resumeWithException(NoSuchElementException("Observable completed without emitting a value"))
            }
        }
    })
    cont.invokeOnCancellation {
        if (!subscription.isUnsubscribed) subscription.unsubscribe()
    }
}
