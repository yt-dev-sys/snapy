package com.youssef.snap

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class Page {
    ROOT,
    DOWNLOAD, NOTIFICATIONS, THEMES, ACCOUNT, LANGUAGE, ABOUT,
    MAX_TASKS, THEME_PICK, LANGUAGE_PICK
}

private fun parentOf(p: Page): Page = when (p) {
    Page.MAX_TASKS -> Page.DOWNLOAD
    Page.THEME_PICK -> Page.THEMES
    Page.LANGUAGE_PICK -> Page.LANGUAGE
    else -> Page.ROOT
}

private fun pageTitle(p: Page): String = when (p) {
    Page.ROOT -> tr("Settings", "الإعدادات")
    Page.DOWNLOAD -> tr("Download settings", "إعدادات التنزيل")
    Page.NOTIFICATIONS -> tr("Notifications", "الإشعارات")
    Page.THEMES -> tr("Themes", "السمات")
    Page.ACCOUNT -> tr("Account", "الحساب")
    Page.LANGUAGE -> tr("Language", "اللغة")
    Page.ABOUT -> tr("About", "حول التطبيق")
    Page.MAX_TASKS -> tr("Max download tasks", "الحد الأقصى لمهام التنزيل")
    Page.THEME_PICK -> tr("Color theme", "سمة الألوان")
    Page.LANGUAGE_PICK -> tr("App language", "لغة التطبيق")
}

private fun themeName(t: AppTheme): String = when (t) {
    AppTheme.ROSE_MAGENTA -> tr("Rose magenta", "وردي أرجواني")
    AppTheme.OCEAN_NAVY -> tr("Ocean navy", "أزرق محيطي")
    AppTheme.EMBER_ORANGE -> tr("Ember orange", "برتقالي جمري")
    AppTheme.FOREST_EMERALD -> tr("Forest emerald", "زمردي غابي")
    AppTheme.AMOLED_VIOLET -> tr("AMOLED violet", "بنفسجي AMOLED")
    AppTheme.MIDNIGHT_CYAN -> tr("Midnight cyan", "سماوي منتصف الليل")
}

