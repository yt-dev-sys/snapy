package com.youssef.snap

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class MediaInfo(
    val title: String,
    val isPlaylist: Boolean,
    val count: Int,
    val heights: List<Int>,
    val thumbUrl: String = "",
    val durationSeconds: Long = 0L,
    val sizeByHeight: Map<Int, Long> = emptyMap(),
    val audioBytes: Long = 0L
) {
    /** Rough download size for a quality choice, or 0 if unknown (playlists). */
    fun estimateBytes(quality: Int): Long = when {
        isPlaylist -> 0L
        quality == Quality.AUDIO -> audioBytes
        quality == Quality.BEST -> sizeByHeight.maxByOrNull { it.key }?.value ?: 0L
        else -> sizeByHeight[quality] ?: 0L
    }
}

object Quality {
    const val AUDIO = 0
    const val BEST = -1
    val PLAYLIST_CHOICES = listOf(2160, 1440, 1080, 720, 480, 360)

    fun label(q: Int): String = when (q) {
        AUDIO -> "MP3"
        BEST -> "Best"
        else -> "${q}p"
    }
}

object Downloader {
    const val TASK_ID = "ytdl-task"

    private fun hasCodec(s: String) = s.isNotEmpty() && s != "none" && s != "null"

    private fun thumbFor(id: String, fallback: String): String = when {
        id.length == 11 -> "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        fallback.startsWith("http") -> fallback
        else -> ""
    }

    suspend fun fetchInfo(context: Context, url: String, wholePlaylist: Boolean): MediaInfo =
        withContext(Dispatchers.IO) {
            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--flat-playlist")
                addOption(if (wholePlaylist) "--yes-playlist" else "--no-playlist")
                Cookies.file(context)?.let { addOption("--cookies", it.absolutePath) }
            }
            val out = YoutubeDL.getInstance().execute(request).out
            val json = JSONObject(out.trim())
            val title = json.optString("title", "Unknown title")

            if (json.optString("_type") == "playlist") {
                val entries = json.optJSONArray("entries")
                var total = 0L
                var firstId = ""
                if (entries != null) {
                    for (i in 0 until entries.length()) {
                        val e = entries.optJSONObject(i) ?: continue
                        if (firstId.isEmpty()) firstId = e.optString("id")
                        total += e.optDouble("duration", 0.0).toLong()
                    }
                }
                MediaInfo(
                    title = title,
                    isPlaylist = true,
                    count = entries?.length() ?: 0,
                    heights = emptyList(),
                    thumbUrl = thumbFor(firstId, ""),
                    durationSeconds = total
                )
            } else {
                val heights = mutableSetOf<Int>()
                val videoBest =
                    mutableMapOf<Int, Pair<Long, Boolean>>()  // height -> (bytes, hasAudio)
                var audioBytes = 0L

                val formats = json.optJSONArray("formats")
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val h = f.optInt("height", 0)
                        val hasVideo = hasCodec(f.optString("vcodec", "none"))
                        val hasAudio = hasCodec(f.optString("acodec", "none"))
                        var size = f.optLong("filesize", 0L)
                        if (size <= 0L) size = f.optLong("filesize_approx", 0L)

                        if (h > 0 && hasVideo) {
                            heights.add(h)
                            val cur = videoBest[h]
                            if (cur == null || size > cur.first) videoBest[h] = size to hasAudio
                        } else if (!hasVideo && hasAudio) {
                            if (size > audioBytes) audioBytes = size
                        }
                    }
                }
                val sizeByHeight = videoBest.mapValues { (_, v) ->
                    v.first + (if (v.second) 0L else audioBytes)
                }

                MediaInfo(
                    title = title,
                    isPlaylist = false,
                    count = 1,
                    heights = heights.sortedDescending(),
                    thumbUrl = thumbFor(json.optString("id"), json.optString("thumbnail")),
                    durationSeconds = json.optDouble("duration", 0.0).toLong(),
                    sizeByHeight = sizeByHeight,
                    audioBytes = audioBytes
                )
            }
        }

    /** Downloads into outDir. processId lets us cancel this one download. */
    fun download(
        context: Context,
        url: String,
        isPlaylist: Boolean,
        quality: Int,
        outDir: File,
        processId: String,
        onProgress: (Float, Long, String) -> Unit
    ) {
        val request = YoutubeDLRequest(url).apply {
            Cookies.file(context)?.let { addOption("--cookies", it.absolutePath) }
            if (quality == Quality.AUDIO) {
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
            } else {
                val f = if (quality == Quality.BEST) "bv*+ba/b"
                else "bv*[height<=$quality]+ba/b[height<=$quality]"
                addOption("-f", f)
                addOption("--merge-output-format", "mp4")
            }
            if (isPlaylist) {
                addOption("--yes-playlist")
                addOption("--ignore-errors")
                addOption(
                    "-o",
                    "${outDir.absolutePath}/%(playlist_title).60s/%(playlist_index)03d - %(title).70s.%(ext)s"
                )
            } else {
                addOption("--no-playlist")
                addOption("-o", "${outDir.absolutePath}/%(title).80s.%(ext)s")
            }
        }
        YoutubeDL.getInstance().execute(request, processId) { progress, eta, line ->
            onProgress(progress, eta, line)
        }
    }
}