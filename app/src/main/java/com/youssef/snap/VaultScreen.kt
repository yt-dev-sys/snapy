package com.youssef.snap

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** The file picker for the vault: multiple files, read and write access (so originals can be removed). */
private class PickMedia : ActivityResultContract<Array<String>, List<Uri>>() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, input)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        val clip = intent.clipData
        if (clip != null) return (0 until clip.itemCount).map { clip.getItemAt(it).uri }
        return listOfNotNull(intent.data)
    }
}

// ============================================================================ entry

@Composable
fun VaultScreen(onClose: () -> Unit) {
    val activity = LocalContext.current.findActivity()

    // Block screenshots and hide the preview in the recent apps list; lock again on exit
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            Vault.suppressLock = false
            Vault.lock()
        }
    }
    BackHandler { onClose() }

    Surface(modifier = Modifier.fillMaxSize()) {
        when {
            Vault.migrating -> MigratingScreen()
            !Vault.hasPin -> PinSetup(onBack = onClose)
            !Vault.unlocked -> PinEntry(onBack = onClose)
            else -> VaultContent(onClose = onClose)
        }
    }
}

// ============================================================================ PIN screens

@Composable
private fun PinSetup(onBack: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var entry by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }

    PinScreen(
        title = if (first == null) tr("Create a PIN", "أنشئ رمز PIN") else tr("Repeat the PIN", "أعد إدخال الرمز"),
        subtitle = tr(
            "Choose 4 digits. You'll need them every time you open the vault.",
            "اختر 4 أرقام. ستحتاجها في كل مرة تفتح فيها الخزنة."
        ),
        filled = entry.length,
        message = if (mismatch) tr("The PINs don't match. Try again.", "الرمزان غير متطابقين. حاول مرة أخرى.") else "",
        isError = true,
        enabled = true,
        onBack = onBack,
        onDigit = { d ->
            val e = entry + d
            mismatch = false
            if (e.length < 4) {
                entry = e
            } else {
                entry = ""
                val firstPin = first
                if (firstPin == null) {
                    first = e
                } else if (firstPin == e) {
                    Vault.createPin(e)
                } else {
                    first = null
                    mismatch = true
                }
            }
        },
        onBackspace = { entry = entry.dropLast(1) }
    )
}

@Composable
private fun PinEntry(onBack: () -> Unit) {
    val context = LocalContext.current
    var entry by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var wait by remember { mutableIntStateOf(Vault.waitSeconds()) }
    var showForgot by remember { mutableStateOf(false) }

    // countdown while locked out
    LaunchedEffect(wait > 0) {
        while (wait > 0) {
            delay(1000)
            wait = Vault.waitSeconds()
        }
    }

    val message = when {
        wait > 0 -> tr("Too many attempts. Try again in $wait s.", "محاولات كثيرة. حاول بعد $wait ث.")
        wrong -> if (Vault.triesLeft() > 0)
            tr("Wrong PIN. ${Vault.triesLeft()} tries left.", "رمز خاطئ. تبقّت ${Vault.triesLeft()} محاولات.")
        else tr("Wrong PIN.", "رمز خاطئ.")
        else -> ""
    }

    PinScreen(
        title = tr("Enter your PIN", "أدخل رمز PIN"),
        subtitle = tr("The vault is locked.", "الخزنة مقفلة."),
        filled = entry.length,
        message = message,
        isError = true,
        enabled = wait == 0,
        onBack = onBack,
        onDigit = { d ->
            val e = entry + d
            if (e.length < 4) {
                entry = e
                wrong = false
            } else {
                entry = ""
                if (!Vault.tryUnlock(e)) {
                    wrong = true
                    wait = Vault.waitSeconds()
                }
            }
        },
        onBackspace = { entry = entry.dropLast(1) },
        extra = {
            TextButton(onClick = { showForgot = true }) {
                Text(tr("Forgot PIN?", "نسيت الرمز؟"))
            }
        }
    )

    if (showForgot) {
        AlertDialog(
            onDismissRequest = { showForgot = false },
            title = { Text(tr("Forgot your PIN?", "نسيت الرمز؟")) },
            text = {
                Text(
                    tr(
                        "The vault can only be reset by erasing everything in it. All photos, videos and audio inside will be deleted permanently.",
                        "لا يمكن إعادة تعيين الخزنة إلا بمسح كل ما فيها. سيتم حذف جميع الصور والفيديوهات والصوتيات نهائيًا."
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showForgot = false
                    Vault.resetAll(context)
                }) { Text(tr("Erase and reset", "مسح وإعادة تعيين")) }
            },
            dismissButton = {
                TextButton(onClick = { showForgot = false }) { Text(tr("Cancel", "إلغاء")) }
            }
        )
    }
}

