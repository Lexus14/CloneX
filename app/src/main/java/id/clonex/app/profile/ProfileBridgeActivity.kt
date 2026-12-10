package id.clonex.app.profile

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import java.io.File
import java.io.FileInputStream

/**
 * Transparent bridge activity that runs INSIDE the managed profile.
 *
 * It performs PackageInstaller install/uninstall operations on behalf of the
 * parent profile. The parent cannot install into the profile itself; it sends
 * an implicit intent (resolved cross-profile via the filter registered at
 * finalization) and this activity does the work from inside the profile.
 *
 * Installs use a public PackageInstaller session (MODE_FULL_INSTALL) and the
 * APK is read from ApplicationInfo.sourceDir (+ splitSourceDirs), which is
 * world-readable. The system shows a confirmation dialog
 * (STATUS_PENDING_USER_ACTION) — installs are NOT silent, by design.
 *
 * Deliberately NOT used: PackageManager.installExistingPackage (hidden API),
 * setRequireUserAction(USER_ACTION_NOT_REQUIRED) (unverified for a profile
 * owner — see prep doc §7.3; default dialog behaviour is kept).
 */
class ProfileBridgeActivity : ComponentActivity() {

    companion object {
        private const val TAG = "CloneXBridge"
        private const val ACTION_INSTALL_RESULT = "id.clonex.app.action.INSTALL_RESULT"
        private const val ACTION_UNINSTALL_RESULT = "id.clonex.app.action.UNINSTALL_RESULT"
        private const val REQUEST_INSTALL = 1001
        private const val REQUEST_UNINSTALL = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        when (intent.action) {
            WorkProfileManager.ACTION_INSTALL_IN_PROFILE -> {
                val packageName = intent.getStringExtra(WorkProfileManager.EXTRA_PACKAGE_NAME)
                val apkPath = intent.getStringExtra(WorkProfileManager.EXTRA_APK_PATH)
                val splits = intent.getStringArrayListExtra(WorkProfileManager.EXTRA_SPLIT_PATHS)
                    .orEmpty()
                if (packageName.isNullOrBlank() || apkPath.isNullOrBlank()) {
                    Log.w(TAG, "Install dibatalkan: package/apk path kosong")
                    finish()
                    return
                }
                installApk(packageName, apkPath, splits)
            }
            WorkProfileManager.ACTION_UNINSTALL_IN_PROFILE -> {
                val packageName = intent.getStringExtra(WorkProfileManager.EXTRA_PACKAGE_NAME)
                if (packageName.isNullOrBlank()) {
                    finish()
                    return
                }
                uninstallApk(packageName)
            }
            ACTION_INSTALL_RESULT, ACTION_UNINSTALL_RESULT -> handleInstallerResult(intent)
            else -> finish()
        }
    }

    private fun installApk(packageName: String, apkPath: String, splitPaths: List<String>) {
        val installer = packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            setAppPackageName(packageName)
            // Deliberately NOT setRequireUserAction(USER_ACTION_NOT_REQUIRED):
            // whether a profile owner may skip the confirmation dialog is
            // unverified (prep §7.3). Default = system confirmation dialog.
        }
        val sessionId = try {
            installer.createSession(params)
        } catch (e: Exception) {
            Log.w(TAG, "createSession gagal", e)
            finish()
            return
        }
        val session = try {
            installer.openSession(sessionId)
        } catch (e: Exception) {
            Log.w(TAG, "openSession gagal", e)
            finish()
            return
        }
        try {
            val files = listOf(apkPath) + splitPaths
            files.forEachIndexed { index, path ->
                val file = File(path)
                session.openWrite("apk$index", 0, file.length()).use { out ->
                    FileInputStream(file).use { input -> input.copyTo(out) }
                    session.fsync(out)
                }
            }
            val resultIntent = Intent(this, ProfileBridgeActivity::class.java)
                .setAction(ACTION_INSTALL_RESULT)
            val sender = PendingIntent.getActivity(
                this, REQUEST_INSTALL, resultIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            ).intentSender
            session.commit(sender)
            // Do not finish yet: the system delivers the result to this
            // activity (possibly after the user confirms the dialog).
        } catch (e: Exception) {
            Log.w(TAG, "install gagal", e)
            runCatching { session.abandon() }
            finish()
        } finally {
            runCatching { session.close() }
        }
    }

    private fun uninstallApk(packageName: String) {
        val resultIntent = Intent(this, ProfileBridgeActivity::class.java)
            .setAction(ACTION_UNINSTALL_RESULT)
        val sender = PendingIntent.getActivity(
            this, REQUEST_UNINSTALL, resultIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        ).intentSender
        try {
            packageManager.packageInstaller.uninstall(packageName, sender)
        } catch (e: Exception) {
            Log.w(TAG, "uninstall gagal", e)
            finish()
        }
        // Result arrives via ACTION_UNINSTALL_RESULT; do not finish yet.
    }

    private fun handleInstallerResult(intent: Intent) {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
        )
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val userIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (userIntent != null) {
                    startActivity(userIntent)
                    // The installer delivers a second result after the user
                    // confirms or cancels; stay alive until then.
                } else {
                    finish()
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(
                    TAG,
                    "Instal/uninstall berhasil: " +
                        intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
                )
                finish()
            }
            else -> {
                Log.w(
                    TAG,
                    "Instal/uninstall gagal: status=$status " +
                        "msg=${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"
                )
                finish()
            }
        }
    }
}
