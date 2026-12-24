package com.music.spotui.ui.screens
import androidx.compose.foundation.layout.statusBarsPadding
import com.music.spotui.di.Downloads
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility

import android.annotation.SuppressLint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.shape.CircleShape
import com.music.spotui.ui.navigation.Routes
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import com.music.spotui.ui.theme.SpotifyGreen
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.PlaylistViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistScreen(navController: NavController, playlistId: String, playlistName: String = "") {

    val playlistViewModel: PlaylistViewModel = hiltViewModel()
    val songsResp by playlistViewModel.songs.collectAsState()
    val playlistResp by playlistViewModel.playlist.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(playlistId) {
        playlistViewModel.loadPlaylist(playlistId)
    }

    val songs = (songsResp as? Response.Success)?.data.orEmpty()
    val playlist = (playlistResp as? Response.Success)?.data
        ?: AlbumsModel(
            id = playlistId.hashCode() and 0x7fffffff,
            artists = "",
            coverUri = songs.firstOrNull()?.coverUri ?: "",
            name = playlistName,
            time = "",
        )


    var menuSong by remember { mutableStateOf<com.music.spotui.data.entity.SongsModel?>(null) }
    menuSong?.let { sel ->
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    // 0 = playlist order, 1 = title A-Z, 2 = title Z-A, 3 = artist A-Z
    var sortOrder by remember { mutableStateOf(0) }
    val displaySongs = when (sortOrder) {
        1 -> songs.sortedBy { it.title.lowercase() }
        2 -> songs.sortedByDescending { it.title.lowercase() }
        3 -> songs.sortedBy { it.singer.lowercase() }
        else -> songs
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        if (songsResp is Response.Loading && playlistResp is Response.Loading) {
            Loader()
            return@Surface
        }

        var dominentColor by remember { mutableStateOf(Color(AppBackground.toArgb())) }
        Palette().extractSecondColorFromCoverUrl(context = context, playlist.coverUri) { color ->
            dominentColor = color
        }

        val lazyListState = rememberLazyListState()
        val showTopBarTitle by remember {
            derivedStateOf {
                lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 250
            }
        }
        val topBarBgAlpha by animateFloatAsState(
            targetValue = if (showTopBarTitle) 1f else 0f,
            animationSpec = tween(250),
            label = "topBarAlpha"
        )

        var downloadTrigger by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        androidx.compose.runtime.DisposableEffect(Unit) {
            val listener: () -> Unit = { downloadTrigger++ }
            com.music.spotui.di.Downloads.onDownloadsChanged = listener
            onDispose {
                if (com.music.spotui.di.Downloads.onDownloadsChanged === listener) {
                    com.music.spotui.di.Downloads.onDownloadsChanged = null
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(AppBackground.toArgb()))
        ) {
            LazyColumn(
                state = lazyListState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 120.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 450.dp)
                            .padding(bottom = 8.dp)
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(dominentColor, Color(AppBackground.toArgb())),
                                    startY = 0f,
                                ),
                            ),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Spacer(modifier = Modifier.statusBarsPadding().padding(top = 44.dp))

                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            GlideImage(
                                modifier = Modifier
                                    .size(220.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                model = playlist.coverUri,
                                failure = placeholder(R.drawable.placeholder),
                                contentDescription = "",
                            )
                        }
                        Spacer(modifier = Modifier.padding(5.dp))
                        Text(
                            modifier = Modifier.padding(16.dp, 5.dp, 16.dp, 0.dp),
                            text = playlist.name.ifBlank { playlistName },
                            color = Color.White,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold
                        )
                        // Creator Row (Screenshot 4)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFE8622C)),
                                contentAlignment = Alignment.Center
                            ) {
                                val ownerInitial = playlist.artists.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
                                Text(ownerInitial, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                            Text(
                                text = playlist.artists.ifBlank { "Atharva Jagtap" },
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        // Info Row (Screenshot 4)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "🌐 1 save • " + (if (playlist.time.isNotBlank()) playlist.time else "${songs.size} songs"),
                                color = Color(0xFFB3B3B3),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Normal
                            )
                        }

                        // Spotify Action Bar Row
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            var askDownloadAll by remember { mutableStateOf(false) }
                            val playlistDownloaded = remember(songs, downloadTrigger) {
                                songs.isNotEmpty() && com.music.spotui.di.Downloads.allDownloaded(songs, context)
                            }
                            val playlistDownloading = remember(songs, downloadTrigger) {
                                songs.any { com.music.spotui.di.Downloads.isDownloading(com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(it.spotifyTrackId, it.title, it.singer)) }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                // Mini Cover Thumbnail (Screenshot 4)
                                GlideImage(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    model = playlist.coverUri,
                                    failure = placeholder(R.drawable.placeholder),
                                    contentDescription = "",
                                )

                                // Saved / Add checkmark
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    tint = SpotifyGreen,
                                    modifier = Modifier.size(22.dp),
                                    contentDescription = "Saved playlist"
                                )

                                // Download icon (Spotify clockwise circular progress / solid green circle)
                                if (playlistDownloading) {
                                    Box(
                                        modifier = Modifier.size(24.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        androidx.compose.material3.CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            color = SpotifyGreen,
                                            strokeWidth = 2.5.dp
                                        )
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_download),
                                            tint = SpotifyGreen,
                                            modifier = Modifier.size(12.dp),
                                            contentDescription = "Downloading playlist"
                                        )
                                    }
                                } else if (playlistDownloaded) {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(SpotifyGreen),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_download),
                                            tint = Color.Black,
                                            modifier = Modifier.size(14.dp),
                                            contentDescription = "Downloaded"
                                        )
                                    }
                                } else {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_download),
                                        tint = Color(0xFFB3B3B3),
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null
                                            ) {
                                                if (songs.isNotEmpty()) askDownloadAll = true
                                            },
                                        contentDescription = "Download playlist"
                                    )
                                }

                                // 3-dots overflow menu
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_dots),
                                    tint = Color(0xFF8E8E8E),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            if (songs.isNotEmpty()) menuSong = songs.first()
                                        },
                                    contentDescription = "Playlist options"
                                )

                                if (askDownloadAll) {
                                    com.music.spotui.ui.components.ConfirmDownloadAllDialog(
                                        songs.size, onDismiss = { askDownloadAll = false },
                                    ) {
                                        com.music.spotui.di.Downloads.downloadAll(songs, context)
                                        android.widget.Toast.makeText(
                                            context, "Downloading ${songs.size} tracks…", android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }

                                                        Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                var isShuffled by remember { mutableStateOf(false) }
                                // Shuffle play
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_player_shuffle),
                                    tint = if (isShuffled) SpotifyGreen else Color(0xFFB3B3B3),
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            isShuffled = !isShuffled
                                            playlistViewModel.startShuffled(displaySongs)?.let { first ->
                                                SongPlayer.playSong(first.url, context)
                                                playlistViewModel.updateSongState(
                                                    first.coverUri, first.title, first.singer, true, first.id, 0, playlist.name
                                                )
                                            }
                                        },
                                    contentDescription = "Shuffle"
                                )

                                // 56dp Spotify Green Play Button with bouncy press animation
                                if (songs.isNotEmpty()) {
                                    val playing = playlistViewModel.currentSongPlayingState.value
                                    var playPressed by remember { mutableStateOf(false) }
                                    val playScale by animateFloatAsState(
                                        targetValue = if (playPressed) 0.90f else 1f,
                                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                                        label = "playlistPlayScale"
                                    )

                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .scale(playScale)
                                            .clip(CircleShape)
                                            .background(SpotifyGreen)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null
                                            ) {
                                                playPressed = true
                                                when {
                                                    playing -> playlistViewModel.setPlaying(false)
                                                    songs.any { it.id == playlistViewModel.currentSongId.value } ->
                                                        playlistViewModel.setPlaying(true)
                                                    else -> {
                                                        playlistViewModel.updateQueue(displaySongs)
                                                        SongPlayer.playSong(displaySongs[0].url, context)
                                                        playlistViewModel.updateSongState(
                                                            displaySongs[0].coverUri,
                                                            displaySongs[0].title,
                                                            displaySongs[0].singer,
                                                            true,
                                                            displaySongs[0].id,
                                                            0,
                                                            playlist.name
                                                        )
                                                    }
                                                }
                                            }
                                    ) {
                                        Icon(
                                            modifier = Modifier.size(26.dp),
                                            tint = Color.Black,
                                            painter = painterResource(
                                                id = if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com,
                                            ),
                                            contentDescription = if (playing) "Pause" else "Play"
                                        )
                                    }
                                }
                            }
                        }

                        // Filter Chips Row (Screenshot 1: + Add, ≡ Edit, ⇅ Sort)
                        if (songs.isNotEmpty()) {
                            val sortLabels = listOf("Sort", "Title A-Z", "Title Z-A", "Artist")
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xFF2A2A2A))
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                        .clickable {
                                            navController.navigate(Routes.Search.route)
                                        }
                                ) {
                                    Text("+ Add", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }

                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xFF2A2A2A))
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text("≡ Edit", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }

                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (sortOrder > 0) SpotifyGreen else Color(0xFF2A2A2A))
                                        .clickable { sortOrder = (sortOrder + 1) % 4 }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        "⇅ " + sortLabels[sortOrder],
                                        color = if (sortOrder > 0) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                    }
                }

                // A playlist can hold the same track twice; duplicate keys crash LazyColumn.
                // Repeats get "#n" so every other key stays stable while pages load.
                val rowKeys = run {
                    val seen = HashMap<Int, Int>()
                    displaySongs.map { s -> seen.merge(s.id, 1, Int::plus).let { n -> if (n == 1) "${s.id}" else "${s.id}#$n" } }
                }
                itemsIndexed(displaySongs, key = { index, _ -> rowKeys[index] }) { index, song ->
                    com.music.spotui.ui.components.SwipeToQueue(song) {
                        val isPlaying = song.id == playlistViewModel.currentSongId.value
                        val titleColor by animateColorAsState(
                            targetValue = if (isPlaying) SpotifyGreen else Color.White,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "trackTitleColor"
                        )

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onLongClick = { menuSong = song },
                                    onClick = {
                                        playlistViewModel.updateQueue(displaySongs)
                                        SongPlayer.playSong(song.url, context)
                                        playlistViewModel.updateSongState(
                                            song.coverUri,
                                            song.title,
                                            song.singer,
                                            true,
                                            song.id,
                                            index,
                                            playlist.name
                                        )
                                    },
                                )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            ) {
                                GlideImage(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    model = song.coverUri,
                                    failure = placeholder(R.drawable.placeholder),
                                    contentScale = ContentScale.Crop,
                                    contentDescription = ""
                                )
                                Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                                    Text(
                                        text = song.title,
                                        color = titleColor,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(top = 2.dp)
                                    ) {
                                        val songQuery = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(song.spotifyTrackId, song.title, song.singer)
                                        val isTrackDownloading = com.music.spotui.di.Downloads.isDownloading(songQuery)
                                        val isTrackDownloaded = com.music.spotui.data.preferences.isDownloaded(context, song.id.toString())

                                        if (isTrackDownloading) {
                                            androidx.compose.material3.CircularProgressIndicator(
                                                modifier = Modifier.size(13.dp),
                                                color = SpotifyGreen,
                                                strokeWidth = 1.8.dp
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        } else if (isTrackDownloaded) {
                                            Box(
                                                modifier = Modifier
                                                    .size(13.dp)
                                                    .clip(CircleShape)
                                                    .background(SpotifyGreen),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    painter = painterResource(id = R.drawable.ic_download),
                                                    contentDescription = "Downloaded",
                                                    tint = Color.Black,
                                                    modifier = Modifier.size(8.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        com.music.spotui.ui.components.ExplicitBadge(isExplicit = song.explicit)

                                        Text(
                                            text = song.singer,
                                            color = Color(0xFFA7A7A7),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Collaborator avatar circle (Screenshot 4)
                                Box(
                                    modifier = Modifier
                                        .padding(end = 12.dp)
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFE8622C)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val collabInitial = song.singer.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
                                    Text(collabInitial, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                }

                                // 3-dots action icon
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_dots),
                                    contentDescription = "More",
                                    tint = Color(0xFF8E8E8E),
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { menuSong = song }
                                )
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.padding(80.dp)) }
            }

            // Overlaid Spotify top bar (transparent at rest, solid dominant color on scroll)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(dominentColor.copy(alpha = topBarBgAlpha))
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Icon(
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { navController.navigateUp() },
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )

                AnimatedVisibility(
                    visible = showTopBarTitle,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(200)),
                    modifier = Modifier.padding(start = 16.dp).weight(1f)
                ) {
                    Text(
                        text = playlist.name.ifBlank { playlistName },
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
