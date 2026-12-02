package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.metrolist.spotify.Spotify
import com.music.spotui.R
import com.music.spotui.data.WrappedStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// userTopContent's time ranges (the web player's profile query).
private val periods = listOf(
    "SHORT_TERM" to "Last 4 weeks",
    "MID_TERM" to "Last 6 months",
    "LONG_TERM" to "All time",
)

// One bold gradient per card, like Wrapped.
private val cardColors = listOf(
    Color(0xFF1ED760) to Color(0xFF0B3D2A),
    Color(0xFFFF4632) to Color(0xFF5B0F2E),
    Color(0xFF9B5CFF) to Color(0xFF1B0B45),
    Color(0xFFFFC864) to Color(0xFF6B2A00),
    Color(0xFF2D46B9) to Color(0xFF0A0F2E),
    Color(0xFFF573A0) to Color(0xFF3A0B2A),
    Color(0xFF19E3B1) to Color(0xFF0B2E3A),
    Color(0xFFCDF564) to Color(0xFF1E3A0B),
)

private const val CARD_MS = 7_000L

/**
 * Spotify Wrapped-style story: full-screen cards from the account's top artists and
 * tracks (Spotify's own ranking) for a chosen period. Tap right/left to move, or wait.
 */
@Composable
fun WrappedScreen(navController: NavController) {
    var period by remember { mutableStateOf("MID_TERM") }
    var reload by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<WrappedStats?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(period, reload) {
        stats = null; error = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                // The public me/top endpoints are rate-limited (HTTP 429) for this token;
                // the web player's own query isn't.
                val (gqlArtists, gqlTracks) = Spotify.userTopContent(period).getOrThrow()
                // Genres and popularity only come from the public API: best effort, the
                // genre and taste cards are skipped without them.
                val genres = Spotify.artistsByIds(gqlArtists.map { it.id }).getOrNull()
                    ?.associate { it.id to it.genres }.orEmpty()
                val popularity = Spotify.tracksByIds(gqlTracks.map { it.id }).getOrNull()
                    ?.associate { it.id to it.popularity }.orEmpty()
                WrappedStats.from(
                    gqlArtists.map { it.copy(genres = genres[it.id].orEmpty()) },
                    gqlTracks.map { it.copy(popularity = popularity[it.id]) },
                )
            }
        }
        result.onSuccess { stats = it }.onFailure {
            // me/top is rate-limited at times (HTTP 429).
            error = "Couldn't load your top artists and songs from Spotify. ${it.message.orEmpty()}".trim()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val s = stats
        when {
            error != null -> Message(error!!, "Try again") { reload++ }
            s == null -> CircularProgressIndicator(color = Color(0xFF1ED760), modifier = Modifier.align(Alignment.Center))
            s.artists.isEmpty() && s.tracks.isEmpty() ->
                Message("Not enough listening on your Spotify account for this period yet.", "All time") { period = "LONG_TERM" }
            else -> Story(s, periods.first { it.first == period }.second, onPeriod = { period = it })
        }
        Icon(
            Icons.Default.Close, contentDescription = "Close", tint = Color.White,
            modifier = Modifier.safeDrawingPadding().padding(top = 20.dp, end = 12.dp).align(Alignment.TopEnd)
                .size(32.dp).clickable { navController.navigateUp() }.padding(4.dp),
        )
    }
}

@Composable
private fun Message(text: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Text(
            action, color = Color.Black, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(CircleShape).background(Color.White).clickable(onClick = onAction)
                .padding(horizontal = 24.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun Story(s: WrappedStats, periodLabel: String, onPeriod: (String) -> Unit) {
    val cards = buildList<@Composable () -> Unit> {
        add { IntroCard(periodLabel, onPeriod) }
        s.topGenre?.let { g -> add { GenreCard(g, s.genreCount) } }
        s.artists.firstOrNull()?.let { a -> add { TopArtistCard(a.name, a.images.firstOrNull()?.url, s.topArtistTrackCount) } }
        if (s.artists.size > 1) add {
            ListCard("Your top artists", s.artists.take(5).map { Triple(it.name, "", it.images.lastOrNull()?.url) })
        }
        s.tracks.firstOrNull()?.let { t ->
            add { TopSongCard(t.name, t.artists.joinToString { it.name }, t.album?.images?.firstOrNull()?.url) }
        }
        if (s.tracks.size > 1) add {
            ListCard("Your top songs", s.tracks.take(5).map { t ->
                Triple(t.name, t.artists.joinToString { it.name }, t.album?.images?.lastOrNull()?.url)
            })
        }
        if (s.mainstreamScore != null) add { TasteCard(s) }
        add { SummaryCard(s, periodLabel) }
    }
    var index by remember(s) { mutableIntStateOf(0) }
    // Auto-advance; a tap restarts the timer because index changes.
    LaunchedEffect(index, s) {
        delay(CARD_MS)
        if (index < cards.lastIndex) index++
    }
    val (top, bottom) = cardColors[index % cardColors.size]
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, bottom)))
            .pointerInput(cards.size) {
                detectTapGestures { offset ->
                    index = if (offset.x < size.width / 3f) (index - 1).coerceAtLeast(0)
                    else (index + 1).coerceAtMost(cards.lastIndex)
                }
            },
    ) {
        AnimatedContent(targetState = index, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "card") { i ->
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp, vertical = 64.dp)) {
                cards[i]()
            }
        }
        // Story progress bars.
        Row(
            Modifier.safeDrawingPadding().padding(start = 12.dp, end = 52.dp, top = 12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            cards.indices.forEach { i ->
                Box(
                    Modifier.weight(1f).height(3.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = if (i <= index) 0.95f else 0.3f)),
                )
            }
        }
    }
}

