package com.youssef.snap

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.File

object MediaExport {

    private val tempFormatFile = Regex("\\.f\\d+\\.")

    private fun mimeFor(ext: String): String? = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        else -> null
    }

    /** Saves finished media to the chosen folder, or to Movies/Snap and Music/Snap if none is chosen. */
    fun exportAll(context: Context, root: File, treeUri: String?): Pair<Int, Long> =
        if (treeUri != null) exportToFolder(context, root, Uri.parse(treeUri))
        else exportToGallery(context, root)

    private fun exportToGallery(context: Context, root: File): Pair<Int, Long> {
        val resolver = context.contentResolver
        var count = 0
        var bytes = 0L

        root.walkTopDown().filter { it.isFile }.forEach { file ->
            if (tempFormatFile.containsMatchIn(file.name)) return@forEach
            val mime = mimeFor(file.extension) ?: return@forEach
            val isVideo = mime.startsWith("video")

            val collection = if (isVideo)
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

            val base = if (isVideo) "Movies/Snap" else "Music/Snap"
            val sub = file.parentFile?.relativeTo(root)?.path.orEmpty()
            val relPath = if (sub.isEmpty()) base else "$base/$sub"

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(collection, values) ?: return@forEach
            try {
                resolver.openOutputStream(uri)!!.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                count++
                bytes += file.length()
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
            }
        }
        return Pair(count, bytes)
    }

    private fun exportToFolder(context: Context, root: File, treeUri: Uri): Pair<Int, Long> {
        val base = DocumentFile.fromTreeUri(context, treeUri)
        if (base == null || !base.canWrite()) return Pair(0, 0L)
        var count = 0
        var bytes = 0L

        root.walkTopDown().filter { it.isFile }.forEach { file ->
            if (tempFormatFile.containsMatchIn(file.name)) return@forEach
            val mime = mimeFor(file.extension) ?: return@forEach

            var dir: DocumentFile = base
            val sub = file.parentFile?.relativeTo(root)?.path.orEmpty()
            if (sub.isNotEmpty()) {
                for (part in sub.split("/")) {
                    val next = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part)
                    if (next == null) return@forEach
                    dir = next
                }
            }

            val target = dir.createFile(mime, file.name) ?: return@forEach
            try {
                context.contentResolver.openOutputStream(target.uri)!!.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                }
                count++
                bytes += file.length()
            } catch (e: Exception) {
                target.delete()
            }
        }
        return Pair(count, bytes)
    }
}