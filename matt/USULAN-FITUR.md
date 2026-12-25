# Audit fitur pembanding + usulan fitur inti

Pembanding: APK buatan @nusantaraeaters v1.5.0 (postingan 30 Nov, terverifikasi
di Pixel 7 Pro miliknya): status perangkat, device_info, transfer file tulis/baca,
macro simpan+jalankan, recorder perintah jadi macro, scheduler per interval,
trigger buat/list/hapus, OCR tap pipeline, screenshot diff, baca notifikasi
(balas notifikasi belum dites).

## Pemetaan ke Agent-VScreen

| Fitur pembanding | Status di Agent-VScreen | Keterangan |
|---|---|---|
| Status perangkat | Sudah ada | `vscreen status`, `vscreen --check`, `vscreen diag` |
| device_info ringkas | Sebagian | Ada di status/diag, belum satu perintah ringkas khusus |
| Transfer file tulis/baca | Belum ada di app | Dilayani lapisan Muse (lihat bawah), bukan inti |
| Macro simpan + jalankan | Sudah ada | `vscreen note save` + `vscreen act "use <nama> <nilai>"` |
| Recorder perintah jadi macro | Sudah ada | `vscreen teach` merekam demonstrasi manusia jadi segmen pakai-ulang |
| Scheduler per interval | Sebagian | `vscreen schedule` membangunkan sisi HP; pengulangan diatur cron sisi Muse |
| Trigger buat/list/hapus | Sebagian | `keep`/`events` memantau layar virtual; trigger umum diatur hooks sisi Muse |
| OCR tap pipeline | Sudah ada | OCR di perangkat (PP-OCRv6/ML Kit) + aksesibilitas baca-saja, `tap <teks>` |
| Screenshot diff | Sudah ada | Deteksi perubahan layar + popup sesaat antar giliran, `look` untuk bingkai/replay |
| Baca notifikasi | Belum ada | Butuh izin akses notifikasi penuh — **tidak ditambahkan tanpa persetujuan Matt** |
| Balas notifikasi | Belum ada | Sama seperti di atas; di pembanding pun belum dites |

## Yang dilayani lapisan matt/ (tanpa mengubah inti)

- **Scheduler tugas berulang**: cron di sisi Muse membangunkan Muse,
  `vscreen schedule` membangunkan sisi HP pada jam yang sama. Contoh ada di
  README.id.md. Ini lebih aman daripada scheduler bebas di dalam app karena
  setiap jalan tetap tercatat dan bisa dimatikan dari dua sisi.
- **Trigger**: hooks di sisi Muse (mis. pesan/e-mail masuk) memicu tugas,
  lalu Muse menjalankan resep lewat vscreen. Trigger dari isi layar virtual
  memakai `keep` + `events` bawaan.
- **Transfer file ke/dari HP**: pakai jalur yang sudah ada dan terverifikasi —
  Google Drive, Tailscale, atau kirim file lewat chat ke Muse — bukan endpoint
  file baru di bridge. Endpoint tulis file bebas di HP adalah permukaan serangan
  baru; manfaatnya tidak sebanding selama jalur lama cukup.
- **device_info ringkas**: Muse merangkum dari `vscreen status` + `vscreen diag`
  saat dibutuhkan; tidak perlu perintah inti baru.
- **Baca notifikasi**: untuk WhatsApp/e-mail, Muse sudah punya jalur resminya
  sendiri. Notifikasi aplikasi lain di HP tidak dibaca bridge.

## Usulan fitur inti (butuh persetujuan Matt sebelum dikerjakan)

1. **Baca + balas notifikasi** — alasan: memantau pesanan/pesan aplikasi toko
   tanpa membuka aplikasi. Risiko: izin Notification Listener membaca **semua**
   notifikasi termasuk OTP dan bank; ini izin paling sensitif di Android.
   Syarat bila disetujui: daftar aplikasi yang diizinkan (allowlist), blokir
   aplikasi bank/e-wallet/OTP secara bawaan, log setiap bacaan, token agent
   terpisah dengan izin khusus. **Belum dikerjakan.**
2. **device_info satu perintah** — alasan: ringkasan perangkat cepat untuk
   diagnosis. Risiko: rendah, tapi menyentuh CommandSpec sehingga wajib regen
   dokumen dan lolos gerbang CI repo. Manfaat kecil; tunda sampai ada kebutuhan nyata.
3. **Transfer file terbatas** — alasan: kirim bahan video langsung ke galeri HP.
   Risiko: endpoint tulis file = permukaan serangan; syarat bila disetujui:
   hanya folder khusus bridge, batas ukuran/jenis file, token khusus, log.
   Selama Drive/Tailscale cukup, **tidak diusulkan dikerjakan**.
