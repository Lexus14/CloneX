package id.clonex.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
}

class MainActivity : ComponentActivity() {

    private val repository: CloneRepository by lazy {
        CloneRepository(CloneDatabase.getInstance(this).cloneDao())
    }

    private val importRepository: ApkImportRepository by lazy {
        ApkImportRepository(this, CloneDatabase.getInstance(this).importedApkDao())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CloneXTheme {
                CloneXScreen(
                    repository = repository,
                    importRepository = importRepository,
                    loadApps = { loadLaunchableApps() },
                    launchOriginal = { packageName -> launchOriginal(packageName) },
                    sourceVersion = { packageName -> readSourceVersion(packageName) }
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
    loadApps: suspend () -> List<InstalledApp>,
    launchOriginal: (String) -> Unit,
    sourceVersion: suspend (String) -> String?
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
                        Text("Hybrid Performance • v0.3", style = MaterialTheme.typography.labelSmall)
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
                                    }
                                )
                            }
                        }
                    }
                }
                1 -> {
                    Text("Instance terdaftar", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Ini masih daftar konfigurasi instance, belum menjalankan aplikasi virtual. " +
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
                                        scope.launch { repository.delete(record.id) }
                                    }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    Text("Virtualization Engine", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    Card {
                        Column(Modifier.padding(16.dp)) {
                            Text("Engine belum terintegrasi", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "CloneX v0.3 hanya memindai aplikasi, mengimpor APK, dan mengelola " +
                                    "metadata instance yang tersimpan. VirtualApp/engine lain perlu " +
                                    "audit lisensi, kompatibilitas Android, keamanan, dan integrasi " +
                                    "sebelum aplikasi hasil clone dapat dijalankan.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Status fitur")
                    StatusLine("Pemindaian aplikasi", "Aktif")
                    StatusLine("Import APK", "Aktif")
                    StatusLine("Daftar instance", "Tersimpan (Room)")
                    StatusLine("Pemisahan data virtual", "Belum tersedia")
                    StatusLine("Multi-instance runtime", "Belum tersedia")
                    StatusLine("Export APK hasil clone", "Belum tersedia")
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
private fun AppRow(app: InstalledApp, onOpen: () -> Unit, onCreate: () -> Unit) {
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
    onDelete: () -> Unit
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
            }
            Column(horizontalAlignment = Alignment.End) {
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
