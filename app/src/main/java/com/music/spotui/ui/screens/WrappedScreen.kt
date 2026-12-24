package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.drawToBitmap
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.R
import com.music.spotui.data.WrappedStats
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.preferences.getYearStats
import com.music.spotui.data.preferences.isYearFullyTracked
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.theme.SpotifyMix
import com.music.spotui.ui.theme.SpotifyMixTitle
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// Wrapped 2026's palette, from the recording.
private val Ink = Color(0xFF151515)
private val Lavender = Color(0xFFA99CFF)
private val Lime = Color(0xFFC6F36B)
private val Salmon = Color(0xFFF7887F)
private val Teal = Color(0xFF5EE3C8)
private val WaveGreen = Color(0xFF7FA51E)
private val WavePurple = Color(0xFF5B3BE8)
private val Holo = listOf(Color(0xFFFFB3E6), Color(0xFFB8F3FF), Color(0xFFDCC9FF), Color(0xFFC9FFE5), Color(0xFFFFE3B3))

/** Animated backdrops of the recording: light bands, RGB swirls, glows, warp streaks. */
private enum class Backdrop { WAVES, SWIRL, GLOW_PURPLE, GLOW_GREEN, WARP, CAPSULE }

/** One story card: what plays behind it, its backdrop and how long it stays (0 = until tapped). */
private class Card(
    val backdrop: Backdrop,
    val track: SpotifyTrack? = null,
    val photo: String? = null,
    val shareable: Boolean = false,
    val ms: Long = 6_000,
    val content: @Composable BoxScope.() -> Unit,
)

/**
 * Spotify Wrapped, rebuilt from Wrapped 2026: a full-screen story of the year from
 * Spotify's top artists and songs plus Spotui's own counts (first song, minutes,
 * plays). Tap right or swipe up for next, tap left for back. Cards play a song.
 */
@Composable
fun WrappedScreen(navController: NavController) {
    val playerViewModel: PlayerViewModel = hiltViewModel()
    WrappedLoader(onClose = { navController.navigateUp() }) { s ->
        Story(s, playerViewModel, onClose = { navController.navigateUp() })
    }
}

/** Wrapped's data for this app session: the hub, the story and the lists share one load. */
private object WrappedCache {
    @Volatile var stats: WrappedStats? = null
}

/** Loads Wrapped once per session (Spotify calls), then shows [content]. */
@Composable
private fun WrappedLoader(onClose: () -> Unit, content: @Composable (WrappedStats) -> Unit) {
    val context = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf(WrappedCache.stats) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(reload) {
        if (stats != null) return@LaunchedEffect
        error = null
        ProfileCache.ensure(context)
        withContext(Dispatchers.IO) { runCatching { loadStats(context) } }
            .onSuccess { WrappedCache.stats = it; stats = it }
            .onFailure { error = "Couldn't load your Wrapped from Spotify. ${it.message.orEmpty()}".trim() }
    }

    Box(Modifier.fillMaxSize().background(Ink)) {
        val s = stats
        when {
            error != null -> {
                StoryBackdrop(Backdrop.WAVES, null)
                Message(error!!, "Try again") { reload++ }
            }
            s == null -> {
                StoryBackdrop(Backdrop.WAVES, null)
                PulsingLogo(Modifier.align(Alignment.Center))
            }
            s.artists.isEmpty() && s.tracks.isEmpty() -> {
                StoryBackdrop(Backdrop.WAVES, null)
                Message("Not enough listening on your Spotify account yet. Come back after a few more songs.", "Close", onClose)
            }
            else -> content(s)
        }
    }
}

private suspend fun loadStats(context: Context): WrappedStats {
    val year = wrappedYear()
    // Wrapped covers the year: Spotify's long-term range is about the last 12 months.
    val top = Spotify.userTopContent("LONG_TERM").getOrThrow().takeIf { it.tracks.isNotEmpty() }
        ?: Spotify.userTopContent("MID_TERM").getOrThrow()
    // Genres, popularity and release dates only come from the public API, which is
    // often rate-limited: best effort, the cards that need them are skipped otherwise.
    val genres = Spotify.artistsByIds(top.artists.map { it.id }).getOrNull()?.associate { it.id to it.genres }.orEmpty()
    val full = Spotify.tracksByIds(top.tracks.map { it.id }).getOrNull()?.associateBy { it.id }.orEmpty()
    return WrappedStats.from(
        name = ProfileCache.name,
        year = year,
        artists = top.artists.map { it.copy(genres = genres[it.id].orEmpty()) },
        tracks = top.tracks.map { t ->
            val f = full[t.id] ?: return@map t
            t.copy(popularity = f.popularity, album = t.album?.copy(releaseDate = f.album?.releaseDate) ?: f.album)
        },
        artistTotal = top.artistTotal,
        trackTotal = top.trackTotal,
        // Spotui's own counts only for a year it saw from the start (not 2026, from December).
        local = getYearStats(context, year).takeIf { isYearFullyTracked(context, year) },
    )
}

@Composable
private fun Story(s: WrappedStats, playerViewModel: PlayerViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val cards = remember(s) { buildCards(s, playerViewModel, context) }
    var index by remember(s) { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var playingId by remember { mutableStateOf<String?>(null) }
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    fun go(to: Int) { index = to.coerceIn(0, cards.lastIndex) }

    // Auto-advance; restarts whenever the card changes.
    LaunchedEffect(index, s) {
        progress.snapTo(0f)
        val ms = cards[index].ms
        if (ms <= 0) return@LaunchedEffect
        progress.animateTo(1f, tween(ms.toInt(), easing = LinearEasing))
        if (index < cards.lastIndex) index++
    }

    // The song behind the card: the most recent card that names one keeps playing.
    val track = cards.take(index + 1).lastOrNull { it.track != null }?.track
    LaunchedEffect(track?.id, track?.name, muted) {
        if (muted) { SongPlayer.pause(); return@LaunchedEffect }
        val t = track ?: return@LaunchedEffect
        val key = t.id.ifBlank { t.name }
        if (key == playingId) { SongPlayer.play(); return@LaunchedEffect }
        playingId = key
        playTrack(t, playerViewModel, context)
        // Like Wrapped, start in the middle of the song once it's playing.
        var waited = 0
        while (!SongPlayer.isPlaying() && waited < 15_000) { delay(250); waited += 250 }
        if (SongPlayer.isPlaying() && t.durationMs > 60_000) SongPlayer.seekTo(t.durationMs * 3L / 10)
    }
    DisposableEffect(Unit) { onDispose { SongPlayer.pause() } }

    val card = cards[index]
    Box(
        Modifier.fillMaxSize()
            .pointerInput(cards.size) {
                detectTapGestures { o -> go(if (o.x < size.width / 3f) index - 1 else index + 1) }
            }
            .pointerInput(cards.size) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f },
                    onDragEnd = { if (dy < -80) go(index + 1) else if (dy > 80) go(index - 1) },
                ) { _, d -> dy += d }
            },
    ) {
        AnimatedContent(targetState = index, transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(350)) }, label = "story") { i ->
            Box(Modifier.fillMaxSize()) {
                StoryBackdrop(cards[i].backdrop, cards[i].photo)
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 28.dp, end = 28.dp, top = 64.dp, bottom = 120.dp)) {
                    cards[i].content(this)
                }
            }
        }
        TopBar(track.takeIf { !muted }, muted, onBack = onClose, onMute = { muted = !muted })
        BottomBar(
            progress = progress.value,
            shareable = card.shareable,
            onNext = { go(index + 1) },
            onShare = { scope.launch { shareStory(view, context) } },
        )
    }
}

