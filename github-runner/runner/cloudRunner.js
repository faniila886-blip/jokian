'use strict';

const crypto = require('crypto');
const cheerio = require('cheerio');

let sharp = null;
try {
  // Optional fast image compression to 3-5 KB JPEG
  sharp = require('sharp');
} catch {
  sharp = null;
}

let WebSocketClient = null;
try {
  WebSocketClient = require('ws');
} catch {
  WebSocketClient = null;
}

const TOKEN = String(process.env.GITHUB_TOKEN || '').trim();
const REPO = String(process.env.GITHUB_REPOSITORY || '').trim();
const BRANCH = String(process.env.RUNNER_BRANCH || 'main').trim() || 'main';
const RUN_ID = String(process.env.GITHUB_RUN_ID || '').trim();
const SESSION_ID = String(process.env.SESSION_ID || '').trim();
const ENV_RELAY_URL = String(process.env.RELAY_URL || '').trim().replace(/\/+$/, '');
const RELAY_SECRET = String(process.env.RELAY_SECRET || '').trim();
let activeRelayUrl = ENV_RELAY_URL;
const RAW_MAX_MIN = Number(process.env.MAX_MINUTES || 120);
const MAX_MINUTES = Number.isFinite(RAW_MAX_MIN) ? Math.min(350, Math.max(5, Math.round(RAW_MAX_MIN))) : 120;

const COMMAND_PATH = 'runner/command.json';
const SESSION_PATH = 'runner/session.json';
const STATUS_PATH = 'runner/status.json';
const RESULT_PATH = 'runner/result.json';

const POLL_INTERVAL_MS = 750;
const RESULT_MAX_BYTES = 850 * 1024;
const DOCS_ORIGIN = 'https://docs.google.com';
const DEFAULT_DESKTOP_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const DEFAULT_ANDROID_UA =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36';

const CLOSED_OR_FULL_REGEX =
  /no\s+longer\s+accepting\s+responses|tidak\s+lagi\s+menerima\s+(tanggapan|respons|jawaban)|try\s+contacting\s+the\s+owner|coba\s+hubungi\s+pemilik\s+formulir|(pendaftaran|formulir|form)\s+(sudah|telah)?\s*(ditutup|penuh)|(kuota|kapasitas)\s+(sudah|telah)?\s*penuh|registration\s+is\s+(closed|full)|form\s+is\s+(closed|full)/i;
const SUCCESS_REGEX =
  /(respons|jawaban)\s+anda\s+telah\s+(dicatat|direkam)|your\s+response\s+has\s+been\s+recorded/i;
const DRIVE_UPLOAD_URL =
  'https://clients6.google.com/upload/drive/v2internal/files?openDrive=false&reason=907&syncType=0&errorRecovery=false&OriginatorHint=MISC_FIRST_PARTY_APP&uploadType=multipart&supportsTeamDrives=true&fields=id,title,mimeType&pinned=false&key=AIzaSyAw-cTyp9Xotzvu3vNDWhDU3E9NConkKxQ';
const FAKE_NAME_BASE = 'trukjagoanku';

const COMPRESS_THRESHOLD_BYTES = 5 * 1024;
const TARGET_MAX_BYTES = 5 * 1024;
const MAX_DIM_STEPS = [340, 260, 200, 150, 110, 80];

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function randomInt(min, max) {
  return Math.floor(Math.random() * (max - min + 1)) + min;
}

function sha1Hex(input) {
  return crypto.createHash('sha1').update(String(input), 'utf8').digest('hex');
}

function safeLog(level, msg) {
  const ts = new Date().toISOString();
  console.log(`[${ts}] [${level}] ${String(msg || '')}`);
}

function ghHeaders(extra = {}) {
  return {
    Authorization: `Bearer ${TOKEN}`,
    Accept: 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
    'User-Agent': 'gform-joki-beta-runner',
    ...extra
  };
}

function contentUrl(filePath) {
  const clean = filePath.split('/').map(encodeURIComponent).join('/');
  return `https://api.github.com/repos/${REPO}/contents/${clean}`;
}

let isPublicRepo = false;
let sessionLoadedFromGitHub = false;

async function inspectRepoSecurity() {
  const res = await fetch(`https://api.github.com/repos/${REPO}`, { headers: ghHeaders() });
  if (!res.ok) {
    throw new Error(`Tidak bisa membaca metadata repo (HTTP ${res.status}).`);
  }
  const repo = await res.json();
  isPublicRepo = !repo || repo.private !== true;
  if (isPublicRepo && (!ENV_RELAY_URL || !RELAY_SECRET)) {
    throw new Error('DITOLAK: Repo PUBLIC wajib mengaktifkan Real-Time Relay (RELAY_URL & RELAY_SECRET di GitHub Actions) agar cookie/data tidak pernah tertulis di GitHub.');
  }
  return { isPrivate: !isPublicRepo, isPublic: isPublicRepo };
}

async function getJsonFile(filePath, etag = '') {
  const headers = ghHeaders(etag ? { 'If-None-Match': etag } : {});
  const res = await fetch(`${contentUrl(filePath)}?ref=${encodeURIComponent(BRANCH)}`, { headers });
  if (res.status === 304) {
    return { notModified: true, etag };
  }
  if (res.status === 404) {
    return { notFound: true, etag: '' };
  }
  if (!res.ok) {
    throw new Error(`GitHub GET ${filePath} gagal (HTTP ${res.status})`);
  }
  const nextEtag = res.headers.get('etag') || '';
  const meta = await res.json();
  const raw = meta.content ? Buffer.from(String(meta.content).replace(/\n/g, ''), 'base64').toString('utf8') : '';
  let data = null;
  try {
    data = raw ? JSON.parse(raw) : null;
  } catch {
    data = null;
  }
  return { notModified: false, notFound: false, sha: meta.sha || '', etag: nextEtag, data };
}

async function putJsonFile(filePath, obj, message) {
  const serialized = JSON.stringify(obj);
  const contentB64 = Buffer.from(serialized, 'utf8').toString('base64');

  for (let attempt = 1; attempt <= 4; attempt++) {
    let sha = '';
    try {
      const existing = await fetch(`${contentUrl(filePath)}?ref=${encodeURIComponent(BRANCH)}`, {
        headers: ghHeaders()
      });
      if (existing.ok) {
        const meta = await existing.json();
        sha = meta.sha || '';
      }
    } catch {
      // ignore and retry put
    }

    const body = {
      message: message || `chore: update ${filePath}`,
      content: contentB64,
      branch: BRANCH
    };
    if (sha) body.sha = sha;

    const res = await fetch(contentUrl(filePath), {
      method: 'PUT',
      headers: ghHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(body)
    });
    if (res.ok) return true;
    if ((res.status === 409 || res.status === 422) && attempt < 4) {
      await sleep(250 * attempt);
      continue;
    }
    throw new Error(`GitHub PUT ${filePath} gagal (HTTP ${res.status})`);
  }
  return false;
}

let sessionWiped = false;
async function wipeSessionFile() {
  if (sessionWiped) return;
  sessionWiped = true;
  if (activeRelayUrl && RELAY_SECRET) {
    await deleteRelaySessionData(activeRelayUrl).catch(() => {});
  }
  if (isPublicRepo || !sessionLoadedFromGitHub) {
    return;
  }
  try {
    await putJsonFile(
      SESSION_PATH,
      { cleared: true, sessionId: SESSION_ID, clearedAt: Date.now() },
      'chore: wipe runner session'
    );
    safeLog('INFO', 'Data sesi sementara di runner/session.json telah dibersihkan.');
  } catch (err) {
    safeLog('WARN', `Gagal membersihkan session.json dari script (cleanup YAML akan jalan): ${err.message}`);
  }
}

async function writeStatus(state, extra = {}) {
  if (isPublicRepo) return;
  try {
    await putJsonFile(
      STATUS_PATH,
      {
        sessionId: SESSION_ID,
        state,
        runId: RUN_ID,
        updatedAt: Date.now(),
        ...extra
      },
      `chore: runner status ${state}`
    );
  } catch (err) {
    safeLog('WARN', `Gagal menulis status ${state}: ${err.message}`);
  }
}

// --- Auth & Cookie helpers (mirrors windows/src/main/googleAuth.js) ---
function resolveUserAgent(profile) {
  if (!profile) return DEFAULT_DESKTOP_UA;
  if (profile.userAgentMode === 'CHROME_ANDROID') return DEFAULT_ANDROID_UA;
  if (profile.userAgentMode === 'CUSTOM' && profile.customUserAgent && profile.customUserAgent.trim()) {
    return profile.customUserAgent.trim();
  }
  return DEFAULT_DESKTOP_UA;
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
  return { email, cookieBody: remainingLines.join('\n').trim() };
}

