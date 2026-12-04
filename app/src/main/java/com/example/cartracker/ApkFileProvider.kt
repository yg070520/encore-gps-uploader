package com.example.cartracker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * 最小化的 ContentProvider：把 cache/apk 下下载好的安装包以 content:// 形式
 * 交给系统安装器（Android 7+ 不允许直接传 file:// 给别的应用）。
 */
class ApkFileProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.example.cartracker.apk"
        private const val APK_DIR = "apk"

        fun apkDir(context: Context): File = File(context.cacheDir, APK_DIR)

        fun uriFor(file: File): Uri = Uri.Builder()
            .scheme("content")
            .authority(AUTHORITY)
            .appendPath(file.name)
            .build()
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = resolve(uri) ?: throw FileNotFoundException("No apk for $uri")
        if (!file.exists()) throw FileNotFoundException("No apk for $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolve(uri) ?: return null
        if (!file.exists()) return null
        val columns = projection ?: arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
        )
        val cursor = MatrixCursor(columns, 1)
        val row = arrayOfNulls<Any>(columns.size)
        columns.forEachIndexed { index, column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> row[index] = file.name
                OpenableColumns.SIZE -> row[index] = file.length()
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    private fun resolve(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (name.isEmpty() || name.contains("/") || name.contains("..")) return null
        val context = context ?: return null
        return File(apkDir(context), name)
    }
}
