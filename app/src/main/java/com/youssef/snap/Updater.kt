package com.youssef.snap

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    object UpToDate : UpdateState()
    data class Available(val version: String) : UpdateState()                       // found, not downloaded
    data class Downloading(val version: String, val percent: Int) : UpdateState()   // -1 = unknown
    data class Ready(val version: String, val path: String) : UpdateState()
    data class Failed(val message: String) : UpdateState()
}

private class Release(
    val version: String,
    val apkName: String,
    val apkUrl: String,
    val shaUrl: String
)

private class DmInfo(val status: Int, val done: Long, val total: Long)

object Updater {
    private const val REPO = "yt-dev-sys/snapy"
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    var dialogDismissed by mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("snap", Context.MODE_PRIVATE)

    private fun updatesDir(ctx: Context): File =
        (ctx.getExternalFilesDir("updates") ?: File(ctx.filesDir, "updates")).apply { mkdirs() }

    // ---------------------------------------------------------------- versions

    private fun parseVersion(text: String): List<Int>? {
        val m = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(text) ?: return null
        return m.groupValues.drop(1).map { it.toInt() }
    }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = parseVersion(remote) ?: return false
        val l = parseVersion(local) ?: listOf(0, 0, 0)
        for (i in 0..2) {
            if (r[i] != l[i]) return r[i] > l[i]
        }
        return false
    }

    // ---------------------------------------------------------------- GitHub

    private fun httpGet(url: String, accept: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("User-Agent", "Snap-Updater")
        val code = conn.responseCode
        if (code != 200) throw IllegalStateException("HTTP $code")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun fetchLatest(): Release? {
        val json = JSONObject(
            httpGet("https://api.github.com/repos/$REPO/releases/latest", "application/vnd.github+json")
        )
        val tag = json.optString("tag_name")
        val assets = json.optJSONArray("assets") ?: return null

        var apkName = ""
        var apkUrl = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            if (name.endsWith(".apk") && apkName.isEmpty()) {
                apkName = name
                apkUrl = a.optString("browser_download_url")
            }
        }
        if (apkName.isEmpty() || apkUrl.isEmpty()) return null

        var shaUrl = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name") == "$apkName.sha256") shaUrl = a.optString("browser_download_url")
        }
        return Release(tag.removePrefix("v"), apkName, apkUrl, shaUrl)
    }

    private fun friendly(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("404") -> tr(
                "No release found. Is the repository public?",
                "لم يتم العثور على إصدار. هل المستودع عام؟"
            )
            m.contains("403") -> tr(
                "GitHub is limiting requests right now. Try again later.",
                "GitHub يحدّ من الطلبات حاليًا. حاول لاحقًا."
            )
            else -> tr(
                "Couldn't check for updates. Check your connection.",
                "تعذّر التحقق من التحديثات. تحقق من اتصالك."
            )
        }
    }

    // ---------------------------------------------------------------- entry points

    /** Called when the app starts: restores a known update, resumes a download, weekly check. */
    suspend fun onAppStart(context: Context) {
        withContext(Dispatchers.IO) { appStartBlocking(context.applicationContext) }
    }

    /** Checks GitHub now. auto = true keeps failures silent. */
    suspend fun check(context: Context, auto: Boolean) {
        withContext(Dispatchers.IO) { checkBlocking(context.applicationContext, auto) }
    }

    /** Downloads an update that was found earlier (after a cancel, or a failed download). */
    suspend fun download(context: Context) {
        withContext(Dispatchers.IO) { downloadBlocking(context.applicationContext) }
    }

    /** Stops the running update download and throws the partial file away. */
    fun cancel(context: Context) {
        val current = state as? UpdateState.Downloading ?: return
        val ctx = context.applicationContext
        pollJob?.cancel()

        val p = prefs(ctx)
        val id = p.getLong("upd_id", -1L)
        val path = p.getString("upd_file", null)

        // remember the choice so the automatic check does not start this version again
        p.edit().putString("upd_cancelled", current.version).apply()
        clearPending(ctx)
        state = UpdateState.Available(current.version)

        scope.launch {
            try {
                if (id >= 0) ctx.getSystemService(DownloadManager::class.java).remove(id)
            } catch (e: Exception) {
                // already gone
            }
            if (path != null) File(path).delete()
        }
    }

    /**
     * Opens the system installer. Returns false if the user first has to allow
     * installs from this app (the settings screen is opened for them).
     */
    fun install(context: Context): Boolean {
        val ready = state as? UpdateState.Ready ?: return true
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", File(ready.path)
        )
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }

    // ---------------------------------------------------------------- internals

    private fun appStartBlocking(ctx: Context) {
        if (state !is UpdateState.Idle) return
        cleanup(ctx)
        resumePending(ctx)

        // an update found earlier stays visible until it is installed
        if (state is UpdateState.Idle) {
            val found = prefs(ctx).getString("upd_found", null)
            if (found != null && isNewer(found, APP_VERSION)) state = UpdateState.Available(found)
        }

        val current = state
        if (current is UpdateState.Downloading || current is UpdateState.Ready) return

        val last = prefs(ctx).getLong("upd_last_check", 0L)
        if (System.currentTimeMillis() - last >= WEEK_MS) checkBlocking(ctx, auto = true)
    }

    private fun checkBlocking(ctx: Context, auto: Boolean) {
        val before = state
        if (before is UpdateState.Checking || before is UpdateState.Downloading) return
        val fallback: UpdateState = if (before is UpdateState.Available) before else UpdateState.Idle

        state = UpdateState.Checking
        try {
            val rel = fetchLatest()
            val p = prefs(ctx)
            p.edit().putLong("upd_last_check", System.currentTimeMillis()).apply()

            if (rel == null) {
                state = if (auto) fallback else UpdateState.Failed(
                    tr("The latest release has no APK file.", "الإصدار الأخير لا يحتوي على ملف APK.")
                )
                return
            }
            if (!isNewer(rel.version, APP_VERSION)) {
                p.edit().remove("upd_found").remove("upd_cancelled").apply()
                state = UpdateState.UpToDate
                return
            }

            p.edit().putString("upd_found", rel.version).apply()

            if (before is UpdateState.Ready && before.version == rel.version) {
                state = before
                return
            }
            if (auto && p.getString("upd_cancelled", null) == rel.version) {
                state = UpdateState.Available(rel.version)
                return
            }
            startDownload(ctx, rel)
        } catch (e: Exception) {
            state = if (auto) fallback else UpdateState.Failed(friendly(e))
        }
    }

    private fun downloadBlocking(ctx: Context) {
        val before = state
        if (before !is UpdateState.Available) return
        state = UpdateState.Checking
        try {
            val rel = fetchLatest()
            if (rel == null || !isNewer(rel.version, APP_VERSION)) {
                prefs(ctx).edit().remove("upd_found").remove("upd_cancelled").apply()
                state = UpdateState.UpToDate
                return
            }
            prefs(ctx).edit()
                .putString("upd_found", rel.version)
                .remove("upd_cancelled")
                .apply()
            startDownload(ctx, rel)
        } catch (e: Exception) {
            state = UpdateState.Failed(friendly(e))
        }
    }

    private fun startDownload(ctx: Context, rel: Release) {
        val sha = try {
            if (rel.shaUrl.isNotEmpty())
                httpGet(rel.shaUrl, "*/*").trim().split(Regex("\\s+")).firstOrNull().orEmpty().lowercase()
            else ""
        } catch (e: Exception) {
            ""
        }

        val file = File(updatesDir(ctx), rel.apkName)
        file.delete()

        val dm = ctx.getSystemService(DownloadManager::class.java)
        val request = DownloadManager.Request(Uri.parse(rel.apkUrl))
            .setTitle("Snap ${rel.version}")
            .setDescription(tr("Downloading update", "جارٍ تنزيل التحديث"))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(ctx, "updates", rel.apkName)
            .setAllowedOverMetered(UserPrefs.allowMobileData)
        val id = dm.enqueue(request)

        prefs(ctx).edit()
            .putLong("upd_id", id)
            .putString("upd_version", rel.version)
            .putString("upd_sha", sha)
            .putString("upd_file", file.absolutePath)
            .apply()

        state = UpdateState.Downloading(rel.version, -1)
        poll(ctx, id, rel.version, sha, file)
    }

    private fun queryDm(ctx: Context, id: Long): DmInfo? {
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val cursor = dm.query(DownloadManager.Query().setFilterById(id)) ?: return null
        return cursor.use {
            if (!it.moveToFirst()) null
            else DmInfo(
                it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            )
        }
    }

    private fun poll(ctx: Context, id: Long, version: String, sha: String, file: File) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val info = queryDm(ctx, id)
                if (!isActive) return@launch   // cancelled while we were asking
                if (info == null) {
                    clearPending(ctx)
                    state = UpdateState.Failed(tr("The download was cancelled.", "تم إلغاء التنزيل."))
                    return@launch
                }
                when (info.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        finishDownload(ctx, version, sha, file)
                        return@launch
                    }
                    DownloadManager.STATUS_FAILED -> {
                        clearPending(ctx)
                        state = UpdateState.Available(version)   // can be retried with the button
                        return@launch
                    }
                    else -> {
                        val pct = if (info.total > 0) (info.done * 100 / info.total).toInt() else -1
                        state = UpdateState.Downloading(version, pct)
                    }
                }
                delay(700)
            }
        }
    }

    private fun finishDownload(ctx: Context, version: String, sha: String, file: File) {
        if (!file.exists()) {
            clearPending(ctx)
            state = UpdateState.Available(version)
            return
        }
        if (sha.length == 64 && !sha256(file).equals(sha, ignoreCase = true)) {
            file.delete()
            clearPending(ctx)
            state = UpdateState.Failed(
                tr("The downloaded file was damaged. Try again.", "الملف الذي تم تنزيله تالف. حاول مرة أخرى.")
            )
            return
        }
        prefs(ctx).edit().remove("upd_cancelled").apply()
        dialogDismissed = false
        state = UpdateState.Ready(version, file.absolutePath)
    }

    private fun resumePending(ctx: Context) {
        val p = prefs(ctx)
        val id = p.getLong("upd_id", -1L)
        val version = p.getString("upd_version", null)
        val sha = p.getString("upd_sha", "") ?: ""
        val path = p.getString("upd_file", null)
        if (id < 0 || version == null || path == null || !isNewer(version, APP_VERSION)) {
            clearPending(ctx)
            return
        }
        val file = File(path)
        val info = queryDm(ctx, id)
        when (info?.status) {
            DownloadManager.STATUS_SUCCESSFUL -> finishDownload(ctx, version, sha, file)
            DownloadManager.STATUS_FAILED, null -> clearPending(ctx)
            else -> {
                state = UpdateState.Downloading(version, -1)
                poll(ctx, id, version, sha, file)
            }
        }
    }

    private fun clearPending(ctx: Context) {
        prefs(ctx).edit()
            .remove("upd_id").remove("upd_version").remove("upd_sha").remove("upd_file")
            .apply()
    }

    /** Deletes downloaded APKs and saved update info that are not newer than the installed version. */
    private fun cleanup(ctx: Context) {
        try {
            updatesDir(ctx).listFiles()?.forEach { f ->
                if (!isNewer(f.name, APP_VERSION)) f.delete()
            }
            val p = prefs(ctx)
            val found = p.getString("upd_found", null)
            if (found != null && !isNewer(found, APP_VERSION)) {
                p.edit().remove("upd_found").remove("upd_cancelled").apply()
            }
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}