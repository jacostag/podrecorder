# Changelog

## [v1.1.0] - 2026-12-28

- **Fixed Castopod uploads:** Uploads now send the required Castopod fields (`audio_file`, `slug`, `type`, `created_by`, `updated_by`, and a fallback `description` so empty descriptions no longer cause HTTP 500 errors).
- **Clearer upload errors:** When Castopod returns an error, the app now shows the server's actual error message instead of only the HTTP code.
- **Always upload as MP3:** Raw WAV recordings are automatically converted to MP3 before uploading (to both Castopod and KutPod) so servers don't reject WAV files.
- **Enhance warning in Upload dialog:** If you try to upload a recording that isn't enhanced in MP3 yet, the app warns you and offers a one-tap **Enhance now** (or **Use Enhanced**) button.
- **Server setup help popup:** Added a `?` button inside the **Add / Edit Server** dialog with clear setup examples using `https://example.com` tailored to Castopod and KutPod (including the Docker underscore env var tip for Castopod).

## [v1.0.0] - 2026-12-27

- First public release of PodRecorder for Android (`arm64-v8a`) and Wear OS.
- Offline-first 48 kHz / 24-bit recording, built-in DSP audio cleanup (high-pass filter, optional DeepFilterNet3 denoiser, Silero VAD silence trimming, de-esser, auto-leveler, expander/compressor, voice EQ, LUFS mastering), offline Whisper transcription, and optional Gemini Nano cleanup.
- Wear OS companion app with hybrid Wi-Fi → Bluetooth FLAC transfers, SHA-256 duplicate detection, Ongoing Activity indicator, notification Pause/Stop controls, and quick-launch Tile.
- Direct episode upload to Castopod and KutPod with mutually exclusive **Draft** / **Published** tags.
