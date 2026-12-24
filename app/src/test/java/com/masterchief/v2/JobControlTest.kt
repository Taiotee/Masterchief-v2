package com.masterchief.v2

import com.masterchief.v2.ai.JobControl
import com.masterchief.v2.ai.NoConnection
import com.masterchief.v2.ai.StoppedByUser
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stop must end a request that is still waiting for an answer, straight away. Runs on every build. */
class JobControlTest {
    @Test fun stopEndsAWaitingRequest() = runBlocking {
        val control = JobControl()
        var cancelled = false
        val t = System.currentTimeMillis()
        supervisorScope {
            val job = async(control) {
                JobControl.guard(true, "host") { try { delay(30_000); "late" } catch (e: kotlinx.coroutines.CancellationException) { cancelled = true; throw e } }
            }
            delay(50)
            control.stop()
            assertTrue(runCatching { job.await() }.exceptionOrNull() is StoppedByUser)
        }
        assertTrue("the request itself was ended", cancelled)
        assertTrue(System.currentTimeMillis() - t < 5_000)
    }

    @Test fun nothingNewStartsAfterStop() = runBlocking {
        val control = JobControl().apply { stop() }
        val e = withContext(control) { runCatching { JobControl.guard(false, "host") { delay(5_000); 1 } }.exceptionOrNull() }
        assertTrue("$e", e is StoppedByUser)
    }

    @Test fun answersAndFailuresComeThrough() = runBlocking {
        assertEquals("no job: nothing changes", 1, JobControl.guard(true, "host") { 1 })
        withContext(JobControl(60_000)) {
            assertEquals(2, JobControl.guard(true, "host") { delay(20); 2 })
            assertTrue(runCatching { JobControl.guard<Int>(true, "host") { throw NoConnection("x") } }.exceptionOrNull() is NoConnection)
        }
    }
}