private fun playTrack(t: SpotifyTrack, playerViewModel: PlayerViewModel, context: Context) {
    val song = with(Api) { t.toSongModel() }
    playerViewModel.updateQueue(listOf(song))
    playerViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
    SongPlayer.playSong(song.url, context)
}

private fun buildCards(s: WrappedStats, playerViewModel: PlayerViewModel, context: Context): List<Card> = buildList {
    val local = s.local
    val topTrack = s.tracks.firstOrNull()
    val fmtDay = SimpleDateFormat("MMMM d", Locale.ENGLISH)
    val fmtTime = SimpleDateFormat("h:mm a", Locale.ENGLISH)
    val months = DateFormatSymbols(Locale.ENGLISH).months

    // Intro.
    add(Card(Backdrop.WAVES, ms = 2_200) { PulsingLogo(Modifier.align(Alignment.Center)) })
    add(Card(Backdrop.WAVES, ms = 3_500) {
        val first = ProfileCache.name?.substringBefore(' ')?.takeIf { it.isNotBlank() }
        Headline(if (first != null) "Buckle up, $first" else "Buckle up", Lavender, Modifier.align(Alignment.Center), 34.sp)
    })

    // First song of the year (Spotui's own log).
    local?.firstPlay?.let { first ->
        val track = s.tracks.firstOrNull { it.name.equals(first.title, true) } ?: searchTrack(first.title, first.artist)
        add(Card(Backdrop.WAVES, photo = first.image, ms = 4_500) {
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Body("Let's start at the very beginning", Salmon)
                Spacer(Modifier.height(6.dp))
                DateTicker(s.year, first.firstTs, fmtDay, fmtTime)
            }
        })
        add(Card(Backdrop.SWIRL, track = track, shareable = true, ms = 7_000) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Appear { Cover(first.image, 0.85f) }
                Spacer(Modifier.height(24.dp))
                Body("On ${fmtDay.format(first.firstTs)} at ${fmtTime.format(first.firstTs)}", Salmon, bold = true)
                Spacer(Modifier.height(10.dp))
                Body("The first song you played in ${s.year}", Salmon)
                Spacer(Modifier.height(4.dp))
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontFamily = SpotifyMix, fontWeight = FontWeight.Bold)) { append(first.title) }
                        withStyle(SpanStyle(fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black)) { append(" by ${first.artist.substringBefore(",")}") }
                    },
                    color = Salmon, fontSize = 22.sp, textAlign = TextAlign.Center, lineHeight = 26.sp,
                )
            }
        })
    }

    // Minutes listened (counted by Spotui while it plays).
    if (s.minutes > 0) {
        add(Card(Backdrop.SWIRL, ms = 3_500) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("You listened a lot this year", Lime)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("We kept a tally.", Lime) }
            }
        })
        add(Card(Backdrop.SWIRL, track = topTrack, shareable = true, ms = 6_500) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("Good job", Teal, size = 22.sp)
                CountUp(s.minutes, Teal, 92.sp, glow = true)
                Headline("minutes listened", Teal, size = 24.sp)
            }
        })
    }

    // Listening age.
    val age = s.listeningAge
    if (age != null) {
        add(Card(Backdrop.GLOW_PURPLE, ms = 3_500) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("New year, new listening age?", Lavender)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("Let's find out.", Lavender) }
            }
        })
        add(Card(Backdrop.WAVES, track = s.tracks.getOrNull(1), shareable = true, ms = 7_000) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline(when { age >= 35 -> "An old soul, it seems"; age >= 20 -> "You grew up a little"; else -> "Forever young" }, Lavender, size = 22.sp)
                CountUp(age.toLong(), Lavender, 150.sp, from = 4, glow = true)
                Appear(delayMs = 1_800) {
                    Text(
                        buildAnnotatedString {
                            append(if (age >= 20) "A few years added, very normal of you. " else "Younger than ever, somehow. ")
                            append("You listened to music from the ")
                            withStyle(SpanStyle(fontWeight = FontWeight.Black)) { append(s.listeningEra.orEmpty()) }
                            append(".")
                        },
                        color = Lavender, fontFamily = SpotifyMix, fontSize = 16.sp, textAlign = TextAlign.Center, lineHeight = 21.sp,
                    )
                }
            }
        })
    }

    // Genres.
    if (s.topGenres.isNotEmpty()) {
        add(Card(Backdrop.SWIRL, ms = 3_800) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("You jumped between ${s.genreCount} genres", Salmon)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body(if (s.genreCount > 10) "Your calves must be sore." else "A focused listener.", Salmon) }
            }
        })
        add(Card(Backdrop.SWIRL, track = trackForGenre(s, 0), shareable = true, ms = 7_500) {
            GenreList(s, playerViewModel, context)
        })
    }

    // Sound status.
    s.soundStatus?.let { status ->
        add(Card(Backdrop.GLOW_PURPLE, ms = 3_800) {
            FloatingShapes()
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("You and your music had chemistry", Lavender)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("So, what's your sound status?", Lavender) }
            }
        })
        add(Card(Backdrop.GLOW_PURPLE, track = s.tracks.getOrNull(2), shareable = true, ms = 7_500) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Body("Your sound status", Lavender, bold = true)
                Headline(status.title, Lavender, size = 34.sp)
                Spacer(Modifier.height(28.dp))
                Appear { GlowHeart(Modifier.size(200.dp)) }
                Spacer(Modifier.height(28.dp))
                Appear(delayMs = 700) { Body(status.text, Lavender) }
            }
        })
    }

    // Songs: countdown to the top song.
    if (topTrack != null) {
        add(Card(Backdrop.SWIRL, ms = 3_800) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("${s.trackTotal} songs kept you company", Salmon)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("But one rose above them all. Cue the countdown.", Salmon) }
            }
        })
        add(Card(Backdrop.SWIRL, ms = 2_600) { CoverWall(s.tracks.mapNotNull { it.album?.images?.firstOrNull()?.url }) })
        listOf(2, 1).filter { it < s.tracks.size }.forEach { i ->
            val t = s.tracks[i]
            add(Card(Backdrop.SWIRL, track = t, photo = t.album?.images?.firstOrNull()?.url, ms = 5_500) {
                Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Appear { Cover(t.album?.images?.firstOrNull()?.url, 0.72f) }
                    Spacer(Modifier.height(18.dp))
                    Headline("#${i + 1}", Salmon, size = 22.sp)
                    Headline(t.name, Salmon, size = 28.sp)
                    Body(t.artists.joinToString { it.name }, Salmon, bold = true)
                    local?.song(t.name, t.artists.firstOrNull()?.name.orEmpty())?.takeIf { it.topMonth >= 0 }?.let { ys ->
                        Spacer(Modifier.height(10.dp))
                        Appear(delayMs = 1_200) { Body("You played this most in ${months[ys.topMonth]}. Right time, right song.", Salmon) }
                    }
                }
            })
        }
        add(Card(Backdrop.SWIRL, track = topTrack, shareable = true, ms = 7_000) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Appear { Cover(topTrack.album?.images?.firstOrNull()?.url, 0.9f) }
                Spacer(Modifier.height(18.dp))
                Body("Your top song", Salmon, bold = true)
                Headline(topTrack.name, Salmon, size = 30.sp)
                Body(topTrack.artists.joinToString { it.name }, Salmon, bold = true)
                val ys = local?.song(topTrack.name, topTrack.artists.firstOrNull()?.name.orEmpty())
                if (ys != null) {
                    Spacer(Modifier.height(10.dp))
                    Appear(delayMs = 1_000) {
                        Body("You first played this in ${months[monthOf(ys.firstTs)]} and went on to listen ${ys.plays} ${if (ys.plays == 1) "time" else "times"}.", Salmon)
                    }
                }
            }
        })
        add(Card(Backdrop.SWIRL, track = topTrack, shareable = true, ms = 7_000) {
            RankedList("Your top songs", Salmon, s.tracks.take(5).map { Triple(it.name, it.artists.joinToString { a -> a.name }, it.album?.images?.lastOrNull()?.url) })
        })
        add(Card(Backdrop.SWIRL, track = topTrack, ms = 0) {
            TopSongsPlaylist(s, onPlay = { playAll(s.tracks, playerViewModel, context) })
        })
    }

    // Listening place.
    s.place?.let { place ->
        add(Card(Backdrop.CAPSULE, ms = 3_800) {
            Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("We booked you a one way ticket to your listening place", Lime, size = 26.sp)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("Middle seat, sorry.", Lime) }
            }
        })
        add(Card(Backdrop.GLOW_GREEN, track = trackForGenre(s, 0), shareable = true, ms = 7_500) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Body("Your listening place", Lime, bold = true)
                Headline(place.place, Lime, size = 30.sp)
                Spacer(Modifier.weight(1f))
                Appear(delayMs = 800) {
                    Text(
                        buildAnnotatedString {
                            append("Because you listened to ")
                            withStyle(SpanStyle(fontWeight = FontWeight.Black)) { append(place.because) }
                            append(". Sounds legendary.")
                        },
                        color = Lime, fontFamily = SpotifyMix, fontSize = 16.sp, textAlign = TextAlign.Center,
                    )
                }
            }
        })
    }

    // Artists: the trading-card pack.
    if (s.artists.isNotEmpty()) {
        add(Card(Backdrop.GLOW_PURPLE, ms = 3_800) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Headline("You listened to ${s.artistTotal} artists", Lavender)
                Spacer(Modifier.height(8.dp))
                Appear(delayMs = 900) { Body("Your top five are sealed inside.", Lavender) }
            }
        })
        val five = s.artists.take(5)
        add(Card(Backdrop.GLOW_PURPLE, ms = 0) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CardPack(s.year, five.size)
                Spacer(Modifier.height(24.dp))
                Body("Tap to rip open", Color.White, bold = true)
                Body("*crinkle crinkle*", Color.White)
            }
        })
        five.indices.reversed().forEach { i ->
            val a = five[i]
            val isTop = i == 0
            add(Card(Backdrop.GLOW_PURPLE, track = s.tracks.firstOrNull { t -> t.artists.any { it.id == a.id } }, shareable = isTop, ms = if (isTop) 7_500 else 4_200) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (isTop) {
                        Headline("Your top artist", Lavender, size = 28.sp)
                        val plays = local?.artistPlays?.entries?.firstOrNull { it.key.equals(a.name, true) }?.value
                        Body(
                            if (plays != null) "You played them $plays ${if (plays == 1) "time" else "times"} in Spotui this year."
                            else "${s.topArtistTrackCount} of your top songs are theirs.",
                            Lavender,
                        )
                        Spacer(Modifier.height(18.dp))
                    } else {
                        Headline("#${i + 1}", Lavender, size = 28.sp)
                        Spacer(Modifier.height(12.dp))
                    }
                    ArtistTradingCard(a.name, a.images.firstOrNull()?.url, i + 1, s.year, sparkle = isTop)
                }
            })
        }
        add(Card(Backdrop.GLOW_PURPLE, shareable = true, ms = 7_000) { TopArtistsCard(s) })
    }

    // Outro.
    add(Card(Backdrop.WARP, ms = 3_500) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Headline("Oh, and one more thing", Lavender)
            Spacer(Modifier.height(8.dp))
            Appear(delayMs = 800) { Body("Here's your whole year, on one card.", Lavender) }
        }
    })
    add(Card(Backdrop.WAVES, ms = 3_500) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Headline("Whew, what a year", Lavender)
            Spacer(Modifier.height(8.dp))
            Body("Now go bask in your glory.", Lavender)
        }
    })
    add(Card(Backdrop.SWIRL, track = topTrack, shareable = true, ms = 0) { SummaryCard(s) })
}

