# ULTRON uyandırma kelimesi — Android

## Hedef davranış
Kullanıcı uygulama içinden açıkça etkinleştirip mikrofon izni verdiğinde, Android üzerinde görünür bir mikrofon ön plan servisi ULTRON uyandırma kelimesini cihaz üzerinde algılar. Kelime algılandığında servis uygulamaya bir olay gönderir; uygulama sesli komut oturumunu başlatır. Ham mikrofon sesi kaydedilmez veya sunucuya aktarılmaz; yalnızca kısa ses kareleri cihazda anahtar-kelime motoru tarafından işlenir.

## Teknik tercih
- Uyandırma kelimesi motoru: Picovoice Porcupine React Native / Android SDK.
- Özel kelime: `Ultron` için Android `.ppn` keyword dosyası gerekir.
- SDK başlatma kimlik doğrulaması için Picovoice AccessKey ister.
- Android arka plan çalışması için yalnızca React Native ekranındaki mikrofon döngüsü yeterli değildir. Android native foreground service, kalıcı bildirim, `RECORD_AUDIO`, Android sürümüne uygun foreground-service microphone türü ve yaşam döngüsü yönetimi gerekir.
- Servis kullanıcı tarafından uygulama içinden başlatılmalı ve bildirimden durdurulabilmelidir. Force-stop, bazı pil tasarrufu üretici ayarları ve yeniden başlatma sonrasında Android kısıtları nedeniyle kesintisiz çalışma garanti edilemez.
- iOS'ta genel amaçlı, sürekli arka plan mikrofon dinleme bu tasarımın kapsamı dışındadır.

## Kullanıcıdan gerekenler
1. Picovoice Console hesabında AccessKey oluştur.
2. Console'da `Ultron` özel uyandırma kelimesi modelini oluşturup Android `.ppn` dosyasını indir.
3. AccessKey'i GitHub repository **Settings → Secrets and variables → Actions → New repository secret** bölümünde `PICOVOICE_ACCESS_KEY` adıyla sakla. Değeri sohbet mesajına, kaynak koda veya herkese açık dosyaya yazma.
4. Android keyword dosyasını özel olarak repo'ya eklemek yerine, derleme sırasında güvenli bir Actions secret/artifact yöntemiyle sağlamak tercih edilir. Dosya herkese açık depoya eklenecekse lisans ve dağıtım şartlarını önce kontrol et.

## Doğrulama
Bu dosya mimari gereksinimleri belgeliyor; çalışan Android foreground service, Porcupine bağlantısı, özel `.ppn` modeli ve gerçek cihaz testi henüz tamamlanmış değildir. Bunlar tamamlanmadan APK, arka planda "Ultron" kelimesini duyabiliyor diye sunulmayacaktır.
