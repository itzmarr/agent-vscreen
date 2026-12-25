# Resep: Shopee Video — posting video + keranjang kuning

Tujuan: Muse menyiapkan posting Shopee Video (video, caption, link produk/
keranjang kuning, label AI) di layar virtual, lalu berhenti sebelum publish
final untuk persetujuan Matt.

## Bahan yang disiapkan Matt

- File video final (sudah ada di galeri HP, urutan/terbaru sesuai kesepakatan).
- Caption persisnya.
- Link produk Shopee yang mau ditempel sebagai keranjang kuning.
- Keterangan apakah konten dibuat AI (label AI wajib dinyalakan bila ya).

## Alur agent (vscreen / MCP)

1. `vscreen status` — pastikan bridge siap; kalau tidak siap, berhenti dan lapor.
2. `vscreen launch Shopee` — buka Shopee di layar virtual, baca tangkapan layar.
3. Verifikasi akun yang login adalah akun Shopee Matt. Kalau minta login/
   password/OTP/PIN: berhenti, `vscreen handoff out`, Matt yang urus.
4. Masuk menu Live & Video, buat video baru, pilih file video yang ditentukan:
   `vscreen act "tap Live & Video; ..."` — satu tahap per perintah, verifikasi
   layar (`until text:...`) sebelum lanjut.
5. Isi caption persis seperti yang Matt berikan (jangan karang sendiri).
6. Import link produk, pastikan keranjang kuning benar-benar menempel dan
   produknya sesuai (nama + harga terlihat di tangkapan layar).
7. Nyalakan label "Konten dihasilkan AI" bila kontennya AI.
8. **Berhenti di layar sebelum tombol posting.** Kirim tangkapan layar +
   ringkasan (caption, produk, label AI) ke Matt.
9. Posting hanya setelah Matt bilang gas; sesudahnya verifikasi video tampil
   di profil Shopee Video dan laporkan hasilnya.
10. `vscreen done` — lepas layar virtual.

## Hard gate

- Berhenti sebelum publish final kecuali Matt bilang gas.
- Verifikasi layar tiap langkah; layar tidak sesuai dugaan = berhenti dan lapor.
- Jangan sentuh aplikasi bank/e-wallet, jangan buka halaman pembayaran/checkout,
  jangan isi password/OTP/PIN (handoff ke Matt).
- Satu posting per sesi kecuali Matt minta antrean; jeda wajar antar posting
  agar tidak terlihat seperti bot massal.
- Kalau Shopee menolak jalan di layar virtual atau layar hitam, berhenti dan
  laporkan apa adanya.
