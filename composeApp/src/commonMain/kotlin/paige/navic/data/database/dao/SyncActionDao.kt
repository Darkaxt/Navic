package paige.navic.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow
import paige.navic.data.database.entities.SyncActionEntity
import paige.navic.data.database.entities.SyncActionType

@Dao
interface SyncActionDao {
	@Insert
	suspend fun insertAction(action: SyncActionEntity)

	/** A retry of an older value must not overwrite this newer one, so the older rows go first. */
	@Transaction
	suspend fun enqueue(action: SyncActionEntity) {
		val superseded = action.actionType.superseded
		if (superseded.isNotEmpty()) removeActions(action.ownerId, action.itemId, superseded)
		insertAction(action)
	}

	@Query(
		"DELETE FROM SyncActionEntity " +
			"WHERE ownerId = :ownerId AND itemId = :itemId AND actionType IN (:types)"
	)
	suspend fun removeActions(ownerId: String, itemId: String, types: List<SyncActionType>)

	@Transaction
	@Query(
		"SELECT * FROM SyncActionEntity WHERE ownerId = :ownerId " +
			"AND deadLettered = 0 AND nextAttemptAtEpochMs <= :nowEpochMs ORDER BY id ASC"
	)
	suspend fun getDueActions(ownerId: String, nowEpochMs: Long): List<SyncActionEntity>

	@Transaction
	@Query("SELECT * FROM SyncActionEntity WHERE ownerId = :ownerId AND deadLettered = 0 ORDER BY id ASC")
	suspend fun getPendingActions(ownerId: String): List<SyncActionEntity>

	@Update
	suspend fun updateAction(action: SyncActionEntity)

	@Query("SELECT COUNT(*) FROM SyncActionEntity WHERE ownerId = :ownerId AND deadLettered = 1")
	fun observeDeadLetterCount(ownerId: String): Flow<Int>

	@Query(
		"SELECT MIN(nextAttemptAtEpochMs) FROM SyncActionEntity WHERE ownerId = :ownerId " +
			"AND deadLettered = 0 AND nextAttemptAtEpochMs > :nowEpochMs"
	)
	suspend fun getNextRetryEpochMs(ownerId: String, nowEpochMs: Long): Long?

	@Transaction
	suspend fun finishPlaylistDeletion(actionId: Int, playlistId: String) {
		deleteAcknowledgedPlaylist(playlistId)
		removeAction(actionId)
	}

	@Query("DELETE FROM PlaylistEntity WHERE playlistId = :playlistId")
	suspend fun deleteAcknowledgedPlaylist(playlistId: String)

	@Query("DELETE FROM SyncActionEntity WHERE id = :id")
	suspend fun removeAction(id: Int)

	@Query("DELETE FROM SyncActionEntity WHERE ownerId = :ownerId")
	suspend fun clearActions(ownerId: String)
}
