---
description: Audio capture, C++ DSP, FLAME, and ONNX processing invariants for PodRecorder
---

# Audio & DSP Guardrails

## Capture & Mic Routing
- Filter `AudioDeviceInfo` inputs to `INTERNAL`, `USB_OR_WIRED`, and `BLUETOOTH` only (hide `OTHER` virtual inputs such as telephony/submix).
- Label built-in mics from `device.address` + `MicrophoneInfo` and deduplicate colliding names; never rely on raw `productName` alone.
- Keep recording timer updates on an independent 100 ms coroutine ticker (never coupled only to `AudioRecord.read()`), reset timer/waveform on Stop, and scale `UNPROCESSED` waveforms logarithmically (`-60..0 dBFS`).
- Never run disk I/O, ONNX inference, or native encoding on the UI thread or inside the `AudioRecord` read loop.

## Mastering DSP & LUFS
- Never hard-clip with `std::clamp`. Use the 10 ms sliding-window lookahead true-peak limiter (`>= 25 ms` hold to prevent 80–150 Hz voice ripple, 4-tap inter-sample peak detection, `-2.0 dBTP` ceiling for MP3 headroom).
- Stage Pass 1 with `-6 dB` headroom; run dual-stage dynamics (RMS glue + fast plosive tamer) *after* LUFS pre-leveling and *before* the limiter; always enforce peak-safe gain limits when LUFS normalization is enabled.
- Re-run the host C++ DSP test (`dsp_core_host_test.cpp`, verifying 95 Hz sine purity `crest ≈ 1.4142` and `+10 dB` burst smoothness) after any `dsp_core.h` change.

## Native FLAME & ONNX Models
- Size FLAME's MP3 output/flush buffer `>= 128 KB` to drain its 48–64 frame lookahead completely; do not define `TAKEHIRO_IEEE754_HACK`; unpack 24-bit PCM using UB-free `uint32_t` bitmask sign extension.
- Always inspect real `.onnx` tensor shapes before writing inference code (e.g., Silero VAD v5 `sr` is scalar `[]`; DeepFilterNet3 uses 3 graphs `enc`/`erb_dec`/`df_dec` with `wnorm = 1/960`, `sqrt(unitState)`, `conv_lookahead = 2`, full overlapping trailing STFT frame, and chunk-seam crossfading).
- Run Silero VAD globally across the file (persistent LSTM state, `minSilenceMs` pause bridging, edge-only fades at actual cut points) rather than trimming isolated 1-second chunks.
