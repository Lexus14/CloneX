package id.clonex.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CloneDao {

    @Query("SELECT * FROM clone_instances ORDER BY createdAt ASC")
    fun getAll(): Flow<List<CloneInstance>>

    @Query("SELECT * FROM clone_instances WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CloneInstance?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(instance: CloneInstance)

    @Update
    suspend fun update(instance: CloneInstance)

    @Query("DELETE FROM clone_instances WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM clone_instances")
    suspend fun count(): Int
}
