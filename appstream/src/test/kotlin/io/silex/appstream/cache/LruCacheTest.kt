package io.silex.appstream.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LruCacheTest {
    @Test fun `byte eviction follows recency and avoids retaining oversized decodes`() {
        val cache = LruCache<String, String>(5, 8) { it.length.toLong() }
        cache.put("old", "11")
        cache.put("new", "222")
        assertEquals("11", cache["old"])
        cache.put("large", "333333")
        assertNull(cache["new"])
        assertEquals("11", cache["old"])
        cache.put("large", "44")
        cache.invalidate("old")
        cache.put("last", "555555")
        assertEquals("44", cache["large"])
        assertEquals("123456789", cache.getOrPut("extra") { "123456789" })
        assertNull(cache["extra"])
        assertEquals(1, cache.stats().evictions)
        cache.clear()
        cache.put("full", "12345678")
        assertEquals("12345678", cache["full"])
    }
}
