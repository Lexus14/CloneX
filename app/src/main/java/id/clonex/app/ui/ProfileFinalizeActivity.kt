package id.clonex.app.ui

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import id.clonex.app.profile.WorkProfileManager

/**
 * Receives ACTION_PROVISIONING_SUCCESSFUL inside the managed profile and
 * finalizes the CloneX profile: profile name, enable, minimal policies,
 * cross-profile bridge filter, and hiding the CloneX launcher icon inside
 * the profile.
 *
 * The system sends this intent (API 26+) to the activity declared with the
 * PROVISIONING_SUCCESSFUL intent-filter + BIND_DEVICE_ADMIN permission.
 * This activity is translucent and finishes immediately after finalizing.
 */
class ProfileFinalizeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val failures = runCatching { WorkProfileManager.finalizeProvisioning(this) }
            .getOrElse { listOf("finalisasi gagal: ${it.message}") }
        if (failures.isEmpty()) {
            Toast.makeText(this, "Profil kerja CloneX aktif", Toast.LENGTH_SHORT).show()
        } else {
            Log.w("CloneXFinalize", "Finalisasi tidak lengkap: $failures")
            Toast.makeText(
                this,
                "Profil dibuat, tapi ada langkah finalisasi yang gagal: " +
                    failures.joinToString(", "),
                Toast.LENGTH_LONG
            ).show()
        }
        finish()
    }
}
