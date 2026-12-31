# Mail4All Desktop — Panduan Singkat

Prototype desktop Windows-first. Stack: Python 3 stdlib + tkinter, tanpa
dependensi tambahan, tanpa backend dan tanpa Tailscale. Login memakai OAuth
client tipe **Desktop** dengan redirect loopback `127.0.0.1` + PKCE.
Scope persis `gmail.readonly` (baca saja).

## Coba tanpa kredensial (demo)

Butuh Python 3.10+ dari python.org (centang "Add python.exe to PATH").

```bat
cd desktop
python app.py --demo
```

Mode demo memakai dua akun contoh, tanpa jaringan. Inbox gabungan, filter
akun, pencarian, pagination, baca email, dan tombol salin kode bisa dicoba.

## Setup Gmail asli

1. Buka Google Cloud Console, buat/pilih project, aktifkan **Gmail API**.
2. OAuth consent screen: External, mode **Testing**. Tambahkan akun Gmail
   yang akan diuji sebagai **test user**. Scope: hanya
   `https://www.googleapis.com/auth/gmail.readonly`.
3. Credentials → Create credentials → OAuth client ID → tipe
   **Desktop app**. Tidak ada redirect URI yang perlu didaftarkan untuk
   tipe Desktop; aplikasi memakai loopback port acak.
4. **[HANYA GUREN]** Salin `config.example.json` menjadi
   `config.local.json` di folder `desktop/`, lalu isi `client_id` dan
   `client_secret` sendiri. File itu di-gitignore. **Jangan pernah**
   mengirim Client ID/Secret ke chat atau siapa pun. Alternatif:
   environment variable `MAIL4ALL_CLIENT_ID` dan `MAIL4ALL_CLIENT_SECRET`.
5. Jalankan:

```bat
cd desktop
python app.py
```

6. Klik **Tambah akun**. Browser sistem terbuka; login dengan akun test,
   setujui akses baca Gmail. Tab browser menampilkan pesan selesai, lalu
   akun muncul di aplikasi. Ulangi untuk akun berikutnya.
7. Uji satu akun dulu: inbox tampil, buka email, cari kata, "Muat lagi",
   salin kode. Baru tambah akun kedua dan cek inbox gabungan + filter.

## Token dan keamanan

- Di Windows, token tersimpan di `tokens.local.bin` terenkripsi **DPAPI**
  untuk pengguna Windows yang sedang login. File itu di-gitignore.
- Di OS lain token **tidak** terenkripsi (base64 + izin file 0600) dan
  aplikasi menampilkan peringatan. Prototype ini memang Windows-first.
- Email dibaca sebagai teks: HTML di-strip, script dibuang, gambar
  pelacak tidak pernah dimuat.
- Hapus sesi di aplikasi hanya menghapus token lokal. Izin Google tidak
  ikut tercabut; cabut manual di myaccount.google.com/connections.

## Batas mode Testing (penting)

- Maksimal **100 test user**.
- Refresh token kedaluwarsa setelah **7 hari**. Sesudah itu aplikasi
  menampilkan pesan sesi mati; hapus sesi akun lalu tambah akun lagi.
  Ini batas Google untuk aplikasi belum terverifikasi, bukan bug.
- `gmail.readonly` adalah restricted scope. Untuk publik perlu verifikasi
  Google (termasuk kemungkinan audit keamanan/CASA); di luar cakupan
  prototype ini.

## Test

```bat
cd desktop
python -m unittest discover -s tests -v
```
