package app.anynear.anmp.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Delivery plan (ADR 0090): how long to wait after the n-th failed try. First the [steps] in turn, then always
 * [steady]. The count of tries is kept with the entry, so after a restart it goes on at the same step.
 */
data class RetryPlan(val steps: List<Duration>, val steady: Duration) {
    /** Wait after [tries] failed tries (1 = after the first). */
    fun waitAfter(tries: Int): Duration = steps.getOrNull(tries - 1) ?: steady
}

/**
 * Runs [block], a loop of the core that is meant to run until the core stops, and starts it again when it ends with an
 * error: after [first], then twice as long each time, at most [max]; a run that lasted longer than [max] counts as a
 * new beginning. Such a loop must not end because one request
 * failed or the store refused a write, or nothing is fetched or sent until the app is started again. [onError] gets
 * every error. Ends when [block] returns or the coroutine is cancelled.
 *
 * Catches every [Throwable]: the browser reports failures as errors that are no [Exception] (a failed fetch, a full
 * `localStorage`).
 */
internal suspend fun keepRunning(first: Duration, max: Duration, onError: (Throwable) -> Unit = {}, block: suspend () -> Unit) {
    var pause = first
    while (true) {
        val started = TimeSource.Monotonic.markNow()
        try {
            block()
            return
        } catch (e: Throwable) {
            // Cancelled from outside: the loop ends. A CancellationException from within (a timeout that got out) is an error.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            onError(e)
        }
        if (started.elapsedNow() > max) pause = first
        delay(pause)
        pause = minOf(pause * 2, max)
    }
}

/**
 * Wake-up for waits of a delivery plan (ADR 0090): [kick] ends every running [sleep] at once, e.g. when the network
 * is back or the app comes to the foreground. The step of the plan stays as it is.
 */
internal class Wake {
    private val count = MutableStateFlow(0L)

    fun kick() = count.update { it + 1 }

    /** Waits [duration] or until the next [kick]. */
    suspend fun sleep(duration: Duration) {
        val seen = count.value
        withTimeoutOrNull(duration) { count.first { it != seen } }
    }
}
