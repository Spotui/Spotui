# Spotui Knowledge Graph & System Architecture

A comprehensive technical map of Spotui: architecture, modules, entities, data flows, audio pipeline, and Spotify integration.

---

## 1. High-Level Architecture Diagram

```mermaid
graph TD
    subgraph UI ["Presentation Layer (Jetpack Compose Material 3)"]
        MainActivity["MainActivity<br/>(Single Activity + Edge-to-Edge)"]
        MyNavHost["MyNavHost<br/>(Navigation Component)"]
        HomeScreen["HomeScreen<br/>(Feeds, Shortcuts, Daily Mixes)"]
        SearchScreen["SearchScreen<br/>(Browse, Categories, Live Search)"]
        LibraryScreen["LibraryScreen<br/>(Playlists, Liked, Albums, Downloads)"]
        PlayerScreen["PlayerScreen<br/>(Cover, Canvas Video, Controls)"]
        LyricsScreen["LyricsScreen<br/>(Synced Color Lyrics + Translation)"]
        QueueScreen["QueueScreen<br/>(Reorder, Autoplay Radio)"]
        ArtistScreen["ArtistScreen<br/>(Discography, Top Songs, Bio)"]
        AlbumScreen["AlbumScreen<br/>(Tracklist, Header Palette)"]
        PlaylistScreen["PlaylistScreen<br/>(Tracklist, Collaborative, Edit)"]
        SettingsScreen["SettingsScreen<br/>(Audio Quality, Sources, Accounts)"]
    end

    subgraph State ["State & Dependency Injection (Hilt + StateFlow)"]
        CurrentSongState["CurrentSongState<br/>(Active Track, Queue, Shuffle, Repeat)"]
        PlayerVM["PlayerViewModel"]
        HomeVM["HomeViewModel"]
        SearchVM["SearchViewModel"]
        LibraryVM["LibraryViewModel"]
        Palette["Palette Extraction<br/>(AndroidX Palette)"]
    end

    subgraph AudioEngine ["Audio & Playback Infrastructure (Media3)"]
        PlaybackService["PlaybackService<br/>(MediaSessionService / MediaLibraryService)"]
        MusicPlayerController["MusicPlayerController<br/>(MediaController / Notification)"]
        SongPlayer["SongPlayer<br/>(ExoPlayer Orchestrator)"]
        AudioProcessors["Audio Processors<br/>(BiquadFilter, CrossfadeFilterAudioProcessor)"]
        ExoPlayer["AndroidX Media3 ExoPlayer"]
    end

    subgraph Resolvers ["Audio Stream Resolvers (Multi-Tier Fallback)"]
        Tier1["Tier 1: Deezer<br/>(ARL Auth -> ISRC Lookup -> Blowfish Decryption)"]
        Tier2["Tier 2: SpotiFLAC<br/>(Tidal & Amazon Community Proxies -> FLAC)"]
        Tier3["Tier 3: Soulseek P2P<br/>(Direct Peer Lossless Audio Search & Stream)"]
        Tier4["Tier 4: YouTube / InnerTube<br/>(Cipher Deobfuscator + PoToken + sabr)"]
        Experimental["Experimental: Spotify WebPlayer<br/>(Hidden WebView Engine)"]
    end

    subgraph CoreData [":spotify Module (Pure Kotlin/JVM)"]
        SpotifyClient["Spotify GraphQL Pathfinder Client<br/>(api-partner.spotify.com)"]
        SpotifyRest["Spotify REST API v1 Fallback<br/>(api.spotify.com)"]
        SpotifyAuth["SpotifyAuth<br/>(sp_dc Cookie + Nuance TOTP)"]
        SpotifyCanvas["SpotifyCanvas<br/>(Canvas Video mp4 Fetcher)"]
        Models["Spotify Models<br/>(Track, Album, Artist, Playlist, Lyrics)"]
    end

    subgraph InnerTubeModule [":innertube Module (Android Library)"]
        InnerTube["InnerTube API Client"]
        NewPipeExtractor["NewPipe Extractor<br/>(Patched for Android minSdk 26)"]
        PoToken["PoToken Generator / WebView"]
        Cipher["Cipher Deobfuscator"]
    end

    %% Wiring
    MainActivity --> MyNavHost
    MyNavHost --> HomeScreen
    MyNavHost --> SearchScreen
    MyNavHost --> LibraryScreen
    MyNavHost --> PlayerScreen
    MyNavHost --> LyricsScreen
    MyNavHost --> QueueScreen
    MyNavHost --> ArtistScreen
    MyNavHost --> AlbumScreen
    MyNavHost --> PlaylistScreen
    MyNavHost --> SettingsScreen

    HomeScreen --> HomeVM
    SearchScreen --> SearchVM
    LibraryScreen --> LibraryVM
    PlayerScreen --> PlayerVM
    PlayerScreen --> CurrentSongState

    PlayerVM --> SongPlayer
    SongPlayer --> ExoPlayer
    SongPlayer --> AudioProcessors
    SongPlayer --> Tier1
    SongPlayer --> Tier2
    SongPlayer --> Tier3
    SongPlayer --> Tier4
    SongPlayer --> Experimental

    PlaybackService --> ExoPlayer
    PlaybackService --> MusicPlayerController
    MusicPlayerController --> CurrentSongState

    HomeVM --> SpotifyClient
    SearchVM --> SpotifyClient
    LibraryVM --> SpotifyClient
    PlayerVM --> SpotifyCanvas
    PlayerVM --> SpotifyClient

    Tier4 --> InnerTube
    Tier4 --> NewPipeExtractor
    Tier4 --> PoToken
    Tier4 --> Cipher
```

