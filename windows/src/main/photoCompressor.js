'use strict';

const fs = require('fs');
const path = require('path');
const { nativeImage } = require('electron');

const COMPRESS_THRESHOLD_BYTES = 5 * 1024;
const TARGET_MIN_BYTES = 3 * 1024;
const TARGET_MAX_BYTES = 5 * 1024;
const MAX_DIM_STEPS = [340, 260, 200, 150, 110, 80];

function extractDriveId(raw) {
  const str = String(raw || '').trim();
  if (!str) return null;
  if (/^[a-zA-Z0-9_-]{15,}$/.test(str)) return str;
  const pathMatch = str.match(/\/d\/([a-zA-Z0-9_-]+)/);
  const queryMatch = str.match(/[?&]id=([a-zA-Z0-9_-]+)/);
  return (pathMatch && pathMatch[1]) || (queryMatch && queryMatch[1]) || null;
}

function buildDirectDriveUrls(rawValue) {
  const clean = String(rawValue || '').trim();
  const id = extractDriveId(clean);
  if (id) {
    return [
      `https://lh3.googleusercontent.com/d/${id}`,
      `https://drive.google.com/uc?export=download&id=${id}`,
      `https://drive.google.com/uc?export=view&id=${id}`
    ];
  }
  return [clean];
}

function isGoogleHost(urlStr) {
  try {
    const h = new URL(urlStr).hostname.toLowerCase();
    return h === 'google.com' || h.endsWith('.google.com') || h.endsWith('.googleusercontent.com');
  } catch {
    return false;
  }
}

class PhotoCompressor {
  constructor() {
    this.cache = new Map();
  }

  clearCache() {
    this.cache.clear();
  }

  getCachedStatus(source) {
    return this.cache.get(String(source || '').trim()) || null;
  }

  async prewarmForSource(rawSource, cookieHeader, compressEnabled, onLog) {
    const clean = String(rawSource || '').trim();
    if (!clean) return null;
    if (this.cache.has(clean)) return this.cache.get(clean);

    onLog(`Pre-warm & kompres foto untuk sumber: ${clean}`);
    const downloaded = await this.downloadAndCompress(clean, cookieHeader, compressEnabled, onLog);
    if (downloaded) {
      this.cache.set(clean, downloaded);
      onLog(`Pre-cache foto tersimpan (${(downloaded.bytes.length / 1024).toFixed(2)} KB)`);
    }
    return downloaded;
  }

  async getOrDownload(rawSource, cookieHeader, compressEnabled, onLog) {
    const clean = String(rawSource || '').trim();
    if (!clean) return null;
    const cached = this.cache.get(clean);
    if (cached) {
      onLog(`Foto diambil dari pre-cache (${(cached.bytes.length / 1024).toFixed(2)} KB)`);
      return { ...cached, fromCache: true };
    }
    onLog(`Mendownload foto langsung dari sumber: ${clean}`);
    const result = await this.downloadAndCompress(clean, cookieHeader, compressEnabled, onLog);
    if (result) {
      this.cache.set(clean, result);
    } else {
      onLog(`Gagal mendownload foto dari semua URL sumber: ${clean}`);
    }
    return result;
  }

  async downloadAndCompress(cleanSource, cookieHeader, compressEnabled, onLog) {
    // Allow local Windows file paths in addition to Google Drive / HTTP URLs
    if (!/^https?:\/\//i.test(cleanSource) && fs.existsSync(cleanSource)) {
      try {
        const buf = fs.readFileSync(cleanSource);
        const ext = path.extname(cleanSource).toLowerCase();
        const mime = ext === '.png' ? 'image/png' : ext === '.webp' ? 'image/webp' : 'image/jpeg';
        return compressEnabled ? this.compressIfNeeded(buf, mime, onLog) : {
          bytes: buf,
          base64: buf.toString('base64'),
          mime,
          fromCache: false
        };
      } catch {
        return null;
      }
    }

    for (const url of buildDirectDriveUrls(cleanSource)) {
      const raw = await this.fetchBytes(url, cookieHeader);
      if (raw && raw.bytes.length > 0) {
        return compressEnabled ? this.compressIfNeeded(raw.bytes, raw.mime, onLog) : {
          bytes: raw.bytes,
          base64: raw.bytes.toString('base64'),
          mime: raw.mime,
          fromCache: false
        };
      }
    }
    return null;
  }

