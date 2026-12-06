package com.youssef.snap

import android.content.Context
import android.os.SystemClock
import android.util.Log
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
    val audioBytes: Long = 0L,
    val infoPath: String = ""           // saved yt-dlp info, lets the download skip the lookup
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
    val DEFAULT_HEIGHTS = listOf(1080, 720, 480, 360)

    fun label(q: Int): String = when (q) {
        AUDIO -> "MP3"
        BEST -> "Best"
        else -> "${q}p"
    }

    /** Keeps a choice valid for a list of heights: the closest one at or below it. */
    fun snap(q: Int, heights: List<Int>): Int {
        if (q == BEST || q == AUDIO) return q
        return heights.filter { it <= q }.maxOrNull() ?: heights.minOrNull() ?: BEST
    }
}

/** Remembers recent lookups so the same link doesn't run yt-dlp twice. */
private object InfoCache {
    private const val TTL_MS = 30 * 60 * 1000L
    private val map = HashMap<String, Pair<Long, MediaInfo>>()

    @Synchronized
    fun get(key: String): MediaInfo? {
        val entry = map[key] ?: return null
        if (System.currentTimeMillis() - entry.first > TTL_MS) {
            map.remove(key)
            return null
        }
        return entry.second
    }

    @Synchronized
    fun put(key: String, info: MediaInfo) {
        if (map.size > 20) map.clear()
        map[key] = System.currentTimeMillis() to info
    }
}

object Downloader {
    private const val INFO_MAX_AGE_MS = 3 * 60 * 60 * 1000L   // stream links expire after a few hours

    private fun hasCodec(s: String) = s.isNotEmpty() && s != "none" && s != "null"

    private fun thumbFor(id: String, fallback: String): String = when {
        id.length == 11 -> "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        fallback.startsWith("http") -> fallback
        else -> ""
    }

    private fun saveInfoJson(context: Context, id: String, text: String): String {
        if (id.isEmpty()) return ""
        return try {
            val dir = File(context.cacheDir, "info").apply { mkdirs() }
            dir.listFiles()?.forEach {
                if (System.currentTimeMillis() - it.lastModified() > INFO_MAX_AGE_MS) it.delete()
            }
            val file = File(dir, "$id.json")
            file.writeText(text)
            file.absolutePath
        } catch (e: Exception) {
            ""
        }
    }

    suspend fun fetchInfo(context: Context, url: String, wholePlaylist: Boolean): MediaInfo =
        withContext(Dispatchers.IO) {
            val key = "$url|$wholePlaylist|${Cookies.isSignedIn(context)}"
            InfoCache.get(key)?.let {
                Log.i("YTDL", "info: served from cache")
                return@withContext it
            }

            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--flat-playlist")
                addOption(if (wholePlaylist) "--yes-playlist" else "--no-playlist")
                Cookies.file(context)?.let { addOption("--cookies", it.absolutePath) }
            }
            val t0 = SystemClock.elapsedRealtime()
            val out = Engine.withEngine { YoutubeDL.getInstance().execute(request).out }
            Log.i("YTDL", "info: yt-dlp took ${SystemClock.elapsedRealtime() - t0} ms")

            val text = out.trim()
            val json = JSONObject(text)
            val title = json.optString("title", "Unknown title")

            val info: MediaInfo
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
                info = MediaInfo(
                    title = title,
                    isPlaylist = true,
                    count = entries?.length() ?: 0,
                    heights = emptyList(),
                    thumbUrl = thumbFor(firstId, ""),
                    durationSeconds = total
                )
            } else {
                val heights = mutableSetOf<Int>()
                val videoBest = mutableMapOf<Int, Pair<Long, Boolean>>()  // height -> (bytes, hasAudio)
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
                val id = json.optString("id")

                info = MediaInfo(
                    title = title,
                    isPlaylist = false,
                    count = 1,
                    heights = heights.sortedDescending(),
                    thumbUrl = thumbFor(id, json.optString("thumbnail")),
                    durationSeconds = json.optDouble("duration", 0.0).toLong(),
                    sizeByHeight = sizeByHeight,
                    audioBytes = audioBytes,
                    infoPath = saveInfoJson(context, id, text)
                )
            }
            InfoCache.put(key, info)
            info
        }

    /**
     * Downloads into outDir. Uses the saved info when it is fresh (skips yt-dlp's lookup),
     * and falls back to a normal download if that fails. Audio gets square cover art;
     * if the cover step fails the audio is retried without it.
     */
    fun download(
        context: Context,
        url: String,
        isPlaylist: Boolean,
        quality: Int,
        outDir: File,
        processId: String,
        infoPath: String,
        isCancelled: () -> Boolean,
        onProgress: (Float, Long, String) -> Unit
    ) {
        val infoFile = File(infoPath)
        var useInfo = !isPlaylist && infoPath.isNotEmpty() && infoFile.exists() &&
                System.currentTimeMillis() - infoFile.lastModified() < INFO_MAX_AGE_MS
        var art = quality == Quality.AUDIO

        var last: Exception? = null
        repeat(3) {
            try {
                Engine.withEngine {
                    runOnce(
                        context, url, isPlaylist, quality, outDir, processId,
                        if (useInfo) infoPath else null, art, onProgress
                    )
                }
                return
            } catch (e: Exception) {
                last = e
                if (isCancelled()) throw e
                val msg = e.message.orEmpty()
                val artProblem = art &&
                        (msg.contains("thumbnail", true) || msg.contains("postprocess", true))
                when {
                    useInfo -> useInfo = false     // saved info may be stale: start from the link
                    artProblem -> art = false      // cover art failed: retry without it
                    else -> throw e
                }
            }
        }
        throw last ?: IllegalStateException("Download failed")
    }

    private fun runOnce(
        context: Context,
        url: String,
        isPlaylist: Boolean,
        quality: Int,
        outDir: File,
        processId: String,
        infoPath: String?,
        withArt: Boolean,
        onProgress: (Float, Long, String) -> Unit
    ) {
        val request = if (infoPath != null) YoutubeDLRequest(emptyList<String>())
        else YoutubeDLRequest(url)

        request.apply {
            if (infoPath != null) addOption("--load-info-json", infoPath)
            Cookies.file(context)?.let { addOption("--cookies", it.absolutePath) }

            if (quality == Quality.AUDIO) {
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
                if (withArt) {
                    addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                    // crop the 16:9 thumbnail to a centered square for the cover
                    addOption(
                        "--ppa",
                        "ThumbnailsConvertor+ffmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 " +
                                "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\""
                    )
                }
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

        val t0 = SystemClock.elapsedRealtime()
        Log.i("YTDL", "download start: savedInfo=${infoPath != null} coverArt=$withArt")
        YoutubeDL.getInstance().execute(request, processId) { progress, eta, line ->
            onProgress(progress, eta, line)
        }
        Log.i("YTDL", "download took ${SystemClock.elapsedRealtime() - t0} ms")
    }
}