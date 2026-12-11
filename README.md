# ULTRON MOBILE

Android-first personal assistant built with Expo + React Native + TypeScript.

## Current foundation
- Dark metallic / red ULTRON-inspired interface (original artwork only).
- Turkish-first assistant UI and speech output.
- Local SQLite conversation history.
- Android-safe shortcuts: dialer, SMS composer, YouTube and Instagram.
- Calendar permission and event creation flow.
- Notification permission foundation.
- On-device Gemma 4 E2B integration in progress through Google's LiteRT-LM Android runtime.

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


## Yerel yapay zekâ ve kalıcı ayarlar
- Yerel model hedefi: Gemma 4 E2B Instruction-Tuned, LiteRT-LM Android runtime.
- Model dosyası: yaklaşık 2.59 GB; ilk kullanımda Hugging Face LiteRT Community deposundan uygulamanın özel depolama alanına indirilir.
- Model kaynağı: https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm
- Android yerel köprüsü GPU arka ucunu dener; uyumsuz sürücü durumunda yeterli boş bellek varsa CPU'ya döner.
- İndirilen dosya resmi SHA-256 özetiyle doğrulanır. Doğrulama başarılı olduktan sonra eski Qwen GGUF dosyaları depolama alanından temizlenir.
- Model dosyası APK içine eklenmez; kullanıcı Ayarlar > Yerel Yapay Zekâ bölümünden indirir.
- Bu entegrasyon dalında kaynak kod geçişi hazırlanmıştır; Android derlemesi ve gerçek cihaz testi henüz yapılmamıştır. Gemma E2B'nin çalışma hızı ve bellek ihtiyacı cihaza göre değişir.

## Android "Ultron" uyandırma kelimesi
Bireysel geliştiriciye uygun açık kaynak sherpa-onnx seçeneği ve önemli Türkçe model kısıtı [docs/WAKE_WORD_ANDROID.md](docs/WAKE_WORD_ANDROID.md) dosyasında belgelenmiştir. Türkçe algılama modeli ve Android foreground service doğrulanmadan özellik hazır olarak işaretlenmeyecektir.


## Gemma E2B notification summaries

The Android notification listener calls the same process-wide LiteRT-LM Gemma 4 E2B runtime used by chat. Allowed notifications are summarized locally and spoken by the shared native Pocket TTS Turkish male_1 engine as soon as inference completes, including while the app UI is in the background. The listener does not create a second Gemma model instance. Notification access, selected-chat filters, lock-screen privacy checks, and sensitive-code suppression remain in place. If Gemma is unavailable, ULTRON speaks a brief generic failure notice rather than reading the raw notification.

 
## ULTRON persona and voice-engine status

Chat and notification summaries share the same original ULTRON personality rules: restrained confidence, dry humor and occasional harmless teasing. The assistant must drop sarcasm for sensitive or serious situations and must not demean the user.

The target voice is the community Pocket TTS Turkish `male_1` model (calm, deep narrator style). ULTRON now contains a native Android JNI integration for the PocketTTS.cpp ONNX runtime. Chat replies, notification summaries and wake-word replies share one process-wide native engine. The engine streams 24 kHz float PCM directly to Android `AudioTrack`, where a continuous low-frequency/metallic DSP chain is applied before playback. A Turkish text-normalization layer handles common dates, times, percentages and Turkish-lira amounts.

The Android release workflow now prepares the verified ONNX Runtime native library, exports the Turkish model with the `male_1` reference voice into an FP32 ONNX model pack, and bundles that pack as an app asset. The model weights are not committed to the source repository. The export, native compilation and real-device playback have **not yet been run or verified**; this branch therefore contains the integration source and reproducible preparation path, not a tested APK. No remote speech service is used.
