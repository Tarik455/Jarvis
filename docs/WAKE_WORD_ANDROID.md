# ULTRON uyandırma kelimesi — Android

## Hedef davranış
Kullanıcı uygulama içinden açıkça etkinleştirip mikrofon izni verdiğinde, Android üzerinde görünür bir mikrofon ön plan servisi uyandırma kelimesini cihaz üzerinde algılar. Algılama gerçekleştiğinde servis uygulamaya olay gönderir ve sesli komut oturumu başlar. Gizli dinleme yapılmaz; kullanıcıya kalıcı bildirim ve durdurma kontrolü gösterilir.

## Bireysel geliştiriciye uygun motor
Picovoice/Porcupine bu proje için zorunlu değildir. Bireysel proje ve şirket e-postası gerektirmeyen açık kaynaklı alternatif olarak sherpa-onnx değerlendirilecektir:
- Android üzerinde yerel keyword spotting desteği vardır.
- Açık kelime dağarcıklı KWS ile keyword listesi model yeniden eğitilmeden değiştirilebilir.
- Ancak resmî hazır KWS modelleri listesinde şu anda İngilizce ve Çince modeller bulunuyor; hazır Türkçe KWS modeli doğrulanmış değildir.
- Bu nedenle yalnızca kelime listesini "Ultron" yapmak Türkçe algılamayı garanti etmez. Türkçe akustik model uyumluluğu ayrıca doğrulanmalı; gerekirse Türkçe veriyle model eğitimi/uyarlaması yapılmalıdır.
- Model ve kod lisansları ayrı ayrı incelenmelidir.

Kaynaklar:
- https://k2-fsa.github.io/sherpa/onnx/kws/index.html
- https://k2-fsa.github.io/sherpa/onnx/kws/apk.html

## Android servis gereksinimleri
- Native Android foreground service; görünür ve kalıcı bildirim.
- Uyandırma algılanınca kalıcı bildirim "Uyandı" durumuna geçer; bildirime dokunmak ULTRON'u doğrudan sohbet sekmesinde açar. Android, uygulamanın arka plandayken kendi kendine ekran açmasını güvenlik nedeniyle engelleyebilir.
- RECORD_AUDIO ve Android sürümüne uygun microphone foreground-service izinleri.
- Kullanıcı uygulama içinden başlatır; bildirimden veya uygulamadan durdurabilir.
- Force-stop, pil tasarrufu üretici ayarları ve yeniden başlatma sonrasında Android kısıtları nedeniyle kesintisiz çalışma garanti edilemez.
- Uygulama başka ekrandayken/ekran kapalıyken davranış gerçek cihazda test edilmelidir.
- iOS'ta genel amaçlı kesintisiz arka plan mikrofon dinleme desteklenmez.

## Durum
Vosk tabanlı Android foreground service ve Türkçe model entegrasyonu kodda mevcut. Kalıcı bildirime sohbeti açan bir dokunma eylemi eklendi. Arka plan/ekran kapalı davranışı, Android sürümüne ve cihaz üreticisinin pil yönetimine göre gerçek cihazda doğrulanmalıdır.
