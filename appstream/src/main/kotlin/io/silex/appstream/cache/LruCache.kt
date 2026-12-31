package io.silex.appstream.cache

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class CacheStats(
    val size: Int,
    val capacity: Int,
    val hits: Long,
    val misses: Long,
    val evictions: Long,
) {
    val hitRate: Double
        get() {
            val total = hits + misses
            return if (total == 0L) 0.0 else hits.toDouble() / total.toDouble()
        }
}

/**
 * Thread-safe bounded LRU cache with zero external dependencies and full GraalVM Native Image compatibility.
 */
class LruCache<K, V>(
    val capacity: Int,
    private val maxBytes: Long = Long.MAX_VALUE,
    private val bytes: (V) -> Long = { 0L },
) {
    init {
        require(maxBytes >= 0)
        require(capacity >= 0) { "LRU cache capacity must be non-negative, got $capacity" }
    }

    private val lock = ReentrantLock()
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)
    private val evictions = AtomicLong(0)

    private val map = LinkedHashMap<K, V>(minOf(capacity, 64), 0.75f, true)
    private var usedBytes = 0L

    private fun insert(key: K, value: V) {
        val weight = bytes(value)
        require(weight >= 0)
        map.remove(key)?.let { usedBytes -= bytes(it) }
        if (weight > maxBytes) return
        while (map.size >= capacity || usedBytes > maxBytes - weight) {
            val eldest = map.entries.iterator()
            usedBytes -= bytes(eldest.next().value)
            eldest.remove()
            evictions.incrementAndGet()
        }
        map[key] = value
        usedBytes += weight
    }

    operator fun get(key: K): V? {
        if (capacity == 0) {
            misses.incrementAndGet()
            return null
        }
        return lock.withLock {
            val v = map[key]
            if (v != null) hits.incrementAndGet() else misses.incrementAndGet()
            v
        }
    }

    fun put(key: K, value: V) {
        if (capacity == 0) return
        lock.withLock { insert(key, value) }
    }

    fun getOrPut(key: K, loader: () -> V?): V? {
        if (capacity == 0) {
            misses.incrementAndGet()
            return loader()
        }
        lock.withLock {
            map[key]?.let {
                hits.incrementAndGet()
                return it
            }
        }
        misses.incrementAndGet()
        val loaded = loader() ?: return null
        lock.withLock {
            map[key]?.let { return it }
            insert(key, loaded)
            return loaded
        }
    }

    fun invalidate(key: K) {
        if (capacity == 0) return
        lock.withLock {
            map.remove(key)?.let { usedBytes -= bytes(it) }
        }
    }

    fun invalidateAll(keys: Collection<K>) {
        if (capacity == 0 || keys.isEmpty()) return
        lock.withLock {
            for (k in keys) map.remove(k)?.let { usedBytes -= bytes(it) }
        }
    }

    fun clear() {
        lock.withLock {
            map.clear()
            usedBytes = 0
        }
    }

    fun stats(): CacheStats = lock.withLock {
        CacheStats(
            size = map.size,
            capacity = capacity,
            hits = hits.get(),
            misses = misses.get(),
            evictions = evictions.get(),
        )
    }
}
