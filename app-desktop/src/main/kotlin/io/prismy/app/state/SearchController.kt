package io.prismy.app.state

import io.prismy.core.music.SearchFilter
import io.prismy.core.music.SearchResult
import io.prismy.core.music.SearchSuggestion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val filter: SearchFilter = SearchFilter.ALL,
    val results: SearchResult? = null,
    val suggestions: List<SearchSuggestion> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Debounced search state holder. Pure of Compose and of the network implementation so the
 * 120 ms contract is provable with virtual time.
 */
class SearchController(
    private val scope: CoroutineScope,
    private val search: suspend (String, SearchFilter) -> SearchResult,
    private val suggest: suspend (String) -> List<SearchSuggestion> = { emptyList() },
    private val debounceMs: Long = 120,
) {
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(SearchFilter.ALL)
    private val mutableState = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = mutableState.asStateFlow()

    @OptIn(FlowPreview::class)
    private val searchJob = combine(query, filter) { q, f -> q to f }
        .debounce(debounceMs)
        .onEach { (q, f) -> runSearch(q, f) }
        .launchIn(scope)

    @OptIn(FlowPreview::class)
    private val suggestionsJob = query
        .debounce(debounceMs)
        .onEach { q ->
            if (q.isBlank()) {
                mutableState.value = mutableState.value.copy(suggestions = emptyList())
            } else {
                val values = runCatching { suggest(q) }.getOrDefault(emptyList())
                mutableState.value = mutableState.value.copy(suggestions = values)
            }
        }
        .launchIn(scope)

    fun setQuery(value: String) {
        query.value = value
        mutableState.value = mutableState.value.copy(query = value)
    }

    fun setFilter(value: SearchFilter) {
        filter.value = value
        mutableState.value = mutableState.value.copy(filter = value)
    }

    fun retry() {
        scope.launch { runSearch(query.value, filter.value) }
    }

    fun clear() {
        query.value = ""
        mutableState.value = SearchUiState()
    }

    fun close() {
        searchJob.cancel()
        suggestionsJob.cancel()
    }

    private suspend fun runSearch(q: String, f: SearchFilter) {
        if (q.isBlank()) {
            mutableState.value = mutableState.value.copy(results = null, loading = false, error = null)
            return
        }
        mutableState.value = mutableState.value.copy(loading = true, error = null)
        val outcome = runCatching { search(q, f) }
        mutableState.value = outcome.fold(
            onSuccess = { result ->
                mutableState.value.copy(results = result, loading = false, error = null)
            },
            onFailure = { failure ->
                mutableState.value.copy(
                    loading = false,
                    error = failure.message?.take(160) ?: failure::class.simpleName ?: "Search failed",
                )
            },
        )
    }
}
