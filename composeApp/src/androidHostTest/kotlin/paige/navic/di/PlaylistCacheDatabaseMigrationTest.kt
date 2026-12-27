package paige.navic.di

import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import java.io.File
import java.util.Properties
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import paige.navic.data.database.CacheDatabase
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class PlaylistCacheDatabaseMigrationTest {
	@Test
	fun theV22UpgradeKeepsRepeatedPlaylistEntriesInTheirOriginalPositions(): Unit = runBlocking {
		val file = File.createTempFile("navic-playlist-upgrade-", ".db")
		try {
			val relativeSchema = "schemas/paige.navic.data.database.CacheDatabase/22.json"
			val schemaFile = listOf(File(relativeSchema), File("composeApp/$relativeSchema")).first { it.isFile }
			val schema = Json.parseToJsonElement(schemaFile.readText()).jsonObject.getValue("database").jsonObject
			org.sqlite.JDBC().connect("jdbc:sqlite:${file.absolutePath}", Properties()).use { connection ->
				connection.createStatement().use { statement ->
					statement.execute("PRAGMA foreign_keys = ON")
					schema.getValue("entities").jsonArray.forEach { entity ->
						val table = entity.jsonObject
						val name = table.getValue("tableName").jsonPrimitive.content
						statement.execute(table.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
						table["indices"]?.jsonArray?.forEach { index ->
							statement.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
						}
					}
					schema.getValue("setupQueries").jsonArray.forEach { statement.execute(it.jsonPrimitive.content) }
					statement.execute("INSERT INTO PlaylistEntity (playlistId, name, owner, songCount, duration, createdAt, modifiedAt, allowedUsers) VALUES ('playlist', 'Saved', 'tester', 2, 2000, 0, 0, '[]')")
					statement.execute("INSERT INTO SongEntity (songId, title, artistName, artistId, isrc, genres, moods, duration, contributors, playCount, fileSize, fileExtension, mimeType, explicitStatus) VALUES ('song', 'Saved Song', 'Unknown Artist', 'unknown artist', '[]', '[]', '[]', 1000, '[]', 0, 123, 'flac', 'audio/flac', 0)")
					statement.execute("INSERT INTO PlaylistSongCrossRef VALUES ('playlist', 'song', 0), ('playlist', 'song', 1)")
					statement.execute("PRAGMA user_version = 22")
				}
			}
			val inspectedMigration = object : Migration(22, 23) {
				override suspend fun migrate(connection: SQLiteConnection) {
					connection.prepare("PRAGMA foreign_keys").use { statement ->
						check(statement.step())
						println("Playlist upgrade probe: foreign_keys=${statement.getLong(0)} during v22 to v23")
					}
					CacheDatabaseMigration22To23.migrate(connection)
				}
			}
			val database = Room.databaseBuilder<CacheDatabase>(RuntimeEnvironment.getApplication(), file.absolutePath)
				.setDriver(AndroidSQLiteDriver())
				.addMigrations(inspectedMigration, CacheDatabaseMigration23To24, CacheDatabaseMigration24To25("tester"))
				.build()
			try {
				val playlist = assertNotNull(database.playlistDao().getPlaylistById("playlist"))
				assertEquals(listOf(0 to "song", 1 to "song"), playlist.songs
					.sortedBy { it.crossRef.position }.map { it.crossRef.position to it.song.songId })
			} finally {
				database.close()
			}
		} finally {
			file.delete()
			File(file.path + "-wal").delete()
			File(file.path + "-shm").delete()
		}
	}
}
