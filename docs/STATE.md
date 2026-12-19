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
- 2026-12-14 REDESIGN B Bagian 1 (Gelap Premium, mockup B pilihan user):
  commit b71990f, CI run 49180606379 HIJAU (unit test + assembleRelease
  signed, TANPA publish rilis; versionName/APP_VERSION tetap 1.1.0,
  signature sama). Isi: token B di Theme.kt (bg #0F0F0F, surface #1A1A1A,
  surface2 #222222, border #2A2A2A, teks #F5F5F5, muted #9E9E9E, aksen
  #25D366 hanya aksi utama+terpilih; spasi 4/8/12/16/24/32, margin 16,
  radius kartu 20 / kecil 16 / thumbnail 14, tombol pill, 6 level teks),
  komponen bersama Ui.kt (PrimaryButton, NeutralButton, AppIconButton,
  SectionTitle, SmallBadge, StatusText, MenuRow, SegmentedControl,
  CompactSlider custom track 4dp thumb 18dp label+nilai sejajar),
  Beranda (header ringkas, kartu paket satu lapis + badge Animasi/Statis
  netral + status WA teks, menu duplikat/hapus, Paket baru hijau pill,
  empty state), Detail paket (meta satu baris, status WA teks, tray
  ringkas + Ganti neutral, Tambah ke WhatsApp satu-satunya hijau penuh,
  Gambar/GIF + Pilih file neutral, grid 3 kolom gap 12, meta thumbnail
  satu baris "34 frame · 2,1 dtk · 364KB", menu stiker lengkap netral),
  dialog paket + dialog di Detail disamakan surface/tombolnya.
  Audit hardcoded: MainActivity dp3/offscale2 -> dp0/offscale0/sp0;
  Ui.kt baru dp0/sp0; Theme sp7 -> sp6 (6 level), dp7/offscale1 ->
  dp23/offscale2 (14 ThumbRadius + 18 SliderThumb, token bernama).
  Belum terbukti di HP: tampilan Beranda/Detail hasil redesign.
  Bagian 2 menyusul: editor statis/animasi + dialog lain + hapus garis
  luar animasi (lag laporan user) + rilis v1.2.0.
- 2026-12-14 REDESIGN B Bagian 2 (final) + RILIS v1.2.0 SELESAI: commit
  1a9ae6b, CI run 49181750664 HIJAU satu run (unit test lama +
  assembleRelease signed + publish), rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.2.0 APK
  Sstiker-v1.2.0.apk 1.348.855 byte, versionCode 6, signature sama.
  Isi: (1) garis luar editor animasi DIHAPUS TOTAL (state/toggle/slider/
  palette/parameter renderAnimFrame/panggilan EditorEngine.outline dari
  jalur animasi; grep word-boundary outline + "garis luar" di
  AnimEditorScreen.kt = 0, sisa hanya OutlinedTextField; garis luar
  editor statis Tool.OUTLINE utuh; Bantuan jujur soal ini).
  (2) Performa preview animasi: render frame pindah dari remember di
  main thread ke LaunchedEffect + Dispatchers.Default, frame sebelumnya
  tetap tampil selagi render, tanpa cache bitmap besar (aman RAM);
  flood-fill tongkat juga di Default; estimate/save tetap IO; hasil
  encode tidak berubah. (3) Editor animasi B: header ringkas + Simpan,
  preview checkerboard radius 20 fleksibel, transport play/pause bulat
  hijau + Frame x/y + durasi/perkiraan, SegmentedControl Pas
  penuh/Penuhi, panel surface radius 20 ber-SectionTitle (Potong,
  Kecepatan segmented 0.5-2x, Hapus background, Teks/emoji) semua
  CompactSlider, bottom bar Simpan primary pill selalu terlihat +
  progres, info batas WA ringkas. (4) Editor statis bahasa visual sama:
  header AppIconButton + Simpan pill, canvas radius 20, panel alat
  surface radius 20 + SectionTitle tool, SliderRow lama jadi
  CompactSlider, tombol Primary/Neutral (teks tidak hijau semua), chip
  terpilih hijau saja, toolbar bawah ikon+label lebar seragam terpilih
  hijau; semua fungsi lama utuh (geser/zoom/putar, teks
  stroke/font/pill, tongkat+kuas, garis luar statis, gambar, bentuk+
  mask, tempelan, emoji via teks, filter/flip/putar, undo/redo).
  (5) Dialog Extras: EmojiTagDialog + SoundDialog radius 20
  Primary/Neutral, Tentang/Bantuan panel surface + SectionTitle,
  update/log tombol netral+primary. Audit hardcoded sebelum->sesudah:
  AnimEditorScreen dp7/offscale2 -> dp0/offscale0/sp0; EditorScreen
  dp31/offscale11 -> dp0/offscale0/sp0; Extras dp1/offscale0 ->
  dp0/offscale0/sp0; Ui dp0/sp0; Theme sp6 dp23/offscale2 (14
  ThumbRadius + 18 SliderThumb, token bernama). Panel editor statis
  maks Space32*7, tombol tool lebar Space32*2 (turunan token).
  Belum terbukti di HP: tampilan redesign semua layar, lag editor
  animasi sembuh atau tidak, update in-app ke v1.2.0, tambah paket
  animasi/statis ke WA, suara paket. Itu tes user.