private fun monthOf(ts: Long) = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.MONTH)

/** A minimal track to play a song known only by name (Spotui's own log). */
private fun searchTrack(title: String, artist: String) =
    SpotifyTrack(id = "", name = title, artists = listOf(SpotifySimpleArtist(name = artist)))

private fun trackForGenre(s: WrappedStats, i: Int): SpotifyTrack? {
    val genre = s.topGenres.getOrNull(i) ?: return s.tracks.firstOrNull()
    val artistIds = s.artists.filter { a -> a.genres.any { it.equals(genre, true) } }.map { it.id }.toSet()
    return s.tracks.firstOrNull { t -> t.artists.any { it.id in artistIds } } ?: s.tracks.firstOrNull()
}

private fun playAll(tracks: List<SpotifyTrack>, playerViewModel: PlayerViewModel, context: Context) {
    val songs = tracks.map { with(Api) { it.toSongModel() } }
    val first = songs.firstOrNull() ?: return
    playerViewModel.updateQueue(songs)
    playerViewModel.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
    SongPlayer.playSong(first.url, context)
}

private suspend fun shareStory(view: View, context: Context) {
    val bitmap = runCatching { view.drawToBitmap() }.getOrNull() ?: return
    val uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "spotui-wrapped.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
    val send = Intent(Intent.ACTION_SEND).setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share your Wrapped").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ── Chrome ──────────────────────────────────────────────────────────────────

@Composable
private fun BoxScope.TopBar(track: SpotifyTrack?, muted: Boolean, onBack: () -> Unit, onMute: () -> Unit) {
    Row(
        Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close", tint = Color.White, modifier = Modifier.size(20.dp)) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (track != null) {
                Row(
                    Modifier.padding(horizontal = 8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EqualizerBars()
                    Spacer(Modifier.width(6.dp))
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(track.name) }
                            append(" • ${track.artists.joinToString { it.name }}")
                        },
                        color = Color.White, fontSize = 11.sp, fontFamily = SpotifyMix, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Icon(painterResource(R.drawable.logo), null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
        RoundButton(onMute) { SpeakerIcon(muted) }
    }
}

@Composable
private fun BoxScope.BottomBar(progress: Float, shareable: Boolean, onNext: () -> Unit, onShare: () -> Unit) {
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Color.White))
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            Column(Modifier.align(Alignment.CenterStart), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Next", color = Color.White, fontSize = 10.sp, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold)
                RoundButton(onNext) { Icon(Icons.Default.KeyboardArrowDown, "Next", tint = Color.White) }
            }
            if (shareable) {
                Text(
                    "Share this story", color = Color.Black, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center).clip(CircleShape).background(Color.White)
                        .clickable(onClick = onShare).padding(horizontal = 22.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun RoundButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun SpeakerIcon(muted: Boolean) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width; val h = size.height
        val body = Path().apply {
            moveTo(w * 0.1f, h * 0.36f); lineTo(w * 0.3f, h * 0.36f); lineTo(w * 0.55f, h * 0.12f)
            lineTo(w * 0.55f, h * 0.88f); lineTo(w * 0.3f, h * 0.64f); lineTo(w * 0.1f, h * 0.64f); close()
        }
        drawPath(body, Color.White, style = Stroke(w * 0.09f))
        if (muted) {
            drawLine(Color.White, Offset(w * 0.68f, h * 0.35f), Offset(w * 0.95f, h * 0.65f), w * 0.09f, StrokeCap.Round)
            drawLine(Color.White, Offset(w * 0.95f, h * 0.35f), Offset(w * 0.68f, h * 0.65f), w * 0.09f, StrokeCap.Round)
        } else {
            drawArc(Color.White, -50f, 100f, false, Offset(w * 0.45f, h * 0.28f), Size(w * 0.4f, h * 0.44f), style = Stroke(w * 0.09f, cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun EqualizerBars() {
    val t by rememberInfiniteTransition(label = "eq").animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "eq")
    Canvas(Modifier.size(12.dp)) {
        repeat(3) { i ->
            val hgt = size.height * (0.35f + 0.65f * ((sin((t + i * 0.3f) * 2 * PI).toFloat() + 1) / 2))
            drawRect(Color.White, Offset(i * size.width / 3f, size.height - hgt), Size(size.width / 5f, hgt))
        }
    }
}

// ── Backdrops ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun StoryBackdrop(backdrop: Backdrop, photo: String?) {
    val t by rememberInfiniteTransition(label = "bg").animateFloat(
        0f, 1f, infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart), label = "bg",
    )
    Box(Modifier.fillMaxSize().background(Ink)) {
        if (photo != null) {
            GlideImage(model = photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x99300010), Color(0xCC1A0008), Color(0xF0120006)))))
            return@Box
        }
        val blur = Modifier.fillMaxSize().blur(28.dp)
        when (backdrop) {
            Backdrop.WAVES -> Canvas(blur) {
                // Stacked light bands bulging in from the top and bottom, breathing.
                val breathe = 1f + 0.05f * sin(t * 2 * PI).toFloat()
                for (edge in listOf(-1f, 1f)) for (i in 0 until 4) {
                    val w = size.width * (1.3f - i * 0.22f) * breathe
                    val h = size.height * (0.22f - i * 0.035f)
                    val cy = if (edge < 0) -h * 0.15f + i * size.height * 0.055f else size.height + h * 0.15f - i * size.height * 0.055f
                    drawOval(
                        Brush.horizontalGradient(listOf(WavePurple, WaveGreen, Lime, WaveGreen, WavePurple)),
                        Offset(size.width / 2 - w / 2, cy - h / 2), Size(w, h), style = Stroke(size.height * 0.03f),
                    )
                }
            }
            Backdrop.SWIRL, Backdrop.CAPSULE -> Canvas(blur) {
                val colors = listOf(Color(0xFFFF3B3B), Color(0xFF2BFF88), Color(0xFF7FF4FF), Color(0xFF6A5BFF))
                for ((corner, angle0) in listOf(Offset(0.1f, 0.1f) to 0f, Offset(0.95f, 0.92f) to 140f)) {
                    val pivot = Offset(size.width * corner.x, size.height * corner.y)
                    rotate(angle0 + t * 360f, pivot) {
                        colors.forEachIndexed { i, c ->
                            val r = size.width * (0.55f - i * 0.11f)
                            drawOval(c, Offset(pivot.x - r, pivot.y - r * 0.55f), Size(r * 2, r * 1.1f), style = Stroke(size.width * 0.045f))
                        }
                    }
                }
                if (backdrop == Backdrop.CAPSULE) {
                    val w = size.width * 0.7f; val h = size.height * 0.62f
                    drawRoundRect(
                        Brush.verticalGradient(listOf(Color(0xFFFF3B3B), Color(0xFF2BFF88))),
                        Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2), style = Stroke(size.width * 0.05f),
                    )
                }
            }
            Backdrop.GLOW_PURPLE, Backdrop.GLOW_GREEN -> {
                val c = if (backdrop == Backdrop.GLOW_PURPLE) Color(0xFF5A2DD6) else Color(0xFF2E7D1E)
                Canvas(Modifier.fillMaxSize()) {
                    val pulse = 0.85f + 0.15f * sin(t * 2 * PI).toFloat()
                    drawRect(Brush.radialGradient(listOf(c.copy(alpha = 0.95f), Color.Transparent), Offset(size.width * 0.85f, size.height * 0.08f), size.width * 0.9f * pulse))
                    drawRect(Brush.radialGradient(listOf(c, Color.Transparent), Offset(size.width * 0.2f, size.height * 0.95f), size.width * 1.1f * pulse))
                }
            }
            Backdrop.WARP -> Canvas(Modifier.fillMaxSize()) {
                val mid = Offset(size.width / 2, size.height / 2)
                drawRect(Brush.radialGradient(listOf(Color(0xFF1B1035), Color(0xFF3A1F9A)), mid, size.maxDimension * 0.75f))
                repeat(46) { i ->
                    val angle = (i * 137.5f) * PI.toFloat() / 180f
                    val p = (t * 2.5f + i * 0.0617f) % 1f
                    val r0 = size.maxDimension * 0.75f * p * p
                    val r1 = r0 + size.maxDimension * 0.12f * p
                    val c = if (i % 3 == 0) Lime else Color(0xFF7B6CFF)
                    drawLine(c.copy(alpha = p), mid + Offset(cos(angle) * r0, sin(angle) * r0), mid + Offset(cos(angle) * r1, sin(angle) * r1), 6f + 10f * p, StrokeCap.Round)
                }
            }
        }
    }
}

