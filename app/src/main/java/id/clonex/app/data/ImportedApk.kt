package id.clonex.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Metadata of an APK file imported from storage (v0.3).
 *
 * Metadata only. The APK file itself is NOT copied into the app
 * permanently and is never installed, executed, or modified.
 * The source Uri is kept (with a persisted read permission) so the
 * metadata can be re-read later.
 */
@Entity(tableName = "imported_apks")
data class ImportedApk(
    /** Permanent UUID, created once and never changed. */
    @PrimaryKey val id: String,
    /** Package name read from the APK, e.g. com.example.game */
    val packageName: String,
    /** Human-readable app label read from the APK. */
    val label: String,
    /** Version name read from the APK, e.g. "1.4.2". May be null. */
    val versionName: String?,
    /** Version code read from the APK. */
    val versionCode: Long,
    /** Display name of the imported file, e.g. "game.apk". */
    val fileName: String,
    /** content:// Uri of the source file. */
    val sourceUri: String,
    /** True for split packages (.apks / .xapk): base APK + config splits. */
    val isSplit: Boolean,
    /** Number of .apk entries found inside a split package (1 for a single APK). */
    val splitCount: Int,
    /** Absolute path of the extracted icon PNG in internal storage, or null. */
    val iconPath: String?,
    /** Epoch millis when the APK was imported. */
    val importedAt: Long
)