---

## 2. Multi-Module Project Structure

| Module | Type | Primary Responsibilities | Key Dependencies |
| :--- | :--- | :--- | :--- |
| **`:app`** | Android Application (`com.music.spotui`) | Jetpack Compose UI, ViewModels, Hilt DI, AndroidX Media3 `PlaybackService`, audio resolution orchestration, local files, settings, and notifications. | Compose BOM, Media3 (ExoPlayer, Session, UI), Hilt, Glide, Palette, Coroutines, OkHttp, Timber. |
| **`:spotify`** | Kotlin/JVM Library (`com.metrolist.spotify`) | Spotify GraphQL Pathfinder (`api-partner.spotify.com`), Spotify REST API (`api.spotify.com/v1`), TOTP-based authentication with `sp_dc`, Spotify Canvas MP4 extraction, lyrics endpoints. | Ktor Client (OkHttp engine, ContentNegotiation, Serialization), Kotlinx Serialization JSON. |
| **`:innertube`** | Android Library (`com.metrolist.innertube`) | YouTube / YouTube Music client wrapper, NewPipe extractor integration (stripped of incompatible Java 8+ classes), cipher deobfuscator, PoToken challenge solver. | NewPipeExtractor, Rhino JS engine, Jsoup, Protobuf-javalite, Ktor OkHttp, Brotli. |

---

## 3. Audio Stream Resolution Waterfall (Cascade)

When user taps a track, Spotui evaluates sources in order:

```mermaid
flowchart TD
    Start["Track Play Requested<br/>(title, artist, spotifyTrackId, isrc)"] --> CheckDeezer{"Deezer Enabled &<br/>ARL Configured?"}
    
    CheckDeezer -- Yes --> DeezerLookup["Resolve via ISRC / Search on Deezer"]
    DeezerLookup --> DeezerStream{"Deezer Stream Found?"}
    DeezerStream -- Yes --> PlayDeezer["Stream via DeezerDataSource<br/>(Realtime Blowfish Decryption)"]
    
    CheckDeezer -- No --> CheckLossless{"Lossless (SpotiFLAC)<br/>Enabled?"}
    DeezerStream -- No --> CheckLossless
    
    CheckLossless -- Yes --> TidalResolve["Query Tidal Proxy via SpotiFLAC"]
    TidalResolve --> TidalHit{"Tidal FLAC Found?"}
    TidalHit -- Yes --> PlayTidal["Stream Tidal FLAC (16/24-bit Hi-Res)"]
    
    TidalHit -- No --> AmazonResolve["Query Amazon Music Proxy"]
    AmazonResolve --> AmazonHit{"Amazon FLAC Found?"}
    AmazonHit -- Yes --> PlayAmazon["Stream Amazon FLAC"]
    
    AmazonHit -- No --> CheckSoulseek{"Soulseek Enabled?"}
    CheckLossless -- No --> CheckSoulseek
    
    CheckSoulseek -- Yes --> SlskResolve["Search Soulseek P2P Network"]
    SlskResolve --> SlskHit{"Peer Match Available?"}
    SlskHit -- Yes --> PlaySlsk["Stream via Soulseek Peer Connection"]
    
    CheckSoulseek -- No --> CheckYT{"YouTube Fallback Enabled?"}
    SlskHit -- No --> CheckYT
    
    CheckYT -- Yes --> YTSearch["InnerTube Search & Match<br/>(Duration + Explicit Scoring)"]
    YTSearch --> YTCipher["Resolve Audio Format with<br/>Cipher Deobfuscator + PoToken"]
    YTCipher --> PlayYT["Stream YouTube OPUS / AAC via ExoPlayer"]
    
    CheckYT -- No --> PlayFail["Playback Error: No source available"]
```

---

