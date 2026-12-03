# Türkçe Dublaj: YouTube videolarını anlık Türkçeye çeviren uygulama

Telefonda ve Android TV'de (Philips dahil) çalışır.

## Ne yapar?
1. Bir YouTube linki girersiniz, arama yaparsınız ya da telefonda YouTube'dan **Paylaş → Türkçe Dublaj** dersiniz.
2. Uygulama videonun altyazısını çeker. Altyazı elle yazılmamışsa YouTube'un otomatik altyazısını kullanır.
3. Altyazıyı **Google ML Kit yapay zekâsıyla cihazın içinde** Türkçeye çevirir. Ücretsizdir, API anahtarı gerekmez. İlk kullanımda yaklaşık 30 MB'lık bir model bir kez iner.
4. Video oynarken her cümleyi **Türkçe seslendirir** ve ekranda **Türkçe altyazı** gösterir. Orijinal sesin seviyesini kaydırma çubuğuyla ayarlayabilirsiniz. Varsayılan değer %15'tir.
5. Çeviri, videonun izlenen yerinden başlar. Böylece çeviri bitmeden izlemeye başlayabilirsiniz.

## APK nasıl elde edilir?

### Yol A: Bilgisayara hiçbir şey kurmadan (GitHub ile, önerilen)
1. https://github.com adresinde ücretsiz bir hesap açın.
2. Sağ üstteki **+** → **New repository** seçin. İsim olarak `TurkceDublaj` yazın, **Public** seçin ve **Create** deyin.
3. Açılan sayfada **uploading an existing file** linkine tıklayın. Zip'ten çıkan **klasörün içindeki her şeyi** sürükleyip bırakın, sonra **Commit changes** deyin.
   - Windows `.github` klasörünü göstermeyebilir. Bu durumda Gezgin'de *Görünüm → Gizli öğeler* seçeneğini açın. O klasör olmadan derleme başlamaz.
4. Üstteki **Actions** sekmesine geçin. "APK Derle" otomatik çalışır ve yaklaşık 5–8 dakika sürer.
5. Yeşil tik çıkınca işe tıklayın. En altta **Artifacts → TurkceDublaj-apk** dosyasını indirin. Zip'in içinde `app-release.apk` var.

### Yol B: Android Studio ile
Android Studio'yu kurun. **Open** ile bu klasörü açın, Gradle senkronizasyonunun bitmesini bekleyin. Ardından **Build → Build App Bundle(s) / APK(s) → Build APK(s)** seçin.

## Kurulum

**Telefon:** APK'yı telefona atıp açın. "Bilinmeyen kaynaklardan yükleme" izni sorulursa verin.

**Philips Android TV:**
1. TV'de *Ayarlar → Cihaz Tercihleri → Güvenlik ve kısıtlamalar → Bilinmeyen kaynaklar* yolunu açın.
2. APK'yı USB belleğe kopyalayıp TV'ye takın. Google Play'den bir dosya yöneticisi kurun (ör. *File Commander* veya *X-plore*), USB'deki APK'yı açın.
   - Alternatif: Hem telefona hem TV'ye **Send Files to TV** uygulamasını kurup APK'yı Wi-Fi üzerinden gönderin.
3. Uygulama TV ana ekranında "Türkçe Dublaj" adıyla görünür.

**Türkçe ses yoksa:** *Ayarlar → Metin okuma çıkışı → Google Konuşma Hizmetleri → Ses verilerini yükle → Türkçe* yolundan Türkçe sesi indirin.

**TV kumandası:** Oynat/Duraklat, İleri/Geri sarma tuşları çalışır.

## Sınırlar
- Altyazısı olmayan (otomatik altyazısı bile olmayan) videolar çevrilemez. Bu durumda video orijinal sesiyle oynar.
- Bazı videoların sahibi, videonun başka uygulamalarda gösterilmesini kapatmıştır. Bu videolarda "Oynatıcı hatası" çıkar.
- Seslendirme tek bir yapay sesle yapılır. Konuşan kişinin sesi taklit edilmez.
- YouTube altyapısını değiştirirse altyazı çekme bozulabilir. Bu durumda `app/build.gradle.kts` içindeki `NewPipeExtractor` sürümünü en yenisiyle değiştirip yeniden derlemek genelde yeterlidir.

## Dosyalar
- `YouTubeRepo.kt`: arama ve altyazı çekme (NewPipeExtractor)
- `Captions.kt`: altyazıyı okuma ve cümlelere birleştirme
- `TurkishTranslator.kt`: ML Kit ile Türkçeye çeviri
- `PlayerActivity.kt`: oynatıcı, zamanlama, Türkçe seslendirme, altyazı
- `MainActivity.kt`: arama ekranı
