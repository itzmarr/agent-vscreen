# Agent-VScreen versi Matt — panduan pasang dan pakai

Agent-VScreen memberi Muse (Hormozi) sebuah **layar virtual** di HP Android kamu.
Muse membuka dan mengendalikan aplikasi di layar virtual itu, sementara layar
utama HP tetap bebas kamu pakai. Jendela melayang kecil menunjukkan apa yang
sedang Muse kerjakan; tahan jendela itu untuk **ambil alih**, ketuk untuk berhenti.

Versi ini adalah rombakan dari [kilolonion/agent-vscreen](https://github.com/kilolonion/agent-vscreen)
(lisensi MIT) dengan tambahan: Bahasa Indonesia penuh di antarmuka dan paket
panduan/resep di folder `matt/` ini. Perilaku inti tidak diubah.

## Yang dibutuhkan

- HP Android 11 ke atas (Android 14 ke atas paling enak), arm64.
- Aplikasi **Shizuku** (gratis, dari Play Store) — ini yang memberi izin level
  shell tanpa root. Alternatifnya HP yang sudah root.
- APK Agent-VScreen versi ini.

## Langkah pasang

1. **Pasang Shizuku** dari Play Store, buka, lalu nyalakan layanannya.
   Cara paling gampang di Android 11+: menu *Start via Wireless debugging*
   di dalam Shizuku, ikuti petunjuknya (perlu Developer options aktif).
   Catatan: Shizuku harus dinyalakan ulang setiap HP reboot.
2. **Pasang APK Agent-VScreen** versi ini (izinkan pasang dari sumber ini bila diminta).
3. Buka Agent-VScreen. Di layar **Setup**, pilih sumber izin **Shizuku**, ketuk **Grant**,
   lalu setujui di jendela Shizuku.
4. Ketuk **Turn it on** dan berikan izin yang diminta: jendela melayang (overlay),
   notifikasi, aksesibilitas baca-saja, dan pengecualian baterai.
   Di HP Xiaomi/OPPO/vivo/Honor/Huawei, izinkan juga *auto-start* dan
   aktivitas latar belakang untuk aplikasi ini.
5. Bahasa: **Settings › 语言 / Language › Bahasa Indonesia**.
   (Kalau bahasa HP kamu sudah Bahasa Indonesia, pilihan *System* juga langsung Indonesia.)

## Menyambungkan Muse (Hormozi)

Di aplikasi, buka tab **Connect › Connect a new agent**, lalu pilih cara Muse
tersambung:

- **Di HP yang sama / jaringan lokal**: mode Local (CLI/MCP/HTTP di `127.0.0.1:18765`).
- **Dari komputer Muse (disarankan)**: mode *Private remote* dengan
  **Tailscale bawaan** — login dengan akun Tailscale yang sama dengan komputer,
  tidak perlu pasang aplikasi Tailscale di HP dan tidak mengganggu VPN kamu.
- Ketuk **Copy message for your agent** dan kirim teksnya ke Muse apa adanya.
  Teks itu berisi petunjuk sambung plus kode sekali pakai; token tidak pernah
  perlu kamu ketik manual di chat.

Setiap agent punya token dan tabel izinnya sendiri (Look only / Steady / Easy / Full).
Mulai dari **Steady**. Aplikasi bank, e-wallet, dan aplikasi sensitif lain
**blokir** di pengaturan izin agent — Muse tidak boleh menyentuhnya.

## Aturan main (hard gate)

- Muse berhenti **sebelum** tombol publish/post final, kecuali kamu bilang gas.
- Setiap langkah diverifikasi dari tangkapan layar; kalau layar tidak sesuai
  dugaan, Muse berhenti dan lapor, tidak asal ketuk.
- Password, kode OTP, dan pembayaran selalu kamu yang isi (fitur *handoff*).
- Kamu bisa ambil alih atau stop kapan saja dari jendela melayang.

## Resep tugas

- [CapCut: buat dan publish template](resep/capcut-template.md)
- [Shopee Video: posting video + keranjang kuning](resep/shopee-video.md)
- [TikTok: upload video](resep/tiktok-upload.md)
- [Skill untuk Muse](skill/SKILL.md) — pasang sebagai skill agar Hormozi
  langsung tahu cara menyambung dan aturan mainnya.
- [Audit fitur pembanding + usulan](USULAN-FITUR.md) — pemetaan fitur APK
  pembanding (macro, recorder, OCR, diff, scheduler, trigger, transfer file,
  notifikasi) ke yang sudah ada, yang dilayani lapisan Muse, dan yang
  menunggu persetujuan Matt.

## Contoh jadwal tugas berulang

Agent-VScreen punya perintah `schedule` untuk membangunkan sisi HP pada jam
tertentu; jadwal di sisi Muse (cron) tetap yang membangunkan Muse-nya.
Keduanya dipasang berpasangan. Contoh:

- Setiap hari 08.00: Muse cek antrean video Shopee, posting satu, berhenti
  sebelum publish final untuk persetujuanmu.
  `vscreen schedule "08:00" --name shopee-pagi`
- Setiap hari 19.00: Muse siapkan draf template CapCut dari bahan hari itu.
  `vscreen schedule "19:00" --name capcut-malam`

Ubah atau batalkan jadwal di kedua sisi bersamaan (cron Muse + `vscreen schedule`).

## Kalau bermasalah

- **Shizuku mati setelah reboot**: nyalakan lagi dari aplikasi Shizuku, lalu
  buka Agent-VScreen dan ketuk Grant lagi.
- **Muse tidak bisa menyambung**: cek `vscreen status` / `vscreen --check`
  dari sisi Muse; bedakan "layanan mati karena kamu matikan" vs "rusak".
- **Aplikasi target menolak jalan di layar virtual**: sebagian aplikasi
  memang memblokir multi-display atau layar aman (FLAG_SECURE). Itu batas
  aplikasi target, bukan kerusakan bridge; laporkan aplikasinya dan berhenti.
