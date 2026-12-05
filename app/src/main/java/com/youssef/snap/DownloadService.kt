package com.youssef.snap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class DownloadService : Service() {

    private class Task(
        val id: Long,
        val url: String,
        val title: String,
        val isPlaylist: Boolean,
        val quality: Int,
        val thumbUrl: String,
        val durationSeconds: Long,
        val estBytes: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val waiting = ArrayDeque<Task>()
    private val active = HashSet<Long>()
    private val cancelled = ConcurrentHashMap.newKeySet<Long>()
    @Volatile private var lastNotify = 0L
    @Volatile private var lastStartId = 0
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, tr("Download progress", "تقدم التنزيل"), NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_QUIET, tr("Background service", "الخدمة الخلفية"), NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, tr("Download complete", "اكتمال التنزيل"), NotificationManager.IMPORTANCE_DEFAULT)
        )
        registerNetworkCallback()
    }

    override fun onDestroy() {
        instance = null
        try {
            netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        } catch (e: Exception) {
            // ignore
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId

        // Cancel request (from the notification or a card)
        if (intent?.action == ACTION_CANCEL) {
            val id = intent?.getLongExtra(EXTRA_ID, -1L) ?: -1L
            scope.launch {
                if (id < 0) cancelAll() else cancelOne(id)
                pump()
            }
            return START_NOT_STICKY
        }

        // Must be called right away after startForegroundService()
        startForeground(
            NOTIF_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        val url = intent?.getStringExtra(EXTRA_URL)
        if (url == null) {
            pump()
            return START_NOT_STICKY
        }

        val task = Task(
            id = nextId(),
            url = url,
            title = intent?.getStringExtra(EXTRA_TITLE) ?: url,
            isPlaylist = intent?.getBooleanExtra(EXTRA_PLAYLIST, false) ?: false,
            quality = intent?.getIntExtra(EXTRA_QUALITY, Quality.BEST) ?: Quality.BEST,
            thumbUrl = intent?.getStringExtra(EXTRA_THUMB) ?: "",
            durationSeconds = intent?.getLongExtra(EXTRA_DURATION, 0L) ?: 0L,
            estBytes = intent?.getLongExtra(EXTRA_SIZE, 0L) ?: 0L
        )

        HistoryStore.add(
            DownloadItem(
                id = task.id,
                title = task.title,
                url = task.url,
                isPlaylist = task.isPlaylist,
                quality = task.quality,
                state = DlState.QUEUED,
                startedAt = task.id,
                thumbUrl = task.thumbUrl,
                durationSeconds = task.durationSeconds,
                sizeBytes = task.estBytes
            )
        )
        synchronized(lock) { waiting.addLast(task) }
        pump()
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- queue

    /** Starts as many waiting downloads as the settings allow. */
    private fun pump() {
        val toStart = ArrayList<Task>()
        var blocked = false
        var waitingIds: List<Long> = emptyList()

        synchronized(lock) {
            val limit = UserPrefs.maxTasks
            while (waiting.isNotEmpty() && active.size < limit) {
                if (!networkAllowed()) {
                    blocked = true
                    break
                }
                val t = waiting.removeFirst()
                active.add(t.id)
                toStart.add(t)
            }
            waitingIds = waiting.map { it.id }
        }

        toStart.forEach { launchTask(it) }

        val msg = if (blocked) tr("Waiting for Wi-Fi", "بانتظار Wi-Fi") else ""
        waitingIds.forEach { id ->
            HistoryStore.update(id) { cur -> if (cur.detail == msg) cur else cur.copy(detail = msg) }
        }
        if (toStart.isNotEmpty() || waitingIds.isNotEmpty()) refreshNotification(true)
        checkIdle()
    }

    private fun networkAllowed(): Boolean {
        if (UserPrefs.allowMobileData) return true
        return try {
            !getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        } catch (e: Exception) {
            true
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { pump() }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { pump() }
            }
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: Exception) {
            // without it, waiting downloads simply start on the next pump
        }
    }

    /** Stops the service when nothing is running or waiting. Runs on the main thread. */
    private fun checkIdle() {
        main.post {
            val idle = synchronized(lock) { active.isEmpty() && waiting.isEmpty() }
            if (idle) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(lastStartId)
            }
        }
    }

    private fun cancelOne(id: Long) {
        var wasWaiting = false
        var wasActive = false
        synchronized(lock) {
            val found = waiting.firstOrNull { it.id == id }
            if (found != null) {
                waiting.remove(found)
                wasWaiting = true
            } else if (active.contains(id)) {
                cancelled.add(id)
                wasActive = true
            }
        }
        if (wasWaiting) {
            val now = System.currentTimeMillis()
            HistoryStore.update(id, persist = true) { cur ->
                cur.copy(state = DlState.CANCELLED, finishedAt = now, detail = "")
            }
        }
        if (wasActive) {
            try {
                YoutubeDL.getInstance().destroyProcessById(processId(id))
            } catch (e: Exception) {
                // already finished
            }
        }
    }

    private fun cancelAll() {
        val ids = synchronized(lock) { waiting.map { it.id } + active.toList() }
        ids.forEach { cancelOne(it) }
    }

    // ---------------------------------------------------------------- one download

    private fun launchTask(task: Task) {
        scope.launch {
            HistoryStore.update(task.id) { cur -> cur.copy(state = DlState.RUNNING, detail = "") }
            refreshNotification(true)

            val outDir = File(getExternalFilesDir(null) ?: filesDir, "downloading/${task.id}")
            outDir.deleteRecursively()
            outDir.mkdirs()

            var error: String? = null
            try {
                Downloader.download(
                    applicationContext, task.url, task.isPlaylist, task.quality, outDir, processId(task.id)
                ) { p, eta, line ->
                    val hasProgress = p >= 0f
                    val speed = SPEED_REGEX.find(line)?.groupValues?.get(1)
                    val itemText = ITEM_REGEX.find(line)?.let { m ->
                        tr(
                            "Item ${m.groupValues[1]} of ${m.groupValues[2]}",
                            "العنصر ${m.groupValues[1]} من ${m.groupValues[2]}"
                        )
                    }
                    HistoryStore.update(task.id) { cur ->
                        cur.copy(
                            progress = if (hasProgress) (p / 100f).coerceIn(0f, 1f) else cur.progress,
                            etaSeconds = if (hasProgress) eta else cur.etaSeconds,
                            speed = speed ?: cur.speed,
                            detail = itemText ?: cur.detail
                        )
                    }
                    refreshNotification(false)
                }
            } catch (e: Exception) {
                error = e.message
            }

            val wasCancelled = cancelled.remove(task.id)
            val finishedAt = System.currentTimeMillis()

            if (wasCancelled) {
                outDir.deleteRecursively()
                HistoryStore.update(task.id, persist = true) { cur ->
                    cur.copy(
                        state = DlState.CANCELLED,
                        finishedAt = finishedAt,
                        speed = "",
                        etaSeconds = -1,
                        detail = ""
                    )
                }
            } else {
                HistoryStore.update(task.id) { cur ->
                    cur.copy(detail = tr("Saving...", "جارٍ الحفظ..."), speed = "", etaSeconds = -1)
                }
                val treeUri = UserPrefs.downloadTreeUri
                val result = try {
                    MediaExport.exportAll(applicationContext, outDir, treeUri)
                } catch (e: Exception) {
                    error = error ?: e.message
                    Pair(0, 0L)
                }
                outDir.deleteRecursively()

                val saved = result.first
                if (saved > 0) {
                    val someFailed = error != null
                    val where = saveLocationLabel(task.quality)
                    val detail = where +
                            (if (someFailed) " · " + tr("some items failed", "فشل بعض العناصر") else "")
                    HistoryStore.update(task.id, persist = true) { cur ->
                        cur.copy(
                            state = DlState.DONE,
                            progress = 1f,
                            finishedAt = finishedAt,
                            savedCount = saved,
                            sizeBytes = result.second,
                            speed = "",
                            etaSeconds = -1,
                            detail = detail
                        )
                    }
                    notifyComplete(task, true, tr("Download complete", "اكتمل التنزيل") + " · " + where)
                } else {
                    val fallback = if (treeUri != null)
                        tr(
                            "Cannot write to the chosen folder. Choose it again in Settings.",
                            "تعذّرت الكتابة في المجلد المختار. اختره مرة أخرى من الإعدادات."
                        )
                    else tr("No files were produced", "لم يتم إنتاج أي ملفات")
                    val reason = (error ?: fallback).take(300)
                    HistoryStore.update(task.id, persist = true) { cur ->
                        cur.copy(
                            state = DlState.FAILED,
                            finishedAt = finishedAt,
                            speed = "",
                            etaSeconds = -1,
                            detail = reason
                        )
                    }
                    notifyComplete(task, false, reason)
                }
            }

            synchronized(lock) { active.remove(task.id) }
            pump()
        }
    }

    // ---------------------------------------------------------------- notifications

    private fun refreshNotification(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 800) return
        lastNotify = now
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun buildNotification(): Notification {
        val items = HistoryStore.items.toList()
        val running = items.filter { it.state == DlState.RUNNING }
        val queued = items.count { it.state == DlState.QUEUED }
        val showProgress = UserPrefs.notificationsEnabled && UserPrefs.notifProgress

        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, if (showProgress) CH_PROGRESS else CH_QUIET)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)

        if (showProgress) {
            val cancelAllIntent = PendingIntent.getService(
                this, 0,
                Intent(this, DownloadService::class.java)
                    .setAction(ACTION_CANCEL)
                    .putExtra(EXTRA_ID, -1L),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val queuedText = tr("$queued queued", "$queued في الانتظار")
            val title = if (running.isEmpty())
                tr("Waiting to download", "بانتظار التنزيل")
            else
                tr("Downloading ${running.size} file(s)", "جارٍ تنزيل ${running.size} ملف")
            val first = running.firstOrNull()
            val text = if (first != null)
                "${first.title.take(40)} · ${(first.progress * 100).toInt()}%" +
                        (if (queued > 0) " · $queuedText" else "")
            else queuedText
            val avg = if (running.isEmpty()) 0 else (running.map { it.progress }.average() * 100).toInt()

            builder
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, avg, running.isEmpty())
                .addAction(android.R.drawable.ic_delete, tr("Cancel", "إلغاء"), cancelAllIntent)
        } else {
            // Android requires a notification while a foreground service runs: keep it minimal
            builder.setContentTitle(tr("Downloads running", "التنزيلات قيد التشغيل"))
        }
        return builder.build()
    }

    private fun notifyComplete(task: Task, success: Boolean, text: String) {
        if (!(UserPrefs.notificationsEnabled && UserPrefs.notifComplete)) return
        try {
            val openIntent = PendingIntent.getActivity(
                this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(this, CH_DONE)
                .setSmallIcon(
                    if (success) android.R.drawable.stat_sys_download_done
                    else android.R.drawable.stat_notify_error
                )
                .setContentTitle(task.title.take(60))
                .setContentText(text.take(100))
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(task.id.toInt(), n)
        } catch (e: Exception) {
            // ignore
        }
    }

    companion object {
        private const val CH_PROGRESS = "downloads"
        private const val CH_QUIET = "downloads_quiet"
        private const val CH_DONE = "downloads_done"
        private const val NOTIF_ID = 1
        const val ACTION_CANCEL = "com.youssef.snap.CANCEL"
        private const val EXTRA_ID = "id"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYLIST = "playlist"
        private const val EXTRA_QUALITY = "quality"
        private const val EXTRA_THUMB = "thumb"
        private const val EXTRA_DURATION = "duration"
        private const val EXTRA_SIZE = "size"

        private val SPEED_REGEX = Regex("at\\s+(\\S+/s)")
        private val ITEM_REGEX = Regex("Downloading (?:item|video) (\\d+) of (\\d+)")

        @Volatile private var instance: DownloadService? = null
        private val idLock = Any()
        private var lastId = 0L

        private fun nextId(): Long = synchronized(idLock) {
            val now = System.currentTimeMillis()
            lastId = if (now > lastId) now else lastId + 1
            lastId
        }

        private fun processId(id: Long) = "ytdl-$id"

        /** Re-checks the queue, e.g. after a settings change. */
        fun nudge() {
            instance?.pump()
        }

        /** Add a download built from freshly fetched video info. */
        fun start(context: Context, url: String, info: MediaInfo, quality: Int) {
            startRaw(
                context, url, info.title, info.isPlaylist, quality,
                info.thumbUrl, info.durationSeconds, info.estimateBytes(quality)
            )
        }

        /** Add the same download again from a history entry (Retry). */
        fun restart(context: Context, item: DownloadItem) {
            startRaw(
                context, item.url, item.title, item.isPlaylist, item.quality,
                item.thumbUrl, item.durationSeconds, item.sizeBytes
            )
        }

        private fun startRaw(
            context: Context,
            url: String,
            title: String,
            isPlaylist: Boolean,
            quality: Int,
            thumbUrl: String,
            durationSeconds: Long,
            estBytes: Long
        ) {
            try {
                val intent = Intent(context, DownloadService::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_PLAYLIST, isPlaylist)
                    .putExtra(EXTRA_QUALITY, quality)
                    .putExtra(EXTRA_THUMB, thumbUrl)
                    .putExtra(EXTRA_DURATION, durationSeconds)
                    .putExtra(EXTRA_SIZE, estBytes)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // could not start the service
            }
        }

        /** Cancel one download by its history id, or all of them when id < 0. */
        fun cancel(context: Context, id: Long = -1L) {
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_CANCEL)
                    .putExtra(EXTRA_ID, id)
            )
        }
    }
}