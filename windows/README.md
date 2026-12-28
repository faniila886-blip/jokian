# GForm Joki — Desktop Edition (Windows & Linux)

**by Rich • WA: 085155369470**

Aplikasi desktop **Windows & Linux (Debian / Ubuntu / Fedora / AppImage)** berbasis Electron hasil porting penuh dari **GForm Joki Android**:
- **Multi-Profile Google Login** terisolasi (tiap akun punya session Chromium & cookie jar terpisah, plus opsi tempel cookie manual dari Chrome).
- **WhatsApp Web Terintegrasi & Persisten** (tetap aktif memantau link baru meski dashboard diminimize ke System Tray, dengan penolakan URL terpotong elipsis dan baseline chat lama agar tidak menembak link basi).
- **Clipboard PC Watcher** (opsional: otomatis tangkap link `forms.gle/` saat Anda menekan `Ctrl+C` di WhatsApp Desktop/browser).
- **Popup ImGui HUD Always-On-Top** (bisa ditarik, diperkecil jadi bubble spinner, kontrol BOT/AKUN/CSV/LOG langsung di atas aplikasi lain).
- **Multi-CSV & Editor Lengkap** (impor file CSV lokal, **impor via link / folder Google Drive / Google Sheets** dengan opsi timpa otomatis berdasarkan nama file, buat/tempel CSV, edit/tambah/hapus baris, edit teks CSV mentah, pembagian baris per-profile atau round-robin).
- **Engine Google Form API** (Mode Normal & Mode Ngengkel tanpa batas jumlah spam shot + interval acak min–max ms, kompres foto otomatis 3–5 KB dari Google Drive / URL / file lokal PC, sinkronisasi draft basi otomatis, dan ekspor 3 pilihan laporan `.txt` — status data saja, log & respon server, atau semua 3 file).

## Instalasi di Linux (x64 & ARM64)

### Debian / Ubuntu / Linux Mint (`.deb`)
```bash
# Untuk ARM64 (aarch64)
sudo apt install ./GForm-Joki-Debian-*-arm64.deb

# Untuk x64 (amd64)
sudo apt install ./GForm-Joki-Debian-*-amd64.deb
```

### Fedora / RHEL / openSUSE (`.rpm`)
```bash
# Untuk ARM64 (aarch64)
sudo dnf install ./GForm-Joki-Fedora-*-aarch64.rpm

# Untuk x64 (x86_64)
sudo dnf install ./GForm-Joki-Fedora-*-x86_64.rpm
```

### Universal Linux (`.AppImage`)
```bash
chmod +x GForm-Joki-Linux-*-arm64.AppImage
./GForm-Joki-Linux-*-arm64.AppImage
```

> **Catatan Wayland / GNOME:** Jika ikon System Tray tidak tampil di GNOME bawaan (seperti Fedora Workstation), aplikasi tetap berjalan normal tanpa menyembunyikan jendela saat di-minimize atau di-close. Anda bisa memasang ekstensi *AppIndicator* bila ingin fitur minimize ke tray.

## Mode Portable & Multi-Clone (Windows `.exe` / Linux `.AppImage`)
Versi **Portable `.exe`** dan **`.AppImage`** kini benar-benar portable dan dapat dijalankan banyak instance sekaligus di satu PC tanpa data tercampur:
- **Clone dalam satu folder:** Salin lalu ubah nama file, mis. `Bot-1.exe` dan `Bot-2.exe`. Data masing-masing otomatis disimpan terpisah di `Bot-1-data/` dan `Bot-2-data/`.
- **Clone di folder berbeda:** Salin file ke folder terpisah (meski nama file sama), mis. `C:\Bots\A\GForm-Joki-Portable.exe` dan `C:\Bots\B\GForm-Joki-Portable.exe`. Semua akun Google, cookies, WA Web, CSV, pengaturan, dan log tetap terisolasi di foldernya masing-masing.
- **Pindah PC / Flashdisk:** Cukup salin file `.exe`/`.AppImage` beserta folder `<NamaFile>-data/`.
- **Override manual (opsional):** Jalankan dengan flag `--data-dir="D:\DataBot1"` atau environment variable `GFORM_DATA_DIR`.
- **Klik badge `PORTABLE` di pojok kiri atas** untuk langsung membuka folder data clone yang sedang berjalan.

## Cara Build Otomatis di GitHub Actions

### Opsi 1 — Dari Repository ini langsung (Release Gabungan Android + Windows + Linux)
1. Push project dari AI Studio ke GitHub seperti biasa.
2. Buka tab **Actions** → **Build & Release Android APK + Windows EXE + Linux (DEB/RPM)** (otomatis berjalan saat push ke `main`/`master` atau klik **Run workflow**).
3. Setelah selesai, buka menu **Releases** — satu rilis berisi:
   - **Android**: `GForm-Joki-*-debug.apk`
   - **Windows**: `GForm-Joki-Setup-*-x64.exe` dan `GForm-Joki-Portable-*-x64.exe`
   - **Linux ARM64**: `GForm-Joki-Debian-*-arm64.deb`, `GForm-Joki-Fedora-*-aarch64.rpm`, dan `GForm-Joki-Linux-*-arm64.AppImage`
   - **Linux x64**: `GForm-Joki-Debian-*-amd64.deb`, `GForm-Joki-Fedora-*-x86_64.rpm`, dan `GForm-Joki-Linux-*-x86_64.AppImage`

### Opsi 2 — Jadikan Repository GitHub Khusus Desktop
1. Export project sebagai ZIP dari AI Studio.
2. Buat repository baru di GitHub (mis. `gform-joki-desktop`).
3. Upload **isi folder `windows/`** (termasuk folder `.github/workflows/build-windows-exe.yml` dan `.github/workflows/build-linux.yml`) ke repository baru tersebut.
4. GitHub Actions akan otomatis mem-build **Windows EXE** serta **Linux DEB / RPM / AppImage (x64 & ARM64)** lalu mengunggahnya ke menu **Releases**.

## Cara Build Lokal (Opsional)
Pastikan **Node.js 20+** terpasang (untuk build `.rpm` di Debian/Ubuntu pasang juga `sudo apt install rpm`), lalu jalankan di folder `windows/`:

```bash
npm install
npm run start             # jalankan langsung
npm run build:win         # Setup & Portable .exe (x64)
npm run build:linux       # Debian (.deb), Fedora (.rpm), & AppImage (x64 & arm64)
npm run build:linux:arm64 # khusus ARM64
npm run build:linux:x64   # khusus x64
```
