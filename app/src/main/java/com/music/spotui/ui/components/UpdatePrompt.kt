package com.music.spotui.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.BuildConfig
import com.music.spotui.data.api.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Launch-time update popup for a newer GitHub release: Update / Skip this version /
 * Never show again. Tapping outside just closes it until the next launch.
 */
@Composable
fun UpdatePrompt() {
    val context = LocalContext.current
    var update by remember { mutableStateOf<UpdateChecker.Update?>(null) }

    LaunchedEffect(Unit) {
        update = withContext(Dispatchers.IO) {
            runCatching { UpdateChecker.check(context, BuildConfig.VERSION_NAME) }.getOrNull()
        }?.takeIf { UpdateChecker.shouldPrompt(context, it) }
    }

    val info = update ?: return
    AlertDialog(
        onDismissRequest = { update = null },
        title = { Text("Update available") },
        text = { Text("Spotui ${info.version} is out (you have ${BuildConfig.VERSION_NAME}). Update to get the latest fixes and features.") },
        confirmButton = {
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.url))) }
                update = null
            }) { Text("Update") }
        },
        dismissButton = {
            TextButton(onClick = {
                UpdateChecker.neverPrompt(context)
                update = null
            }) { Text("Never show again") }
            TextButton(onClick = {
                UpdateChecker.skip(context, info)
                update = null
            }) { Text("Skip") }
        },
    )
}
