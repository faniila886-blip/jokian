'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

// Generate a crisp 512x512 RGBA PNG icon (Obsidian cyber-terminal tile + glowing cyan/emerald bolt)
// using only built-in Node modules so electron-builder converts it cleanly to Windows .ico.
const SIZE = 512;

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

function clamp(v, lo, hi) {
  return v < lo ? lo : v > hi ? hi : v;
}

function mix(a, b, t) {
  return a + (b - a) * t;
}

function roundedRectSdf(px, py, cx, cy, hw, hh, r) {
  const qx = Math.abs(px - cx) - hw + r;
  const qy = Math.abs(py - cy) - hh + r;
  const out = Math.hypot(Math.max(qx, 0), Math.max(qy, 0));
  const inside = Math.min(Math.max(qx, qy), 0);
  return out + inside - r;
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

function distToSegment(px, py, ax, ay, bx, by) {
  const vx = bx - ax;
  const vy = by - ay;
  const wx = px - ax;
  const wy = py - ay;
  const c1 = wx * vx + wy * vy;
  if (c1 <= 0) return Math.hypot(px - ax, py - ay);
  const c2 = vx * vx + vy * vy;
  if (c2 <= c1) return Math.hypot(px - bx, py - by);
  const t = c1 / c2;
  return Math.hypot(px - (ax + t * vx), py - (ay + t * vy));
}

function distToPolygon(px, py, poly) {
  let minD = Infinity;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const d = distToSegment(px, py, poly[j][0], poly[j][1], poly[i][0], poly[i][1]);
    if (d < minD) minD = d;
  }
  return minD;
}

function renderIconPng() {
  const raw = Buffer.alloc(SIZE * (1 + SIZE * 4));
  const cx = SIZE / 2;
  const cy = SIZE / 2;

  const bolt = [
    [292, 86],
    [154, 272],
    [248, 272],
    [214, 426],
    [360, 232],
    [264, 232]
  ];

  for (let y = 0; y < SIZE; y++) {
    const rowStart = y * (1 + SIZE * 4);
    raw[rowStart] = 0; // filter: None
    for (let x = 0; x < SIZE; x++) {
      const idx = rowStart + 1 + x * 4;
      const dTile = roundedRectSdf(x + 0.5, y + 0.5, cx, cy, 232, 232, 98);
      if (dTile > 1.5) {
        raw[idx] = 0;
        raw[idx + 1] = 0;
        raw[idx + 2] = 0;
        raw[idx + 3] = 0;
        continue;
      }

      const alphaTile = clamp(1.0 - (dTile + 0.5) / 2.0, 0, 1);

      // Subtle vertical gradient obsidian background
      const gy = y / SIZE;
      let r = mix(11, 20, gy);
      let g = mix(14, 28, gy);
      let b = mix(20, 42, gy);

      // Radial cyan ambient glow in center
      const dCenter = Math.hypot(x - cx, y - cy);
      const ambient = clamp(1 - dCenter / 240, 0, 1);
      r += ambient * ambient * 6;
      g += ambient * ambient * 42;
      b += ambient * ambient * 56;

      // Subtle tactical border ring
      const borderBand = 1 - clamp(Math.abs(dTile + 14) / 6.5, 0, 1);
      if (borderBand > 0) {
        const bt = clamp((x + y) / (SIZE * 2), 0, 1);
        const br = mix(0, 0, bt);
        const bg = mix(229, 230, bt);
        const bb = mix(255, 118, bt);
        r = mix(r, br, borderBand * 0.9);
        g = mix(g, bg, borderBand * 0.9);
        b = mix(b, bb, borderBand * 0.9);
      }

      // Inner bolt glow + crisp fill
      const insideBolt = pointInPolygon(x + 0.5, y + 0.5, bolt);
      const dBolt = distToPolygon(x + 0.5, y + 0.5, bolt);
      if (!insideBolt && dBolt < 46) {
        const glow = Math.pow(1 - dBolt / 46, 2.6) * 0.65;
        r = mix(r, 0, glow);
        g = mix(g, 230, glow);
        b = mix(b, 205, glow);
      }
      if (insideBolt || dBolt < 1.2) {
        const cov = insideBolt ? 1.0 : clamp(1.0 - dBolt / 1.2, 0, 1);
        const gt = clamp((y - 86) / (426 - 86), 0, 1);
        const fr = mix(0, 0, gt);
        const fg = mix(229, 230, gt);
        const fb = mix(255, 118, gt);
        r = mix(r, fr, cov);
        g = mix(g, fg, cov);
        b = mix(b, fb, cov);
      }

      raw[idx] = Math.round(clamp(r, 0, 255));
      raw[idx + 1] = Math.round(clamp(g, 0, 255));
      raw[idx + 2] = Math.round(clamp(b, 0, 255));
      raw[idx + 3] = Math.round(clamp(alphaTile * 255, 0, 255));
    }
  }

  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(SIZE, 0);
  ihdr.writeUInt32BE(SIZE, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;

  const compressed = zlib.deflateSync(raw, { level: 6 });
  return Buffer.concat([
    sig,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', compressed),
    pngChunk('IEND', Buffer.alloc(0))
  ]);
}

function main() {
  const root = path.resolve(__dirname, '..');
  const buildDir = path.join(root, 'build');
  const assetsDir = path.join(root, 'src', 'assets');
  fs.mkdirSync(buildDir, { recursive: true });
  fs.mkdirSync(assetsDir, { recursive: true });

  const png = renderIconPng();
  fs.writeFileSync(path.join(buildDir, 'icon.png'), png);
  fs.writeFileSync(path.join(assetsDir, 'icon.png'), png);
  console.log(`Generated GForm Joki 512x512 icon (${png.length} bytes)`);
}

main();
