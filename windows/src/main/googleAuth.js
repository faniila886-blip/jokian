'use strict';

const crypto = require('crypto');

const DOCS_ORIGIN = 'https://docs.google.com';

function sha1Hex(input) {
  return crypto.createHash('sha1').update(String(input), 'utf8').digest('hex');
}

function splitCookieBundleMetadata(raw) {
  if (!raw || typeof raw !== 'string') return { email: '', cookieBody: '' };
  let email = '';
  const remainingLines = [];
  for (const line of raw.split(/\r?\n/)) {
    const trimmedLine = line.trim();
    const metaMatch = trimmedLine.match(/^(?:gmail|email|akun)\s*:\s*(.+)$/i);
    if (metaMatch && remainingLines.length === 0) {
      if (!email) email = metaMatch[1].trim();
      continue;
    }
    remainingLines.push(line);
  }
  return {
    email,
    cookieBody: remainingLines.join('\n').trim()
  };
}

function formatCookieWithEmail(email, cookies) {
  const cleanCookies = String(cookies || '').trim();
  const cleanEmail = String(email || '').trim();
  if (!cleanCookies) return '';
  if (!cleanEmail) return cleanCookies;
  return `GMAIL: ${cleanEmail}\nCOOKIE: ${cleanCookies}`;
}

function parseCookieHeader(raw) {
  const map = new Map();
  if (!raw || typeof raw !== 'string') return map;
  const { cookieBody } = splitCookieBundleMetadata(raw);
  const trimmed = cookieBody.replace(/^cookie\s*:\s*/i, '').trim();
  if (!trimmed) return map;

  // Also support JSON array exported from browser cookie extensions
  if (trimmed.startsWith('[')) {
    try {
      const arr = JSON.parse(trimmed);
      if (Array.isArray(arr)) {
        for (const item of arr) {
          if (item && item.name && item.value !== undefined) {
            const k = String(item.name).trim();
            const v = String(item.value).trim();
            if (k && v) map.set(k, v);
          }
        }
        return map;
      }
    } catch {
      // Fall through to header parsing
    }
  }

  const cleaned = trimmed.replace(/\r?\n/g, ';');

  for (const seg of cleaned.split(';')) {
    const idx = seg.indexOf('=');
    if (idx > 0) {
      const k = seg.slice(0, idx).trim();
      const v = seg.slice(idx + 1).trim();
      if (k && v) map.set(k, v);
    }
  }
  return map;
}

function extractCookiesFromProfile(profile, extraCookies) {
  const extraMeta = splitCookieBundleMetadata(extraCookies || '');
  const map = parseCookieHeader(profile?.capturedCookies || '');
  if (extraCookies && typeof extraCookies === 'string') {
    for (const [k, v] of parseCookieHeader(extraCookies)) {
      map.set(k, v);
    }
  }
  const sapisid = map.get('SAPISID') || profile?.sapisid || '';
  const sapisid1p = map.get('__Secure-1PAPISID') || profile?.sapisid1p || '';
  const sapisid3p = map.get('__Secure-3PAPISID') || profile?.sapisid3p || '';
  const fullCookieHeader = Array.from(map.entries()).map(([k, v]) => `${k}=${v}`).join('; ');
  return {
    fullCookieHeader,
    cookieMap: map,
    cookieCount: map.size,
    detectedEmail: extraMeta.email || '',
    sapisid,
    sapisid1p,
    sapisid3p,
    hasAuthCookies: Boolean(sapisid || sapisid1p || sapisid3p)
  };
}

function buildSapisidAuthHeader(profile) {
  const extracted = extractCookiesFromProfile(profile);
  const ts = Math.floor(Date.now() / 1000);
  const parts = [];
  if (extracted.sapisid) parts.push(`SAPISIDHASH ${ts}_${sha1Hex(`${ts} ${extracted.sapisid} ${DOCS_ORIGIN}`)}`);
  if (extracted.sapisid1p) parts.push(`SAPISID1PHASH ${ts}_${sha1Hex(`${ts} ${extracted.sapisid1p} ${DOCS_ORIGIN}`)}`);
  if (extracted.sapisid3p) parts.push(`SAPISID3PHASH ${ts}_${sha1Hex(`${ts} ${extracted.sapisid3p} ${DOCS_ORIGIN}`)}`);
  return parts.join(' ');
}

function extractOuidFromHtml(html, fallback = '') {
  const m = String(html || '').match(/"(?:ouid|docs-pid|S06Grb)"\s*:\s*"(\d+)"/);
  return (m && m[1]) ? m[1] : (fallback || '');
}

function extractAuthUserFromUrl(url, fallback = '0') {
  const str = String(url || '');
  const pathMatch = str.match(/\/u\/(\d+)\//);
  const queryMatch = str.match(/[?&]authuser=(\d+)/);
  return (pathMatch && pathMatch[1]) || (queryMatch && queryMatch[1]) || (fallback && String(fallback).trim()) || '0';
}

module.exports = {
  sha1Hex,
  splitCookieBundleMetadata,
  formatCookieWithEmail,
  parseCookieHeader,
  extractCookiesFromProfile,
  buildSapisidAuthHeader,
  extractOuidFromHtml,
  extractAuthUserFromUrl
};