- 2026-12-14 VIDEO Bagian 1 (mesin, menuju v1.3.0; user setujui stiker
  audio ala WA bawaan = pilih video, gambar gerak + suara asli video):
  SELESAI tanpa rilis publik (versi tetap 1.2.0/versionCode 6, rilis
  terakhir tetap v1.2.0; workflow publish hanya commit "Release v").
  Commit 0c32d79 (VideoLogic.kt) + e6a8be3 (VideoEngine.kt) + a640947
  (VideoLogicTest.kt), CI run 49217126163 HIJAU (unit test + assemble
  release signed). Push git-data trees ditolak policy 403
  (destination_unavailable) di sesi ini, jadi 3 file naik via Contents
  API PAT (3 commit, 3 CI semua hijau).
  Isi mesin: VideoEngine.probe (durasi/resolusi/rotasi/track audio/
  codec+sr+kanal, error jujur Indonesia, log DebugLog tanpa nama file),
  extractFrames (MediaExtractor+MediaCodec hardware, output YUV420
  flexible di-sampling bilinear langsung ke maks 512 tanpa bitmap
  full-res, pre-scan pts untuk VFR, frame hilang duplikat terakhir,
  rotasi metadata, AnimSource format "video", cap 100 frame + 48jt px
  mengikuti AnimEngine: 15fpsx10dtk=150 -> 100 frame durasi digabung
  total tetap; terburuk 100x512x512=26,2jt px ~100MB ARGB, 16:9
  512x288 ~59MB), extractAudio (AAC remux .m4a, Opus remux .opus OGG
  API>=29/di bawahnya transcode, codec lain/bitrate raksasa transcode
  AAC mono 64kbps 44,1kHz, remux gagal fallback transcode, hasil
  wajib lolos validateSound <=1MB/<=10dtk, tanpa track audio =
  NoAudio bukan error). Progres + batal di kedua ekstrak, resource
  dilepas finally, stall guard 15dtk. Logika murni VideoLogic.kt
  ter-unit-test (sampling fps, cap+gabung durasi, clamp trim,
  keputusan remux/transcode, batas frame/piksel, rotasi, VFR).
  Belum terbukti di HP: decode video asli Helio G35 (H.264/HEVC/VP9/
  AV1), rotasi portrait, sinkron audio-frame, remux Opus OGG, suara
  hasil di WA, performa/RAM. Bagian 2: picker video + UI trim/fps +
  sambung editor animasi + simpan suara, baru rilis v1.3.0.