@Composable
fun SettingsTab(
    signedIn: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onImport: () -> Unit,
    onOpenVault: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Page.ROOT) }

    // Back gesture / button goes up one level while inside a settings page
    BackHandler(enabled = page != Page.ROOT) { page = parentOf(page) }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                UserPrefs.saveFolder(uri.toString())
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    tr("Could not use this folder", "تعذّر استخدام هذا المجلد"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // ---- header: back arrow + page title ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (page != Page.ROOT) {
                IconButton(onClick = { page = parentOf(page) }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = tr("Back", "رجوع")
                    )
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Text(pageTitle(page), style = MaterialTheme.typography.headlineSmall)
        }

        // ---- page content ----
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when (page) {
                Page.ROOT -> RootPage(signedIn, onOpenVault) { page = it }
                Page.DOWNLOAD -> DownloadPage(
                    onOpen = { page = it },
                    onPickFolder = { folderLauncher.launch(null) }
                )
                Page.NOTIFICATIONS -> NotificationsPage()
                Page.THEMES -> ThemesPage { page = it }
                Page.ACCOUNT -> AccountPage(signedIn, onSignIn, onSignOut, onImport)
                Page.LANGUAGE -> LanguagePage { page = it }
                Page.ABOUT -> AboutPage()
                Page.MAX_TASKS -> MaxTasksPage()
                Page.THEME_PICK -> ThemePickPage()
                Page.LANGUAGE_PICK -> LanguagePickPage()
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// ====================================================================== level 1

@Composable
private fun RootPage(signedIn: Boolean, onOpenVault: () -> Unit, onOpen: (Page) -> Unit) {
    NavRow(
        tr("Download settings", "إعدادات التنزيل"),
        tr("Path, tasks, mobile data", "المسار، المهام، بيانات الجوال")
    ) { onOpen(Page.DOWNLOAD) }

    NavRow(
        tr("Notifications", "الإشعارات"),
        if (UserPrefs.notificationsEnabled) tr("On", "مفعّلة") else tr("Off", "متوقفة")
    ) { onOpen(Page.NOTIFICATIONS) }

    NavRow(tr("Themes", "السمات"), themeName(AppSettings.theme)) { onOpen(Page.THEMES) }

    NavRow(
        tr("Account", "الحساب"),
        if (signedIn) tr("Signed in", "تم تسجيل الدخول") else tr("Signed out", "غير مسجّل الدخول")
    ) { onOpen(Page.ACCOUNT) }

    NavRow(
        tr("Vault", "الخزنة"),
        tr("Hide photos, videos and audio", "إخفاء الصور والفيديو والصوت")
    ) { onOpenVault() }

    NavRow(tr("Language", "اللغة"), UserPrefs.language.label) { onOpen(Page.LANGUAGE) }

    NavRow(tr("About", "حول التطبيق"), APP_VERSION) { onOpen(Page.ABOUT) }
}

// ====================================================================== level 2

@Composable
private fun DownloadPage(onOpen: (Page) -> Unit, onPickFolder: () -> Unit) {
    // Download path: tapping it opens the folder picker directly
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onPickFolder)
            .padding(horizontal = 8.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(tr("Download path", "مسار التنزيل"), style = MaterialTheme.typography.bodyLarge)
            Text(
                UserPrefs.downloadTreeUri?.let { prettyTree(it) }
                    ?: tr(
                        "Movies/Snap and Music/Snap (default)",
                        "Movies/Snap و Music/Snap (الافتراضي)"
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (UserPrefs.downloadTreeUri != null) {
            TextButton(onClick = { UserPrefs.saveFolder(null) }) {
                Text(tr("Reset", "إعادة تعيين"))
            }
        }
    }

    NavRow(
        tr("Max download tasks", "الحد الأقصى لمهام التنزيل"),
        UserPrefs.maxTasks.toString()
    ) { onOpen(Page.MAX_TASKS) }

    SwitchRow(
        tr("Download via mobile data", "التنزيل عبر بيانات الجوال"),
        UserPrefs.allowMobileData
    ) {
        UserPrefs.saveMobileData(it)
        DownloadService.nudge()
    }
}

@Composable
private fun NotificationsPage() {
    SwitchRow(tr("Notifications", "الإشعارات"), UserPrefs.notificationsEnabled) {
        UserPrefs.saveNotifications(it)
    }
    SwitchRow(
        tr("Download progress", "تقدم التنزيل"),
        UserPrefs.notifProgress,
        enabled = UserPrefs.notificationsEnabled,
        indent = true
    ) { UserPrefs.saveNotifProgress(it) }
    SwitchRow(
        tr("Download complete", "اكتمال التنزيل"),
        UserPrefs.notifComplete,
        enabled = UserPrefs.notificationsEnabled,
        indent = true
    ) { UserPrefs.saveNotifComplete(it) }
}

@Composable
private fun ThemesPage(onOpen: (Page) -> Unit) {
    NavRow(tr("Color theme", "سمة الألوان"), themeName(AppSettings.theme)) {
        onOpen(Page.THEME_PICK)
    }
}

@Composable
private fun AccountPage(
    signedIn: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onImport: () -> Unit
) {
    if (signedIn) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                tr("Signed in", "تم تسجيل الدخول"),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge
            )
            OutlinedButton(onClick = onSignOut) { Text(tr("Sign out", "تسجيل الخروج")) }
        }
    } else {
        Button(
            onClick = onSignIn,
            modifier = Modifier.fillMaxWidth()
        ) { Text(tr("Sign in with YouTube", "تسجيل الدخول بحساب يوتيوب")) }
        OutlinedButton(
            onClick = onImport,
            modifier = Modifier.fillMaxWidth()
        ) { Text(tr("Import cookies.txt", "استيراد cookies.txt")) }
    }
}

@Composable
private fun LanguagePage(onOpen: (Page) -> Unit) {
    NavRow(tr("App language", "لغة التطبيق"), UserPrefs.language.label) {
        onOpen(Page.LANGUAGE_PICK)
    }
}

