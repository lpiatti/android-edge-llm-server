package com.edge.llm.server.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.edge.llm.server.model.ModelManager
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import java.io.File

object UriHelper {

    /**
     * Resolves a Content URI (from ACTION_OPEN_DOCUMENT) to an absolute file path strictly zero-copy.
     * Never duplicates multi-GB model files into internal app cache.
     */
    fun resolveUriToPath(context: Context, uri: Uri): String? {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            return uri.path
        }

        var resolvedPath: String? = null

        try {
            val projection = arrayOf(MediaStore.MediaColumns.DATA)
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val columnIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (columnIndex != -1) {
                        resolvedPath = cursor.getString(columnIndex)
                    }
                }
            }
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.UI, "UriHelper: Querying _data failed: ${e.message}")
        }

        if (resolvedPath != null && File(resolvedPath!!).exists()) {
            return resolvedPath
        }

        if (DocumentsContract.isDocumentUri(context, uri)) {
            val docId = DocumentsContract.getDocumentId(uri)
            if (uri.authority == "com.android.externalstorage.documents") {
                val split = docId.split(":")
                if (split.size >= 2) {
                    val type = split[0]
                    val relativePath = split[1]
                    resolvedPath = if ("primary".equals(type, ignoreCase = true)) {
                        "/storage/emulated/0/$relativePath"
                    } else {
                        "/storage/$type/$relativePath"
                    }
                }
            } else if (uri.authority == "com.android.providers.downloads.documents") {
                if (docId.startsWith("raw:")) {
                    resolvedPath = docId.substring(4)
                } else {
                    val contentUri = Uri.parse("content://downloads/public_downloads/$docId")
                    resolvedPath = queryDataColumn(context, contentUri, null, null)
                }
            }
        }

        if (resolvedPath != null && File(resolvedPath!!).exists()) {
            return resolvedPath
        }

        // Zero-copy match by display name + file size inside local model directories
        var displayName = ""
        var fileSize = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    if (nameIndex != -1) displayName = cursor.getString(nameIndex) ?: ""
                    val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (sizeIndex != -1) fileSize = cursor.getLong(sizeIndex)
                }
            }
        } catch (_: Exception) {}

        if (displayName.isNotBlank()) {
            val match = ModelManager.listLocalModels().firstOrNull { file ->
                file.name == displayName && (fileSize <= 0 || file.length() == fileSize)
            }
            if (match != null) {
                ServerConsole.log(LogCategory.UI, "UriHelper: Zero-copy match found at ${match.absolutePath}")
                return match.absolutePath
            }
        }

        ServerConsole.log(
            LogCategory.UI,
            "UriHelper: Cannot resolve direct path for '$displayName' without copying. Move the .litertlm file into /sdcard/Download/llm-server/models/ and tap Refresh."
        )
        return null
    }

    private fun queryDataColumn(context: Context, uri: Uri, selection: String?, selectionArgs: Array<String>?): String? {
        val projection = arrayOf("_data")
        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val columnIndex = cursor.getColumnIndexOrThrow("_data")
                    return cursor.getString(columnIndex)
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