// ── Card pieces ─────────────────────────────────────────────────────────────

@Composable
private fun Headline(text: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 28.sp) =
    Text(text, color = color, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = size,
        lineHeight = size * 1.05f, textAlign = TextAlign.Center, modifier = modifier)

@Composable
private fun Body(text: String, color: Color, bold: Boolean = false) =
    Text(text, color = color, fontFamily = SpotifyMix, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)

/** Fades and lifts its content in, after [delayMs]. */
@Composable
private fun Appear(delayMs: Int = 0, content: @Composable () -> Unit) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(delayMs.toLong()); a.animateTo(1f, tween(600, easing = FastOutSlowInEasing)) }
    Box(Modifier.graphicsLayer { alpha = a.value; translationY = (1 - a.value) * 40f; scaleX = 0.92f + 0.08f * a.value; scaleY = scaleX }) { content() }
}

@Composable
private fun CountUp(target: Long, color: Color, size: TextUnit, from: Long = 0, glow: Boolean = false) {
    val a = remember { Animatable(from.toFloat()) }
    LaunchedEffect(target) { a.animateTo(target.toFloat(), tween(2_200, easing = FastOutSlowInEasing)) }
    Box(contentAlignment = Alignment.Center) {
        val label = "%,d".format(a.value.toLong())
        if (glow) Headline(label, color.copy(alpha = 0.55f), Modifier.blur(18.dp), size)
        Headline(label, color, size = size)
    }
}