  async fetchBytes(url, cookieHeader) {
    const attempts = cookieHeader && cookieHeader.trim() ? ['', cookieHeader] : [''];
    for (const ck of attempts) {
      try {
        let currentUrl = url;
        for (let hop = 0; hop < 8; hop++) {
          const ac = new AbortController();
          const timer = setTimeout(() => ac.abort(), 15000);
          try {
            const headers = {};
            if (ck && isGoogleHost(currentUrl)) headers.Cookie = ck;
            const res = await fetch(currentUrl, { method: 'GET', headers, redirect: 'manual', signal: ac.signal });
            if (res.status >= 300 && res.status < 400) {
              const loc = res.headers.get('location');
              if (!loc) break;
              currentUrl = new URL(loc, currentUrl).toString();
              continue;
            }
            if (res.ok) {
              const ct = (res.headers.get('content-type') || '').toLowerCase();
              if (!ct.includes('text/html')) {
                const ab = await res.arrayBuffer();
                const bytes = Buffer.from(ab);
                if (bytes.length > 0) {
                  const mime = ct.startsWith('image/') ? ct.split(';')[0].trim() : 'image/jpeg';
                  return { bytes, mime };
                }
              }
            }
            break;
          } finally {
            clearTimeout(timer);
          }
        }
      } catch {
        // Try next cookie/URL candidate
      }
    }
    return null;
  }

  compressIfNeeded(rawBytes, mime, onLog) {
    if (rawBytes.length <= COMPRESS_THRESHOLD_BYTES) {
      return { bytes: rawBytes, base64: rawBytes.toString('base64'), mime, fromCache: false };
    }

    const img = nativeImage.createFromBuffer(rawBytes);
    if (!img || img.isEmpty()) {
      return { bytes: rawBytes, base64: rawBytes.toString('base64'), mime, fromCache: false };
    }

    const size = img.getSize();
    const natW = Math.max(1, size.width);
    const natH = Math.max(1, size.height);

    const encodeAt = (maxDim, quality) => {
      let w = natW;
      let h = natH;
      if (w > maxDim || h > maxDim) {
        const scale = Math.min(maxDim / w, maxDim / h);
        w = Math.max(1, Math.round(w * scale));
        h = Math.max(1, Math.round(h * scale));
      }
      const resized = (w !== natW || h !== natH) ? img.resize({ width: w, height: h, quality: 'better' }) : img;
      const buf = resized.toJPEG(quality);
      return { bytes: buf, width: w, height: h, quality };
    };

    let bestUnderMax = null;
    let smallestOverall = null;

    for (const maxDim of MAX_DIM_STEPS) {
      let lo = 8;
      let hi = 85;
      for (let iter = 0; iter < 6; iter++) {
        const q = Math.floor((lo + hi) / 2);
        const cand = encodeAt(maxDim, q);
        if (!smallestOverall || cand.bytes.length < smallestOverall.bytes.length) {
          smallestOverall = cand;
        }
        if (cand.bytes.length <= TARGET_MAX_BYTES) {
          if (!bestUnderMax || cand.bytes.length > bestUnderMax.bytes.length) {
            bestUnderMax = cand;
          }
          lo = q + 1;
        } else {
          hi = q - 1;
        }
        if (cand.bytes.length >= TARGET_MIN_BYTES && cand.bytes.length <= TARGET_MAX_BYTES) break;
      }
      if (bestUnderMax && (bestUnderMax.bytes.length >= TARGET_MIN_BYTES || bestUnderMax.quality >= 72)) {
        break;
      }
    }

    const picked = bestUnderMax || smallestOverall;
    if (picked && picked.bytes.length > 0 && picked.bytes.length < rawBytes.length) {
      onLog(
        `Kompres foto sukses: ${(rawBytes.length / 1024).toFixed(1)} KB -> ` +
          `${(picked.bytes.length / 1024).toFixed(2)} KB (${picked.width}x${picked.height}, q=${picked.quality})`
      );
      return {
        bytes: picked.bytes,
        base64: picked.bytes.toString('base64'),
        mime: 'image/jpeg',
        fromCache: false
      };
    }

    return { bytes: rawBytes, base64: rawBytes.toString('base64'), mime, fromCache: false };
  }
}

module.exports = {
  PhotoCompressor,
  extractDriveId,
  buildDirectDriveUrls
};
