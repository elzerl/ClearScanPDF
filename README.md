# ClearScan PDF

Aplikasi Android pemindai dokumen PDF berbasis **Kotlin + Jetpack Compose + Material 3 + CameraX** dengan mesin *computer vision* murni Kotlin untuk mengubah kertas kuning lama menjadi putih bersih (ala *Magic Color* CamScanner) dan meluruskan dokumen miring otomatis (*Auto Deskew*).

## Fitur Utama

- **Magic Color (Kertas Kuning → Putih Bersih)**: Menghilangkan warna kekuningan dan bayangan tidak merata menggunakan *whiteness-coupled morphological dilation* & *flat-field division* sambil menjaga tinta biru, tanda tangan, dan stempel merah tetap tajam tanpa halo warna.
- **6 Preset & 5 Slider Halus**:
  - Preset: `Asli`, `Magic Color`, `Putih Kertas`, `Cerahkan`, `Hitam Putih`, `Abu-abu`.
  - Slider: `Pemutih Kertas`, `Kecerahan`, `Kontras`, `Ketajaman Tinta`, dan `Vibransi Warna`.
- **Auto Deskew Presisi**: Deteksi sudut kemiringan berbasis *background-subtracted Radon projection profile*, dilengkapi slider rotasi manual (`-20,0°` s/d `+20,0°`) dan putar `±90°`.
- **Deteksi Tepi & Potong Perspektif 4 Sudut**: Deteksi otomatis tepi kertas + overlay 4 titik sudut interaktif.
- **Scan Kamera, Impor PDF & Galeri**: Mendukung *batch scan*, *flash/senter*, *grid*, *tap-to-focus*, dan impor file PDF multi-halaman.
- **Ekspor PDF**: Pilihan ukuran (`A4`, `Sesuai Asli`, `Letter`, `Legal`), kualitas (`Tinggi`, `Sedang`, `Hemat`), otomatis tersimpan di `Downloads/ClearScanPDF` dan riwayat aplikasi.

## Persyaratan

- Android 8.0+ (`minSdk 26`, `targetSdk 35`)
- JDK 17+ / Gradle 8.8 (menggunakan Gradle Wrapper bawaan)
- Android SDK Platform 35 & Build Tools 35.0.0

## Perintah Build & Pengujian

```bash
# Menjalankan unit test mesin image processing
./gradlew testDebugUnitTest

# Build APK debug
./gradlew assembleDebug

# Build APK release bertanda tangan (siapkan keystore app/clearscan-release.jks)
export CLEARSCAN_STORE_PASSWORD="password_store"
export CLEARSCAN_KEY_ALIAS="clearscan"
export CLEARSCAN_KEY_PASSWORD="password_key"
./gradlew assembleRelease
```

APK hasil build berada di `app/build/outputs/apk/release/app-release.apk`.

## Struktur Ikon

- Adaptive Icon (Android 8+): `mipmap-anydpi-v26/ic_launcher.xml` & `ic_launcher_round.xml`
- Monochrome Themed Icon (Android 13+): `drawable/ic_launcher_monochrome.xml`
- Raster PNG Fallback lengkap: `mipmap-mdpi` (`48px`), `mipmap-hdpi` (`72px`), `mipmap-xhdpi` (`96px`), `mipmap-xxhdpi` (`144px`), dan `mipmap-xxxhdpi` (`192px`)
