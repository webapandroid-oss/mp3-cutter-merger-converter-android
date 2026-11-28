# MP3 Cutter, Merger & Converter

A precision Android audio editing studio built with **Kotlin**, **Jetpack Compose**, and **Material Design 3**, featuring live waveform editing and native **FFmpeg + LAME** / **MediaCodec** audio processing.

---

## ✨ Features

### 1. Audio Cutter & Trimmer
- Interactive **waveform timeline** with draggable start/end handles and fine-tuning controls.
- Preview the exact selected range before exporting.
- Apply **Fade In**, **Fade Out**, and **Volume Gain** adjustments.
- Frame-accurate MP3 trimming and export to **MP3**, **M4A (AAC)**, **WAV (PCM)**, or **OGG (Opus)**.

### 2. Audio Merger
- Pick and combine multiple audio tracks into a single file.
- Reorder tracks up/down, preview individual tracks, or remove items from the queue.
- Optional **crossfade** transition between tracks and configurable output format & bitrate.

### 3. Audio Splitter
Split any audio track into multiple segments using three flexible modes:
- **Equal Parts**: Divide audio evenly into 2–20 parts.
- **Fixed Interval**: Split automatically every 5–600 seconds.
- **Custom Markers**: Tap/place split points directly on the waveform canvas.

### 4. Audio Format Converter
- **Broad Input Support**: `MP3`, `M4A`, `AAC`, `WAV`, `OGG`, `OPUS`, `FLAC`, `WMA`, `AMR`, `WV`, `MP2`, `AC3`, `ALAC`, `AIFF`, `APE`, `TTA`, `3GP`, `WEBM`.
- **Target Formats**:
  - **MP3** with full **ABR** (16–320 kbps), **VBR** (`V0`–`V9`), and **CBR** (8–320 kbps) encoding modes plus custom sample rates (`8 kHz` – `48 kHz`).
  - **M4A (AAC)** (`128`–`320 kbps`)
  - **WAV (PCM)** (Uncompressed 16-bit lossless)
  - **OGG (Opus)** (Android 10 / API 29+)

### 5. Exports Library & Built-in Player
- Persistent **Mini-Player** banner across all tabs to play, pause, or stop previews and exported tracks.
- Manage all exported audio files from the **Exports** tab:
  - **Play** directly inside the app
  - **Share** via Android `FileProvider`
  - **Save Copy** anywhere on your device using Android's Storage Access Framework
  - **Delete** exported items cleanly

---

## 🛠️ Tech Stack & Architecture

- **Language**: Kotlin
- **UI**: Jetpack Compose, Material 3, Edge-to-Edge (`enableEdgeToEdge()`), adaptive layout (`NavigationBar` on phones, `NavigationRail` on screens `>= 600.dp`)
- **Architecture**: MVVM (`StudioViewModel` + `StateFlow` + `collectAsStateWithLifecycle`)
- **Navigation**: Jetpack Navigation Compose
- **Audio & Native Processing**:
  - **Native C++ / JNI (`app/src/main/cpp/`)**:
    - `libffmpeg.so` (**FFmpeg 6.1.2 + LAME 3.100**) for Cut, Merge, and Split operations
    - `libabrconverter.so` (**FFmpeg 6.1.0 + LAME 3.100**) for universal audio-to-MP3 ABR/VBR/CBR transcoding
    - Built with CMake & Android NDK for `arm64-v8a`, `armeabi-v7a`, and `x86_64` with 16 KB page-size alignment
  - **Kotlin & Android Media Fallback**:
    - `Mp3FrameEngine.kt` for frame-level MP3 operations
    - `AudioCodecEngine.kt` using `MediaExtractor`, `MediaCodec`, and `MediaMuxer` when native FFmpeg prebuilts are absent
- **Fonts**: Local bundled `.ttf` fonts (`Space Grotesk`, `Plus Jakarta Sans`, `JetBrains Mono`)

---

## 📱 App Specifications

| Property | Value |
| :--- | :--- |
| **Application ID** | `com.abdullah.mp3.cutter` |
| **Min SDK** | Android 7.0 (API 24) |
| **Target / Compile SDK** | API 36 |
| **JDK** | Java 17 (compileOptions Java 11) |
| **Build System** | Gradle Kotlin DSL (`9.3.1` in CI) + Version Catalog |

---

## 📂 Project Structure

```text
├── .github/workflows/
│   └── android-apk-build.yml       # Full CI pipeline (Kotlin, d8, FFmpeg/LAME NDK, AAPT2, apksigner)
├── app/
│   ├── build.gradle.kts            # App module config, signing, CMake & dependencies
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── cpp/                # Native C++ JNI bridge & CMakeLists.txt
│       │   │   ├── CMakeLists.txt
│       │   │   ├── ffmpeglib.cpp
│       │   │   └── ffmpeglib_converter.cpp
│       │   ├── kotlin/com/abdullah/mp3/cutter/
│       │   │   ├── MainActivity.kt
│       │   │   ├── audio/          # NativeAudioBridge, AudioCodecEngine, Mp3FrameEngine, AudioPreviewPlayer
│       │   │   ├── data/           # ExportsRepository
│       │   │   ├── model/          # AudioModels, format specs, split range helpers
│       │   │   └── ui/             # StudioViewModel, theme, reusable components & screens
│       │   └── res/                # Drawables, adaptive icons, fonts, strings, XML configs
│       └── test/                   # Unit tests & Robolectric tests
├── gradle/libs.versions.toml       # Centralized dependency catalog
└── settings.gradle.kts
```

---

## 🚀 Building the Project

### Prerequisites
- **JDK 17**
- **Android SDK** (API 36 platform & build-tools)
- *(Optional for native FFmpeg/LAME compilation)* **Android NDK**, **CMake 3.22.1**, **Ninja**, and prebuilt static libraries in `app/src/main/cpp/prebuilt/<abi>/`

### Local Build & Tests

```bash
# Build Debug APK
gradle :app:assembleDebug

# Run unit & Robolectric tests
gradle :app:testDebugUnitTest
```

> **Note:** If native FFmpeg static libraries are not present locally, `CMakeLists.txt` safely falls back to stub mode and the app automatically uses its Kotlin Frame Engine and Android `MediaCodec` pipeline.

---

## ⚙️ Automated CI/CD (GitHub Actions)

The repository includes `.github/workflows/android-apk-build.yml`, which runs automatically on every `push` or manual `workflow_dispatch`:

1. **Compile Kotlin & Resources**: Compiles `.kt` sources, `BuildConfig`, and merges resources.
2. **DEX Packaging**: Converts `.class` files and dependencies into Multidex `.dex` using `d8`.
3. **Native NDK Build**: Cross-compiles **LAME 3.100**, **FFmpeg 6.1.2**, and **FFmpeg 6.1.0** for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, then compiles `libffmpeg.so` and `libabrconverter.so`.
4. **Package, Align & Sign**: Links resources with `aapt2`, packages the APK, runs 16 KB `zipalign`, signs with `apksigner`, and uploads `app-release-signed.apk` as a workflow artifact (and publishes a GitHub Release when triggered manually or tagged via commit message).
