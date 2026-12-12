package com.youssef.snap

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Shown while an older vault is being moved to its new location. */
@Composable
fun MigratingScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(24.dp))
        Text(
            tr(
                "Moving your vault to a location that survives uninstalling...",
                "جارٍ نقل الخزنة إلى موقع يبقى بعد حذف التطبيق..."
            ),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            tr(
                "This can take a minute. Please keep the app open.",
                "قد يستغرق هذا دقيقة. يرجى إبقاء التطبيق مفتوحًا."
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** Puts every vault file back into the gallery / music library. */
@Composable
fun RestoreAllButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    TextButton(
        enabled = Vault.items.isNotEmpty() && progress == null,
        onClick = { confirm = true }
    ) { Text(tr("Restore all", "استعادة الكل")) }

    if (confirm) {
        val count = Vault.items.size
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Restore all to the gallery?", "استعادة الكل إلى المعرض؟")) },
            text = {
                Text(
                    tr(
                        "All $count file(s) go back to your gallery (in a Snap Vault folder) and the vault becomes empty.\n\n" +
                                "Tip: vault files stay on your phone even if you uninstall the app. To show them in the gallery without the app, restore them here first, or delete the .nomedia file in Android/media/com.youssef.snap/vault.",
                        "ستعود جميع الملفات ($count) إلى المعرض داخل مجلد Snap Vault وستصبح الخزنة فارغة.\n\n" +
                                "ملاحظة: تبقى ملفات الخزنة على هاتفك حتى لو حذفت التطبيق. لإظهارها في المعرض بدون التطبيق، استعدها من هنا أولًا، أو احذف ملف .nomedia في Android/media/com.youssef.snap/vault."
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch {
                        val list = Vault.items.toList()
                        var failed = 0
                        for ((i, item) in list.withIndex()) {
                            progress = Pair(i + 1, list.size)
                            if (!Vault.restore(context, item)) failed++
                        }
                        progress = null
                        Toast.makeText(
                            context,
                            if (failed == 0) tr("All files restored to your gallery", "تمت استعادة جميع الملفات إلى المعرض")
                            else tr("$failed file(s) could not be restored", "تعذّرت استعادة $failed من الملفات"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }) { Text(tr("Restore all", "استعادة الكل")) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(tr("Cancel", "إلغاء")) }
            }
        )
    }

    progress?.let { (n, total) ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(tr("Restoring...", "جارٍ الاستعادة...")) },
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