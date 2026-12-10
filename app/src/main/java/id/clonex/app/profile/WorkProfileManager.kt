package id.clonex.app.profile

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import id.clonex.app.receivers.CloneXDeviceAdminReceiver

/**
 * Work-profile (managed profile) operations for CloneX Plan B (v0.4.0-poc.1).
 *
 * ONLY official public Android APIs are used here. In particular:
 * - No PackageManager.installExistingPackage (hidden API) — installs go
 *   through a PackageInstaller session created by ProfileBridgeActivity,
 *   an activity that runs INSIDE the managed profile.
 * - No UserHandle.getIdentifier() / UserManager.getUserInfo() (hidden
 *   APIs) — see userIdOf() and getProfileUserHandle().
 * - No reflection, no Binder proxying, no hooks, no root, no third-party
 *   virtualization engine.
 * - Installing a copy is NOT silent: the system shows a confirmation
 *   dialog. That is expected behaviour (same as Shelter).
 */
object WorkProfileManager {

    const val ENGINE_ID = "workprofile"

    /** Custom cross-profile actions handled by ProfileBridgeActivity. */
    const val ACTION_INSTALL_IN_PROFILE = "id.clonex.app.action.INSTALL_IN_PROFILE"
    const val ACTION_UNINSTALL_IN_PROFILE = "id.clonex.app.action.UNINSTALL_IN_PROFILE"

    const val EXTRA_PACKAGE_NAME = "package_name"
    const val EXTRA_APK_PATH = "apk_path"
    const val EXTRA_SPLIT_PATHS = "split_paths"

    /** Name shown for the managed profile in system Settings. */
    const val PROFILE_NAME = "CloneX"

    // ------------------------------------------------------------------ setup

    fun adminComponent(context: Context): ComponentName =
        ComponentName(context, CloneXDeviceAdminReceiver::class.java)

    private fun dpm(context: Context): DevicePolicyManager =
        context.getSystemService(DevicePolicyManager::class.java)

    private fun userManager(context: Context): UserManager =
        context.getSystemService(UserManager::class.java)

    private fun launcherApps(context: Context): LauncherApps =
        context.getSystemService(LauncherApps::class.java)

    // -------------------------------------------------------------- eligibility

