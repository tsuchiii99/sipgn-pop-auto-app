# SIPGN POP – Aplikasi Android Native (Multi-SPPG)
**V.2.0 | Kotlin + Jetpack Compose**

Aplikasi Android berbasis **In-App Browser** dengan menu otomasi internal untuk membantu pengisian form [SIPGN POP](https://pop-sipgn.bgn.go.id) bagi berbagai SPPG — **tanpa izin Aksesibilitas** dan **tanpa popup Overlay di luar aplikasi** (aman dipakai bersamaan dengan aplikasi m-banking).

---

## ✨ Fitur Utama

| Fitur | Keterangan |
|---|---|
| 🌐 In-App Browser + Menu Internal `⚡` | Semua fitur otomasi berjalan langsung di dalam browser (tombol `⚡` & popup bisa digeser, posisi tersimpan otomatis) |
| 🏠 Navigasi Cepat | Tombol **Home** (kiri atas) ke menu aplikasi & **Beranda SIPGN** (kanan atas) |
| 🛵 Multi-Armada & Presensi Driver | Tambah/edit/hapus armada bebas (tidak terbatas 2 armada), lengkap dengan presensi driver aktif |
| 📦 Auto-Fill Tugas Pengiriman | Otomatis mengisi porsi besar/kecil, driver aktif, plat, ritase, & centang Kurir MBG saat klik Lokasi Tujuan (PM) + tombol manual cadangan & validasi |
| 📦 Isi Pengambilan (Fase 2) | Membaca data Fase 1 & mengisi form pengambilan ompreng langsung di WebView |
| 🍱 Data Gizi Fleksibel | Mendukung **Google Sheets** (online, multi-tab) dan **File Excel Lokal (`.xls`, `.xlsx`, `.csv` — offline)**, plus file contoh `CONTOH_FORMAT_GIZI.xlsx` |
| 📋 Tracker & Laporan WA | Checklist status harian PM (`⬜ Belum → 🚚 Dikirim → ✅ Selesai`) & tombol **Salin Laporan WA** |
| 🏫 Kelola Data PM & Import CSV | Tambah/edit/hapus Sekolah & Posyandu, filter dinamis per armada, dan import massal via **CSV** |
| 💾 Backup & Restore (`.json`) | Export & import seluruh konfigurasi SPPG (Data PM, Armada, Driver, Link Gizi) antar HP |
| 📸 Kamera & Galeri Langsung | Memilih sumber **Kamera** atau **Galeri** langsung saat menekan tombol foto di web SIPGN |

---

## 🔧 Cara Build & Install

### Prasyarat
- **Android Studio** (dengan JDK 17 & Android SDK API 34)

### Build di Android Studio
1. Buka **Android Studio** → **File → Open** → pilih folder `SipgnApp`.
2. Tunggu proses **Gradle Sync** selesai.
3. Colok HP Android (aktifkan **USB Debugging**) atau jalankan Emulator.
4. Klik **▶ Run** (`Shift + F10`).

### Build Release APK (Signed)
1. Klik **Build → Generate Signed App Bundle / APK...** → pilih **APK**.
2. Buat atau pilih file **release keystore (`.jks`)** pribadi *(simpan di luar folder proyek dan jangan di-upload ke GitHub!)*.
3. Pilih build variant **release** → klik **Create**.

### Build Debug APK via Terminal
```bat
.\gradlew.bat assembleDebug
```
Output APK: `app\build\outputs\apk\debug\app-debug.apk`

---

## 🏗 Struktur Proyek

```text
app/src/main/
├── assets/
│   └── CONTOH_FORMAT_GIZI.xlsx  — Contoh template spreadsheet gizi
├── java/com/sipgn/pop/
│   ├── MainActivity.kt          — Menu utama, Backup/Restore JSON, & info pembuat
│   ├── MasterDataScreen.kt      — Kelola Data PM (+ Import CSV), Armada, & Pengaturan Gizi
│   ├── BrowserActivity.kt       — In-App Browser, menu internal ⚡, auto-fill, & hook kamera/galeri
│   └── data/
│       ├── MasterData.kt        — Model & penyimpanan SPPG, Armada, PM, Tracker, & Backup
│       └── GiziRepository.kt    — Parser Gizi dari Google Sheets CSV, .xlsx, .xls (POI), & .csv
└── res/xml/
    └── file_paths.xml           — Konfigurasi FileProvider
```

---

## 📋 Izin Aplikasi

| Izin | Fungsi |
|---|---|
| `INTERNET` | Membuka web SIPGN & mengambil data Gizi dari Google Sheets |
| `CAMERA` | Mengambil foto langsung dari kamera saat upload di form web |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | Kebutuhan fitur lokasi pada halaman web SIPGN |

---

## ⚠️ Catatan Keamanan Repository
- File `local.properties`, `*.jks`, `*.keystore`, `*.apk`, `*.aab`, `*.hprof`, `.idea/`, `.gradle/`, `build/`, dan `app/release/` sudah dikecualikan lewat `.gitignore`.
- Untuk upload ke GitHub lewat script di Windows, jalankan `upload_github.bat`.

---

## 👤 Pembuat & Kontak Error
**Create By Mr.RIAR**  
Laporkan error / hubungi via TikTok: [@maxlong_amal](https://www.tiktok.com/@maxlong_amal?_r=1&_t=ZS-9BzYcPxBvUr)

