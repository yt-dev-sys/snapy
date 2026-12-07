package com.youssef.snap

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/** Asks "Install now?" once an update has been downloaded and verified. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val state = Updater.state

    if (state is UpdateState.Ready && !Updater.dialogDismissed) {
        AlertDialog(
            onDismissRequest = { Updater.dialogDismissed = true },
            title = { Text(tr("Update ready", "التحديث جاهز")) },
            text = {
                Text(
                    tr(
                        "Version ${state.version} has been downloaded. Install it now?",
                        "تم تنزيل الإصدار ${state.version}. هل تريد تثبيته الآن؟"
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (Updater.install(context)) {
                        Updater.dialogDismissed = true
                    } else {
                        Toast.makeText(
                            context,
                            tr(
                                "Allow installs from Snap, then tap Install again.",
                                "اسمح بالتثبيت من Snap ثم اضغط تثبيت مرة أخرى."
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }) { Text(tr("Install", "تثبيت")) }
            },
            dismissButton = {
                TextButton(onClick = { Updater.dialogDismissed = true }) {
                    Text(tr("Later", "لاحقًا"))
                }
            }
        )
    }
}