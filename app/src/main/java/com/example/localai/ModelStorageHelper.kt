package com.example.localai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.util.Locale

data class OpenedModelHandle(
    val displayName: String,
    val sizeFormatted: String,
    val nativePath: String,
    val pfd: ParcelFileDescriptor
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

    fun openModelDescriptor(context: Context, uri: Uri): OpenedModelHandle? {
        val resolver = context.contentResolver
        var displayName = uri.lastPathSegment ?: "model.gguf"
        var sizeBytes = -1L

        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx != -1) displayName = cursor.getString(nameIdx) ?: displayName
                if (sizeIdx != -1) sizeBytes = cursor.getLong(sizeIdx)
            }
        }

        val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
        val nativePath = "/proc/self/fd/${pfd.fd}"

        return OpenedModelHandle(
            displayName = displayName,
            sizeFormatted = formatSize(sizeBytes),
            nativePath = nativePath,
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
