'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

function buildCrcTable() {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    }
    table[n] = c >>> 0;
  }
  return table;
}

const CRC_TABLE = buildCrcTable();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const typeBuf = Buffer.from(type, 'ascii');
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(Buffer.concat([typeBuf, data])), 0);
  return Buffer.concat([len, typeBuf, data, crcBuf]);
}

function pointInPolygon(px, py, poly) {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const xi = poly[i][0];
    const yi = poly[i][1];
    const xj = poly[j][0];
    const yj = poly[j][1];
    const intersect = ((yi > py) !== (yj > py)) &&
      (px < ((xj - xi) * (py - yi)) / (yj - yi + 1e-9) + xi);
    if (intersect) inside = !inside;
  }
  return inside;
}

/**
 * Generates an embedded fallback PNG buffer (obsidian rounded tile with cyan-emerald bolt)
 * so the tray, popup, and window icons are never empty even if external icon assets are missing.
 */
function buildFallbackIconPng(size = 64) {
  const s = Math.max(16, Math.round(size));
  const raw = Buffer.alloc(s * (1 + s * 4));
  const cx = s / 2;
  const cy = s / 2;
  const hw = s * 0.45;
  const r = s * 0.2;
  const bolt = [
    [0.57 * s, 0.17 * s],
    [0.30 * s, 0.53 * s],
    [0.48 * s, 0.53 * s],
    [0.42 * s, 0.83 * s],
    [0.70 * s, 0.45 * s],
    [0.52 * s, 0.45 * s]
  ];

  for (let y = 0; y < s; y++) {
    const rowStart = y * (1 + s * 4);
    raw[rowStart] = 0;
    for (let x = 0; x < s; x++) {
      const idx = rowStart + 1 + x * 4;
      const qx = Math.abs(x + 0.5 - cx) - hw + r;
      const qy = Math.abs(y + 0.5 - cy) - hw + r;
      const dTile = Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r;
      if (dTile > 0.75) {
        continue;
      }
      const alpha = Math.max(0, Math.min(1, 0.75 - dTile));
      const inBorder = dTile > -s * 0.055;
      const inBolt = pointInPolygon(x + 0.5, y + 0.5, bolt);
      let red = 13;
      let green = 18;
      let blue = 28;
      if (inBorder || inBolt) {
        const t = Math.max(0, Math.min(1, (x + y) / (s * 2)));
        red = 0;
        green = Math.round(229 + t);
        blue = Math.round(255 - t * 137);
      }
      raw[idx] = red;
      raw[idx + 1] = green;
      raw[idx + 2] = blue;
      raw[idx + 3] = Math.round(alpha * 255);
    }
  }

  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(s, 0);
  ihdr.writeUInt32BE(s, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  return Buffer.concat([
    sig,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', zlib.deflateSync(raw, { level: 6 })),
    pngChunk('IEND', Buffer.alloc(0))
  ]);
}

function getIconCandidates({ mainDir, resourcesPath = '' } = {}) {
  const list = [];
  if (resourcesPath) {
    list.push(path.join(resourcesPath, 'icon.png'));
    list.push(path.join(resourcesPath, 'app.asar.unpacked', 'build', 'icon.png'));
    list.push(path.join(resourcesPath, 'app.asar.unpacked', 'src', 'assets', 'icon.png'));
  }
  if (mainDir) {
    list.push(path.join(mainDir, '..', 'assets', 'icon.png'));
    list.push(path.join(mainDir, '..', '..', 'build', 'icon.png'));
  }
  return Array.from(new Set(list));
}

function loadAppIcon({ nativeImage, mainDir, resourcesPath = process.resourcesPath || '', fsImpl = fs } = {}) {
  const candidates = getIconCandidates({ mainDir, resourcesPath });
  for (const p of candidates) {
    try {
      if (!fsImpl.existsSync(p)) continue;
      // Prefer Buffer loading: Electron nativeImage.createFromPath can return empty inside app.asar on Windows portable
      try {
        const buf = fsImpl.readFileSync(p);
        if (buf && buf.length > 0) {
          const fromBuf = nativeImage.createFromBuffer(buf);
          if (fromBuf && !fromBuf.isEmpty()) {
            return { image: fromBuf, source: p, usedFallback: false, dataUrl: buildPopupIconDataUrl(fromBuf) };
          }
        }
      } catch {
        // fall back to createFromPath
      }
      const fromPath = nativeImage.createFromPath(p);
      if (fromPath && !fromPath.isEmpty()) {
        return { image: fromPath, source: p, usedFallback: false, dataUrl: buildPopupIconDataUrl(fromPath) };
      }
    } catch {
      // try next candidate
    }
  }

  const fallbackBuf = buildFallbackIconPng(64);
  const fallbackImg = nativeImage.createFromBuffer(fallbackBuf);
  const dataUrl = `data:image/png;base64,${fallbackBuf.toString('base64')}`;
  return {
    image: fallbackImg && !fallbackImg.isEmpty() ? fallbackImg : nativeImage.createEmpty(),
    source: 'embedded-fallback',
    usedFallback: true,
    dataUrl
  };
}

function buildTrayIcon(icon, platform = process.platform) {
  if (!icon || icon.isEmpty()) return icon;
  const size = platform === 'win32' ? 32 : 22;
  const resized = icon.resize({ width: size, height: size, quality: 'best' });
  return resized && !resized.isEmpty() ? resized : icon;
}

function buildPopupIconDataUrl(icon) {
  if (!icon || icon.isEmpty()) return '';
  try {
    const resized = icon.resize({ width: 64, height: 64, quality: 'best' });
    const target = resized && !resized.isEmpty() ? resized : icon;
    return target.toDataURL();
  } catch {
    return '';
  }
}

module.exports = {
  buildFallbackIconPng,
  getIconCandidates,
  loadAppIcon,
  buildTrayIcon,
  buildPopupIconDataUrl
};
