package com.youssef.snap

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DlState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class DownloadItem(
    val id: Long,
    val title: String,
    val url: String,
    val isPlaylist: Boolean,
    val quality: Int,
    val state: DlState,
    val progress: Float = 0f,
    val speed: String = "",
    val etaSeconds: Long = -1,
    val detail: String = "",
    val startedAt: Long,
    val finishedAt: Long = 0L,
    val savedCount: Int = 0,
    val thumbUrl: String = "",
    val durationSeconds: Long = 0L,
    val sizeBytes: Long = 0L          // estimate while running, real size once done
)

fun formatEta(seconds: Long): String {
    if (seconds < 0) return "--:--"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "--:--"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatMb(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))

/** Download history, kept in memory for the UI and saved to history.json. */
object HistoryStore {
    val items = mutableStateListOf<DownloadItem>()   // newest first
    private val lock = Any()
    private lateinit var file: File

    fun init(context: Context) {
        file = File(context.filesDir, "history.json")
        synchronized(lock) {
            items.clear()
            try {
                if (file.exists()) {
                    val arr = JSONArray(file.readText())
                    for (i in 0 until arr.length()) {
                        var item = fromJson(arr.getJSONObject(i))
                        // Anything still "running" at startup was killed with the process
                        if (item.state == DlState.RUNNING || item.state == DlState.QUEUED) {
                            item = item.copy(
                                state = DlState.FAILED,
                                detail = "Interrupted",
                                speed = "",
                                etaSeconds = -1,
                                finishedAt = System.currentTimeMillis()
                            )
                        }
                        items.add(item)
                    }
                }
            } catch (e: Exception) {
                // unreadable history: start empty
            }
        }
    }

    fun add(item: DownloadItem) {
        synchronized(lock) {
            items.add(0, item)
            while (items.size > 200) items.removeAt(items.lastIndex)
            save()
        }
    }

    fun update(id: Long, persist: Boolean = false, transform: (DownloadItem) -> DownloadItem) {
        synchronized(lock) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                items[idx] = transform(items[idx])
                if (persist) save()
            }
        }
    }

    fun remove(id: Long) {
        synchronized(lock) {
            items.removeAll { it.id == id }
            save()
        }
    }

    fun clearFinished() {
        synchronized(lock) {
            items.removeAll { it.state != DlState.RUNNING && it.state != DlState.QUEUED }
            save()
        }
    }

    private fun save() {
        try {
            val arr = JSONArray()
            items.forEach { arr.put(toJson(it)) }
            file.writeText(arr.toString())
        } catch (e: Exception) {
            // ignore: history is best-effort
        }
    }

    private fun toJson(d: DownloadItem): JSONObject = JSONObject().apply {
        put("id", d.id)
        put("title", d.title)
        put("url", d.url)
        put("isPlaylist", d.isPlaylist)
        put("quality", d.quality)
        put("state", d.state.name)
        put("progress", d.progress.toDouble())
        put("speed", d.speed)
        put("eta", d.etaSeconds)
        put("detail", d.detail)
        put("startedAt", d.startedAt)
        put("finishedAt", d.finishedAt)
        put("savedCount", d.savedCount)
        put("thumbUrl", d.thumbUrl)
        put("duration", d.durationSeconds)
        put("sizeBytes", d.sizeBytes)
    }

    private fun fromJson(o: JSONObject): DownloadItem = DownloadItem(
        id = o.getLong("id"),
        title = o.optString("title"),
        url = o.optString("url"),
        isPlaylist = o.optBoolean("isPlaylist"),
        quality = o.optInt("quality", Quality.BEST),
        state = try { DlState.valueOf(o.optString("state")) } catch (e: Exception) { DlState.FAILED },
        progress = o.optDouble("progress", 0.0).toFloat(),
        speed = o.optString("speed"),
        etaSeconds = o.optLong("eta", -1),
        detail = o.optString("detail"),
        startedAt = o.optLong("startedAt"),
        finishedAt = o.optLong("finishedAt"),
        savedCount = o.optInt("savedCount"),
        thumbUrl = o.optString("thumbUrl"),
        durationSeconds = o.optLong("duration", 0L),
        sizeBytes = o.optLong("sizeBytes", 0L)
    )
}

/** App settings. The theme defaults to Midnight cyan. */
object AppSettings {
    var theme by mutableStateOf(AppTheme.DEFAULT)
        private set
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("snap", Context.MODE_PRIVATE)
        theme = try {
            AppTheme.valueOf(prefs.getString("theme_name", "") ?: "")
        } catch (e: Exception) {
            AppTheme.DEFAULT
        }
    }

    fun chooseTheme(t: AppTheme) {
        theme = t
        prefs.edit().putString("theme_name", t.name).apply()
    }
}