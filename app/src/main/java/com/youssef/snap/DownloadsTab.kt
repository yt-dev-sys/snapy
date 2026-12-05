package com.youssef.snap

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

private fun formatDate(ts: Long): String =
    if (ts <= 0L) "" else
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))

@Composable
fun DownloadsTab(modifier: Modifier = Modifier) {
    val list = HistoryStore.items

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(tr("Downloads", "التنزيلات"), style = MaterialTheme.typography.headlineSmall)
            TextButton(
                enabled = list.any { it.state != DlState.RUNNING && it.state != DlState.QUEUED },
                onClick = { HistoryStore.clearFinished() }
            ) { Text(tr("Clear finished", "مسح المكتملة")) }
        }

        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    tr("Nothing downloaded yet", "لا توجد تنزيلات بعد"),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(list, key = { it.id }) { item ->
                    DownloadCard(item)
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(item: DownloadItem) {
    val context = LocalContext.current
    val thumb by produceState<ImageBitmap?>(null, item.thumbUrl) {
        value = Thumbs.load(context, item.thumbUrl)
    }

    val durationText =
        (if (item.isPlaylist) tr("Playlist · ", "قائمة تشغيل · ") else "") +
                formatDuration(item.durationSeconds)
    val estimated = item.state == DlState.RUNNING || item.state == DlState.QUEUED
    val sizeText = qualityLabel(item.quality) + " · " +
            if (item.sizeBytes > 0) (if (estimated) "~" else "") + formatMb(item.sizeBytes)
            else "-- MB"

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .width(128.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (item.quality == Quality.AUDIO) {
                        Text(
                            "MP3",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        durationText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        sizeText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (item.state) {
                DlState.QUEUED -> {
                    Text(
                        tr("Queued", "في قائمة الانتظار") +
                                (if (item.detail.isNotEmpty()) " · ${item.detail}" else ""),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(onClick = { DownloadService.cancel(context, item.id) }) {
                        Text(tr("Cancel", "إلغاء"))
                    }
                }

                DlState.RUNNING -> {
                    if (item.progress > 0f) {
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val parts = listOfNotNull(
                        if (item.progress > 0f) "${(item.progress * 100).toInt()}%"
                        else tr("Starting...", "جارٍ البدء..."),
                        item.speed.takeIf { it.isNotEmpty() },
                        if (item.etaSeconds >= 0) tr("ETA", "المتبقي") + " ${formatEta(item.etaSeconds)}" else null,
                        item.detail.takeIf { it.isNotEmpty() }
                    )
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { DownloadService.cancel(context, item.id) }) {
                        Text(tr("Cancel", "إلغاء"))
                    }
                }

                DlState.DONE -> {
                    Text(
                        tr("Done · ${item.savedCount} file(s)", "تم · ${item.savedCount} ملف"),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    val extra = listOf(item.detail, formatDate(item.finishedAt))
                        .filter { it.isNotEmpty() }
                        .joinToString(" · ")
                    if (extra.isNotEmpty()) {
                        Text(extra, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { HistoryStore.remove(item.id) }) {
                        Text(tr("Remove from list", "إزالة من القائمة"))
                    }
                }

                DlState.FAILED, DlState.CANCELLED -> {
                    val label = if (item.state == DlState.FAILED) tr("Failed", "فشل")
                    else tr("Cancelled", "ملغى")
                    val extra = listOf(label, item.detail, formatDate(item.finishedAt))
                        .filter { it.isNotEmpty() }
                        .joinToString(" · ")
                    Text(extra, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                HistoryStore.remove(item.id)
                                DownloadService.restart(context, item)
                            }
                        ) { Text(tr("Retry", "إعادة المحاولة")) }
                        TextButton(onClick = { HistoryStore.remove(item.id) }) {
                            Text(tr("Remove", "إزالة"))
                        }
                    }
                }
            }
        }
    }
}