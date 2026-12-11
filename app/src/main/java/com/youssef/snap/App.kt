package com.youssef.snap

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.delay
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

object Engine {
    var ready by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var updatingNow by mutableStateOf(false)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var users = 0
    private var updating = false

    /** Waits until the engine has started (or failed). Returns true if it is ready. */
    suspend fun awaitReady(timeoutMs: Long = 90_000): Boolean {
        var waited = 0L
        while (!ready && error == null && waited < timeoutMs) {
            delay(250)
            waited += 250
        }
        return ready
    }

    /** Runs an engine call. Waits only if an update is in progress. */
    fun <T> withEngine(block: () -> T): T {
        lock.withLock {
            while (updating) changed.await()
            users++
        }
        try {
            return block()
        } finally {
            lock.withLock {
                users--
                changed.signalAll()
            }
        }
    }

    /** Runs block only if nobody is using the engine right now. Returns false if it was busy. */
    fun tryExclusive(block: () -> Unit): Boolean {
        lock.withLock {
            if (users > 0 || updating) return false
            updating = true
            updatingNow = true
        }
        try {
            block()
        } finally {
            lock.withLock {
                updating = false
                updatingNow = false
                changed.signalAll()
            }
        }
        return true
    }
}

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        UserPrefs.init(this)
        HistoryStore.init(this)
        AppSettings.init(this)
        Vault.init(this)
        try {
            APP_VERSION = packageManager.getPackageInfo(packageName, 0).versionName ?: APP_VERSION
        } catch (e: Exception) {
            // keep the default
        }

        thread(name = "ytdl-init") {
            val t0 = SystemClock.elapsedRealtime()
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                Engine.ready = true
                Log.i("YTDL", "engine ready after ${SystemClock.elapsedRealtime() - t0} ms")
            } catch (e: Exception) {
                Engine.error = e.toString()
                Log.e("YTDL", "engine init failed", e)
                return@thread
            }
            updateWhenIdle()
        }
    }

    /**
     * Updates yt-dlp at most once a day, but only while the engine is idle,
     * so it never delays a video lookup or a download.
     */
    private fun updateWhenIdle() {
        val prefs = getSharedPreferences("snap", MODE_PRIVATE)
        val dayMs = 24L * 60 * 60 * 1000
        if (System.currentTimeMillis() - prefs.getLong("last_update", 0L) < dayMs) {
            Log.i("YTDL", "yt-dlp update not due")
            return
        }
        repeat(20) { attempt ->
            // Give the user time to start something first, then wait for a quiet moment
            Thread.sleep(if (attempt == 0) 20_000L else 30_000L)
            val ran = Engine.tryExclusive {
                try {
                    val t0 = SystemClock.elapsedRealtime()
                    val status = YoutubeDL.getInstance()
                        .updateYoutubeDL(this, YoutubeDL.UpdateChannel.STABLE)
                    prefs.edit().putLong("last_update", System.currentTimeMillis()).apply()
                    Log.i("YTDL", "yt-dlp update: $status (${SystemClock.elapsedRealtime() - t0} ms)")
                } catch (e: Exception) {
                    Log.w("YTDL", "yt-dlp update failed: ${e.message}")
                }
            }
            if (ran) return
        }
    }
}