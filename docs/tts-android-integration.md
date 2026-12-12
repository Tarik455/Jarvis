# ULTRON Android TTS integration

## Target behavior

- One native speech runtime serves chat replies, notification summaries, and wake-word replies.
- The selected profile is persisted and applies to every speech entry point.
- Male profile: Yazgı TTS, built-in `male-02`.
- Current scope: Yazgı TTS `male-02` only. FreyaTTS/Leyla is explicitly deferred until the user requests it.
- Yazgı must run locally on Android after its model pack is installed. No cloud TTS and no Pocket TTS.
- Keep Android system Turkish TTS only as an explicitly labelled temporary fallback until a model pack is installed.

## Model-specific export requirements

### FreyaTTS-small (Leyla) — deferred

Do not install, export, test, or integrate Freya unless the user explicitly asks to resume it.



The released model is a 183.2M parameter character-conditioned flow-matching DiT. It predicts 64-channel latent audio at 25 Hz and requires 32 Euler integration steps. Its duration head determines the latent frame count. The resulting latents must be decoded by the frozen VoxCPM2 AudioVAE to 48 kHz audio.

Android package therefore needs:
1. Character vocabulary and Turkish text normalization.
2. Exported DiT, including the duration head.
3. Exported AudioVAE decoder (encoder is not needed for synthesis).
4. A native inference loop that performs the 32 flow steps and passes latents to the decoder.
5. Canonical Leyla seed handling and clause splitting.

Exporting only `FreyaDiT` is insufficient: without the AudioVAE decoder there is no waveform output.

### Yazgı TTS (male-02)

Yazgı uses an autoregressive talker to predict the first codec code per frame and a separate code predictor to fill the remaining 15 codes. A codec decoder turns the 16-code frames into 24 kHz audio. The built-in voice depends on its reference/speaker conditioning path.

Android package therefore needs:
1. Turkish text frontend and the exact built-in `male-02` conditioning data.
2. Exported talker with a correct incremental KV-cache path.
3. Exported code predictor and sampling logic.
4. Exported codec decoder (the codec encoder is not needed for built-in voice synthesis).
5. Sentence splitting and streaming audio playback at 24 kHz.

Exporting only the talker is insufficient: the predictor and codec decoder are also required.

## Android runtime integration

- Use a single native runtime API: set profile, speak, stop, and query installed model packs.
- Use ONNX Runtime Android only after each exported graph passes numerical parity checks against the upstream Python implementation.
- Keep model files out of the APK; install packs into app-private storage and verify checksums before activation.
- Do not expose a selectable profile as working until its complete pack is installed and a local smoke test succeeds.
- Keep the existing Android TTS fallback clearly labelled while model packs are unavailable.

## Validation gates

1. Export every required Yazgı graph on the upstream model code and weights.
2. Compare exported outputs against Python reference outputs for fixed Turkish test sentences.
3. Verify output duration, sample rate, no empty/NaN audio, and intelligibility.
4. Run on a real mid-range Android device, measuring peak memory, latency, and thermal behavior.
5. Only then enable the profile in settings and route chat, notifications, and wake replies through it.

## Current repository state

The app currently routes chat, notification, and wake replies through `UltronSpeechRuntime`, which uses Android `TextToSpeech`. No Yazgı ONNX graphs are present yet. Freya work is paused by user request. This document records the complete model components required before claiming either voice is integrated.
