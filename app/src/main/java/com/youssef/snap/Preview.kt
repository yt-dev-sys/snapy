package com.youssef.snap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A quick look at a video: title, channel and thumbnail, without starting yt-dlp. */
data class Preview(val title: String, val channel: String, val thumbUrl: String)

object PreviewFetcher {
    private val ID_REGEX = Regex("(?:youtu\\.be/|[?&]v=|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})")

    suspend fun fetch(url: String): Preview? = withContext(Dispatchers.IO) {
        try {
            val api = "https://www.youtube.com/oembed?format=json&url=" +
                    URLEncoder.encode(url, "UTF-8")
            val conn = URL(api).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            if (conn.responseCode != 200) return@withContext null

            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val title = json.optString("title")
            if (title.isEmpty()) return@withContext null

            val id = ID_REGEX.find(url)?.groupValues?.get(1)
            val thumb = if (id != null) "https://i.ytimg.com/vi/$id/mqdefault.jpg"
            else json.optString("thumbnail_url")
            Preview(title, json.optString("author_name"), thumb)
        } catch (e: Exception) {
            null
        }
    }
}