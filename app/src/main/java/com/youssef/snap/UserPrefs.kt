package com.youssef.snap

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Filled in at startup from the installed APK's version (which comes from the git tag). */
var APP_VERSION: String = "1.0.0"

enum class AppLanguage(val label: String, val isRtl: Boolean) {
    ENGLISH("English", false),
    ARABIC("العربية", true)
}

/** Translation helper: returns the Arabic text when the app language is Arabic. */
fun tr(en: String, ar: String): String =
    if (UserPrefs.language == AppLanguage.ARABIC) ar else en

fun qualityLabel(q: Int): String = when (q) {
    Quality.AUDIO -> "MP3"
    Quality.BEST -> tr("Best", "الأفضل")
    else -> "${q}p"
}

/** Human-readable form of a folder chosen with the folder picker. */
fun prettyTree(tree: String): String {
    val seg = Uri.parse(tree).lastPathSegment ?: return tree
    val text = seg.replace(":", "/")
    return if (text.startsWith("primary/"))
        (tr("Internal storage", "التخزين الداخلي") + "/" + text.removePrefix("primary/")).trimEnd('/')
    else text
}

/** Where finished downloads are saved, for display. */
fun saveLocationLabel(quality: Int): String {
    val tree = UserPrefs.downloadTreeUri
    if (tree != null) return prettyTree(tree)
    return if (quality == Quality.AUDIO) "Music/Snap" else "Movies/Snap"
}

object UserPrefs {
    private lateinit var prefs: SharedPreferences

    var maxTasks by mutableIntStateOf(2)
        private set
    var allowMobileData by mutableStateOf(true)
        private set
    var notificationsEnabled by mutableStateOf(true)
        private set
    var notifProgress by mutableStateOf(true)
        private set
    var notifComplete by mutableStateOf(true)
        private set
    var downloadTreeUri by mutableStateOf<String?>(null)
        private set
    var language by mutableStateOf(AppLanguage.ENGLISH)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("snap", Context.MODE_PRIVATE)
        maxTasks = prefs.getInt("max_tasks", 2).coerceIn(1, 5)
        allowMobileData = prefs.getBoolean("mobile_data", true)
        notificationsEnabled = prefs.getBoolean("notif_enabled", true)
        notifProgress = prefs.getBoolean("notif_progress", true)
        notifComplete = prefs.getBoolean("notif_complete", true)
        downloadTreeUri = prefs.getString("download_tree", null)
        language = try {
            AppLanguage.valueOf(prefs.getString("language", "ENGLISH") ?: "ENGLISH")
        } catch (e: Exception) {
            AppLanguage.ENGLISH
        }
    }

    // Named "save..." because "setX" would clash with the generated property setters
    fun saveMaxTasks(n: Int) {
        maxTasks = n.coerceIn(1, 5)
        prefs.edit().putInt("max_tasks", maxTasks).apply()
    }

    fun saveMobileData(v: Boolean) {
        allowMobileData = v
        prefs.edit().putBoolean("mobile_data", v).apply()
    }

    fun saveNotifications(v: Boolean) {
        notificationsEnabled = v
        prefs.edit().putBoolean("notif_enabled", v).apply()
    }

    fun saveNotifProgress(v: Boolean) {
        notifProgress = v
        prefs.edit().putBoolean("notif_progress", v).apply()
    }

    fun saveNotifComplete(v: Boolean) {
        notifComplete = v
        prefs.edit().putBoolean("notif_complete", v).apply()
    }

    fun saveFolder(uri: String?) {
        downloadTreeUri = uri
        if (uri == null) prefs.edit().remove("download_tree").apply()
        else prefs.edit().putString("download_tree", uri).apply()
    }

    fun saveLanguage(l: AppLanguage) {
        language = l
        prefs.edit().putString("language", l.name).apply()
    }
}