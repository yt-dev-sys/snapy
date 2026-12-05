package com.youssef.snap

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Loads a thumbnail from the cache, downloading it the first time. */
object Thumbs {
    suspend fun load(context: Context, url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        if (url.isEmpty()) return@withContext null
        val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
        val file = File(dir, "${url.hashCode()}.jpg")
        try {
            if (!file.exists() || file.length() == 0L) {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.inputStream.use { input ->
                    file.outputStream().use { out -> input.copyTo(out) }
                }
            }
            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        } catch (e: Exception) {
            file.delete()
            null
        }
    }
}