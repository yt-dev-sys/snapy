package com.youssef.snap

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.delay
import kotlin.coroutines.cancellation.CancellationException

private val URL_REGEX = Regex("https?://\\S+")
private val YT_REGEX = Regex(
    "^https?://((www|m|music)\\.)?(youtube\\.com|youtu\\.be)/\\S+",
    RegexOption.IGNORE_CASE
)

/** Returns the first YouTube link found in the text, or null. */
fun extractYoutubeUrl(text: String?): String? =
    URL_REGEX.findAll(text.orEmpty()).map { it.value }.firstOrNull { YT_REGEX.containsMatchIn(it) }

/** State of the Download tab; lives in a ViewModel so it survives tab switches and rotation. */
class HomeViewModel : ViewModel() {
    var url by mutableStateOf("")
    var wholePlaylist by mutableStateOf(false)
    var preview by mutableStateOf<Preview?>(null)
    var info by mutableStateOf<MediaInfo?>(null)
    var quality by mutableStateOf<Int?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var retryTick by mutableIntStateOf(0)
    var fetchedKey: String? = null
    var lastLink: String? = null
}

class MainActivity : ComponentActivity() {

    private val home by lazy { ViewModelProvider(this)[HomeViewModel::class.java] }
    private var incomingUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // All themes are dark, so the system bars always use light icons
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContent {
            val direction =
                if (UserPrefs.language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                MaterialTheme(colorScheme = AppSettings.theme.colors) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        AppRoot(
                            home = home,
                            incomingUrl = incomingUrl,
                            onIncomingConsumed = { incomingUrl = null }
                        )
                    }
                }
            }
        }
    }

    // Android 10+ only lets the focused app read the clipboard, so check when focus arrives
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClipboard()
    }
    override fun onStop() {
        super.onStop()
        if (!Vault.suppressLock) Vault.lock()
    }

    private fun checkClipboard() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val prefs = getSharedPreferences("snap", Context.MODE_PRIVATE)
            val ts = clip.description.timestamp
            if (ts > 0 && ts <= prefs.getLong("last_clip_ts", 0L)) return
            val link = extractYoutubeUrl(clip.getItemAt(0).coerceToText(this)?.toString()) ?: return
            prefs.edit().putLong("last_clip_ts", ts).apply()
            incomingUrl = link
        } catch (e: Exception) {
            // clipboard not readable right now: ignore
        }
    }
}

private data class TabDef(val label: String, val icon: ImageVector)

@Composable
fun AppRoot(home: HomeViewModel, incomingUrl: String?, onIncomingConsumed: () -> Unit) {
    val context = LocalContext.current

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showLogin by remember { mutableStateOf(false) }
    var showVault by remember { mutableStateOf(false) }
    var signedIn by remember { mutableStateOf(Cookies.isSignedIn(context)) }

    val link = remember(home.url) { extractYoutubeUrl(home.url) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    LaunchedEffect(Unit) { Updater.onAppStart(context) }

    UpdateDialog()
    // Link arrived from the clipboard
    LaunchedEffect(incomingUrl) {
        incomingUrl?.let {
            home.url = it
            home.wholePlaylist = it.contains("/playlist?")
            tab = 0
            onIncomingConsumed()
        }
    }

    // Instant preview: title, channel and thumbnail in about a second, without yt-dlp
    LaunchedEffect(link) {
        home.preview = null
        if (link == null) return@LaunchedEffect
        delay(300)
        home.preview = PreviewFetcher.fetch(link)
    }

    // Full details (exact qualities, sizes) in the background
    LaunchedEffect(link, home.wholePlaylist, signedIn, home.retryTick) {
        val key = "$link|${home.wholePlaylist}|$signedIn|${home.retryTick}"
        if (home.info != null && home.fetchedKey == key) return@LaunchedEffect

        home.info = null
        home.error = null
        if (home.lastLink != link) {
            home.lastLink = link
            // start from the quality used last time, so Download is ready immediately
            val last = context.getSharedPreferences("snap", Context.MODE_PRIVATE)
                .getInt("last_quality", Quality.BEST)
            home.quality = Quality.snap(
                last,
                if (home.wholePlaylist) Quality.PLAYLIST_CHOICES else Quality.DEFAULT_HEIGHTS
            )
        }
        if (link == null) {
            home.loading = false
            return@LaunchedEffect
        }
        home.loading = true
        delay(400) // wait for typing/pasting to settle
        if (!Engine.awaitReady()) {
            home.error = "Engine not ready: ${Engine.error ?: "timed out"}"
            home.loading = false
            return@LaunchedEffect
        }
        try {
            val info = Downloader.fetchInfo(context, link, home.wholePlaylist)
            home.info = info
            home.fetchedKey = key
            home.quality = home.quality?.let {
                Quality.snap(it, if (info.isPlaylist) Quality.PLAYLIST_CHOICES else info.heights)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            home.error = (e.message ?: "Could not read this link").take(300)
        }
        home.loading = false
    }

    // Ask for notification permission once (Android 13+)
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val ok = try { Cookies.importFrom(context, uri) } catch (e: Exception) { false }
            signedIn = Cookies.isSignedIn(context)
            toast(
                if (ok) tr("Cookies imported. Signed in.", "تم استيراد ملف الكوكيز. تم تسجيل الدخول.")
                else tr(
                    "That file doesn't look like a YouTube cookies.txt",
                    "هذا الملف لا يبدو ملف cookies.txt ليوتيوب"
                )
            )
        }
    }

    if (showLogin) {
        LoginScreen(
            onCancel = { showLogin = false },
            onSaved = { ok ->
                showLogin = false
                signedIn = Cookies.isSignedIn(context)
                toast(
                    if (ok) tr("Signed in.", "تم تسجيل الدخول.")
                    else tr(
                        "No login cookies found. Make sure you reached the YouTube home page first, then Save.",
                        "لم يتم العثور على بيانات تسجيل الدخول. تأكد من الوصول إلى الصفحة الرئيسية ليوتيوب ثم اضغط حفظ."
                    )
                )
            }
        )
        return
    }


    if (showVault) {
        VaultScreen(onClose = { showVault = false })
        return
    }

    val tabs = listOf(
        TabDef(tr("Download", "تنزيل"), Icons.Default.Add),
        TabDef(tr("Downloads", "التنزيلات"), Icons.AutoMirrored.Filled.List),
        TabDef(tr("Settings", "الإعدادات"), Icons.Default.Settings)
    )

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, t ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) }
                    )
                }
            }
        }
    ) { inner ->
        when (tab) {
            0 -> HomeTab(
                home = home,
                link = link,
                modifier = Modifier.padding(inner)
            )
            1 -> DownloadsTab(modifier = Modifier.padding(inner))
            else -> SettingsTab(
                signedIn = signedIn,
                onSignIn = { showLogin = true },
                onOpenVault = { showVault = true },
                onSignOut = {
                    Cookies.clear(context)
                    signedIn = false
                    toast(tr("Signed out", "تم تسجيل الخروج"))
                },
                onImport = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.padding(inner)
            )
        }
    }
}