function parseCookieHeader(raw) {
  const map = new Map();
  if (!raw || typeof raw !== 'string') return map;
  const { cookieBody } = splitCookieBundleMetadata(raw);
  const trimmed = cookieBody.replace(/^cookie\s*:\s*/i, '').trim();
  if (!trimmed) return map;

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
      // fall through
    }
  }

  for (const seg of trimmed.replace(/\r?\n/g, ';').split(';')) {
    const idx = seg.indexOf('=');
    if (idx > 0) {
      const k = seg.slice(0, idx).trim();
      const v = seg.slice(idx + 1).trim();
      if (k && v) map.set(k, v);
    }
  }
  return map;
}

function extractCookiesFromProfile(profile) {
  const map = parseCookieHeader(profile?.capturedCookies || '');
  const sapisid = map.get('SAPISID') || profile?.sapisid || '';
  const sapisid1p = map.get('__Secure-1PAPISID') || profile?.sapisid1p || '';
  const sapisid3p = map.get('__Secure-3PAPISID') || profile?.sapisid3p || '';
  const fullCookieHeader = Array.from(map.entries()).map(([k, v]) => `${k}=${v}`).join('; ');
  return {
    fullCookieHeader,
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

function isGoogleHost(urlStr) {
  try {
    const h = new URL(urlStr).hostname.toLowerCase();
    return h === 'google.com' || h.endsWith('.google.com') || h.endsWith('.googleusercontent.com');
  } catch {
    return false;
  }
}

// --- Photo pre-warm & optional sharp compression ---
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

const photoCache = new Map();

async function fetchImageBytes(url, cookieHeader) {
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
      // try next candidate
    }
  }
  return null;
}

async function compressPhotoIfPossible(bytes, mime) {
  if (!sharp || bytes.length <= COMPRESS_THRESHOLD_BYTES) {
    return { bytes, base64: bytes.toString('base64'), mime, fromCache: false };
  }
  let best = bytes;
  try {
    for (const dim of MAX_DIM_STEPS) {
      for (const q of [55, 40, 28, 18]) {
        const out = await sharp(bytes)
          .rotate()
          .resize({ width: dim, height: dim, fit: 'inside', withoutEnlargement: true })
          .jpeg({ quality: q, mozjpeg: true })
          .toBuffer();
        if (out.length < best.length) best = out;
        if (out.length <= TARGET_MAX_BYTES) {
          return { bytes: out, base64: out.toString('base64'), mime: 'image/jpeg', fromCache: false };
        }
      }
    }
  } catch {
    return { bytes, base64: bytes.toString('base64'), mime, fromCache: false };
  }
  return { bytes: best, base64: best.toString('base64'), mime: 'image/jpeg', fromCache: false };
}

async function getOrDownloadPhoto(rawSource, cookieHeader, compressEnabled) {
  const clean = String(rawSource || '').trim();
  if (!clean) return null;
  if (photoCache.has(clean)) {
    return { ...photoCache.get(clean), fromCache: true };
  }
  // Runner is in cloud, so local desktop file paths cannot be read here
  if (!/^https?:\/\//i.test(clean) && !extractDriveId(clean)) {
    return null;
  }
  for (const url of buildDirectDriveUrls(clean)) {
    const raw = await fetchImageBytes(url, cookieHeader);
    if (raw && raw.bytes.length > 0) {
      const processed = compressEnabled
        ? await compressPhotoIfPossible(raw.bytes, raw.mime)
        : { bytes: raw.bytes, base64: raw.bytes.toString('base64'), mime: raw.mime, fromCache: false };
      photoCache.set(clean, processed);
      return processed;
    }
  }
  return null;
}

// --- Google Form HTTP & Parser ---
async function httpRequest(initialUrl, { method = 'GET', headers = {}, body = undefined, cookieHeader = '', timeoutMs = 20000, externalController = null } = {}) {
  let currentUrl = initialUrl;
  let currentMethod = method;
  let currentBody = body;
  const reqHeadersBase = { ...headers };

  for (let hop = 0; hop < 10; hop++) {
    const ac = new AbortController();
    const onExternalAbort = () => ac.abort();
    if (externalController) {
      if (externalController.signal.aborted) {
        const err = new Error('Aborted');
        err.name = 'AbortError';
        throw err;
      }
      externalController.signal.addEventListener('abort', onExternalAbort, { once: true });
    }
    const timer = setTimeout(() => ac.abort(), timeoutMs);

    try {
      const reqHeaders = { ...reqHeadersBase };
      if (cookieHeader && isGoogleHost(currentUrl)) {
        reqHeaders.Cookie = cookieHeader;
      }
      const res = await fetch(currentUrl, {
        method: currentMethod,
        headers: reqHeaders,
        body: currentBody,
        redirect: 'manual',
        signal: ac.signal
      });
      if (res.status >= 300 && res.status < 400) {
        const loc = res.headers.get('location');
        if (loc) {
          currentUrl = new URL(loc, currentUrl).toString();
          if (res.status === 301 || res.status === 302 || res.status === 303) {
            if (currentMethod !== 'GET' && currentMethod !== 'HEAD') {
              currentMethod = 'GET';
              currentBody = undefined;
              delete reqHeadersBase['Content-Type'];
              delete reqHeadersBase['content-type'];
            }
          }
          continue;
        }
      }
      const text = await res.text();
      return {
        status: res.status,
        statusText: res.statusText || '',
        finalUrl: currentUrl,
        body: text
      };
    } finally {
      clearTimeout(timer);
      if (externalController) {
        externalController.signal.removeEventListener('abort', onExternalAbort);
      }
    }
  }
  throw new Error('Terlalu banyak redirect');
}

function extractFbPublicLoadData(html) {
  const idx = html.indexOf('FB_PUBLIC_LOAD_DATA_');
  if (idx === -1) return null;
  const eqIdx = html.indexOf('=', idx + 20);
  if (eqIdx === -1) return null;
  const start = html.indexOf('[', eqIdx);
  if (start === -1) return null;

  let depth = 0;
  let inStr = false;
  let esc = false;
  for (let i = start; i < html.length; i++) {
    const ch = html[i];
    if (inStr) {
      if (esc) esc = false;
      else if (ch === '\\') esc = true;
      else if (ch === '"') inStr = false;
    } else if (ch === '"') {
      inStr = true;
    } else if (ch === '[') {
      depth++;
    } else if (ch === ']') {
      depth--;
      if (depth === 0) {
        try {
          return JSON.parse(html.slice(start, i + 1));
        } catch {
          return null;
        }
      }
    }
  }
  return null;
}

