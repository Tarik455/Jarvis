# ULTRON MOBILE

Android-first personal assistant built with Expo, React Native and TypeScript.

## Current foundation
- Turkish-first assistant UI, local conversation history and Android integrations.
- On-device Gemma 4 E2B integration through LiteRT-LM.
- Android speech recognition with Turkish language preference and offline preference where supported.
- Shared native speech entry point for chat, notifications and wake-word responses.
- Red/black ULTRON interface, calendar, notification permissions and app shortcuts.

## Voice engine status

The intended local voices are FreyaTTS-small (female profile, shown as Leyla) and Yazgı TTS `male-02`. The app currently does **not** contain either model's Android-ready inference package. The profile setting is only a saved preference; speech output still uses Android's built-in TextToSpeech fallback.

Freya requires both its flow-matching DiT and the AudioVAE2 decoder. Yazgı requires its autoregressive talker, code predictor and codec decoder. A real Android integration must export and validate the complete inference chain, package the model assets, and pass on-device playback tests. No Pocket TTS implementation is retained.

The model integration notes are in [docs/tts-android-integration.md](docs/tts-android-integration.md). The current CPU preflight workflow verifies upstream reference inference and inspects model modules; it does not yet export Android model packs.

## Run
1. Install Node.js LTS and Android Studio on a development computer.
2. `npm install`
3. `npx expo start`
4. For native modules, create a development build with `npx expo run:android`.

## Android capabilities and limits
- Android grants access through public intents, user-approved permissions and supported APIs.
- SMS and call actions open the system composer/dialer; they do not send messages or place calls without user action.
- The app cannot silently read private messages or control arbitrary third-party app screens.
- Background microphone and notification features require Android permissions and device-specific testing.

## Validation and APK
The Android source-validation workflow checks TypeScript and generates/verifies the native Android project without building an APK. The standalone release APK workflow is separate and must be run only after the voice-model integration is ready.
