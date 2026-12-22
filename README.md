# Hrcan — Kişisel Medya İndirici (Android)

Reklamsız, sunucusuz, tamamen cihaz içinde çalışan kişisel medya indirme uygulaması. **Samsung Galaxy S26 Ultra** ve **Samsung Galaxy Tab S8+ FE** (`arm64-v8a`) için özel olarak derlenmiştir.

## Özellikler
- **Tek Tıkla Maksimum Kalite:** Varsayılan olarak en yüksek görüntü ve ses kalitesini (MP4) indirir. İstenirse tek dokunuşla sadece ses (MP3) seçeneği mevcuttur.
- **Paylaş Menüsü (Share Sheet) Entegrasyonu:** Instagram, TikTok, YouTube, X veya tarayıcıdan *Paylaş → Hrcan ile İndir* seçildiğinde linki otomatik algılar ve indirir.
- **Çoklu Platform + Evrensel Web Desteği:** Instagram (Reels, Video, Fotoğraf, Çoklu Gönderi/Carousel, Hikaye/Story), TikTok (filigransız), YouTube, X (Twitter), Facebook, Reddit, Threads, Pinterest ve internetteki herhangi bir doğrudan görsel/video/ses bağlantısı veya web sayfası.
- **Uygulama İçi Instagram Girişi:** Hikaye (Story), çoklu gönderi ve takip edilen gizli hesaplar için dahili tarayıcıdan giriş desteği. Oturum çerezleri yalnızca cihazda saklanır.
- **Canlı Log Ekranı:** Tüm indirme, motor ve WebView adımlarını canlı olarak gösterir; tek tıkla kopyalanabilir.
- **Platforma Göre Galeri Gruplaması:**
  - Videolar: `Movies/Hrcan/<Platform>/`
  - Fotoğraflar: `Pictures/Hrcan/<Platform>/`
  - Sesler (MP3): `Music/Hrcan/<Platform>/`
- **Uygulama İçi Motor Güncelleme:** Ayarlar → *Motoru Güncelle* ile `yt-dlp` motoru yeni APK gerekmeden güncellenebilir.
- **Telefon + Tablet Uyumlu Arayüz:** Telefonda alt gezinme çubuğu, Tab S8+ FE gibi geniş ekranlarda yan gezinme çubuğu (NavigationRail) ile uyarlanır.

## Kurulum
1. Bu depodaki [`releases/Hrcan-v1.0.2-arm64-v8a.apk`](releases/Hrcan-v1.0.2-arm64-v8a.apk) dosyasını S26 Ultra veya Tab S8+ FE cihazına indir.
2. Dosyaya dokun ve Samsung'da *"Bilinmeyen uygulamaları yükle"* iznine onay vererek kur.
