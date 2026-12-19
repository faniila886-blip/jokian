# GForm Joki — Desktop Edition (Windows & Linux)

**by Rich • WA: 085155369470**

Aplikasi desktop **Windows & Linux (Debian / Ubuntu / Fedora / AppImage)** berbasis Electron hasil porting penuh dari **GForm Joki Android**:
- **Multi-Profile Google Login** terisolasi (tiap akun punya session Chromium & cookie jar terpisah, plus opsi tempel cookie manual dari Chrome).
- **WhatsApp Web Terintegrasi & Persisten** (tetap aktif memantau link baru meski dashboard diminimize ke System Tray, dengan penolakan URL terpotong elipsis dan baseline chat lama agar tidak menembak link basi).
- **Clipboard PC Watcher** (opsional: otomatis tangkap link `forms.gle/` saat Anda menekan `Ctrl+C` di WhatsApp Desktop/browser).
- **Popup ImGui HUD Always-On-Top** (bisa ditarik, diperkecil jadi bubble spinner, kontrol BOT/AKUN/CSV/LOG langsung di atas aplikasi lain).
- **Multi-CSV & Editor Lengkap** (impor file CSV lokal, **impor via link / folder Google Drive / Google Sheets** dengan opsi timpa otomatis berdasarkan nama file, buat/tempel CSV, edit/tambah/hapus baris, edit teks CSV mentah, pembagian baris per-profile atau round-robin).
- **Engine Google Form API** (Mode Normal & Mode Ngengkel tanpa batas jumlah spam shot + interval acak min–max ms, kompres foto otomatis 3–5 KB dari Google Drive / URL / file lokal PC, sinkronisasi draft basi otomatis, dan ekspor 3 pilihan laporan `.txt` — status data saja, log & respon server, atau semua 3 file).

## Instalasi di Linux

### Debian / Ubuntu / Linux Mint (`.deb`)
```bash
sudo apt install ./GForm-Joki-Debian-*-x64.deb
```

### Fedora / RHEL / openSUSE (`.rpm`)
```bash
sudo dnf install ./GForm-Joki-Fedora-*-x64.rpm
```

### Universal Linux (`.AppImage`)
```bash
chmod +x GForm-Joki-Linux-*-x64.AppImage
./GForm-Joki-Linux-*-x64.AppImage
```

> **Catatan Wayland / GNOME:** Jika ikon System Tray tidak tampil di GNOME bawaan (seperti Fedora Workstation), aplikasi tetap berjalan normal tanpa menyembunyikan jendela saat di-minimize atau di-close. Anda bisa memasang ekstensi *AppIndicator* bila ingin fitur minimize ke tray.

## Cara Build Otomatis di GitHub Actions

### Opsi 1 — Dari Repository ini langsung (Release Gabungan Android + Windows + Linux)
1. Push project dari AI Studio ke GitHub seperti biasa.
2. Buka tab **Actions** → **Build & Release Android APK + Windows EXE + Linux (DEB/RPM)** (otomatis berjalan saat push ke `main`/`master` atau klik **Run workflow**).
3. Setelah selesai, buka menu **Releases** — satu rilis berisi:
   - **Android**: `GForm-Joki-*-debug.apk`
   - **Windows**: `GForm-Joki-Setup-*-x64.exe` dan `GForm-Joki-Portable-*-x64.exe`
   - **Linux**: `GForm-Joki-Debian-*-x64.deb`, `GForm-Joki-Fedora-*-x64.rpm`, dan `GForm-Joki-Linux-*-x64.AppImage`

### Opsi 2 — Jadikan Repository GitHub Khusus Desktop
1. Export project sebagai ZIP dari AI Studio.
2. Buat repository baru di GitHub (mis. `gform-joki-desktop`).
3. Upload **isi folder `windows/`** (termasuk folder `.github/workflows/build-windows-exe.yml` dan `.github/workflows/build-linux.yml`) ke repository baru tersebut.
4. GitHub Actions akan otomatis mem-build **Windows EXE** serta **Linux DEB / RPM / AppImage** lalu mengunggahnya ke menu **Releases**.

## Cara Build Lokal (Opsional)
Pastikan **Node.js 20+** terpasang (untuk build `.rpm` di Debian/Ubuntu pasang juga `sudo apt install rpm`), lalu jalankan di folder `windows/`:

```bash
npm install
npm run start       # jalankan langsung
npm run build:win   # hasilkan Setup & Portable .exe di folder dist/
npm run build:linux # hasilkan Debian (.deb), Fedora (.rpm), & AppImage di folder dist/
npm run build:deb   # hanya .deb
npm run build:rpm   # hanya .rpm
```
