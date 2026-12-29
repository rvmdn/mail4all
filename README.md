# Mail4All

Aplikasi Android untuk membaca banyak akun Gmail milik sendiri tanpa menambahkan akun ke AccountManager Android. Proyek mandiri, package `com.mail4all.app`, Android 8.0+.

## Status versi 0.1.2

- Daftar akun dengan pencarian, pilihan satu akun atau kotak masuk gabungan.
- Login resmi Google menggunakan browser eksternal, persetujuan pengguna per akun.
- Kotak masuk dengan pencarian Gmail dan pagination 15 pesan per akun.
- Pembaca pesan sebagai teks, tanpa menjalankan JavaScript atau memuat gambar pelacak dari email.
- Deteksi angka 4–8 digit untuk disalin setelah pengguna memeriksanya; angka belum tentu OTP.
- Sesi per akun terenkripsi AES-GCM dengan kunci Android Keystore. Backup dan transfer data sesi dinonaktifkan.
- Refresh akses otomatis ketika pengguna mengambil email.
- Penghapusan sesi lokal per akun. Izin Google tetap bisa dicabut melalui https://myaccount.google.com/connections.
- Mode demo yang diberi label jelas; demo tidak memasukkan akun fiktif ke penyimpanan akun.
- Belum ada pengiriman email, lampiran, push notification, atau sinkronisasi latar belakang. Email diambil saat aplikasi dibuka atau pengguna meminta sinkronisasi.

Tidak ada batas jumlah akun yang ditetapkan aplikasi. Kapasitas perangkat, performa sinkronisasi, aturan organisasi, dan pembatasan Google tetap berlaku. Kotak masuk gabungan mengambil satu halaman tiap akun, lalu mengurutkan pesan yang sudah dimuat; halaman awal bukan jaminan urutan global terbaru untuk semua pesan yang belum dimuat. Gunakan pencarian atau pilih satu akun bila jumlah akun banyak.

## Membuka proyek dan build

Buka folder ini dari Android Studio. Toolchain yang dipakai: JDK 21, Gradle 8.13, Android Gradle Plugin 8.13.2, compile/target SDK 35. Java source level 17. Tidak memerlukan framework UI tambahan.

`local.properties` menunjuk SDK lokal mesin pengembang dan tidak untuk disimpan ke Git.

PowerShell, dari root proyek:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK hasil build: `app/build/outputs/apk/debug/app-debug.apk`.
Salinan yang mudah dipasang: `dist/Mail4All-debug.apk`. Setelah mengubah kode, build dan salin ulang APK ke dist.

## Mengaktifkan login Gmail sungguhan

APK dapat dibuka dan dicoba dalam mode demo sebelum layanan ini diatur. Untuk Gmail asli, ada konfigurasi di luar kode yang wajib dilakukan.

1. Buat/pilih Google Cloud project milikmu dan aktifkan **Gmail API**.
2. Konfigurasikan Google Auth Platform: branding, email dukungan, audience yang sesuai, dan data access `https://www.googleapis.com/auth/gmail.readonly`.
3. Saat masih Testing, daftarkan setiap email yang akan dipakai sebagai test user.
4. Buat OAuth client tipe **Web application**, karena Google mengembalikan kode ke layanan HTTPS.
5. Tambahkan Authorized redirect URI persis `https://DOMAIN-MILIKMU/oauth/callback`. Jangan gunakan callback skema Android sebagai Google redirect URI.
6. Simpan Client ID dan Client Secret di environment layanan backend. Client Secret tidak dimasukkan ke APK.
7. Jalankan `backend/server.py` pada host milikmu dengan reverse proxy HTTPS dan domain yang sama. Contoh konfigurasi proxy ada di `backend/Caddyfile.example`.
8. Di Mail4All, buka **Setelan**, isi origin HTTPS layanan, misalnya `https://mail.example.com`.
9. Tekan **+ Google**, login akunmu di browser dan beri izin membaca Gmail. Setelah Google selesai, tekan **Kembali ke Mail4All** pada halaman layanan. Ulangi per akun.

Contoh environment PowerShell (isi di mesin layanan; contoh ini tidak memuat kredensial nyata):

```powershell
$env:GOOGLE_CLIENT_ID = "CLIENT-ID-MILIKMU.apps.googleusercontent.com"
$env:GOOGLE_CLIENT_SECRET = "CLIENT-SECRET-MILIKMU"
$env:PUBLIC_BASE_URL = "https://mail.example.com"
$env:BIND = "127.0.0.1"
$env:PORT = "8080"
python backend/server.py
```

File `backend/.env.example` hanya template; server membaca environment proses dan tidak otomatis memuat file .env.

