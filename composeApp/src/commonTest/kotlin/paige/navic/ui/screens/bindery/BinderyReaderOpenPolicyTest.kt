package paige.navic.ui.screens.bindery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import paige.navic.domain.repositories.BinderyReadingProgress
import paige.navic.domain.repositories.BinderyReadingProgressKind
import paige.navic.reader.ReaderPublicationFormat

class BinderyReaderOpenPolicyTest {
	private val english = edition(id = "/opds/books/7/resources/ebook-1", title = "Unwin Hyman", language = "eng")
	private val englishOther = edition(id = "/opds/books/7/resources/ebook-2", title = "HarperCollins", language = "eng")
	private val spanish = edition(id = "/opds/books/7/resources/ebook-3", title = "Minotauro", language = "spa")
	private val editions = listOf(english, englishOther, spanish)

	@Test
	fun languagesAreDistinctAndSorted() {
		assertEquals(listOf("eng", "spa"), binderyEditionLanguages(editions))
		assertEquals(listOf("eng"), binderyEditionLanguages(listOf(english, englishOther)))
	}

	@Test
	fun switchingLanguagePrefersTheMostRecentlyReadEdition() {
		val progresses = listOf(progress(englishOther.id, 0.4, updatedAt = 20L), progress(english.id, 0.1, updatedAt = 10L))
		assertEquals(englishOther, binderyEditionForLanguage(editions, "eng", spanish, progresses))
		assertEquals(english, binderyEditionForLanguage(editions, "eng", english, progresses))
		assertEquals(spanish, binderyEditionForLanguage(editions, "spa", english, progresses))
		assertEquals(english, binderyEditionForLanguage(editions, "fra", english, progresses))
	}

	@Test
	fun audioMatchesFilterByKnownLanguageOnly() {
		val en = match("Andy Serkis", "eng")
		val es = match("Narrador", "spa")
		assertEquals(listOf("eng", "spa"), binderyMatchLanguages(listOf(en, es)))
		assertEquals(listOf(es), binderyMatchesForLanguage(listOf(en, es), "spa"))
		assertEquals(listOf(en, es), binderyMatchesForLanguage(listOf(en, es), null))
		assertEquals(listOf(en, es), binderyMatchesForLanguage(listOf(en, es), "deu"))
	}

	@Test
	fun suggestsImportingFromAMoreRecentlyReadEdition() {
		val progresses = listOf(progress(english.id, 0.42, updatedAt = 20L))
		val suggestion = binderyProgressImportSuggestion(spanish, editions, progresses)!!
		assertEquals(0.42, suggestion.fraction)
		assertEquals("Unwin Hyman · English", suggestion.sourceTitle)
		assertTrue(suggestion.selectedByDefault)
	}

	@Test
	fun ownMoreRecentProgressSuppressesTheSuggestionAndOlderOwnProgressKeepsItOptIn() {
		val newerOwn = listOf(progress(english.id, 0.42, updatedAt = 20L), progress(spanish.id, 0.1, updatedAt = 30L))
		assertNull(binderyProgressImportSuggestion(spanish, editions, newerOwn))
		val olderOwn = listOf(progress(english.id, 0.42, updatedAt = 40L), progress(spanish.id, 0.1, updatedAt = 30L))
		assertFalse(binderyProgressImportSuggestion(spanish, editions, olderOwn)!!.selectedByDefault)
		val samePlace = listOf(progress(english.id, 0.42, updatedAt = 40L), progress(spanish.id, 0.421, updatedAt = 30L))
		assertNull(binderyProgressImportSuggestion(spanish, editions, samePlace))
		assertNull(binderyProgressImportSuggestion(english, editions, listOf(progress(english.id, 0.42, updatedAt = 40L))))
	}

	@Test
	fun languageChoicesRoundTripPerBook() {
		val json = binderyBookLanguageChoicesJsonWithUpdate("", "7", BinderyBookLanguageChoice(ebook = "spa", audio = "eng"))
		val both = binderyBookLanguageChoicesJsonWithUpdate(json, "8", BinderyBookLanguageChoice(ebook = "eng", audiobook = false))
		assertEquals(BinderyBookLanguageChoice(ebook = "spa", audio = "eng"), binderyBookLanguageChoice(both, "7"))
		assertEquals(BinderyBookLanguageChoice(ebook = "eng", audiobook = false), binderyBookLanguageChoice(both, "8"))
		assertEquals(BinderyBookLanguageChoice(), binderyBookLanguageChoice(both, "9"))
		assertEquals(BinderyBookLanguageChoice(), binderyBookLanguageChoice("not json", "7"))
	}

	@Test
	fun languageFilterAcceptsSeveralLanguagesOrAll() {
		assertEquals("eng,spa", normalizedBinderyLanguageFilter(" ENG, spa ,eng"))
		assertNull(normalizedBinderyLanguageFilter("eng,all"))
		assertNull(normalizedBinderyLanguageFilter(""))
		assertEquals(setOf("eng", "spa"), binderyLanguageFilterCodes("eng,spa"))
		assertEquals(emptySet(), binderyLanguageFilterCodes("all"))
	}

	@Test
	fun togglingLanguagesKeepsDisplayOrderAndFallsBackToAll() {
		assertEquals("eng,spa", binderyLanguageFilterToggled("eng", "spa"))
		assertEquals("eng,spa", binderyLanguageFilterToggled("spa", "eng"))
		assertEquals("spa", binderyLanguageFilterToggled("eng,spa", "eng"))
		assertEquals("all", binderyLanguageFilterToggled("eng", "eng"))
		assertEquals("fra", binderyLanguageFilterToggled("all", "fra"))
	}

