package com.xlab.core.job

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessingQueueTest {
    @Test fun refusesAFourthJobAndAcceptsAgainWhenFree() {
        val q = ProcessingQueue(3); val gate = CountDownLatch(1); val done = CountDownLatch(3)
        repeat(3) { assertTrue(q.offer { gate.await(); done.countDown() }) }
        assertFalse(q.offer { })
        gate.countDown(); assertTrue(done.await(5, TimeUnit.SECONDS))
        val again = CountDownLatch(1)
        val until = System.nanoTime() + 5_000_000_000
        while (!q.offer { again.countDown() } && System.nanoTime() < until) Thread.sleep(5)
        assertTrue(again.await(5, TimeUnit.SECONDS))
    }

    @Test fun failureIsReportedAndDoesNotStopTheNextJob() {
        val errors = CopyOnWriteArrayList<Throwable>(); val order = CopyOnWriteArrayList<Int>(); val done = CountDownLatch(2)
        val q = ProcessingQueue(3, onError = { errors += it })
        q.offer { order += 1; done.countDown() }
        q.offer { throw OutOfMemoryError("full") }
        q.offer { order += 3; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(1, 3), order.toList()); assertEquals("full", errors.single().message)
    }
}
