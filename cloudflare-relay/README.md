# GForm Joki — Real-Time Relay (Cloudflare Worker, Gratis)

Relay ini menggantikan polling file GitHub (`command.json` / `result.json`) dengan **WebSocket + long-poll instan (~100–300 ms)**.
Data cookie Google & CSV **tidak pernah** dikirim lewat relay — tetap tersimpan di repository GitHub **Private** dan langsung dihapus setelah selesai.

Menggunakan **SQLite-backed Durable Objects** yang tersedia gratis di **Cloudflare Workers Free Plan** (100.000 request/hari).

## Cara Deploy (Sekali Saja, ~2 Menit)

1. Pastikan sudah punya akun gratis di [Cloudflare](https://dash.cloudflare.com/).
2. Masuk ke folder `cloudflare-relay/` lalu jalankan:
   ```bash
   npx wrangler login
   npx wrangler deploy
   ```
3. Catat URL Worker yang muncul (contoh: `https://gform-beta-relay.nama-anda.workers.dev`).
4. Buat **RELAY_SECRET** bebas yang kuat (misal 24+ karakter acak), lalu simpan ke Cloudflare Worker:
   ```bash
   npx wrangler secret put RELAY_SECRET
   ```
   (Tempel secret Anda saat diminta.)
5. Di repository GitHub **Private** runner Anda (`gform-beta-runner`):
   - Buka **Settings → Secrets and variables → Actions → New repository secret**
   - Nama: `RELAY_SECRET`
   - Value: secret **yang sama persis** dengan langkah 4.
   - Update juga file `.github/workflows/gform-beta-runner.yml` dan `runner/cloudRunner.js` dari folder `github-runner/`.
6. Di aplikasi **GForm Joki** (Android / Desktop → kartu **GitHub Actions Runner BETA**):
   - Isi **Relay URL**: `https://gform-beta-relay.nama-anda.workers.dev`
   - Isi **Relay Secret**: secret yang sama
   - Klik **Simpan**, lalu **Tes Koneksi** untuk memverifikasi repo PRIVATE + relay real-time!

## Mode Fallback Otomatis

Jika **Relay URL / Relay Secret** dikosongkan, aplikasi dan runner otomatis kembali memakai jembatan file GitHub (`command.json` / `result.json`) seperti sebelumnya.