	@Test
	fun languagesHaveFlags() {
		assertEquals("\uD83C\uDDEA\uD83C\uDDF8 Espa\u00f1ol", binderyLanguageFlagLabel("spa"))
		assertEquals("\uD83C\uDDEC\uD83C\uDDE7", binderyLanguageFlag("eng"))
		assertEquals("\uD83C\uDFF3\uFE0F", binderyLanguageFlag("xyz"))
	}

	@Test
	fun editionsInOneLanguageListTheMostRecentlyReadFirst() {
		val progresses = listOf(progress(englishOther.id, 0.4, updatedAt = 20L))
		assertEquals(listOf(englishOther, english), binderyEditionsInLanguage(editions, "eng", progresses))
		assertEquals(listOf(spanish), binderyEditionsInLanguage(editions, "spa", progresses))
		assertEquals("Minotauro \u00b7 EPUB", binderyEditionLabel(spanish))
	}

	@Test
	fun editionLabelsArePublisherAndFormatNotTheFileName() {
		assertEquals("HarperCollins", "HarperCollins e-books - Sold by HarperCollins Publishers".compactPublisherName())
		assertEquals("Houghton Mifflin Harcourt", "Houghton Mifflin Harcourt".compactPublisherName())
		assertEquals("Del Rey", "Del Rey, Inc.".compactPublisherName())
		assertEquals(
			"Illustrated Edition by Alan Lee",
			"01 - The Hobbit The Hobbit (illustrated Edition by Alan Lee)".editionNoteLabel()
		)
		assertNull("The Hobbit (z-lib.org)".editionNoteLabel())
		assertNull("The Hobbit".editionNoteLabel())
		val named = english.copy(title = "01 - The Hobbit The Hobbit (illustrated)", editionName = "HarperCollins")
		assertEquals("HarperCollins · EPUB", binderyEditionLabel(named))
		assertEquals("EPUB", binderyEditionLabel(named.copy(editionName = "EPUB")))
	}

	@Test
	fun repeatedEditionLabelsAreToldApart() {
		val a = english.copy(id = "a", editionName = "HarperCollins", pageCount = 310)
		val b = english.copy(id = "b", editionName = "HarperCollins", pageCount = 366)
		val c = english.copy(id = "c", editionName = "HarperCollins", pageCount = 366)
		val d = english.copy(id = "d", editionName = "Mariner")
		assertEquals(
			listOf("HarperCollins · EPUB · 310 p", "HarperCollins · EPUB #1", "HarperCollins · EPUB #2", "Mariner · EPUB"),
			binderyEditionLabels(listOf(a, b, c, d))
		)
	}

	@Test
	fun launcherOffersIdentifiedEditionsAndDropsAnonymousAndDuplicatePdfs() {
		fun file(id: String, name: String?, format: ReaderPublicationFormat, language: String = "eng") =
			edition("/opds/books/7/resources/$id", name ?: format.name, language).copy(
				format = format,
				editionName = name ?: format.name.uppercase(),
				editionIdentified = name != null
			)
		val houghton = file("hmh", "Houghton Mifflin Harcourt", ReaderPublicationFormat.Epub)
		val alanLee = file("lee", "Illustrated Edition by Alan Lee", ReaderPublicationFormat.Epub)
		val anonymousEpub = file("anon-epub", null, ReaderPublicationFormat.Epub)
		val harper = file("harper", "HarperCollins", ReaderPublicationFormat.Epub)
		val pdf1 = file("pdf1", null, ReaderPublicationFormat.Pdf)
		val houghtonPdf = file("hmh-pdf", "Houghton", ReaderPublicationFormat.Pdf)
		val alanLeePdf = file("lee-pdf", "Illustrated Edition by Alan Lee", ReaderPublicationFormat.Pdf)
		val harperAgain = file("harper-2", "HarperCollins", ReaderPublicationFormat.Epub)
		val spanishPdf = file("es-pdf", null, ReaderPublicationFormat.Pdf, "spa")
		val spanishEpub = file("es-epub", null, ReaderPublicationFormat.Epub, "spa")
		val all = listOf(houghton, alanLee, anonymousEpub, harper, pdf1, houghtonPdf, alanLeePdf, harperAgain, spanishPdf, spanishEpub)

		assertEquals(listOf(houghton, alanLee, harper, spanishEpub), binderyLaunchEditions(all, emptySet(), emptyList()))
		// The file the reader tapped and editions already read stay offered.
		assertEquals(
			listOf(houghton, alanLee, harper, pdf1, alanLeePdf, spanishEpub),
			binderyLaunchEditions(all, setOf("/opds/books/7/resources/pdf1"), listOf(progress("/opds/books/7/resources/lee-pdf", 0.3, updatedAt = 5L)))
		)
		// A named PDF with no EPUB of its publisher is a real edition.
		val ballantinePdf = file("bal", "Ballantine", ReaderPublicationFormat.Pdf)
		assertEquals(listOf(houghton, ballantinePdf), binderyLaunchEditions(listOf(houghton, ballantinePdf, pdf1), emptySet(), emptyList()))
	}

	private fun edition(id: String, title: String, language: String) =
		BinderyBookVersionRow(id = id, kind = BinderyBookVersionKind.Ebook, title = title, subtitle = null, language = language)

	private fun match(title: String, language: String) =
		BinderyWhispersyncMatch(
			oppositeTitle = title,
			oppositeKind = BinderyBookVersionKind.Audiobook,
			artifactId = title,
			sidecarHref = "/sidecar/$title",
			coveragePercent = null,
			scorePercent = null,
			oppositeLanguage = language
		)

	private fun progress(href: String, fraction: Double, updatedAt: Long) =
		BinderyReadingProgress(
			bookId = "7",
			kind = BinderyReadingProgressKind.Ebook,
			resourceHref = href,
			progressFraction = fraction,
			updatedAt = updatedAt.toString()
		)
}
