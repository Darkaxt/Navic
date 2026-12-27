package paige.navic.data.database.entities

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

enum class SyncActionType {
	STAR, UNSTAR, DELETE_PLAYLIST, SCROBBLE,

	// this is dumb but it works so whatever
	STAR_0, STAR_1, STAR_2, STAR_3, STAR_4, STAR_5;

	/** Changes that a later change to the same item replaces, this one included. */
	val superseded: List<SyncActionType>
		get() = when (this) {
			STAR, UNSTAR -> listOf(STAR, UNSTAR)
			STAR_0, STAR_1, STAR_2, STAR_3, STAR_4, STAR_5 ->
				listOf(STAR_0, STAR_1, STAR_2, STAR_3, STAR_4, STAR_5)
			DELETE_PLAYLIST -> listOf(DELETE_PLAYLIST)
			SCROBBLE -> emptyList()
		}
}

@Entity(
	indices = [Index(value = ["deadLettered", "nextAttemptAtEpochMs", "id"])]
)
data class SyncActionEntity(
	@PrimaryKey(autoGenerate = true) val id: Int = 0,
	val actionType: SyncActionType,
	val itemId: String,
	val createdAtEpochMs: Long = 0L,
	val attemptCount: Int = 0,
	val nextAttemptAtEpochMs: Long = 0L,
	val lastError: String? = null,
	val deadLettered: Boolean = false,
	/** Account the change belongs to: it is only ever sent to that account. */
	@ColumnInfo(defaultValue = "") val ownerId: String = ""
)
