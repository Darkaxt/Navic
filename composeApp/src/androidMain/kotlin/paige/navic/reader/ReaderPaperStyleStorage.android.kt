package paige.navic.reader

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ReaderPaperStyleStorageDirectoryName = "reader-paper-styles"
private val ReaderPaperStyleExtensions = setOf("webp", "png", "jpg")

/**
 * Paper-style textures under `<reader managed root>/reader-paper-styles/<sha256>.<ext>`. Like plates
 * and publications they are never wiped; the WebView reaches them through `/reader-cache/`.
 */
class AndroidReaderPaperStyleStorage internal constructor(
	private val root: () -> File
) : ReaderPaperStyleStorage {
	constructor(context: Context) : this({
		readerManagedStorageRoot(context).resolve(ReaderPaperStyleStorageDirectoryName)
	})

	override fun fileSizeBytes(sha256: String, extension: String): Long {
		if (!valid(sha256, extension)) return 0L
		val file = root().resolve("$sha256.$extension")
		return if (file.isFile) file.length().coerceAtLeast(0L) else 0L
	}

	override suspend fun writeFile(sha256: String, extension: String, bytes: ByteArray) {
		require(valid(sha256, extension)) { "Paper style file name is invalid." }
		withContext(Dispatchers.IO) {
			val target = root().resolve("$sha256.$extension")
			target.parentFile?.mkdirs()
			val staging = File(target.parentFile, "${target.name}.tmp")
			staging.outputStream().use { output ->
				output.write(bytes)
				output.fd.sync()
			}
			if (!staging.renameTo(target)) {
				target.delete()
				check(staging.renameTo(target)) { "Paper style file could not be stored" }
			}
		}
	}

	override fun fileUrl(sha256: String, extension: String): String =
		readerPublicationAssetUrl("$ReaderPaperStyleStorageDirectoryName/$sha256.$extension")

	private fun valid(sha256: String, extension: String): Boolean =
		sha256.isReaderIllustrationSha256() && extension in ReaderPaperStyleExtensions
}
