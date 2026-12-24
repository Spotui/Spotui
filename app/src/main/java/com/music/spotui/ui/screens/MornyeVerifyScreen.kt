package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.lossless.MornyeSource
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.delay

/**
 * Last onboarding step after login: unlock Tidal & Qobuz lossless with the
 * gateway's human check now, so it doesn't interrupt the first songs. Skippable.
 */
@Composable
fun MornyeVerifyScreen(navController: NavController) {
    val context = LocalContext.current
    var verifying by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val goHome: () -> Unit = {
        navController.navigate(Routes.Home.route) { popUpTo(Routes.MornyeVerify.route) { inclusive = true } }
    }
    val done = MornyeSource.isVerified(context)
    LaunchedEffect(result) { if (done && result != null) { delay(900); goHome() } }

    Box(Modifier.fillMaxSize().background(Color(0xFF121212)).safeDrawingPadding()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(84.dp).background(if (done) Color(0xFF1ED760) else Color(0xFF2A2A2A), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (done) Icon(Icons.Default.Check, null, tint = Color.Black, modifier = Modifier.size(44.dp))
                else Text("FLAC", color = Color(0xFF1ED760), fontWeight = FontWeight.Black, fontSize = 18.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text("Unlock lossless", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(
                "Spotui can play and download real FLAC from Tidal and Qobuz through Mornye's community server. " +
                    "It needs a quick human check, now and then. Do it now and your first songs won't be interrupted.",
                color = Color(0xFFB3B3B3), fontSize = 15.sp, textAlign = TextAlign.Center,
            )
            result?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = if (done) Color(0xFF1ED760) else Color(0xFFE57373), fontSize = 13.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(32.dp))
            Button(
                onClick = {
                    verifying = true
                    // Blocks while the check is on screen, so off the main thread.
                    Thread {
                        result = MornyeSource.verifyNow(context.applicationContext)
                        verifying = false
                    }.start()
                },
                enabled = !verifying && !done,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1ED760), contentColor = Color.Black),
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text(if (verifying) "Verifying…" else if (done) "Verified" else "Verify now", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = goHome) {
                Text(if (done) "Continue" else "Skip for now", color = Color.White, fontSize = 15.sp)
            }
            Spacer(Modifier.height(4.dp))
            Text("You can do this later in Settings › Tidal & Qobuz.", color = Color(0xFF7A7A7A), fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }
}

/** Where onboarding ends: this step while Tidal & Qobuz is on and unverified, else Home. */
fun finishOnboarding(navController: NavController, popUpToRoute: String) {
    val context = navController.context
    val dest = if (com.music.spotui.data.preferences.isMornyeEnabled(context) && !MornyeSource.isVerified(context))
        Routes.MornyeVerify.route else Routes.Home.route
    navController.navigate(dest) { popUpTo(popUpToRoute) { inclusive = true } }
}
