package id.clonex.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ImportedApkDao {

    @Query("SELECT * FROM imported_apks ORDER BY importedAt DESC")
    fun getAll(): Flow<List<ImportedApk>>

    @Query("SELECT * FROM imported_apks WHERE packageName = :packageName LIMIT 1")
    suspend fun getByPackage(packageName: String): ImportedApk?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(apk: ImportedApk)

    @Query("DELETE FROM imported_apks WHERE id = :id")
    suspend fun deleteById(id: String)
}
