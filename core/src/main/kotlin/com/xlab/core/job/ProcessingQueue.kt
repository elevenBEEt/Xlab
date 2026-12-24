package com.xlab.core.job

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Runs photo jobs one at a time, in order, and refuses new ones when [maxPending] are waiting. */
class ProcessingQueue(
    private val maxPending: Int = 3,
    private val onError: (Throwable) -> Unit = {},
    private val onChange: (Int) -> Unit = {},
) {
    private val pending = AtomicInteger(0)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "photo-queue") }

    fun offer(job: () -> Unit): Boolean {
        while (true) {
            val now = pending.get()
            if (now >= maxPending) return false
            if (pending.compareAndSet(now, now + 1)) break
        }
        onChange(pending.get())
        worker.execute {
            try {
                job()
            } catch (e: Throwable) { // running out of memory must not end the queue either
                onError(e)
            } finally {
                onChange(pending.decrementAndGet())
            }
        }
        return true
    }
}
