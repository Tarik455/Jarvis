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


## İnternet araştırması ve ULTRON kişiliği
Bu sürüm, Türkçe ve İngilizce Wikipedia açık API'lerinde arama yapar ve bulunan maddeleri kaynak bağlantılarıyla gösterir. Bu, genel amaçlı web araması değildir. Daha geniş arama için API anahtarını uygulamaya gömmeyen bir sunucu katmanı gereklidir. ULTRON'un kişilik yönergeleri `src/config/personality.ts` içindedir; gerçek model bağlantısı tamamlandığında modele aktarılacaktır.

Android arka plan ve ekran erişimi sınırları için `docs/ANDROID_BACKGROUND_AND_SCREEN_ACCESS.md` dosyasına bakın.
\n\n### Genel web araması\nSohbet ekranı önce DuckDuckGo'nun herkese açık HTML sonuçlarını arar; bu uç nokta kısıtlanırsa Wikipedia API'sine düşer. Kaynak bağlantıları uygulamada listelenir. Bu anahtarsız ilk katmandır; HTML uç noktası zaman zaman istekleri engelleyebilir. Üretim kalitesinde kararlı arama için sunucu tarafı arama sağlayıcısı önerilir.

## Ekran güvenli alanları ve uygulama bağlantıları
- Android durum/gezinme çubuklarının kapattığı alanları önlemek için `react-native-safe-area-context` kullanılır.
- YouTube ve Instagram HTTPS bağlantıları Android'in varsayılan uygulama ilişkilendirmesi üzerinden açılır; başarısız olursa tarayıcı alternatifi sunulur.
- Bağlantılar sekmesinde uygulama kısayolları, takvim ve bildirim izinleri bulunur.
- Sohbet sekmesinde internet araştırması açılıp kapatılabilir. Çevrimdışı modda yerel LLM'in henüz kurulmadığı açıkça belirtilir.
- Notlar ve sohbet geçmişi cihazdaki SQLite veritabanında tutulur.
