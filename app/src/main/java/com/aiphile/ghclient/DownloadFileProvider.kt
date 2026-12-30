package com.aiphile.ghclient

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/** 只读文件提供者：把应用下载目录里的文件授权给系统查看器打开 */
class DownloadFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("no context")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("no name")
        val dir = DownloadStore.ensureDir(ctx)
        val file = File(dir, name)
        if (!file.exists() || !file.canonicalPath.startsWith(dir.canonicalPath)) throw FileNotFoundException(name)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment ?: return "*/*"
        return guessMime(name)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        fun guessMime(name: String): String {
            val lower = name.lowercase()
            return when {
                lower.endsWith(".apk") -> "application/vnd.android.package-archive"
                lower.endsWith(".zip") -> "application/zip"
                lower.endsWith(".gz") || lower.endsWith(".tgz") -> "application/gzip"
                lower.endsWith(".pdf") -> "application/pdf"
                lower.endsWith(".png") -> "image/png"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                lower.endsWith(".gif") -> "image/gif"
                lower.endsWith(".webp") -> "image/webp"
                lower.endsWith(".svg") -> "image/svg+xml"
                lower.endsWith(".txt") || lower.endsWith(".md") -> "text/plain"
                lower.endsWith(".json") -> "application/json"
                lower.endsWith(".mp4") -> "video/mp4"
                lower.endsWith(".mp3") -> "audio/mpeg"
                else -> "*/*"
            }
        }
    }
}