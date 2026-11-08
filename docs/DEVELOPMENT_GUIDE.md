# Spotui Development & Testing Guide

This guide describes how to develop, build, and test Spotui purely using **VS Code**, the **command line**, and a **real Android device connected via ADB**. Android Studio is not required.

---

## 1. Environment & Path Configuration

The environment is already configured on this system:

- **Android SDK Path**: `I:\AndroidSDK`
- **ADB Executable**: `I:\AndroidSDK\platform-tools\adb.exe`
- **Java / JDK**: `I:\Program Files\Android\jbr` (Java 21 / JBR) or system Java 17
- **Gradle Wrapper**: Gradle 8.6 configured via `gradlew.bat`
- **SDK Configuration**: `local.properties` contains:
  ```properties
  sdk.dir=I\:\\AndroidSDK
  ```

---

## 2. Real Phone Setup via ADB

### A. USB Debugging
1. On your Android phone, go to **Settings > About Phone** and tap **Build Number** 7 times to enable **Developer Options**.
2. Open **Developer Options** and turn on **USB Debugging** (and "Install via USB" if on Xiaomi/MIUI/ColorOS).
3. Connect phone to PC with a USB cable.
4. On phone screen, tap **Allow USB debugging** (check "Always allow from this computer").
5. Verify connection in terminal:
   ```powershell
   & "I:\AndroidSDK\platform-tools\adb.exe" devices -l
   ```
   Your phone should appear with status `device` (not `unauthorized` or `offline`).

### B. Wireless ADB (Wi-Fi)
If using Android 11+:
1. Connect phone and PC to the same Wi-Fi network.
2. In **Developer Options**, enable **Wireless Debugging**.
3. Tap **Pair device with pairing code**, note the IP, port, and 6-digit code.
4. Run:
   ```powershell
   & "I:\AndroidSDK\platform-tools\adb.exe" pair <IP>:<PORT> <CODE>
   & "I:\AndroidSDK\platform-tools\adb.exe" connect <IP>:<DEVICE_PORT>
   ```

---

## 3. Build & Run Commands

All commands are executed from the project root (`I:\Contributions\Spotui`):

### 1. Build Debug APK
```powershell
.\gradlew.bat :app:assembleDebug
```
Output APK location:
`app\build\outputs\apk\debug\app-debug.apk`

### 2. Install on Connected Phone
```powershell
& "I:\AndroidSDK\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
```
Or build and install in one step:
```powershell
.\gradlew.bat :app:installDebug
```

### 3. Launch the App
```powershell
& "I:\AndroidSDK\platform-tools\adb.exe" shell am start -n com.music.spotui/.MainActivity
```

### 4. Build Release APK
```powershell
.\gradlew.bat :app:assembleRelease
```

---

## 4. Live Debugging & Logcat

Spotui emits structured log tags for its core components. Monitor them in real time:

| Component | Log Tag | What It Tracks |
| :--- | :--- | :--- |
| **Spotify GraphQL / REST** | `SpotifyREST` | Pathfinder queries, endpoints, response codes, token refresh |
| **Spotify Canvas Video** | `SpotifyCanvas` | MP4 video resolution for player background |
| **Audio Engine** | `SongPlayer` | Stream selection cascade, quality selection, ExoPlayer state |
| **Lossless Resolver** | `LosslessSource` | Tidal / Amazon SpotiFLAC proxy status and hits |
| **Soulseek P2P** | `SoulseekClient` | P2P handshake, search queries, download speeds |
| **YouTube InnerTube** | `YTPlayerUtils` / `InnerTube` | Fallback stream resolution, cipher deobfuscation, PoToken |

### Logcat Filter Command
```powershell
& "I:\AndroidSDK\platform-tools\adb.exe" logcat -s SpotifyREST:D SpotifyCanvas:D SongPlayer:D LosslessSource:D SoulseekClient:D
```

To view crashes or fatal exceptions:
```powershell
& "I:\AndroidSDK\platform-tools\adb.exe" logcat *:E
```

---

## 5. Running Tests

### Unit Tests
Run unit tests for all modules (`:app`, `:spotify`, `:innertube`):
```powershell
.\gradlew.bat test
```
Or specifically for the Spotify client:
```powershell
.\gradlew.bat :spotify:test
```