@Composable
private fun PulsingLogo(modifier: Modifier) {
    val t by rememberInfiniteTransition(label = "logo").animateFloat(0.9f, 1.08f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "logo")
    Box(
        modifier.size(110.dp).graphicsLayer { scaleX = t; scaleY = t }.clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFFFFC43D), Color(0xFF7FD34E), Color(0xFF6A5BFF)))),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(R.drawable.logo), null, tint = Color(0xFF1A1A1A), modifier = Modifier.size(64.dp)) }
}

/** "January 1 12:00 AM" racing to the moment of the year's first play. */
@Composable
private fun DateTicker(year: Int, targetTs: Long, fmtDay: SimpleDateFormat, fmtTime: SimpleDateFormat) {
    val start = remember(year) { Calendar.getInstance().apply { set(year, 0, 1, 0, 0, 0) }.timeInMillis }
    val p = remember { Animatable(0f) }
    LaunchedEffect(targetTs) { delay(500); p.animateTo(1f, tween(2_600, easing = FastOutSlowInEasing)) }
    val ts = start + ((targetTs - start).coerceAtLeast(0) * p.value).toLong()
    Headline(fmtDay.format(ts), Salmon, size = 34.sp)
    Headline(fmtTime.format(ts), Salmon, size = 34.sp)
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Cover(url: String?, widthFraction: Float, circle: Boolean = false) {
    GlideImage(
        model = url, contentDescription = null, contentScale = ContentScale.Crop,
        failure = placeholder(R.drawable.placeholder),
        modifier = Modifier.fillMaxWidth(widthFraction).aspectRatio(1f).clip(if (circle) CircleShape else RoundedCornerShape(4.dp)),
    )
}

@Composable
private fun BoxScope.GenreList(s: WrappedStats, playerViewModel: PlayerViewModel, context: Context) {
    var selected by remember { mutableIntStateOf(0) }
    Column(Modifier.align(Alignment.Center).fillMaxWidth()) {
        Headline("Your top genres", Salmon, Modifier.fillMaxWidth(), 22.sp)
        Spacer(Modifier.height(14.dp))
        s.topGenres.forEachIndexed { i, g ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(Salmon.copy(alpha = 0.4f)))
            Appear(delayMs = 150 * i) {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        selected = i
                        trackForGenre(s, i)?.let { playTrack(it, playerViewModel, context) }
                    }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", color = if (i == selected) Color.White else Salmon, fontFamily = SpotifyMix, fontSize = 18.sp, modifier = Modifier.width(24.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g, color = if (i == selected) Color.White else Salmon, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (i == selected) Text("Tap to change tracks", color = Color.White, fontSize = 11.sp, fontFamily = SpotifyMix)
                    }
                    if (i == selected) EqualizerBars() else Icon(Icons.Default.PlayArrow, null, tint = Salmon, modifier = Modifier.size(18.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Salmon.copy(alpha = 0.4f)))
    }
}

