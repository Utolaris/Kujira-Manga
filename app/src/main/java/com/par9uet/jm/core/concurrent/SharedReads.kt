package com.par9uet.jm.core.concurrent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

// Synchronous SDK interceptors can stop waiting when the last subscriber leaves.
internal val sharedReadJob = ThreadLocal<Job>()

/** A caller owns one subscription, not the request. Never retain failures or abandoned work. */
internal class SharedReads<K, V>(
    private val ttlMillis: Long = 0,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val cacheable: (V) -> Boolean = { false },
) {
    private class Flight<V>(val task: Deferred<V>, var users: Int = 0)
    private data class Cached<V>(val time: Long, val value: V)
    private val running = mutableMapOf<K, Flight<V>>()
    private val cache = LinkedHashMap<K, Cached<V>>(16, 0.75f, true)

    suspend fun read(key: K, load: suspend () -> V): V {
        val context = currentCoroutineContext()
        context.ensureActive()
        val flight = synchronized(running) {
            cache[key]?.let {
                if (clock() - it.time < ttlMillis) return it.value
                cache.remove(key)
            }
            running.getOrPut(key) {
                // Preserve session bindings and dispatcher, but not the first subscriber's job.
                Flight(CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) {
                    withContext(sharedReadJob.asContextElement(coroutineContext.job)) { load() }
                })
            }.also { it.users++ }
        }
        try {
            val result = flight.task.await()
            if (ttlMillis > 0 && cacheable(result)) synchronized(running) {
                cache[key] = Cached(clock(), result)
                if (cache.size > 24) cache.remove(cache.keys.first())
            }
            return result
        } finally {
            val last = synchronized(running) {
                --flight.users == 0 && running.remove(key, flight)
            }
            if (last) flight.task.cancel()
        }
    }
}
