package app.anynear.anmp.core

import app.anynear.andp.Andp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The loops of the core run until it stops: a request that fails does not end them (web app, 18.12.2026). */
class LoopSurvivalTest {
    /**
     * The browser reports a failed request as `Error("Fail to fetch")`, which is no [Exception]. It got past the
     * `catch (e: Exception)` of the list, ended all lists with it, and nothing arrived until the page was reloaded.
     */
    @Test
    fun fetchingGoesOnAfterRequestsFailedWithAnError() = world {
        val a = device("Anna")
        val b = device("Ben")
        val circle = a.core.createCircle("Familie")
        b.core.joinCircle(a.core.inviteLink(circle.id)!!)
        eventually { a.core.canWriteTo(b.deviceId) && b.core.canWriteTo(a.deviceId) }

        // Longer than a long poll: every list of both fails at least once, at every relay.
        val spaces = Andp.PATH_PREFIX + "/s/"
        net.relays.forEach { r ->
            r.failWith = { req ->
                val path = req.url.encodedPath
                // GET /andp/v1/s/{space}: a list, not an object of the space.
                if (req.method.value == "GET" && path.startsWith(spaces) && '/' !in path.removePrefix(spaces)) Error("Fail to fetch") else null
            }
        }
        delay(2.seconds)
        net.relays.forEach { it.failWith = null }

        // No wake-up and no restart: the lists try again by themselves.
        val direct = assertNotNull(a.core.sendDirect(b.deviceId, "Bist du da?"))
        b.await<CoreEvent.Message> { it.mid == direct.mid }
        val inCircle = assertNotNull(b.core.sendCircle(circle.id, "Ja"))
        a.await<CoreEvent.Message> { it.mid == inCircle.mid }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLoopStartsAgainAfterAnErrorWithGrowingPauses() = runTest {
        val starts = mutableListOf<Long>()
        val errors = mutableListOf<Throwable>()
        val job = launch {
            keepRunning(100.milliseconds, 400.milliseconds, { errors += it }) {
                starts += currentTime
                when (starts.size) {
                    1 -> throw IllegalStateException("store refused")
                    2 -> throw Error("Fail to fetch")
                    // A timeout that got out of the loop is an error like any other, not the end of the loop.
                    3 -> withTimeout(50) { awaitCancellation() }
                    4 -> throw Error("Fail to fetch")
                    else -> awaitCancellation()
                }
            }
        }
        testScheduler.advanceUntilIdle()
        // Pauses of 100, 200, 400 (after the 50 ms of the timeout) and 400 ms.
        assertEquals(listOf(0L, 100, 300, 750, 1150), starts)
        assertEquals(4, errors.size)
        assertTrue(errors[2] is CancellationException)
        assertTrue(job.isActive)

        // Stopping the core ends it, without an error.
        job.cancelAndJoin()
        runCurrent()
        assertEquals(4, errors.size)
    }

    @Test
    fun aLoopThatReturnsIsNotStartedAgain() = runTest {
        var runs = 0
        keepRunning(100.milliseconds, 400.milliseconds) { runs++ }
        assertEquals(1, runs)
    }
}
