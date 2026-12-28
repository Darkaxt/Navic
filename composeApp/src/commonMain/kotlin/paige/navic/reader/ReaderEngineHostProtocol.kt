package paige.navic.reader

sealed interface ReaderEngineHostCommand {
	data class FoliateBridge(val command: ReaderBridgeCommand) : ReaderEngineHostCommand
	data class FoliateBridgeSequence(
		val commands: List<ReaderBridgeCommand>
	) : ReaderEngineHostCommand {
		init {
			require(commands.size > 1)
		}
	}
}

/**
 * A command with its number. The screen shows only the newest [ReaderEngineHostCommand], so two
 * commands within one frame would lose the first; the host finds it here and still sends it.
 */
data class ReaderEngineRecentCommand(val key: Long, val command: ReaderEngineHostCommand.FoliateBridge)

/** Appends a numbered command; the host reads the list every frame, so a short history is enough. */
internal fun List<ReaderEngineRecentCommand>.withRecent(
	key: Long,
	command: ReaderEngineHostCommand.FoliateBridge
): List<ReaderEngineRecentCommand> =
	(this + ReaderEngineRecentCommand(key, command)).takeLast(ReaderEngineRecentCommandLimit)

private const val ReaderEngineRecentCommandLimit = 64

sealed interface ReaderEngineHostEvent {
	data class FoliateBridge(val event: ReaderBridgeEvent) : ReaderEngineHostEvent
	data class SettingsPresentationCommitted(val snapshotKey: Int) : ReaderEngineHostEvent
}

sealed interface ReaderEngineRenderer {
	data object Empty : ReaderEngineRenderer

	data class FoliatePublication(
		val publicationUrl: String,
		val title: String,
		val kind: ReaderPublicationKind,
		val mediaOverlayEnabled: Boolean,
		val externalShellCover: Boolean,
		val suppressWebShellCover: Boolean = false,
		val nativeShellCoverTint: String? = null,
		val settings: ReaderSettings,
		val startLocator: ReaderLocator?,
		val rawTextProvenanceDescriptors: List<ReaderRawTextProvenanceDescriptor>,
		val command: ReaderEngineHostCommand?,
		val commandKey: Long,
		val recentCommands: List<ReaderEngineRecentCommand> = emptyList()
	) : ReaderEngineRenderer {
		companion object {
			fun from(viewState: ReaderEngineViewState.WebViewPublication): FoliatePublication =
				FoliatePublication(
					publicationUrl = viewState.publicationUrl,
					title = viewState.title,
					kind = viewState.kind,
					mediaOverlayEnabled = viewState.mediaOverlayEnabled,
					externalShellCover = viewState.externalShellCover,
					suppressWebShellCover = viewState.suppressWebShellCover,
					nativeShellCoverTint = viewState.nativeShellCoverTint,
					settings = viewState.settings,
					startLocator = viewState.startLocator,
					rawTextProvenanceDescriptors = viewState.rawTextProvenanceDescriptors,
					command = viewState.command,
					commandKey = viewState.commandKey,
					recentCommands = viewState.recentCommands
				)
		}
	}
}
