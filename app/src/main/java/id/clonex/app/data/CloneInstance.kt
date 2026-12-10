package id.clonex.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Instance metadata v0.2 — persisted in Room.
 *
 * v0.2 scope: metadata only. No virtualization, no data isolation,
 * no APK modification. The engine still does not run clones.
 *
 * v0.4.0-poc.1 (Plan B): instances with engineId "workprofile" are real
 * second copies of the app running inside an Android managed profile
 * (work profile). profileUserId holds the numeric user id of that profile.
 */
@Entity(tableName = "clone_instances")
data class CloneInstance(
    /** Permanent UUID, created once and never changed. */
    @PrimaryKey val id: String,
    /** Package name of the source app, e.g. com.example.game */
    val sourcePackage: String,
    /** Source app version name at creation time, e.g. "1.4.2". May be null if unreadable. */
    val sourceVersion: String?,
    /** Display name shown on the instance card. Editable by the user. */
    val displayName: String,
    /** content:// URI of a user-picked custom icon, or null for the default placeholder. */
    val iconUri: String?,
    /** Engine id that owns this instance. "none" until a virtualization engine is integrated. */
    val engineId: String,
    /** CREATED, READY, RUNNING, ERROR — metadata state only, not a live process state. */
    val state: String,
    /** Epoch millis when the instance was created. */
    val createdAt: Long,
    /** Epoch millis of the last metadata change (rename, icon, state). */
    val updatedAt: Long,
    /** Numeric user id of the managed profile (e.g. 10) when this instance
     * lives in a work profile; null otherwise. */
    val profileUserId: Int? = null
)
