# Tiga Bahasa

Aplikasi web terjemahan suara langsung antara **Mandarin Taiwan (中文)**, **Inggris**, dan **Indonesia**. Satu orang bicara, terjemahan ke dua bahasa lainnya langsung muncul.

Tersedia sebagai aplikasi Android dan aplikasi web. Tanpa server sendiri, tanpa API key.

## Download APK Android

**[Download TigaBahasa.apk](https://github.com/romeoarp/Translator/raw/main/TigaBahasa.apk)** (Android 7 atau lebih baru)

1. Buka file yang terunduh. Jika diminta, izinkan browser memasang aplikasi dari sumber ini.
2. Ketuk **Instal**, buka **Tiga Bahasa**, lalu izinkan mikrofon.

Pengenalan suara dan pembaca teks memakai layanan bawaan HP, biasanya dari Google.

## Versi web (GitHub Pages)

1. Buka **Settings → Pages**. Di bagian **Branch**, pilih `main` dan `/ (root)`, lalu **Save**.
2. Tunggu beberapa menit, lalu buka <https://romeoarp.github.io/Translator/>.

## Pembaruan otomatis

**APK:** aplikasi mengambil `index.html` terbaru dari branch `main` repo ini, jadi perubahan tampilan dan fitur masuk tanpa memasang ulang. APK baru hanya perlu dipasang jika folder `android/` berubah.

**Web:** setiap perubahan di branch `main` diterbitkan ulang oleh GitHub Pages dalam beberapa menit. Aplikasi yang sedang terbuka memeriksa versi baru saat dibuka, saat kembali ke layar, dan setiap 10 menit. Jika sedang tidak dipakai, aplikasi memuat ulang sendiri. Jika ada percakapan, tombol **Perbarui** muncul supaya percakapan tidak hilang.

## Cara pakai

1. Ketuk tombol bahasa orang yang akan bicara, lalu izinkan mikrofon.
2. Bicara. Setelah jeda singkat, terjemahannya muncul.
3. Ketuk bahasa lain saat lawan bicara ganti, atau ketuk tombol yang sama untuk berhenti.

Ikon speaker membacakan terjemahan. Pembacaan otomatis bisa dinyalakan di **Pengaturan**. Teks juga bisa diketik.

## Browser

| Browser | Suara | Ketik |
|---|---|---|
| Chrome (Android, desktop), Edge | Ya | Ya |
| Safari (iPhone, Mac) | Ya, Dikte atau Siri harus aktif | Ya |
| Firefox | Tidak | Ya |

Mikrofon hanya berfungsi lewat HTTPS (GitHub Pages sudah HTTPS) atau `localhost`.

## Batasan

- Bahasa pembicara harus dipilih. Pengenalan suara browser tidak mendeteksi bahasa secara otomatis.
- Butuh internet.
- Terjemahan memakai [MyMemory](https://mymemory.translated.net/doc/usagelimits.php), yang punya kuota gratis harian. Mengisi email di Pengaturan menaikkan kuotanya.
- Di Chrome desktop yang mendukung Translator API, terjemahan berjalan di perangkat, tanpa kuota, dan ikut bergerak selagi orang bicara.
- Hasil terjemahan mesin bisa salah. Jangan diandalkan untuk urusan medis, hukum, atau kontrak.

## Privasi

Suara diproses oleh layanan pengenalan suara browser (misalnya Google atau Apple). Teks dikirim ke MyMemory, kecuali saat penerjemah di perangkat dipakai. Jangan masukkan informasi rahasia. Percakapan tidak disimpan oleh aplikasi ini dan hilang saat halaman dimuat ulang.

## Membuat APK sendiri

Kode Android ada di `android/`. Langkahnya ada di awal `android/build.sh`.
