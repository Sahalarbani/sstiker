# Sstiker

Editor stiker WhatsApp tanpa iklan: buat paket stiker sendiri, edit di canvas
512x512, lalu tambah ke WhatsApp lewat API paket resmi.

## Fitur

- Kelola banyak paket (nama + penulis), 3-30 stiker per paket sesuai aturan WhatsApp.
- Import gambar/GIF/WebP animasi dan video lewat Photo Picker atau Pilih file,
  tanpa izin storage.
- Stiker animasi dari GIF/WebP: pratinjau bergerak, trim, kecepatan 0.5-2x,
  hapus background + teks di semua frame (tanpa garis luar supaya tidak
  lag; garis luar ada di editor statis), export animated WebP
  512x512 <=500.000 byte maks 10 detik. Paket animasi terpisah dari paket statis
  (aturan WhatsApp tidak boleh campur).
- Editor: geser/zoom/putar, layer teks, hapus background (tongkat ajaib +
  kuas), garis luar stiker, gambar bebas, bentuk, filter, undo/redo.
- Export otomatis tepat 512x512 WebP <=100.000 byte; tray icon 96x96 PNG
  <=50.000 byte (batas WhatsApp byte desimal; encode Sstiker memakai margin
  aman 1.000 byte di bawahnya). Stiker lama yang kegedean ditandai Kegedean
  di grid dan bisa diperkecil dari menu stikernya tanpa kehilangan suara.
- Tambah ke WhatsApp dan WhatsApp Business; status paket terbaca dari
  whitelist resmi WhatsApp.
- Stiker dari video: potong maks 10 detik, 10/12/15 fps, suara asli video
  ikut dari rentang yang sama (saklar bisa dimatikan), lalu editor animasi.
- Suara per stiker opsional (.opus mono 48 kHz, maks 256.000 byte/10 detik; dari video,
  import, atau rekam). Badge suara di thumbnail, validasi suara sebelum
  tambah ke WhatsApp, duplikat stiker menyalin suaranya.
  Dokumen resmi WhatsApp menyebut suara paket butuh WhatsApp 2.26.48.10 ke
  atas dan versi lama mengabaikan suaranya (paket tetap masuk) - tapi stiker
  suara native terbukti bunyi di WA 2.26.46.82, jadi tes langsung di HP kamu.
- Penjaga duplikat gambar: WhatsApp hanya menampilkan satu stiker dari
  gambar yang sama persis dalam satu paket, jadi Sstiker mengecek isi
  file saat simpan dan menawarkan ganti yang lama / tetap keduanya /
  batal, menandai stiker duplikat di grid, dan menawarkan perbaiki
  otomatis sebelum tambah ke WhatsApp.
- Update aplikasi dari GitHub Releases.

## Catatan

Detail spesifikasi resmi yang dipakai ada di docs/PRD.md.

## v1.0.1

Perbaikan import gambar: JPG/PNG/WebP/GIF/HEIF dibaca sekali dari Photo
Picker dengan fallback decoder dan orientasi EXIF; kalau gagal, pesannya
menyebut sebabnya dan detailnya bisa dibagikan lewat log debug di Tentang.

## v1.1.0

Stiker animasi: impor GIF/WebP animasi tidak lagi jadi frame pertama saja.
Editor animasi dengan trim/kecepatan/outline/teks, paket animasi homogen,
encode animated WebP <=500KB dengan loop kualitas + frame-skip.

## v1.2.0

Redesign Gelap Premium (varian B) semua layar: beranda, detail paket,
editor statis, editor animasi, dialog. Garis luar editor animasi dihapus
total (bikin lag) dan preview animasi dirender di background thread.

## v1.3.0

Import video jadi stiker animasi + suara asli video (ala stiker suara
bawaan WhatsApp): layar persiapan video dengan pratinjau bunyi, trim maks
10 detik, fps 10/12/15, saklar suara, ekstraksi frame+audio rentang sama,
simpan atomik, badge/validasi/duplikat suara.

## v1.3.1

Perbaikan audio video: semua kegagalan remux (termasuk AAC mono 22050Hz
yang sound-nya kosong di v1.3.0) sekarang jatuh ke transcode AAC, csd-0
AAC disintesis bila hilang, offset pts audio dikoreksi, dan log debug
audio mencatat tahap + sebab spesifik.

## v1.3.2

Perbaikan audio video putaran kedua: log HP membuktikan seek audio ke
awal membuat extractor melihat nol sample (csd-0 ada, fallback jalan,
tetap kosong). Sekarang rentang mulai 0 tidak seek sama sekali, dan
seek yang menghasilkan nol sample diulangi dengan extractor segar scan
dari awal, di remux maupun transcode. Log audio mencatat strategi
seek, indeks track, dan sampleTime pertama.

## v1.3.3

Perbaikan audio video berbasis bukti file asli: pts audio negatif
(edit list/priming HE-AAC) ternyata sah dan selama ini diperlakukan
sebagai akhir file — dugaan seek di v1.3.2 gugur. Sekarang video
disalin ke cache lokal dulu, sample audio di-pre-scan dan timeline-nya
dinormalisasi, lalu rantai cadangan remux -> transcode -> decode
timestamp sintesis menangani pts negatif, offset besar, audio
terlambat, dan pts tidak monoton. HE-AAC ditangani dengan rate/kanal
keluaran yang benar. Log debug mencatat pre-scan dan tiap tahap.

## v1.3.4

