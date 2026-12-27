# ReVocal — Android vocal remover

**English** | [Русский](README_RU.md)

![CI](https://github.com/freetushkan/ReVocal/actions/workflows/ci.yml/badge.svg)
![Release](https://github.com/freetushkan/ReVocal/actions/workflows/release.yml/badge.svg)

Suppress the stereo center channel where vocals typically sit, or use AI separation to split music and vocals into two tracks with independent volume controls.
Adjust pitch, trim segments with A–B markers, and save or share your edited audio.

## Features

- 🎧 **Three modes**
  - **Original** — play the untouched audio.
  - **Suppression** — reduce centered stereo content in real time (L − R). This uses phase cancellation rather than vocal recognition, targeting the center channel where vocals usually sit.
  - **AI-split** — separate the audio into music and vocal stems with UVR-MDX-Net (Voc_FT). The synchronized stems have independent volume controls.
- 🎚 **Pitch and speed controls** — adjust pitch across a ±1-octave range and change playback speed from 0.75× to 1.25× without changing pitch.
- 🎤 **Smart vocal pitch** — preserves vocal character more naturally when shifting AI-separated vocals; enabled by default.
- 🧭 **Per-track playback state** — the selected mode, A–B loop range and last playback position are restored when you reopen each track.
- ✂️ **A–B range and trimming** — set the start and end of a section, loop that range during playback, and export only the selected part. Trimming works in Original mode too, no audio effect is required.
- 💾 **Save and share** — export the current audio with the selected pitch and playback range, or save/share an AI mix using the current music and vocal levels. Choose AAC/M4A, Opus/OGG (when the device supports encoding it), or uncompressed WAV, plus bitrate where applicable, sample rate and mono/stereo output.
- 🏷 **Audio tags** — optionally set artist, title, album, track number, year and genre. ReVocal tries to read existing tags and embeds your chosen values in exported files.
- 🗂 **AI result drafts** — create and name an empty result without starting processing; add selected A–B fragments when you're ready.
- 📚 **Private audio library** — imported files are copied into ReVocal's app-private storage; the original files are never modified. The library stores up to 200 tracks, can be sorted by date added or last opened, and supports renaming tracks in the player. Import size limit: 1 GiB per file.
- 📥 **Flexible import**
  - Pick files through Android's Storage Access Framework (SAF), including supported cloud-storage providers.
  - Share one or more audio files to ReVocal from other apps, including messaging apps.
  - Open audio files from file managers or supported direct HTTP(S) audio-file links.
  - Separate Settings switches control whether ReVocal accepts shared files and direct audio links.
- 🎨 **Appearance and language** — English and Russian interfaces, system/light/dark themes, and selectable accent colors including the Android system accent.
- 🔄 **App updates** — optionally check GitHub releases at startup or check manually. Review the release before downloading, see download progress, and retry installation from the retained APK if needed.
- 🧰 **Diagnostics and notices** — view, copy, or export diagnostic logs. App messages use localized, dismissible in-app notices.

## AI processing and limitations

AI separation supports 64-bit ARM (arm64-v8a) and 32-bit ARM with NEON (armeabi-v7a) on Android 8.1 (API 27) or later. The app itself supports Android 8.0 (API 26) and later.

The first AI run downloads a model of about 66.8 MB. It is kept in app storage and checked against its expected size and SHA-256 digest. AI processing runs locally through Sherpa-ONNX and UVR-MDX-Net; audio is not uploaded to a server. Processing can use substantial CPU and battery, and long tracks may take several minutes.

AI separation is available on devices marketed with at least 6 GB of RAM. To account for hardware-reserved memory, ReVocal checks for at least 5.4 billion bytes of total RAM reported by Android. This is a total-device-memory check, not a requirement for 6 GB of free RAM; the worker-thread count is further adjusted according to currently available memory.

AI processing starts only after you explicitly request it: press **Start** for a new run or **Add fragment** to extend an existing result. Several tracks can be added to a sequential queue; queue status and progress remain visible in the library while you navigate between app screens. The ETA accounts for model inference, per-chunk encoding, and final stem assembly. The queue is tied to the running app process: it is not a persistent Android background job and is not restored after the process is killed.

A partially completed AI result can be previewed while processing continues. An empty AI draft can be renamed before processing starts; it remains in the current player session only and is discarded if you leave the player before adding the first A–B fragment. Switching playback modes preserves the user's Play/pause choice and keeps the playback position when the requested section is available.

The model separates music and vocals into two synchronized M4A stems. Their levels can be adjusted independently, and saved results can be reopened without running separation again. Seeking and pitch are synchronized across both stems, with periodic drift correction. Processing settings include a five-step overlap control; it changes how app windows are joined, not the model's internal window. Inference prefers NNAPI when available and falls back to CPU. On 32-bit ARM, the processing window defaults to 20 seconds and is capped at 30 seconds.

AI separation is generally more precise than simple phase cancellation, but it cannot guarantee a perfect result: residual vocals and artifacts depend on the source mix. It is an offline process, not a live effect.

**Suppression mode does not recognize vocals.** It reduces the centered part of the stereo mix, so centered bass, kick drums, keys, or other instruments may also become quieter. Mono files cannot use this mode.

## Build locally

Requirements: Android Studio Rabbit 3 (2026.2.3)+ or JDK 17+ with Android SDK, NDK 27.0.12077973, and CMake 3.22.1. The setup script builds one ABI per invocation. Build both supported native variants before assembling the APK.

~~~bash
./scripts/build_sherpa_android.sh arm64-v8a
./scripts/build_sherpa_android.sh armeabi-v7a
./gradlew assembleDebug
./gradlew assembleRelease
~~~

## Third-party runtime and model

ReVocal uses [Jaudiotagger](https://github.com/Kaned1as/jaudiotagger) to read and write audio metadata. Jaudiotagger is licensed under LGPL-2.1-or-later; see its [license file](https://github.com/Kaned1as/jaudiotagger/blob/master/license.txt).

The app uses Sherpa-ONNX (Apache-2.0). The UVR-MDX-NET-Voc_FT weights are downloaded directly from the official Sherpa-ONNX model release and are not bundled in the APK or source repository. Source, SHA-256, and model notes: [AI_MODEL_NOTICES.md](AI_MODEL_NOTICES.md).

## App license

MIT
