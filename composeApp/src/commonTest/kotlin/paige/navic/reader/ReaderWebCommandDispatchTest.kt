package paige.navic.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderWebCommandDispatchTest {
	private val firstOpen = ReaderBridgeCommand.OpenPublication(
		url = "https://bindery.local/books/1.epub",
		foliateSessionId = ReaderUnboundFoliateSessionId,
		startLocator = ReaderLocator(cfi = "epubcfi(/6/2!/4/1:0)")
	)

	private val descriptor = ReaderRawTextProvenanceDescriptor(
		id = "wordsync-v1-spine-2",
		href = "chapter-2.xhtml",
		spineIndex = 2,
		sourceHash = "sha256:${"a".repeat(64)}",
		extractedTextHash = "sha256:${"b".repeat(64)}",
		byteLength = 12,
		tokenCount = 3
	)

	@Test
	fun rebuiltHostInstanceNeverReusesTheReplacedHostsSessionId() {
		// A rebuilt WebView host restarts its publication/runtime counters and Foliate restarts its
		// destination commit sequence; a reused session id would make the controller keep the replaced
		// host's higher commit identity and drop every new visible range.
		fun open(state: ReaderWebCommandDispatchState) = state.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		)
		val replaced = open(ReaderWebCommandDispatchState(hostInstance = 1L))
		val rebuilt = open(ReaderWebCommandDispatchState(hostInstance = 2L))
		assertEquals("foliate-h1-1-0", replaced.state.foliateSessionId)
		assertEquals("foliate-h2-1-0", rebuilt.state.foliateSessionId)
		assertEquals(
			"foliate-h2-1-0",
			(rebuilt.commands.single().command as ReaderBridgeCommand.OpenPublication).foliateSessionId
		)
		val reopened = rebuilt.state.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-2",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		)
		assertEquals("foliate-h2-2-0", reopened.state.foliateSessionId)
	}

	@Test
	fun runtimeSessionIsMonotonicAcrossRuntimeAndPublicationChanges() {
		val initial = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		)
		val initialOpen = initial.commands.single().command as ReaderBridgeCommand.OpenPublication
		assertEquals("foliate-1-0", initialOpen.foliateSessionId)
		assertEquals("foliate-1-0", initial.state.foliateSessionId)

		val recreated = initial.state.commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		)
		val recreatedOpen = recreated.commands.single().command as ReaderBridgeCommand.OpenPublication
		assertEquals("foliate-1-1", recreatedOpen.foliateSessionId)
		assertEquals("foliate-1-1", recreated.state.foliateSessionId)

		val reopened = recreated.state.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-2",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		)
		val reopenedCommand = reopened.commands.single().command as ReaderBridgeCommand.OpenPublication
		assertEquals("foliate-2-0", reopenedCommand.foliateSessionId)
		assertEquals("foliate-2-0", reopened.state.foliateSessionId)
	}

	@Test
	fun readerCommandsDispatchOnlyAfterEntrypointRuntimeIsReady() {
		val entrypoint = "file:///android_asset/reader/index.html"

		assertFalse(shouldDispatchReaderCommandsToWebRuntime(runtimeReady = false, currentUrl = entrypoint, entrypointUrl = entrypoint))
		assertFalse(shouldDispatchReaderCommandsToWebRuntime(runtimeReady = true, currentUrl = "about:blank", entrypointUrl = entrypoint))
		assertTrue(shouldDispatchReaderCommandsToWebRuntime(runtimeReady = true, currentUrl = entrypoint, entrypointUrl = entrypoint))
	}

	@Test
	fun firstReadyDispatchesOpenAndQueuesCurrentCommandBehindItsAcknowledgement() {
		val locator = ReaderBridgeCommand.GoToCfi("epubcfi(/6/4!/4/1:0)")

		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = locator,
			commandKey = 7L
		)

		assertEquals(listOf("reader-open-1"), first.commands.map { it.id })
		assertEquals(
			listOf(firstOpen.copy(foliateSessionId = "foliate-1-0")),
			first.commands.map { it.command }
		)
		assertEquals(
			listOf("reader-open-1", "reader-command-1-7"),
			first.state.pendingCommands.map { it.dispatch.id }
		)
		assertEquals(listOf(0, null), first.state.pendingCommands.map { it.lastDispatchedGeneration })
	}

	@Test
	fun rejectedSettingsHandoffUnblocksNavigationWithoutAcceptingAStaleRejection() {
		val commands = listOf(ReaderBridgeCommand.ApplySettings(ReaderSettings()), ReaderBridgeCommand.NextPage)
		fun pump(state: ReaderWebCommandDispatchState) = state.commandsForReadyReaderRuntime(
			runtimeGeneration = 2, publicationKey = "book-1", openCommand = firstOpen,
			commands = commands, commandKey = 2L
		)
		val open = pump(ReaderWebCommandDispatchState())
		val settings = pump(open.state.acknowledge(open.commands.single().id))
		val settingsId = settings.commands.single().id
		assertEquals(commands.first(), settings.commands.single().command)
		assertTrue(pump(settings.state.rejectSettingsHandoff(settingsId, 1)).commands.isEmpty())
		val next = pump(settings.state.rejectSettingsHandoff(settingsId, 2))
		assertEquals(ReaderBridgeCommand.NextPage, next.commands.single().command)
		assertEquals(1, next.state.pendingCommands.size)
	}

	@Test
	fun commandsReplacedWithinOneFrameAreStillSentInOrder() {
		fun drag(phase: ReaderPageDragPreviewPhase) = ReaderEngineCommand.PreviewPageDrag(0.0, 0.0, 100.0, 100.0, phase)
		var engine: ReaderEngine = FoliateEpubEngineAdapter().onCommand(
			ReaderEngineCommand.OpenPublication(
				ReaderEngineOpenRequest(
					publication = ReaderPublicationIdentity(bookId = "1", resourceHref = "1.epub"),
					url = firstOpen.url
				)
			)
		).engine
		var view = ReaderEngineViewState.Empty as ReaderEngineViewState
		fun send(command: ReaderEngineCommand) {
			val step = engine.onCommand(command)
			engine = step.engine
			view = step.viewState
		}
		var state = ReaderWebCommandDispatchState()
		val sent = mutableListOf<ReaderBridgeCommand>()
		// One pass of the host after a frame: it sees only the newest view state.
		fun frame() {
			val shown = view as ReaderEngineViewState.WebViewPublication
			repeat(12) {
				val step = state.commandsForReadyReaderRuntime(
					runtimeGeneration = 1, publicationKey = "book-1", openCommand = firstOpen,
					commands = listOfNotNull((shown.command as? ReaderEngineHostCommand.FoliateBridge)?.command),
					commandKey = shown.commandKey,
					recentCommands = shown.recentCommands.map { it.key to it.command.command }
				)
				state = step.commands.fold(step.state) { next, dispatch -> next.acknowledge(dispatch.id) }
				sent += step.commands.map { it.command }
			}
		}
		send(ReaderEngineCommand.ClearSearch)
		frame()
		sent.clear()

		// The Long strip choice and the drag reset of the switched-off page turn share a frame.
		send(ReaderEngineCommand.ApplySettings(ReaderSettings(fontSizePercent = 110)))
		send(ReaderEngineCommand.ApplySettings(ReaderSettings(flowMode = ReaderFlowScrolled)))
		send(ReaderEngineCommand.TurnPage(ReaderPageTurnDirection.Next))
		send(drag(ReaderPageDragPreviewPhase.Cancel))
		frame()
		frame()

		assertEquals(ReaderFlowScrolled, (view as ReaderEngineViewState.WebViewPublication).settings.flowMode, "A rebuilt page opens with it.")
		assertEquals(3, sent.size)
		assertEquals(ReaderFlowScrolled, (sent[0] as ReaderBridgeCommand.ApplySettings).settings.flowMode)
		assertEquals(ReaderBridgeCommand.NextPage, sent[1])
		assertTrue(sent[2] is ReaderBridgeCommand.PreviewPageDrag)
	}

	@Test
	fun duplicateReadyInSameGenerationDoesNotExecutePendingCommandsTwice() {
		val command = ReaderBridgeCommand.NextPage
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = command,
			commandKey = 1L
		)

		val duplicate = first.state.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = command,
			commandKey = 1L
		)

		assertEquals(emptyList(), duplicate.commands)
		assertEquals(first.state, duplicate.state)
		assertEquals(2, duplicate.state.pendingCommands.size)
	}

	@Test
	fun acknowledgementRemovesOnlyMatchingPendingCommandAndIsIdempotent() {
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.ClearOverlay,
			commandKey = 3L
		)

		val openAcknowledged = first.state.acknowledge("reader-open-1")
		assertEquals(listOf("reader-command-1-3"), openAcknowledged.pendingCommands.map { it.dispatch.id })
		assertEquals(openAcknowledged, openAcknowledged.acknowledge("reader-open-1"))
		assertEquals(openAcknowledged, openAcknowledged.acknowledge("unknown-command"))

		val commandStep = openAcknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.ClearOverlay,
			commandKey = 3L
		)
		assertEquals(listOf("reader-command-1-3"), commandStep.commands.map { it.id })
		val allAcknowledged = commandStep.state.acknowledge("reader-command-1-3")
		assertEquals(emptyList(), allAcknowledged.pendingCommands)
		assertEquals(3L, allAcknowledged.lastCommandKey)
	}

	@Test
	fun newerCommandAppendsAndDispatchesWithoutReopeningCurrentGeneration() {
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.NextPage,
			commandKey = 1L
		)
		val commandStep = first.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = ReaderBridgeCommand.NextPage,
				commandKey = 1L
			)
		val acknowledged = commandStep.state.acknowledge("reader-command-1-1")

		val next = acknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.PreviousPage,
			commandKey = 2L
		)

		assertEquals(listOf("reader-command-1-2"), next.commands.map { it.id })
		assertEquals(listOf(ReaderBridgeCommand.PreviousPage), next.commands.map { it.command })
	}

	@Test
	fun observedLocatorIsRetainedWithoutChangingPendingCommandState() {
		val active = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L
		).state
		val currentLocator = ReaderLocator(
			cfi = "epubcfi(/6/12!/4/1:0)",
			href = "chapter-5.xhtml",
			progress = 0.72
		)

		val observed = active.observeLocator(currentLocator)

		assertEquals(currentLocator, observed.lastKnownLocator)
		assertEquals(active.pendingCommands, observed.pendingCommands)
	}

	@Test
	fun rendererGenerationReopensAtLatestLocatorWithoutReplayingAcknowledgedCommand() {
		val latestLocator = ReaderBridgeCommand.GoToProgress(0.72)
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = latestLocator,
			commandKey = 8L
		)
		val firstCommand = first.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = latestLocator,
				commandKey = 8L
			)
		val observedLocator = ReaderLocator(
			cfi = "epubcfi(/6/12!/4/1:0)",
			href = "chapter-5.xhtml",
			progress = 0.72
		)
		val acknowledged = firstCommand.state
			.acknowledge("reader-command-1-8")
			.observeLocator(observedLocator)

		val replay = acknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = latestLocator,
			commandKey = 8L
		)

		assertEquals(listOf("reader-open-1"), replay.commands.map { it.id })
		assertEquals(
			observedLocator,
			(replay.commands.single().command as ReaderBridgeCommand.OpenPublication).startLocator
		)
		val openAcknowledged = replay.state.acknowledge("reader-open-1")
		val duplicateReady = openAcknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = latestLocator,
			commandKey = 8L
		)
		assertEquals(emptyList(), duplicateReady.commands)
	}

	@Test
	fun explicitProvenanceAttemptSuppressesDuplicateDurableInstall() {
		val step = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			commands = listOf(ReaderBridgeCommand.InstallRawTextProvenance(descriptor)),
			commandKey = 1L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)

		assertEquals(1, step.state.pendingCommands.count {
			it.dispatch.command is ReaderBridgeCommand.InstallRawTextProvenance
		})
		assertEquals(
			listOf("reader-open-1", "reader-command-1-1"),
			step.state.pendingCommands.map { it.dispatch.id }
		)
		val install = step.state.acknowledge("reader-open-1").commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			commands = listOf(ReaderBridgeCommand.InstallRawTextProvenance(descriptor)),
			commandKey = 1L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)
		assertEquals(
			listOf(ReaderBridgeCommand.InstallRawTextProvenance(descriptor)),
			install.commands.map { it.command }
		)
	}

	@Test
	fun acknowledgedForcedProvenanceReplaysDurablyAfterRuntimeRecreation() {
		val explicitInstall = ReaderBridgeCommand.InstallRawTextProvenance(descriptor)
		val initial = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			commands = listOf(explicitInstall),
			commandKey = 1L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)
		val install = initial.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				commands = listOf(explicitInstall),
				commandKey = 1L,
				rawTextProvenanceDescriptors = listOf(descriptor)
			)
		val acknowledged = install.state.acknowledge("reader-command-1-1")

		val recreated = acknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			commands = listOf(explicitInstall),
			commandKey = 1L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)

		assertEquals(listOf("reader-open-1"), recreated.commands.map { it.id })
		assertEquals(
			listOf("reader-open-1", "reader-provenance-1-2"),
			recreated.state.pendingCommands.map { it.dispatch.id }
		)
		assertEquals(1, recreated.state.pendingCommands.count {
			it.dispatch.command is ReaderBridgeCommand.InstallRawTextProvenance
		})
		val durableInstall = recreated.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 1,
				publicationKey = "book-1",
				openCommand = firstOpen,
				commands = listOf(explicitInstall),
				commandKey = 1L,
				rawTextProvenanceDescriptors = listOf(descriptor)
			)
		assertEquals(listOf("reader-provenance-1-2"), durableInstall.commands.map { it.id })
		assertEquals(listOf(explicitInstall), durableInstall.commands.map { it.command })
		assertTrue(durableInstall.state.pendingCommands.none {
			it.dispatch.id == "reader-command-1-1"
		})
	}

	@Test
	fun durableProvenanceQueuesBeforeACommandThatReplacedItsViewState() {
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.ClearOverlay,
			commandKey = 9L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)

		assertEquals(
			listOf("reader-open-1", "reader-provenance-1-1", "reader-command-1-9"),
			first.state.pendingCommands.map { it.dispatch.id }
		)
		val provenance = first.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = ReaderBridgeCommand.ClearOverlay,
				commandKey = 9L,
				rawTextProvenanceDescriptors = listOf(descriptor)
			)
		assertEquals(
			listOf(ReaderBridgeCommand.InstallRawTextProvenance(descriptor)),
			provenance.commands.map { it.command }
		)
	}

	@Test
	fun acknowledgedProvenanceReplaysAfterRuntimeRecreation() {
		val initial = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)
		val provenance = initial.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = null,
				commandKey = 0L,
				rawTextProvenanceDescriptors = listOf(descriptor)
			)
		val acknowledged = provenance.state.acknowledge(provenance.commands.single().id)

		val recreated = acknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)

		assertEquals(
			listOf("reader-open-1", "reader-provenance-1-2"),
			recreated.state.pendingCommands.map { it.dispatch.id }
		)
	}

	@Test
	fun replacementProvenanceWithSameIdQueuesANewVerifiedAttempt() {
		val initial = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L,
			rawTextProvenanceDescriptors = listOf(descriptor)
		)
		val provenance = initial.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 0,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = null,
				commandKey = 0L,
				rawTextProvenanceDescriptors = listOf(descriptor)
			)
		val acknowledged = provenance.state.acknowledge(provenance.commands.single().id)
		val replacement = descriptor.copy(extractedTextHash = "sha256:${"c".repeat(64)}")

		val replaced = acknowledged.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = null,
			commandKey = 0L,
			rawTextProvenanceDescriptors = listOf(replacement)
		)

		assertEquals(listOf("reader-provenance-1-2"), replaced.commands.map { it.id })
		assertEquals(
			listOf(ReaderBridgeCommand.InstallRawTextProvenance(replacement)),
			replaced.commands.map { it.command }
		)
	}

	@Test
	fun rendererGenerationDropsSupersededPendingCommandsAndReplaysLatestIntent() {
		val first = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.NextPage,
			commandKey = 1L
		)
		val newer = first.state.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.GoToProgress(0.64),
			commandKey = 2L
		)

		val observedLocator = ReaderLocator(cfi = "epubcfi(/6/10!/4/1:0)", progress = 0.6)
		val replay = newer.state.observeLocator(observedLocator).commandsForReadyReaderRuntime(
			runtimeGeneration = 1,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.GoToProgress(0.64),
			commandKey = 2L
		)

		assertEquals(listOf("reader-open-1"), replay.commands.map { it.id })
		assertEquals(
			observedLocator,
			(replay.commands.single().command as ReaderBridgeCommand.OpenPublication).startLocator
		)
		assertEquals(2, replay.state.pendingCommands.size)
		val replayLatest = replay.state
			.acknowledge("reader-open-1")
			.commandsForReadyReaderRuntime(
				runtimeGeneration = 1,
				publicationKey = "book-1",
				openCommand = firstOpen,
				command = ReaderBridgeCommand.GoToProgress(0.64),
				commandKey = 2L
			)
		assertEquals(listOf("reader-command-1-2"), replayLatest.commands.map { it.id })
		assertEquals(listOf(ReaderBridgeCommand.GoToProgress(0.64)), replayLatest.commands.map { it.command })
	}

	@Test
	fun publicationChangeReplacesLedgerAndOrdersNewOpenBeforeMatchingCommandKey() {
		val active = ReaderWebCommandDispatchState().commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-1",
			openCommand = firstOpen,
			command = ReaderBridgeCommand.ClearOverlay,
			commandKey = 4L
		).state
		val secondOpen = ReaderBridgeCommand.OpenPublication(
			url = "https://bindery.local/books/2.epub",
			foliateSessionId = ReaderUnboundFoliateSessionId,
			startLocator = ReaderLocator(progress = 0.3)
		)

		val reopened = active.commandsForReadyReaderRuntime(
			runtimeGeneration = 0,
			publicationKey = "book-2",
			openCommand = secondOpen,
			command = ReaderBridgeCommand.ClearOverlay,
			commandKey = 4L
		)

		assertEquals(listOf("reader-open-2"), reopened.commands.map { it.id })
		assertEquals(
			listOf(secondOpen.copy(foliateSessionId = "foliate-2-0")),
			reopened.commands.map { it.command }
		)
		assertEquals(
			listOf("reader-open-2", "reader-command-2-4"),
			reopened.state.pendingCommands.map { it.dispatch.id }
		)
		assertEquals("book-2", reopened.state.publicationKey)
		assertEquals(2L, reopened.state.publicationSequence)
	}
}
