package com.youssef.snap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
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
        val durationSeconds: Long,
        val infoPath: String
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
        val taskId = intent?.getLongExtra(EXTRA_TASK_ID, 0L) ?: 0L
        if (url == null || taskId == 0L) {
            pump()
            return START_NOT_STICKY
        }

        val task = Task(
            id = taskId,
            url = url,
            title = intent?.getStringExtra(EXTRA_TITLE) ?: url,
            isPlaylist = intent?.getBooleanExtra(EXTRA_PLAYLIST, false) ?: false,
            quality = intent?.getIntExtra(EXTRA_QUALITY, Quality.BEST) ?: Quality.BEST,
            durationSeconds = intent?.getLongExtra(EXTRA_DURATION, 0L) ?: 0L,
            infoPath = intent?.getStringExtra(EXTRA_INFO) ?: ""
        )
        synchronized(lock) { waiting.addLast(task) }   // the history card was already added by start()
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

    private fun mediaFiles(root: File): List<File> =
        root.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in MEDIA_EXT && !TEMP_FORMAT.containsMatchIn(it.name) }
            .toList()

    private fun readDurationSeconds(files: List<File>): Long {
        var total = 0L
        files.forEach { f ->
            try {
                val r = MediaMetadataRetriever()
                r.setDataSource(f.absolutePath)
                total += (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000
                r.release()
            } catch (e: Exception) {
                // unreadable: skip
            }
        }
        return total
    }

    private fun launchTask(task: Task) {
        scope.launch {
            HistoryStore.update(task.id) { cur -> cur.copy(state = DlState.RUNNING, detail = "") }
            refreshNotification(true)

            val outDir = File(getExternalFilesDir(null) ?: filesDir, "downloading/${task.id}")
            outDir.deleteRecursively()
            outDir.mkdirs()

            var error: String? = null

            if (!Engine.ready) {
                HistoryStore.update(task.id) { cur ->
                    cur.copy(detail = tr("Warming up the downloader...", "جارٍ تجهيز المحمّل..."))
                }
                Engine.awaitReady()
                HistoryStore.update(task.id) { cur -> cur.copy(detail = "") }
            }

            if (!Engine.ready) {
                error = Engine.error ?: "The downloader did not start"
            } else {
                try {
                    Downloader.download(
                        applicationContext, task.url, task.isPlaylist, task.quality, outDir,
                        processId(task.id), task.infoPath, { cancelled.contains(task.id) }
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

                // Fill in details that were unknown when the download started
                val files = mediaFiles(outDir)
                val measuredDuration = if (task.durationSeconds == 0L) readDurationSeconds(files) else 0L
                val fileTitle = if (!task.isPlaylist && task.title == task.url)
                    files.firstOrNull()?.nameWithoutExtension else null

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
                            title = fileTitle ?: cur.title,
                            progress = 1f,
                            finishedAt = finishedAt,
                            savedCount = saved,
                            sizeBytes = result.second,
                            durationSeconds = if (cur.durationSeconds == 0L && measuredDuration > 0)
                                measuredDuration else cur.durationSeconds,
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
        private const val EXTRA_TASK_ID = "task_id"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYLIST = "playlist"
        private const val EXTRA_QUALITY = "quality"
        private const val EXTRA_DURATION = "duration"
        private const val EXTRA_INFO = "info"

        private val SPEED_REGEX = Regex("at\\s+(\\S+/s)")
        private val ITEM_REGEX = Regex("Downloading (?:item|video) (\\d+) of (\\d+)")
        private val MEDIA_EXT = setOf("mp4", "m4v", "webm", "mkv", "mp3", "m4a", "opus", "ogg")
        private val TEMP_FORMAT = Regex("\\.f\\d+\\.")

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

        /**
         * Adds a download. The card appears in the Downloads tab immediately; info may be null
         * if the user did not wait for the full details.
         */
        fun start(
            context: Context,
            url: String,
            quality: Int,
            isPlaylist: Boolean,
            title: String,
            thumbUrl: String,
            info: MediaInfo?
        ): Long = enqueue(
            context, url, quality, isPlaylist, title, thumbUrl,
            info?.durationSeconds ?: 0L, info?.estimateBytes(quality) ?: 0L, info?.infoPath ?: ""
        )

        /** Add the same download again from a history entry (Retry). */
        fun restart(context: Context, item: DownloadItem): Long = enqueue(
            context, item.url, item.quality, item.isPlaylist, item.title, item.thumbUrl,
            item.durationSeconds, item.sizeBytes, ""
        )

        private fun enqueue(
            context: Context,
            url: String,
            quality: Int,
            isPlaylist: Boolean,
            title: String,
            thumbUrl: String,
            durationSeconds: Long,
            estBytes: Long,
            infoPath: String
        ): Long {
            val id = nextId()
            HistoryStore.add(
                DownloadItem(
                    id = id,
                    title = title,
                    url = url,
                    isPlaylist = isPlaylist,
                    quality = quality,
                    state = DlState.QUEUED,
                    startedAt = id,
                    thumbUrl = thumbUrl,
                    durationSeconds = durationSeconds,
                    sizeBytes = estBytes
                )
            )
            try {
                val intent = Intent(context, DownloadService::class.java)
                    .putExtra(EXTRA_TASK_ID, id)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_PLAYLIST, isPlaylist)
                    .putExtra(EXTRA_QUALITY, quality)
                    .putExtra(EXTRA_DURATION, durationSeconds)
                    .putExtra(EXTRA_INFO, infoPath)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                val now = System.currentTimeMillis()
                HistoryStore.update(id, persist = true) { cur ->
                    cur.copy(
                        state = DlState.FAILED,
                        finishedAt = now,
                        detail = (e.message ?: "Could not start the download service").take(200)
                    )
                }
            }
            return id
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