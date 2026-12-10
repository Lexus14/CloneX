package id.clonex.app.receivers

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import id.clonex.app.profile.WorkProfileManager

/**
 * Device admin receiver for the CloneX work profile (Plan B, v0.4.0-poc.1).
 *
 * The receiver itself is intentionally almost empty: on API 26+ the system
 * delivers ACTION_PROVISIONING_SUCCESSFUL to ProfileFinalizeActivity instead
 * of calling onProfileProvisioningComplete here (Shelter pattern).
 */
class CloneXDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        // API < 26 only: finalize from the receiver. On API 26+ this is a
        // no-op because ProfileFinalizeActivity handles finalization.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            WorkProfileManager.finalizeProvisioning(context)
        }
    }
}
