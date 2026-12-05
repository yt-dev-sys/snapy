package com.youssef.snap

import android.app.Application
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

object Engine {
    @Volatile var ready: Boolean = false
    @Volatile var error: String? = null

    /** Waits until the engine has started (or failed). Returns true if it is ready. */
    suspend fun awaitReady(timeoutMs: Long = 90_000): Boolean {
        var waited = 0L
        while (!ready && error == null && waited < timeoutMs) {
            delay(250)
            waited += 250
        }
        return ready
    }
}

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        try {
            APP_VERSION = packageManager.getPackageInfo(packageName, 0).versionName ?: APP_VERSION
        } catch (e: Exception) {
            // keep the default
        }
        UserPrefs.init(this)
        HistoryStore.init(this)
        AppSettings.init(this)
        thread(name = "ytdl-init") {
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                updateIfDue()
                Engine.ready = true
                Log.i("YTDL", "engine ready")
            } catch (e: Exception) {
                Engine.error = e.toString()
                Log.e("YTDL", "engine init failed", e)
            }
        }
    }

    /** Updates yt-dlp at most once every 24 hours. Failures are ignored (e.g. offline). */
    private fun updateIfDue() {
        val prefs = getSharedPreferences("snap", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_update", 0L) < 24L * 60 * 60 * 1000) {
            Log.i("YTDL", "yt-dlp update not due")
            return
        }
        try {
            val status = YoutubeDL.getInstance()
                .updateYoutubeDL(this, YoutubeDL.UpdateChannel.STABLE)
            prefs.edit().putLong("last_update", now).apply()
            Log.i("YTDL", "yt-dlp update: $status")
        } catch (e: Exception) {
            Log.w("YTDL", "yt-dlp update failed: ${e.message}")
        }
    }
}