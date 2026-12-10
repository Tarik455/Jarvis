# ULTRON MOBILE

Android-first personal assistant built with Expo + React Native + TypeScript.

## Current foundation
- Dark metallic / red ULTRON-inspired interface (original artwork only).
- Turkish-first assistant UI and speech output.
- Local SQLite conversation history.
- Android-safe shortcuts: dialer, SMS composer, YouTube and Instagram.
- Calendar permission and event creation flow.
- Notification permission foundation.
- Clear separation for future local LLM (llama.rn), Whisper STT and offline TTS adapters.

## Run
1. Install Node.js LTS and Android Studio on a development computer.
2. `npm install`
3. `npx expo start`
4. For native modules, create a development build with `npx expo run:android`.

The app cannot silently read private messages or control arbitrary third-party app screens. Android grants access only through public intents, user-approved permissions and supported APIs. SMS and call actions open the system composer/dialer; they do not send or place calls without user action.

## Status
This is the first tracked application foundation, not a finished APK. Local LLM runtime, robust offline speech recognition, background voice activation and device-specific native integration require follow-up implementation and real-device testing.
