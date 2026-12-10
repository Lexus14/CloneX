package id.clonex.app.repository

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import id.clonex.app.data.ImportedApk
import id.clonex.app.data.ImportedApkDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Imports APK files picked through the Storage Access Framework (v0.3).
 *
 * Safe metadata reading only:
 * - the picked file is copied to the app cache, never moved or modified;
 * - metadata is read with PackageManager.getPackageArchiveInfo(), the
 *   APK is never installed and never executed;
 * - split packages (.apks / .xapk, which are ZIPs) are opened read-only,
 *   the base APK is extracted to cache just for metadata reading;
 * - the app icon is extracted to internal storage as a PNG for display.
 *
 * All error messages are in Indonesian for direct display in the UI.
 */
class ApkImportRepository(
    private val context: Context,
    private val dao: ImportedApkDao
) {

    /** Imported APK records, newest first. */
    val importedApks: Flow<List<ImportedApk>> = dao.getAll()

    /** Imports one picked file. Returns the stored record, or a failure with a readable reason. */
    suspend fun importApk(uri: Uri): Result<ImportedApk> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = readDisplayName(uri) ?: "file.apk"
            val lower = fileName.lowercase()
            if (!lower.endsWith(".apk") && !lower.endsWith(".apks") && !lower.endsWith(".xapk")) {
                throw IllegalArgumentException("File bukan APK (pilih file .apk, .apks, atau .xapk)")
            }

            // Keep read access to the picked file for later re-reads.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            val workDir = File(context.cacheDir, "apk-import").apply { mkdirs() }
            val copied = File(workDir, "import-${UUID.randomUUID()}")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(copied).use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("File tidak bisa dibaca")

            try {
                val isSplit = lower.endsWith(".apks") || lower.endsWith(".xapk") || isZip(copied)
                var baseFile: File? = null
                try {
                    val (apkFile, splitCount) = if (isSplit) {
                        extractBaseApk(copied, workDir).also { baseFile = it.first }
                    } else {
                        copied to 1
                    }
                    val fresh = readMetadata(apkFile, fileName, uri.toString(), isSplit, splitCount)
                    // Re-importing the same package updates its record instead of duplicating it.
                    val existing = dao.getByPackage(fresh.packageName)
                    val record = if (existing != null) {
                        existing.iconPath?.takeIf { it != fresh.iconPath }
                            ?.let { runCatching { File(it).delete() } }
                        fresh.copy(id = existing.id)
                    } else {
                        fresh
                    }
                    dao.upsert(record)
                    record
                } finally {
                    baseFile?.let { runCatching { it.delete() } }
                }
            } finally {
                // Temp copies are only needed during the import itself.
                runCatching { copied.delete() }
            }
        }
    }

    /** Deletes an imported record and its stored icon file. */
    suspend fun delete(id: String, iconPath: String?) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
        iconPath?.let { runCatching { File(it).delete() } }
    }

    private fun readDisplayName(uri: Uri): String? {
        if (uri.scheme != "content") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun isZip(file: File): Boolean {
        if (file.length() < 4) return false
        val magic = ByteArray(4)
        file.inputStream().use { it.read(magic) }
        return magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()
    }

    /**
     * Opens a split package read-only and extracts the base APK to cache.
     * Returns the extracted base APK file and how many .apk entries the ZIP holds.
     */
    private fun extractBaseApk(zipFile: File, workDir: File): Pair<File, Int> {
        ZipFile(zipFile).use { zip ->
            val apkEntries = zip.entries().toList()
                .filter { !it.isDirectory && it.name.lowercase().endsWith(".apk") }
            if (apkEntries.isEmpty()) {
                throw IllegalArgumentException("File ZIP tidak berisi APK")
            }
            // Prefer an entry literally named base.apk; otherwise the largest APK.
            val base = apkEntries.firstOrNull {
                it.name.substringAfterLast('/').equals("base.apk", ignoreCase = true)
            } ?: apkEntries.maxByOrNull { it.size }!!
            val out = File(workDir, "base-${UUID.randomUUID()}.apk")
            zip.getInputStream(base).use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output) }
            }
            return out to apkEntries.size
        }
    }

    private fun readMetadata(
        apkFile: File,
        fileName: String,
        sourceUri: String,
        isSplit: Boolean,
        splitCount: Int
    ): ImportedApk {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_META_DATA)
        } ?: throw IllegalArgumentException("File bukan APK yang valid")

        val appInfo = info.applicationInfo
            ?: throw IllegalArgumentException("File bukan APK yang valid")
        // Point the archive info at the file so label and icon can load.
        appInfo.sourceDir = apkFile.absolutePath
        appInfo.publicSourceDir = apkFile.absolutePath

        val packageName = appInfo.packageName
        if (packageName.isBlank()) throw IllegalArgumentException("File bukan APK yang valid")
        val label = runCatching { appInfo.loadLabel(pm).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        val iconPath = runCatching { appInfo.loadIcon(pm) }
            .getOrNull()?.let { saveIcon(it, packageName) }

        return ImportedApk(
            id = UUID.randomUUID().toString(),
            packageName = packageName,
            label = label,
            versionName = info.versionName,
            versionCode = versionCode,
            fileName = fileName,
            sourceUri = sourceUri,
            isSplit = isSplit,
            splitCount = splitCount,
            iconPath = iconPath,
            importedAt = System.currentTimeMillis()
        )
    }

    /** Saves an APK icon as a PNG in internal storage. Icon failure never fails the import. */
    private fun saveIcon(drawable: Drawable, packageName: String): String? {
        return runCatching {
            val size = 192
            val bitmap = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                drawable.bitmap
            } else {
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bmp ->
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)
                }
            }
            val dir = File(context.filesDir, "apk-icons").apply { mkdirs() }
            val safe = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val out = File(dir, "$safe-${UUID.randomUUID()}.png")
            FileOutputStream(out).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            out.absolutePath
        }.getOrNull()
    }
}