Layanan memakai Python 3.10+ standard library dan tidak memerlukan pip package. Handler HTTP ini untuk deployment awal/pengembangan di belakang reverse proxy; lakukan peninjauan deployment sebelum dipakai publik. Konfigurasikan timeout, batas koneksi/body, pembatasan permintaan, TLS, dan monitoring pada proxy. Jangan aktifkan pencatatan query callback atau body endpoint token. Jalankan **satu proses worker** karena state/tiket sementara ada di memori. Restart mengakhiri login yang sedang berlangsung; akun yang sudah tersimpan tetap bisa refresh token.

## Batas Google yang perlu diperhatikan

- Status **Testing** membatasi hingga **100 test users**; izin offline dengan scope Gmail dalam mode ini biasanya kedaluwarsa setelah **7 hari**.
- Scope `gmail.readonly` termasuk restricted scope. Penggunaan lebih luas dapat memerlukan verifikasi Google dan, sesuai arsitektur/ketentuan yang berlaku, penilaian keamanan. Memindahkan status ke Production saja tidak menjamin batas pengguna hilang.
- Jangan menafsirkan jumlah akun yang tidak dibatasi aplikasi sebagai jaminan Google tanpa batas.

Rujukan resmi:
- https://support.google.com/cloud/answer/15549945
- https://developers.google.com/identity/protocols/oauth2
- https://developers.google.com/identity/protocols/oauth2/production-readiness/overview
- https://developers.google.com/workspace/gmail/api/auth/scopes
- https://developers.google.com/identity/protocols/oauth2/web-server

## Alur data dan keamanan

1. Aplikasi membuat verifier dan challenge SHA-256 serta state acak, lalu menyimpan sesi login sementara dalam vault terenkripsi.
2. Browser diarahkan ke layanan dan kemudian Google. Kata sandi hanya dimasukkan ke Google di browser.
3. Layanan memvalidasi state callback Google dan membuat tiket sekali pakai dengan masa berlaku 10 menit.
4. Aplikasi menerima tiket melalui deep link dan menukarnya bersama verifier melalui HTTPS. Tiket tanpa verifier tidak cukup untuk mendapatkan token. Penukaran yang berhasil tetap sekali pakai; bila Google memberi kegagalan sementara (HTTP 429, 502, atau 503), tiket yang sama dapat dicoba lagi sampai masa berlaku awalnya habis tanpa memperpanjang masa berlaku tersebut.
5. Layanan menukar kode menggunakan Client Secret dan mengembalikan token ke aplikasi. **Token akses dan refresh melewati layanan ini** saat login/refresh. Layanan tidak menulisnya ke disk.
6. Gmail dibaca langsung dari aplikasi ke Google. Layanan tidak menerima isi email atau kata sandi.
7. Mengubah alamat layanan hanya berlaku untuk login berikutnya. Akun yang tersimpan memakai layanan asalnya untuk refresh.

Gunakan layanan yang kamu kontrol dan percayai. Jangan memasukkan alamat server pihak lain secara sembarang. State/tiket dalam memori dan rate limiter bawaan tidak menggantikan penguatan deployment publik. Untuk rilis publik pertimbangkan verified HTTPS App Links menggantikan callback custom scheme; verifier tetap wajib.

Sesi tidak dapat dipulihkan dari backup karena kunci terikat instalasi/perangkat. Penghapusan data aplikasi atau uninstall mengharuskan login ulang. Isi email hanya berada di memori aplikasi, belum tersedia sebagai cache offline.

## Pengujian

Android:

```powershell
.\gradlew.bat --offline :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Backend, dari folder `backend`:

```powershell
python -m unittest -v test_server.py
```

Verifikasi 0.1.1: APK debug dan APK instrumentasi berhasil dibuat; 8 unit test Java, 13 tes Python, dan 6 tes instrumentasi pada emulator Android API 34 lulus. Lint Android tanpa error; peringatan lokalisasi string dan versi SDK masih ada. Tes Google memakai respons mock, bukan login Gmail sungguhan. Login Gmail end-to-end dan pengujian HP fisik belum dilakukan.

Untuk menjalankan tes perangkat pada emulator sekali pakai:

    .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
    .\scripts\test-device.ps1 -Serial emulator-5554 -Adb "C:/src/android/sdk/platform-tools/adb.exe"

Skrip memasang APK utama dan APK tes, lalu menjalankan runner instrumentasi melalui ADB. Runner menyimpan dan mengembalikan snapshot vault tetapi tetap gunakan emulator sekali pakai. Jalur ini tidak memerlukan dependensi UTP untuk task Gradle connectedDebugAndroidTest.

Lihat [ASSESSMENT.md](ASSESSMENT.md) untuk temuan dan batas pengujian serta [CHANGELOG.md](CHANGELOG.md) untuk riwayat perubahan. Sumber versi ada di version.properties; naikkan VERSION_NAME dan VERSION_CODE bersama, lalu buat annotated tag vX.Y.Z setelah pemeriksaan lulus.

APK bertag tersedia di [GitHub Releases](https://github.com/rvmdn/mail4all/releases). Salinan lokal versi ini: dist/Mail4All-0.1.2-debug.apk; file APK tidak masuk Git.