function findPhotoQuestionEntryId($) {
  const fu = ($('input[name="fuIds"]').first().attr('value') || '').trim();
  if (fu && /^\d{4,}$/.test(fu)) return fu;

  let found = null;
  $('div[jsmodel="CP1oW"][data-params], [data-params]').each((_, elem) => {
    if (found) return false;
    const blk = $(elem);
    const raw = blk.attr('data-params') || '';
    if (raw.startsWith('%.@.')) {
      try {
        const arr = JSON.parse('[' + raw.slice(4));
        const q = Array.isArray(arr) ? arr[0] : null;
        if (q && Number(q[3]) === 13) {
          const eid = q[4]?.[0]?.[0];
          if (eid !== undefined && eid !== null && String(eid).trim()) {
            found = String(eid);
            return false;
          }
        }
      } catch {
        // ignore
      }
    }
    let hasUploadBtn = false;
    blk.find('[role="button"], button').each((__, b) => {
      const btn = $(b);
      const t = `${btn.attr('aria-label') || ''} ${btn.text() || ''}`.toLowerCase();
      if (t.includes('add file') || t.includes('tambahkan file')) {
        hasUploadBtn = true;
        return false;
      }
    });
    if (hasUploadBtn) {
      const m = raw.match(/\[\[(\d{5,}),/);
      if (m && m[1]) {
        found = m[1];
        return false;
      }
    }
  });
  return found;
}

function extractEntryIds($, rawHtml) {
  const items = [];
  const fbData = extractFbPublicLoadData(rawHtml);
  const questionsArr = fbData?.[1]?.[1];
  if (Array.isArray(questionsArr)) {
    for (const q of questionsArr) {
      if (!Array.isArray(q)) continue;
      const title = String(q[1] || '').replace(/\s+/g, ' ').trim();
      const qType = Number.isFinite(Number(q[3])) ? Number(q[3]) : -1;
      const eidRaw = q[4]?.[0]?.[0];
      const eid = (eidRaw !== undefined && eidRaw !== null) ? String(eidRaw).trim() : '';
      if (eid && ![6, 8, 11].includes(qType)) items.push({ title, qType, eid });
    }
  }
  if (items.length === 0) {
    $('[data-params]').each((_, elem) => {
      const raw = $(elem).attr('data-params') || '';
      if (!raw.startsWith('%.@.')) return;
      try {
        const arr = JSON.parse('[' + raw.slice(4));
        const q = Array.isArray(arr) ? arr[0] : null;
        if (!Array.isArray(q)) return;
        const title = String(q[1] || '').replace(/\s+/g, ' ').trim();
        const qType = Number.isFinite(Number(q[3])) ? Number(q[3]) : -1;
        const eidRaw = q[4]?.[0]?.[0];
        const eid = (eidRaw !== undefined && eidRaw !== null) ? String(eidRaw).trim() : '';
        if (eid) items.push({ title, qType, eid });
      } catch {
        // ignore
      }
    });
  }

  const eqi = (a, b) => a.toLowerCase() === b.toLowerCase();
  const hasi = (a, b) => a.toLowerCase().includes(b.toLowerCase());

  const emailQ = items.find((it) => it.qType !== 13 && eqi(it.title, 'EMAIL'))
    || items.find((it) => it.qType !== 13 && hasi(it.title, 'EMAIL'));
  const namaQ = items.find((it) => it.qType !== 13 && it !== emailQ && eqi(it.title, 'NAMA'))
    || items.find((it) => it.qType !== 13 && it !== emailQ && hasi(it.title, 'NAMA'));
  const nomorQ = items.find((it) =>
    it.qType !== 13 && it !== emailQ && it !== namaQ &&
    (hasi(it.title, 'NO KENDARAAN') || hasi(it.title, 'NOMOR') || hasi(it.title, 'PLAT'))
  );
  const photoQ = items.find((it) => it.qType === 13);

  return {
    emailEntryId: emailQ ? emailQ.eid : null,
    namaEntryId: namaQ ? namaQ.eid : null,
    nomorEntryId: nomorQ ? nomorQ.eid : null,
    photoEntryId: photoQ ? photoQ.eid : findPhotoQuestionEntryId($)
  };
}

function hasFormClosedElement($) {
  const phrases = ['try contacting the owner', 'coba hubungi pemilik formulir'];
  let closed = false;
  $('.UatU5d').each((_, el) => {
    const t = $(el).text().replace(/\s+/g, ' ').trim().toLowerCase();
    if (phrases.some((p) => t.includes(p))) {
      closed = true;
      return false;
    }
  });
  if (closed) return true;
  if ($('form#mG61Hd, form[action*=formResponse]').length === 0) {
    const msg = $('.vHW8K, .cBGGJd, .m7w29c, .freebirdFormviewerViewResponseConfirmationMessage')
      .text().replace(/\s+/g, ' ').trim();
    if (msg && CLOSED_OR_FULL_REGEX.test(msg)) return true;
  }
  return false;
}

function hasSuccessConfirmationElement($) {
  if ($('form#mG61Hd, form[action*=formResponse]').length > 0) return false;
  let ok = false;
  $('.vHW8K, .freebirdFormviewerViewResponseConfirmationMessage').each((_, el) => {
    if (SUCCESS_REGEX.test($(el).text().replace(/\s+/g, ' ').trim())) {
      ok = true;
      return false;
    }
  });
  return ok;
}

function verifyApiResponseDom(rawHtml, status, finalUrl) {
  try {
    const htmlStr = String(rawHtml || '');
    // Fast-path: avoid expensive cheerio.load() across 30 concurrent spam bursts for unambiguous 200 OK confirmation
    if (
      status === 200 &&
      SUCCESS_REGEX.test(htmlStr) &&
      !/<form[^>]+(?:id=["']mG61Hd["']|action=[^>]*formResponse)/i.test(htmlStr) &&
      !/captcha|recaptcha|data-sitekey/i.test(htmlStr) &&
      !/accounts\.google\.com/i.test(String(finalUrl || ''))
    ) {
      const m = htmlStr.match(/class=["'][^"']*(?:vHW8K|freebirdFormviewerViewResponseConfirmationMessage)[^"']*["'][^>]*>([^<]+)</i);
      const matched = m && m[1] ? m[1].replace(/\s+/g, ' ').trim() : 'Respons Anda telah dicatat';
      if (SUCCESS_REGEX.test(matched)) {
        return { kind: 'success', detail: '', matchedText: matched, staleDraft: false };
      }
    }
    const $ = cheerio.load(htmlStr);
    const hasForm = $('form#mG61Hd, form[action*=formResponse]').length > 0;
    const alertsArr = [];
    $('[role="alert"], .SL4Sz, .aGJE1b, .M6tHv').each((_, el) => {
      const t = $(el).text().replace(/\s+/g, ' ').trim();
      if (t) alertsArr.push(t);
    });
    const alerts = alertsArr.slice(0, 3).join(' | ');
    const lowBody = ($('body').text() || rawHtml || '').replace(/\s+/g, ' ').trim().toLowerCase();
    const naip = $('[jsname="NAIPbb"]').first();
    const naipAttribs = (naip.length > 0 && naip[0].attribs) ? naip[0].attribs : {};
    const trueFlags = Object.entries(naipAttribs)
      .filter(([, v]) => v === 'true')
      .map(([k]) => k.replace(/^data-/, ''));
    const staleDraft = $('form').first().attr('data-draft-response-stale') === 'true';

    if (
      $('.g-recaptcha, iframe[src*=recaptcha], [data-sitekey], #recaptcha, script[src*="recaptcha/api.js"]').length > 0 ||
      naipAttribs['data-captcha-required'] === 'true' ||
      naipAttribs['data-captcha-challenge-failed'] === 'true' ||
      /captcha|recaptcha/i.test(alerts)
    ) {
      return {
        kind: 'captcha',
        detail: `HTTP ${status} ${alerts || 'Captcha / reCAPTCHA terdeteksi'}`.trim(),
        matchedText: '',
        staleDraft
      };
    }

    const closedText = $('.UatU5d').first().text().replace(/\s+/g, ' ').trim().toLowerCase();
    if (closedText.includes('try contacting the owner') || closedText.includes('coba hubungi pemilik formulir')) {
      return { kind: 'closed', detail: closedText, matchedText: '', staleDraft };
    }

    const vhwText = $('.vHW8K, .freebirdFormviewerViewResponseConfirmationMessage')
      .text().replace(/\s+/g, ' ').trim();
    if (status === 200 && !hasForm && vhwText && SUCCESS_REGEX.test(vhwText)) {
      return { kind: 'success', detail: '', matchedText: vhwText, staleDraft };
    }

    if (!hasForm && CLOSED_OR_FULL_REGEX.test(`${vhwText} ${lowBody}`)) {
      const msg = vhwText ||
        $('.cBGGJd, .m7w29c').first().text().replace(/\s+/g, ' ').trim() ||
        'Pendaftaran ditutup atau penuh';
      return { kind: 'closed', detail: msg.slice(0, 140), matchedText: '', staleDraft };
    }

    if (
      status === 408 || status === 429 || status >= 500 || status === 0 ||
      naipAttribs['data-has-retryable-error'] === 'true' ||
      naipAttribs['data-too-many-responses'] === 'true' ||
      /harap coba lagi|coba lagi|try again|terjadi error saat mengirim jawaban anda|problem submitting your response/i.test(`${alerts} ${lowBody}`)
    ) {
      const fallback = trueFlags.length > 0 ? `retryable (${trueFlags.join(',')})` : 'server sibuk/timeout';
      return { kind: 'overload', detail: `HTTP ${status} ${alerts || fallback}`.trim(), matchedText: '', staleDraft };
    }

    if (status !== 200) {
      return { kind: 'other', detail: `HTTP ${status}`, matchedText: '', staleDraft };
    }

    const redirectNote = String(finalUrl || '').includes('accounts.google.com') ? 'Login required; ' : '';
    const detail = `${redirectNote}flags=[${trueFlags.join(',')}]${staleDraft ? ' staleDraft=true' : ''} ${alerts}`.trim() ||
      'Respon tidak berisi teks dicatat/direkam/recorded';
    return { kind: 'rejected', detail, matchedText: '', staleDraft };
  } catch {
    return { kind: 'other', detail: `HTTP ${status}`, matchedText: '', staleDraft: false };
  }
}

function setHeadlessField(ctx, name, value) {
  if (!value || !String(value).trim()) return false;
  const idx = ctx.baseFields.findIndex(([k]) => k === name);
  if (idx >= 0) {
    if (ctx.baseFields[idx][1] !== value) {
      ctx.baseFields[idx] = [name, value];
      return true;
    }
    return false;
  }
  ctx.baseFields.push([name, value]);
  return true;
}

function refreshHeadlessTokensFromHtml(ctx, rawHtml) {
  try {
    const $ = cheerio.load(rawHtml || '');
    let updated = false;
    for (const n of ['token', 'tag', 'fbzx', 'dlut']) {
      const v = $(`form input[name="${n}"]`).first().attr('value') || '';
      if (v && setHeadlessField(ctx, n, v)) updated = true;
    }
    return updated;
  } catch {
    return false;
  }
}

function buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx) {
  const params = new URLSearchParams();
  let hasEntryField = false;

  for (const [k, v] of headlessCtx.baseFields) {
    params.append(k, v);
    if (k.startsWith('entry.') && v.length > 0) hasEntryField = true;
  }
  for (const [eid, valStr] of Object.entries(fillState.textEntryMap)) {
    params.set(`entry.${eid}`, valStr);
    if (String(valStr).length > 0) hasEntryField = true;
  }
  if (fillState.emailVal && fillState.emailVal.trim() && !params.has('emailAddress')) {
    params.set('emailAddress', fillState.emailVal);
  }

  if (uploadedItems.length > 0 && photoEntryId) {
    const pName = `entry.${photoEntryId}`;
    const fileArr = uploadedItems.map((item) => [item.driveId, item.safeName, item.mime]);
    params.set(pName, JSON.stringify([fileArr]));
    params.set('fuIds', photoEntryId);
    hasEntryField = true;

    const fbzx = params.get('fbzx') || '';
    const emailAddr = params.get('emailAddress') || (fillState.emailVal && fillState.emailVal.trim() ? fillState.emailVal : null);
    const pr = [];
    const seenKeys = new Set();
    for (const [k, v] of params.entries()) {
      if (seenKeys.has(k)) continue;
      seenKeys.add(k);
      if (!k.startsWith('entry.') || k.endsWith('_sentinel')) continue;
      const eid = parseInt(k.slice(6), 10);
      if (!Number.isFinite(eid)) continue;
      if (k === pName) pr.push([null, eid, null, 0, [fileArr]]);
      else pr.push([null, eid, [v], 0]);
    }
    if (fbzx && pr.length > 0) {
      params.set('partialResponse', JSON.stringify([pr, null, fbzx, null, null, null, emailAddr, 1]));
    }
  }

  if (!params.has('fbzx') || !hasEntryField) {
    throw new Error('Token fbzx/entry.* belum siap.');
  }

  const sentKeys = Array.from(new Set(Array.from(params.keys())));
  return {
    postUrl: headlessCtx.postUrl,
    encodedBody: params.toString(),
    sentKeys,
    hasTok: params.has('token'),
    hasTag: params.has('tag'),
    token: params.get('token') || '',
    fbzx: params.get('fbzx') || ''
  };
}

async function fetchAndParseFormHeadless({ initialUrl, profile, cookieHeader, row, totalRows, maxAttempts, reports, logs }) {
  let res = null;
  let lastErr = 'Gagal mengambil halaman form';

  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const t0 = Date.now();
    try {
      res = await httpRequest(initialUrl, {
        method: 'GET',
        headers: { 'User-Agent': resolveUserAgent(profile) },
        cookieHeader,
        timeoutMs: 20000
      });
      res.durationMs = Date.now() - t0;
      if (res.status === 200 && res.body) break;
      lastErr = `GET form HTTP ${res.status}`;
    } catch (err) {
      lastErr = err?.message || 'Network error';
      res = null;
    }
    if (attempt < maxAttempts) await sleep(200);
  }

  if (!res || res.status !== 200 || !res.body) {
    reports.push({
      profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
      phase: 'headless_get_form', attempt: maxAttempts, maxAttempts, durationMs: 0,
      statusCode: res?.status || 0, outcome: 'GAGAL', kind: 'get_form_error', detail: lastErr
    });
    throw new Error(lastErr);
  }

  const finalUrl = res.finalUrl || initialUrl;
  if (finalUrl.includes('accounts.google.com')) {
    throw new Error('Cookie kedaluwarsa / diarahkan ke login Google.');
  }

  const $ = cheerio.load(res.body);
  if (hasSuccessConfirmationElement($)) {
    return { state: 'already_success' };
  }
  if (hasFormClosedElement($)) {
    return { state: 'closed' };
  }

  const formEl = $('form#mG61Hd, form[action*=formResponse]').first();
  let postUrl = formEl.attr('action') || '';
  if (!postUrl) {
    postUrl = finalUrl.replace(/\/viewform(\?.*)?$/i, '/formResponse').split('?')[0];
  } else {
    postUrl = new URL(postUrl, finalUrl).toString();
  }

  const baseFields = [];
  formEl.find('input[name]').each((_, el) => {
    const name = $(el).attr('name');
    const type = String($(el).attr('type') || '').toLowerCase();
    if (!name || type === 'submit' || type === 'button' || type === 'file') return;
    baseFields.push([name, $(el).attr('value') || '']);
  });

  const ids = extractEntryIds($, res.body);
  if (!ids.namaEntryId || !ids.nomorEntryId) {
    throw new Error('Entry ID NAMA / NO KENDARAAN tidak ditemukan di form.');
  }

  const ouid = extractOuidFromHtml(res.body, profile.ouid);
  reports.push({
    profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
    phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
    statusCode: res.status, outcome: 'SUKSES', kind: 'success',
    detail: `Form parsed OK (${res.durationMs}ms)`,
    finalUrl
  });
  logs.push({ level: 'INFO', message: `[Cloud • ${profile.name}] Form parsed (${res.durationMs}ms)` });

  const textEntryMap = {};
  if (ids.emailEntryId) textEntryMap[ids.emailEntryId] = row.email || '';
  textEntryMap[ids.namaEntryId] = row.nama || '';
  textEntryMap[ids.nomorEntryId] = row.nomor || '';

  return {
    state: 'ready',
    finalUrl,
    headlessCtx: { formUrl: finalUrl, postUrl, baseFields, ouid },
    fillState: { textEntryMap, emailVal: (row.email && row.email.trim()) ? row.email : (profile.googleEmail || '') },
    photoEntryId: ids.photoEntryId
  };
}

async function uploadSinglePhotoViaApi({ photo, safeName, targetFormUrl, profile, cookieHeader, row, totalRows, maxAttempts, reports }) {
  const authHeader = buildSapisidAuthHeader(profile);
  if (!authHeader) throw new Error('SAPISIDHASH kosong (belum login Google).');

  const boundary = `gf${Date.now().toString(36)}${randomInt(1000, 9999)}`;
  const metaJson = JSON.stringify({ title: safeName, mimeType: photo.mime, modifiedDate: new Date().toISOString() });
  const bodyString =
    `--${boundary}\r\n` +
    `content-type: application/json; charset=UTF-8\r\n\r\n` +
    `${metaJson}` +
    `\r\n--${boundary}\r\n` +
    `content-transfer-encoding: base64\r\n` +
    `content-length: ${photo.base64.length}\r\n` +
    `content-type: ${photo.mime}\r\n\r\n` +
    `${photo.base64}` +
    `\r\n--${boundary}--`;

  const authUser = extractAuthUserFromUrl(targetFormUrl, profile.authUser);
  let lastErr = 'API Upload gagal';

  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const t0 = Date.now();
    try {
      const res = await httpRequest(DRIVE_UPLOAD_URL, {
        method: 'POST',
        headers: {
          'Content-Type': `multipart/related; boundary="${boundary}"`,
          'User-Agent': resolveUserAgent(profile),
          authorization: authHeader,
          origin: 'https://docs.google.com',
          referer: 'https://docs.google.com/',
          'x-goog-authuser': authUser,
          'x-goog-ext-525001598-jspb':
            'W1s5MDcsbnVsbCxudWxsLG51bGwsbnVsbCxudWxsLG51bGwsIk1JU0NfRklSU1RfUEFSVFlfQVBQIixudWxsLG51bGwsbnVsbCxbMl1dXQ==',
          'x-goog-upload-header-content-length': String(photo.bytes.length),
          'x-goog-upload-header-content-type': photo.mime,
          'x-goog-upload-protocol': 'multipart'
        },
        body: bodyString,
        cookieHeader,
        timeoutMs: 25000
      });
      const dur = Date.now() - t0;
      if (res.status === 200 && res.body) {
        let json = null;
        try { json = JSON.parse(res.body); } catch { json = null; }
        const driveId = json?.id ? String(json.id) : '';
        if (driveId) {
          const title = json?.title ? String(json.title) : safeName;
          const mime = json?.mimeType ? String(json.mimeType) : photo.mime;
          reports.push({
            profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
            phase: 'drive_upload_api', attempt, maxAttempts, durationMs: dur,
            statusCode: res.status, outcome: 'SUKSES', kind: 'success',
            detail: `Drive ID OK (${(photo.bytes.length / 1024).toFixed(2)} KB)`
          });
          return { driveId, safeName: title, mime };
        }
      }
      lastErr = `API Upload HTTP ${res.status}`;
      reports.push({
        profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
        phase: 'drive_upload_api', attempt, maxAttempts, durationMs: dur,
        statusCode: res.status, outcome: 'GAGAL', kind: 'drive_upload_error', detail: lastErr
      });
      if (res.status !== 0 && res.status !== 408 && res.status !== 429 && res.status < 500) {
        throw Object.assign(new Error(lastErr), { isFatal: true });
      }
    } catch (err) {
      if (err.isFatal) throw err;
      lastErr = err?.message || 'API Upload network error';
    }
    if (attempt < maxAttempts) await sleep(200);
  }
  throw new Error(lastErr);
}

async function syncStaleDraftForHeadless({ ctx, postUrl, token, fbzx, uploadedItems, photoEntryId, fillState, profile, cookieHeader }) {
  const freshTok = (ctx.baseFields.find(([k]) => k === 'token')?.[1]) || token;
  const freshFbzx = (ctx.baseFields.find(([k]) => k === 'fbzx')?.[1]) || fbzx;
  if (!freshTok || !freshFbzx) return;

  const entries = [];
  for (const [eid, valStr] of Object.entries(fillState.textEntryMap)) {
    const numId = parseInt(eid, 10);
    if (Number.isFinite(numId)) entries.push([null, null, [valStr], 0, null, null, numId]);
  }
  if (uploadedItems.length > 0 && photoEntryId) {
    const pId = parseInt(photoEntryId, 10);
    if (Number.isFinite(pId)) {
      const fileArr = uploadedItems.map((it) => [it.driveId, it.safeName, it.mime]);
      entries.push([null, null, null, 0, [fileArr], null, pId]);
    }
  }
  if (entries.length === 0) return;

  const baseDraftUrl = postUrl.replace(/\/formResponse(\?.*)?$/i, '/draftresponse');
  const ouid = ctx.ouid || profile.ouid || '';
  const draftUrl = `${baseDraftUrl}?token=${encodeURIComponent(freshTok)}${ouid ? `&ouid=${encodeURIComponent(ouid)}` : ''}`;
  const reqTs = Date.now();
  const payloadArr = [1, fillState.emailVal, entries, reqTs, [freshFbzx]];
  const body = `draft_response_action_request=${encodeURIComponent(JSON.stringify(payloadArr))}`;

  try {
    const res = await httpRequest(draftUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8',
        'User-Agent': resolveUserAgent(profile),
        Origin: 'https://docs.google.com',
        Referer: ctx.formUrl,
        'X-Client-Deadline-Ms': '20000',
        'X-Same-Domain': '1'
      },
      body,
      cookieHeader,
      timeoutMs: 20000
    });
    if (res.status >= 200 && res.status <= 299) {
      const m = res.body.match(/\b(1[6-9]\d{11})\b/);
      const serverDlut = (m && m[1]) ? m[1] : String(reqTs);
      setHeadlessField(ctx, 'dlut', serverDlut);
      setHeadlessField(ctx, 'hud', 'true');
    }
  } catch {
    // ignore
  }
}

async function shootNormalRetryLoop({
  uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
  phaseName, maxTry, breakOnCaptcha, reports, logs
}) {
  let lastFailDetail = 'unknown';
  let staleSynced = false;

  for (let attempt = 1; attempt <= maxTry; attempt++) {
    const payload = buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx);
    const t0 = Date.now();
    try {
      const res = await httpRequest(payload.postUrl, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded',
          'User-Agent': resolveUserAgent(profile),
          Origin: 'https://docs.google.com',
          Referer: headlessCtx.formUrl
        },
        body: payload.encodedBody,
        cookieHeader,
        timeoutMs: 20000
      });
      const dur = Date.now() - t0;
      const chk = verifyApiResponseDom(res.body, res.status, res.finalUrl);
      reports.push({
        profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
        phase: phaseName, attempt, maxAttempts: maxTry, durationMs: dur,
        statusCode: res.status, outcome: chk.kind === 'success' ? 'SUKSES' : 'GAGAL',
        kind: chk.kind, detail: String(chk.kind === 'success' ? (chk.matchedText || 'Submit API sukses') : chk.detail).slice(0, 120),
        finalUrl: res.finalUrl
      });

      if (chk.kind === 'success') {
        logs.push({ level: 'OK', message: `[Cloud • ${profile.name}] ✅ SUKSES #${attempt} (${dur}ms)` });
        return { handled: true, outcome: 'success', detail: chk.matchedText || 'Berhasil dicatat!' };
      }
      lastFailDetail = `${chk.kind}: ${chk.detail || `HTTP ${res.status}`}`;
      if (chk.kind === 'closed') {
        return { handled: true, outcome: 'closed', detail: chk.detail };
      }
      if (breakOnCaptcha && chk.kind === 'captcha') {
        logs.push({ level: 'WARN', message: `[Cloud • ${profile.name}] Captcha terdeteksi, stop retry.` });
        return { handled: false, outcome: 'failed', detail: lastFailDetail };
      }
      refreshHeadlessTokensFromHtml(headlessCtx, res.body);
      if (chk.staleDraft && !staleSynced) {
        staleSynced = true;
        await syncStaleDraftForHeadless({ ctx: headlessCtx, postUrl: payload.postUrl, token: payload.token, fbzx: payload.fbzx, uploadedItems, photoEntryId, fillState, profile, cookieHeader });
      }
    } catch (err) {
      lastFailDetail = err?.message || 'Network error';
    }
  }
  logs.push({ level: 'ERR', message: `[Cloud • ${profile.name}] Gagal setelah ${maxTry}x (${lastFailDetail})` });
  return { handled: false, outcome: 'failed', detail: lastFailDetail };
}

