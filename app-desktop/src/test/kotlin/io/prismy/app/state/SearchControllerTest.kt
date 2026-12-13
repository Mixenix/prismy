package io.prismy.app.state

import io.prismy.core.music.SearchFilter
import io.prismy.core.music.SearchResult
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchControllerTest {
    @Test
    fun `debounces searches for 120 ms`() = runTest {
        val calls = mutableListOf<Pair<String, SearchFilter>>()
        val controller = SearchController(
            scope = backgroundScope,
            search = { query, filter ->
                calls += query to filter
                SearchResult(query, filter)
            },
        )

        controller.setQuery("adele")
        advanceTimeBy(119)
        runCurrent()
        assertTrue(calls.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("adele" to SearchFilter.ALL), calls)
        controller.close()
    }

    @Test
    fun `a new keystroke cancels the pending search`() = runTest {
        val calls = mutableListOf<String>()
        val controller = SearchController(
            scope = backgroundScope,
            search = { query, filter -> calls += query; SearchResult(query, filter) },
        )

        controller.setQuery("a")
        advanceTimeBy(80)
        controller.setQuery("ab")
        advanceTimeBy(119)
        runCurrent()
        assertTrue(calls.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("ab"), calls)
        controller.close()
    }

    @Test
    fun `filter changes search again immediately after debounce`() = runTest {
        val filters = mutableListOf<SearchFilter>()
        val controller = SearchController(
            scope = backgroundScope,
            search = { query, filter -> filters += filter; SearchResult(query, filter) },
        )
        controller.setQuery("rock")
        advanceTimeBy(120)
        runCurrent()
        controller.setFilter(SearchFilter.ALBUMS)
        advanceTimeBy(120)
        runCurrent()

        assertEquals(listOf(SearchFilter.ALL, SearchFilter.ALBUMS), filters)
        assertEquals(SearchFilter.ALBUMS, controller.state.value.filter)
        controller.close()
    }

    @Test
    fun `blank query clears results without calling the network`() = runTest {
        var calls = 0
        val controller = SearchController(
            scope = backgroundScope,
            search = { query, filter -> calls++; SearchResult(query, filter) },
        )
        controller.setQuery("")
        advanceTimeBy(200)
        runCurrent()

        assertEquals(0, calls)
        assertNull(controller.state.value.results)
        assertFalse(controller.state.value.loading)
        controller.close()
    }
}
