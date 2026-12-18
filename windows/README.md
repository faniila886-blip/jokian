# GForm Joki — Windows Edition

**by Rich • WA: 085155369470**

Aplikasi desktop Windows (Electron) hasil porting penuh dari **GForm Joki Android**:
- **Multi-Profile Google Login** terisolasi (tiap akun punya session Chromium & cookie jar terpisah, plus opsi tempel cookie manual dari Chrome).
- **WhatsApp Web Terintegrasi & Persisten** (tetap aktif memantau link baru meski dashboard diminimize ke System Tray, dengan penolakan URL terpotong elipsis dan baseline chat lama agar tidak menembak link basi).
- **Clipboard PC Watcher** (opsional: otomatis tangkap link `forms.gle/` saat Anda menekan `Ctrl+C` di WhatsApp Desktop/browser).
- **Popup ImGui HUD Always-On-Top** (bisa ditarik, diperkecil jadi bubble spinner, kontrol BOT/AKUN/CSV/LOG langsung di atas aplikasi lain).
- **Multi-CSV & Editor Lengkap** (impor file CSV lokal, **impor via link / folder Google Drive / Google Sheets** dengan opsi timpa otomatis berdasarkan nama file, buat/tempel CSV, edit/tambah/hapus baris, edit teks CSV mentah, pembagian baris per-profile atau round-robin).
- **Engine Google Form API** (Mode Normal & Mode Ngengkel tanpa batas jumlah spam shot + interval acak min–max ms, kompres foto otomatis 3–5 KB dari Google Drive / URL / file lokal PC, sinkronisasi draft basi otomatis, dan ekspor 3 file laporan `.txt` — status data, respon server, log kegiatan).

## Cara Build `.exe` Otomatis di GitHub Actions

### Opsi 1 — Dari Repository ini langsung (Release Gabungan APK + EXE)
1. Push project dari AI Studio ke GitHub seperti biasa.
2. Buka tab **Actions** → **Build & Release Android APK + Windows EXE** (otomatis berjalan saat push ke `main`/`master` atau klik **Run workflow**).
3. Setelah selesai, buka menu **Releases** — satu rilis berisi **APK Android** (`GForm-Joki-*-debug.apk`) sekaligus **EXE Windows** (`GForm-Joki-Setup-*.exe` dan `GForm-Joki-Portable-*.exe`).

### Opsi 2 — Jadikan Repository GitHub Khusus Windows
1. Export project sebagai ZIP dari AI Studio.
2. Buat repository baru di GitHub (mis. `gform-joki-windows`).
3. Upload **isi folder `windows/`** (termasuk folder `.github/workflows/build-windows-exe.yml`) ke repository baru tersebut.
4. GitHub Actions akan otomatis mem-build **Setup `.exe`** dan **Portable `.exe`** lalu mengunggahnya ke menu **Releases**.

## Cara Build Lokal di Windows (Opsional)
Pastikan **Node.js 20+** terpasang, lalu jalankan di folder `windows/`:

```powershell
npm install
npm run start       # jalankan langsung
npm run build:win   # hasilkan Setup & Portable .exe di folder dist/
```
