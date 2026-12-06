# Pembukuan Toko Kelontong (Android, offline)

Fitur: penjualan per produk (dengan modal & stok), pengeluaran, struk yang bisa dibagikan,
atur produk, gudang (stok masuk/keluar + riwayat), laporan harian/bulanan (barang terlaris, keuntungan), ekspor CSV/PDF.
Data tersimpan di HP (SQLite), tidak butuh internet.

## Update dari versi sebelumnya
Upload ulang folder `app` (dan file lain yang berubah) ke repository, pilih Commit.
Build di tab Actions akan jalan otomatis, lalu unduh APK dari Artifacts.

PENTING: versi ini memakai kunci tanda tangan tetap (app/debug.keystore).
Versi percobaan sebelumnya harus di-UNINSTALL dulu satu kali. Setelah itu,
update berikutnya bisa di-install langsung di atas aplikasi lama tanpa kehilangan data.

## Versi 1.1 (revisi gudang & nota)
- Layar baru **Gudang** (tombol di beranda): nilai stok, daftar stok (habis/menipis),
  tombol "+ Masuk" untuk barang masuk, ketuk barang untuk koreksi stok (stok opname),
  dan tab Riwayat keluar/masuk.
- Barang keluar: saat penjualan disimpan, stok gudang otomatis berkurang dan tercatat di riwayat.
  Jika transaksi dihapus, stok dikembalikan dan catatannya ikut dihapus.
- Struk/nota (tampilan & bagikan) kini menampilkan **hari, tanggal, dan jam**, contoh: "Minggu, 06 Desember 2026".
- Database naik ke versi 2 dengan migrasi: data lama tetap aman, tidak perlu uninstall
  (kunci tanda tangan sama dengan versi sebelumnya).

## Versi 1.2 (menu bawah, ikon buku terbuka, kunci PIN)
Tampilan baru dengan menu di bawah: **Penjualan · Pengeluaran · Gudang · Setting**.
- Penjualan: ringkasan keuntungan, tombol "+ Penjualan baru", daftar transaksi penjualan.
- Pengeluaran: total biaya, tombol "+ Pengeluaran baru", riwayat pengeluaran.
- Gudang: stok, barang masuk, riwayat; tombol "Atur Produk" di pojok kanan atas.
- Setting: menu Laporan, Atur Produk, Ekspor CSV/PDF, serta identitas toko dan pengaturan nota.
- **Kunci PIN**: saat pertama dibuka aplikasi meminta membuat PIN 4 angka (diulang untuk konfirmasi).
  Setiap aplikasi dibuka dari nol, PIN diminta. Di Setting → Keamanan bisa Ubah PIN atau mematikan kunci
  (keduanya meminta PIN). PIN disimpan sebagai hash. PIN yang lupa tidak bisa dipulihkan:
  aplikasi harus dipasang ulang dan data HP ikut hilang. Catat PIN di tempat aman.
