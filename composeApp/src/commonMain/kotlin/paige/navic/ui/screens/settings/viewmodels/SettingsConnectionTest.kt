package paige.navic.ui.screens.settings.viewmodels

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owned by the settings screen's main dispatcher, including result publication. */
internal class SettingsConnectionTest<T>(private val scope: CoroutineScope) {
	private var job: Job? = null
	private val _result = MutableStateFlow<T?>(null)
	val result = _result.asStateFlow()
	private val _running = MutableStateFlow(false)
	val running = _running.asStateFlow()

	fun start(probe: suspend () -> T) {
		if (_running.value) return
		_running.value = true
		job = scope.launch {
			try {
				val response = probe()
				ensureActive()
				_result.value = response
			} finally {
				if (isActive) _running.value = false
			}
		}
	}

	fun clear() {
		job?.cancel()
		job = null
		_running.value = false
		_result.value = null
	}
}
