package paige.navic.domain.manager

import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.russhwolf.settings.MapSettings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import paige.navic.data.database.DownloadDatabase
import paige.navic.data.database.entities.DownloadStatus
import paige.navic.data.remote.NetworkClientFactory
import paige.navic.domain.models.DomainLidaClip
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class LidaClipDownloadTest {
	@Test
	fun savingAnAlreadyCachedClipPublishesASeparateOfflineFile() = runBlocking {
		val application = RuntimeEnvironment.getApplication()
		val database = Room.inMemoryDatabaseBuilder<DownloadDatabase>(application)
			.setDriver(AndroidSQLiteDriver()).build()
		val storage = StorageManager(application)
		val preferences = PreferenceManager(MapSettings()).apply {
			lidaClipsEnabled = true
			lidaClipsBaseUrl = "https://example.test"
		}
		val requests = AtomicInteger()
		val engine = MockEngine {
			requests.incrementAndGet()
			respond("not the originally cached bytes")
		}
		val cache = LidaClipCacheManager(storage, preferences, NetworkClientFactory { engine })
		val dao = database.lidaClipDownloadDao()
		val manager = LidaClipDownloadManager(dao, storage, preferences, cache)
		val clip = DomainLidaClip(7, "song", "Clip", null, null, null, null, "video/mp4",
			null, null, "clip.mp4", "https://example.test/clip.mp4")
		val temporary = storage.getLidaClipVideoCachePath(clip.id, "mp4")
		val durable = storage.getLidaClipOfflinePath("song", clip.id, "mp4")
		val bytes = byteArrayOf(1, 2, 3, 4)
		try {
			storage.saveFile(temporary, ByteReadChannel(bytes))
			val downloaded = assertNotNull(manager.getOrQueueClipForPlayback("song", clip, true).getOrThrow())
			assertEquals(storage.fileUri(durable), downloaded.streamUrl)
			assertTrue(storage.deleteFile(temporary))
			assertContentEquals(bytes, File(durable).readBytes())
			val row = assertNotNull(dao.getDownloadBySongId("song"))
			assertEquals(DownloadStatus.DOWNLOADED, row.status)
			assertEquals(durable, row.filePath)
			assertTrue(row.persistOffline)
			assertEquals(0, requests.get())
		} finally {
			storage.deleteFile(temporary)
			storage.deleteFile(durable)
			storage.deleteFile(storage.getLidaClipOfflineTempPath("song", clip.id, "mp4"))
			database.close()
			engine.close()
		}
	}
}
