package com.youssef.snap

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeTab(
    home: HomeViewModel,
    link: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var note by remember { mutableStateOf("") }
    LaunchedEffect(link) { note = "" }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("YT Downloader", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = home.url,
            onValueChange = {
                home.url = it
                if (it.contains("/playlist?")) home.wholePlaylist = true
            },
            label = { Text(tr("Paste a YouTube link", "الصق رابط يوتيوب")) },
            modifier = Modifier.fillMaxWidth()
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = home.wholePlaylist, onCheckedChange = { home.wholePlaylist = it })
            Spacer(Modifier.width(8.dp))
            Text(tr("Whole playlist", "قائمة التشغيل كاملة"))
        }

        if (home.loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                Text(
                    if (Engine.ready) tr("Getting video info...", "جارٍ جلب معلومات الفيديو...")
                    else tr("Starting engine...", "جارٍ تشغيل المحرك..."),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        home.error?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { home.retryTick++ }) { Text(tr("Retry", "إعادة المحاولة")) }
        }

        home.info?.let { i ->
            Text(i.title, style = MaterialTheme.typography.titleMedium)
            Text(
                if (i.isPlaylist) tr("Playlist, ${i.count} videos", "قائمة تشغيل، ${i.count} فيديو")
                else tr("Single video", "فيديو واحد"),
                style = MaterialTheme.typography.bodySmall
            )

            val heights = if (i.isPlaylist) Quality.PLAYLIST_CHOICES else i.heights
            val options: List<Pair<Int, String>> =
                listOf(Quality.BEST to qualityLabel(Quality.BEST)) +
                        heights.map { it to "${it}p" } +
                        listOf(Quality.AUDIO to tr("Audio (mp3)", "صوت (mp3)"))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                options.forEach { (value, label) ->
                    FilterChip(
                        selected = home.quality == value,
                        onClick = { home.quality = value },
                        label = { Text(label) }
                    )
                }
            }

            Button(
                enabled = home.quality != null && link != null,
                onClick = {
                    val q = home.quality ?: return@Button
                    val l = link ?: return@Button
                    DownloadService.start(context, l, i, q)
                    note = tr("Added to the Downloads tab", "تمت الإضافة إلى التنزيلات")
                }
            ) { Text(tr("Download", "تنزيل")) }
        }

        if (note.isNotEmpty()) {
            Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}