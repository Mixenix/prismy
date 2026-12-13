package io.prismy.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals

class CacheStatsTest {
    @Test
    fun `total bytes aggregates auto cache and pinned offline data`() {
        val stats = CacheStats(autoCacheBytes = 100, pinnedBytes = 250)

        assertEquals(350, stats.totalBytes)
    }
}
