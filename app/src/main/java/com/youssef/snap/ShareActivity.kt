package com.youssef.snap

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = Regex("https?://\\S+").find(shared)?.value

        setContent {
            val direction =
                if (UserPrefs.language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                MaterialTheme(colorScheme = AppSettings.theme.colors) {
                    ShareSheet(url = url, onClose = { finish() })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(url: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("snap", Context.MODE_PRIVATE) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isPlaylistUrl = url?.contains("/playlist?") == true

    var preview by remember { mutableStateOf<Preview?>(null) }
    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var loading by remember { mutableStateOf(url != null) }
    var infoFailed by remember { mutableStateOf(false) }
    var selected by remember {
        val last = prefs.getInt("last_quality", Quality.BEST)
        mutableStateOf(
            Quality.snap(last, if (isPlaylistUrl) Quality.PLAYLIST_CHOICES else Quality.DEFAULT_HEIGHTS)
        )
    }

    // Instant preview
    LaunchedEffect(url) {
        if (url != null) preview = PreviewFetcher.fetch(url)
    }

    // Exact qualities in the background
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        if (!Engine.awaitReady()) {
            infoFailed = true
            loading = false
            return@LaunchedEffect
        }
        try {
            val i = Downloader.fetchInfo(context, url, isPlaylistUrl)
            info = i
            selected = Quality.snap(selected, if (i.isPlaylist) Quality.PLAYLIST_CHOICES else i.heights)
        } catch (e: Exception) {
            infoFailed = true
        }
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (url == null) {
                Text(
                    tr("Can't download this", "تعذّر التنزيل"),
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    tr(
                        "No link found in what was shared.",
                        "لم يتم العثور على رابط فيما تمت مشاركته."
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Close", "إغلاق"))
                }
            } else {
                val title = info?.title ?: preview?.title
                val thumbUrl = info?.thumbUrl?.takeIf { it.isNotEmpty() } ?: preview?.thumbUrl ?: ""
                val subtitle = when {
                    info != null && info!!.isPlaylist ->
                        tr("Playlist, ${info!!.count} videos", "قائمة تشغيل، ${info!!.count} فيديو")
                    else -> preview?.channel.orEmpty()
                }
                PreviewRow(thumbUrl = thumbUrl, title = title, subtitle = subtitle)

                if (loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 3.dp)
                        Text(loadingStageText(), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (infoFailed) {
                    Text(
                        tr(
                            "Couldn't load the exact details, but you can still download.",
                            "تعذّر تحميل التفاصيل الدقيقة، لكن يمكنك التنزيل."
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                val heights = when {
                    info != null -> if (info!!.isPlaylist) Quality.PLAYLIST_CHOICES else info!!.heights
                    isPlaylistUrl -> Quality.PLAYLIST_CHOICES
                    else -> Quality.DEFAULT_HEIGHTS
                }

                Column(
                    modifier = Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        tr("Music", "موسيقى"),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    OptionRow("MP3", selected == Quality.AUDIO) { selected = Quality.AUDIO }

                    Text(
                        tr("Video", "فيديو"),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                    OptionRow(
                        tr("Best available", "أفضل جودة متاحة"),
                        selected == Quality.BEST
                    ) { selected = Quality.BEST }
                    heights.forEach { h ->
                        OptionRow("${h}p", selected == h) { selected = h }
                    }
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        prefs.edit().putInt("last_quality", selected).apply()
                        DownloadService.start(
                            context = context.applicationContext,
                            url = url,
                            quality = selected,
                            isPlaylist = info?.isPlaylist ?: isPlaylistUrl,
                            title = title ?: url,
                            thumbUrl = thumbUrl,
                            info = info
                        )
                        Toast.makeText(
                            context,
                            tr("Download started", "بدأ التنزيل"),
                            Toast.LENGTH_SHORT
                        ).show()
                        onClose()
                    }
                ) { Text(tr("Download", "تنزيل")) }
            }
        }
    }
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        RadioButton(selected = selected, onClick = onClick)
    }
}