async function shootSpamBurstPhase({
  uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
  spamMax, intervalMinMs, intervalMaxMs, reports, logs
}) {
  const activeControllers = new Set();
  let terminal = null;
  let staleSynced = false;
  let lastFailDetail = 'unknown';

  const safeMinMs = Math.min(Math.max(0, Number(intervalMinMs) || 0), Math.max(0, Number(intervalMaxMs) || 0));
  const safeMaxMs = Math.max(Math.max(0, Number(intervalMinMs) || 0), Math.max(0, Number(intervalMaxMs) || 0));

  const triggerTerminal = (res) => {
    if (!terminal) {
      terminal = res;
      for (const ac of Array.from(activeControllers)) {
        try { ac.abort(); } catch { /* ignore */ }
      }
      activeControllers.clear();
    }
  };

  const pending = new Set();
  for (let attempt = 1; attempt <= spamMax; attempt++) {
    if (terminal) break;
    const nextDelayMs = attempt < spamMax
      ? (safeMaxMs > safeMinMs ? randomInt(safeMinMs, safeMaxMs) : safeMinMs)
      : 0;
    const payload = buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx);
    const ac = new AbortController();
    activeControllers.add(ac);

    const p = (async () => {
      const t0 = Date.now();
      try {
        const res = await httpRequest(payload.postUrl, {
          method: 'POST',
          headers: {
            'Content-Type': 'application/x-www-form-urlencoded',
            'User-Agent': resolveUserAgent(profile),
            Origin: 'https://docs.google.com',
            Referer: headlessCtx.formUrl
          },
          body: payload.encodedBody,
          cookieHeader,
          timeoutMs: 20000,
          externalController: ac
        });
        if (terminal) return;
        const dur = Date.now() - t0;
        const chk = verifyApiResponseDom(res.body, res.status, res.finalUrl);
        reports.push({
          profileId: profile.id, profileName: profile.name, rowNumber: row.rowIndex + 1, totalRows,
          phase: 'full_api_submit_spam', attempt, maxAttempts: spamMax, durationMs: dur,
          statusCode: res.status, outcome: chk.kind === 'success' ? 'SUKSES' : 'GAGAL',
          kind: chk.kind, detail: String(chk.kind === 'success' ? (chk.matchedText || 'Spam Submit API sukses') : chk.detail).slice(0, 120),
          finalUrl: res.finalUrl
        });

        if (chk.kind === 'success') {
          logs.push({ level: 'OK', message: `[Cloud • ${profile.name}] ✅ SPAM SUKSES #${attempt} (${dur}ms)` });
          triggerTerminal({ handled: true, outcome: 'success', detail: chk.matchedText || 'Berhasil dicatat!' });
          return;
        }
        if (chk.kind === 'closed') {
          triggerTerminal({ handled: true, outcome: 'closed', detail: chk.detail });
          return;
        }
        lastFailDetail = `${chk.kind}: ${chk.detail || `HTTP ${res.status}`}`;
        refreshHeadlessTokensFromHtml(headlessCtx, res.body);
        if (chk.staleDraft && !staleSynced) {
          staleSynced = true;
          await syncStaleDraftForHeadless({ ctx: headlessCtx, postUrl: payload.postUrl, token: payload.token, fbzx: payload.fbzx, uploadedItems, photoEntryId, fillState, profile, cookieHeader });
        }
      } catch (err) {
        if (terminal) return;
        lastFailDetail = err?.message || 'Network error';
      } finally {
        activeControllers.delete(ac);
      }
    })();

    pending.add(p);
    p.finally(() => pending.delete(p));
    if (attempt < spamMax && nextDelayMs > 0 && !terminal) {
      let rem = nextDelayMs;
      while (rem > 0 && !terminal) {
        const step = Math.min(25, rem);
        await sleep(step);
        rem -= step;
      }
    }
  }

  while (!terminal && pending.size > 0) {
    await sleep(40);
  }
  return terminal || { handled: false, outcome: 'failed', detail: lastFailDetail };
}

