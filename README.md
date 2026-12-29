# Yerel AI Galeri Bulucu (GitHub'da Otomatik APK Derleme)

Bu proje, hiçbir kurulum yapmadan **GitHub Actions** üzerinden `.apk` olarak derlenecek şekilde hazırlanmıştır.

## Nasıl APK Alınır? (3 Adım)
1. GitHub'da yeni bir repo oluşturun ve bu ZIP içindeki tüm dosyaları (`.github/` gizli klasörü dahil) repoya yükleyin.
2. Reponun üstündeki **Actions** sekmesine girin. Otomatik başlayan **Build Android APK (Offline CLIP)** işleminin bitmesini bekleyin (yaklaşık 5–10 dakika).
3. İşlem yeşil tik olduğunda en alttaki **Artifacts** bölümünden `LizardFinder-debug-apk` dosyasını indirip ZIP'ten çıkarın ve `app-debug.apk` dosyasını telefonunuza kurun.

> **Önemli not:** Dosyaları GitHub'a web arayüzünden sürüklerken `.github/workflows/build-apk.yml` gizli klasörünün de yüklendiğinden emin olun (veya GitHub'da **Add file -> Create new file** diyerek `.github/workflows/build-apk.yml` yolunu elle oluşturup yapıştırabilirsiniz).

## Uygulama Özellikleri
- Tamamen çevrimdışı (cihaz içi **CLIP ViT-B/32 ONNX** + gerçek **CLIP BPE Tokenizer**).
- `lizard` yazıldığında çoklu ifade (prompt ensembling) ve pozitif/negatif karşılaştırmayla eşik üzerindeki **tüm** eşleşmeleri getirir.
- Eşik kaydırıcısı (threshold slider) ve çoklu seçim onay ekranıyla yanlış eşleşmeleri çıkarıp tek tıkla `Pictures/<AlbümAdı>/` klasörüne kopyalar.
