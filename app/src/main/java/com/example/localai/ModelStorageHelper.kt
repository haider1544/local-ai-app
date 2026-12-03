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
import java.io.FileOutputStream
import java.util.Locale

data class OpenedModelHandle(val displayName: String, val sizeFormatted: String, val nativePath: String, val pfd: ParcelFileDescriptor?, val diagnosticError: String? = null)

object ModelStorageHelper {
    private const val PREFS_NAME = "local_ai_prefs"
    private const val KEY_LAST_URI = "last_model_uri"
    private const val KEY_LAST_MMPROJ_URI = "last_mmproj_uri"

    fun saveLastModelUri(context: Context, uri: Uri) { persistUri(context, uri); context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_LAST_URI, uri.toString()).apply() }
    fun getLastModelUri(context: Context): Uri? = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LAST_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
    fun clearLastModelUri(context: Context) { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_LAST_URI).apply() }

    fun saveLastMmprojUri(context: Context, uri: Uri) { persistUri(context, uri); context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_LAST_MMPROJ_URI, uri.toString()).apply() }
    fun getLastMmprojUri(context: Context): Uri? = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LAST_MMPROJ_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
    fun clearLastMmprojUri(context: Context) { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_LAST_MMPROJ_URI).apply() }

    private fun persistUri(context: Context, uri: Uri) { runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }

    fun copyImageToInternalStorage(context: Context, uri: Uri): String? = runCatching {
        val dir = File(context.filesDir, "chat_images").apply { if (!exists()) mkdirs() }
        val dest = File(dir, "img_${System.currentTimeMillis()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
        if (dest.exists() && dest.length() > 0) dest.absolutePath else null
    }.getOrNull()

    private fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val pkgIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(pkgIntent); true }.getOrDefault(false)) {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun findDirectFile(context: Context, uri: Uri, displayName: String?, dataPath: String?): File? {
        val extDir = Environment.getExternalStorageDirectory()
        val list = LinkedHashSet<File>()
        if (!dataPath.isNullOrBlank() && dataPath.startsWith("/")) list.add(File(dataPath))
        if ("file".equals(uri.scheme, true) && !uri.path.isNullOrBlank()) list.add(File(uri.path!!))
        runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val docId = DocumentsContract.getDocumentId(uri)
                if (docId.startsWith("raw:")) list.add(File(docId.removePrefix("raw:")))
                else if (uri.authority == "com.android.externalstorage.documents") {
                    val parts = docId.split(":")
                    if (parts.size == 2 && parts[0].equals("primary", true)) list.add(File(extDir, parts[1]))
                }
            }
        }
        val rawPath = uri.path.orEmpty()
        if (rawPath.contains("/storage/emulated/")) list.add(File(rawPath.substring(rawPath.indexOf("/storage/emulated/"))))
        if (rawPath.startsWith("/external_files/")) list.add(File(extDir, rawPath.removePrefix("/external_files/")))
        val clean = displayName?.substringAfterLast('/')?.trim().orEmpty()
        if (clean.isNotEmpty()) {
            list.add(File(extDir, "AI_Models/$clean"))
            list.add(File(extDir, "Download/$clean"))
            list.add(File(extDir, clean))
        }
        return list.firstOrNull { it.exists() && it.isFile }
    }

    fun openModelDescriptor(context: Context, uri: Uri): OpenedModelHandle? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            openAllFilesAccessSettings(context)
            return OpenedModelHandle(uri.lastPathSegment ?: "model.gguf", "", "", null, "فعّل خيار (السماح بالوصول لإدارة جميع الملفات) من الشاشة التي فتحت الآن، ثم ارجع واختر الملف.")
        }
        var name = uri.lastPathSegment ?: "model.gguf"
        var size = -1L
        var dataPath: String? = null
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                val dIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (c.moveToFirst()) {
                    if (nIdx != -1) name = c.getString(nIdx) ?: name
                    if (sIdx != -1) size = c.getLong(sIdx)
                    if (dIdx != -1) dataPath = c.getString(dIdx)
                }
            }
        }
        val direct = findDirectFile(context, uri, name, dataPath)
        if (direct != null) {
            if (size <= 0) size = direct.length()
            return OpenedModelHandle(direct.name, formatSize(size), direct.absolutePath, null)
        }
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        return OpenedModelHandle(name, formatSize(size), "/proc/self/fd/${pfd.fd}", pfd)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "حجم غير معروف"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) String.format(Locale.US, "%.2f GB", gb) else String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
