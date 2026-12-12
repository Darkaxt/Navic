package paige.navic.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Ticks [tick] every [interval] while [isPlaying] holds. Returns [running] when it is still active, so
 * a pause and resume inside one interval keeps a single loop instead of stacking a second one (#92).
 */
internal fun CoroutineScope.launchPlaybackProgressLoop(
	running: Job?,
	isPlaying: () -> Boolean,
	interval: Duration = 200.milliseconds,
	tick: () -> Unit
): Job = running?.takeIf { it.isActive } ?: launch {
	while (isPlaying()) {
		tick()
		delay(interval)
	}
}