    /** True when the device supports managed profiles at all. */
    fun isSupported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_MANAGED_USERS)

    /** True when this app is allowed to start managed-profile provisioning. */
    fun isProvisioningAllowed(context: Context): Boolean =
        runCatching {
            dpm(context).isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
        }.getOrDefault(false)

    /** True when CloneX is already the profile owner of a managed profile. */
    fun isProfileOwner(context: Context): Boolean =
        runCatching { dpm(context).isProfileOwnerApp(context.packageName) }.getOrDefault(false)

    /**
     * True when the current context runs inside a managed profile.
     * The public form takes the admin component (API 24+); the no-arg
     * form is not part of the public SDK.
     */
    fun isManagedProfile(context: Context): Boolean =
        runCatching { dpm(context).isManagedProfile(adminComponent(context)) }.getOrDefault(false)

    // ------------------------------------------------------------ profile handle

    /**
     * The UserHandle of the CloneX managed profile, or null when there is none.
     * Never hardcodes a user id (usually 10, but not guaranteed).
     *
     * There is no public API to ask whether an arbitrary UserHandle is a
     * managed profile: UserManager.getUserInfo() is hidden, and
     * DevicePolicyManager.getProfileOwnerAsUser() is a @SystemApi. Only one
     * managed profile can exist per device, so the first user that is not
     * this app's own user is the work profile. Secondary (non-profile)
     * users are out of scope for this PoC.
     */
    fun getProfileUserHandle(context: Context): UserHandle? {
        val um = userManager(context)
        val self = Process.myUserHandle()
        return um.userProfiles.firstOrNull { it != self }
    }

    /**
     * Numeric user id of a user handle.
     *
     * There is no public accessor for it: UserHandle.getIdentifier() is a
     * hidden (@SystemApi) method, so it cannot be called from this app.
     * UserHandle.hashCode() returns the user id in AOSP (equals/hashCode
     * are defined over the numeric id), so it is stable across restarts,
     * equal for equal handles, and different for different users. It is
     * only used to match a stored instance to the current profile and
     * for display — never as a hash.
     */
    fun userIdOf(handle: UserHandle): Int = handle.hashCode()

    /** Numeric user id of the managed profile, or null when there is none. */
    fun getProfileUserId(context: Context): Int? = getProfileUserHandle(context)?.let(::userIdOf)

    /** True when the managed profile is currently paused (quiet mode). */
    fun isQuietModeEnabled(context: Context, profileHandle: UserHandle): Boolean =
        runCatching { userManager(context).isQuietModeEnabled(profileHandle) }.getOrDefault(false)

    // ------------------------------------------------------------- provisioning

    /**
     * Intent that starts system managed-profile provisioning, or null when no
     * activity can handle it. The ComponentName form is what Shelter uses;
     * [buildProvisioningIntentFallback] uses the String form from the official
     * DPC guide as a retry.
     */
    fun buildProvisioningIntent(context: Context): Intent? =
        buildProvisioningIntentInternal(context, useStringExtra = false)

    fun buildProvisioningIntentFallback(context: Context): Intent? =
        buildProvisioningIntentInternal(context, useStringExtra = true)

    private fun buildProvisioningIntentInternal(context: Context, useStringExtra: Boolean): Intent? {
        val admin = adminComponent(context)
        val intent = Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).apply {
            if (useStringExtra) {
                putExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
                    admin.flattenToString()
                )
            } else {
                putExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
                    admin
                )
            }
            putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true)
        }
        return if (intent.resolveActivity(context.packageManager) != null) intent else null
    }

    // -------------------------------------------------------------- finalization

    /**
     * Finalization, called from inside the managed profile
     * (ProfileFinalizeActivity, or the receiver on API < 26).
     * Returns the list of steps that failed (empty = everything applied).
     */
    fun finalizeProvisioning(context: Context): List<String> {
        val failures = mutableListOf<String>()
        val admin = adminComponent(context)
        val dpm = dpm(context)
        val pm = context.packageManager

        // Hide the CloneX launcher icon inside the profile: a profile owner
        // must not have a launcher entry in its own profile.
        runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(context, id.clonex.app.MainActivity::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }.onFailure { failures += "sembunyikan ikon CloneX di profil" }

        // Cross-profile intent filters: only the bridge actions, and only
        // parent -> managed. This is what lets the parent start
        // ProfileBridgeActivity inside the profile.
        // Direction resolved from the documented flag semantics
        // (FLAG_PARENT_CAN_ACCESS_MANAGED = intents from the parent profile
        // may resolve to activities in the managed profile). Still needs
        // empirical confirmation on the phone (verification V3).
        runCatching { dpm.clearCrossProfileIntentFilters(admin) }
            .onFailure { failures += "bersihkan filter lintas profil" }
        val bridgeFilter = IntentFilter().apply {
            addAction(ACTION_INSTALL_IN_PROFILE)
            addAction(ACTION_UNINSTALL_IN_PROFILE)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching {
            dpm.addCrossProfileIntentFilter(
                admin,
                bridgeFilter,
                DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
            )
        }.onFailure { failures += "daftarkan filter lintas profil" }

        // Minimal restrictions so the profile can install/uninstall apps.
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS) }
            .onFailure { failures += "buka DISALLOW_INSTALL_APPS" }
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) }
            .onFailure { failures += "buka DISALLOW_INSTALL_UNKNOWN_SOURCES" }
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS) }
            .onFailure { failures += "buka DISALLOW_UNINSTALL_APPS" }
        runCatching { dpm.addUserRestriction(admin, UserManager.ALLOW_PARENT_PROFILE_APP_LINKING) }
            .onFailure { failures += "izinkan ALLOW_PARENT_PROFILE_APP_LINKING" }

        runCatching { dpm.setProfileName(admin, PROFILE_NAME) }
            .onFailure { failures += "beri nama profil" }
        runCatching { dpm.setProfileEnabled(admin) }
            .onFailure { failures += "aktifkan profil" }

        return failures
    }

    // ------------------------------------------------------------ profile apps

    /** Launchable apps inside the managed profile. */
    data class ProfileApp(
        val label: String,
        val packageName: String,
        val component: ComponentName
    )

    fun getProfileApps(context: Context, profileHandle: UserHandle): List<ProfileApp> =
        runCatching {
            launcherApps(context).getActivityList(null, profileHandle).map { info ->
                ProfileApp(
                    label = info.label.toString(),
                    packageName = info.componentName.packageName,
                    component = info.componentName
                )
            }.sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())

    /** Main launch component of a package inside the profile, or null. */
    fun getLaunchComponent(context: Context, packageName: String, profileHandle: UserHandle): ComponentName? =
        runCatching {
            launcherApps(context).getActivityList(packageName, profileHandle)
                .firstOrNull()?.componentName
        }.getOrNull()

    /** True when the package is installed and enabled inside the profile. */
    fun isPackageInstalledInProfile(context: Context, packageName: String, profileHandle: UserHandle): Boolean =
        runCatching {
            launcherApps(context).isPackageEnabled(packageName, profileHandle)
        }.getOrDefault(false)

    /** Badged (briefcase) icon of a profile app, for display in the UI. */
    fun getBadgedAppIcon(context: Context, profileHandle: UserHandle, component: ComponentName): Drawable? =
        runCatching {
            val apps = launcherApps(context)
            val info = apps.getActivityList(component.packageName, profileHandle)
                .firstOrNull { it.componentName == component } ?: return@runCatching null
            val baseIcon = info.getIcon(0)
            context.packageManager.getUserBadgedIcon(baseIcon, profileHandle)
        }.getOrNull()

    /** Launch a profile app from the parent profile. */
    fun launchInProfile(context: Context, component: ComponentName, profileHandle: UserHandle): Boolean =
        runCatching {
            launcherApps(context).startMainActivity(component, profileHandle, null, null)
            true
        }.getOrDefault(false)

    /** Pause (quiet mode) or resume the managed profile. */
    fun setProfileQuiet(context: Context, profileHandle: UserHandle, quiet: Boolean): Boolean =
        runCatching {
            userManager(context).requestQuietModeEnabled(quiet, profileHandle)
        }.getOrDefault(false)

    // ------------------------------------------------------- install / uninstall

    /**
     * Ask ProfileBridgeActivity (running inside the profile) to install a copy
     * of [packageName] from [apkPath] (+ [splitPaths]). The system shows an
     * installation confirmation dialog — that is expected, installs are not
     * silent. Returns false when the bridge could not even be started
     * (e.g. cross-profile filter missing).
     *
     * Must be called from a foreground user action: starting an activity in
     * another profile from the background is restricted since Android 14.
     */
    fun requestInstallInProfile(
        activity: Activity,
        packageName: String,
        apkPath: String,
        splitPaths: List<String>
    ): Boolean {
        val intent = Intent(ACTION_INSTALL_IN_PROFILE).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            putExtra(EXTRA_PACKAGE_NAME, packageName)
            putExtra(EXTRA_APK_PATH, apkPath)
            putStringArrayListExtra(EXTRA_SPLIT_PATHS, ArrayList(splitPaths))
        }
        return runCatching {
            activity.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** Ask the bridge to uninstall a package inside the profile. */
    fun requestUninstallInProfile(activity: Activity, packageName: String): Boolean {
        val intent = Intent(ACTION_UNINSTALL_IN_PROFILE).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            putExtra(EXTRA_PACKAGE_NAME, packageName)
        }
        return runCatching {
            activity.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** Open system Settings where the user can remove the work profile. */
    fun openRemoveProfileSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SYNC_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