## 4. Authentication & Data Life-Cycle

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant App as Spotui App (Android)
    participant Auth as SpotifyAuth (:spotify)
    participant Gist as Nuance Gist (GitHub)
    participant SpServer as Spotify Web Endpoints
    participant SpGQL as Pathfinder GraphQL API

    User->>App: Login via in-app WebView or enter `sp_dc` cookie
    App->>Auth: Request access token using `sp_dc`
    Auth->>Gist: Fetch Nuance secret & version (Nuance Gist)
    Auth->>SpServer: Query server time (`/api/server-time`)
    Auth->>Auth: Compute TOTP (SHA1, 30s period)
    Auth->>SpServer: GET `/api/token?totp=...&totpVer=...` with `sp_dc`
    SpServer-->>Auth: Internal Bearer Token (expiry ~1h)
    Auth-->>App: Access Token stored in `SpotifySession`
    App->>SpGQL: Query Home Feed / Library / Search using Bearer Token
    SpGQL-->>App: GraphQL JSON response (Playlists, Liked Songs, Recommendations)
```

---

## 5. Key System Entities & Models

```mermaid
classDiagram
    class SongsModel {
        +Int id
        +String title
        +String album
        +String singer
        +String coverUri
        +String url
        +String duration
        +Int durationMs
        +String spotifyTrackId
        +Boolean explicit
        +Boolean isLocal
        +String isrc
    }

    class AlbumsModel {
        +Int id
        +String title
        +String coverUri
        +String artist
        +String year
        +String spotifyId
        +List~SongsModel~ songs
    }

    class ArtistsModel {
        +Int id
        +String title
        +String coverUri
        +String spotifyId
        +String monthlyListeners
        +List~SongsModel~ topSongs
        +List~AlbumsModel~ albums
    }

    class LibraryEntry {
        +String id
        +String title
        +String subtitle
        +String imageUrl
        +String type
        +Long pinnedAt
    }

    class CurrentSongState {
        +State~String~ title
        +State~String~ album
        +State~String~ singer
        +State~String~ coverUri
        +State~Boolean~ playingState
        +State~List~SongsModel~~ queue
        +State~Boolean~ shuffle
        +State~Boolean~ repeat
        +updateQueue(queue)
        +updateShuffleState(shuffle)
    }

    CurrentSongState o-- SongsModel
    AlbumsModel o-- SongsModel
    ArtistsModel o-- SongsModel
    ArtistsModel o-- AlbumsModel
```

---

## 6. Directory Map

```
Spotui/
├── app/                           # Main Android Application Module
│   ├── src/main/java/com/
│   │   ├── metrolist/music/       # Cipher, PoToken, and Sabr utilities
│   │   └── music/spotui/
│   │       ├── audio/             # Biquad & Crossfade audio processors
│   │       ├── data/
│   │       │   ├── api/           # Api, SpotifySession, SpotifyTokenProvider, LyricsApi
│   │       │   ├── entity/        # SongsModel, AlbumsModel, HomeFeedModel, etc.
│   │       │   ├── local/         # Local file scanner & SAF integration
│   │       │   └── preferences/   # SharedPreferences wrappers (Likes, History, Deezer, etc.)
│   │       ├── di/                # SongPlayer, CurrentSongState, SpotifyWebPlayer, AppModule
│   │       ├── lossless/          # SpotiFLAC Tidal/Amazon resolvers
│   │       ├── playback/          # ChunkedDataSource for streaming
│   │       ├── soulseek/          # Soulseek P2P client & direct socket protocol
│   │       └── ui/
│   │           ├── components/    # Reusable Compose widgets (SongOptions, SavedSheet, etc.)
│   │           ├── navigation/    # NavHost, Routes, and Screen navigation
│   │           ├── notification/  # PlaybackService, MusicPlayerController, MediaSession
│   │           ├── screens/       # 22 Compose Screens (Home, Search, Library, Player, etc.)
│   │           ├── theme/         # Color, Typography, SpotuiTheme
│   │           └── viewmodel/     # ViewModels for each major screen
│   └── src/main/res/              # Drawables, layouts, automotive XMLs, themes
├── spotify/                       # Pure Kotlin Spotify Pathfinder GraphQL & REST Client
│   └── src/main/kotlin/com/metrolist/spotify/
│       ├── Spotify.kt             # GraphQL query dispatcher with query hashes
│       ├── SpotifyAuth.kt         # Nuance TOTP token provider
│       ├── SpotifyCanvas.kt       # Canvas video link scraper
│       └── models/                # Serialization DTOs for Spotify data
├── innertube/                     # YouTube & InnerTube streaming engine
│   └── src/main/kotlin/com/metrolist/innertube/
│       ├── InnerTube.kt           # InnerTube request handler
│       ├── YouTube.kt             # High-level YouTube music query client
│       └── pages/                 # Extractor helper pages (Search, Stream, NewPipe)
└── docs/                          # Architecture guides & roadmap artifacts
```

