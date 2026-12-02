package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.lossless.MornyeExtensionHost
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MornyeExtensionsScreen(navController: NavController, next: String = "") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val registries = remember { mutableStateListOf<String>().apply { addAll(MornyeExtensionHost.registryUrls(context)) } }
    val selected = remember { mutableStateListOf<String>().apply { addAll(MornyeExtensionHost.selected(context)) } }
    var extensions by remember { mutableStateOf<List<MornyeExtensionHost.CatalogEntry>>(emptyList()) }
    var installed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var registryInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Loading Mornye extensions…") }

    val leave: () -> Unit = {
        if (next == "home") {
            navController.navigate(Routes.Home.route) {
                popUpTo(Routes.MusicSource.route) { inclusive = true }
            }
        } else navController.popBackStack()
    }
    BackHandler(onBack = leave)

    fun refresh() = scope.launch {
        busy = "catalog"
        message = "Refreshing extension catalog…"
        runCatching {
            val catalog = withContext(Dispatchers.IO) {
                MornyeExtensionHost.catalog(context, registries.toList())
            }
            val local = withContext(Dispatchers.IO) { MornyeExtensionHost.installed(context) }
            extensions = catalog
            installed = local
            message = if (catalog.isEmpty()) "No download extensions were found in these registries." else ""
        }.onFailure { message = "Could not load extensions: ${it.message ?: "network error"}" }
        busy = ""
    }

    LaunchedEffect(Unit) { refresh() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
        ) {
            Text("Mornye extensions", color = Color(0xFF00C7B7), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "Install and select download extensions. Spotui will try your selected providers for FLAC playback and downloads.",
                color = Color(0xFFB3B3B3), fontSize = 14.sp, lineHeight = 20.sp,
                modifier = Modifier.padding(top = 8.dp, bottom = 18.dp),
            )

            Text("Extension registries", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            registries.forEach { url ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                        .background(Color(0xFF181818), RoundedCornerShape(10.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(url, color = Color(0xFFB3B3B3), fontSize = 11.sp, modifier = Modifier.weight(1f))
                    if (url != MornyeExtensionHost.DEFAULT_REGISTRY) {
                        TextButton(onClick = {
                            registries.remove(url)
                            MornyeExtensionHost.saveRegistries(context, registries.toList())
                            refresh()
                        }) { Text("Remove", color = Color(0xFFE57373)) }
                    }
                }
            }
            OutlinedTextField(
                value = registryInput,
                onValueChange = { registryInput = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                label = { Text("Add registry JSON URL") },
                singleLine = true,
            )
            Button(
                onClick = {
                    val url = registryInput.trim()
                    if (url.startsWith("https://") && url !in registries) {
                        registries.add(url)
                        MornyeExtensionHost.saveRegistries(context, registries.toList())
                        registryInput = ""
                        refresh()
                    } else {
                        message = "Enter a new HTTPS registry URL."
                    }
                },
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("Add registry") }

            Spacer(Modifier.height(20.dp))
            Text("Download extensions", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (busy == "catalog") {
                CircularProgressIndicator(color = Color(0xFF00C7B7), modifier = Modifier.padding(18.dp))
            }
            if (message.isNotBlank()) {
                Text(message, color = Color(0xFFB3B3B3), fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
                TextButton(onClick = { refresh() }) { Text("Refresh", color = Color(0xFF00C7B7)) }
            }
            extensions.forEach { extension ->
                val isInstalled = extension.id in installed
                val isSelected = extension.id in selected
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                        .background(Color(0xFF181818), RoundedCornerShape(14.dp)).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(extension.displayName, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(extension.description, color = Color(0xFFB3B3B3), fontSize = 12.sp, lineHeight = 17.sp)
                        val badges = (extension.tags.filter { it.equals("flac", true) || it.equals("lossless", true) } + extension.registryName)
                        if (badges.isNotEmpty()) {
                            Text(badges.joinToString(" · "), color = Color(0xFF00C7B7), fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    if (isInstalled) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { checked ->
                                    val nextSelected = selected.toMutableList().apply {
                                        if (checked && extension.id !in this) add(extension.id)
                                        if (!checked) remove(extension.id)
                                    }
                                    selected.clear(); selected.addAll(nextSelected)
                                    scope.launch {
                                        runCatching { MornyeExtensionHost.setSelected(context, nextSelected) }
                                            .onFailure { message = "Could not update providers: ${it.message}" }
                                    }
                                },
                            )
                            TextButton(onClick = {
                                busy = extension.id
                                scope.launch {
                                    runCatching { MornyeExtensionHost.uninstall(context, extension.id) }
                                        .onSuccess {
                                            installed = installed - extension.id
                                            selected.remove(extension.id)
                                        }
                                        .onFailure { message = "Could not remove extension: ${it.message}" }
                                    busy = ""
                                }
                            }) { Text("Remove", color = Color(0xFFE57373), fontSize = 11.sp) }
                        }
                    } else {
                        TextButton(onClick = {
                            busy = extension.id
                            message = "Installing ${extension.displayName}…"
                            scope.launch {
                                runCatching {
                                    MornyeExtensionHost.install(context, extension)
                                    val nextSelected = (selected + extension.id).distinct()
                                    MornyeExtensionHost.setSelected(context, nextSelected)
                                    nextSelected
                                }.onSuccess { nextSelected ->
                                    installed = installed + extension.id
                                    selected.clear(); selected.addAll(nextSelected)
                                    message = ""
                                }.onFailure { message = "Install failed: ${it.message ?: "unknown error"}" }
                                busy = ""
                            }
                        }, enabled = busy.isEmpty()) {
                            if (busy == extension.id) CircularProgressIndicator(color = Color(0xFF00C7B7))
                            else Text("Install", color = Color(0xFF00C7B7))
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            Text(
                "Extensions run inside the Mornye runtime. Only installed and selected download providers are used for Spotui FLAC.",
                color = Color(0xFF888888), fontSize = 11.sp, lineHeight = 16.sp,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = leave) { Text("Done", color = Color(0xFF00C7B7), fontSize = 16.sp) }
            }
        }
    }
}
