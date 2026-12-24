package com.masterchief.v2.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** The user pressed (or said) Stop. Never retried and never handed to the backup model. */
class StoppedByUser : Exception("Stopped.")

/**
 * Travels with one job through every request it makes, so Stop ends a request that is still waiting for an answer
 * instead of only the step after it. [startWithinMs]: how long the first answer from the AI may take in all (null = as
 * long as the connection allows); a spoken order that can't get going is given up rather than run late.
 */
class JobControl(startWithinMs: Long? = null) : AbstractCoroutineContextElement(JobControl) {
    companion object Key : CoroutineContext.Key<JobControl> {
        private const val LEAST_MS = 20_000L        // what a backup model gets when the first one used the time up
        private const val LATER_MS = 120_000L

        /** Runs a request, giving up at once on Stop, or when the AI takes too long ([step]: it's the AI's next move). */
        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun <T> guard(step: Boolean, host: String, block: suspend () -> T): T {
            val control = currentCoroutineContext()[JobControl] ?: return block()
            val limit = if (step) control.limit() else null
            return coroutineScope {
                val work = async { block() }
                select<T> {
                    control.stop.onAwait { work.cancel(); throw StoppedByUser() }
                    work.onAwait { if (step) control.answered = true; it }
                    if (limit != null) onTimeout(limit) { work.cancel(); throw NoConnection("No answer from $host for ${limit / 1000} seconds") }
                }
            }
        }
    }

    private val stop = CompletableDeferred<Unit>()
    private val startBy = startWithinMs?.let { System.currentTimeMillis() + it }
    @Volatile private var answered = false

    fun stop() { stop.complete(Unit) }

    private fun limit(): Long? = when {
        startBy == null -> null
        answered -> LATER_MS
        else -> maxOf(LEAST_MS, startBy - System.currentTimeMillis())
    }
}
