'use strict';

const { extractCookiesFromProfile } = require('./googleAuth');

const BACKUP_SCHEMA = 'gform-joki-accounts-v1';
const BACKUP_VERSION = 1;
const DEFAULT_ACCENT_HEX = '#00E5FF';

function normalizeColorHex(raw, fallback = DEFAULT_ACCENT_HEX) {
  if (typeof raw === 'number' && Number.isFinite(raw)) {
    const rgb = (Math.trunc(raw) & 0x00FFFFFF).toString(16).padStart(6, '0').toUpperCase();
    return `#${rgb}`;
  }
  const str = String(raw || '').trim();
  if (!str) return fallback;
  if (/^#[0-9a-f]{6}$/i.test(str)) return str.toUpperCase();
  if (/^#[0-9a-f]{8}$/i.test(str)) return `#${str.slice(3).toUpperCase()}`;
  if (/^0x[0-9a-f]{6,8}$/i.test(str)) {
    const hex = str.slice(2).slice(-6).toUpperCase();
    return `#${hex.padStart(6, '0')}`;
  }
  return fallback;
}

function buildExportFileName(date = new Date()) {
  const pad = (n) => String(n).padStart(2, '0');
  const stamp = [
    date.getFullYear(),
    pad(date.getMonth() + 1),
    pad(date.getDate())
  ].join('-') + '_' + [
    pad(date.getHours()),
    pad(date.getMinutes()),
    pad(date.getSeconds())
  ].join('-');
  return `GFormJoki-Akun-${stamp}.json`;
}

function serializeAccountsExport(profiles, platform = 'desktop') {
  const accounts = (Array.isArray(profiles) ? profiles : []).map((p) => {
    const extracted = extractCookiesFromProfile(p, '');
    const sapisid = extracted.sapisid || p.sapisid || '';
    const sapisid1p = extracted.sapisid1p || p.sapisid1p || '';
    const sapisid3p = extracted.sapisid3p || p.sapisid3p || '';
    const hasAuth = Boolean(sapisid || sapisid1p || sapisid3p);
    return {
      name: String(p.name || '').trim() || 'Akun Google',
      googleEmail: String(p.googleEmail || '').trim(),
      isEnabledForBurst: p.isEnabledForBurst !== false,
      userAgentMode: String(p.userAgentMode || 'CHROME_DESKTOP'),
      customUserAgent: String(p.customUserAgent || ''),
      capturedCookies: extracted.fullCookieHeader || String(p.capturedCookies || ''),
      sapisid,
      sapisid1p,
      sapisid3p,
      ouid: String(p.ouid || ''),
      authUser: String(p.authUser || '0').trim() || '0',
      colorHex: normalizeColorHex(p.colorHex),
      isLoggedIn: Boolean(p.isLoggedIn || hasAuth),
      lastLoginAt: p.lastLoginAt || null
    };
  });

  return JSON.stringify(
    {
      schema: BACKUP_SCHEMA,
      version: BACKUP_VERSION,
      exportedAt: Date.now(),
      platform,
      accountCount: accounts.length,
      accounts
    },
    null,
    2
  );
}

function normalizeImportedAccount(raw, index) {
  if (!raw || typeof raw !== 'object') return null;
  const rawCookies = String(raw.capturedCookies || raw.cookies || '').trim();
  const extracted = extractCookiesFromProfile(
    {
      capturedCookies: '',
      sapisid: String(raw.sapisid || ''),
      sapisid1p: String(raw.sapisid1p || ''),
      sapisid3p: String(raw.sapisid3p || '')
    },
    rawCookies
  );

  const googleEmail = String(raw.googleEmail || raw.email || extracted.detectedEmail || '').trim();
  const name = String(raw.name || '').trim() || (googleEmail ? googleEmail.split('@')[0] : `Akun Google ${index + 1}`);
  const sapisid = extracted.sapisid || String(raw.sapisid || '').trim();
  const sapisid1p = extracted.sapisid1p || String(raw.sapisid1p || '').trim();
  const sapisid3p = extracted.sapisid3p || String(raw.sapisid3p || '').trim();
  const hasAuth = Boolean(sapisid || sapisid1p || sapisid3p);

  const rawUa = String(raw.userAgentMode || 'CHROME_DESKTOP').trim();
  const allowedUa = new Set(['CHROME_DESKTOP', 'CHROME_ANDROID', 'CUSTOM']);
  const userAgentMode = allowedUa.has(rawUa) ? rawUa : 'CHROME_DESKTOP';

  return {
    name,
    googleEmail,
    isEnabledForBurst: raw.isEnabledForBurst !== false,
    userAgentMode,
    customUserAgent: String(raw.customUserAgent || '').trim(),
    capturedCookies: extracted.fullCookieHeader,
    sapisid,
    sapisid1p,
    sapisid3p,
    ouid: String(raw.ouid || '').trim(),
    authUser: String(raw.authUser || '0').replace(/\D+/g, '') || '0',
    colorHex: normalizeColorHex(raw.colorHex),
    isLoggedIn: Boolean(raw.isLoggedIn || hasAuth || googleEmail),
    hasAuth,
    cookieCount: extracted.cookieCount,
    lastLoginAt: typeof raw.lastLoginAt === 'number' && Number.isFinite(raw.lastLoginAt) ? raw.lastLoginAt : Date.now()
  };
}

function parseAccountsImport(rawText) {
  const trimmed = String(rawText || '').trim();
  if (!trimmed) {
    return { ok: false, error: 'File export akun kosong.', accounts: [] };
  }

  let parsed;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return { ok: false, error: 'Format file bukan JSON yang valid.', accounts: [] };
  }

  const list = Array.isArray(parsed)
    ? parsed
    : (parsed && Array.isArray(parsed.accounts) ? parsed.accounts : null);

  if (!list) {
    return { ok: false, error: 'Struktur file tidak dikenali (tidak ada daftar accounts).', accounts: [] };
  }

  const accounts = [];
  list.forEach((item, idx) => {
    const norm = normalizeImportedAccount(item, idx);
    if (norm) accounts.push(norm);
  });

  if (accounts.length === 0) {
    return { ok: false, error: 'Tidak ada data akun valid di dalam file.', accounts: [] };
  }

  return {
    ok: true,
    schema: (parsed && !Array.isArray(parsed) && parsed.schema) ? String(parsed.schema) : '',
    exportedAt: (parsed && !Array.isArray(parsed) && parsed.exportedAt) ? parsed.exportedAt : null,
    platform: (parsed && !Array.isArray(parsed) && parsed.platform) ? String(parsed.platform) : '',
    accounts
  };
}

module.exports = {
  BACKUP_SCHEMA,
  BACKUP_VERSION,
  normalizeColorHex,
  buildExportFileName,
  serializeAccountsExport,
  parseAccountsImport
};
