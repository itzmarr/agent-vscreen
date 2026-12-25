# Resep: TikTok — upload video

Tujuan: Muse menyiapkan upload TikTok (video, caption, hashtag, pengaturan
privasi/komentar) di layar virtual, lalu berhenti sebelum publish final untuk
persetujuan Matt.

## Bahan yang disiapkan Matt

- File video final (sudah ada di galeri HP).
- Caption + hashtag persisnya.
- Pengaturan: publik/privat, komentar boleh atau tidak, label konten AI bila perlu.

## Alur agent (vscreen / MCP)

1. `vscreen status` — pastikan bridge siap; kalau tidak siap, berhenti dan lapor.
2. `vscreen launch TikTok` — buka TikTok di layar virtual, baca tangkapan layar.
3. Verifikasi akun yang login adalah akun TikTok yang dimaksud Matt (sebutkan
   username dari tangkapan layar). Akun salah atau minta login/OTP: berhenti,
   `vscreen handoff out`, Matt yang urus. Jangan pernah posting ke akun lain.
4. Ketuk tombol buat/upload, pilih file video yang ditentukan:
   `vscreen act "tap <tombol upload>; ..."` — satu tahap per perintah,
   verifikasi layar (`until text:...`) sebelum lanjut.
5. Lewati tahap edit bila video sudah final; jangan tambah filter/musik tanpa brief.
6. Isi caption + hashtag persis seperti yang Matt berikan.
7. Atur privasi, komentar, dan label AI sesuai brief.
8. **Berhenti di layar sebelum tombol posting.** Kirim tangkapan layar +
   ringkasan ke Matt.
9. Posting hanya setelah Matt bilang gas; sesudahnya verifikasi video tampil
   di profil akun yang benar dan laporkan tautannya.
10. `vscreen done` — lepas layar virtual.

## Hard gate

- Berhenti sebelum publish final kecuali Matt bilang gas.
- Verifikasi akun tujuan dari tangkapan layar sebelum upload apa pun.
- Verifikasi layar tiap langkah; layar tidak sesuai dugaan = berhenti dan lapor.
- Jangan sentuh aplikasi bank/e-wallet; jangan isi password/OTP (handoff ke Matt).
- Kalau TikTok menolak jalan di layar virtual atau layar hitam, berhenti dan
  laporkan apa adanya.