@Composable
private fun BigText(text: String, size: Int = 40) =
    Text(text, color = Color.White, fontSize = size.sp, fontWeight = FontWeight.Black, lineHeight = (size * 1.1).sp)

@Composable
private fun SmallText(text: String) =
    Text(text, color = Color.White.copy(alpha = 0.85f), fontSize = 18.sp, lineHeight = 24.sp)

@Composable
private fun IntroCard(periodLabel: String, onPeriod: (String) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        SmallText(periodLabel)
        Spacer(Modifier.height(8.dp))
        BigText("Your Spotui Wrapped", 52)
        Spacer(Modifier.height(32.dp))
        // Picking a period reloads the story from the start.
        periods.forEach { (key, label) ->
            Text(
                label,
                color = if (label == periodLabel) Color.Black else Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 4.dp).clip(CircleShape)
                    .background(if (label == periodLabel) Color.White else Color.White.copy(alpha = 0.15f))
                    .clickable { onPeriod(key) }.padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun GenreCard(genre: String, genreCount: Int) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        SmallText("Your top genre was")
        Spacer(Modifier.height(12.dp))
        BigText(genre, 56)
        Spacer(Modifier.height(24.dp))
        SmallText("Out of $genreCount genres you listened to.")
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun CoverImage(url: String?, size: Int, circle: Boolean = false) {
    GlideImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        failure = placeholder(R.drawable.placeholder),
        modifier = Modifier.size(size.dp).clip(if (circle) CircleShape else RoundedCornerShape(6.dp)),
    )
}

@Composable
private fun TopArtistCard(name: String, image: String?, trackCount: Int) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        SmallText("Your top artist was")
        Spacer(Modifier.height(24.dp))
        CoverImage(image, 240, circle = true)
        Spacer(Modifier.height(24.dp))
        BigText(name, 44)
        if (trackCount > 1) {
            Spacer(Modifier.height(16.dp))
            SmallText("$trackCount of your top songs are theirs.")
        }
    }
}

@Composable
private fun TopSongCard(title: String, artist: String, image: String?) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        SmallText("Your top song was")
        Spacer(Modifier.height(24.dp))
        CoverImage(image, 260)
        Spacer(Modifier.height(24.dp))
        BigText(title, 36)
        Spacer(Modifier.height(8.dp))
        SmallText(artist)
    }
}

@Composable
private fun ListCard(title: String, rows: List<Triple<String, String, String?>>) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        BigText(title, 36)
        Spacer(Modifier.height(28.dp))
        rows.forEachIndexed { i, (name, sub, image) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                Text("${i + 1}", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.width(36.dp))
                CoverImage(image, 56)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotBlank()) Text(sub, color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TasteCard(s: WrappedStats) {
    val label = s.tasteLabel ?: return
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        SmallText("Your listening personality")
        Spacer(Modifier.height(12.dp))
        BigText(label, 56)
        Spacer(Modifier.height(24.dp))
        SmallText(
            when (label) {
                "Mainstream" -> "You keep up with the hits: your top songs scored ${s.mainstreamScore}/100 on popularity."
                "Explorer" -> "Half charts, half deep cuts: your top songs scored ${s.mainstreamScore}/100 on popularity."
                else -> "You dig where others don't: your top songs scored just ${s.mainstreamScore}/100 on popularity."
            },
        )
        Spacer(Modifier.height(12.dp))
        SmallText("${s.distinctArtistsInTracks} different artists made your top ${s.tracks.size}.")
    }
}

@Composable
private fun SummaryCard(s: WrappedStats, periodLabel: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        s.artists.firstOrNull()?.let { CoverImage(it.images.firstOrNull()?.url, 140, circle = true) }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Top artists", color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
                s.artists.take(5).forEachIndexed { i, a -> SummaryLine("${i + 1} ${a.name}") }
            }
            Column(Modifier.weight(1f)) {
                Text("Top songs", color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
                s.tracks.take(5).forEachIndexed { i, t -> SummaryLine("${i + 1} ${t.name}") }
            }
        }
        Spacer(Modifier.height(20.dp))
        s.topGenre?.let {
            Text("Top genre", color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
            Text(it, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(20.dp))
        Text("SPOTUI WRAPPED · ${periodLabel.uppercase()}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SummaryLine(text: String) =
    Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 4.dp, end = 8.dp))
