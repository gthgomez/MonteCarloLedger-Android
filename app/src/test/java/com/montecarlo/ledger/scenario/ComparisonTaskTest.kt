package com.montecarlo.ledger.scenario

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ComparisonTaskTest {
    @Test
    fun editingOneFormClearsItsResultAndOnlyItsOwnError() = runBlocking {
        val task = ComparisonTask(this)
        val purchase = MutableStateFlow<Int?>(null)
        val delay = MutableStateFlow<Int?>(null)
        task.run(purchase) { 1 }.join()
        task.run(delay) { 2 }.join()
        task.invalidate(purchase)
        assertNull(purchase.value)
        assertEquals(2, delay.value)

        task.run(delay) { error("No paycheck") }.join()
        assertNull(delay.value)
        task.invalidate(purchase)
        assertEquals("No paycheck", task.error.value)
        task.invalidate(delay)
        assertNull(task.error.value)
    }

    @Test
    fun lateSuccessAndFailureCannotPublishAfterEditingOrRechecking() = runBlocking {
        val task = ComparisonTask(this)
        val result = MutableStateFlow<Int?>(null)
        for (fails in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val old = task.run(result) {
                started.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
                if (fails) error("Stale failure")
                1
            }
            try {
                withTimeout(5_000L) { started.await() }
                task.invalidate(result)
                assertNull(result.value)
                task.run(result) { 2 }.join()
            } finally {
                release.countDown()
            }
            old.join()
            assertEquals(2, result.value)
            assertNull(task.error.value)
        }
    }
}
