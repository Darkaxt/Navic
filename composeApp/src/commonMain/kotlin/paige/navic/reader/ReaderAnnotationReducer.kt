package paige.navic.reader

enum class ReaderAnnotationInteractionKind {
	Clicked,
	Drawn
}

data class ReaderAnnotationInteraction(
	val kind: ReaderAnnotationInteractionKind,
	val value: String? = null,
	val index: Int? = null,
	val rangeCfi: String? = null
)

data class ReaderAnnotationPopupState(
	val value: String? = null,
	val index: Int? = null,
	val rangeCfi: String? = null,
	val text: String? = null,
	val note: String? = null,
	val color: String? = null,
	/** The saved mark that was tapped, which can be deleted. */
	val annotationId: String? = null
) {
	val visible: Boolean
		get() = !value.isNullOrBlank() ||
			index != null ||
			!rangeCfi.isNullOrBlank() ||
			!text.isNullOrBlank() ||
			!note.isNullOrBlank()
}

internal object ReaderAnnotationReducer {
	fun onClicked(
		controller: ReaderController,
		event: ReaderEngineEvent.AnnotationClicked
	): ReaderControllerStep {
		val state = controller.state
		val value = event.value?.trim()?.takeIf { it.isNotEmpty() }
		val rangeCfi = event.rangeCfi?.trim()?.takeIf { it.isNotEmpty() }
		val savedAnnotation = state.savedAnnotationForClick(value = value, rangeCfi = rangeCfi)
		val popup = ReaderAnnotationPopupState(
			value = value,
			index = event.index,
			rangeCfi = rangeCfi,
			text = savedAnnotation?.text?.trim()?.takeIf { it.isNotEmpty() },
			note = savedAnnotation?.note?.trim()?.takeIf { it.isNotEmpty() },
			color = savedAnnotation?.color?.trim()?.takeIf { it.isNotEmpty() },
			annotationId = savedAnnotation?.id
		).takeIf { it.visible }
		return ReaderControllerStep(
			controller.copy(
				state = state.copy(
					lastAnnotationInteraction = ReaderAnnotationInteraction(
						kind = ReaderAnnotationInteractionKind.Clicked,
						value = event.value,
						index = event.index,
						rangeCfi = event.rangeCfi
					),
					annotationPopup = popup
				)
			)
		)
	}

	fun onDrawn(
		controller: ReaderController,
		event: ReaderEngineEvent.AnnotationDrawn
	): ReaderControllerStep = ReaderControllerStep(
		controller.copy(
			state = controller.state.copy(
				lastAnnotationInteraction = ReaderAnnotationInteraction(
					kind = ReaderAnnotationInteractionKind.Drawn,
					value = event.value,
					index = event.index,
					rangeCfi = event.rangeCfi
				)
			)
		)
	)

	fun dismissPopup(controller: ReaderController): ReaderControllerStep =
		ReaderControllerStep(
			controller.copy(state = controller.state.copy(annotationPopup = null))
		)

	/**
	 * Sends the open edition's saved marks to the renderer after every publication-ready event,
	 * including reopen, edition switch and renderer rebuild after WebView process loss.
	 */
	fun onPublicationReady(controller: ReaderController): ReaderControllerStep {
		val readyController = controller.copy(state = controller.state.copy(publicationReady = true))
		val publication = readyController.state.publication ?: return ReaderControllerStep(readyController)
		val marks = readyController.state.annotations.annotationsForEdition(
			publication.bookId,
			publication.markEdition
		)
		return ReaderControllerStep(
			controller = readyController,
			engineCommands = if (marks.isEmpty()) {
				emptyList()
			} else {
				listOf(ReaderEngineCommand.ApplyAnnotations(marks))
			}
		)
	}

	/** Deletes one saved mark; the page then shows the marks of the open edition that are left. */
	fun remove(controller: ReaderController, annotationId: String): ReaderControllerStep {
		val state = controller.state
		val publication = state.publication ?: return ReaderControllerStep(controller)
		val remaining = state.annotations.removeAnnotation(annotationId)
		if (remaining == state.annotations) return ReaderControllerStep(controller)
		return ReaderControllerStep(
			controller = controller.copy(state = state.copy(annotations = remaining, annotationPopup = null)),
			engineCommands = listOf(
				ReaderEngineCommand.ApplyAnnotations(
					remaining.annotationsForEdition(publication.bookId, publication.markEdition)
				)
			)
		)
	}

	private fun ReaderControllerState.savedAnnotationForClick(
		value: String?,
		rangeCfi: String?
	): ReaderAnnotation? {
		val bookId = publication?.bookId
		val edition = publication?.markEdition
		val clicked = annotations.annotations.filter { annotation ->
			(bookId == null || annotation.bookId == bookId) &&
				(annotation.cfi == value || annotation.cfi == rangeCfi) &&
				readerMarkBelongsToEdition(annotation.edition, edition)
		}
		return clicked.firstOrNull { it.edition == edition } ?: clicked.firstOrNull()
	}
}