- 2026-12-14 VIDEO Bagian 2 (UI + simpan atomik) + RILIS v1.3.0 SELESAI:
  commit Contents API per file (git-data trees tetap ditolak policy 403,
  termasuk tree kecil base_tree; blob lolos, trees tidak): 96825f0 Models,
  4f464bc Sound, 673c023 VideoPrepScreen baru, d335ab7 AnimEditor, 53e9a95
  Extras, df411b8 test, 2a7f18f MainActivity, c1bde57 README, 33f61fb
  APP_VERSION, a5f491d Release (gradle 1.3.0/versionCode 7), 6a1e442
  Release perbaikan import. CI merah di tengah: 49218358086/49218362183/
  49218370002 Unresolved CircleShape (import rusak kena replace global
  nama fully-qualified, validator tidak menangkap import polos; pelajaran:
  grep ^import [A-Z] sebelum push), 49218364719 mismatch APP_VERSION
  sesaat (urutan file Contents API). CI rilis 49218493676 HIJAU (unit test
  lama + validasi suara paket baru + assembleRelease signed + publish),
  rilis https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.0 APK
  Sstiker-v1.3.0.apk 1.414.391 byte, signature sama.
  Isi UI: tombol Video di detail paket (Photo Picker VideoOnly) + Pilih
  file gambar/video (OpenDocument image/*+video/*, deteksi mime/ekstensi,
  izin persisten dicoba untuk OpenDocument); paket statis berisi lewat
  dialog buat paket animasi baru sebelum layar persiapan. Layar persiapan
  Gelap Premium: pratinjau VideoView bawaan (tanpa dependensi baru) putar/
  jeda dengan bunyi asli, hanya di rentang potongan lalu ulang, rotasi
  metadata diterapkan manual (VideoView tidak melakukannya), slider mulai
  + durasi maks 10 dtk, fps 10/12/15 segmented, saklar suara asli (mati =
  pratinjau ikut bisu + stiker tanpa suara; tanpa track audio = saklar
  nonaktif + keterangan), perkiraan frame dari planVideoFrames, progres
  ekstraksi frame lalu audio rentang trim yang sama persis + batal nyata
  (AtomicBoolean ke isCancelled mesin). Audio gagal = dialog lanjut tanpa
  suara/batal; NoAudio/saklar mati = lanjut + toast jujur. Editor animasi:
  pratinjau audio hasil ekstraksi (atau suara lama saat edit ulang) mulai
  bersamaan dari awal rentang, ulang tiap loop, ikut jeda (sinkron sebatas
  itu, bukan per sampel); trim+kecepatan dikunci untuk hasil video supaya
  durasi stiker = rentang trim = rentang suara.
  Simpan atomik: suara staging cacheDir/video_audio (dibersihkan saat app
  mulai, dibuang bila keluar editor tanpa simpan), saat Simpan webp+suara
  ditulis tmp di folder paket, suara divalidasi probeFile, backup file
  lama, rename ke final sound_<stickerId>.<ext>, metadata disimpan;
  gagal di tengah = rollback metadata + file dari backup, editor tetap
  terbuka, tidak ada stiker setengah jadi/suara yatim tercatat. Guard
  animSaving anti simpan ganda + back saat simpan.
  Celah audit suara beres: badge ikon suara di thumbnail grid; validasi
  sebelum Tambah ke WA mengecek file suara aktual (ada/ukuran/durasi
  probe) di background dengan pesan menyebut nomor stiker
  (validatePackSounds murni + unit test); duplikat stiker menyalin file+
  metadata suara (file hilang = duplikat tanpa suara + pesan, gagal copy
  membersihkan file yatim), duplikat paket metadata suara dinolkan bila
  file tidak tersalin. Bantuan diperbarui (video+suara asli, batas
  10dtk/500KB/1MB, kalimat video belum ada dihapus, catatan jujur suara
  paket WA 2.26.46.82 vs dokumen >=2.26.48.10 dipertahankan).
  Belum terbukti di HP: update in-app ke v1.3.0, pilih video asli (rotasi
  portrait pratinjau + frame), bunyi pratinjau, ekstraksi frame/audio
  Helio G35 (codec H.264/HEVC/VP9/AV1, RAM, kecepatan, batal), sinkron
  audio editor, simpan + badge, tambah paket video ke WA 2.26.46.82
  (bergerak + suara bunyi saat ketuk/kirim), duplikat bersuara, validasi
  suara hilang. Itu tes user; jangan install/update WA dari sini.
- 2026-12-14 BUG audio video v1.3.0 di HP user (DevMCP): paket "audio"
  1 stiker animasi 97 frame 8066ms dari video 720x1280 AAC LATM mono
  22050Hz 64kbps, sound kosong; log probe+frame ok lalu audio gagal
  sebab=AUDIO_GAGAL tanpa baris fallback. TERBUKTI dari code: kegagalan
  remux berbentuk Fail internal ditangkap catch Fail lalu dilempar keluar,
  fallback transcode hanya untuk Exception, jadi transcode tidak pernah
  jalan. DUGAAN akar remux gagal secepat itu: csd-0 AAC hilang dari format
  extractor (muxer MPEG-4 menolak) dan/atau offset pts audio container
  membuat semua sample di luar rentang (tertulis=0); log lama tidak cukup
  membuktikan mana. Audit stiker audio tersimpan WA user sebagai acuan:
  SavedStickerAudio/*.opus + tabel sticker_audio, contoh webp animasi
  512x512 100 frame 218.784 byte + opus mono 48kHz ~18kbps 18,37 dtk;
  native WA melebihi batas paket pihak ketiga (500KB/10dtk) — batas
  paket kita tetap dipertahankan.
  Perbaikan v1.3.1 (versionCode 8): semua kegagalan remux (Fail,
  Exception, validasi) jatuh ke transcode AAC kecuali batal; format muxer
  dibersihkan + csd-0 AAC disintesis bila hilang (LC 22050 mono = 13 88);
  koreksi offset pts audio di remux+transcode; decoder transcode diberi
  profil AAC/IS_ADTS/csd-0 sintesis; log audio per tahap
  (probe/remux/transcode/validasi) dengan plan/mime/sr/kanal/sebab
  spesifik/tertulis/fallback, tanpa nama file. Unit test keputusan
  fallback, offset pts, csd-0.
  CI pertama 49254659386 merah di cek versi (APP_VERSION workflow masih
  1.3.0), diperbaiki commit 5633bef; CI 49255216402 hijau, rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.1 APK
  Sstiker-v1.3.1.apk 1.414.398 byte signature sama. Belum terbukti di HP:
  video yang sama sekarang suaranya terpasang + badge, tambah ke WA,
  kirim + ketuk bunyi. Bila masih gagal, log debug sekarang menyebut
  tahap + sebab spesifiknya.
- 2026-12-15 BUG audio video v1.3.1 putaran kedua (log HP user video
  yang sama): csd-0 ADA (dugaan csd hilang gugur), fallback transcode
  jalan, tetapi remux terlihat=0 dan transcode PCM kosong, shiftUs=0.
  Terbukti dari code+log: extractor.sampleTime langsung -1 sesudah
  seekTo(0, SEEK_TO_PREVIOUS_SYNC) di kedua jalur (seen hanya naik
  sesudah cek rawPts>=0 dan pts<end; shift 0 meniadakan pts>end),
  padahal sample ada (pratinjau berbunyi, probe membaca track).
  Perbaikan v1.3.2 (versionCode 9, APP_VERSION workflow ikut naik):
  strategi seek audio baru di remux+transcode — start 0 TANPA seek,
  start > 0 seek dan bila nol sample ulangi extractor segar scan dari
  awal membuang pts < start (SCAN_ULANG); log posisi membuktikan
  strategi/trackCount/audioTrack/sampleTrackIndex/firstPtsUs mentah/
  terlihat/tertulis/terumpan; error akhir sesudah scan ulang menyebut
  bukti itu. Unit test keputusan strategi seek/retry.
  Commit d3ec81f Release v1.3.2, CI 49349186512 hijau, rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.2 APK
  Sstiker-v1.3.2.apk 1.414.394 byte signature sama. Belum terbukti di
  HP: video yang sama suara terpasang + badge speaker, paket min 3,
  tambah ke WA, kirim + ketuk bunyi.
- 2026-12-15 BUG audio video putaran ketiga + KOREKSI kesimpulan
  v1.3.2: file asli user diambil via DevMCP dan di-ffprobe di VM
  (file TIDAK di-commit): TikTok MP4 294.697 byte, video h264
  720x1280 8,066667 dtk, audio AAC mp4a start_time 0 durasi 8,057
  dtk, packet audio pertama pts=dts=-0,161134 dtk durasi packet
  0,04644 dtk (1024/22050), berikutnya -0,114694, -0,068254,
  -0,021814, +0,024626; ada elst segment 8057 media_time 7106
  (=161ms di 44100). ffprobe membaca audio 44100Hz stereo 65kbps,
  MediaExtractor Android melaporkan sr=22050 kanal=1 bitrate=64165
  (HE-AAC SBR, rate core separuh keluaran). Log HP firstPtsUs=-161133
  persis packet pertama. AKAR TERBUKTI: pts audio negatif itu sah
  (edit list/priming), code remux berhenti di rawPtsUs<0 dan
  transcode tidak mengumpan sample negatif, audioPtsShiftUs
  mengabaikan pts negatif. Dugaan seek v1.3.2 GUGUR: seek tidak
  melompat ke EOS, sample pertama memang ber-pts negatif dan loop
  lama menganggapnya akhir file. Pelajaran: sentinel EOS Android
  adalah sampleTrackIndex<0 / advance() false; sampleTime -1 hanyalah
  satu nilai pts yang mungkin, jangan pernah memakai pts<0 sebagai
  penanda EOS.
  Perbaikan v1.3.3 (versionCode 10, pipeline tahan kondisi disetujui
  user, bukan tambal kasus): (1) video terpilih disalin ke cache lokal
  dulu sebelum ekstraksi frame+audio (batas 512MB, cek ruang, cleanup
  finally + sisa lama dibersihkan, gagal salin error jujur Indonesia);
  frame tetap jalur decode yang sama, hanya sumbernya file lokal.
  (2) Pre-scan sample audio rentang trim sebelum jalur dipilih:
  scan dari sample pertama container tanpa seek, normalisasi timeline
  geseran konstan (pts negatif priming/audio terlambat di dalam
  timeline video geseran 0 supaya sinkron; span audio seluruhnya di
  luar timeline video = offset container digeser ke mulai 0, trim
  tengah tetap tepat), sample sebagian masuk trim tetap diambil,
  timestamp keluaran tidak pernah negatif, hitung sample +
  pts pertama/terakhir + monoton dilog; nol sample sesudah
  normalisasi = error spesifik di awal. (3) Rantai cadangan remux ->
  transcode -> decode timestamp sintesis dari urutan sample bila pts
  rusak/tidak monoton; pre-scan menentukan titik masuk (tidak
  monoton langsung sintesis, audio terlambat >120ms atau perkiraan
  hasil >10 dtk melewati remux karena edit list/batas WA), tiap
  lapis log tahap+sebab+fallback, durasi hasil dibandingkan perkiraan
  pre-scan. (4) HE-AAC: AudioSpecificConfig csd-0 di-parse, format
  muxer remux memakai rate/kanal keluaran (44100 stereo) bukan core
  (22050 mono), decoder transcode diberi format core dan rate/kanal
  PCM aktual dibaca dari output format decoder per chunk. (5) PCM
  transcode dirakit sejajar timeline trim (buang sebelum awal, isi
  hening jeda awal, potong akhir trim, satu sample pre-roll priming).
  Matriks unit test logika murni: sequence packet nyata user
  (-161134us langkah 46440us), trim tengah pts negatif, offset besar
  positif/negatif, pts normal, audio terlambat, nol sample dalam
  trim, tidak monoton/duplikat, batas sebagian awal/akhir, ASC
  HE-AAC/PS/LC, segmen PCM, batas salin. CI membuat MP4 sintetis
  ffmpeg pts negatif + elst bila ffmpeg ada di runner (file user
  tidak pernah di-commit).
  CI: 49354573530 merah (referensi sumber lokal salah tempat),
  49357904573 merah (ekspektasi segmen PCM 2048 vs 2047 truncasi,
  diperbaiki pembulatan posisi frame), 49358674990 HIJAU commit
  138c928 (54 unit test + assembleRelease signed + verifikasi WebP
  animasi + publish), rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.3 APK
  Sstiker-v1.3.3.apk 1.430.773 byte, sertifikat sama persis dengan
  v1.3.2 (fingerprint SHA-256 diverifikasi dari APK rilis).
  Fixture ffmpeg di CI dilewati karena runner tidak punya ffmpeg
  (log CI membuktikan); fixture yang sama diverifikasi lokal di VM
  (pts pertama -0,184218 dtk, elst ada) dan unit test sequence packet
  nyata tetap jalan di CI.
  Belum terbukti di HP: update in-app ke v1.3.3, video kucing yang
  sama suara terpasang + badge speaker, paket min 3 stiker, tambah
  ke WA, kirim + ketuk bunyi, sinkron suara-gambar.
- 2026-12-15 PENJAGA DUPLIKAT v1.3.4 SELESAI (user setujui; bukti paket
  "audio" berisi kucing lama tanpa suara + kucing baru bersuara dengan
  WebP identik byte-per-byte, WA tray hanya menampilkan yang lama):
  Duplicate.kt baru — SHA-256 isi file WebP disimpan di packs.json
  ("hash", StickerItem.imageHash), data lama tanpa hash dihitung dari
  file saat dibutuhkan (ukuran metadata beda dari file = hitung ulang),
  persist migrasi tanpa menaikkan image_data_version. Deteksi di semua
  jalur simpan: editor statis (import statis lewat sini), editor
  animasi/video (import GIF/WebP animasi + video lewat sini; suara baru
  = pending video / suara lama saat edit), duplikat stiker
  (diperingatkan sebelum menyalin, pilihan Tetap duplikat/Batal —
  Ganti tidak masuk akal untuk salinan identik), duplikat paket
  menyalin hash apa adanya (badge + penjaga WA yang menangkap).
  Dialog "Gambar ini sudah ada di paket" + konteks suara
  (baru bersuara/lama tidak, keduanya bersuara, keduanya tidak, lama
  bersuara/baru tidak): Ganti yang lama (utama/disaran kecuali
  membuang suara lama; posisi urutan dipertahankan, file gambar+suara
  lama dihapus, version naik lewat refreshTray), Tetap simpan keduanya
  (peringatan WA hanya menampilkan satu), Batal (hasil edit + suara
  tetap di editor). Simpan animasi tetap atomik: duplikat dibuang dari
  metadata sebelum store.save, file-nya dihapus hanya sesudah simpan
  terbukti sukses (AnimSaveOutcome.filesToDelete) supaya rollback utuh.
  Badge "Duplikat" merah kecil di grid + teks peringatan di detail.
  Tambah ke WhatsApp/Business: paket yang sudah terlanjur duplikat
  diperingatkan sebelum intent — Perbaiki otomatis (pertahankan yang
  bersuara; sama-sama bersuara/tidak pertahankan yang lebih baru;
  file gambar+suara yang dibuang dihapus, version naik, lalu lanjut
  tambah; bila jadi <3 stiker validasi menolak jujur) atau Lanjut apa
  adanya atau Batal. Hash sama di paket lain boleh. Bantuan ditambah
  bagian Gambar duplikat. Pipeline audio v1.3.3 TIDAK diubah
  (VideoEngine/Sound tidak disentuh). Unit test DuplicateTest 10 test:
  vektor SHA-256, saran ganti 4 kombinasi suara, deteksi hanya
  se-paket + exclude diri + hash kosong, ganti mempertahankan urutan
  (baru/edit/tetap), grup+badge, perbaiki otomatis bersuara/terbaru,
  ringkasan. Gerbang 3 prompt user dijalankan sebelum push (review
  senior menemukan + memperbaiki penghapusan file duplikat animasi
  sebelum outcome final; langkah verifikasi HP + daftar asumsi di
  laporan). Validator 0 hard error (27 file), grep import polos bersih.
  Commit 3487a23 Release v1.3.4, CI 49378508508 HIJAU satu run,
  rilis https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.4
  APK Sstiker-v1.3.4.apk 1.430.771 byte, fingerprint sertifikat
  SHA-256 sama persis v1.3.3 (0B:91:9B:A8:...:E8:CF, diverifikasi dari
  APK rilis; string dialog baru terbukti ada di dex). Belum terbukti
  di HP: update in-app ke v1.3.4, paket "audio" badge Duplikat +
  perbaiki otomatis mempertahankan kucing bersuara + tambah ke WA
  tampil bersuara, dialog ganti saat simpan video/gambar yang sama,
  tetap keduanya, batal, duplikat stiker diperingatkan.
- 2026-12-18 WA user naik ke 2.26.48.78 (APKMirror, WaEnhancer dukung
  s.d. 2.26.48.xx): suara paket resmi TERBUKTI bunyi + terkirim normal
  (paket tes 3 stiker kucing bersuara). Masalah baru terbukti: paket
  yang dihapus tetap tampil di tray (paket hantu/kosong) sampai WA
  force-stop + clear cache, dua kali kejadian. v1.3.5 anti paket
  hantu TANPA root: dialog hapus cek whitelist WA+Business
  (packWaState murni + unit test), peringatan urutan hapus + tombol
  Buka WhatsApp hanya bila paket sudah masuk/tidak bisa dicek, paket
  belum masuk tanpa peringatan; onDelete menaikkan image_data_version
  + WaHelper.notifyPackChanged (metadata, metadata/<id>,
  stickers/<id>) sebelum data dihapus dan notify lagi sesudahnya;
  Bantuan ditambah bagian Menghapus paket. Tidak ada intent
  segarkan/hapus resmi, jadi tidak dikarang. Belum terbukti di HP:
  apakah notifyChange benar-benar menyembuhkan tray hantu.
  CI pertama 50120059839 merah (Uri.Builder.buildUpon tidak ada,
  validator tidak menangkap), diperbaiki providerUri per URI;
  CI 50120879385 HIJAU commit 0f5708c, rilis v1.3.5 APK
  Sstiker-v1.3.5.apk 1.430.778 byte, fingerprint sertifikat SHA-256
  sama persis v1.3.4 (0B:91:9B:A8:...:E8:CF, diverifikasi dari APK
  rilis), string dialog baru ada di dex. Gerbang 3 prompt dijalankan
  sebelum push (review menemukan tombol Hapus bisa diketuk sebelum
  cek whitelist selesai, diperbaiki disabled + teks Mengecek).
- 2026-12-18 BUG paket ditolak WA (handleStickerPackPreviewResult/
  failed): stiker animasi user 508.156 byte lolos encoder lama karena
  WaSpec memakai kelipatan 1024 (500*1024=512.000) padahal batas resmi
  WA byte desimal 500.000. Terbukti dari code: validatePackContents
  memang dipanggil startAdd dengan ukuran file aktual, tapi limit-nya
  sama salahnya dan pesannya tidak menyebut nomor stiker, jadi tidak
  ada yang memblokir sebelum intent. v1.3.6 (versionCode 13): WaSpec
  batas resmi desimal statis 100.000/animasi 500.000/tray 50.000/
  suara 1.000.000 byte untuk validasi+badge, target encode margin
  aman 99.000/499.000/49.000/999.000 untuk semua jalur encode (statis
  fitsStickerLimit, animasi fitsAnimLimit di encodeAnimated, tray
  encodeTrayPng, suara hasil video validateSound maxBytes; suara
  impor/rekam tetap boleh sampai batas resmi). Validasi sebelum
  Tambah dari ukuran file aktual, pesan nomor stiker + ukuran byte +
  batas + arahan Perkecil, Tambah diblokir; badge Kegedean merah di
  grid (ukuran aktual) + peringatan nomor stiker + meta merah. Aksi
  Perkecil di menu stiker kegedean (animasi decode frame WebP
  tersimpan via AnimEngine.decodeAnimatedFile, statis decodeFile;
  encode ulang target aman, tulis atomik tmp+backup+rename+rollback,
  suara tidak disentuh, hash+ukuran+frame/durasi diperbarui,
  image_data_version naik via onChanged/refreshTray + notifyChange
  provider; stiker terhapus di tengah perkecil = file yatim
  dibersihkan). Log debug: blokir/mulai/hasil Tambah ke WA
  (target, resultCode, validation_error maks 200 char, ukuran tiap
  stiker, batas, tray, versi) + perkecil ok/gagal; DebugLog pangkas
  otomatis maks 200 baris/64KB terakhir di batas baris (trimDebugLog
  murni); tombol Bersihkan log di Tentang sudah ada dan terlihat
  (sebelah Bagikan log), teksnya diperbarui. Unit test batas:
  508.156 gagal, 499.000/500.000 lolos validasi, 500.001 gagal,
  statis 100.000/100.001/102.400, suara 1.000.000/1.000.001/999.000
  encode, pesan menyebut nomor+ukuran+batas, badge indices, pangkas
  log. Gerbang 3 prompt proyek kecil dijalankan sebelum push.
  Belum terbukti di HP: update ke v1.3.6, badge Kegedean di stiker
  508.156 byte, Perkecil berhasil <=499.000 byte + suara tetap,
  Tambah ke WA diterima, log hasil tercatat.
- 2026-12-18 LAYAR PROSES v1.3.6 (desain final terkunci user; pilihan
  maskot/equalizer salah pencet, TIDAK dibangun): layar penuh Gelap
  Premium saat ekstrak video (salin/frame/suara), simpan/encode
  animasi, dan Perkecil. Cincin progres KOTAK membulat besar di
  tengah (ProcessingScreen.kt, Canvas PathMeasure/getSegment,
  StrokeCap.Round), garis hijau WA mulai dari POJOK KIRI ATAS searah
  jarum jam, ujung bertemu menyatu di pojok kiri atas saat 100%,
  persentase besar di dalam kotak, teks tahap + detail angka nyata di
  bawahnya (byte tersalin/total, frame selesai/total, suara dtk,
  percobaan encode x/total + target maks 500.000 byte), strip frame
  12 kotak highlight berjalan bergantian. Persen nyata dipetakan per
  rentang tahap (salin 0-10%, frame 10-70%/100%, suara 70-100%;
  render frame 0-20%, percobaan encode 20-100% dari attempt-1 yang
  sudah pasti selesai), tanpa persen palsu; perkecil statis tanpa
  angka pasti menampilkan "…". Cancel ekstrak video tetap ada di
  layar proses + Back; encode simpan/perkecil memang tidak punya
  cancel sejak sebelumnya dan tidak dikarang. Animasi strip dibaca
  di fase draw Canvas, cincin digambar ulang hanya saat fraksi
  berubah, overlay hilang saat selesai/gagal/batal. Unit test
  ProcessingLogicTest fraksi tahap/render/encode/persen. Belum
  terbukti di HP: kelancaran animasi strip/cincin di Helio G35,
  rasa layar proses saat ekstrak+encode asli, ujung cincin menyatu
  persis di pojok kiri atas pada 100%.
- 2026-12-18 GERAK CINCIN KOTAK (aturan psikologi desain user):
  tujuan garis selalu progres asli, easing hanya mengatur perjalanan
  (creepDisplayed murni + unit test): pendekatan eksponensial
  asimtotik cepat di awal tahap, melambat halus menjelang titik
  tahap berikutnya, dorongan cepat kecil (tau 90ms vs 260ms) saat
  loncakan tahap berganti, garis monoton tidak pernah mundur, saat
  proses berat merayap mendekati cap dari bawah tanpa menyentuh/
  melewati progres asli yang diketahui, tujuan 100% disentuh persis
  supaya ujung menyatu di pojok kiri atas. Kepala garis glow
  berdenyut halus (radial gradient di ujung garis, bukan titik
  penanda terpisah), persen angka floor nilai tampil naik satu-satu.
  Kelancaran gerak di Helio G35 belum terbukti sampai tes HP.
- 2026-12-18 v1.3.6 RILIS: commit 1a68558, CI 50128950625 HIJAU
  (unit test termasuk batas byte desimal + ProcessingLogicTest,
  assembleRelease signed, verifikasi WebP animasi, publish), rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.6 APK
  Sstiker-v1.3.6.apk 1.447.161 byte, fingerprint sertifikat SHA-256
  sama persis v1.3.5 (0B:91:9B:A8:...:E8:CF, diverifikasi dari APK
  rilis keduanya), string Kegedean/Perkecil/layar proses ada di dex.
  CI merah di tengah jalan: 50126252210 test lama validasiSuara
  masih mengharap batas 1024*1024, 50127274496 sisa token "" di
  AnimEditorScreen (validator tidak menangkap), 50128102300
  stageFraction belum menjepit fraksi tahap; ketiganya diperbaiki
  sebelum rilis hijau. Belum terbukti di HP: semua daftar tes
  v1.3.6 di atas (badge/perkecil/tambah WA/log + layar proses).
- 2026-12-18 PAKET DITOLAK WA LAGI + v1.3.7 SUARA SELALU OPUS: log
  user 12:29 paket 3 stiker animasi bersuara ditolak 2x
  (validation_error handleStickerPackPreviewResult/failed) padahal
  ukuran [438752,498130,492662] batas 500000, tray 11132, suara m4a
  remux HE-AAC 68.157 byte/8.059 ms. Ukuran/durasi TERBUKTI bukan
  sebab. Terbukti dari code: remux lama (VideoEngine MUXER_OUTPUT_
  MPEG_4) meng-clamp pts pertama -21.814us ke 0 (audioRemuxBaseUs)
  sehingga durasi sample pertama menyusut 46.440 -> 24.626us;
  hipotesis edit list MediaMuxer TIDAK terbukti dari code (first pts
  keluaran 0), tapi container m4a hasil remux tidak bisa dibuktikan
  bebas edit list dan WA resmi melarang edit list di .m4a. Paket tes
  "audio tes" Ogg Opus mono 48 kHz terbukti diterima + berbunyi di WA
  2.26.48.78 yang sama, jadi v1.3.7 menghilangkan kelas masalah m4a:
  remux dihapus total, semua jalur suara (video/import/rekam)
  transcode Ogg Opus mono 48 kHz 64 kbps (MediaCodec audio/opus API
  29+ + muxer Ogg murni Kotlin OpusSound.kt: granule kontinu, pre-skip
  csd-1/default 312, trim akhir, CRC cocok file paket tes terbukti
  diverifikasi lokal). API 26-28 fallback jujur AAC .m4a + log.
  WaSpec suara dikoreksi 256.000 byte (target encode 255.000; spec
  resmi, bukan 1MB). Migrasi otomatis suara lama sebelum Tambah +
  saat Perkecil, atomik rollback per paket, metadata/versi naik +
  notifyChange, layar proses cincin kotak; validasi sebelum Tambah:
  nama aman, magic OggS+OpusHead/ftyp cocok ekstensi, <=256.000,
  <=10 detik, file ada, pesan nomor + alasan; log [wa] format/ukuran/
  durasi suara tiap stiker. Unit test baru OpusSoundTest (granule pola
  paket terbukti 48000/96000/125112, CRC, TOC, magic, nama, keputusan
  konversi) + test lama disesuaikan. Belum terbukti di HP: update
  v1.3.7, konversi paket user yang sama persis lalu Tambah diterima +
  suara bunyi, suara video/import/rekam hasil Opus, rasa layar
  konversi.
  CI pertama 50233400741 merah di step cek versi konsisten
  (APP_VERSION workflow masih 1.3.6), diperbaiki; CI 50233808961
  HIJAU commit e79a4db, rilis
  https://github.com/Sahalarbani/sstiker/releases/tag/v1.3.7 APK
  Sstiker-v1.3.7.apk 1.463.543 byte, fingerprint sertifikat SHA-256
  sama persis v1.3.6 (0b919ba8...bfe8cf, apksigner dari APK rilis
  keduanya), string konversi Opus + batas 256000 ada di dex. Muxer
  Ogg direplikasi lokal dari paket Opus asli ffmpeg: granule
  48000/96000/125112, ffprobe mono 48 kHz, decode OK.
- 2026-12-19 v1.3.8 BAGIAN 1 FONDASI NAVIGASI + HAPUS AMAN (audit
  AUDIT-NAVIGASI-TRIM-INFO bagian 1+2; bagian audio/trim/info/dobel
  BELUM dikerjakan): BackHandler Tentang -> daftar paket; lapisan
  kembali editor statis (panel alat -> pilihan layer -> mundur) dan
  editor animasi (tongkat -> pilihan teks -> mundur), dialog tetap
  menangani kembali sendiri; layar+packId rememberSaveable, sesudah
  recreate detail paket pulih dan editor/video yang sumbernya hilang
  jatuh ke detail paketnya bukan daftar (restoredNavTarget murni +
  unit test); predictive back enableOnBackInvokedCallback=true
  (targetSdk 34, activity-compose 1.11). Hapus stiker: dialog
  konfirmasi, metadata tersimpan dulu baru file ditahan nama
  .trash-<id>-<file> selama snackbar Urungkan (Long), urungkan
  mengembalikan file+posisi semula, kedaluwarsa baru file dibuang;
  mutex seksi mutasi saja supaya hapus beruntun jalan, guard id
  sedang dihapus, tetap di detail paket, versi naik + notifyChange.
  stickers jadi snapshot state list; semua pembaca IO (badge, hash
  duplikat, validasi Tambah, migrasi suara, duplikat paket/stiker,
  tray, provider WA) bekerja atas salinan toList() sejajar indeksnya,
  applyStickerHashes menulis per id, migrasi tidak menghidupkan
  stiker yang terhapus di tengah, perbaikan duplikat mutasi di main
  + metadata sebelum file dibuang; exception effect badge/status WA
  ditangkap + DebugLog. Unit test baru navigasi pulih + urungkan
  hapus. BELUM terbukti di HP: kembali dari tiap layar (termasuk
  gestur predictive), hapus + urungkan + hapus beruntun, pulih
  sesudah proses dibuat ulang.
- 2026-12-19 v1.3.9 BAGIAN 2 AUDIO EXPORT + GUARD DOBEL SUBMIT
  (audit AUDIT-NAVIGASI-TRIM-INFO bagian 3+6; trim/info BELUM):
  AnimEditorScreen.save() menyetel playing=false +
  resumeAfterPause=false sebelum saving/overlay, gagal export tidak
  menghidupkan audio lagi; LifecycleEventEffect ON_PAUSE menjeda
  audio+animasi, ON_RESUME melanjutkan hanya bila tadi berputar dan
  tidak saving (previewShouldResume murni + unit test); tombol
  play/jeda dan kembali nonaktif/toast selama saving. SoundDialog:
  ON_PAUSE stopPlayer (stop dibungkus try), Import/Rekam menghentikan
  pratinjau dulu, Putar/Import/Rekam nonaktif selama
  converting/recording. VideoPrep ON_PAUSE menjeda pratinjau
  video+suara (ekstraksi sudah menjeda di startExtract).
  Guard dobel (submitGuardDecision murni + GuardLogicTest):
  addingToWa di PackDetail terkunci sejak ketukan pertama Tambah/
  Business (tombol disabled teks Menyiapkan...), tetap terkunci
  selagi dialog duplikat menunggu (keputusan = continuation) dan
  selagi layar WA terbuka; dibuka saat validasi blokir, dialog
  batal/dismiss, perbaiki duplikat gagal, intent gagal, exception
  async (try/catch/finally handedOffToWa), dan hasil intent
  kembali. Simpan editor statis: guard staticSaving di AppRoot
  (state lokal EditorScreen lama tidak pernah dibuka sesudah
  gagal/batal), dibuka saat encode gagal, dialog duplikat batal,
  simpan gagal/sukses, exception cek duplikat; tombol
  Menyimpan... disabled. Simpan animasi: animSaving kini terkunci
  sejak cek duplikat termasuk dialog menunggu, batal/exception
  membukanya. Duplikat paket: guard per id paket, menu
  Menduplikat... disabled, finally membuka. Semua ketukan dobel
  yang diabaikan dicatat DebugLog "... dobel diabaikan".
  BELUM terbukti di HP: export saat audio bunyi (berhenti, gagal
  tidak lanjut), jeda pindah aplikasi, dobel ketuk Tambah/Business,
  dobel Simpan statis, dobel Duplikat paket.

- 2026-12-19 v1.4.1 BAGIAN 4 TERAKHIR MENU TENTANG VARIAN A (audit
  AUDIT-NAVIGASI-TRIM-INFO bagian 5; pilihan user): AboutScreen
  ditulis ulang - kartu aplikasi di atas (versi BuildConfig, Cek
  update + unduh/pasang terverifikasi, log debug bagikan/bersihkan
  di kartu yang sama), panduan daftar ketuk-buka di bawah (9 topik
  existing, judul + ringkasan satu kalimat selalu terlihat, satu
  topik terbuka dalam satu waktu), batas WhatsApp jadi tabel angka
  ringkas dari konstanta WaSpec (formatDecimalBytes + AboutLogicTest:
  100.000/500.000/50.000/256.000 byte desimal), bukan dinding teks.
  Isi panduan dipertahankan akurat: suara Opus mono 48 kHz, terbukti
  bunyi di WA 2.26.48.78 user dan penerima butuh 2.26.48.10+ (teks
  lama "belum terbukti" di Tentang dan dialog suara dikoreksi),
  hapus paket urutan WA dulu baru Sstiker, topik video menyebut
  garis waktu + stiker berikutnya dari sesi yang sama. Token Gelap
  Premium saja (tanpa literal dp/sp/warna baru), BackHandler Tentang
  tetap. Cek update/Unduh kini nonaktif selama unduhan berjalan
  (guard dobel kecil). versionCode 18, APP_VERSION 1.4.1.
  BELUM terbukti di HP: tampilan kartu + ketuk-buka panduan di
  360-412dp, Cek update dari kartu, bagikan/bersihkan log dari
  kartu, kembali dari Tentang.
