# GForm Joki — Real-Time Relay (Cloudflare Worker, Gratis)

Relay ini menggantikan polling file GitHub (`command.json` / `result.json`) dengan **WebSocket + long-poll instan (~100–300 ms)**.
Data cookie Google & CSV **tidak pernah** dikirim lewat relay — tetap tersimpan di repository GitHub **Private** dan langsung dihapus setelah selesai.

Menggunakan **SQLite-backed Durable Objects** yang tersedia gratis di **Cloudflare Workers Free Plan** (100.000 request/hari).

---

## Cara 1 (Paling Mudah — 1 Klik via GitHub Actions, Tanpa Ketik Perintah)

Cocok langsung dari HP/tablet tanpa install apa pun atau buka Codespaces:

1. Di [Dashboard Cloudflare](https://dash.cloudflare.com/):
   - Salin **Account ID** (terlihat di sidebar kanan halaman **Workers & Pages** atau URL dashboard).
   - Buka **My Profile → API Tokens → Create Token**, pilih template **Edit Cloudflare Workers**, lalu klik **Create Token** dan salin token-nya.
2. Di repo GitHub ini (**Settings → Secrets and variables → Actions → New repository secret**), tambahkan 3 secret:
   - `CLOUDFLARE_API_TOKEN` → token Cloudflare tadi
   - `CLOUDFLARE_ACCOUNT_ID` → Account ID Cloudflare tadi
   - `RELAY_SECRET` → sandi bebas yang kuat (misal 24+ karakter acak)
3. Buka tab **Actions** → pilih **Deploy Cloudflare Relay** → klik **Run workflow**.
4. Setelah selesai (centang hijau), buka log step **Deploy Worker & Pasang RELAY_SECRET** dan salin URL Worker (contoh: `https://gform-beta-relay.<subdomain>.workers.dev`).
5. Lanjutkan ke bagian **Hubungkan ke Repo Runner & Aplikasi** di bawah.

---

## Cara 2 (Opsional — via Codespaces / Terminal)

Jika lebih suka lewat terminal atau GitHub Codespaces:

1. Masuk ke folder `cloudflare-relay/` lalu jalankan:
   ```bash
   npx wrangler login
   npx wrangler deploy
   ```
2. Catat URL Worker yang muncul (contoh: `https://gform-beta-relay.nama-anda.workers.dev`).
3. Simpan **RELAY_SECRET** ke Cloudflare Worker:
   ```bash
   npx wrangler secret put RELAY_SECRET
   ```
   (Tempel secret bebas yang kuat saat diminta.)

---

## Hubungkan ke Repo Runner & Aplikasi

1. Di repository GitHub **Private** runner Anda (`gform-beta-runner`):
   - Buka **Settings → Secrets and variables → Actions → New repository secret**
   - Nama: `RELAY_SECRET`
   - Value: secret **yang sama persis** dengan langkah sebelumnya.
   - Update juga file `.github/workflows/gform-beta-runner.yml` dan `runner/cloudRunner.js` dari folder `github-runner/`.
2. Di aplikasi **GForm Joki** (Android / Desktop → kartu **GitHub Actions Runner BETA**):
   - Isi **Relay URL**: `https://gform-beta-relay.<subdomain>.workers.dev`
   - Isi **Relay Secret**: secret yang sama
   - Klik **Simpan**, lalu **Tes Koneksi** untuk memverifikasi repo PRIVATE + relay real-time!

## Mode Fallback Otomatis

Jika **Relay URL / Relay Secret** dikosongkan, aplikasi dan runner otomatis kembali memakai jembatan file GitHub (`command.json` / `result.json`) seperti sebelumnya.
