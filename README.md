# TuneSinging

Aplikasi Android untuk merekam suara, menghaluskannya supaya enak didengar, lalu menggabungkannya dengan musik pengiring sehingga jadi lagu.

## Fitur

- **Rekam** lewat `AudioRecord` 48 kHz sambil musik pengiring diputar di earphone (`AudioTrack` mode latensi rendah).
- **Sinkron otomatis**: jeda antara musik yang terdengar dan suara yang masuk mic diukur dengan timestamp perangkat keras, lalu bisa digeser manual (±300 ms, misalnya untuk earphone bluetooth).
- **Dengar suara sendiri** (monitor langsung dengan EQ, kompresor, dan reverb ringan) saat merekam.
- **Impor musik** MP3, M4A/AAC, WAV, OGG, FLAC, OPUS (didekode dengan `MediaCodec`, di-resample dengan filter sinc berjendela).
- **Impor vokal** yang sudah ada.
- **Pembersih suara**: high-pass 4th-order, peredam bising spektral (STFT, profil bising dipelajari otomatis dari bagian paling sunyi), noise gate, low-pass.
- **Auto-Tune**: deteksi nada YIN + geser nada TD-PSOLA ke kunci dan tangga nada pilihan (Mayor, Minor, Pentatonik, Kromatik), kekuatan, kecepatan, dan transpose ±12 semitone.
- **Warna suara**: EQ (hangat, kurangi bindeng, kejelasan, kilau), de-esser split-band Linkwitz-Riley, kompresor soft-knee, saturasi.
- **Ruang & mix (langsung terdengar)**: reverb Freeverb stereo, echo ping-pong, efek suara tebal (double tracking), pengurang vokal asli lagu (trik karaoke tengah-samping), volume suara/musik, limiter look-ahead.
- **Preset**: Suara Rudi (dibuat dari analisis rekaman Rudi: potong 100 Hz, jernih 3-5 kHz, gate -35 dB, C mayor), Natural, Halus & Lembut, Studio Bersih, Pop Modern, Aula Konser, Auto-Tune Kuat, Karaoke, Radio, Suara Tebal.
- **Ikuti lagu asli**: kunci (Krumhansl-Schmuckler pada chromagram) dan stem lagu (selisih dari A=440) dideteksi otomatis saat musik diimpor, lalu dipakai Auto-Tune dengan kekuatan sedang supaya tetap natural.
- **Cek nada**: wilayah nada, persen nada yang tepat, rata-rata meleset (sen), dan seberapa sering nadamu cocok dengan nada yang sedang berbunyi di lagu.
- **Karaoke AI**: pemisah vokal Spleeter 2-stems (Deezer, MIT) di ONNX Runtime, model 39 MB diunduh sekali dari rilis repo ini. Diukur terhadap karaoke asli lagu "Yang Lain Boleh Hilang Asal Kau Jangan": SDR 11,2 dB (trik tengah-samping -0,4 dB, versi spektral 5,9 dB).
- **Karaoke siap pakai**: file karaoke/instrumental dipakai apa adanya tanpa penghapus vokal.
- **Bandingkan penyanyi asli**: nada per nada terhadap vokal asli hasil AI (oktaf diabaikan).
- **Lirik berjalan**: cari lirik lewat LRCLIB (lrclib.net) dari judul dan penyanyi, tampil besar di layar rekam, baris yang sedang dinyanyikan menyala dan bergulir mengikuti musik. Bisa juga tempel lirik atau buka file .lrc, dan geser waktunya. Lirik diambil saat dipakai, tidak disimpan di aplikasi.
- **Putar musik pengiring**: putar, jeda, stop, ulang dan geser posisi musik tanpa merekam, lirik ikut bergerak.
- **Atur waktu lirik**: geser ±0,1/±0,5 detik, ketuk baris lirik saat baris itu mulai, tersimpan per lagu.
- **Aba-aba masuk**: hitungan 3-2-1 dan baris berikutnya muncul sebelum baris pertama dan setelah jeda musik; bunyi klik opsional hanya lewat earphone.
- **Ekspor** WAV atau M4A (AAC 192 kbps lewat `MediaCodec` + `MediaMuxer`) ke `Music/TuneSinging`, dan bagikan ke aplikasi lain.

Semua pemrosesan suara ditulis sendiri di Kotlin (`app/src/main/java/com/tunesinging/app/dsp`) dan diuji dengan unit test (`app/src/test`).
Referensi algoritma: RBJ Audio EQ Cookbook, YIN (de Cheveigné & Kawahara 2002), Freeverb (Jezar, domain publik).

## Build

Setiap push ke `main` menjalankan GitHub Actions: unit test, lint, build APK release, lalu APK diunggah sebagai artifact dan GitHub Release.

Opsional: untuk tanda tangan rilis pribadi, isi secrets `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Tanpa itu APK ditandatangani dengan satu kunci yang dibuat sekali dan disimpan di cache Actions (tetap sama selama ada build minimal seminggu sekali).

Lokal: `./gradlew testDebugUnitTest assembleRelease` (butuh JDK 17 dan Android SDK 35).
