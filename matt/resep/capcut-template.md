# Resep: CapCut — buat dan publish template

Tujuan: Muse menyiapkan template CapCut di layar virtual sampai siap publish,
lalu berhenti untuk persetujuan Matt. Publish final hanya kalau Matt bilang gas.

## Bahan yang disiapkan Matt

- File video/foto bahan dan teks yang mau dipakai (sudah ada di galeri HP).
- Judul template dan hashtag bila ada.

## Alur agent (vscreen / MCP)

1. `vscreen status` — pastikan bridge siap; kalau tidak siap, berhenti dan lapor.
2. `vscreen launch CapCut` — buka CapCut di layar virtual, baca tangkapan layar.
3. Verifikasi akun yang login adalah akun CapCut Matt. Kalau akun lain atau
   minta login/password/OTP: berhenti, pakai `vscreen handoff out`, Matt yang urus.
4. Buat proyek baru dari bahan yang ditentukan Matt:
   `vscreen act "tap <tombol proyek baru>; ..."` — satu tahap per perintah,
   setiap tahap diakhiri verifikasi layar (`until text:...`) sebelum lanjut.
5. Terapkan edit sesuai brief (potong, teks, musik dari pustaka CapCut yang
   bebas hak cipta untuk template). Jangan pakai musik berlisensi yang tidak jelas.
6. Ekspor/pratinjau, ambil tangkapan layar hasil, kirim ke Matt untuk dinilai.
7. Isi judul dan hashtag template, **berhenti di layar sebelum tombol publish**.
8. Laporkan ringkasan + tangkapan layar. Publish hanya setelah Matt bilang gas;
   setelah publish, verifikasi template muncul di profil dan laporkan tautannya.
9. `vscreen done` — lepas layar virtual.

## Hard gate

- Berhenti sebelum publish final kecuali Matt bilang gas.
- Verifikasi layar tiap langkah; layar tidak sesuai dugaan = berhenti dan lapor.
- Jangan sentuh aplikasi bank/e-wallet; jangan isi password/OTP (handoff ke Matt).
- Jangan hapus proyek/draf lama tanpa perintah Matt.
- Kalau CapCut menolak jalan di layar virtual atau layar hitam (FLAG_SECURE),
  berhenti dan laporkan apa adanya, jangan coba jalan pintas.
