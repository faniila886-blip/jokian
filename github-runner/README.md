# GForm Joki — GitHub Actions Cloud Runner (BETA)

Folder ini adalah paket **standalone** untuk menjalankan tembak API Google Form dari server GitHub Actions (koneksi datacenter cepat) sementara **pantau WhatsApp tetap di aplikasi** (Android / Windows / Linux).

> **PENTING (Keamanan):** Repo GitHub untuk runner ini **WAJIB PRIVATE**. Aplikasi akan otomatis menolak mengirim cookie jika repo terdeteksi *public*.

## Cara Setup (Akun GitHub Terpisah)

1. Login ke **akun GitHub lain** yang ingin dipakai.
2. Buat repository baru dengan pilihan **Private** (misalnya: `gform-beta-runner`), centang *Add a README file* agar branch `main` langsung tersedia.
3. Upload isi folder ini ke root repository tersebut:
   - `.github/workflows/gform-beta-runner.yml`
   - `runner/cloudRunner.js`
4. Buat **Personal Access Token (PAT)**:
   - Buka **Settings → Developer settings → Personal access tokens**
   - Direkomendasikan **Fine-grained token**:
     - *Repository access*: pilih hanya repo private tadi (`gform-beta-runner`)
     - *Permissions*:
       - **Actions**: `Read and write`
       - **Contents**: `Read and write`
       - **Workflows**: `Read and write` (opsional jika menggunakan Classic token, centang `repo` + `workflow`)
   - Salin token yang muncul.
5. Di aplikasi **GForm Joki** (HUD), aktifkan toggle **GitHub Actions Cloud Runner (BETA)**, lalu isi:
   - **Owner**: username akun GitHub kedua
   - **Repo Private**: nama repo (mis. `gform-beta-runner`)
   - **Branch**: `main`
   - **Workflow File**: `gform-beta-runner.yml`
   - **Token (PAT)**: tempel token tadi
   - **Max Menit**: mis. `120` (batas aman kuota; runner tetap mati otomatis begitu bot selesai!)
6. Klik **Simpan**, lalu klik **Tes Koneksi** untuk memastikan repo terbaca sebagai **PRIVATE** dan workflow ditemukan.

## Mode Cepat Real-Time (Opsional, Rekomendasi)

Agar jeda kirim sinyal `FIRE` turun dari ~2–5 detik menjadi **~100–300 ms** tanpa commit GitHub bolak-balik, deploy relay gratis di folder **`cloudflare-relay/`**, lalu tambahkan **Actions Secret** `RELAY_SECRET` di repo private ini dan isi **Relay URL + Relay Secret** di aplikasi.

## Catatan Penggunaan & Hemat Kuota

- Saat **Mulai Watch** ditekan (mode BETA ON), aplikasi langsung menyalakan runner di GitHub agar **pre-warmed** (menghindari delay cold start 5–30 detik) dan mendownload foto (dari link Google Drive/URL publik/akses cookie).
- Foto berupa **path file lokal di PC/HP** tidak bisa dibaca oleh server GitHub; gunakan link Google Drive atau URL gambar.
- Saat link Google Form masuk dari WA, aplikasi mengirim sinyal `FIRE` ke repo, runner menembak serentak, menulis `runner/result.json`, langsung **menghapus `runner/session.json`**, lalu berhenti (`exit 0`) dan aplikasi membatalkan run sebagai pengaman kuota.
- Tombol **Stop** langsung mengirim sinyal `STOP`, menghapus `runner/session.json`, dan membatalkan GitHub Action yang sedang berjalan.
- Matikan toggle **BETA** kapan saja untuk kembali ke mode **Stabil (Lokal)**.
