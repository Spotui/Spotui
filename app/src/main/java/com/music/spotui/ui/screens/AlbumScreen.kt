package com.music.spotui.ui.screens
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import com.music.spotui.ui.theme.SpotifyGreen
import com.music.spotui.ui.components.ExplicitBadge
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addLikedAlbumId
import com.music.spotui.data.preferences.addLikedSongId
import com.music.spotui.data.preferences.isAlbumLiked
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.removeLikedAlbumId
import com.music.spotui.data.preferences.removeLikedSongId
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.LikedSongsScreen
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.AlbumViewModel
import kotlinx.coroutines.delay


@Composable
fun AlbumScreen(navController: NavController, albumName: String, artist: String = "") {


    val albumViewModel : AlbumViewModel = hiltViewModel()
    val songs by albumViewModel.songs.collectAsState()
    val albums by albumViewModel.albums.collectAsState()

    // Load this album's actual tracks from Spotify (by name, disambiguated by artist).
    LaunchedEffect(albumName, artist) {
        albumViewModel.loadAlbumSongs(albumName, artist)
    }

    val context = LocalContext.current




    Log.d("check", albumName.toString())

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        val albumsResponse = (albums as? Response.Success)?.data.orEmpty()
        val songsResponse = (songs as? Response.Success)?.data.orEmpty()

        when {
            albums is Response.Loading && songs is Response.Loading -> {
                Log.d("homeMain", "loading..-albums")
                Loader()
            }

            else -> {
                Log.d("homeMain", "albums ready")
                if (albumName == "Liked Songs"){
                    LikedSongsScreen(albumsResponse, songsResponse, navController, context)
                }
                else{
                    SumUpAlbumScreen(navController = navController,albumViewModel, albumsResponse, songsResponse, albumName, context)
                }
            }
        }
    }

}
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun SumUpAlbumScreen(
    navController: NavController,
    albumViewModel: AlbumViewModel,
    albums: List<AlbumsModel>,
    songs: List<SongsModel>,
    albumName: String,
    context: Context
) {
    // `songs` is already this album's track list (loaded by AlbumViewModel).
    val albumSongs: List<SongsModel> = songs

    val albumByName : Map<String, List<AlbumsModel>> = albums.groupBy { it.name }
    // The album may not be in the cached new-releases list (e.g. opened from
    // search) — fall back to a model built from the album's first track.
    val album : List<AlbumsModel> = albumByName[albumName]
        ?: listOf(
            AlbumsModel(
                id = albumName.hashCode() and 0x7fffffff,
                artists = albumSongs.firstOrNull()?.singer ?: "",
                coverUri = albumSongs.firstOrNull()?.coverUri ?: "",
                name = albumName,
                time = "",
            )
        )
    var dominentColor by remember {
        mutableStateOf(Color(AppBackground.toArgb()))
    }
    Palette().extractSecondColorFromCoverUrl(context = context, album[0].coverUri){ color ->
        dominentColor = color
    }

    var isAlbumLiked by remember { mutableStateOf( isAlbumLiked(context, album[0].id.toString())) }

    var snackbarMessage by remember {
        mutableStateOf("")
    }
    var snackbarVisible by remember {
        mutableStateOf(false)
    }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }
    LaunchedEffect(snackbarVisible) {
        delay(1500)
        snackbarVisible = false
    }



    Log.d("color", dominentColor.toString())
    val scrollState = rememberScrollState()
    val showTopBarTitle by remember {
        derivedStateOf { scrollState.value > 250 }
    }
    val topBarBgAlpha by animateFloatAsState(
        targetValue = if (showTopBarTitle) 1f else 0f,
        animationSpec = tween(250),
        label = "albumTopBarAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(bottom = 120.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(460.dp)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(dominentColor, Color(AppBackground.toArgb())),
                            startY = 0f,
                        ),
                    ),
                verticalArrangement = Arrangement.Center,
            ) {
                Spacer(modifier = Modifier.statusBarsPadding().padding(top = 44.dp))

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    GlideImage(
                        modifier = Modifier.size(230.dp),
                        model = album[0].coverUri,
                        failure = placeholder(R.drawable.placeholder),
                        //loading = placeholder(R.drawable.album),
                        //contentScale = ContentScale.Crop,
                        contentDescription = "",
                    )
                }
                Spacer(modifier = Modifier.padding(5.dp))
                Text(modifier = Modifier
                    .padding(20.dp, 5.dp, 0.dp, 0.dp),
                    text = albumName,
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold)
                Text(modifier = Modifier
                    .padding(20.dp, 0.dp, 0.dp, 0.dp),
                    text = album[0].artists.ifBlank { albumSongs.firstOrNull()?.singer ?: "" },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium)
                Text(modifier = Modifier
                    .padding(20.dp, 0.dp, 0.dp, 0.dp),
                    text = "Album : ${album[0].time}",
                    color = Color.Gray,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )

                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp, 8.dp)
                ) {
                    var askDownloadAll by remember { mutableStateOf(false) }
                    var downloadTrigger by remember { mutableStateOf(0) }
                    var isShuffled by remember { mutableStateOf(false) }

                    val isDownloading = remember(downloadTrigger, albumSongs) {
                        albumSongs.any {
                            com.music.spotui.di.Downloads.isDownloading(
                                com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(it.spotifyTrackId, it.title, it.singer)
                            )
                        }
                    }
                    val albumDownloaded = remember(downloadTrigger, albumSongs) {
                        albumSongs.isNotEmpty() && com.music.spotui.di.Downloads.allDownloaded(albumSongs, context)
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Mini Cover
                        GlideImage(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            model = album[0].coverUri,
                            contentScale = ContentScale.Crop,
                            contentDescription = "",
                        )

                        // Add / Saved
                        Icon(
                            modifier = Modifier
                                .size(24.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (isAlbumLiked) {
                                        removeLikedAlbumId(context, album[0].id.toString())
                                        snackbarMessage = "Removed from Library"
                                    } else {
                                        addLikedAlbumId(context, album[0].id.toString())
                                        snackbarMessage = "Added to Library"
                                    }
                                    isAlbumLiked = isAlbumLiked(context, album[0].id.toString())
                                    snackbarVisible = true
                                },
                            painter = if (isAlbumLiked) painterResource(id = R.drawable.added) else painterResource(id = R.drawable.ic_add),
                            tint = if (isAlbumLiked) SpotifyGreen else Color(0xFFB3B3B3),
                            contentDescription = if (isAlbumLiked) "Saved" else "Save"
                        )

                        // Download Wheel / Circle
                        if (isDownloading) {
                            Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    color = SpotifyGreen,
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.5.dp
                                )
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_download),
                                    tint = SpotifyGreen,
                                    modifier = Modifier.size(12.dp),
                                    contentDescription = "Downloading album"
                                )
                            }
                        } else if (albumDownloaded) {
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
                                        if (albumSongs.isNotEmpty()) askDownloadAll = true
                                    },
                                contentDescription = "Download album"
                            )
                        }

                        // 3-dots overflow
                        Icon(
                            painter = painterResource(id = R.drawable.ic_dots),
                            tint = Color(0xFF8E8E8E),
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (albumSongs.isNotEmpty()) menuSong = albumSongs.first()
                                },
                            contentDescription = "Options"
                        )

                        if (askDownloadAll) {
                            com.music.spotui.ui.components.ConfirmDownloadAllDialog(
                                albumSongs.size, onDismiss = { askDownloadAll = false },
                            ) {
                                com.music.spotui.di.Downloads.downloadAll(albumSongs, context)
                                snackbarMessage = "Downloading ${albumSongs.size} tracks…"
                                snackbarVisible = true
                            }
                        }
                    }

                    // Right side: Shuffle + 56dp SpotifyGreen Play Button
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                isShuffled = !isShuffled
                                albumViewModel.startShuffled(albumSongs)?.let { first ->
                                    SongPlayer.playSong(first.url, context)
                                    albumViewModel.updateSongState(
                                        first.coverUri, first.title, first.singer, true, first.id, 0, albumName
                                    )
                                }
                            }
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_player_shuffle),
                                tint = if (isShuffled) SpotifyGreen else Color(0xFFB3B3B3),
                                modifier = Modifier.size(24.dp),
                                contentDescription = "Shuffle play",
                            )
                            if (isShuffled) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(3.5.dp)
                                        .clip(CircleShape)
                                        .background(SpotifyGreen)
                                )
                            }
                        }

                        if (albumSongs.isNotEmpty()) {
                            val playing = albumViewModel.currentSongPlayingState.value
                            var playPressed by remember { mutableStateOf(false) }
                            val playScale by animateFloatAsState(
                                targetValue = if (playPressed) 0.90f else 1f,
                                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                                label = "albumPlayScale"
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
                                            playing -> albumViewModel.setPlaying(false)
                                            albumSongs.any { it.id == albumViewModel.currentSongId.value } ->
                                                albumViewModel.setPlaying(true)
                                            else -> {
                                                albumViewModel.updateQueue(albumSongs)
                                                SongPlayer.playSong(albumSongs[0].url, context)
                                                albumViewModel.updateSongState(
                                                    albumSongs[0].coverUri,
                                                    albumSongs[0].title,
                                                    albumSongs[0].singer,
                                                    true,
                                                    albumSongs[0].id,
                                                    0,
                                                    albumName
                                                )
                                            }
                                        }
                                    }
                            ) {
                                LaunchedEffect(playPressed) {
                                    if (playPressed) {
                                        kotlinx.coroutines.delay(120)
                                        playPressed = false
                                    }
                                }
                                Icon(
                                    modifier = Modifier.size(24.dp),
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

            }

//            Spacer(modifier = Modifier.padding(25.dp))

            if(albumSongs.isNotEmpty()){
                repeat(albumSongs.size) {song ->
                    com.music.spotui.ui.components.SwipeToQueue(albumSongs[song]) {

                    val track = albumSongs[song]
                    val songQuery = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(track.spotifyTrackId, track.title, track.singer)
                    val isSongDownloading = com.music.spotui.di.Downloads.isDownloading(songQuery)
                    val isSongDownloaded = com.music.spotui.data.preferences.isDownloaded(context, track.id.toString())

                    val songId = track.id
                    val currentPlayingIndicatorColor = if(songId == albumViewModel.currentSongId.value) SpotifyGreen else Color.White

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp, 8.dp)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onLongClick = { menuSong = albumSongs[song] },
                                onClick = {
                                    albumViewModel.updateQueue(albumSongs)
                                    SongPlayer.playSong(albumSongs[song].url, context)
                                    albumViewModel.updateSongState(
                                        albumSongs[song].coverUri,
                                        albumSongs[song].title,
                                        albumSongs[song].singer,
                                        true,
                                        albumSongs[song].id,
                                        song,
                                        albumName
                                    )
                                },
                            )
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = albumSongs[song].title,
                                color = currentPlayingIndicatorColor,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                if (isSongDownloading) {
                                    CircularProgressIndicator(
                                        color = SpotifyGreen,
                                        modifier = Modifier
                                            .padding(end = 6.dp)
                                            .size(13.dp),
                                        strokeWidth = 1.8.dp
                                    )
                                } else if (isSongDownloaded) {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 6.dp)
                                            .size(13.dp)
                                            .clip(CircleShape)
                                            .background(SpotifyGreen),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_download),
                                            tint = Color.Black,
                                            modifier = Modifier.size(9.dp),
                                            contentDescription = "Downloaded"
                                        )
                                    }
                                }

                                ExplicitBadge(isExplicit = albumSongs[song].explicit)

                                Text(
                                    text = albumSongs[song].singer,
                                    color = Color(0xFFB3B3B3),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }

                        Icon(
                            painter = painterResource(id = R.drawable.ic_dots),
                            tint = Color(0xFF8E8E8E),
                            modifier = Modifier
                                .size(18.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { menuSong = albumSongs[song] },
                            contentDescription = "Options"
                        )
                    }
                    }
                }
            }

            Spacer(modifier = Modifier.padding(80.dp))
        }

        // Overlaid Spotify top bar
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
                    text = album.firstOrNull()?.name.orEmpty(),
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
