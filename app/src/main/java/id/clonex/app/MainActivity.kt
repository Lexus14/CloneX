package id.clonex.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import id.clonex.app.profile.WorkProfileEngine
import id.clonex.app.profile.WorkProfileManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import id.clonex.app.data.CloneDatabase
import id.clonex.app.data.CloneInstance
import id.clonex.app.data.ImportedApk
import id.clonex.app.repository.ApkImportRepository
import id.clonex.app.repository.CloneRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class InstalledApp(
    val label: String,
    val packageName: String,
    val isSystem: Boolean
)

/**
 * Interface boundary for a future virtualization framework.
 * This starter intentionally does not claim to run cloned apps.
 */
interface VirtualEngine {
    val name: String
    suspend fun launch(instanceId: String): EngineResult
}

sealed class EngineResult {
    data object NotIntegrated : EngineResult()
    data object Success : EngineResult()
    data class Failed(val reason: String) : EngineResult()
}

class MainActivity : ComponentActivity() {

    private val repository: CloneRepository by lazy {
        CloneRepository(CloneDatabase.getInstance(this).cloneDao())
    }

    private val importRepository: ApkImportRepository by lazy {
        ApkImportRepository(this, CloneDatabase.getInstance(this).importedApkDao())
    }

    /** Work-profile engine (Plan B, v0.4.0-poc.1). Reuses the VirtualEngine
     * boundary: launch() starts the instance's app inside the managed profile. */
    private val workProfileEngine: WorkProfileEngine by lazy {
        WorkProfileEngine(this, repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CloneXTheme {
                CloneXScreen(
                    repository = repository,
                    importRepository = importRepository,
                    workProfileEngine = workProfileEngine,
                    loadApps = { loadLaunchableApps() },
                    launchOriginal = { packageName -> launchOriginal(packageName) },
                    sourceVersion = { packageName -> readSourceVersion(packageName) },
                    apkPaths = { packageName -> readApkPaths(packageName) }
                )
            }
        }
    }

    private suspend fun loadLaunchableApps(): List<InstalledApp> =
        withContext(Dispatchers.IO) {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(intent, 0)
            resolved.mapNotNull { item ->
                val info = item.activityInfo?.applicationInfo ?: return@mapNotNull null
                InstalledApp(
                    label = item.loadLabel(pm).toString(),
                    packageName = info.packageName,
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }.distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }

    private fun launchOriginal(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) startActivity(intent)
    }

    /** Version name of the source app at instance-creation time, or null if unreadable. */
    private suspend fun readSourceVersion(packageName: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val pm = packageManager
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, 0)
                }
                info.versionName
            }.getOrNull()
        }

    /** APK file paths (base APK + splits) of an installed app, or null if
     * unreadable. Used as the install source for work-profile copies:
     * ApplicationInfo.sourceDir is world-readable, so the bridge activity
     * inside the profile can read it directly. */
    private suspend fun readApkPaths(packageName: String): Pair<String, List<String>>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val info = packageManager.getApplicationInfo(packageName, 0)
                info.sourceDir to (info.splitSourceDirs?.toList().orEmpty())
            }.getOrNull()
        }
}

