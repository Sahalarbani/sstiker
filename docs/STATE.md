# STATE

- 2026-12-14 Bagian 1 v0.1.0 SELESAI: commit d3846f7, CI run 49147804036
  hijau satu run (unit test + assembleRelease signed + publish release),
  rilis https://github.com/Sahalarbani/sstiker/releases/tag/v0.1.0
  APK Sstiker-v0.1.0.apk 1.250.530 byte. Keystore stabil di
  ~/workspace/sstiker/signing/ (di luar repo), secrets GitHub terpasang.
  Belum terbukti di HP: tambah ke WhatsApp (butuh install + tes user).
- Koreksi suara user 2026-12-14: stiker suara native bunyi normal di WA
  2.26.46.82 user; suara paket Sstiker belum terbukti bunyi/tidak di versi
  itu (dokumen resmi menyebut butuh >=2.26.48.10) - jangan klaim pasti
  tidak bunyi; masuk daftar tes manual.
- 2026-12-14 Bagian 2 v0.2.0 SELESAI: commit 35e1600, CI run 49148370879
  hijau, rilis https://github.com/Sahalarbani/sstiker/releases/tag/v0.2.0
  Editor lengkap: layer teks (stroke/font/pill), tongkat ajaib flood-fill +
  kuas hapus/pulihkan, outline alpha mask, gambar bebas, bentuk + mask,
  tempelan, filter/flip/putar 90, undo/redo 15 snapshot.
- 2026-12-14 Bagian 3 v1.0.0 SELESAI: commit ac37506 + perbaikan 3cbb8de
  (CI pertama merah: import dp hilang di Extras.kt, run 49148725169),
  CI run 49148980367 hijau, rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.0.0
  APK Sstiker-v1.0.0.apk 1.332.454 byte. Isi: suara per stiker (import
  .opus/.m4a tervalidasi ekstensi=format asli/<=1MB/<=10dtk, rekam AAC
  maks 10 dtk, pratinjau, kolom sticker_sound_file_name + serve file),
  in-app update GitHub Releases (digest+package+versi+signature),
  tray pilihan stiker/gambar/otomatis, tag emoji maks 3, duplikat paket,
  ekspor PNG/WebP ke galeri + bagikan, Tentang/Bantuan jujur soal suara.
  Unit test: validasi paket, identifier, loop kualitas, flood-fill,
  SemVer, validasi suara, tag emoji - jalan di CI.
  Belum terbukti di HP: install, tambah ke WA, suara paket bunyi di
  WA 2.26.46.82 user, rekam suara, in-app update. Butuh tes user.
- 2026-12-14 AUDIT + v1.0.1 (laporan user di HP: paket "stiker tiktok"
  terbuat 0/30, tambah gambar gagal toast "Gambar tidak bisa dibaca."):
  TERBUKTI dari code v1.0.0: decodeUri membuka openInputStream Uri DUA kali
  (bounds lalu decode) tanpa try/catch, tanpa cek bounds -1, tanpa EXIF,
  tanpa ImageDecoder fallback; semua pemanggil menelan sebab jadi toast
  generik (tempelan bahkan diam total). Tidak ada crash di HP, jadi decode
  mengembalikan null / stream kedua null. DUGAAN TERKUAT penyebab di gambar
  user: stream provider picker/cloud tidak bisa dibuka ulang, atau format
  yang BitmapFactory gagal (mis. HEIF/AVIF/WebP animasi dari unduhan
  TikTok) — format persis gambar user tidak diketahui (galeri tidak dibuka
  demi privasi), jadi v1.0.1 menutup kedua jalur sekaligus + log debug
  membuktikan sebabnya bila masih gagal.
  Perbaikan v1.0.1: bytes Uri dibaca SEKALI (batas 32MB), decode dari bytes,
  BitmapFactory -> fallback ImageDecoder API28+ (frame pertama GIF/WebP
  animasi), EXIF orientation diterapkan (jalur factory saja), pesan gagal
  spesifik per sebab, log debug filesDir (mime/ukuran/dimensi/exception,
  tanpa nama file/isi gambar) bisa dibagikan dari Tentang.
  Temuan audit lain TERBUKTI dari code dan diperbaiki: simpan editor gagal
  encode membuang hasil edit (sekarang tetap di editor) + tulis file tanpa
  catch; refreshTray decode+tulis di main thread; thumbnail decode 512
  penuh (sekarang sampling 256); redo stack tanpa batas (sekarang 15);
  rotasi layar menghancurkan editor (configChanges); packs.json rusak
  diam-diam mengosongkan paket lalu tertimpa (sekarang backup .corrupt,
  save mengembalikan Boolean + toast); provider WA path traversal packId
  (sekarang validasi segmen + canonical path); tambah ke WA tidak cek file
  tray/stiker ada (sekarang divalidasi sebelum intent); import suara
  menyalin file tanpa batas sebelum validasi (sekarang batas 1MB saat
  salin) + rename tanpa cek; ekspor galeri Android 8-9 tanpa izin storage
  bisa crash + entri pending yatim (sekarang fallback folder app + cleanup
  + catch); bagikan tanpa catch; cek update gagal jaringan dikira versi
  terbaru (sekarang error dibedakan); duplikat paket copy tanpa catch dan
  suara tercatat walau file tidak tersalin.
  Belum terbukti/dugaan (tidak diubah membabi buta): proses mati saat editor
  terbuka tetap kehilangan draft (rotasi sudah aman); rekam suara race
  stop ganda belum terbukti di HP; rasa editor Helio G35.
  Unit test baru: sample size, EXIF mapping, klasifikasi error decode.
  File contoh JPG/PNG/WebP/GIF + animasi dibuat lokal dan header-nya valid;
  decode Android-nya hanya terbukti lewat tes HP user (batas bukti).
  CI v1.0.1: run 49150587014 merah (Unresolved toast, urutan fungsi lokal),
  49150789488 merah (ekspektasi unit test sample size), 49151060310 HIJAU
  commit 9d3158f, rilis v1.0.1 APK 1.332.474 byte signature sama.
