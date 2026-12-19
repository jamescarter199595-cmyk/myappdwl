package com.videograbber.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.File

/** Puts a finished file in its final place: the folder the user chose (SD card etc.) or the gallery/Downloads. */
object Publisher {
    class Saved(val name: String, val uri: String, val mime: String)

    private val MIMES = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm",
        "mov" to "video/quicktime", "ts" to "video/mp2t", "flv" to "video/x-flv", "avi" to "video/x-msvideo",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "opus" to "audio/ogg",
        "ogg" to "audio/ogg", "wav" to "audio/x-wav", "flac" to "audio/flac",
        "pdf" to "application/pdf",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    )

    fun mimeFor(ext: String): String = MIMES[ext.lowercase()] ?: "application/octet-stream"

    fun publish(ctx: Context, f: File, relDir: String): Saved {
        val mime = mimeFor(f.extension)
        val tree = ctx.getSharedPreferences("vg", Context.MODE_PRIVATE).getString("treeUri", null)
        if (tree != null) {
            try {
                return toTree(ctx, tree, f, relDir, mime)
            } catch (e: Exception) {
                DownloadState.log("⚠ Chosen folder not usable (${e.message}) — saved to default location instead")
            }
        }
        return toMediaStore(ctx, f, relDir, mime)
    }

    private fun toTree(ctx: Context, tree: String, f: File, relDir: String, mime: String): Saved {
        var dir = DocumentFile.fromTreeUri(ctx, Uri.parse(tree))
            ?: throw IllegalStateException("folder not found")
        if (!dir.canWrite()) throw IllegalStateException("no write permission")
        for (seg in relDir.split('/').filter { it.isNotBlank() }) {
            dir = dir.findFile(seg)?.takeIf { it.isDirectory }
                ?: dir.createDirectory(seg)
                ?: throw IllegalStateException("cannot create folder $seg")
        }
        // octet-stream keeps the exact file name (with extension) on every provider
        val doc = dir.createFile("application/octet-stream", f.name)
            ?: throw IllegalStateException("cannot create file")
        ctx.contentResolver.openOutputStream(doc.uri)!!.use { out ->
            f.inputStream().use { it.copyTo(out) }
        }
        return Saved(doc.name ?: f.name, doc.uri.toString(), mime)
    }

    private fun toMediaStore(ctx: Context, f: File, relDir: String, mime: String): Saved {
        val (collection, base) = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies"
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download"
        }
        val path = listOf(base, "VideoGrabber", relDir.trim('/'))
            .filter { it.isNotBlank() }.joinToString("/")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(collection, values) ?: throw IllegalStateException("MediaStore insert failed")
        r.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        r.update(uri, values, null, null)
        return Saved(f.name, uri.toString(), mime)
    }
}