/** Covers flying in before the countdown. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun BoxScope.CoverWall(covers: List<String>) {
    val z = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) { z.animateTo(1.25f, tween(2_400, easing = FastOutSlowInEasing)) }
    Column(Modifier.align(Alignment.Center).graphicsLayer { scaleX = z.value; scaleY = z.value }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        covers.take(20).chunked(4).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { c, url ->
                    val center = (r == 2 && c in 1..2)
                    GlideImage(
                        model = url, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(if (center) 86.dp else 64.dp).clip(RoundedCornerShape(3.dp))
                            .graphicsLayer { alpha = if (center) 1f else 0.55f },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun BoxScope.RankedList(title: String, color: Color, rows: List<Triple<String, String, String?>>) {
    Column(Modifier.align(Alignment.Center).fillMaxWidth()) {
        Headline(title, color, Modifier.fillMaxWidth(), 22.sp)
        Spacer(Modifier.height(18.dp))
        rows.forEachIndexed { i, (name, sub, image) ->
            Appear(delayMs = 180 * i) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                    Text("${i + 1}", color = Color.White, fontFamily = SpotifyMix, fontSize = 16.sp, modifier = Modifier.width(22.dp))
                    GlideImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, failure = placeholder(R.drawable.placeholder), modifier = Modifier.size(60.dp))
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(name, color = color, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, color = color.copy(alpha = 0.85f), fontFamily = SpotifyMix, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.TopSongsPlaylist(s: WrappedStats, onPlay: () -> Unit) {
    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        Appear {
            Box(Modifier.fillMaxWidth(0.88f).aspectRatio(1f).clip(RoundedCornerShape(6.dp))) {
                StoryBackdrop(Backdrop.SWIRL, null)
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Headline("Your Top Songs", Salmon, size = 32.sp)
                    Headline("${s.year}", Color(0xFF111111), size = 92.sp)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Headline("Tada, all your favorite songs in one playlist", Salmon, size = 20.sp)
        Spacer(Modifier.height(18.dp))
        Text(
            "Play them now", color = Color.Black, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(CircleShape).background(Color.White).clickable(onClick = onPlay).padding(horizontal = 22.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun CardPack(year: Int, count: Int) {
    val t by rememberInfiniteTransition(label = "pack").animateFloat(-4f, 4f, infiniteRepeatable(tween(1_800), RepeatMode.Reverse), label = "pack")
    Box(
        Modifier.width(230.dp).aspectRatio(0.72f).graphicsLayer { rotationZ = t * 0.5f; rotationY = t * 2 }
            .clip(RoundedCornerShape(6.dp)).background(Brush.linearGradient(Holo)),
    ) {
        Text(
            "Your\nTop $count\nArtists", color = Color.Black, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 40.sp, lineHeight = 40.sp,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
        )
        Text(
            "$year WRAPPED", color = Color.Black, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 16.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 60.dp).graphicsLayer { rotationZ = 90f },
        )
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("TRADING CARD PACK", color = Color.Black, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 10.sp)
            Text("#1-$count", color = Color.Black, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ArtistTradingCard(name: String, image: String?, rank: Int, year: Int, sparkle: Boolean) {
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(700, easing = FastOutSlowInEasing)) }
    Box(Modifier.graphicsLayer { translationX = (1 - enter.value) * 600f; rotationZ = (1 - enter.value) * 14f; alpha = enter.value }) {
        Row(
            Modifier.width(280.dp).height(IntrinsicSize.Min).clip(RoundedCornerShape(18.dp)).background(Color(0xFF101010))
                .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(18.dp)),
        ) {
            Column(Modifier.weight(1f).padding(18.dp)) {
                GlideImage(
                    model = image, contentDescription = null, contentScale = ContentScale.Crop, failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape).border(3.dp, Color.White.copy(alpha = 0.8f), CircleShape),
                )
                Spacer(Modifier.height(14.dp))
                Text(name, color = if (sparkle) Color(0xFFE8D27A) else Lavender, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.width(44.dp).fillMaxHeight().background(Brush.verticalGradient(listOf(Lavender, Color(0xFFB8F3FF))))) {
                Text(
                    "$year WRAPPED · ${ordinal(rank)} TOP ARTIST", color = Color.Black, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 12.sp,
                    maxLines = 1, softWrap = false, modifier = Modifier.align(Alignment.Center).graphicsLayer { rotationZ = 90f },
                )
            }
        }
        if (sparkle) Sparkles(Modifier.matchParentSize())
    }
}

private fun ordinal(n: Int) = "$n" + when (n) { 1 -> "ST"; 2 -> "ND"; 3 -> "RD"; else -> "TH" }

@Composable
private fun Sparkles(modifier: Modifier) {
    val t by rememberInfiniteTransition(label = "sp").animateFloat(0f, 1f, infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "sp")
    Canvas(modifier) {
        listOf(0.1f to 0.15f, 0.85f to 0.08f, 0.92f to 0.55f, 0.05f to 0.7f, 0.6f to 0.95f, 0.4f to 0.02f).forEachIndexed { i, (x, y) ->
            val s = 10f + 16f * ((sin((t + i * 0.17f) * 2 * PI).toFloat() + 1) / 2)
            val c = Offset(size.width * x, size.height * y)
            drawLine(Color(0xFFCFF6FF), c - Offset(s, 0f), c + Offset(s, 0f), 3f, StrokeCap.Round)
            drawLine(Color(0xFFCFF6FF), c - Offset(0f, s), c + Offset(0f, s), 3f, StrokeCap.Round)
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun BoxScope.TopArtistsCard(s: WrappedStats) {
    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        Headline("Your top artists", Lavender, size = 26.sp)
        Spacer(Modifier.height(16.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(Color(0xFF2A1A6E), Color(0xFF15102E)))).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val a = s.artists.take(5)
            Box(Modifier.fillMaxWidth().height(170.dp)) {
                val spots = listOf(Triple(0.0f, 0.0f, 110), Triple(0.55f, 0.05f, 92), Triple(0.05f, 0.62f, 66), Triple(0.38f, 0.6f, 60), Triple(0.7f, 0.68f, 52))
                a.forEachIndexed { i, artist ->
                    val (x, y, d) = spots[i]
                    Appear(delayMs = 120 * i) {
                        GlideImage(
                            model = artist.images.firstOrNull()?.url, contentDescription = null, contentScale = ContentScale.Crop,
                            failure = placeholder(R.drawable.placeholder),
                            modifier = Modifier.offset(x = (x * 240).dp, y = (y * 150).dp).size(d.dp).clip(CircleShape).border(2.dp, Color.White, CircleShape),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            a.forEachIndexed { i, artist -> Headline("${i + 1} ${artist.name}", Lavender, size = 18.sp) }
        }
    }
}

/** The shareable "Your Year in Music" card. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun BoxScope.SummaryCard(s: WrappedStats) {
    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        Headline("Your Year in Music", Salmon, size = 20.sp)
        Spacer(Modifier.height(14.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(Brush.linearGradient(listOf(Color(0xFFFF3B6B), Color(0xFF2BFF88), Color(0xFF7FF4FF), Color(0xFF6A5BFF))))
                .padding(3.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF161616)).padding(18.dp),
        ) {
            GlideImage(
                model = s.artists.firstOrNull()?.images?.firstOrNull()?.url, contentDescription = null, contentScale = ContentScale.Crop,
                failure = placeholder(R.drawable.placeholder), modifier = Modifier.fillMaxWidth(0.6f).aspectRatio(1f).align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(16.dp))
            Row {
                SummaryColumn("Top Artists", s.artists.take(5).map { it.name }, Modifier.weight(1f))
                SummaryColumn("Top Songs", s.tracks.take(5).map { it.name }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            Row {
                if (s.minutes > 0) SummaryStat("Minutes Listened", "%,d".format(s.minutes), Modifier.weight(1f))
                s.topGenres.firstOrNull()?.let { SummaryStat("Top Genre", it, Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(14.dp))
            Text("SPOTUI WRAPPED ${s.year}", color = Salmon, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 12.sp, modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun SummaryColumn(title: String, items: List<String>, modifier: Modifier) {
    Column(modifier.padding(end = 8.dp)) {
        Text(title, color = Color.White.copy(alpha = 0.7f), fontFamily = SpotifyMix, fontSize = 11.sp)
        items.forEachIndexed { i, n ->
            Text("${i + 1} $n", color = Salmon, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SummaryStat(title: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = Color.White.copy(alpha = 0.7f), fontFamily = SpotifyMix, fontSize = 11.sp)
        Text(value, color = Salmon, fontFamily = SpotifyMixTitle, fontWeight = FontWeight.Black, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Glossy heart, standing in for Wrapped's 3D objects. */
