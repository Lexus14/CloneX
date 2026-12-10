package id.clonex.app.profile

import android.content.Context
import id.clonex.app.EngineResult
import id.clonex.app.VirtualEngine
import id.clonex.app.repository.CloneRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * VirtualEngine backed by the Android work profile (Plan B, v0.4.0-poc.1).
 * launch() starts the instance's app inside the managed profile via
 * LauncherApps (public API). No virtualization engine is involved: the
 * "clone" is a real second copy of the app running in its own OS profile
 * with separate data.
 */
class WorkProfileEngine(
    private val context: Context,
    private val repository: CloneRepository
) : VirtualEngine {

    override val name: String = "Work Profile"

    override suspend fun launch(instanceId: String): EngineResult = withContext(Dispatchers.IO) {
        val instance = repository.getById(instanceId)
            ?: return@withContext EngineResult.Failed("Instance tidak ditemukan")
        val handle = WorkProfileManager.getProfileUserHandle(context)
            ?: return@withContext EngineResult.Failed("Profil kerja belum ada")
        if (instance.profileUserId != null && instance.profileUserId != WorkProfileManager.userIdOf(handle)) {
            return@withContext EngineResult.Failed("Instance ini milik profil kerja lain")
        }
        val component = WorkProfileManager.getLaunchComponent(
            context, instance.sourcePackage, handle
        ) ?: return@withContext EngineResult.Failed("Aplikasi belum terinstal di profil kerja")
        val ok = WorkProfileManager.launchInProfile(context, component, handle)
        if (ok) EngineResult.Success else EngineResult.Failed("Gagal meluncurkan aplikasi di profil")
    }
}