async function resolveShortFormUrl(initialUrl) {
  try {
    const parsed = new URL(String(initialUrl || '').trim());
    if (parsed.hostname.toLowerCase() !== 'forms.gle') {
      return initialUrl;
    }
  } catch {
    return initialUrl;
  }

  let currentUrl = initialUrl;
  for (let hop = 0; hop < 5; hop++) {
    const ac = new AbortController();
    const timer = setTimeout(() => ac.abort(), 5000);
    try {
      const res = await fetch(currentUrl, {
        method: 'GET',
        headers: { 'User-Agent': DEFAULT_DESKTOP_UA },
        redirect: 'manual',
        signal: ac.signal
      });
      if (res.status >= 300 && res.status < 400) {
        const loc = res.headers.get('location');
        if (loc) {
          currentUrl = new URL(loc, currentUrl).toString();
          if (currentUrl.includes('docs.google.com/forms/')) {
            return currentUrl;
          }
          continue;
        }
      }
      break;
    } catch {
      break;
    } finally {
      clearTimeout(timer);
    }
  }
  return currentUrl || initialUrl;
}

async function prewarmGoogleConnections() {
  const targets = [
    'https://forms.gle/robots.txt',
    'https://docs.google.com/robots.txt',
    'https://clients6.google.com/robots.txt'
  ];
  await Promise.allSettled(targets.map(async (u) => {
    const ac = new AbortController();
    const timer = setTimeout(() => ac.abort(), 4000);
    try {
      await fetch(u, { method: 'HEAD', signal: ac.signal });
    } catch {
      // best-effort TLS warm-up only
    } finally {
      clearTimeout(timer);
    }
  }));
}

