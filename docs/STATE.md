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
