# Sstiker - PRD

Editor stiker WhatsApp buatan sendiri karena editor bawaan WA fiturnya minim
(hanya Batal/Garis luar/Simpan ke galeri/Tambah stiker/Tambah teks/Gambar).
Tanpa iklan. Package `com.arbdevai.sstiker`, minSdk 26, UI Bahasa Indonesia,
dark netral murni varian B Gelap Premium (bg #0F0F0F, surface #1A1A1A, surface2 #222222, border #2A2A2A, teks #F5F5F5, muted #9E9E9E), aksen hijau WhatsApp solid #25D366 hanya untuk aksi utama dan state terpilih.

## Spesifikasi resmi WhatsApp (terverifikasi 2026-12-14)

Sumber: github.com/WhatsApp/stickers, README Android + StickerContentProvider.java
(sample resmi), dicek langsung. Audit HP user (DevMCP): WhatsApp 2.26.46.82 punya
activity `com.whatsapp/.stickers.ui.thirdpartystickers.AddThirdPartyStickerPackActivity`
untuk action `com.whatsapp.intent.action.ENABLE_STICKER_PACK`, permission signature
`com.whatsapp.sticker.READ`, provider `com.whatsapp.provider.sticker_whitelist_check`.
Jadi jalur masuknya API resmi, bukan inject folder/root.

- Stiker tepat 512x512 px, WebP, statis <=100.000 byte; animasi
  <=500.000 byte (byte DESIMAL, bukan kelipatan 1024; koreksi v1.3.6
  sesudah stiker 508.156 byte ditolak WA), durasi
  total maks 10 detik, tiap frame min 8ms, frame pertama gambar utuh,
  animated_sticker_pack=1, tray tetap statis.
- Paket 3-30 stiker, tidak boleh campur statis+animasi. Aplikasi 1-10 paket
  menurut spec (Sstiker editor: paket lokal boleh lebih, UI memperingatkan jujur).
- Tray icon 96x96, maks 50.000 byte. Rekomendasi outline 8px putih.
- Nama/identifier/publisher maks 128 karakter; identifier alfanumerik + `_-.` + spasi.
- Emoji tag maks 3 per stiker.
- ContentProvider exported+enabled, readPermission `com.whatsapp.sticker.READ`,
  authority diawali package name: `com.arbdevai.sstiker.stickercontentprovider`.
  Empat API: `<authority>/metadata`, `<authority>/metadata/<pack_id>`,
  `<authority>/stickers/<pack_id>`, `<authority>/stickers_asset/<pack_id>/<file>`.
- Kolom metadata: sticker_pack_identifier, sticker_pack_name,
  sticker_pack_publisher, sticker_pack_icon, android_play_store_link,
  ios_app_download_link, sticker_pack_publisher_email,
  sticker_pack_publisher_website, sticker_pack_privacy_policy_website,
  sticker_pack_license_agreement_website, image_data_version,
  whatsapp_will_not_cache_stickers, animated_sticker_pack.
- Kolom stickers: sticker_file_name, sticker_emoji (gabung koma),
  sticker_accessibility_text, sticker_sound_file_name.
- Intent: action `com.whatsapp.intent.action.ENABLE_STICKER_PACK`, extras
  sticker_pack_id, sticker_pack_authority, sticker_pack_name. User wajib
  konfirmasi di dialog WhatsApp. Error validasi kembali lewat extra
  `validation_error` pada hasil.
- Whitelist check: `content://com.whatsapp.provider.sticker_whitelist_check/is_whitelisted?authority=...&identifier=...`
  kolom `result` 0/1. Business: `com.whatsapp.w4b.provider.sticker_whitelist_check`.
- `image_data_version` wajib naik setiap isi paket berubah (stiker/tray/suara),
  itu satu-satunya sinyal update ke WhatsApp.
- avoid_cache deprecated sejak WA 2.25.9.78, WA selalu cache; jangan set flag itu.

### Suara stiker (koreksi scope 2026-12-14)

Repo resmi sekarang mendukung suara opsional per stiker: kolom
`sticker_sound_file_name`, file diserve lewat `stickers_asset/<pack_id>/<sound_file>`,
format .opus (Ogg Opus, direkomendasikan) atau .m4a (AAC tanpa edit list),
maks 256.000 byte (koreksi v1.3.7; sebelumnya tertulis 1.000.000), maks
10 detik, mono dinormalisasi dianjurkan, .opus tanpa gap granule, nama
file maks 128 karakter tanpa '/' atau '..'. Dokumen resmi menyebut
bunyi suara paket butuh WhatsApp Android >= 2.26.48.10; WA lebih lama
mengabaikan suara paket dan tetap menambahkan paketnya. KOREKSI user
2026-12-14: stiker suara native SUDAH bunyi normal di WA user 2.26.46.82 saat
dikirim dan diterima, jadi jangan klaim suara paket pasti tidak bunyi di HP
user; apakah suara paket Sstiker bunyi di versi itu belum terbukti sampai
dites langsung (buat paket bersuara, tambah ke WA, ketuk, kirim). UI wajib
jujur soal ini. Jangan sarankan update WA (user melarang).

## Bagian

1. v0.1.0 fondasi: kelola paket, import Photo Picker, editor geser/zoom/putar,
   export WebP 512 <=100KB loop kualitas, tray 96 PNG <=50KB otomatis,
   ContentProvider + Tambah ke WhatsApp/Business + status whitelist, CI rilis.
2. v0.2.0 editor lengkap: layer teks banyak (stroke, font, pill), hapus
   background (tongkat ajaib flood-fill toleransi, kuas hapus, kuas pulihkan),
   outline stiker dari alpha mask, gambar bebas, bentuk + mask potong,
   tempelan gambar kedua, emoji layer, filter, flip/putar 90, undo/redo.
3. v1.0.0 poles: in-app update GitHub Releases, pilih tray icon, tag emoji
   maks 3, duplikat paket, ekspor/bagikan stiker tunggal, suara per stiker
   (import .opus/.m4a tervalidasi + rekam maks 10 detik + pratinjau),
   layar Tentang/Bantuan, unit test JVM di CI, README.

## Di luar v1 (roadmap, jangan setengah jadi)

Hapus background AI/ML Kit, kamera, akun/cloud, trim audio dari file
panjang.

4. v1.1.0 animasi: decoder GIF89a + parser/mux animated WebP murni Kotlin
   (tanpa NDK; ANMF dari ALPH+VP8/VP8L per frame, terverifikasi libwebp),
   editor animasi (play/pause, trim, kecepatan, contain/cover,
   mask tongkat ajaib frame pertama + teks semua frame; outline animasi
   dihapus di v1.2.0 karena lag), dialog konflik
   paket statis/animasi, gambar statis ke paket animasi jadi 2 frame identik.

5. v1.2.0 redesign B Gelap Premium SELESAI (2026-12-14, per bagian):
   Bagian 1 token B + komponen bersama + Beranda + Detail paket + dialog
   paket. Bagian 2 editor statis/animasi + dialog lain + rilis v1.2.0.
   Garis luar editor animasi dihapus total (bikin lag; tetap ada di
   editor statis) dan preview animasi dirender di background thread
   (frame lama tetap tampil, tanpa cache bitmap besar).

6. v1.3.0 stiker dari video + suara asli (SELESAI 2026-12-14, per bagian):
   Bagian 1 mesin (probe, ekstrak frame MediaCodec maks 100 frame/512px,
   ekstrak audio remux AAC/Opus atau transcode AAC mono, rentang trim sama
   untuk frame+audio, progres+batal). Bagian 2 UI: tombol Video (Photo
   Picker VideoOnly) + Pilih file gambar/video, dialog paket animasi baru
   untuk paket statis berisi, layar persiapan (pratinjau VideoView dengan
   bunyi asli di rentang potongan, rotasi manual, slider mulai/durasi maks
   10 detik, fps 10/12/15, saklar suara asli, perkiraan frame), editor
   animasi dengan pratinjau audio mulai bersamaan dari awal rentang +
   trim/kecepatan dikunci untuk hasil video, simpan atomik webp+suara
   (tmp, validasi, backup, rename, rollback), badge suara thumbnail,
   validasi file suara aktual sebelum tambah ke WhatsApp, duplikat stiker
   menyalin suara. Rilis v1.3.0 versionCode 7.

7. v1.3.1 perbaikan audio video (2026-12-14): bug HP user video AAC LATM
   mono 22050Hz sound kosong karena kegagalan remux berbentuk Fail tidak
   fallback ke transcode. Semua kegagalan remux (Fail/Exception/validasi,
   kecuali batal) sekarang jatuh ke transcode AAC; csd-0 AAC disintesis
   bila format extractor tidak membawanya; offset pts audio container
   dikoreksi di remux+transcode; log debug audio per tahap dengan sebab
   spesifik. Batas paket pihak ketiga tetap 500KB/10 detik/1MB walau
   stiker audio native WA tersimpan user melebihinya. Rilis v1.3.1
   versionCode 8.

8. v1.3.2 perbaikan seek audio video (2026-12-15): log HP user video yang
   sama membuktikan csd-0 ada dan fallback transcode jalan, tetapi
   extractor melihat nol sample di remux dan transcode sesudah
   seekTo(0, SEEK_TO_PREVIOUS_SYNC) (sampleTime langsung -1). Strategi
   baru: start 0 tanpa seek; start > 0 seek, bila nol sample ulangi
   extractor segar scan dari awal membuang sample pts < start, di remux
   dan transcode. Log posisi audio: strategi, trackCount, audioTrack,
   sampleTrackIndex, firstPtsUs mentah, terlihat/tertulis. Rilis v1.3.2
   versionCode 9.

9. v1.3.3 pipeline audio video tahan kondisi (2026-12-15): koreksi
   akar bug v1.3.0-v1.3.2 — pts audio negatif sah (edit list/priming
   HE-AAC, packet pertama file user -161ms) diperlakukan code lama
   sebagai akhir file; dugaan seek v1.3.2 gugur oleh ffprobe file
   asli. Video terpilih disalin ke cache lokal dulu (maks 512MB,
   cleanup, gagal = error jujur) sebelum ekstraksi frame+audio.
   Pre-scan sample audio rentang trim + normalisasi timeline geseran
   konstan (negatif priming/terlambat sinkron tanpa geseran, offset
   container besar digeser ke 0), sample sebagian masuk trim diambil,
   timestamp keluaran tidak negatif, EOS hanya dari
   sampleTrackIndex/advance(). Rantai cadangan remux -> transcode ->
   decode timestamp sintesis dari urutan sample bila pts tidak
   monoton/rusak, titik masuk dari bukti pre-scan, log tahap+sebab
   tiap lapis, nol sample dalam trim = error spesifik di awal.
   HE-AAC: muxer remux memakai rate/kanal keluaran dari
   AudioSpecificConfig (core 22050 mono -> 44100 stereo), transcode
   membaca rate/kanal aktual output decoder. Matriks unit test
   kondisi pts + fixture MP4 sintetis ffmpeg di CI (file user tidak
   di-commit). Rilis v1.3.3 versionCode 10.

10. v1.3.4 penjaga duplikat gambar (2026-12-15): bukti paket "audio"
    user berisi stiker lama tanpa suara + stiker baru bersuara dengan
    file WebP identik byte-per-byte; WhatsApp hanya menampilkan satu
    (yang lama) di tray. Deteksi SHA-256 isi file WebP di dalam satu
    paket pada semua jalur simpan (editor statis, editor animasi/video,
    duplikat stiker, import lewat editor); hash disimpan di packs.json
    ("hash"), data lama dihitung dari file saat dibutuhkan tanpa
    mengubah format lama. Dialog "Gambar ini sudah ada di paket" +
    konteks suara, pilihan Ganti yang lama (disarankan kecuali
    membuang suara lama; posisi urutan dipertahankan, file gambar +
    suara lama dihapus, image_data_version naik), Tetap simpan
    keduanya (peringatan WA hanya menampilkan satu), Batal (hasil edit
    tetap di editor). Duplikat stiker diperingatkan sebelum menyalin.
    Badge Duplikat di grid paket. Tambah ke WhatsApp memperingatkan
    paket yang sudah terlanjur duplikat dengan pilihan perbaiki
    otomatis (pertahankan yang bersuara; sama-sama bersuara/tidak,
    pertahankan yang lebih baru; file yang dibuang ikut dihapus) atau
    lanjut apa adanya. Hash sama di paket lain tetap boleh. Pipeline
    audio video v1.3.3 tidak diubah. Rilis v1.3.4 versionCode 11.

11. v1.3.5 anti paket hantu tanpa root (2026-12-18): bukti HP user WA
    2.26.48.78, paket yang dihapus (dari WA maupun Sstiker) tetap tampil
    di tray sampai WA force-stop + clear cache; suara paket resmi
    terbukti bunyi di versi itu. API resmi tidak punya perintah
    hapus/segarkan paket, jadi tanpa root: dialog hapus mengecek
    whitelist WA+Business, paket yang sudah masuk (atau tidak bisa
    dicek) diperingatkan urutan benar (hapus dulu di WA lewat panel
    stiker > Kelola, baru di Sstiker) + tombol Buka WhatsApp; paket
    belum masuk WA tanpa peringatan. Sebelum paket dihapus dari data
    Sstiker, image_data_version naik + notifyChange URI provider
    (metadata, metadata/<id>, stickers/<id>), sesudah terhapus notify
    lagi supaya WA membaca ulang. Tidak ada tombol Segarkan WhatsApp
    karangan dan tidak ada root. Rilis v1.3.5 versionCode 12.

12. v1.3.6 batas byte desimal + Perkecil (2026-12-18): bukti stiker
    animasi user 508.156 byte lolos encoder lama (batas salah
    500*1024=512.000) lalu ditolak WhatsApp
    (handleStickerPackPreviewResult/failed); validatePackContents
    memang dipanggil dengan ukuran file aktual, tapi limit-nya sama
    salahnya dan pesannya tidak menyebut nomor stiker. Perbaikan:
    WaSpec batas resmi desimal (statis 100.000, animasi 500.000, tray
    50.000, suara 1.000.000 byte) untuk validasi/badge + target encode
    margin aman 1.000 byte di bawahnya (99.000/499.000/49.000/999.000)
    untuk semua jalur encode (statis, animasi, tray, suara hasil
    video; suara impor tetap boleh sampai batas resmi). Validasi
    sebelum Tambah memakai ukuran file aktual, pesan menyebut nomor
    stiker + ukuran byte + batas, Tambah diblokir. Badge Kegedean
    merah di grid + peringatan nomor stiker. Aksi Perkecil di menu
    stiker kegedean: decode frame WebP animasi/statis tersimpan,
    encode ulang ke target aman, tulis atomik tmp+backup+rename,
    suara tetap, hash+ukuran+frame/durasi diperbarui,
    image_data_version naik + notifyChange provider. Log debug
    mencatat blokir/mulai/hasil Tambah ke WA (resultCode,
    validation_error, ukuran tiap stiker, batas) dan perkecil;
    pangkas otomatis maks 200 baris/64KB terakhir; tombol Bersihkan
    log di Tentang sudah ada sejak sebelumnya dan tetap terlihat.
    Rilis v1.3.6 versionCode 13.

13. Layar proses v1.3.6 (desain final terkunci user): layar penuh
    Gelap Premium saat ekstrak video, encode simpan animasi, dan
    Perkecil. Cincin progres kotak membulat besar di tengah, garis
    hijau WA mulai pojok kiri atas searah jarum jam, ujung menyatu
    di pojok kiri atas saat 100% (Canvas PathMeasure/getSegment,
    StrokeCap.Round), persentase besar di dalam kotak, teks tahap
    nyata + strip frame menyala bergantian di bawahnya. Persen dari
    pekerjaan nyata per rentang tahap, bukan persen palsu. Tanpa
    maskot/equalizer. Cancel yang sudah ada (ekstrak video) tetap
    bisa dipakai dari layar proses.

14. v1.3.7 suara selalu Ogg Opus mono 48 kHz (2026-12-18): log HP user
    paket 3 stiker animasi bersuara ditolak WA dua kali
    (handleStickerPackPreviewResult/failed) padahal ukuran stiker
    438.752/498.130/492.662 byte, tray 11.132 byte, suara m4a remux
    HE-AAC 68.157 byte/8.059 ms semua di dalam batas; paket tes
    "audio tes" Ogg Opus mono 48 kHz terbukti diterima + berbunyi di
    WA 2.26.48.78 yang sama. Terbukti dari code: jalur remux AAC lama
    meng-clamp pts pertama -21.814us ke 0 sehingga durasi sample
    pertama menyusut 46.440us -> 24.626us dan container MPEG-4 hasil
    MediaMuxer tidak bisa dibuktikan bebas edit list (syarat resmi
    .m4a tanpa edit list) dari code saja. Perbaikan: remux dihapus,
    semua jalur suara (video, import format apa pun yang decoder bisa
    baca, rekaman) transcode ke Ogg Opus mono 48 kHz 64 kbps lewat
    MediaCodec audio/opus (API 29+) + muxer Ogg murni Kotlin (granule
    kontinu tanpa gap, pre-skip dari csd-1/default 312, trim akhir ke
    panjang PCM asli, CRC terverifikasi cocok file paket tes terbukti).
    API 26-28 tanpa encoder Opus: fallback jujur AAC .m4a + log.
    WaSpec suara 256.000 byte, target encode/konversi 255.000.
    Migrasi suara lama otomatis sebelum Tambah ke WA dan saat
    Perkecil: konversi semua suara non-Opus/stereo/kegedean/magic
    salah dalam paket, atomik rollback per paket, metadata +
    image_data_version naik + notifyChange, layar proses cincin kotak
    menampilkan konversi; paket user sekarang bisa masuk tanpa buat
    ulang. Validasi sebelum Tambah mencakup nama aman, magic bytes
    cocok ekstensi (OggS+OpusHead/ftyp), ukuran <=256.000, durasi
    <=10 detik, file ada; pesan menyebut nomor stiker + alasan. Log
    [wa] mencatat format/ukuran/durasi suara tiap stiker + alasan
    blokir/konversi. Rilis v1.3.7 versionCode 14.