Penjaga duplikat gambar: paket yang berisi dua stiker dengan file WebP
identik (mis. yang lama tanpa suara + yang baru bersuara) membuat
WhatsApp hanya menampilkan satu di tray. Sekarang simpan editor
statis/animasi/video, duplikat stiker, dan import dicek hash gambarnya
di dalam paket; dialog menawarkan ganti yang lama (posisi dipertahankan,
suara lama ikut terhapus), tetap simpan keduanya, atau batal. Stiker
duplikat ditandai di grid, dan Tambah ke WhatsApp menawarkan perbaiki
otomatis untuk paket lama yang sudah terlanjur duplikat (yang
bersuara/terbaru dipertahankan).

## v1.3.5

Anti paket hantu tanpa root: paket yang dihapus kadang tetap tampil
kosong di tray WhatsApp. Dialog hapus sekarang mengecek apakah paket
sudah masuk WhatsApp; bila sudah, diingatkan urutan yang benar (hapus
dulu di WhatsApp lewat panel stiker > Kelola, baru di Sstiker) dengan
tombol Buka WhatsApp. Sebelum dan sesudah paket dihapus, Sstiker
memberi tahu WhatsApp lewat notifikasi perubahan data provider supaya
tray membaca ulang.

## v1.3.6

Perbaikan batas ukuran byte desimal: batas WhatsApp ternyata 500.000 byte
untuk animasi (bukan 500x1024=512.000), jadi stiker 508.156 byte yang
sebelumnya lolos encoder ditolak WhatsApp. Sekarang batas resmi
100.000/500.000/50.000/256.000 byte dipakai validasi, encode memakai
target aman 99.000/499.000/49.000/999.000 byte, stiker kegedean ditandai
Kegedean di grid, Tambah ke WhatsApp diblokir dengan nomor + ukuran +
batas, dan menu stiker punya aksi Perkecil (encode ulang frame tersimpan,
suara tetap). Log debug mencatat hasil/blokir Tambah ke WhatsApp dan
dipangkas otomatis ke 200 baris terakhir. Layar proses penuh saat ekstrak
video/encode animasi/perkecil: cincin progres kotak membulat mulai dari
pojok kiri atas, persentase besar di dalam kotak, tahap nyata, dan
strip frame menyala bergantian.

## v1.4.1

Bagian 4 (terakhir) audit navigasi/trim/info: menu Tentang varian A.
Kartu aplikasi di atas berisi versi, Cek update (unduh/pasang update
tetap terverifikasi package, versi, dan signature), dan log debug
(bagikan/bersihkan) dalam satu kartu. Di bawahnya panduan daftar
ketuk-buka: tiap topik menampilkan judul + satu kalimat ringkasan,
isi lengkapnya dibuka bila diketuk (satu topik terbuka dalam satu
waktu). Topiknya sama seperti sebelumnya: cara tambah ke WhatsApp,
batas resmi WhatsApp (sekarang tabel angka ringkas 512x512,
100.000/500.000/50.000/256.000 byte desimal, 3-30 stiker, tag emoji
maks 3), video + suara asli, suara stiker Opus (terbukti bunyi di
WhatsApp 2.26.48.78, penerima butuh 2.26.48.10 ke atas), animasi
GIF, duplikat, kegedean, menghapus paket (hapus di WhatsApp dulu,
baru di Sstiker), dan yang belum ada. Tombol kembali dari Tentang
tetap kembali ke daftar paket, bukan keluar aplikasi.

## v1.4.0

Bagian 3 audit navigasi/trim/info: garis waktu trim video
menggantikan dua slider terpisah. Strip thumbnail 12 frame sampel
kecil + gelombang suara perkiraan (dari ukuran sample audio, tanpa
decode penuh) dimuat di latar dan di-cache per sesi, jendela potong
maks 10 detik bisa digeser badannya dan ditarik kedua ujungnya,
playhead berjalan di dalam jendela, angka mulai-akhir presisi 0,1
detik, tombol geser halus -1/-0,1/+0,1/+1 detik, zoom garis waktu
Semua/60/30 detik untuk video menit panjang, dan area garis waktu
mengunci gestur horizontal supaya tidak rebutan scroll halaman.
Sesi video dipertahankan di AppRoot: sesudah stiker tersimpan muncul
tawaran "Buat stiker berikutnya dari video ini" yang kembali ke
garis waktu yang sama tanpa memilih file lagi, jendela otomatis
maju ke potongan berikutnya, potongan yang sudah jadi ditandai
hijau tembus pandang dan dihitung, fps/saklar suara/zoom ikut
dipertahankan, dan tombol "Lanjut dari video ini" di detail paket
melanjutkan sesi yang sama. Keluar editor tanpa simpan tidak
menandai potongan dan tidak memajukan jendela.

## v1.3.9

Bagian 2 audit navigasi/trim/info: audio pratinjau editor animasi
berhenti saat Simpan/export dimulai (tidak lanjut otomatis sesudah
gagal) dan jeda saat aplikasi ditinggalkan (ON_PAUSE; lanjut hanya
bila tadi berputar dan tidak sedang export). Pola sama di dialog
suara (berhenti saat import/rekam/pindah aplikasi) dan pratinjau
video. Guard dobel submit: Tambah ke WhatsApp/Business terkunci
selama menyiapkan, dialog duplikat menunggu keputusan, dan layar
WhatsApp terbuka (tombol nonaktif bertuliskan Menyiapkan...), simpan
editor statis dan duplikat paket juga terkunci; ketukan dobel
diabaikan dan dicatat di log debug.