@Composable
private fun PinScreen(
    title: String,
    subtitle: String,
    filled: Int,
    message: String,
    isError: Boolean,
    enabled: Boolean,
    onBack: () -> Unit,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    extra: @Composable () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "رجوع"))
            }
        }
        Spacer(Modifier.weight(1f))
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(4) { i ->
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(
                            if (i < filled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant
                        )
                )
            }
        }
        Text(
            message,
            modifier = Modifier.heightIn(min = 48.dp).padding(top = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))

        // digits keep the same layout in every language
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            PinPad(enabled = enabled, onDigit = onDigit, onBackspace = onBackspace)
        }
        extra()
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun PinPad(enabled: Boolean, onDigit: (String) -> Unit, onBackspace: () -> Unit) {
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { d -> PadKey(d, enabled) { onDigit(d) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.size(72.dp))
            PadKey("0", enabled) { onDigit("0") }
            PadKey("⌫", true) { onBackspace() }
        }
    }
}

@Composable
private fun PadKey(label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(72.dp),
        shape = CircleShape,
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(label, style = MaterialTheme.typography.headlineSmall)
    }
}

// ============================================================================ vault content

@Composable
private fun VaultContent(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by rememberSaveable { mutableIntStateOf(0) }          // 0 photos, 1 videos, 2 audios
    var viewing by remember { mutableStateOf<Int?>(null) }
    var importing by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val type = when (tab) {
        1 -> VaultType.VIDEO
        2 -> VaultType.AUDIO
        else -> VaultType.PHOTO
    }
    val shown = Vault.items.filter { it.type == type }

    // Android asks the user before another app's files are deleted
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        Vault.suppressLock = false
        Toast.makeText(
            context,
            if (result.resultCode == Activity.RESULT_OK)
                tr("The originals were removed from your gallery.", "تمت إزالة الملفات الأصلية من المعرض.")
            else
                tr("The originals were kept in your gallery.", "تم الاحتفاظ بالملفات الأصلية في المعرض."),
            Toast.LENGTH_LONG
        ).show()
    }

    val pickLauncher = rememberLauncherForActivityResult(PickMedia()) { uris ->
        Vault.suppressLock = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult

        scope.launch {
            var added = 0
            var notRemoved = 0
            val deletable = ArrayList<Uri>()

            for ((index, uri) in uris.withIndex()) {
                importing = Pair(index + 1, uris.size)
                val item = Vault.importUri(context, uri, type)
                if (item != null) {
                    added++
                    val gallery = Vault.mediaStoreUri(uri)
                    if (gallery != null) deletable.add(gallery)
                    else if (!Vault.tryDeleteDocument(context, uri)) notRemoved++
                }
            }
            importing = null

            if (deletable.isNotEmpty()) {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        val request = MediaStore.createDeleteRequest(context.contentResolver, deletable)
                        Vault.suppressLock = true
                        deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    } catch (e: Exception) {
                        notRemoved += deletable.size
                    }
                } else {
                    notRemoved += deletable.size
                }
            }

            Toast.makeText(
                context,
                tr("$added file(s) added to the vault", "تمت إضافة $added ملف إلى الخزنة"),
                Toast.LENGTH_SHORT
            ).show()
            if (notRemoved > 0) {
                Toast.makeText(
                    context,
                    tr(
                        "$notRemoved original(s) could not be removed. Delete them from your gallery.",
                        "تعذّرت إزالة $notRemoved من الملفات الأصلية. احذفها من المعرض."
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // Full-screen viewer
    val v = viewing
    if (v != null && v in shown.indices) {
        ViewerScreen(items = shown, startIndex = v, onClose = { viewing = null })
        return
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    Vault.suppressLock = true
                    pickLauncher.launch(
                        when (type) {
                            VaultType.PHOTO -> arrayOf("image/*")
                            VaultType.VIDEO -> arrayOf("video/*")
                            VaultType.AUDIO -> arrayOf("audio/*")
                        }
                    )
                },
                shape = CircleShape
            ) {
                Icon(Icons.Default.Add, contentDescription = tr("Add", "إضافة"))
            }
        }
    ) { inner ->
        Column(Modifier.padding(inner)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "رجوع"))
                }
                Text(tr("Vault", "الخزنة"), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                RestoreAllButton()
            }

            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(tr("Photos", "الصور")) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(tr("Videos", "الفيديو")) })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(tr("Audios", "الصوتيات")) })
            }

            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        when (type) {
                            VaultType.PHOTO -> tr("No photos yet. Tap + to hide some.", "لا توجد صور بعد. اضغط + لإخفاء بعضها.")
                            VaultType.VIDEO -> tr("No videos yet. Tap + to hide some.", "لا توجد فيديوهات بعد. اضغط + لإخفاء بعضها.")
                            VaultType.AUDIO -> tr("No audio yet. Tap + to hide some.", "لا توجد ملفات صوتية بعد. اضغط + لإخفاء بعضها.")
                        },
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (type == VaultType.AUDIO) {
                LazyColumn(
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 96.dp)
                ) {
                    items(shown, key = { it.id }) { item ->
                        AudioRow(item) { viewing = shown.indexOfFirst { s -> s.id == item.id } }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(110.dp),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(shown, key = { it.id }) { item ->
                        ThumbCell(item) { viewing = shown.indexOfFirst { s -> s.id == item.id } }
                    }
                }
            }
        }
    }

    importing?.let { (n, total) ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(tr("Adding to the vault...", "جارٍ الإضافة إلى الخزنة...")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(tr("File $n of $total", "الملف $n من $total"))
                    LinearProgressIndicator(
                        progress = { n.toFloat() / total },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        )
    }
}

