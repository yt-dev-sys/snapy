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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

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

    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadingText by remember { mutableStateOf(tr("Starting engine...", "جارٍ تشغيل المحرك...")) }
    var selected by remember { mutableStateOf<Int?>(null) }

    val isPlaylistUrl = url?.contains("/playlist?") == true

    LaunchedEffect(url) {
        if (url == null) {
            error = tr(
                "No link found in what was shared.",
                "لم يتم العثور على رابط فيما تمت مشاركته."
            )
            return@LaunchedEffect
        }
        var waited = 0
        while (!Engine.ready && Engine.error == null && waited < 60_000) {
            delay(250)
            waited += 250
        }
        if (!Engine.ready) {
            error = "Engine not ready: ${Engine.error ?: "timed out"}"
            return@LaunchedEffect
        }
        loadingText = tr("Getting video info...", "جارٍ جلب معلومات الفيديو...")
        try {
            val i = Downloader.fetchInfo(context, url, isPlaylistUrl)
            val heights = if (i.isPlaylist) Quality.PLAYLIST_CHOICES else i.heights
            val last = prefs.getInt("last_quality", Quality.BEST)
            val valid = last == Quality.BEST || last == Quality.AUDIO || last in heights
            selected = if (valid) last else Quality.BEST
            info = i
        } catch (e: Exception) {
            error = e.message ?: "Could not read this link"
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val i = info
            when {
                error != null -> {
                    Text(
                        tr("Can't download this", "تعذّر التنزيل"),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(error!!, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("Close", "إغلاق"))
                    }
                }

                i == null -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(loadingText)
                    }
                }

                else -> {
                    Text(
                        i.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (i.isPlaylist) {
                        Text(
                            tr("Playlist, ${i.count} videos", "قائمة تشغيل، ${i.count} فيديو"),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    val heights = if (i.isPlaylist) Quality.PLAYLIST_CHOICES else i.heights

                    Column(
                        modifier = Modifier
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            tr("Music", "موسيقى"),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 8.dp)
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
                        enabled = selected != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val q = selected ?: return@Button
                            prefs.edit().putInt("last_quality", q).apply()
                            DownloadService.start(context.applicationContext, url!!, i, q)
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