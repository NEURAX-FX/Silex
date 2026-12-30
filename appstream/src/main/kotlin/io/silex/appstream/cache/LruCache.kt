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
) {
    init {
        require(capacity >= 0) { "LRU cache capacity must be non-negative, got $capacity" }
    }

    private val lock = ReentrantLock()
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)
    private val evictions = AtomicLong(0)

    private val map = object : LinkedHashMap<K, V>(minOf(capacity, 64), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
            val evict = size > capacity
            if (evict) evictions.incrementAndGet()
            return evict
        }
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
        lock.withLock {
            map[key] = value
        }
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
            map.putIfAbsent(key, loaded) ?: loaded
            return map[key] ?: loaded
        }
    }

    fun invalidate(key: K) {
        if (capacity == 0) return
        lock.withLock {
            map.remove(key)
        }
    }

    fun invalidateAll(keys: Collection<K>) {
        if (capacity == 0 || keys.isEmpty()) return
        lock.withLock {
            for (k in keys) map.remove(k)
        }
    }

    fun clear() {
        lock.withLock {
            map.clear()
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
