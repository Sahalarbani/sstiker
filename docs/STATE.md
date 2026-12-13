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
