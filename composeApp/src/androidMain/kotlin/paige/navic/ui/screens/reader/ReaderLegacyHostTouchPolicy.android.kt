package paige.navic.ui.screens.reader

/** In the scrolling modes the page owns every touch; the shell cover still takes its swipes. */
internal fun readerLegacyHostInterceptsPointerOnDown(
	shellCoverVisible: Boolean,
	scrolledFlow: Boolean
): Boolean = !shellCoverVisible && !scrolledFlow

internal fun readerLegacyHostHandlesReadableSwipe(
	shellCoverVisible: Boolean,
	scrolledFlow: Boolean
): Boolean = shellCoverVisible || !scrolledFlow
