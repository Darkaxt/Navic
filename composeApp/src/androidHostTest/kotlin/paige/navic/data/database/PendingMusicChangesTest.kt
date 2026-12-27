package paige.navic.data.database

import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import paige.navic.data.database.entities.SyncActionEntity
import paige.navic.data.database.entities.SyncActionType
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class PendingMusicChangesTest {
	@Test
	fun changesStayWithTheirAccountAndANewerChangeReplacesTheOlderOne() = runBlocking {
		val cache = Room.inMemoryDatabaseBuilder<CacheDatabase>(RuntimeEnvironment.getApplication())
			.setDriver(AndroidSQLiteDriver()).build()
		try {
			val dao = cache.syncActionDao()
			fun change(owner: String, type: SyncActionType) =
				SyncActionEntity(actionType = type, itemId = "song", ownerId = owner)
			dao.enqueue(change("alice", SyncActionType.STAR_3))
			dao.enqueue(change("alice", SyncActionType.STAR))
			dao.enqueue(change("bob", SyncActionType.STAR_1))
			dao.enqueue(change("alice", SyncActionType.STAR_5))
			dao.enqueue(change("alice", SyncActionType.SCROBBLE))
			dao.enqueue(change("alice", SyncActionType.SCROBBLE))

			assertEquals(
				listOf(SyncActionType.STAR, SyncActionType.STAR_5, SyncActionType.SCROBBLE, SyncActionType.SCROBBLE),
				dao.getDueActions("alice", Long.MAX_VALUE).map { it.actionType }
			)
			dao.clearActions("alice")
			assertEquals(1, dao.getPendingActions("bob").size)
		} finally {
			cache.close()
		}
	}
}