async function executeAssignment(formUrl, assignment, settings, reports, logs) {
  const { profile, row, totalRows } = assignment;
  const overallStart = Date.now();
  const relTag = () => `[+${Date.now() - overallStart}ms]`;
  const cookies = extractCookiesFromProfile(profile);
  if (!cookies.hasAuthCookies) {
    return {
      profileId: profile.id, profileName: profile.name, rowId: row.id, rowIndex: row.rowIndex,
      outcome: 'failed', detail: 'Cookie SAPISID kosong.', durationMs: 0
    };
  }
  const cookieHeader = cookies.fullCookieHeader;

  try {
    const hasPhoto = Boolean(row.fotoKendaraan && row.fotoKendaraan.trim());

    // Start GET form and Drive photo upload in parallel to save ~1.2-2s per profile
    const parsePromise = fetchAndParseFormHeadless({
      initialUrl: formUrl, profile, cookieHeader, row, totalRows, maxAttempts: 5, reports, logs
    });
    const photoUploadPromise = hasPhoto
      ? (async () => {
        const upStart = Date.now();
        const photoData = await getOrDownloadPhoto(row.fotoKendaraan, cookieHeader, settings.compressPhotoEnabled !== false);
        if (!photoData) throw new Error('Gagal download foto kendaraan dari cloud (pastikan berupa link Drive/URL, bukan path lokal).');
        const safeName = `${FAKE_NAME_BASE}_${Date.now()}_${randomInt(1000, 9999)}_1.jpg`;
        const up = await uploadSinglePhotoViaApi({
          photo: photoData, safeName, targetFormUrl: formUrl, profile, cookieHeader, row, totalRows, maxAttempts: 3, reports
        });
        return { up, sizeKb: (photoData.bytes.length / 1024).toFixed(2), durMs: Date.now() - upStart };
      })()
      : null;

    // Prevent unhandled rejection if parse finishes early with closed/already_success
    if (photoUploadPromise) photoUploadPromise.catch(() => {});

    const parsed = await parsePromise;
    if (parsed.state === 'closed') {
      return {
        profileId: profile.id, profileName: profile.name, rowId: row.id, rowIndex: row.rowIndex,
        outcome: 'closed', detail: 'Formulir ditutup/penuh.', durationMs: Date.now() - overallStart
      };
    }
    if (parsed.state === 'already_success') {
      return {
        profileId: profile.id, profileName: profile.name, rowId: row.id, rowIndex: row.rowIndex,
        outcome: 'success', detail: 'Halaman sudah tercatat sukses.', durationMs: Date.now() - overallStart
      };
    }

    const { headlessCtx, fillState, photoEntryId } = parsed;
    let uploadedItems = [];
    if (hasPhoto) {
      if (!photoEntryId) throw new Error('Entry ID foto tidak ditemukan di form.');
      const { up, sizeKb, durMs } = await photoUploadPromise;
      uploadedItems = [up];
      logs.push({ level: 'OK', message: `${relTag()} [Cloud • ${profile.name}] Foto terupload API (${sizeKb} KB, ${durMs}ms)` });
    }

    let result;
    if (settings.spamMode) {
      const spamRes = await shootSpamBurstPhase({
        uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
        spamMax: Math.max(1, Number(settings.spamMaxShots) || 20),
        intervalMinMs: Number(settings.spamIntervalMinMs) || 100,
        intervalMaxMs: Number(settings.spamIntervalMaxMs) || 300,
        reports, logs
      });
      if (spamRes.handled) {
        result = spamRes;
      } else {
        result = await shootNormalRetryLoop({
          uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
          phaseName: 'full_api_submit_normal_fallback',
          maxTry: Math.max(1, Number(settings.spamNormalRetryMax) || 50),
          breakOnCaptcha: false, reports, logs
        });
      }
    } else {
      result = await shootNormalRetryLoop({
        uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
        phaseName: 'full_api_submit_normal',
        maxTry: Math.max(1, Number(settings.apiMaxAttempts) || 20),
        breakOnCaptcha: true, reports, logs
      });
    }

    return {
      profileId: profile.id, profileName: profile.name, rowId: row.id, rowIndex: row.rowIndex,
      outcome: result.outcome || 'failed', detail: String(result.detail || '').slice(0, 120),
      durationMs: Date.now() - overallStart
    };
  } catch (err) {
    return {
      profileId: profile.id, profileName: profile.name, rowId: row.id, rowIndex: row.rowIndex,
      outcome: 'failed', detail: String(err?.message || 'Error eksekusi cloud').slice(0, 120),
      durationMs: Date.now() - overallStart
    };
  }
}

function buildCompactResult(baseObj, reports, logs) {
  let trimmedReports = reports.slice(-120);
  let trimmedLogs = logs.slice(-80);
  let payload = { ...baseObj, reports: trimmedReports, logs: trimmedLogs };
  while (Buffer.byteLength(JSON.stringify(payload), 'utf8') > RESULT_MAX_BYTES && trimmedReports.length > 10) {
    trimmedReports = trimmedReports.slice(Math.floor(trimmedReports.length / 2));
    payload = { ...baseObj, reports: trimmedReports, logs: trimmedLogs };
  }
  while (Buffer.byteLength(JSON.stringify(payload), 'utf8') > RESULT_MAX_BYTES && trimmedLogs.length > 10) {
    trimmedLogs = trimmedLogs.slice(Math.floor(trimmedLogs.length / 2));
    payload = { ...baseObj, reports: trimmedReports, logs: trimmedLogs };
  }
  return payload;
}

function normalizeRelayOrigin(baseUrl) {
  const raw = String(baseUrl || '').trim();
  if (!raw) return '';
  try {
    const u = new URL(raw);
    return u.origin;
  } catch {
    return raw.replace(/\/+$/, '');
  }
}