- 2026-12-14 ANIMASI (laporan user: impor GIF jadi tidak bergerak; log
  v1.0.1 jpeg/webp statis ok). Akar masalah: <=v1.0.1 GIF/WebP animasi hanya
  diambil frame pertama (animasi tadinya roadmap). Bagian 1 mesin animasi:
  GifDecoder GIF89a murni Kotlin (LZW/interlace/disposal/transparansi,
  fixture PIL terverifikasi + decoder referensi Python lolos sebelum port),
  WebPAnim parser+mux murni Kotlin TANPA NDK (ANMF dari ALPH+VP8/VP8L hasil
  encode statis per frame; mux format sama terbukti didecode libwebp via
  Pillow lokal + langkah verifikasi di CI, alpha utuh, struktur sama dengan
  animated WebP buatan Pillow; x/y ANMF tersimpan dibagi 2, terverifikasi
  dari file Pillow sub-rect). AnimEngine: deteksi animasi dari bytes,
  compositing WebP (rect/blend/dispose), encode loop kualitas->frame-skip
  <=500KB + verifikasi parse ulang 512/frame/durasi<=10dtk. Model
  pack.animated + sticker.animated/frames/durationMs kompatibel mundur
  (data lama = statis), provider animated_sticker_pack, validasi homogen +
  ukuran per jenis. UI editor animasi menyusul Bagian 2 v1.1.0.
- 2026-12-14 Bagian 2 v1.1.0 UI animasi: import GIF/WebP animasi (Photo
  Picker + Pilih file OpenDocument image/*), paket kosong jadi animasi,
  konflik statis<->animasi lewat dialog (paket animasi baru / 2 frame
  identik), badge ANIMASI, editor animasi (play/pause, trim detik,
  kecepatan 0.5-2x, contain/cover, outline per frame, mask tongkat ajaib
  frame pertama untuk semua frame, teks/emoji semua frame, perkiraan
  ukuran, progres encode, gagal tetap di editor), thumbnail frame pertama
  + label frame/durasi (ringan Helio G35), ekspor/bagikan WebP animasi apa
  adanya, tray frame pertama, Tentang diperbarui. CI Bagian 1 run
  49152313918 merah hanya assertEquals Long di GifDecoderTest (compile
  utama lolos), diperbaiki di commit v1.1.0 ini.
- 2026-12-14 v1.1.0 SELESAI: commit fa62dc9 (Bagian 1, CI 49152313918 merah
  assertEquals Long test) + e15515b (Bagian 2 UI, CI 49152632520 merah
  assert yang sama baris xor) + 257138c perbaikan, CI 49152923375 HIJAU
  (unit test GIF/WebP/anim logic + verifikasi animated WebP libwebp +
  assembleRelease signed + publish), rilis v1.1.0 APK 1.365.244 byte
  (naik 32.770 byte dari v1.0.1, tanpa native lib/ABI baru, signature sama).
  Belum terbukti di HP: update in-app, impor GIF user yang sama, simpan,
  tambah paket animasi ke WA, bergerak di tray + terkirim, suara di paket
  animasi, rasa editor Helio G35.
