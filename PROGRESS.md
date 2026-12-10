# ULTRON MOBILE progress

## Implemented in this foundation
- [x] Expo / React Native / TypeScript project skeleton
- [x] Dark red metallic mobile UI
- [x] Face / energy-core view toggle
- [x] SQLite chat history
- [x] Turkish text-to-speech output (system TTS)
- [x] YouTube / Instagram app-link opening
- [x] Dialer and SMS composer handoff
- [x] Calendar permission and user-triggered sample event
- [x] Notification permission request
- [x] Security boundary documentation

## Not yet implemented / needs device testing
- [ ] Real local LLM inference (llama.rn + downloadable GGUF models)
- [ ] Turkish offline speech recognition (Whisper)
- [ ] Fully offline Turkish neural TTS (Piper / Sherpa-ONNX)
- [ ] Reminder scheduling and notification delivery tests
- [ ] Calendar event selection/edit/delete UI
- [ ] Android native app discovery and robust deep links
- [ ] Device capability benchmark and model recommendation
- [ ] EAS Android APK build and physical-device QA
- [ ] Automated tests and accessibility pass

- [x] İlk internet araştırma katmanı: Wikipedia açık API araması ve kaynak bağlantıları.
- [x] ULTRON kişilik profili ve güvenli araç kullanım yönergeleri.
- [x] Android arka plan/ekran erişimi için izin ve mimari sınırları belgelendi.
- [x] Anahtar gerektirmeyen genel web arama katmanı (DuckDuckGo HTML) ve Wikipedia yedeği; sağlayıcı kısıtlamaları olabilir.\n- [ ] Güvenilir ve kararlı arama sağlayıcısı için güvenli sunucu proxy'si.
- [ ] Kullanıcı başlatmalı Android foreground ses servisi (native geliştirme gerekli).
- [ ] Android MediaProjection ile açık onaylı ekran analizi (native geliştirme gerekli).


## Sonraki arayüz iyileştirmesi
- [x] Android durum ve gezinme çubukları için safe-area yerleşimi eklendi.
- [x] Ana ekrana Ultron yüzü / enerji çekirdeği arasında geçiş korundu.
- [x] Uygulama kısayolları ve izin yönetimi için ayrı Bağlantılar sekmesi eklendi.
- [x] YouTube / Instagram bağlantıları HTTPS uygulama bağlantısı ve hata geri bildirimiyle yenilendi.
- [x] Sohbet için internet araştırması aç/kapat kontrolü eklendi; çevrimdışı LLM'in henüz bulunmadığı açıkça gösteriliyor.
- [x] SQLite hafızasına kullanıcı notları ekleme/silme ve tüm hafızayı temizleme eklendi.
- [ ] Yeni Android Release APK fiziksel cihazda test edilecek.
- [ ] Yerel LLM, Whisper ve Piper/Sherpa native entegrasyonları ayrı geliştirme aşamalarında tamamlanacak.


## Yerel yapay zekâ ve ayar kalıcılığı (10 Aralık 2026)
- [x] Araştırma modu, seslendirme tercihi ve ana ekran görünümünü AsyncStorage ile kalıcı kaydetme.
- [x] Açılışta kaydedilmiş tercihleri geri yükleme.
- [x] llama.rn native bağımlılığını ve Expo config plugin'ini ekleme (New Architecture açık).
- [x] Qwen 3.5 0.8B Q4_K_M model indirme/yönetim akışı (yaklaşık 542 MB).
- [x] Modeli cihazda belleğe yükleme ve sohbet mesajlarını yerel llama.cpp motoruna gönderme.
- [x] Token akışını sohbet arayüzünde gösterme; yerel modeli bellekten çıkarma ve dosyayı silme.
- [ ] GitHub Actions bağımlılık ve Android native APK derlemesini doğrulama.
- [ ] Modelin gerçek telefonda yüklenmesi ve Türkçe yanıt kalitesini fiziksel cihazda test etme.
- [ ] Dosya SHA-256 doğrulamasını uygulama içine ekleme.
- [ ] Model indirme kaldığı yerden devam ettirme desteği.
- [ ] Whisper çevrimdışı ses tanıma ve Piper/Sherpa yerel seslendirme.




## Uyandırma kelimesi / arka plan dinleme
- [x] Şirket e-postası gerektirmeyen açık kaynak sherpa-onnx alternatifi belgelendi.
- [x] Hazır KWS modellerinin dil kısıtı (İngilizce/Çince; Türkçe hazır model doğrulanmadı) kaydedildi.
- [ ] Türkçe "Ultron" algılaması için uygun akustik modeli doğrula veya eğitim/uyarlama yap.
- [ ] Android native foreground microphone service ve kalıcı bildirim ekle.
- [ ] Algılama olayını sohbet/sesli komut oturumuna bağla.
- [ ] Başlat/durdur, izin reddi, bildirimden durdurma ve pil kısıtlarını test et.
- [ ] Fiziksel Android cihazda ekran kapalı ve başka uygulama açıkken test et.
- [ ] Bu kontrollerden sonra standalone APK üret.
