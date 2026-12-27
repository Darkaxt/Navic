package paige.navic.ui.screens.settings.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import paige.navic.domain.repositories.BinderyConnectionResult
import paige.navic.domain.repositories.BinderyRepository
import paige.navic.domain.repositories.BinderyServiceStatus
import paige.navic.ui.core.UiState

class SettingsBinderyViewModel(
	private val repository: BinderyRepository
) : ViewModel() {
	private val connection = SettingsConnectionTest<BinderyConnectionResult>(viewModelScope)
	val connectionResult = connection.result
	val isTestingConnection = connection.running

	private val _serviceStatus = MutableStateFlow<UiState<BinderyServiceStatus?>>(UiState.Success(null))
	val serviceStatus = _serviceStatus.asStateFlow()

	fun clearConnectionResult() = connection.clear()

	fun clearServiceStatus() {
		_serviceStatus.value = UiState.Success(null)
	}

	fun testConnection() = connection.start(repository::testConnection)

	fun refreshServiceStatus() {
		if (_serviceStatus.value is UiState.Loading) return
		viewModelScope.launch(Dispatchers.IO) {
			_serviceStatus.value = UiState.Loading(_serviceStatus.value.data)
			val result = repository.getServiceStatus()
			_serviceStatus.value = result.fold(
				onSuccess = { UiState.Success(it) },
				onFailure = { UiState.Error(Exception(it), _serviceStatus.value.data) }
			)
		}
	}
}
