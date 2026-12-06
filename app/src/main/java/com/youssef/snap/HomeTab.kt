package com.youssef.snap

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Thumbnail on the left, title and a subtitle on the right. Shows a placeholder while title is null. */
@Composable
fun PreviewRow(thumbUrl: String, title: String?, subtitle: String) {
    val context = LocalContext.current
    val thumb by produceState<ImageBitmap?>(null, thumbUrl) {
        value = Thumbs.load(context, thumbUrl)
    }
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            modifier = Modifier
                .width(128.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(placeholder)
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
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Box(
                    Modifier.fillMaxWidth().height(16.dp)
                        .clip(RoundedCornerShape(4.dp)).background(placeholder)
                )
                Box(
                    Modifier.fillMaxWidth(0.6f).height(12.dp)
                        .clip(RoundedCornerShape(4.dp)).background(placeholder)
                )
            }
        }
    }
}

/** Friendly description of what the app is waiting for. */
fun loadingStageText(): String = when {
    !Engine.ready -> tr("Warming up the downloader...", "جارٍ تجهيز المحمّل...")
    Engine.updatingNow -> tr("Installing the latest downloader...", "جارٍ تثبيت أحدث إصدار من المحمّل...")
    else -> tr("Checking available qualities...", "جارٍ التحقق من الجودات المتاحة...")
}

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

    val info = home.info
    val title = info?.title ?: home.preview?.title
    val thumbUrl = info?.thumbUrl?.takeIf { it.isNotEmpty() } ?: home.preview?.thumbUrl ?: ""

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

        if (link != null) {
            // ---- instant preview (skeleton until the title arrives) ----
            val subtitle = when {
                info != null && info.isPlaylist ->
                    tr("Playlist, ${info.count} videos", "قائمة تشغيل، ${info.count} فيديو")
                else -> listOfNotNull(
                    home.preview?.channel?.takeIf { it.isNotEmpty() },
                    info?.durationSeconds?.takeIf { it > 0 }?.let { formatDuration(it) }
                ).joinToString(" · ")
            }
            PreviewRow(thumbUrl = thumbUrl, title = title, subtitle = subtitle)

            // ---- honest progress ----
            if (home.loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                    Column {
                        Text(loadingStageText(), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            tr(
                                "You can already pick a quality and start the download.",
                                "يمكنك اختيار الجودة وبدء التنزيل الآن."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            home.error?.let { msg ->
                Text(
                    tr(
                        "Couldn't load the exact details, but you can still download.",
                        "تعذّر تحميل التفاصيل الدقيقة، لكن يمكنك التنزيل."
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = { home.retryTick++ }) { Text(tr("Retry", "إعادة المحاولة")) }
            }

            // ---- qualities: defaults at once, exact list when the details arrive ----
            val heights = when {
                info != null -> if (info.isPlaylist) Quality.PLAYLIST_CHOICES else info.heights
                home.wholePlaylist -> Quality.PLAYLIST_CHOICES
                else -> Quality.DEFAULT_HEIGHTS
            }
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
                enabled = home.quality != null,
                onClick = {
                    val q = home.quality ?: return@Button
                    context.getSharedPreferences("snap", Context.MODE_PRIVATE)
                        .edit().putInt("last_quality", q).apply()
                    DownloadService.start(
                        context = context,
                        url = link,
                        quality = q,
                        isPlaylist = info?.isPlaylist ?: home.wholePlaylist,
                        title = title ?: link,
                        thumbUrl = thumbUrl,
                        info = info
                    )
                    note = tr("Added to the Downloads tab", "تمت الإضافة إلى التنزيلات")
                }
            ) { Text(tr("Download", "تنزيل")) }
        }

        if (note.isNotEmpty()) {
            Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}