package paige.navic.domain.models

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MusicScrobbleMinimumLengthTest {
	@Test
	fun theMinimumLengthRejectsAShortTrackAndIncludesTheExactBoundary() {
		assertFalse(meetsScrobbleMinimumLength(15_000L, 30f))
		assertFalse(meetsScrobbleMinimumLength(29_999L, 30f))
		assertTrue(meetsScrobbleMinimumLength(30_000L, 30f))
	}
}
