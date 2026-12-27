package com.xlab.core

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Splits 0 until [total] into chunks of [step] and runs them on every core. */
fun parallelChunks(total: Int, step: Int, work: (from: Int, until: Int) -> Unit) {
    val next = AtomicInteger(0)
    val failure = AtomicReference<Throwable>()
    val body = Runnable {
        try {
            while (failure.get() == null) {
                val from = next.getAndAdd(step)
                if (from >= total) break
                work(from, minOf(from + step, total))
            }
        } catch (e: Throwable) {
            failure.compareAndSet(null, e)
        }
    }
    val chunks = (total + step - 1) / step
    val workers = minOf(Runtime.getRuntime().availableProcessors().coerceIn(1, 8), maxOf(1, chunks))
    val helpers = List(workers - 1) { Thread(body, "xlab-$it").apply { start() } }
    body.run()
    helpers.forEach { it.join() }
    failure.get()?.let { throw it }
}