@Composable
private fun ThumbCell(item: VaultItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val thumb by produceState<ImageBitmap?>(null, item.id) {
        value = VaultImages.thumbnail(context, item)
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick)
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
        if (item.type == VaultType.VIDEO && item.durationMs > 0) {
            Text(
                formatDuration(item.durationMs / 1000),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
    }
}

@Composable
private fun AudioRow(item: VaultItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("♪", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                listOf(formatDuration(item.durationMs / 1000), formatMb(item.size)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ============================================================================ viewer and players

@Composable
private fun ViewerScreen(items: List<VaultItem>, startIndex: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = startIndex) { items.size }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    BackHandler { onClose() }
    LaunchedEffect(items.size) { if (items.isEmpty()) onClose() }

    val current = items.getOrNull(pagerState.currentPage)
    val isPhoto = items.firstOrNull()?.type == VaultType.PHOTO

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = isPhoto
        ) { page ->
            val item = items.getOrNull(page)
            if (item != null) {
                when (item.type) {
                    VaultType.PHOTO -> PhotoPage(item)
                    VaultType.VIDEO -> VideoPage(item)
                    VaultType.AUDIO -> AudioPage(item)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0x99000000))
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = tr("Close", "إغلاق"), tint = Color.White)
            }
            Text(
                "${pagerState.currentPage + 1} / ${items.size}",
                color = Color.White,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                enabled = current != null && !busy,
                onClick = {
                    val item = current ?: return@TextButton
                    scope.launch {
                        busy = true
                        val ok = Vault.restore(context, item)
                        busy = false
                        Toast.makeText(
                            context,
                            if (ok) tr("Restored to your gallery", "تمت الاستعادة إلى المعرض")
                            else tr("Could not restore this file", "تعذّرت استعادة الملف"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            ) { Text(tr("Restore", "استعادة"), color = Color.White) }
            TextButton(
                enabled = current != null && !busy,
                onClick = { confirmDelete = true }
            ) { Text(tr("Delete", "حذف"), color = Color(0xFFFF8A80)) }
        }

        if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }

    if (confirmDelete && current != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Delete permanently?", "حذف نهائيًا؟")) },
            text = {
                Text(
                    tr(
                        "This item will be erased from the vault and cannot be recovered.",
                        "سيتم مسح هذا العنصر من الخزنة ولا يمكن استرجاعه."
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch(Dispatchers.IO) { Vault.remove(context, current) }
                }) { Text(tr("Delete", "حذف")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(tr("Cancel", "إلغاء")) }
            }
        )
    }
}

@Composable
private fun PhotoPage(item: VaultItem) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, item.id) {
        value = VaultImages.full(context, item)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val img = image
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator()
        }
    }
}

@Composable
private fun VideoPage(item: VaultItem) {
    val context = LocalContext.current
    val videoView = remember { VideoView(context) }
    DisposableEffect(Unit) {
        onDispose { videoView.stopPlayback() }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            FrameLayout(ctx).apply {
                videoView.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
                addView(videoView)
                val controller = MediaController(ctx)
                controller.setAnchorView(this)
                videoView.setMediaController(controller)
                videoView.setVideoPath(Vault.fileOf(context, item).absolutePath)
                videoView.setOnPreparedListener { videoView.start() }
            }
        }
    )
}

@Composable
private fun AudioPage(item: VaultItem) {
    val context = LocalContext.current
    val player = remember { MediaPlayer() }
    var ready by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }

    DisposableEffect(item.id) {
        try {
            player.setDataSource(Vault.fileOf(context, item).absolutePath)
            player.prepare()
            duration = player.duration
            ready = true
            player.setOnCompletionListener {
                playing = false
                position = 0
                it.seekTo(0)
            }
        } catch (e: Exception) {
            ready = false
        }
        onDispose { player.release() }
    }

    LaunchedEffect(playing) {
        while (playing) {
            position = player.currentPosition
            delay(300)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("♪", style = MaterialTheme.typography.displayLarge, color = Color.White)
        Spacer(Modifier.height(16.dp))
        Text(
            item.name,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(24.dp))
        Slider(
            value = position.toFloat(),
            onValueChange = { position = it.toInt() },
            onValueChangeFinished = { if (ready) player.seekTo(position) },
            valueRange = 0f..maxOf(duration, 1).toFloat(),
            enabled = ready
        )
        Text(
            "${formatDuration(position / 1000L)} / ${formatDuration(duration / 1000L)}",
            color = Color.White,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(16.dp))
        Button(
            enabled = ready,
            onClick = {
                if (player.isPlaying) {
                    player.pause()
                    playing = false
                } else {
                    player.start()
                    playing = true
                }
            }
        ) {
            Text(if (playing) tr("Pause", "إيقاف مؤقت") else tr("Play", "تشغيل"))
        }
    }
}