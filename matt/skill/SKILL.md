---
name: agent-vscreen-matt
description: Operasikan HP Android Matt lewat Agent-VScreen (layar virtual + Shizuku) via MCP/HTTP/CLI over Tailscale — buka aplikasi, tap, ketik, verifikasi layar, tanpa mengganggu layar utama. Pakai untuk tugas HP yang tidak punya API (CapCut, Shopee Video, TikTok). Hard gate publish dan aplikasi sensitif berlaku.
---

# Agent-VScreen (versi Matt)

Bridge di HP Matt: aplikasi Agent-VScreen memberi layar virtual yang bisa
dikendalikan agent; layar utama Matt tetap bebas. Jendela melayang menunjukkan
kerja agent; Matt bisa ambil alih/stop kapan saja.

## Menyambung

- Cara sambung ditentukan dari teks "Copy message for your agent" yang Matt kirim
  dari aplikasi (tab Connect). Ikuti teks itu apa adanya: mode Local
  (`127.0.0.1:18765`, CLI `vscreen` / MCP `POST /mcp` / HTTP `POST /v2/run`)
  atau Private remote lewat Tailscale bawaan (alamat tailnet HP, port sama).
- Token agent tidak pernah ditulis di chat, file, atau commit. Kode sekali pakai
  `avc_...` ditukar lewat mekanisme resmi aplikasi, bukan ditempel ke URL.
- Cek kesiapan dulu: `vscreen --check` lalu `vscreen status`. Bedakan layanan
  mati karena Matt matikan vs rusak; jangan bangunkan HP tanpa perlu.

## Cara kerja

1. `vscreen launch <aplikasi>` membuka aplikasi di layar virtual dan mengembalikan
   tangkapan layar + daftar elemen bernomor.
2. `vscreen act "<langkah>; <langkah>"` menjalankan langkah (tap teks/#nomor/
   koordinat, type, key, swipe) dan memverifikasi hasil. Satu tahap per perintah;
   pakai `until text:...` agar berhenti tepat saat layar yang diharapkan muncul.
3. Baca tangkapan layar sebelum dan sesudah tiap tahap. Layar tidak sesuai dugaan
   = berhenti, lapor bukti, jangan asal ketuk.
4. `vscreen ask` untuk bertanya/minta Matt menunjuk di HP; `vscreen teach` bila
   alur sulit dijelaskan; `vscreen handoff out/in` untuk langkah yang hanya Matt
   bisa lakukan (password, OTP, wajah, pembayaran).
5. Selesai: `vscreen done` untuk melepas layar virtual.
6. Tugas berulang: pasang `vscreen schedule "<jam>" --name <nama>` berpasangan
   dengan cron di sisi Muse; ubah/batalkan keduanya bersamaan.

## Hard gate (wajib)

- **Berhenti sebelum publish/post/kirim final** kecuali Matt bilang gas di tugas itu.
- **Jangan sentuh aplikasi bank, e-wallet, dan aplikasi sensitif** — aplikasi itu
  diblokir di izin agent; jangan coba mengakali.
- Jangan isi password, OTP, PIN; pakai handoff.
- Verifikasi akun yang login dari tangkapan layar sebelum upload/posting apa pun;
  akun salah = berhenti.
- Isi caption/teks persis seperti yang Matt berikan; jangan karang.
- Layar hitam/FLAG_SECURE atau aplikasi menolak multi-display: berhenti dan
  laporkan apa adanya, jangan jalan pintas.
- Satu tugas layar virtual dalam satu waktu; jangan proses berat paralel.

## Resep siap pakai

Di repo fork, folder `matt/resep/`: capcut-template.md, shopee-video.md,
tiktok-upload.md. Ikuti resepnya tahap demi tahap termasuk hard gate-nya.

Macro/recorder: `vscreen teach` merekam demonstrasi jadi segmen pakai-ulang,
`vscreen note save` + `act "use <nama> <nilai>"` menjalankannya lagi.
Scheduler berulang dan trigger diatur dari sisi Muse (cron/hooks) berpasangan
dengan `vscreen schedule`/`keep`+`events`. Transfer file lewat Drive/Tailscale/
chat, bukan endpoint bridge. Baca/balas notifikasi HP **tidak** dilakukan bridge
(izin sensitif, menunggu persetujuan Matt) — lihat `matt/USULAN-FITUR.md`.
