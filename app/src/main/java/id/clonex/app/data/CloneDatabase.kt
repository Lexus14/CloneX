package id.clonex.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [CloneInstance::class, ImportedApk::class],
    version = 3,
    exportSchema = false
)
abstract class CloneDatabase : RoomDatabase() {
    abstract fun cloneDao(): CloneDao
    abstract fun importedApkDao(): ImportedApkDao

    companion object {
        @Volatile
        private var INSTANCE: CloneDatabase? = null

        fun getInstance(context: Context): CloneDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CloneDatabase::class.java,
                    "clonex.db"
                )
                    // v0.2 is a dev-stage app and the schema will evolve in v0.3+.
                    // Destructive fallback keeps early iterations simple; revisit
                    // with real migrations before any public release.
                    // v0.4.0-poc.1: upgrading to Room v3 WIPES stored instances
                    // (including the 2 WhatsApp records from v0.3.x). Accepted
                    // for the PoC; make a real migration if that data must survive.
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
