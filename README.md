# Sstiker

Editor stiker WhatsApp tanpa iklan: buat paket stiker sendiri, edit di canvas
512x512, lalu tambah ke WhatsApp lewat API paket resmi.

## Fitur

- Kelola banyak paket (nama + penulis), 3-30 stiker per paket sesuai aturan WhatsApp.
- Import gambar lewat Photo Picker, tanpa izin storage.
- Editor: geser/zoom/putar, layer teks, hapus background (tongkat ajaib +
  kuas), garis luar stiker, gambar bebas, bentuk, filter, undo/redo.
- Export otomatis tepat 512x512 WebP <=100KB; tray icon 96x96 PNG <=50KB.
- Tambah ke WhatsApp dan WhatsApp Business; status paket terbaca dari
  whitelist resmi WhatsApp.
- Suara per stiker opsional (.opus/.m4a, maks 1MB/10 detik; import atau rekam).
  Dokumen resmi WhatsApp menyebut suara paket butuh WhatsApp 2.26.48.10 ke
  atas dan versi lama mengabaikan suaranya (paket tetap masuk) - tapi stiker
  suara native terbukti bunyi di WA 2.26.46.82, jadi tes langsung di HP kamu.
- Update aplikasi dari GitHub Releases.

## Catatan

Stiker animasi belum ada di v1. Detail spesifikasi resmi yang dipakai ada di
docs/PRD.md.

## v1.0.1

Perbaikan import gambar: JPG/PNG/WebP/GIF/HEIF dibaca sekali dari Photo
Picker dengan fallback decoder dan orientasi EXIF; kalau gagal, pesannya
menyebut sebabnya dan detailnya bisa dibagikan lewat log debug di Tentang.