@Composable
private fun CloneXTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = androidx.compose.ui.graphics.Color(0xFF9B8CFF),
            secondary = androidx.compose.ui.graphics.Color(0xFF65D6C4),
            background = androidx.compose.ui.graphics.Color(0xFF10111A),
            surface = androidx.compose.ui.graphics.Color(0xFF191B28)
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloneXScreen(
    repository: CloneRepository,
    importRepository: ApkImportRepository,
    workProfileEngine: VirtualEngine,
    loadApps: suspend () -> List<InstalledApp>,
    launchOriginal: (String) -> Unit,
    sourceVersion: suspend (String) -> String?,
    apkPaths: suspend (String) -> Pair<String, List<String>>?
) {
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    val records by repository.instances.collectAsState(initial = emptyList())
    val imported by importRepository.importedApks.collectAsState(initial = emptyList())
    var loading by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<CloneInstance?>(null) }
    var renameText by remember { mutableStateOf("") }
    var iconTargetId by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as Activity

    // ---- Work profile state (Plan B, v0.4.0-poc.1) ----
    var profileSupported by remember { mutableStateOf<Boolean?>(null) }
    var profileAllowed by remember { mutableStateOf(false) }
    var profileHandle by remember { mutableStateOf<UserHandle?>(null) }
    var profileQuiet by remember { mutableStateOf(false) }
    var profileApps by remember { mutableStateOf<List<WorkProfileManager.ProfileApp>>(emptyList()) }
    var profileMessage by remember { mutableStateOf<String?>(null) }

    suspend fun refreshProfile() {
        val appContext = context.applicationContext
        val supported = withContext(Dispatchers.IO) { WorkProfileManager.isSupported(appContext) }
        val allowed = if (supported) {
            withContext(Dispatchers.IO) { WorkProfileManager.isProvisioningAllowed(appContext) }
        } else false
        val handle = withContext(Dispatchers.IO) { WorkProfileManager.getProfileUserHandle(appContext) }
        val quiet = handle?.let {
            withContext(Dispatchers.IO) { WorkProfileManager.isQuietModeEnabled(appContext, it) }
        } ?: false
        val apps = handle?.let {
            withContext(Dispatchers.IO) { WorkProfileManager.getProfileApps(appContext, it) }
        } ?: emptyList()
        profileSupported = supported
        profileAllowed = allowed
        profileHandle = handle
        profileQuiet = quiet
        profileApps = apps
    }

    /** Mark each work-profile instance READY when its app is installed in
     * the profile, ERROR when it is not. The profile app list (Engine tab)
     * is the ground truth; this only updates the stored record state. */
    fun checkProfileInstances() {
        val handle = profileHandle ?: return
        scope.launch {
            records.filter { it.engineId == WorkProfileManager.ENGINE_ID }.forEach { record ->
                val installed = withContext(Dispatchers.IO) {
                    WorkProfileManager.isPackageInstalledInProfile(context, record.sourcePackage, handle)
                }
                repository.setState(record.id, if (installed) "READY" else "ERROR")
            }
            refreshProfile()
        }
    }

    val provisionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            profileMessage = "Provisioning selesai — memeriksa status profil…"
        } else {
            profileMessage = "Pembuatan profil dibatalkan atau ditolak sistem."
        }
        scope.launch { refreshProfile() }
    }

    fun startProvisioning() {
        val intent = WorkProfileManager.buildProvisioningIntent(context)
        if (intent == null) {
            profileMessage = "Perangkat ini tidak bisa memulai provisioning profil kerja."
            return
        }
        try {
            provisionLauncher.launch(intent)
        } catch (e: Exception) {
            // Retry with the String-extra form from the official DPC guide.
            val fallback = WorkProfileManager.buildProvisioningIntentFallback(context)
            if (fallback != null) {
                try {
                    provisionLauncher.launch(fallback)
                } catch (e2: Exception) {
                    profileMessage = "Gagal memulai provisioning: ${e2.message}"
                }
            } else {
                profileMessage = "Gagal memulai provisioning: ${e.message}"
            }
        }
    }

    // Custom icon picker (Storage Access Framework). The picked URI is
    // persisted so the thumbnail still loads after the app restarts.
    val iconPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        val targetId = iconTargetId ?: return@rememberLauncherForActivityResult
        iconTargetId = null
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        scope.launch { repository.setIcon(targetId, uri.toString()) }
    }

    // APK import picker (Storage Access Framework). The file is only
    // read for metadata; it is never installed or modified.
    val apkPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importError = null
        importing = true
        scope.launch {
            val result = importRepository.importApk(uri)
            importing = false
            result.onFailure { importError = it.message ?: "Gagal mengimpor APK" }
        }
    }

    LaunchedEffect(Unit) {
        apps = runCatching { loadApps() }.getOrDefault(emptyList())
        loading = false
        refreshProfile()
    }

    val visibleApps = apps.filter {
        it.label.contains(search, ignoreCase = true) ||
            it.packageName.contains(search, ignoreCase = true)
    }

    // Rename dialog
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Ubah nama instance") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Nama instance") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        val name = renameText.trim()
                        scope.launch { repository.rename(target.id, name) }
                        renameTarget = null
                    }
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Batal") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("CloneX", style = MaterialTheme.typography.titleLarge)
                        Text("Work Profile PoC • v0.4.0-poc.1", style = MaterialTheme.typography.labelSmall)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("▦") },
                    label = { Text("Apps") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("▣") },
                    label = { Text("Clones") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Text("⚙") },
                    label = { Text("Engine") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Text("↓") },
                    label = { Text("Import") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            when (selectedTab) {
                0 -> {
                    StatusCard(apps.size, records.size)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Cari aplikasi") },
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    if (loading) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(visibleApps, key = { it.packageName }) { app ->
                                AppRow(
                                    app = app,
                                    onOpen = { launchOriginal(app.packageName) },
                                    onCreate = {
                                        scope.launch {
                                            val version = sourceVersion(app.packageName)
                                            val count = records.count { it.sourcePackage == app.packageName }
                                            repository.create(
                                                sourcePackage = app.packageName,
                                                sourceVersion = version,
                                                displayName = "${app.label} (Clone ${count + 1})"
                                            )
                                            selectedTab = 1
                                        }
                                    },
                                    // Work profile copy: one extra copy per app,
                                    // installed via the bridge inside the profile.
                                    // System apps are out of PoC scope (they need
                                    // enableSystemApp, not a PackageInstaller session).
                                    onCloneToProfile = if (profileHandle != null && !app.isSystem) {
                                        {
                                            scope.launch {
                                                val paths = apkPaths(app.packageName)
                                                val handle = profileHandle
                                                if (paths == null || handle == null) {
                                                    profileMessage = "Tidak bisa membaca APK ${app.label}."
                                                    return@launch
                                                }
                                                val existing = records.count {
                                                    it.sourcePackage == app.packageName &&
                                                        it.engineId == WorkProfileManager.ENGINE_ID
                                                }
                                                if (existing > 0) {
                                                    profileMessage = "Sudah ada salinan ${app.label} di profil kerja (maks. 1 per aplikasi)."
                                                    return@launch
                                                }
                                                val record = repository.create(
                                                    sourcePackage = app.packageName,
                                                    sourceVersion = sourceVersion(app.packageName),
                                                    displayName = "${app.label} (Profil Kerja)",
                                                    engineId = WorkProfileManager.ENGINE_ID,
                                                    profileUserId = WorkProfileManager.userIdOf(handle)
                                                )
                                                val started = WorkProfileManager.requestInstallInProfile(
                                                    activity, app.packageName, paths.first, paths.second
                                                )
                                                if (!started) {
                                                    profileMessage = "Gagal memulai instalasi ke profil — periksa filter lintas profil."
                                                    repository.setState(record.id, "ERROR")
                                                } else {
                                                    profileMessage = "Ikuti dialog instalasi sistem, lalu ketuk Periksa di tab Clones."
                                                }
                                                selectedTab = 1
                                            }
                                        }
                                    } else null
                                )
                            }
                        }
                    }
                }
                1 -> {
                    Text("Instance terdaftar", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Instance profil kerja bisa dijalankan (salinan asli di dalam work " +
                            "profile). Instance biasa masih daftar konfigurasi saja. " +
                            "Daftar ini tersimpan dan tetap ada setelah aplikasi ditutup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    if (records.isEmpty()) {
                        EmptyState("Belum ada instance. Buka tab Apps lalu pilih Buat instance.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(records, key = { it.id }) { record ->
                                InstanceCard(
                                    record = record,
                                    onRename = {
                                        renameTarget = record
                                        renameText = record.displayName
                                    },
                                    onPickIcon = {
                                        iconTargetId = record.id
                                        iconPicker.launch("image/*")
                                    },
                                    onDelete = {
                                        scope.launch {
                                            val handle = profileHandle
                                            if (record.engineId == WorkProfileManager.ENGINE_ID && handle != null) {
                                                val installed = withContext(Dispatchers.IO) {
                                                    WorkProfileManager.isPackageInstalledInProfile(
                                                        context, record.sourcePackage, handle
                                                    )
                                                }
                                                if (installed) {
                                                    WorkProfileManager.requestUninstallInProfile(
                                                        activity, record.sourcePackage
                                                    )
                                                }
                                            }
                                            repository.delete(record.id)
                                        }
                                    },
                                    onLaunchProfile = if (record.engineId == WorkProfileManager.ENGINE_ID) {
                                        {
                                            scope.launch {
                                                when (val result = workProfileEngine.launch(record.id)) {
                                                    is EngineResult.Success -> { /* launched */ }
                                                    is EngineResult.Failed -> profileMessage = result.reason
                                                    is EngineResult.NotIntegrated -> profileMessage = "Engine belum terintegrasi"
                                                }
                                            }
                                        }
                                    } else null,
                                    onCheckProfile = if (record.engineId == WorkProfileManager.ENGINE_ID) {
                                        {
                                            scope.launch {
                                                val handle = profileHandle
                                                if (handle == null) {
                                                    profileMessage = "Profil kerja belum ada."
                                                } else {
                                                    val installed = withContext(Dispatchers.IO) {
                                                        WorkProfileManager.isPackageInstalledInProfile(
                                                            context, record.sourcePackage, handle
                                                        )
                                                    }
                                                    repository.setState(
                                                        record.id, if (installed) "READY" else "ERROR"
                                                    )
                                                    if (!installed) {
                                                        profileMessage = "Aplikasi belum terinstal di profil kerja."
                                                    }
                                                }
                                            }
                                        }
                                    } else null
                                )
                            }
                        }
                    }
                }
                2 -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Text("Profil Kerja (Work Profile)", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "Plan B v0.4.0-poc.1: CloneX menjadi pengelola satu work profile " +
                                    "Android. Satu aplikasi hanya bisa punya satu salinan tambahan, " +
                                    "dan instalasi selalu minta konfirmasi sistem.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        item {
                            Card {
                                Column(Modifier.padding(16.dp)) {
                                    when {
                                        profileSupported == false -> {
                                            Text(
                                                "Tidak didukung perangkat ini",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                "Perangkat ini tidak punya fitur managed profile.",
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                        profileHandle != null -> {
                                            Text(
                                                if (profileQuiet) "Profil kerja dijeda"
                                                else "Profil kerja aktif (user ${WorkProfileManager.userIdOf(profileHandle!!)})",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                if (profileQuiet) "Aplikasi profil disembunyikan dan notifikasinya berhenti sampai dilanjutkan."
                                                else "CloneX adalah pengelola profil ini. Aplikasi di profil terisolasi dari profil utama.",
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                        else -> {
                                            Text(
                                                "Belum ada profil kerja",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                "Sistem akan membuat satu profil kerja dan CloneX menjadi " +
                                                    "pengelolanya. Satu profil per perangkat, satu salinan " +
                                                    "per aplikasi. Profil bisa dihapus kapan saja dari " +
                                                    "Setelan → Akun.",
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        profileMessage?.let { msg ->
                            item { Text(msg, style = MaterialTheme.typography.bodyMedium) }
                        }
                        if (profileHandle == null) {
                            item {
                                Button(
                                    onClick = { startProvisioning() },
                                    enabled = profileSupported == true && profileAllowed,
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Buat Profil Kerja") }
                            }
                            if (profileSupported == true && !profileAllowed) {
                                item {
                                    Text(
                                        "Provisioning tidak diizinkan saat ini — mungkin sudah ada " +
                                            "profil kerja lain atau pengelola perangkat di HP ini.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        } else {
                            item {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                val handle = profileHandle ?: return@launch
                                                val ok = withContext(Dispatchers.IO) {
                                                    WorkProfileManager.setProfileQuiet(
                                                        context, handle, !profileQuiet
                                                    )
                                                }
                                                if (ok) refreshProfile()
                                                else profileMessage = "Gagal mengubah mode jeda profil."
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text(if (profileQuiet) "Lanjutkan Profil" else "Jeda Profil") }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch { refreshProfile() }
                                            checkProfileInstances()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Muat ulang") }
                                }
                            }
                            item {
                                OutlinedButton(
                                    onClick = { WorkProfileManager.openRemoveProfileSettings(context) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Hapus Profil Kerja (via Setelan → Akun)") }
                            }
                            item {
                                Text(
                                    "Aplikasi di profil kerja (${profileApps.size})",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            if (profileApps.isEmpty()) {
                                item {
                                    Text(
                                        "Belum ada aplikasi di profil. Buka tab Apps lalu ketuk " +
                                            "\"Clone ke Profil\" pada aplikasi.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                items(profileApps, key = { it.component.flattenToString() }) { app ->
                                    val handle = profileHandle ?: return@items
                                    ProfileAppRow(
                                        app = app,
                                        profileHandle = handle,
                                        onLaunch = {
                                            scope.launch {
                                                val ok = withContext(Dispatchers.IO) {
                                                    WorkProfileManager.launchInProfile(
                                                        context, app.component, handle
                                                    )
                                                }
                                                if (!ok) profileMessage = "Gagal meluncurkan ${app.label} di profil."
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        item { Text("Status fitur") }
                        item {
                            StatusLine(
                                "Pemisahan data (OS-level)",
                                if (profileHandle != null) "Aktif (Work Profile)" else "Belum tersedia"
                            )
                        }
                        item { StatusLine("Salinan per aplikasi", "Maks. 1") }
                        item { StatusLine("Multi-instance runtime", "Tidak (batas OS)") }
                        item { StatusLine("Instalasi ke profil", "Dialog konfirmasi sistem") }
                        item { StatusLine("Pemindaian aplikasi", "Aktif") }
                        item { StatusLine("Import APK", "Aktif") }
                        item { StatusLine("Daftar instance", "Tersimpan (Room)") }
                    }
                }
                3 -> {
                    Text("Import APK", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Pilih file .apk, .apks, atau .xapk. CloneX hanya membaca nama, paket, " +
                            "versi, dan ikonnya — file tidak diinstal, tidak dijalankan, dan " +
                            "tidak diubah.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            apkPicker.launch(
                                arrayOf("application/vnd.android.package-archive", "*/*")
                            )
                        },
                        enabled = !importing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (importing) "Mengimpor…" else "Pilih file APK")
                    }
                    if (importing) {
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    importError?.let { error ->
                        Spacer(Modifier.height(8.dp))
                        Text(error, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(12.dp))
                    if (imported.isEmpty()) {
                        EmptyState("Belum ada APK yang diimpor.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(imported, key = { it.id }) { apk ->
                                ImportedApkCard(
                                    apk = apk,
                                    onCreateInstance = {
                                        scope.launch {
                                            val count = records.count { it.sourcePackage == apk.packageName }
                                            repository.create(
                                                sourcePackage = apk.packageName,
                                                sourceVersion = apk.versionName,
                                                displayName = "${apk.label} (Clone ${count + 1})"
                                            )
                                            selectedTab = 1
                                        }
                                    },
                                    onDelete = {
                                        scope.launch {
                                            importRepository.delete(apk.id, apk.iconPath)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(appCount: Int, cloneCount: Int) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Aplikasi terdeteksi", style = MaterialTheme.typography.labelMedium)
                Text("$appCount", style = MaterialTheme.typography.headlineMedium)
            }
            Column {
                Text("Instance dibuat", style = MaterialTheme.typography.labelMedium)
                Text("$cloneCount", style = MaterialTheme.typography.headlineMedium)
            }
        }
    }
}

@Composable
private fun AppRow(
    app: InstalledApp,
    onOpen: () -> Unit,
    onCreate: () -> Unit,
    onCloneToProfile: (() -> Unit)? = null
) {
    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                if (app.isSystem) Text("Aplikasi sistem", style = MaterialTheme.typography.labelSmall)
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onOpen) { Text("Buka") }
                Button(onClick = onCreate) { Text("Buat instance") }
                if (onCloneToProfile != null) {
                    OutlinedButton(onClick = onCloneToProfile) { Text("Clone ke Profil") }
                }
            }
        }
    }
}

/** Decodes a downscaled thumbnail from a content:// URI on the IO dispatcher. */
private suspend fun loadIconBitmap(context: android.content.Context, uriString: String): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(uriString)
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val target = 192
            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / sample > target) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

@Composable
private fun InstanceCard(
    record: CloneInstance,
    onRename: () -> Unit,
    onPickIcon: () -> Unit,
    onDelete: () -> Unit,
    onLaunchProfile: (() -> Unit)? = null,
    onCheckProfile: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var bitmap by remember(record.iconUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(record.iconUri) {
        bitmap = record.iconUri?.let { loadIconBitmap(context, it) }
    }

    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Custom icon thumbnail, or a letter placeholder.
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "Ikon ${record.displayName}",
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                )
            } else {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        record.displayName.firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(record.displayName, style = MaterialTheme.typography.titleMedium)
                Text(record.sourcePackage, style = MaterialTheme.typography.bodySmall)
                Text(
                    "ID: ${record.id.take(8)} • ${record.state}" +
                        (record.sourceVersion?.let { " • v$it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall
                )
                if (record.engineId == WorkProfileManager.ENGINE_ID) {
                    Text(
                        "Work Profile" +
                            (record.profileUserId?.let { " • user $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                if (onLaunchProfile != null) {
                    Button(onClick = onLaunchProfile) { Text("Jalankan") }
                }
                if (onCheckProfile != null) {
                    TextButton(onClick = onCheckProfile) { Text("Periksa") }
                }
                TextButton(onClick = onRename) { Text("Ubah nama") }
                TextButton(onClick = onPickIcon) { Text("Ikon") }
                TextButton(onClick = onDelete) { Text("Hapus daftar") }
            }
        }
    }
}

@Composable
private fun ImportedApkCard(
    apk: ImportedApk,
    onCreateInstance: () -> Unit,
    onDelete: () -> Unit
) {
    var bitmap by remember(apk.iconPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(apk.iconPath) {
        bitmap = apk.iconPath?.let { loadFileBitmap(it) }
    }

    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Extracted APK icon, or a letter placeholder.
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "Ikon ${apk.label}",
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                )
            } else {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        apk.label.firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(apk.label, style = MaterialTheme.typography.titleMedium)
                Text(apk.packageName, style = MaterialTheme.typography.bodySmall)
                Text(
                    (apk.versionName?.let { "v$it" } ?: "versi tidak diketahui") +
                        (if (apk.isSplit) " • Split • ${apk.splitCount} APK" else " • APK tunggal"),
                    style = MaterialTheme.typography.labelSmall
                )
                Text(apk.fileName, style = MaterialTheme.typography.labelSmall)
            }
            Column(horizontalAlignment = Alignment.End) {
                Button(onClick = onCreateInstance) { Text("Buat instance") }
                TextButton(onClick = onDelete) { Text("Hapus") }
            }
        }
    }
}

/** Decodes a downscaled thumbnail from a PNG file path on the IO dispatcher. */
private suspend fun loadFileBitmap(path: String): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val target = 192
            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / sample > target) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)
        }.getOrNull()
    }

/** One launchable app inside the work profile, with its badged (briefcase) icon. */
@Composable
private fun ProfileAppRow(
    app: WorkProfileManager.ProfileApp,
    profileHandle: UserHandle,
    onLaunch: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(app.component) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(app.component) {
        bitmap = withContext(Dispatchers.IO) {
            WorkProfileManager.getBadgedAppIcon(context, profileHandle, app.component)
                ?.let { drawableToBitmap(it) }
        }
    }

    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "Ikon ${app.label}",
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                )
            } else {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        app.label.firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = onLaunch) { Text("Jalankan") }
        }
    }
}

/** Renders any Drawable into a Bitmap for Compose display. */
private fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is android.graphics.drawable.BitmapDrawable) {
        drawable.bitmap?.let { return it }
    }
    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 96
    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 96
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, width, height)
    drawable.draw(canvas)
    return bitmap
}

@Composable
private fun StatusLine(title: String, status: String) {
    ListItem(
        headlineContent = { Text(title) },
        trailingContent = { Text(status, color = MaterialTheme.colorScheme.secondary) }
    )
}

@Composable
private fun EmptyState(message: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
