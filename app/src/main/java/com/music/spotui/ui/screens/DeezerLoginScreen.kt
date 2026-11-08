package com.music.spotui.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.music.spotui.data.preferences.setDeezerArl
import com.music.spotui.data.preferences.setDeezerTier
import com.music.spotui.data.preferences.MusicSource
import com.music.spotui.data.preferences.setPrimaryMusicSource
import com.music.spotui.deezer.DeezerSession
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val DEEZER_LOGIN_URL = "https://www.deezer.com/login"
private const val DEEZER_PURPLE = 0xFFA238FF

/**
 * Deezer login. Shows Deezer's own web login in a full-screen WebView and
 * watches for the `arl` cookie it sets on success. The ARL is the account token
 * the streaming layer ([DeezerSession]) authenticates with; once captured we
 * store it, detect the account tier, and return to Settings.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DeezerLoginScreen(navController: NavController, next: String = "") {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var statusMessage by remember { mutableStateOf("Log in to Deezer") }
    var hasError by remember { mutableStateOf(false) }
    val captured = remember { AtomicBoolean(false) }
    var showManualArlDialog by remember { mutableStateOf(false) }
    var manualArlInput by remember { mutableStateOf("") }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }

    fun onArlCaptured(arl: String) {
        if (!captured.compareAndSet(false, true)) return
        statusMessage = "Connecting…"
        setDeezerArl(context, arl)
        scope.launch(Dispatchers.IO) {
            DeezerSession.setArl(arl)
            DeezerSession.authorize()
            val tier = when (DeezerSession.entitledQuality) {
                DeezerSession.QUALITY_FLAC -> "Premium (FLAC)"
                DeezerSession.QUALITY_MP3_320 -> "Premium (MP3 320)"
                else -> "Free (MP3 128)"
            }
            setDeezerTier(context, tier)
            setPrimaryMusicSource(context, MusicSource.DEEZER)
            withContext(Dispatchers.Main) {
                statusMessage = "Signed in — $tier"
                delay(400)
                when (next) {
                    "spotiflac" -> {
                        navController.navigate("${Routes.SpotiflacVerify.route}?next=home")
                    }
                    "home" -> {
                        navController.navigate(Routes.Home.route) {
                            popUpTo(Routes.MusicSource.route) { inclusive = true }
                        }
                    }
                    else -> navController.popBackStack()
                }
            }
        }
    }

    // Poll for the arl cookie — it's set on .deezer.com the moment login succeeds.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            if (captured.get()) continue
            val arl = extractDeezerCookie("arl")
            if (!arl.isNullOrBlank()) {
                onArlCaptured(arl)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 40.dp, bottom = 56.dp),
            factory = { ctx ->
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                WebView(ctx).apply {
                    cookieManager.setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.setSupportMultipleWindows(true)
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.userAgentString = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: android.os.Message?,
                        ): Boolean {
                            val child = WebView(ctx).apply {
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.userAgentString = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                                webChromeClient = object : WebChromeClient() {
                                    override fun onCloseWindow(window: WebView?) {
                                        CookieManager.getInstance().flush()
                                        val arl = extractDeezerCookie("arl")
                                        popupWebView = null
                                        if (!arl.isNullOrBlank()) onArlCaptured(arl)
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(v: WebView?, u: String?) {
                                        CookieManager.getInstance().flush()
                                        val cArl = extractDeezerCookie("arl")
                                        if (!cArl.isNullOrBlank()) {
                                            popupWebView = null
                                            onArlCaptured(cArl)
                                        } else if (u != null && u.contains("deezer.com") && !u.contains("accounts.google")) {
                                            // OAuth redirect completed, poll cookies and auto-dismiss popup
                                            scope.launch {
                                                for (i in 1..4) {
                                                    delay(500)
                                                    CookieManager.getInstance().flush()
                                                    val retryArl = extractDeezerCookie("arl")
                                                    if (!retryArl.isNullOrBlank()) {
                                                        popupWebView = null
                                                        onArlCaptured(retryArl)
                                                        return@launch
                                                    }
                                                }
                                                if (popupWebView != null) {
                                                    popupWebView = null
                                                }
                                            }
                                        }
                                    }
                                    override fun doUpdateVisitedHistory(v: WebView?, u: String?, isReload: Boolean) {
                                        CookieManager.getInstance().flush()
                                        val cArl = extractDeezerCookie("arl")
                                        if (!cArl.isNullOrBlank()) {
                                            popupWebView = null
                                            onArlCaptured(cArl)
                                        }
                                    }
                                }
                            }
                            popupWebView = child
                            val transport = resultMsg?.obj as? WebView.WebViewTransport
                            transport?.webView = child
                            resultMsg?.sendToTarget()
                            return true
                        }

                        override fun onCloseWindow(window: WebView?) {
                            popupWebView = null
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {}
                        override fun onPageFinished(view: WebView?, url: String?) {
                            CookieManager.getInstance().flush()
                            val cArl = extractDeezerCookie("arl")
                            if (!cArl.isNullOrBlank()) onArlCaptured(cArl)
                        }
                    }
                    loadUrl(DEEZER_LOGIN_URL)
                }
            },
        )

        // Overlay for child popup if created
        popupWebView?.let { popup ->
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 44.dp, bottom = 56.dp),
                    factory = { popup }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(44.dp)
                        .background(Color(0xFF1E1E1E))
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Google Sign-in", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        CookieManager.getInstance().flush()
                        val arl = extractDeezerCookie("arl")
                        popupWebView = null
                        if (!arl.isNullOrBlank()) onArlCaptured(arl)
                    }) {
                        Text("✕ Done / Close", color = Color(DEEZER_PURPLE), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().height(40.dp).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = statusMessage,
                color = if (hasError) Color(0xFFE22134) else Color(DEEZER_PURPLE),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        }

        // Bottom action bar: Manual ARL option
        Box(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .navigationBarsPadding().height(56.dp).background(Color(0xFF121212)),
            contentAlignment = Alignment.Center,
        ) {
            TextButton(onClick = { showManualArlDialog = true }) {
                Text("Enter ARL Token Manually", color = Color(DEEZER_PURPLE), fontWeight = FontWeight.SemiBold)
            }
        }

        if (showManualArlDialog) {
            AlertDialog(
                onDismissRequest = { showManualArlDialog = false },
                title = { Text("Enter Deezer ARL Token", color = Color.White) },
                text = {
                    Column {
                        Text(
                            "Paste your 192-character 'arl' cookie token from deezer.com in browser cookies:",
                            color = Color(0xFFB3B3B3),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                        OutlinedTextField(
                            value = manualArlInput,
                            onValueChange = { manualArlInput = it.trim() },
                            placeholder = { Text("Paste ARL here...", color = Color.Gray) },
                            singleLine = false,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(DEEZER_PURPLE),
                                unfocusedBorderColor = Color(0xFF444444),
                            )
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (manualArlInput.isNotBlank()) {
                                showManualArlDialog = false
                                onArlCaptured(manualArlInput)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(DEEZER_PURPLE))
                    ) {
                        Text("Connect", color = Color.White)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showManualArlDialog = false }) {
                        Text("Cancel", color = Color.Gray)
                    }
                },
                containerColor = Color(0xFF1E1E1E)
            )
        }
    }
}

private fun extractDeezerCookie(name: String): String? {
    val cm = CookieManager.getInstance()
    cm.flush()
    val domains = listOf(
        "https://www.deezer.com",
        "https://www.deezer.com/",
        "https://account.deezer.com",
        "https://account.deezer.com/",
        "https://deezer.com",
        "https://deezer.com/",
        "https://auth.deezer.com",
        "https://api.deezer.com",
    )
    for (d in domains) {
        val all = cm.getCookie(d) ?: continue
        val match = all.split(";")
            .mapNotNull {
                val parts = it.trim().split("=", limit = 2)
                if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
            }
            .firstOrNull { it.first.equals(name, ignoreCase = true) && it.second.isNotBlank() }
            ?.second
        if (match != null) return match
    }
    return null
}
