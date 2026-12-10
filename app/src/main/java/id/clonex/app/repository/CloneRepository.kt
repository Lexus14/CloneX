package id.clonex.app.repository

import id.clonex.app.data.CloneDao
import id.clonex.app.data.CloneInstance
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Thin wrapper over CloneDao. All writes run on the caller's coroutine scope
 * (Dispatchers.IO is Room's default for suspend DAO calls).
 */
class CloneRepository(private val dao: CloneDao) {

    val instances: Flow<List<CloneInstance>> = dao.getAll()

    suspend fun create(sourcePackage: String, sourceVersion: String?, displayName: String): CloneInstance =
        create(sourcePackage, sourceVersion, displayName, engineId = "none", profileUserId = null)

    suspend fun create(
        sourcePackage: String,
        sourceVersion: String?,
        displayName: String,
        engineId: String,
        profileUserId: Int?
    ): CloneInstance {
        val now = System.currentTimeMillis()
        val instance = CloneInstance(
            id = UUID.randomUUID().toString(),
            sourcePackage = sourcePackage,
            sourceVersion = sourceVersion,
            displayName = displayName,
            iconUri = null,
            engineId = engineId,
            state = "CREATED",
            createdAt = now,
            updatedAt = now,
            profileUserId = profileUserId
        )
        dao.insert(instance)
        return instance
    }

    suspend fun getById(id: String): CloneInstance? = dao.getById(id)

    suspend fun setState(id: String, state: String) {
        val current = dao.getById(id) ?: return
        dao.update(current.copy(state = state, updatedAt = System.currentTimeMillis()))
    }

    suspend fun rename(id: String, newName: String) {
        val current = dao.getById(id) ?: return
        dao.update(current.copy(displayName = newName, updatedAt = System.currentTimeMillis()))
    }

    suspend fun setIcon(id: String, iconUri: String?) {
        val current = dao.getById(id) ?: return
        dao.update(current.copy(iconUri = iconUri, updatedAt = System.currentTimeMillis()))
    }

    suspend fun delete(id: String) {
        dao.deleteById(id)
    }
}
