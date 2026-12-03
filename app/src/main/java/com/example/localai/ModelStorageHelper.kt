package com.example.localai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import java.io.File
import java.util.Locale

data class OpenedModelHandle(
    val displayName: String,
    val sizeFormatted: String,
    val nativePath: String,
    val pfd: ParcelFileDescriptor?,
    val diagnosticError: String? = null
)

object ModelStorageHelper {
    private const val PREFS_NAME = "local_ai_prefs"
    private const val KEY_LAST_URI = "last_model_uri"

    fun saveLastModelUri(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_URI, uri.toString())
            .apply()
    }

    fun getLastModelUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun clearLastModelUri(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LAST_URI)
            .apply()
    }

    private fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val pkgIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val opened = runCatching {
            context.startActivity(pkgIntent)
            true
        }.getOrDefault(false)

        if (!opened) {
            runCatching {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
            }
        }
    }

    private fun findDirectFile(
        context: Context,
        uri: Uri,
        displayName: String?,
        dataColumnPath: String?
    ): File? {
        val extDir = Environment.getExternalStorageDirectory()
        val candidates = LinkedHashSet<File>()

        if (!dataColumnPath.isNullOrBlank() && dataColumnPath.startsWith("/")) {
            candidates.add(File(dataColumnPath))
        }

        if ("file".equals(uri.scheme, ignoreCase = true) && !uri.path.isNullOrBlank()) {
            candidates.add(File(uri.path!!))
        }

        try {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val docId = DocumentsContract.getDocumentId(uri)
                if (docId.startsWith("raw:")) {
                    candidates.add(File(docId.removePrefix("raw:")))
                } else if (uri.authority == "com.android.externalstorage.documents") {
                    val parts = docId.split(":")
                    if (parts.size == 2 && parts[0].equals("primary", ignoreCase = true)) {
                        candidates.add(File(extDir, parts[1]))
                    }
                }
            }
        } catch (_: Exception) {
        }

        val rawPath = uri.path.orEmpty()
        if (rawPath.contains("/storage/emulated/")) {
            val idx = rawPath.indexOf("/storage/emulated/")
            candidates.add(File(rawPath.substring(idx)))
        }
        if (rawPath.startsWith("/external_files/")) {
            candidates.add(File(extDir, rawPath.removePrefix("/external_files/")))
        }

        val cleanName = displayName?.substringAfterLast('/')?.trim().orEmpty()
        if (cleanName.isNotEmpty()) {
            candidates.add(File(extDir, "AI_Models/$cleanName"))
            candidates.add(File(extDir, "Download/$cleanName"))
            candidates.add(File(extDir, cleanName))
        }

        return candidates.firstOrNull { it.exists() && it.isFile }
    }

    fun resolveDirectPath(context: Context, uri: Uri): String? {
        val f = findDirectFile(context, uri, uri.lastPathSegment, null)
        return if (f != null && f.canRead()) f.absolutePath else null
    }

    fun openModelDescriptor(context: Context, uri: Uri): OpenedModelHandle? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            openAllFilesAccessSettings(context)
            return OpenedModelHandle(
                displayName = uri.lastPathSegment ?: "model.gguf",
                sizeFormatted = "",
                nativePath = "",
                pfd = null,
                diagnosticError = "فعّل خيار (السماح بالوصول لإدارة جميع الملفات) من الشاشة التي فتحت الآن، ثم ارجع واختر النموذج."
            )
        }

        val resolver = context.contentResolver
        var displayName = uri.lastPathSegment ?: "model.gguf"
        var sizeBytes = -1L
        var dataColumnPath: String? = null

        runCatching {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (cursor.moveToFirst()) {
                    if (nameIdx != -1) displayName = cursor.getString(nameIdx) ?: displayName
                    if (sizeIdx != -1) sizeBytes = cursor.getLong(sizeIdx)
                    if (dataIdx != -1) dataColumnPath = cursor.getString(dataIdx)
                }
            }
        }

        val directFile = findDirectFile(context, uri, displayName, dataColumnPath)
        if (directFile != null) {
            if (sizeBytes <= 0) sizeBytes = directFile.length()
            return OpenedModelHandle(
                displayName = directFile.name,
                sizeFormatted = formatSize(sizeBytes),
                nativePath = directFile.absolutePath,
                pfd = null
            )
        }

        val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
        return OpenedModelHandle(
            displayName = displayName,
            sizeFormatted = formatSize(sizeBytes),
            nativePath = "/proc/self/fd/${pfd.fd}",
            pfd = pfd
        )
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "حجم غير معروف"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
