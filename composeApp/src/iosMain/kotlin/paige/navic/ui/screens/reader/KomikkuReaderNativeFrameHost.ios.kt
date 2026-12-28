package paige.navic.ui.screens.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import paige.navic.reader.ReaderBookPreparationProgress
import paige.navic.reader.ReaderPreparationOrientation
import paige.navic.reader.ReaderPageDragPreviewPhase
import paige.navic.reader.ReaderPageOperationPolicy
import paige.navic.reader.ReaderPagePreparationState
import paige.navic.reader.ReaderPageCurlTurnPhase
import paige.navic.reader.ReaderPageTurnDirection
import paige.navic.reader.ReaderPageTurnSettlementAck
import paige.navic.reader.ReaderWhispersyncAnchorReceipt
import paige.navic.reader.ReaderWordSyncFlowClock
import paige.navic.reader.ReaderWhispersyncCueMapHoldOutcome
import paige.navic.reader.ReaderWhispersyncCueMapState
import paige.navic.reader.ReaderWhispersyncHighlightPaint

@Composable
actual fun KomikkuReaderNativeFrameHost(
	navigator: KomikkuReaderNavigator,
	navigationOverlayVisible: Boolean,
	chromeOverlayVisible: Boolean,
	shellCoverVisible: Boolean,
	shellCoverUrl: String?,
	shellCoverTitle: String,
	coverBackdropEnabled: Boolean,
	backCoverTint: String?,
	viewerKey: ReaderViewerKey,
	grayscaleEnabled: Boolean,
	invertedColors: Boolean,
	verticalPageDragPreview: Boolean,
	scrolledFlow: Boolean,
	pageTurnCanvasEnabled: Boolean,
	livingPlatesEnabled: Boolean,
	livingAdvancedEnabled: Boolean,
	pageTurnReadingDirection: String?,
	pageTurnBitmapQuality: String?,
	pageCacheScope: String?,
	pageCacheLayouts: String?,
	pageTurnSnapshotKey: Int,
	pageTurnLayoutKey: Int,
	pageTurnContentReadyKey: String?,
	pageTurnPaginationStatus: String?,
	pageTurnVisualPageIndex: Int?,
	pageTurnVisualLocationReason: String?,
	pageTurnFoliateSessionId: String?,
	pageTurnSettlementAck: ReaderPageTurnSettlementAck?,
	whispersyncOverlayActive: Boolean,
	whispersyncAnchorReceipt: ReaderWhispersyncAnchorReceipt?,
	whispersyncFlowClock: ReaderWordSyncFlowClock?,
	whispersyncHighlight: ReaderWhispersyncHighlightPaint,
	whispersyncCueMapState: ReaderWhispersyncCueMapState,
	onWhispersyncCueMapHoldOutcome: (Int, ReaderWhispersyncCueMapHoldOutcome) -> Unit,
	onWhispersyncCueMapSeekRequested: (Int) -> Unit,
	pagePreparationCoverVisible: Boolean,
	pageOperationPolicy: ReaderPageOperationPolicy,
	pagePreparationRetryKey: Int,
	onPagePreparationStateChange: (ReaderPagePreparationState) -> Unit,
	bookPreparationActive: Boolean,
	bookPreparationRetryKey: Int,
	bookPreparationAlternate: ReaderPreparationOrientation?,
	onBookPreparationProgress: (ReaderBookPreparationProgress) -> Unit,
	onStartupShellPrepared: () -> Unit,
	onViewerAction: (KomikkuNavigationRegion) -> Unit,
	onPageTurnBoundary: (ReaderPageTurnDirection) -> Unit,
	onPageCurlTurnPhase: (ReaderPageCurlTurnPhase) -> Unit,
	onReadableDragPreview: (deltaX: Float, deltaY: Float, viewWidth: Int, viewHeight: Int, phase: ReaderPageDragPreviewPhase) -> Unit,
	onContentLongPress: (x: Float, y: Float, width: Int, height: Int) -> Unit,
	modifier: Modifier,
	viewerContent: @Composable () -> Unit,
	composeOverlay: @Composable () -> Unit
) {
	Box(modifier = modifier) {
		viewerContent()
		composeOverlay()
	}
}
