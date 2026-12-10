# Android arka planı ve ekran desteği

## Tasarım ilkeleri
- ULTRON normal uygulama olarak çalışırken Android'in yaşam döngüsüne uyar; işletim sistemi uygulamayı durdurabilir.
- Sürekli mikrofon kullanımı varsayılan değildir. İleride eklenirse Android foreground service, kalıcı bildirim, görünür mikrofon göstergesi, açık başlatma/durdurma ve pil yönetimi gerekir.
- Ekran yakalama Android MediaProjection ile yapılır. Her oturumda Android'in sistem onayı gerekir; uygulama gizli veya sürekli ekran kaydı yapmaz.
- AccessibilityService yalnızca kullanıcının açıkça etkinleştirdiği, erişilebilirlik amacıyla gerekli ve açıklanmış etkileşimlerde kullanılabilir. Gizli ekran/mesaj gözetimi için kullanılmaz.
- Kilit ekranı, arka plan başlatma ve pil optimizasyonları Android sürümüne ve üreticiye göre değişir.

## Aşamalar
1. İnternet araştırma adaptörü: şu an Wikipedia'nın herkese açık API'si, kaynak başlığı ve bağlantısı.
2. Genel web arama: sunucu tarafında bir arama sağlayıcısı; API anahtarı mobil pakete gömülmez.
3. Sesle erişim: kullanıcı kontrollü mikrofon oturumu ve Android foreground service için özel native modül.
4. Ekran analizi: MediaProjection izniyle başlatılan, kullanıcı durdurana kadar görünür oturum.
5. Cihaz işlemleri: izin kontrolü, allowlist ve hassas işlemlerde onay.

## Şu an uygulanmayanlar
Bu doküman mimari planı açıklar. Arka plan mikrofon servisi, MediaProjection ekran yakalama, genel web arama motoru ve gerçek yerel LLM henüz bu sürümde uygulanmış değildir.