@Composable
private fun GlowHeart(modifier: Modifier) {
    val t by rememberInfiniteTransition(label = "heart").animateFloat(0f, 1f, infiniteRepeatable(tween(3_000, easing = LinearEasing)), label = "heart")
    Canvas(modifier.graphicsLayer { rotationY = sin(t * 2 * PI).toFloat() * 25f; translationY = sin(t * 4 * PI).toFloat() * 8f }) {
        val w = size.width; val h = size.height
        val heart = Path().apply {
            moveTo(w / 2, h * 0.88f)
            cubicTo(w * 0.05f, h * 0.6f, w * 0.0f, h * 0.18f, w * 0.3f, h * 0.15f)
            cubicTo(w * 0.42f, h * 0.14f, w * 0.48f, h * 0.22f, w / 2, h * 0.3f)
            cubicTo(w * 0.52f, h * 0.22f, w * 0.58f, h * 0.14f, w * 0.7f, h * 0.15f)
            cubicTo(w * 1.0f, h * 0.18f, w * 0.95f, h * 0.6f, w / 2, h * 0.88f)
            close()
        }
        drawPath(heart, Brush.sweepGradient(listOf(Color(0xFFFF4D8D), Color(0xFF7FF4FF), Color(0xFF2BFF88), Color(0xFFFFC43D), Color(0xFFFF4D8D)), Offset(w / 2, h / 2)))
        drawPath(heart, Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), Offset(w * 0.35f, h * 0.3f), w * 0.35f))
    }
}

@Composable
private fun BoxScope.FloatingShapes() {
    val t by rememberInfiniteTransition(label = "float").animateFloat(0f, 1f, infiniteRepeatable(tween(4_000, easing = LinearEasing)), label = "float")
    listOf(Alignment.TopStart to 0f, Alignment.TopEnd to 0.3f, Alignment.BottomStart to 0.6f, Alignment.BottomEnd to 0.85f).forEach { (al, ph) ->
        GlowHeart(Modifier.align(al).size(90.dp).graphicsLayer { translationY = sin((t + ph) * 2 * PI).toFloat() * 14f; rotationZ = (ph - 0.5f) * 40f })
    }
}

@Composable
private fun Message(text: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Body(text, Color.White)
        Spacer(Modifier.height(20.dp))
        Text(
            action, color = Color.Black, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(CircleShape).background(Color.White).clickable(onClick = onAction).padding(horizontal = 24.dp, vertical = 10.dp),
        )
    }
}

// ── Wrapped hub ("Your 2026 Wrapped") and its lists ─────────────────────────

/** Like Spotify's Wrapped section: Your Stories, Top Songs, Top Artists and Feed as separate entries. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun WrappedHubScreen(navController: NavController) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    WrappedLoader(onClose = { navController.navigateUp() }) { s ->
        LazyColumn(Modifier.fillMaxSize().background(Ink).statusBarsPadding(), contentPadding = PaddingValues(bottom = 150.dp)) {
            item {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White,
                    modifier = Modifier.padding(16.dp).size(26.dp).clickable { navController.navigateUp() },
                )
            }
            item { WrappedHomeSection(navController, s.year) }
            item { HubSection("Your top songs") { navController.navigate(wrappedListRoute("songs")) } }
            itemsIndexed(s.tracks.take(5)) { i, t -> SongRow(i, t) { playFrom(s.tracks, i, playerViewModel, context) } }
            item { HubSection("Your top artists") { navController.navigate(wrappedListRoute("artists")) } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(s.artists.take(10)) { a ->
                        Column(
                            Modifier.width(110.dp).clickable { navController.navigate(com.music.spotui.ui.navigation.artistRoute(a.name, a.id)) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            GlideImage(
                                model = a.images.firstOrNull()?.url, contentDescription = null, contentScale = ContentScale.Crop,
                                failure = placeholder(R.drawable.placeholder), modifier = Modifier.size(110.dp).clip(CircleShape),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(a.name, color = Color.White, fontFamily = SpotifyMix, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Wrapped season, when Home shows the section: December, and January for the year before. */
fun isWrappedSeason(): Boolean = Calendar.getInstance().get(Calendar.MONTH).let { it == Calendar.DECEMBER || it == Calendar.JANUARY }

/** The year Wrapped covers: in January it is still last year's. */
fun wrappedYear(): Int = Calendar.getInstance().let { c ->
    if (c.get(Calendar.MONTH) == Calendar.JANUARY) c.get(Calendar.YEAR) - 1 else c.get(Calendar.YEAR)
}

/**
 * Spotify Home's "Your 2026 Wrapped" section: the 2026 tile, "Explore more" and the
 * row of Your Stories / Top Songs / Top Artists / Feed cards. On Home and the hub.
 */
@Composable
fun WrappedHomeSection(navController: NavController, year: Int = wrappedYear()) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { navController.navigate(com.music.spotui.ui.navigation.Routes.Wrapped.route) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(4.dp))) {
                StoryBackdrop(Backdrop.WAVES, null)
                Headline("$year", Lime, Modifier.align(Alignment.Center), 16.sp)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Explore more", color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 14.sp)
                Text("Your $year Wrapped", color = Color.White, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 24.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                HubCard(Backdrop.WAVES, "Replay your Wrapped.", { navController.navigate(com.music.spotui.ui.navigation.Routes.WrappedStory.route) }) {
                    Headline("Your\nStories", Lavender, Modifier.align(Alignment.Center), 30.sp)
                }
            }
            item {
                HubCard(Backdrop.SWIRL, "The songs you played most this year.", { navController.navigate(wrappedListRoute("songs")) }) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Headline("Your Top Songs", Salmon, size = 22.sp)
                        Headline("$year", Color(0xFF111111), size = 58.sp)
                    }
                }
            }
            item {
                HubCard(Backdrop.GLOW_PURPLE, "The artists you played most this year.", { navController.navigate(wrappedListRoute("artists")) }) {
                    Headline("Your Top\nArtists", Lavender, Modifier.align(Alignment.Center), 28.sp)
                }
            }
            item {
                HubCard(Backdrop.CAPSULE, "Get more highlights.", { navController.navigate(wrappedListRoute("feed")) }) {
                    Headline("Your Feed", Salmon, Modifier.align(Alignment.Center), 30.sp)
                }
            }
        }
    }
}

fun wrappedListRoute(kind: String) = "${com.music.spotui.ui.navigation.Routes.WrappedList.route}/$kind"

@Composable
private fun HubCard(backdrop: Backdrop, caption: String, onClick: () -> Unit, art: @Composable BoxScope.() -> Unit) {
    Column(Modifier.width(170.dp).clickable(onClick = onClick)) {
        Box(Modifier.size(170.dp).clip(RoundedCornerShape(6.dp))) {
            StoryBackdrop(backdrop, null)
            art()
        }
        Spacer(Modifier.height(8.dp))
        Text(caption, color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2)
    }
}

