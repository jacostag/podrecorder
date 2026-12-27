# Third-Party Licenses

PodRecorder is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**. See [LICENSE](LICENSE) for the full text.

The following open-source libraries, native components, and optional models are used by PodRecorder.

## Bundled Native Libraries

| Library | Purpose | License | Source |
| :--- | :--- | :--- | :--- |
| **FLAME** (Android MP3 encoder) | Fast LAME-based MP3 encoding | `LGPL-2.0` (`app/src/main/cpp/third_party/flame/COPYING`) | Bundled C source |
| **libebur128** | EBU R 128 loudness measurement (LUFS) | `MIT` (`app/src/main/cpp/third_party/libebur128/COPYING`) | https://github.com/jiixyj/libebur128 |
| **sherpa-onnx** (static-link ORT AAR `v2.0.4`) | On-device Whisper speech-to-text | `Apache-2.0` | https://github.com/k2-fsa/sherpa-onnx |
| **ONNX Runtime Android** (`1.20.0`) | On-device neural inference | `MIT` | https://github.com/microsoft/onnxruntime |

## Bundled Model

| Model | Purpose | License | Source |
| :--- | :--- | :--- | :--- |
| **Silero VAD** (`silero_vad.onnx`) | Voice activity detection / silence trimming | `MIT` | https://github.com/snakers4/silero-vad |

## Optional On-Device Models (Downloaded by User)

These models are **not** bundled in the APK or repository. You can download them from **Settings → AI & Models** if you want them.

| Model | Purpose | License | Source |
| :--- | :--- | :--- | :--- |
| **DeepFilterNet3** | AI speech noise reduction | `Apache-2.0` / `MIT` | https://github.com/Rikorose/DeepFilterNet |
| **OpenAI Whisper** (`sherpa-onnx` int8 presets) | Offline transcription (English / multilingual) | `MIT` (model weights) / `Apache-2.0` (runtime) | https://github.com/openai/whisper |
| **Gemini Nano (Google AICore / ML Kit GenAI)** | Optional on-device title & transcript cleanup | Google ML Kit / AICore Terms of Service | https://developers.google.com/ml-kit/genai |

## Android & Kotlin Libraries

| Library | License |
| :--- | :--- |
| AndroidX Core, Lifecycle, Activity Compose, Room, DataStore, WorkManager | `Apache-2.0` |
| Jetpack Compose (UI, Material 3, Foundation) | `Apache-2.0` |
| Wear OS Compose (`material`, `foundation`), `wear-ongoing`, `wear-tiles`, `protolayout` | `Apache-2.0` |
| Kotlin Coroutines & Kotlinx Serialization | `Apache-2.0` |
| OkHttp (`4.12.0`) | `Apache-2.0` |
| Apache Commons Compress (`1.27.1`) | `Apache-2.0` |
| Google Play Services Wearable (`19.0.0`) | Android Software Development Kit License / Google Play Services Terms |
| JUnit (`4.13.2`, tests only) | `EPL-1.0` |