function buildRelayWsUrl(baseUrl, sessionId) {
  const origin = normalizeRelayOrigin(baseUrl);
  const wsBase = origin.replace(/^https:\/\//i, 'wss://').replace(/^http:\/\//i, 'ws://');
  return `${wsBase}/ws?sessionId=${encodeURIComponent(sessionId)}&role=runner`;
}

async function postRelayJson(baseUrl, pathName, payload) {
  const origin = normalizeRelayOrigin(baseUrl);
  const url = `${origin}${pathName}?sessionId=${encodeURIComponent(SESSION_ID)}`;
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${RELAY_SECRET}`,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify(payload)
  });
  return res.ok;
}

async function deleteRelaySessionData(baseUrl) {
  const origin = normalizeRelayOrigin(baseUrl);
  if (!origin || !RELAY_SECRET) return false;
  const url = `${origin}/session/data?sessionId=${encodeURIComponent(SESSION_ID)}`;
  const res = await fetch(url, {
    method: 'DELETE',
    headers: { Authorization: `Bearer ${RELAY_SECRET}` }
  });
  return res.ok;
}

async function fetchRelaySession(baseUrl) {
  const origin = normalizeRelayOrigin(baseUrl);
  if (!origin || !RELAY_SECRET) return { found: false, data: null };
  const url = `${origin}/session?sessionId=${encodeURIComponent(SESSION_ID)}`;
  for (let i = 1; i <= 8; i++) {
    try {
      const res = await fetch(url, {
        headers: { Authorization: `Bearer ${RELAY_SECRET}` }
      });
      if (res.ok) {
        const json = await res.json().catch(() => null);
        if (json && json.found && json.data && json.data.sessionId === SESSION_ID && !json.data.cleared) {
          await deleteRelaySessionData(origin).catch(() => {});
          return { found: true, data: json.data };
        }
      } else if (res.status === 404 && i >= 3) {
        return { found: false, data: null, status: 404 };
      } else if (res.status === 401) {
        throw new Error('RELAY_SECRET di GitHub Actions tidak cocok dengan Cloudflare Worker (HTTP 401).');
      }
    } catch (err) {
      if (String(err?.message || '').includes('HTTP 401')) throw err;
    }
    await sleep(500);
  }
  return { found: false, data: null };
}

async function runWithRelay({ relayUrl, assignments, settings, prewarmPromise }) {
  return new Promise((resolve) => {
    const deadline = Date.now() + MAX_MINUTES * 60 * 1000;
    const relayOrigin = normalizeRelayOrigin(relayUrl);
    let relayHost = relayOrigin;
    try { relayHost = new URL(relayOrigin).host; } catch { /* ignore */ }
    let settled = false;
    let activeWs = null;
    let pingTimer = null;
    let reconnectTimer = null;
    let timeoutTimer = null;
    let wsFailures = 0;
    let longPollStarted = false;
    let lastUnexpectedLog = '';

    const cleanupTimers = () => {
      if (pingTimer) { clearInterval(pingTimer); pingTimer = null; }
      if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
      if (timeoutTimer) { clearTimeout(timeoutTimer); timeoutTimer = null; }
    };

    const finish = (outcome) => {
      if (settled) return;
      settled = true;
      cleanupTimers();
      resolve({ ...outcome, ws: activeWs });
    };

    const sendWsJson = (obj) => {
      if (activeWs && activeWs.readyState === 1) {
        try {
          activeWs.send(JSON.stringify(obj));
          return true;
        } catch {
          return false;
        }
      }
      return false;
    };

    const publishStandby = () => {
      prewarmPromise.then((prewarmedPhotos) => {
        if (settled) return;
        const st = {
          type: 'STATUS',
          sessionId: SESSION_ID,
          state: 'STANDBY',
          runId: RUN_ID,
          profileCount: assignments.length,
          prewarmedPhotos,
          maxMinutes: MAX_MINUTES,
          relayActive: true,
          updatedAt: Date.now()
        };
        if (!sendWsJson(st)) {
          postRelayJson(relayOrigin, '/status', st).catch(() => {});
        }
        safeLog('OK', `STANDBY REAL-TIME aktif (${assignments.length} profile, ${prewarmedPhotos} foto pre-warmed).`);
      }).catch(() => {});
    };

    const handleCommand = (msg) => {
      if (!msg || msg.sessionId !== SESSION_ID) return;
      if (msg.action === 'STOP') {
        finish({ cmd: { action: 'STOP' }, timedOut: false, sendWsJson });
      } else if (msg.action === 'FIRE' && msg.url && String(msg.url).trim()) {
        finish({ cmd: msg, timedOut: false, sendWsJson });
      }
    };

    const startLongPollFallback = async () => {
      if (longPollStarted || settled) return;
      longPollStarted = true;
      safeLog('INFO', `Mengaktifkan fallback HTTP long-poll ke ${relayHost}/command ...`);
      publishStandby();
      while (!settled && Date.now() < deadline) {
        try {
          const url = `${relayOrigin}/command?sessionId=${encodeURIComponent(SESSION_ID)}&waitMs=20000`;
          const res = await fetch(url, {
            headers: { Authorization: `Bearer ${RELAY_SECRET}` }
          });
          if (res.status === 404) {
            safeLog('WARN', 'Endpoint /command belum ada di Worker. Update cloudflare-relay/worker.js lalu jalankan ulang Deploy Cloudflare Relay.');
            return;
          }
          if (!res.ok) {
            const errText = (await res.text().catch(() => '')).slice(0, 180);
            safeLog('WARN', `HTTP long-poll relay gagal (HTTP ${res.status}): ${errText}`);
            await sleep(2500);
            continue;
          }
          const json = await res.json().catch(() => null);
          if (json && json.ready && json.data) {
            handleCommand(json.data);
            return;
          }
        } catch (err) {
          if (settled) return;
          safeLog('WARN', `HTTP long-poll relay error sementara: ${err?.message || 'error'}`);
          await sleep(2000);
        }
      }
      if (!settled && Date.now() >= deadline) {
        finish({ cmd: null, timedOut: true, sendWsJson });
      }
    };

    const connect = () => {
      reconnectTimer = null;
      if (settled) return;
      if (Date.now() >= deadline) {
        finish({ cmd: null, timedOut: true, sendWsJson });
        return;
      }
      const wsUrl = buildRelayWsUrl(relayOrigin, SESSION_ID);
      const ws = new WebSocketClient(wsUrl, {
        headers: { Authorization: `Bearer ${RELAY_SECRET}` },
        perMessageDeflate: false
      });
      activeWs = ws;

      ws.on('open', () => {
        wsFailures = 0;
        lastUnexpectedLog = '';
        safeLog('OK', `Terhubung ke Real-Time Relay (${relayHost}, WebSocket aktif, jeda instan).`);
        if (pingTimer) clearInterval(pingTimer);
        pingTimer = setInterval(() => {
          sendWsJson({ type: 'PING', ts: Date.now() });
        }, 20000);
        publishStandby();
      });

      ws.on('message', (raw) => {
        try {
          const msg = JSON.parse(String(raw || ''));
          if (!msg || msg.type !== 'COMMAND') return;
          handleCommand(msg);
        } catch {
          // ignore malformed message
        }
      });

      ws.on('unexpected-response', (_req, res) => {
        wsFailures++;
        const chunks = [];
        res.on('data', (c) => {
          if (chunks.length < 4) chunks.push(c);
        });
        res.on('end', () => {
          const bodySnippet = Buffer.concat(chunks).toString('utf8').replace(/\s+/g, ' ').trim().slice(0, 220);
          const logLine = `WebSocket relay ditolak (HTTP ${res.statusCode} dari ${relayHost})${bodySnippet ? `: ${bodySnippet}` : ''}`;
          if (logLine !== lastUnexpectedLog || wsFailures === 1 || wsFailures % 5 === 0) {
            lastUnexpectedLog = logLine;
            safeLog('WARN', logLine);
          }
          if (wsFailures >= 2 && !longPollStarted) {
            startLongPollFallback().catch(() => {});
          }
          if (!settled) {
            if (reconnectTimer) clearTimeout(reconnectTimer);
            const backoffMs = Math.min(15000, 1200 * Math.pow(2, Math.min(wsFailures - 1, 4)));
            reconnectTimer = setTimeout(connect, backoffMs);
          }
        });
      });

      ws.on('error', (err) => {
        if (wsFailures === 0) {
          safeLog('WARN', `WebSocket relay error sementara (${relayHost}): ${err?.message || 'error'}`);
        }
      });

      ws.on('close', () => {
        if (pingTimer) { clearInterval(pingTimer); pingTimer = null; }
        if (!settled && !reconnectTimer) {
          wsFailures++;
          if (wsFailures >= 2 && !longPollStarted) {
            startLongPollFallback().catch(() => {});
          }
          const backoffMs = Math.min(15000, 1200 * Math.pow(2, Math.min(wsFailures - 1, 4)));
          reconnectTimer = setTimeout(connect, backoffMs);
        }
      });
    };

    timeoutTimer = setTimeout(() => {
      finish({ cmd: null, timedOut: true, sendWsJson });
    }, Math.max(1000, deadline - Date.now()));

    connect();
  });
}

async function main() {
  if (!TOKEN || !REPO || !SESSION_ID) {
    safeLog('ERR', 'Variabel lingkungan GITHUB_TOKEN, GITHUB_REPOSITORY, atau SESSION_ID tidak lengkap.');
    process.exit(1);
  }

  const repoSec = await inspectRepoSecurity();
  safeLog(
    'OK',
    repoSec.isPublic
      ? `Repo PUBLIC terverifikasi aman (mode RELAY-ONLY tanpa file sensitif di GitHub). Batas ${MAX_MINUTES} menit.`
      : `Repo terverifikasi PRIVATE. Session ID siap (batas ${MAX_MINUTES} menit).`
  );

  // 1. Prefer ephemeral session from Cloudflare Relay (zero cookies/CSV committed to GitHub!)
  let session = null;
  if (ENV_RELAY_URL && RELAY_SECRET) {
    safeLog('INFO', 'Mengambil data sesi langsung dari Real-Time Relay...');
    const relaySess = await fetchRelaySession(ENV_RELAY_URL);
    if (relaySess.found && relaySess.data) {
      session = relaySess.data;
      safeLog('OK', 'Data sesi diterima dari Relay (langsung dihapus dari storage Relay & disimpan di RAM).');
    }
  }

  // 2. Fallback to legacy runner/session.json ONLY for Private repos (never for Public!)
  if (!session && !isPublicRepo) {
    for (let i = 1; i <= 10; i++) {
      const res = await getJsonFile(SESSION_PATH);
      if (!res.notFound && res.data && res.data.sessionId === SESSION_ID && !res.data.cleared) {
        session = res.data;
        sessionLoadedFromGitHub = true;
        break;
      }
      await sleep(1000);
    }
  }

  if (!session || !Array.isArray(session.assignments) || session.assignments.length === 0) {
    const errMsg = isPublicRepo
      ? 'Data sesi tidak ditemukan di Real-Time Relay (pastikan Worker Cloudflare sudah diperbarui & aplikasi terbaru).'
      : 'Data sesi aktif tidak ditemukan atau sudah dibersihkan.';
    safeLog('ERR', errMsg);
    if (ENV_RELAY_URL && RELAY_SECRET) {
      await postRelayJson(ENV_RELAY_URL, '/status', {
        type: 'STATUS',
        sessionId: SESSION_ID,
        state: 'ERROR',
        runId: RUN_ID,
        detail: errMsg.slice(0, 120),
        updatedAt: Date.now()
      }).catch(() => {});
    }
    await writeStatus('ERROR', { detail: 'Session tidak valid atau kosong' });
    await wipeSessionFile();
    process.exit(1);
  }

  const assignments = session.assignments;
  const settings = session.settings || {};
  const relayUrl = String(ENV_RELAY_URL || session.relayUrl || '').trim().replace(/\/+$/, '');
  activeRelayUrl = relayUrl;
  const useRelay = Boolean(relayUrl && RELAY_SECRET && WebSocketClient);

  safeLog('INFO', `Memulai pre-warm foto untuk ${assignments.length} profile...`);
  const prewarmPromise = (async () => {
    let prewarmedPhotos = 0;
    await Promise.all(assignments.map(async (a) => {
      try {
        const src = a?.row?.fotoKendaraan;
        if (!src || !String(src).trim()) return;
        const ck = extractCookiesFromProfile(a.profile).fullCookieHeader;
        const p = await getOrDownloadPhoto(src, ck, settings.compressPhotoEnabled !== false);
        if (p) prewarmedPhotos++;
      } catch {
        // ignore pre-warm errors; execution will retry
      }
    }));
    await prewarmGoogleConnections();
    return prewarmedPhotos;
  })();

  let fireCmd = null;
  let relayWs = null;
  let sendWsJsonFn = null;

  if (useRelay) {
    safeLog('INFO', 'Mode REAL-TIME RELAY aktif (WebSocket). Membuka koneksi ke relay...');
    const relayOutcome = await runWithRelay({ relayUrl, assignments, settings, prewarmPromise });
    relayWs = relayOutcome.ws;
    sendWsJsonFn = relayOutcome.sendWsJson;

    if (relayOutcome.timedOut) {
      safeLog('WARN', `Timeout ${MAX_MINUTES} menit tercapai. Runner berhenti otomatis.`);
      await postRelayJson(relayUrl, '/status', { type: 'STATUS', sessionId: SESSION_ID, state: 'TIMEOUT', runId: RUN_ID, updatedAt: Date.now() }).catch(() => {});
      await wipeSessionFile();
      try { relayWs?.close(1000, 'timeout'); } catch { /* ignore */ }
      return;
    }
    if (relayOutcome.cmd?.action === 'STOP') {
      safeLog('WARN', 'Perintah STOP diterima via relay. Menghentikan runner untuk hemat kuota.');
      await postRelayJson(relayUrl, '/status', { type: 'STATUS', sessionId: SESSION_ID, state: 'STOPPED', runId: RUN_ID, updatedAt: Date.now() }).catch(() => {});
      await wipeSessionFile();
      try { relayWs?.close(1000, 'stopped'); } catch { /* ignore */ }
      return;
    }
    fireCmd = relayOutcome.cmd;
  } else {
    const prewarmedPhotos = await prewarmPromise;
    await writeStatus('STANDBY', {
      profileCount: assignments.length,
      prewarmedPhotos,
      maxMinutes: MAX_MINUTES
    });
    safeLog('OK', `STANDBY aktif (${assignments.length} profile, ${prewarmedPhotos} foto pre-warmed). Menunggu perintah FIRE...`);

    const deadline = Date.now() + MAX_MINUTES * 60 * 1000;
    let lastEtag = '';

    while (Date.now() < deadline) {
      try {
        const res = await getJsonFile(COMMAND_PATH, lastEtag);
        if (!res.notModified && !res.notFound) {
          lastEtag = res.etag || lastEtag;
          const cmd = res.data;
          if (cmd && cmd.sessionId === SESSION_ID) {
            if (cmd.action === 'STOP') {
              safeLog('WARN', 'Perintah STOP diterima. Menghentikan runner untuk menghemat kuota.');
              await writeStatus('STOPPED');
              await wipeSessionFile();
              return;
            }
            if (cmd.action === 'FIRE' && cmd.url && String(cmd.url).trim()) {
              fireCmd = cmd;
              break;
            }
          }
        }
      } catch (err) {
        safeLog('WARN', `Poll command sementara gagal: ${err.message}`);
      }
      await sleep(POLL_INTERVAL_MS);
    }

    if (!fireCmd) {
      safeLog('WARN', `Timeout ${MAX_MINUTES} menit tercapai. Runner berhenti otomatis.`);
      await writeStatus('TIMEOUT');
      await wipeSessionFile();
      return;
    }
  }

  // Wait briefly for pre-warmed photos to finish if FIRE arrived immediately
  await prewarmPromise.catch(() => 0);

  const formUrl = String(fireCmd.url).trim();
  safeLog('INFO', `Perintah FIRE diterima! Mengeksekusi ${assignments.length} profile serentak...`);
  if (useRelay) {
    const firingMsg = { type: 'STATUS', sessionId: SESSION_ID, state: 'FIRING', runId: RUN_ID, updatedAt: Date.now() };
    if (!sendWsJsonFn || !sendWsJsonFn(firingMsg)) {
      postRelayJson(relayUrl, '/status', firingMsg).catch(() => {});
    }
  } else {
    await writeStatus('FIRING');
  }

  const tStart = Date.now();
  const reports = [];
  const logs = [];
  const effectiveFormUrl = await resolveShortFormUrl(formUrl);
  if (effectiveFormUrl !== formUrl) {
    logs.push({ level: 'INFO', message: `[+${Date.now() - tStart}ms] [Cloud] Shortlink di-resolve 1x untuk ${assignments.length} profile` });
  }
  const results = await Promise.all(
    assignments.map((a) => executeAssignment(effectiveFormUrl, a, settings, reports, logs))
  );
  const okCount = results.filter((r) => r.outcome === 'success').length;
  const totalDurationMs = Date.now() - tStart;

  const resultPayload = buildCompactResult({
    type: 'RESULT',
    sessionId: SESSION_ID,
    completedAt: Date.now(),
    formUrl,
    source: String(fireCmd.source || 'WA'),
    okCount,
    totalCount: results.length,
    durationMs: totalDurationMs,
    results
  }, reports, logs);

  let deliveredViaRelay = false;
  if (useRelay) {
    for (let attempt = 1; attempt <= 3; attempt++) {
      try {
        deliveredViaRelay = await postRelayJson(relayUrl, '/result', resultPayload);
        if (deliveredViaRelay) break;
      } catch {
        deliveredViaRelay = false;
      }
      if (attempt < 3) await sleep(400 * attempt);
    }
    if (!deliveredViaRelay && sendWsJsonFn) {
      deliveredViaRelay = sendWsJsonFn(resultPayload);
    }
  }

  if (!deliveredViaRelay && !isPublicRepo) {
    await putJsonFile(RESULT_PATH, resultPayload, `chore: runner result ${okCount}/${results.length}`);
    await writeStatus('DONE', { okCount, totalCount: results.length, durationMs: totalDurationMs });
  } else if (deliveredViaRelay) {
    const doneMsg = { type: 'STATUS', sessionId: SESSION_ID, state: 'DONE', runId: RUN_ID, okCount, totalCount: results.length, durationMs: totalDurationMs, updatedAt: Date.now() };
    if (!sendWsJsonFn || !sendWsJsonFn(doneMsg)) {
      await postRelayJson(relayUrl, '/status', doneMsg).catch(() => {});
    }
  } else {
    safeLog('ERR', 'Gagal mengirim hasil ke Real-Time Relay pada repo PUBLIC (hasil sengaja tidak ditulis ke GitHub demi privasi).');
  }

  try { relayWs?.close(1000, 'done'); } catch { /* ignore */ }
  await wipeSessionFile();
  safeLog('OK', `Selesai (${okCount}/${results.length} sukses, ${totalDurationMs}ms, via=${deliveredViaRelay ? 'RELAY' : (isPublicRepo ? 'RELAY_FAILED' : 'GITHUB')}). Runner keluar untuk hemat kuota.`);
}

main()
  .catch(async (err) => {
    safeLog('ERR', `Fatal runner error: ${err?.message || 'unknown'}`);
    if (activeRelayUrl && RELAY_SECRET) {
      await postRelayJson(activeRelayUrl, '/status', {
        type: 'STATUS',
        sessionId: SESSION_ID,
        state: 'ERROR',
        runId: RUN_ID,
        detail: String(err?.message || 'Fatal error').slice(0, 120),
        updatedAt: Date.now()
      }).catch(() => {});
    }
    await writeStatus('ERROR', { detail: String(err?.message || 'Fatal error').slice(0, 120) });
    await wipeSessionFile();
    process.exit(1);
  })
  .finally(async () => {
    await wipeSessionFile();
  });