@Composable
private fun HubSection(title: String, onSeeAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Color.White, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.weight(1f))
        Text("Show all", color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onSeeAll))
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SongRow(i: Int, t: SpotifyTrack, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${i + 1}", color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 15.sp, modifier = Modifier.width(30.dp))
        GlideImage(
            model = t.album?.images?.lastOrNull()?.url, contentDescription = null, contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder), modifier = Modifier.size(50.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name, color = Color.White, fontFamily = SpotifyMix, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artists.joinToString { it.name }, color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun playFrom(tracks: List<SpotifyTrack>, index: Int, playerViewModel: PlayerViewModel, context: Context) {
    val songs = tracks.map { with(Api) { it.toSongModel() } }
    val song = songs.getOrNull(index) ?: return
    playerViewModel.updateQueue(songs)
    playerViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
    SongPlayer.playSong(song.url, context)
}

/** "songs": the Your Top Songs playlist; "artists": your top artists; "feed": highlights. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun WrappedListScreen(navController: NavController, kind: String) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    WrappedLoader(onClose = { navController.navigateUp() }) { s ->
        LazyColumn(Modifier.fillMaxSize().background(Ink).statusBarsPadding(), contentPadding = PaddingValues(bottom = 150.dp)) {
            item {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White,
                    modifier = Modifier.padding(16.dp).size(26.dp).clickable { navController.navigateUp() },
                )
            }
            when (kind) {
                "songs" -> {
                    item {
                        ListHeader(Backdrop.SWIRL, "Your Top Songs ${s.year}", "The songs you played most this year.") {
                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                Headline("Your Top Songs", Salmon, size = 26.sp)
                                Headline("${s.year}", Color(0xFF111111), size = 76.sp)
                            }
                        }
                        PlayRow { playFrom(s.tracks, 0, playerViewModel, context) }
                    }
                    itemsIndexed(s.tracks) { i, t -> SongRow(i, t) { playFrom(s.tracks, i, playerViewModel, context) } }
                }
                "artists" -> {
                    item {
                        ListHeader(Backdrop.GLOW_PURPLE, "Your Top Artists ${s.year}", "The artists you played most this year.") {
                            Headline("Your Top\nArtists", Lavender, Modifier.align(Alignment.Center), 34.sp)
                        }
                    }
                    itemsIndexed(s.artists) { i, a ->
                        Row(
                            Modifier.fillMaxWidth().clickable { navController.navigate(com.music.spotui.ui.navigation.artistRoute(a.name, a.id)) }
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 15.sp, modifier = Modifier.width(30.dp))
                            GlideImage(
                                model = a.images.lastOrNull()?.url ?: a.images.firstOrNull()?.url, contentDescription = null, contentScale = ContentScale.Crop,
                                failure = placeholder(R.drawable.placeholder), modifier = Modifier.size(54.dp).clip(CircleShape),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(a.name, color = Color.White, fontFamily = SpotifyMix, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                else -> {
                    item {
                        Text("Your Feed", color = Color.White, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 28.sp, modifier = Modifier.padding(horizontal = 16.dp))
                        Text("Highlights from your ${s.year}.", color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 15.sp, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
                    }
                    item {
                        FeedCard(Backdrop.SWIRL) {
                            Headline("${s.trackTotal} songs, ${s.artistTotal} artists", Salmon, size = 26.sp)
                            Body("That's how much music kept you company this year.", Salmon)
                        }
                    }
                    s.tracks.firstOrNull()?.let { t ->
                        item {
                            FeedCard(Backdrop.SWIRL) {
                                Cover(t.album?.images?.firstOrNull()?.url, 0.6f)
                                Spacer(Modifier.height(12.dp))
                                Body("Your top song", Salmon, bold = true)
                                Headline(t.name, Salmon, size = 26.sp)
                                Body(t.artists.joinToString { it.name }, Salmon)
                            }
                        }
                    }
                    s.artists.firstOrNull()?.let { a ->
                        item {
                            FeedCard(Backdrop.GLOW_PURPLE) {
                                Cover(a.images.firstOrNull()?.url, 0.6f, circle = true)
                                Spacer(Modifier.height(12.dp))
                                Body("Your top artist", Lavender, bold = true)
                                Headline(a.name, Lavender, size = 28.sp)
                            }
                        }
                    }
                    if (s.topGenres.isNotEmpty()) item {
                        FeedCard(Backdrop.SWIRL) {
                            Headline("Your top genres", Salmon, size = 24.sp)
                            Spacer(Modifier.height(8.dp))
                            s.topGenres.forEachIndexed { i, g -> Headline("${i + 1} $g", if (i == 0) Color.White else Salmon, size = 20.sp) }
                            Spacer(Modifier.height(8.dp))
                            Body("Out of ${s.genreCount} genres you listened to.", Salmon)
                        }
                    }
                    if (s.listeningAge != null) item {
                        FeedCard(Backdrop.WAVES) {
                            Body("Your listening age", Lavender, bold = true)
                            Headline("${s.listeningAge}", Lavender, size = 96.sp)
                            Body("You listened to music from the ${s.listeningEra}.", Lavender)
                        }
                    }
                    s.soundStatus?.let { st ->
                        item {
                            FeedCard(Backdrop.GLOW_PURPLE) {
                                Body("Your sound status", Lavender, bold = true)
                                Headline(st.title, Lavender, size = 30.sp)
                                Spacer(Modifier.height(8.dp))
                                Body(st.text, Lavender)
                            }
                        }
                    }
                    s.place?.let { pl ->
                        item {
                            FeedCard(Backdrop.GLOW_GREEN) {
                                Body("Your listening place", Lime, bold = true)
                                Headline(pl.place, Lime, size = 26.sp)
                                Spacer(Modifier.height(8.dp))
                                Body("Because you listened to ${pl.because}.", Lime)
                            }
                        }
                    }
                    if (s.minutes > 0) item {
                        FeedCard(Backdrop.SWIRL) {
                            Headline("%,d".format(s.minutes), Teal, size = 64.sp)
                            Headline("minutes listened", Teal, size = 22.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListHeader(backdrop: Backdrop, title: String, subtitle: String, art: @Composable BoxScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(240.dp).clip(RoundedCornerShape(6.dp))) {
            StoryBackdrop(backdrop, null)
            art()
        }
        Spacer(Modifier.height(16.dp))
        Text(title, color = Color.White, fontFamily = SpotifyMix, fontWeight = FontWeight.Bold, fontSize = 24.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Text(subtitle, color = Color(0xFFB3B3B3), fontFamily = SpotifyMix, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
    }
}

@Composable
private fun PlayRow(onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(Color(0xFF1ED760)).clickable(onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.PlayArrow, "Play", tint = Color.Black, modifier = Modifier.size(32.dp)) }
    }
}

@Composable
private fun FeedCard(backdrop: Backdrop, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(16.dp))) {
        Box(Modifier.matchParentSize()) { StoryBackdrop(backdrop, null) }
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}