@Composable
private fun AboutPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = Updater.state

    fun installNow() {
        if (!Updater.install(context)) {
            Toast.makeText(
                context,
                tr(
                    "Allow installs from Snap, then tap Install again.",
                    "اسمح بالتثبيت من Snap ثم اضغط تثبيت مرة أخرى."
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            tr("App version", "إصدار التطبيق"),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        Text(APP_VERSION, style = MaterialTheme.typography.bodyLarge)
    }

    when (state) {
        // Downloaded and verified: the button installs it
        is UpdateState.Ready -> {
            Text(
                tr("A new version is ready to install.", "إصدار جديد جاهز للتثبيت."),
                modifier = Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = { installNow() },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("Install update v${state.version}", "تثبيت التحديث v${state.version}")) }
        }

        // Found earlier but not downloaded (cancelled or failed)
        is UpdateState.Available -> {
            Text(
                tr("Version ${state.version} is available.", "الإصدار ${state.version} متاح."),
                modifier = Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = { scope.launch { Updater.download(context) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("Download update v${state.version}", "تنزيل التحديث v${state.version}")) }
        }

        is UpdateState.Downloading -> Column(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                tr("Downloading version ${state.version}...", "جارٍ تنزيل الإصدار ${state.version}...") +
                        if (state.percent >= 0) " ${state.percent}%" else ""
            )
            if (state.percent >= 0) {
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedButton(
                onClick = { Updater.cancel(context) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("Cancel", "إلغاء")) }
        }

        is UpdateState.Checking -> Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 3.dp)
            Text(tr("Checking for updates...", "جارٍ التحقق من التحديثات..."))
        }

        // Nothing known yet: Idle, UpToDate or Failed
        else -> {
            Button(
                onClick = { scope.launch { Updater.check(context, auto = false) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("Check for updates", "التحقق من التحديثات")) }

            if (state is UpdateState.UpToDate) {
                Text(
                    tr("You're up to date.", "أنت تستخدم أحدث إصدار."),
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
            if (state is UpdateState.Failed) {
                Text(
                    state.message,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
// ====================================================================== level 3

@Composable
private fun MaxTasksPage() {
    var value by remember { mutableFloatStateOf(UserPrefs.maxTasks.toFloat()) }

    Text(
        tr(
            "How many downloads can run at the same time. The rest wait in the queue.",
            "عدد التنزيلات التي يمكن تشغيلها في وقت واحد. الباقي ينتظر في القائمة."
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
    Spacer(Modifier.height(16.dp))
    Text(
        value.roundToInt().toString(),
        style = MaterialTheme.typography.displaySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
    Slider(
        value = value,
        onValueChange = { value = it },
        onValueChangeFinished = {
            UserPrefs.saveMaxTasks(value.roundToInt())
            DownloadService.nudge()
        },
        valueRange = 1f..5f,
        steps = 3
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("1", style = MaterialTheme.typography.bodySmall)
        Text("5", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ThemePickPage() {
    AppTheme.entries.forEach { theme ->
        CheckRow(
            label = themeName(theme),
            checked = theme == AppSettings.theme,
            swatch = theme
        ) { AppSettings.chooseTheme(theme) }
    }
}

@Composable
private fun LanguagePickPage() {
    AppLanguage.entries.forEach { lang ->
        CheckRow(
            label = lang.label,
            checked = lang == UserPrefs.language
        ) { UserPrefs.saveLanguage(lang) }
    }
}

// ====================================================================== building blocks

/** A tappable row with an optional summary line and a chevron. */
@Composable
private fun NavRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    indent: Boolean = false,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indent) 24.dp else 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        )
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun CheckRow(
    label: String,
    checked: Boolean,
    swatch: AppTheme? = null,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onSelect() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = { onSelect() })
        if (swatch != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(swatch.colors.background)
                    .border(1.dp, swatch.colors.outline, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(swatch.colors.primary)
                )
            }
        }
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}