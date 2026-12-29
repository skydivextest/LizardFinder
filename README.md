# Yerel AI Galeri Bulucu v2

## Özellikler
- Çevrimdışı CLIP ViT-B/32 ONNX modeli ve CLIP BPE tokenizer.
- Geliştirilmiş görsel eşleştirme, küçük önizlemeler ve çok çekirdekli çıkarım.
- Arama sırasında ilerleme ve durdurma kontrolü.
- GitHub Releases üzerinden uygulama içi güncelleme kontrolü.

## APK derleme
GitHub Actions, her `main` güncellemesinde APK üretir. `Actions` sekmesindeki başarılı çalışmanın `LizardFinder-debug-apk` artifact'ini indir.

## Sabit imza ve uygulama içi güncelleme
Sabit imza anahtarı depoya eklenmez. Herkese açık depoda keystore veya parolalarını tutmak güvenli değildir. Uygulama içi güncellemelerin mevcut kurulumun üzerine yüklenebilmesi için GitHub repository **Settings → Secrets and variables → Actions** bölümüne şu secret'lar eklenmelidir:

- `ANDROID_SIGNING_KEY_BASE64`: keystore dosyasının Base64 içeriği
- `ANDROID_SIGNING_KEYSTORE_PASSWORD`: keystore parolası
- `ANDROID_SIGNING_KEY_ALIAS`: anahtar takma adı
- `ANDROID_SIGNING_KEY_PASSWORD`: anahtar parolası

Secret'lar tanımlı değilse APK yine derlenir ve artifact olarak sunulur; ancak otomatik Release yayımlanmaz ve farklı derlemelerin imzası aynı olmayabilir. Mevcut uygulamayı güncellemeden önce imza uyumluluğunu doğrula. İmza uyuşmazsa Android üzerine kurulum yapmaz; kaldırıp yeniden kurmak gerekebilir ve uygulama verileri silinebilir.
