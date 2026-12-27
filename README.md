<h1><img src="docs/assets/icon.png" width="44" align="absmiddle" alt="PodRecorder icon" /> PodRecorder</h1>

A simple, offline-first podcast recorder for **Android phones** and **Wear OS watches**.

PodRecorder records clean, uncompressed audio directly on your device, cleans up noise and volume levels without sending your audio to the cloud, transcribes speech offline, and transfers recordings from your watch to your phone automatically over Wi-Fi (or Bluetooth when Wi-Fi isn't available).

> **Best-effort open source:** PodRecorder focuses on open-source, offline tools and optional on-device AI. Everything stays on your device unless you choose to share or upload it.

---

## Features

### Phone App (`arm64-v8a`)
- **Clean, distraction-free recorder:** Big record button, mic picker, live VU meter and timer only while recording, and hold-to-stop (so you never end a take by accident).
- **Audio cleanup built in:** High-pass filter, optional **DeepFilterNet3** noise reduction, **Silero VAD** silence trimming, optional **De-Esser**, **Auto-leveler (Voice Rider)**, dynamics (expander + compressor), voice EQ, and LUFS loudness mastering to `-16 LUFS` / `-2.0 dBTP`.
- **Offline transcription:** Download **Whisper** models (`sherpa-onnx` int8) directly in Settings to generate `.vtt`/`.srt` transcripts with no internet connection.
- **Optional Gemini Nano cleanup:** On supported devices (like Pixel with AICore), cleans punctuation/typos and drafts a title without summarizing away your words.
- **Organized Library:** Filter by `All`, `Enhanced`, `Transcribed`, `Draft`, `Published`, or `Watch`, toggle between Raw and Enhanced audio, adjust playback speed (`1x`–`2x`), import external audio, and delete everything tied to a recording in one tap.
- **Direct publishing:** Export or upload episodes straight to **Castopod** or **KutPod** (including title, description, and transcript, as a draft or published) right from the Library.

### Watch Companion (Wear OS)
- **One-tap capture:** Records at the highest uncompressed mono PCM quality your watch supports (`48 kHz / 24-bit` → `48 kHz / 16-bit` → `44.1 kHz / 16-bit`).
- **Fast return & stop:** Watch-face **Ongoing Activity** indicator jumps straight back into the app, notification **Pause / Resume / Stop** buttons work from the shade, and a **Tile** gives one-swipe access to Record.
- **Hybrid Wi-Fi → Bluetooth transfer:** Tries direct LAN Wi-Fi first for fast raw WAV transfer; falls back silently to lossless **FLAC** over Bluetooth (~45–55% smaller) with a progress bar and **Cancel** button.
- **Duplicate detection:** Phone computes a SHA-256 checksum of every imported recording so re-sent or renamed copies are flagged clearly on both watch and phone.

---

## Screenshots & Demos

### Phone

| Demo | Record | Recording |
| :---: | :---: | :---: |
| ![Phone demo](docs/assets/phone-demo.gif) | ![Phone idle record screen](docs/assets/phone-record.png) | ![Phone active recording](docs/assets/phone-recording.png) |

| Library | Settings |
| :---: | :---: |
| ![Phone library screen](docs/assets/phone-library.png) | ![Phone settings screen](docs/assets/phone-settings.png) |

### Watch (Wear OS)

| Demo | Record | Recordings |
| :---: | :---: | :---: |
| ![Watch demo](docs/assets/watch-demo.gif) | ![Watch record screen](docs/assets/watch-record.png) | ![Watch recordings list](docs/assets/watch-recordings.png) |

---

## Download & Install

Click to download the latest signed APKs directly:

- **[Download Phone APK (`podrecorder.apk`, arm64-v8a Android 10+)](https://github.com/jacostag/podrecorder/releases/latest/download/podrecorder.apk)**
- **[Download Watch APK (`podrecorder-wear.apk`, Wear OS 3+)](https://github.com/jacostag/podrecorder/releases/latest/download/podrecorder-wear.apk)**

Or browse all versions on **[GitHub Releases](https://github.com/jacostag/podrecorder/releases)**.

> **Tip:** Both APKs are signed with the same key so your watch can send recordings straight to your phone using Wear OS Data Layer.

### Recommended Recording Lengths
- **Watch:** 15–30 minutes per take (keeps battery usage and transfer times comfortable)
- **Phone:** 1–2 hours per take

---

## Building from Source

1. Install **Java 21**, **Android SDK** (compileSdk 36), **NDK `29.0.14206865`**, and **CMake `3.31.6`**.
2. Place `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` in `app/libs/` (downloaded from the `k2-fsa/sherpa-onnx` `v2.0.4` release).
3. Run:
   ```bash
   ./gradlew :app:assembleRelease :wear:assembleRelease
   ```
   Outputs are copied to:
   - `app/build/outputs/apk/release/podrecorder.apk` (`arm64-v8a`)
   - `wear/build/outputs/apk/release/podrecorder-wear.apk`

---

## Licenses

PodRecorder is free and open-source software licensed under the **[GNU General Public License v3.0 or later (`GPL-3.0-or-later`)](LICENSE)**.

It also uses third-party open-source libraries and optional downloadable models (including **FLAME** `LGPL-2.0`, **libebur128** `MIT`, **Silero VAD** `MIT`, **sherpa-onnx** `Apache-2.0`, **ONNX Runtime** `MIT`, **DeepFilterNet3** `Apache-2.0`/`MIT`, **Whisper** `MIT`, and AndroidX / Jetpack Compose / Wear OS libraries `Apache-2.0`).

See **[THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)** for the complete list.
