# Catatan untuk siapa pun (atau AI mana pun) yang mengaudit atau mengubah VH Wrappli

Ini keputusan pemilik dan hal yang sudah diperiksa. Jangan disarankan ulang kecuali ada bukti baru.

## Keputusan pemilik
- Setiap build harus sama hemat atau lebih hemat dari sebelumnya (`scripts/bench.py`). Kalau lebih boros, beri tahu pemilik sebelum build.
- Batas video 480p dalam mode hemat dipertahankan.
- VH Suite, yang sering dibuka lewat Wrappli, menyalakan **semua aplikasinya sejak awal**: disengaja, jangan disarankan lazy start.

## Sudah diperiksa
- **Timer halaman berhenti satu menit sesudah aplikasi ditinggal, bukan 2–10 detik:** orang sering langsung kembali, dan unggahan atau login yang pindah aplikasi sebentar tidak boleh putus (`BackgroundRest.kt`).
- `TextAndZoom` tidak memantau semua atribut: hanya `content` dan `name` (`attributeFilter`).
- `D.blobs` di `DownloadHooks` bukan kebocoran: selama alamatnya belum dicabut situsnya, mesin browser sendiri juga menyimpan isinya. Yang dicabut dilepas setelah 10 detik, supaya unduhan yang baru diketuk masih bisa dibaca.
- `Efficiency.intercept` memang mengikuti sakelar pemblokir iklan: isinya pelacak, bukan penghemat data.
- `LAZY` sengaja tidak ditunda: gambar yang baru dipasang harus ditandai sebelum mulai diunduh.
