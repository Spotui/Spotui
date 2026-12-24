package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.entity.ShuffleMode
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.ExplicitBadge
import com.music.spotui.ui.components.SpotifySleepTimerSheet
import com.music.spotui.ui.theme.SpotifyGreen
import com.music.spotui.ui.viewmodel.PlayerViewModel

/**
 * Spotify-identical Queue screen (Screenshot 3).
 * Top grab handle, Now Playing card with Spotify Green title & play button,
 * drag reorder handles, and bottom floating dual action cards ([⇄ Shuffle] and [⏱ Timer]).
 */
@OptIn(ExperimentalGlideComposeApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(navController: NavController) {
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val queue by playerViewModel.queue
    val currentId = playerViewModel.currentSongId.value
    val curIdx = queue.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    val upcoming = if (queue.isNotEmpty()) queue.drop(curIdx + 1) else emptyList()
    val current = queue.getOrNull(curIdx)

    val autoplaySuggestions by playerViewModel.autoplaySuggestions
    val autoplayEnabled = playerViewModel.autoplayEnabled.value

    androidx.compose.runtime.LaunchedEffect(currentId) {
        playerViewModel.refreshAutoplay()
    }

    var draggingId by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeightPx = with(LocalDensity.current) { 64.dp.toPx() }

    var showSleepTimer by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .statusBarsPadding()
    ) {
        // Top grab handle pill (Screenshot 3)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF404040))
                    .clickable { navController.navigateUp() }
            )
        }

        // Header: Queue title + Playing context
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text("Queue", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            val contextTitle = playerViewModel.currentSongAlbum.value.ifBlank { "Now Playing" }
            Text(
                "Playing $contextTitle",
                color = Color(0xFFA7A7A7),
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            current?.let { nowPlayingSong ->
                item {
                    val isPlaying = playerViewModel.currentSongPlayingState.value
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f).padding(end = 12.dp)
                        ) {
                            GlideImage(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                model = nowPlayingSong.coverUri,
                                failure = placeholder(R.drawable.placeholder),
                                contentScale = ContentScale.Crop,
                                contentDescription = ""
                            )
                            Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(
                                    text = "… ${nowPlayingSong.title}",
                                    color = SpotifyGreen,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = nowPlayingSong.singer,
                                    color = Color(0xFFA7A7A7),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Circular play / pause button on right (36dp, Screenshot 3)
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable {
                                    if (isPlaying) {
                                        SongPlayer.pause()
                                        playerViewModel.updateSongState(
                                            nowPlayingSong.coverUri,
                                            nowPlayingSong.title,
                                            nowPlayingSong.singer,
                                            false,
                                            nowPlayingSong.id,
                                            curIdx,
                                            nowPlayingSong.album
                                        )
                                    } else {
                                        SongPlayer.play()
                                        playerViewModel.updateSongState(
                                            nowPlayingSong.coverUri,
                                            nowPlayingSong.title,
                                            nowPlayingSong.singer,
                                            true,
                                            nowPlayingSong.id,
                                            curIdx,
                                            nowPlayingSong.album
                                        )
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = if (isPlaying) painterResource(R.drawable.ic_playing) else painterResource(R.drawable.play_svgrepo_com),
                                tint = Color.Black,
                                modifier = Modifier.size(16.dp),
                                contentDescription = if (isPlaying) "Pause" else "Play"
                            )
                        }
                    }
                }
            }

            if (upcoming.isNotEmpty()) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_player_shuffle),
                            tint = Color(0xFFA7A7A7),
                            modifier = Modifier.size(16.dp),
                            contentDescription = ""
                        )
                        Text(
                            "Shuffling from:",
                            color = Color(0xFFA7A7A7),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
                itemsIndexed(upcoming, key = { _, s -> s.id }) { upIdx, song ->
                    val isDragging = draggingId == song.id
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value != SwipeToDismissBoxValue.Settled) {
                                playerViewModel.removeFromQueue(song)
                                true
                            } else false
                        }
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        backgroundContent = {
                            Box(
                                contentAlignment = Alignment.CenterEnd,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF7A1F1F))
                                    .padding(horizontal = 24.dp),
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.White)
                            }
                        },
                        content = {
                            QueueRow(
                                song = song,
                                highlight = false,
                                isDragging = isDragging,
                                dragOffsetY = if (isDragging) dragOffset else 0f,
                                onClick = {
                                    val abs = queue.indexOfFirst { it.id == song.id }
                                    if (abs >= 0) playerViewModel.playSongAt(queue, abs, context)
                                },
                                onDragStart = { draggingId = song.id; dragOffset = 0f },
                                onDragEnd = { draggingId = -1; dragOffset = 0f },
                                onDragDelta = { dy ->
                                    dragOffset += dy
                                    val abs = queue.indexOfFirst { it.id == song.id }
                                    if (abs >= 0) {
                                        if (dragOffset > rowHeightPx / 2 && abs < queue.size - 1) {
                                            playerViewModel.moveQueueItem(abs, abs + 1)
                                            dragOffset -= rowHeightPx
                                        } else if (dragOffset < -rowHeightPx / 2 && upIdx > 0) {
                                            playerViewModel.moveQueueItem(abs, abs - 1)
                                            dragOffset += rowHeightPx
                                        }
                                    }
                                },
                            )
                        }
                    )
                }
            }

            // Autoplay recommendations
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp, 24.dp, 16.dp, 8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Autoplay similar songs", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("Keep the music going when queue ends", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    }
                    androidx.compose.material3.Switch(
                        checked = autoplayEnabled,
                        onCheckedChange = { playerViewModel.setAutoplayEnabled(it) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = SpotifyGreen,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = Color(0xFF333333),
                        )
                    )
                }
            }

            if (autoplayEnabled && autoplaySuggestions.isNotEmpty()) {
                itemsIndexed(autoplaySuggestions, key = { _, s -> "auto_${s.id}" }) { _, song ->
                    QueueRow(
                        song = song,
                        highlight = false,
                        showDragHandle = false,
                        badge = "Recommended",
                        onClick = {
                            playerViewModel.playAutoplayTrack(song, context)
                        },
                    )
                }
            }
        }

        // Bottom floating dual cards (Screenshot 3: Shuffle and Timer)
        val isShuffleOn = playerViewModel.shuffleMode.value != ShuffleMode.OFF
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Shuffle Card
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF242424))
                    .clickable { playerViewModel.cycleShuffleMode() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        tint = if (isShuffleOn) SpotifyGreen else Color(0xFFB3B3B3),
                        modifier = Modifier.size(20.dp),
                        contentDescription = "Shuffle"
                    )
                    Text(
                        "Shuffle",
                        color = if (isShuffleOn) SpotifyGreen else Color(0xFFB3B3B3),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // Timer Card
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF242424))
                    .clickable { showSleepTimer = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_settings),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                        contentDescription = "Timer"
                    )
                    Text(
                        "Timer",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }

    if (showSleepTimer) {
        SpotifySleepTimerSheet(onDismiss = { showSleepTimer = false })
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun QueueRow(
    song: com.music.spotui.data.entity.SongsModel,
    highlight: Boolean,
    onClick: () -> Unit,
    isDragging: Boolean = false,
    dragOffsetY: Float = 0f,
    showDragHandle: Boolean = true,
    badge: String? = null,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragDelta: (Float) -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = dragOffsetY }
            .background(Color(if (isDragging) 0xFF1E1E24 else 0xFF121212))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(16.dp, 8.dp)
    ) {
        GlideImage(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(4.dp)),
            model = song.coverUri,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            contentDescription = ""
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                color = if (highlight) SpotifyGreen else Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                ExplicitBadge(modifier = Modifier.padding(end = 6.dp))
                if (song.isSmartRecommendation || badge != null) {
                    val label = if (song.isSmartRecommendation) "Smart" else (badge ?: "Recommended")
                    Text(
                        text = label,
                        color = SpotifyGreen,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .background(Color(0xFF1E3A24), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                Text(
                    text = song.singer,
                    color = Color(0xFFA7A7A7),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!highlight && showDragHandle) {
            Icon(
                imageVector = Icons.Default.Menu,
                contentDescription = "Reorder",
                tint = Color(0xFF4A4A4A),
                modifier = Modifier
                    .size(24.dp)
                    .pointerInput(song.id) {
                        detectDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                onDragDelta(dragAmount.y)
                            },
                        )
                    }
            )
        }
    }
}
