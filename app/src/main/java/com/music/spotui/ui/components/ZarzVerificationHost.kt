package com.music.spotui.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.spotui.lossless.ZarzSession
import com.music.spotui.lossless.ZarzVerifier

/**
 * Shows the gateway's Cloudflare Turnstile page when a lossless lookup needs a
 * session. Full screen: Turnstile only runs once its widget is on screen, and a
 * short sheet left it below the fold. It often passes by itself and closes;
 * otherwise it asks for a tap. Closing it skips Tidal/Qobuz for a while.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ZarzVerificationHost() {
    val url by ZarzVerifier.pending.collectAsState()
    val challenge = url ?: return
    Dialog(
        onDismissRequest = { ZarzVerifier.deliver(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(Color(0xFF181818)).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Unlocking lossless", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("A quick check for Tidal & Qobuz FLAC. Tap the box if it asks.", color = Color(0xFFB3B3B3), fontSize = 13.sp)
                }
                Icon(
                    Icons.Default.Close, "Skip", tint = Color.White,
                    modifier = Modifier.size(28.dp).clickable { ZarzVerifier.deliver(null) },
                )
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            // The page redirects to the callback with ?grant=; catch it instead of loading it.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                catchGrant(request.url)

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                if (url != null && catchGrant(Uri.parse(url))) view.stopLoading()
                            }

                            // The first load, started while the dialog attaches, can be aborted and
                            // leave an empty page; load it again (twice at most).
                            var reloads = 0
                            override fun onPageFinished(view: WebView, url: String?) {
                                if (view.title.isNullOrBlank() && url?.startsWith("https://") == true && reloads++ < 2) {
                                    view.postDelayed({ view.reload() }, 300)
                                }
                            }
                        }
                        // Once attached: loading during the first layout got aborted.
                        post { loadUrl(challenge) }
                        // The page may not redirect to an unknown callback; once verified it also
                        // prints "grant=gr_…" (its copy-link fallback), so read it from there.
                        val poll = object : Runnable {
                            override fun run() {
                                if (!isAttachedToWindow) return
                                evaluateJavascript(GRANT_JS) { found ->
                                    val grant = found?.trim('"').orEmpty()
                                    if (grant.startsWith("gr_")) ZarzVerifier.deliver(grant) else postDelayed(this, 1000)
                                }
                            }
                        }
                        postDelayed(poll, 1500)
                    }
                },
            )
        }
    }
}

private const val GRANT_JS =
    "(function(){var m=(document.body&&document.body.innerText||'').match(/grant=(gr_[A-Za-z0-9_-]+)/);return m?m[1]:'';})()"

private fun catchGrant(uri: Uri): Boolean {
    if (!uri.toString().startsWith(ZarzSession.CALLBACK)) return false
    ZarzVerifier.deliver(uri.getQueryParameter("grant"))
    return true
}
