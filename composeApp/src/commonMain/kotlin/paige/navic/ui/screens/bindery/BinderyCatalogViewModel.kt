package paige.navic.ui.screens.bindery

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import paige.navic.domain.repositories.BinderyCatalog
import paige.navic.domain.repositories.BinderyLink
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.ui.core.UiState

internal enum class BinderyNextPage { NONE, READY, LOADING, RETRY }

class BinderyCatalogViewModel internal constructor(
	private val path: String,
	private val repository: BinderyRepository,
	private val catalogDispatcher: CoroutineDispatcher
) : ViewModel() {
	constructor(path: String, repository: BinderyRepository) : this(path, repository, Dispatchers.IO)

	private val _catalogState = MutableStateFlow<UiState<BinderyCatalog>>(UiState.Loading())
	val catalogState = _catalogState.asStateFlow()

	val gridState = LazyGridState()
	private var catalogJob: Job? = null
	private var nextPageJob: Job? = null
	private var relatedCatalogJob: Job? = null
	private var nextPagePath: String? = null
	private val _nextPage = MutableStateFlow(BinderyNextPage.NONE)
	internal val nextPage = _nextPage.asStateFlow()
	private val _relatedCollectionsState = MutableStateFlow<UiState<BinderyCatalog>>(UiState.Success(BinderyCatalog(title = "")))
	val relatedCollectionsState = _relatedCollectionsState.asStateFlow()
	private val _actionError = MutableStateFlow<Throwable?>(null)
	val actionError = _actionError.asStateFlow()
	private val _actionInFlight = MutableStateFlow<Set<String>>(emptySet())
	val actionInFlight = _actionInFlight.asStateFlow()
	private val collectionArtworkResolver = BinderyCollectionArtworkResolver(repository, viewModelScope)
	val collectionArtworkByPath = collectionArtworkResolver.artworkByPath

	fun refreshCatalog(
		fullRefresh: Boolean,
		languageFilter: String? = null,
		queryMode: BinderyAvailabilityQueryMode = BinderyAvailabilityQueryMode.List
	) {
		catalogJob?.cancel()
		nextPageJob?.cancel()
		_nextPage.value = BinderyNextPage.NONE
		if (fullRefresh) {
			collectionArtworkResolver.clear()
		}
		catalogJob = viewModelScope.launch(catalogDispatcher) {
			val requestedPath = binderyAvailabilityFilteredCatalogPath(
				path = binderyInitialCatalogPath(path),
				languageFilter = languageFilter,
				mode = queryMode
			)
			val currentData = _catalogState.value.data
			val cachedData = if (!fullRefresh && currentData == null) {
				repository.getCachedCatalog(requestedPath).getOrNull()
			} else {
				null
			}
			ensureActive()
			if (cachedData != null) {
				_catalogState.value = UiState.Success(cachedData)
				setNextPage(cachedData.nextPagePath())
			}
			val visibleData = cachedData ?: currentData
			if (fullRefresh || visibleData == null) {
				_catalogState.value = UiState.Loading(visibleData)
			}
			val result = repository.getCatalog(requestedPath, forceRefresh = fullRefresh)
			ensureActive()
			result.fold(
				onSuccess = { catalog ->
					val state = _catalogState.value
					if (state !is UiState.Success || state.data != catalog) {
						_catalogState.value = UiState.Success(catalog)
					}
					setNextPage(catalog.nextPagePath())
				},
				onFailure = { error ->
					_catalogState.value = UiState.Error(
						error = error as? Exception ?: Exception(error),
						data = visibleData
					)
					setNextPage(visibleData?.nextPagePath())
				}
			)
		}
	}

	fun clearCatalog() {
		catalogJob?.cancel()
		catalogJob = null
		nextPageJob?.cancel()
		nextPageJob = null
		relatedCatalogJob?.cancel()
		relatedCatalogJob = null
		setNextPage(null)
		_relatedCollectionsState.value = UiState.Success(BinderyCatalog(title = ""))
		collectionArtworkResolver.clear()
		_catalogState.value = UiState.Success(BinderyCatalog(title = ""))
	}

	private fun setNextPage(path: String?) {
		nextPagePath = path
		_nextPage.value = if (path == null) BinderyNextPage.NONE else BinderyNextPage.READY
	}

	fun loadNextPage() {
		if (_nextPage.value !in setOf(BinderyNextPage.READY, BinderyNextPage.RETRY)) return
		val requestedPath = nextPagePath ?: return
		_nextPage.value = BinderyNextPage.LOADING
		nextPageJob = viewModelScope.launch(catalogDispatcher) {
			val currentData = _catalogState.value.data
			val result = repository.getCatalog(requestedPath)
			ensureActive()
			result.fold(
				onSuccess = { page ->
					val merged = (currentData ?: BinderyCatalog(title = page.title)).appendCatalogPage(page)
					_catalogState.value = UiState.Success(merged)
					setNextPage(merged.nextPagePath())
				},
				onFailure = { error ->
					_catalogState.value = UiState.Error(
						error = error as? Exception ?: Exception(error),
						data = currentData
					)
					_nextPage.value = BinderyNextPage.RETRY
				}
			)
		}
	}

	fun resolveCollectionArtwork(card: BinderyCatalogCard.Link) {
		collectionArtworkResolver.resolve(card)
	}

	fun refreshRelatedCollections(
		path: String?,
		fullRefresh: Boolean,
		languageFilter: String? = null
	) {
		val requestedPath = path?.trim()?.takeIf { it.isNotEmpty() }
		if (requestedPath == null) {
			relatedCatalogJob?.cancel()
			relatedCatalogJob = null
			_relatedCollectionsState.value = UiState.Success(BinderyCatalog(title = ""))
			return
		}
		relatedCatalogJob?.cancel()
		relatedCatalogJob = viewModelScope.launch(Dispatchers.IO) {
			val filteredPath = binderyAvailabilityFilteredCatalogPath(
				path = requestedPath,
				languageFilter = languageFilter,
				mode = BinderyAvailabilityQueryMode.Detail
			)
			val currentData = _relatedCollectionsState.value.data
			val needsInitialData = currentData == null || currentData.navigation.isEmpty()
			val cachedData = if (!fullRefresh && needsInitialData) {
				repository.getCachedCatalog(filteredPath).getOrNull()
			} else {
				null
			}
			if (cachedData != null) {
				_relatedCollectionsState.value = UiState.Success(cachedData)
			}
			val visibleData = cachedData ?: currentData
			if (fullRefresh || visibleData == null || visibleData.navigation.isEmpty()) {
				_relatedCollectionsState.value = UiState.Loading(visibleData)
			}
			repository.getCatalog(filteredPath, forceRefresh = fullRefresh).fold(
				onSuccess = { catalog ->
					val state = _relatedCollectionsState.value
					if (state !is UiState.Success || state.data != catalog) {
						_relatedCollectionsState.value = UiState.Success(catalog)
					}
				},
				onFailure = { error ->
					_relatedCollectionsState.value = UiState.Error(
						error = error as? Exception ?: Exception(error),
						data = visibleData
					)
				}
			)
		}
	}

	fun clearError() {
		_catalogState.value = _catalogState.value.data?.let { UiState.Success(it) }
			?: UiState.Loading()
		_relatedCollectionsState.value = _relatedCollectionsState.value.data?.let { UiState.Success(it) }
			?: UiState.Success(BinderyCatalog(title = ""))
	}

	fun performAction(
		link: BinderyLink,
		languageFilter: String? = null,
		queryMode: BinderyAvailabilityQueryMode = BinderyAvailabilityQueryMode.List,
		relatedCollectionsPath: String? = null
	) {
		val actionPath = link.href.trim().takeIf { it.isNotEmpty() } ?: return
		if (actionPath in _actionInFlight.value) return
		viewModelScope.launch(Dispatchers.IO) {
			_actionInFlight.value = _actionInFlight.value + actionPath
			repository.performAction(actionPath).fold(
				onSuccess = {
					_actionInFlight.value = _actionInFlight.value - actionPath
					refreshCatalog(
						fullRefresh = true,
						languageFilter = languageFilter,
						queryMode = queryMode
					)
					refreshRelatedCollections(
						path = relatedCollectionsPath,
						fullRefresh = true,
						languageFilter = languageFilter
					)
				},
				onFailure = { error ->
					_actionInFlight.value = _actionInFlight.value - actionPath
					_actionError.value = error
				}
			)
		}
	}

	fun clearActionError() {
		_actionError.value = null
	}
}
