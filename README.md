# Tiga Bahasa

Terjemahan suara langsung untuk kuliah dan percakapan, antara **Mandarin Taiwan**, **Inggris**, dan **Indonesia**. Pilih dua bahasa, ketuk **Mulai mendengarkan**, dan terjemahannya mengalir selama orang bicara.

Tersedia sebagai aplikasi Android dan aplikasi web. Tanpa server sendiri, tanpa API key.

## Download APK Android

**[Download TigaBahasa.apk](https://github.com/romeoarp/Translator/raw/main/TigaBahasa.apk)** (Android 7 atau lebih baru)

1. Buka file yang terunduh. Jika diminta, izinkan browser memasang aplikasi dari sumber ini.
2. Ketuk **Instal**, buka **Tiga Bahasa**, lalu izinkan mikrofon.
3. Ketuk **Unduh** di bagian atas aplikasi untuk memasang penerjemah di HP (sekitar 30 MB per bahasa, sekali saja). Lakukan sebelum kuliah, sebaiknya lewat Wi-Fi.

## Versi web (GitHub Pages)

1. Buka **Settings → Pages**. Di bagian **Branch**, pilih `main` dan `/ (root)`, lalu **Save**.
2. Tunggu beberapa menit, lalu buka <https://romeoarp.github.io/Translator/>.

## Pembaruan otomatis

**APK:** aplikasi mengambil `index.html` terbaru dari branch `main` repo ini, jadi perubahan tampilan dan fitur masuk tanpa memasang ulang. APK baru hanya perlu dipasang jika folder `android/` berubah.

**Web:** setiap perubahan di branch `main` diterbitkan ulang oleh GitHub Pages dalam beberapa menit. Aplikasi yang sedang terbuka memeriksa versi baru saat dibuka, saat kembali ke layar, dan setiap 10 menit. Jika sedang tidak dipakai, aplikasi memuat ulang sendiri. Jika ada percakapan, tombol **Perbarui** muncul supaya percakapan tidak hilang.

## Cara pakai

1. Pilih bahasa **Pembicara** dan bahasa **Terjemahan**.
2. Ketuk **Mulai mendengarkan**. Mikrofon terus menyala sampai Anda mengetuk **Berhenti**.
3. Garis hijau menunjukkan suara yang masuk. Atur **Pengaturan → Kepekaan mikrofon** sesuai jarak ke pembicara.
4. Ketuk **Hapus** untuk memilih bagian yang mau dihapus.
5. Gulir ke atas untuk membaca ulang. Naskah baru tetap ditambahkan di bawah.

Biarkan aplikasi terbuka di layar. Mikrofon berhenti jika layar dimatikan atau Anda pindah aplikasi.

## Browser

| Browser | Suara | Ketik |
|---|---|---|
| Chrome (Android, desktop), Edge | Ya | Ya |
| Safari (iPhone, Mac) | Ya, Dikte atau Siri harus aktif | Ya |
| Firefox | Tidak | Ya |

Mikrofon hanya berfungsi lewat HTTPS (GitHub Pages sudah HTTPS) atau `localhost`.

## Batasan

- Bahasa pembicara harus dipilih, tidak terdeteksi otomatis.
- Pengenalan suara butuh internet, kecuali paket suara offline Google sudah terpasang di HP.
- Mikrofon tanpa jeda butuh Android 13 atau lebih baru. Di Android lama dan versi web di HP, ada celah singkat setiap kali pengenalan suara dimulai ulang.
- Tanpa penerjemah di HP, terjemahan memakai [MyMemory](https://mymemory.translated.net/doc/usagelimits.php) yang kuota hariannya terlalu kecil untuk kuliah.
- Di Android 9 ke bawah, terjemahan **ke** Mandarin selalu lewat MyMemory.
- Hasil pengenalan dan terjemahan mesin bisa salah, terutama istilah khusus dan nama.

## Privasi

Suara diproses oleh layanan pengenalan suara HP atau browser (misalnya Google atau Apple). Dengan penerjemah di HP, teks diterjemahkan di HP itu sendiri; tanpa itu, teks dikirim ke MyMemory. Naskah tidak disimpan dan hilang saat aplikasi ditutup. Minta izin dosen sebelum memakai aplikasi ini di kelas.

## Membuat APK sendiri

Workflow **APK** di tab Actions membangun APK tanpa tanda tangan ke branch `apk-output`. Naikkan `versionCode` di `android/app/build.gradle` dan `APK_VERSION` di `index.html`, lalu tanda tangani dengan kunci yang sama memakai `apksigner`.
