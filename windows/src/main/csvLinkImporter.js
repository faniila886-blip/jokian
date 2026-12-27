'use strict';

const cheerio = require('cheerio');
const { DEFAULT_DESKTOP_UA } = require('./store');

const MAX_CSV_BYTES = 10 * 1024 * 1024; // 10 MB safety limit
const MAX_HTML_BYTES = 4 * 1024 * 1024; // 4 MB safety limit
const MAX_REDIRECTS = 8;
const FETCH_TIMEOUT_MS = 25000;

const CSV_MIME_TYPES = new Set([
  'text/csv',
  'text/comma-separated-values',
  'application/csv',
  'application/excel',
  'application/vnd.ms-excel',
  'application/vnd.msexcel',
  'text/tab-separated-values',
  'text/plain'
]);

const ACCOUNT_MIME_TYPES = new Set([
  'application/json',
  'text/json',
  'text/plain'
]);

const SHEET_MIME = 'application/vnd.google-apps.spreadsheet';
const FOLDER_MIME = 'application/vnd.google-apps.folder';

function isGoogleHost(urlStr) {
  try {
    const h = new URL(urlStr).hostname.toLowerCase();
    return h === 'google.com' || h.endsWith('.google.com') || h.endsWith('.googleusercontent.com');
  } catch {
    return false;
  }
}

function isLoginHost(urlStr) {
  try {
    const u = new URL(urlStr);
    const h = u.hostname.toLowerCase();
    return h === 'accounts.google.com' || (h === 'drive.google.com' && u.pathname.toLowerCase().includes('servicelogin'));
  } catch {
    return false;
  }
}

function normalizeInputUrl(raw) {
  let str = String(raw || '').trim();
  if (!str) return null;
  if (/^(drive|docs|sheets)\.google\.com\//i.test(str) || /^(www\.)?(dropbox\.com|github\.com|raw\.githubusercontent\.com)\//i.test(str)) {
    str = `https://${str}`;
  }
  try {
    const parsed = new URL(str);
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return null;
    return parsed.toString();
  } catch {
    return null;
  }
}

function sanitizeFileName(rawName, fallback = 'import.csv') {
  let name = String(rawName || '')
    .replace(/[\r\n\t\x00-\x1f]/g, ' ')
    .replace(/[\\/:*?"<>|]/g, '_')
    .trim();
  if (!name || name === '.' || name === '..') name = fallback;
  if (name.length > 120) {
    const extIdx = name.lastIndexOf('.');
    const ext = extIdx > 0 && name.length - extIdx <= 8 ? name.slice(extIdx) : '';
    name = name.slice(0, 120 - ext.length).trim() + ext;
  }
  return name;
}

function ensureCsvExtension(name, isSheet) {
  const clean = sanitizeFileName(name, isSheet ? 'spreadsheet.csv' : 'import.csv');
  const low = clean.toLowerCase();
  if (low.endsWith('.csv') || low.endsWith('.tsv') || low.endsWith('.txt')) return clean;
  return `${clean}.csv`;
}

function ensureAccountExtension(name) {
  const clean = sanitizeFileName(name, 'akun.json');
  const low = clean.toLowerCase();
  if (low.endsWith('.json') || low.endsWith('.txt')) return clean;
  return `${clean}.json`;
}

function parseContentDispositionFilename(header) {
  if (!header) return null;
  const starMatch = header.match(/filename\*\s*=\s*(?:UTF-8''|utf-8'')([^;\r\n]+)/i);
  if (starMatch && starMatch[1]) {
    try {
      return decodeURIComponent(starMatch[1].trim().replace(/^"|"$/g, ''));
    } catch {
      return starMatch[1].trim().replace(/^"|"$/g, '');
    }
  }
  const quotedMatch = header.match(/filename\s*=\s*"([^"]+)"/i);
  if (quotedMatch && quotedMatch[1]) return quotedMatch[1].trim();
  const plainMatch = header.match(/filename\s*=\s*([^;\r\n]+)/i);
  if (plainMatch && plainMatch[1]) return plainMatch[1].trim().replace(/^"|"$/g, '');
  return null;
}

function extractUrlBasename(urlStr) {
  try {
    const u = new URL(urlStr);
    const segs = u.pathname.split('/').filter(Boolean);
    if (segs.length === 0) return null;
    const last = decodeURIComponent(segs[segs.length - 1]);
    if (!last || last === 'download' || last === 'uc' || last === 'export' || last === 'view' || last === 'edit') {
      return null;
    }
    return last;
  } catch {
    return null;
  }
}

function classifyUrl(rawUrl, target = 'csv') {
  const normalized = normalizeInputUrl(rawUrl);
  if (!normalized) {
    throw new Error(
      target === 'account'
        ? 'URL tidak valid. Masukkan link http:// atau https:// (folder/file Google Drive atau link .json akun langsung).'
        : 'URL tidak valid. Masukkan link http:// atau https:// (folder/file Google Drive, Google Sheets, atau link .csv langsung).'
    );
  }
  const u = new URL(normalized);
  const host = u.hostname.toLowerCase();
  const resourceKey = u.searchParams.get('resourcekey') || '';

  // Google Drive Folder
  if (host === 'drive.google.com') {
    const folderMatch = u.pathname.match(/\/(?:drive\/)?(?:(?:u\/\d+|mobile)\/)*folders\/([a-zA-Z0-9_-]{10,})/);
    if (folderMatch) {
      const folderId = folderMatch[1];
      return {
        kind: 'folder',
        folderId,
        resourceKey,
        normalizedUrl: `https://drive.google.com/drive/folders/${folderId}${resourceKey ? `?resourcekey=${encodeURIComponent(resourceKey)}` : ''}`
      };
    }
    if ((u.pathname === '/embeddedfolderview' || u.pathname === '/folderview') && u.searchParams.get('id')) {
      const folderId = u.searchParams.get('id');
      if (/^[a-zA-Z0-9_-]{10,}$/.test(folderId)) {
        return {
          kind: 'folder',
          folderId,
          resourceKey,
          normalizedUrl: `https://drive.google.com/drive/folders/${folderId}${resourceKey ? `?resourcekey=${encodeURIComponent(resourceKey)}` : ''}`
        };
      }
    }
  }

  // Google Sheets
  if (host === 'docs.google.com' || host === 'sheets.google.com') {
    const sheetMatch = u.pathname.match(/\/spreadsheets\/(?:u\/\d+\/)?d\/([a-zA-Z0-9_-]{10,})/);
    if (sheetMatch) {
      const fileId = sheetMatch[1];
      const hashGid = (u.hash || '').match(/gid=(\d+)/);
      const gid = u.searchParams.get('gid') || (hashGid && hashGid[1]) || '';
      return {
        kind: 'sheet',
        fileId,
        gid,
        resourceKey,
        normalizedUrl: normalized
      };
    }
  }

  // Google Drive single file
  if (host === 'drive.google.com' || host === 'drive.usercontent.google.com') {
    const fileMatch = u.pathname.match(/\/file\/(?:u\/\d+\/)?d\/([a-zA-Z0-9_-]{10,})/);
    if (fileMatch) {
      return { kind: 'drive_file', fileId: fileMatch[1], resourceKey, normalizedUrl: normalized };
    }
    const qId = u.searchParams.get('id');
    if (qId && /^[a-zA-Z0-9_-]{10,}$/.test(qId)) {
      return { kind: 'drive_file', fileId: qId, resourceKey, normalizedUrl: normalized };
    }
  }

  // Direct URL (with helpful Dropbox & GitHub blob normalization)
  let directUrl = normalized;
  if (host === 'dropbox.com' || host === 'www.dropbox.com') {
    u.searchParams.set('dl', '1');
    directUrl = u.toString();
  } else if (host === 'github.com') {
    const ghMatch = u.pathname.match(/^\/([^/]+)\/([^/]+)\/blob\/(.+)$/);
    if (ghMatch) {
      directUrl = `https://raw.githubusercontent.com/${ghMatch[1]}/${ghMatch[2]}/${ghMatch[3]}`;
    }
  }

  return { kind: 'direct', url: directUrl, normalizedUrl: normalized };
}

async function fetchWithGoogleCookies(startUrl, cookieHeader, maxBytes = MAX_CSV_BYTES) {
  let currentUrl = startUrl;
  for (let hop = 0; hop < MAX_REDIRECTS; hop++) {
    const ac = new AbortController();
    const timer = setTimeout(() => ac.abort(), FETCH_TIMEOUT_MS);
    try {
      const headers = {
        'User-Agent': DEFAULT_DESKTOP_UA,
        'Accept-Language': 'id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7'
      };
      if (cookieHeader && isGoogleHost(currentUrl)) {
        headers.Cookie = cookieHeader;
      }
      const res = await fetch(currentUrl, {
        method: 'GET',
        headers,
        redirect: 'manual',
        signal: ac.signal
      });
      if (res.status >= 300 && res.status < 400) {
        const loc = res.headers.get('location');
        if (!loc) {
          return {
            ok: false,
            status: res.status,
            finalUrl: currentUrl,
            contentType: '',
            contentDisposition: '',
            text: '',
            redirectedToLogin: isLoginHost(currentUrl)
          };
        }
        const nextObj = new URL(loc, currentUrl);
        if (nextObj.protocol !== 'https:' && nextObj.protocol !== 'http:') {
          throw new Error('Skema redirect URL tidak didukung.');
        }
        const nextUrl = nextObj.toString();
        if (isLoginHost(nextUrl) && !cookieHeader) {
          return {
            ok: false,
            status: res.status,
            finalUrl: nextUrl,
            contentType: 'text/html',
            contentDisposition: '',
            text: '',
            redirectedToLogin: true
          };
        }
        currentUrl = nextUrl;
        continue;
      }

      const contentType = (res.headers.get('content-type') || '').toLowerCase();
      const contentDisposition = res.headers.get('content-disposition') || '';
      const contentLen = Number(res.headers.get('content-length') || '0');
      if (contentLen > maxBytes) {
        throw new Error(`Ukuran file terlalu besar (${(contentLen / (1024 * 1024)).toFixed(1)} MB). Maksimal ${(maxBytes / (1024 * 1024)).toFixed(0)} MB.`);
      }
      const ab = await res.arrayBuffer();
      if (ab.byteLength > maxBytes) {
        throw new Error(`Ukuran file terlalu besar (>${(maxBytes / (1024 * 1024)).toFixed(0)} MB).`);
      }
      const text = Buffer.from(ab).toString('utf8');
      return {
        ok: res.ok,
        status: res.status,
        finalUrl: currentUrl,
        contentType,
        contentDisposition,
        text,
        redirectedToLogin: isLoginHost(currentUrl)
      };
    } finally {
      clearTimeout(timer);
    }
  }
  throw new Error('Terlalu banyak redirect saat mengakses URL.');
}

function looksLikeHtml(contentType, text) {
  if (contentType && (contentType.includes('text/html') || contentType.includes('application/xhtml'))) {
    return true;
  }
  const head = String(text || '').replace(/^\uFEFF/, '').trimStart().slice(0, 120).toLowerCase();
  return head.startsWith('<!doctype html') || head.startsWith('<html');
}

function isGoogleAccessBlocked(res) {
  if (!res) return false;
  if (res.redirectedToLogin || res.status === 401 || res.status === 403) return true;
  if (!looksLikeHtml(res.contentType, res.text)) return false;
  const sample = String(res.text || '').slice(0, 20000);
  const low = sample.toLowerCase();
  return (
    low.includes('accounts.google.com/servicelogin') ||
    low.includes('accounts.google.com/v3/signin') ||
    low.includes('id="identifierid"') ||
    low.includes('name="identifier"') ||
    low.includes('you need access') ||
    low.includes('anda perlu akses') ||
    low.includes('minta akses') ||
    low.includes('request access') ||
    low.includes('sign in to continue to google drive') ||
    low.includes('login untuk melanjutkan ke google drive')
  );
}

function buildCookieAttempts(cookieHeader, authMode) {
  const clean = String(cookieHeader || '').trim();
  if (authMode === 'public') return [''];
  if (authMode === 'profile') return clean ? [clean] : [''];
  // 'auto': try public first so publicly shared files don't fail due to expired/multi-account cookies
  return clean ? ['', clean] : [''];
}

function isSupportedCsvFileName(name) {
  const low = String(name || '').trim().toLowerCase();
  return low.endsWith('.csv') || low.endsWith('.tsv') || low.endsWith('.txt');
}

function isSupportedAccountFileName(name) {
  const low = String(name || '').trim().toLowerCase();
  return low.endsWith('.json') || low.endsWith('.txt');
}

function parseEmbeddedFolderHtml(html, target = 'csv') {
  const $ = cheerio.load(html);
  const rawTitle = ($('title').first().text() || '').trim();
  const folderName = rawTitle.replace(/\s*[-–|]\s*Google Drive$/i, '').trim();

  const seen = new Set();
  const items = [];
  let skippedCount = 0;

  $('.flip-entry').each((_idx, el) => {
    const entry = $(el);
    const linkEl = entry.find('a[href]').first();
    const href = (linkEl.attr('href') || '').trim();
    const entryIdAttr = (entry.attr('id') || '').trim();
    const title = (entry.find('.flip-entry-title').first().text() || linkEl.text() || '').trim();
    const modifiedText = (entry.find('.flip-entry-last-modified').first().text() || '').trim();

    if (!title) return;
    const lowHref = href.toLowerCase();
    if (lowHref.includes('/folders/') || lowHref.includes('folderview')) {
      return; // Skip subfolders
    }

    let kind = 'drive_file';
    let fileId = '';
    let resourceKey = '';
    let gid = '';

    if (lowHref.includes('/spreadsheets/d/')) {
      kind = 'sheet';
      const m = href.match(/\/spreadsheets\/(?:u\/\d+\/)?d\/([a-zA-Z0-9_-]{10,})/);
      if (m) fileId = m[1];
      const gm = href.match(/[?&#]gid=(\d+)/);
      if (gm) gid = gm[1];
    } else {
      const fm = href.match(/\/file\/(?:u\/\d+\/)?d\/([a-zA-Z0-9_-]{10,})/);
      const qm = href.match(/[?&]id=([a-zA-Z0-9_-]{10,})/);
      const em = entryIdAttr.match(/^entry-([a-zA-Z0-9_-]{10,})$/);
      fileId = (fm && fm[1]) || (qm && qm[1]) || (em && em[1]) || '';
    }

    const rkm = href.match(/[?&]resourcekey=([^&#]+)/i);
    if (rkm) {
      try { resourceKey = decodeURIComponent(rkm[1]); } catch { resourceKey = rkm[1]; }
    }

    if (!fileId || seen.has(fileId)) return;

    const supported = target === 'account'
      ? (kind === 'drive_file' && isSupportedAccountFileName(title))
      : (kind === 'sheet' || isSupportedCsvFileName(title));

    if (supported) {
      seen.add(fileId);
      items.push({
        id: fileId,
        name: target === 'account'
          ? ensureAccountExtension(title)
          : ensureCsvExtension(title, kind === 'sheet'),
        displayName: title,
        kind,
        resourceKey,
        gid,
        modifiedText,
        url: href
      });
    } else {
      skippedCount++;
    }
  });

  return { folderName, items, skippedCount, rawEntryCount: $('.flip-entry').length };
}

function parseFullFolderFallbackHtml(html, target = 'csv') {
  const $ = cheerio.load(html);
  const rawTitle = ($('title').first().text() || '').trim();
  const folderName = rawTitle.replace(/\s*[-–|]\s*Google Drive$/i, '').trim();

  // Google Drive encodes _DRIVE_ivd JSON strings with \x22, \x5b, \x5d, \x27 escapes
  const decoded = String(html || '')
    .replace(/\\x22/gi, '"')
    .replace(/\\x5b/gi, '[')
    .replace(/\\x5d/gi, ']')
    .replace(/\\x27/gi, "'")
    .replace(/\\x3d/gi, '=')
    .replace(/\\\//g, '/');

  const seen = new Set();
  const items = [];
  let skippedCount = 0;

  const entryRegex = /\["([a-zA-Z0-9_-]{15,})"\s*,\s*\["[a-zA-Z0-9_-]{10,}"\]\s*,\s*"([^"\\]{1,200})"\s*,\s*"([^"\\]{1,120})"/g;
  let m;
  while ((m = entryRegex.exec(decoded)) !== null) {
    const fileId = m[1];
    const title = m[2].trim();
    const mime = m[3].trim().toLowerCase();
    if (!title || mime === FOLDER_MIME || seen.has(fileId)) continue;

    if (target === 'account') {
      if (mime !== SHEET_MIME && (ACCOUNT_MIME_TYPES.has(mime) || isSupportedAccountFileName(title))) {
        seen.add(fileId);
        items.push({
          id: fileId,
          name: ensureAccountExtension(title),
          displayName: title,
          kind: 'drive_file',
          resourceKey: '',
          gid: '',
          modifiedText: '',
          url: `https://drive.google.com/file/d/${fileId}/view`
        });
      } else {
        skippedCount++;
      }
    } else if (mime === SHEET_MIME) {
      seen.add(fileId);
      items.push({
        id: fileId,
        name: ensureCsvExtension(title, true),
        displayName: title,
        kind: 'sheet',
        resourceKey: '',
        gid: '',
        modifiedText: '',
        url: `https://docs.google.com/spreadsheets/d/${fileId}/export?format=csv`
      });
    } else if (CSV_MIME_TYPES.has(mime) || isSupportedCsvFileName(title)) {
      seen.add(fileId);
      items.push({
        id: fileId,
        name: ensureCsvExtension(title, false),
        displayName: title,
        kind: 'drive_file',
        resourceKey: '',
        gid: '',
        modifiedText: '',
        url: `https://drive.google.com/file/d/${fileId}/view`
      });
    } else {
      skippedCount++;
    }
  }

  return { folderName, items, skippedCount };
}

function sortItemsNaturally(items) {
  return [...items].sort((a, b) =>
    a.displayName.localeCompare(b.displayName, 'id', { numeric: true, sensitivity: 'base' })
  );
}

async function inspectAccountSource(rawUrl, cookieHeader = '', authMode = 'auto') {
  return inspectCsvSource(rawUrl, cookieHeader, authMode, 'account');
}

async function inspectCsvSource(rawUrl, cookieHeader = '', authMode = 'auto', target = 'csv') {
  const info = classifyUrl(rawUrl, target);
  if (info.kind !== 'folder') {
    if (target === 'account' && info.kind === 'sheet') {
      throw new Error('Link Google Sheets tidak didukung untuk import akun. Gunakan file .json atau .txt backup akun.');
    }
    const defaultName = target === 'account'
      ? (info.kind === 'drive_file'
          ? `akun_${info.fileId.slice(0, 8)}.json`
          : ensureAccountExtension(extractUrlBasename(info.url) || 'akun_import.json'))
      : (info.kind === 'sheet'
          ? `sheet_${info.fileId.slice(0, 8)}.csv`
          : info.kind === 'drive_file'
            ? `drive_${info.fileId.slice(0, 8)}.csv`
            : ensureCsvExtension(extractUrlBasename(info.url) || 'import_link.csv', false));
    return {
      isFolder: false,
      normalizedUrl: info.normalizedUrl,
      folderName: '',
      skippedCount: 0,
      files: [{
        id: info.fileId || info.url,
        name: defaultName,
        displayName: defaultName,
        kind: info.kind,
        resourceKey: info.resourceKey || '',
        gid: info.gid || '',
        modifiedText: '',
        url: info.url || info.normalizedUrl,
        nameFromUrlFallback: true
      }]
    };
  }

  const rkQuery = info.resourceKey ? `&resourcekey=${encodeURIComponent(info.resourceKey)}` : '';
  const embeddedUrl = `https://drive.google.com/embeddedfolderview?id=${encodeURIComponent(info.folderId)}${rkQuery}`;
  const fullUrl = `https://drive.google.com/drive/folders/${encodeURIComponent(info.folderId)}${info.resourceKey ? `?resourcekey=${encodeURIComponent(info.resourceKey)}` : ''}`;

  const attempts = buildCookieAttempts(cookieHeader, authMode);
  let lastAuthBlocked = false;
  let lastNotFound = false;
  let lastError = null;
  let bestEmptyResult = null;

  for (const ck of attempts) {
    try {
      const embRes = await fetchWithGoogleCookies(embeddedUrl, ck, MAX_HTML_BYTES);
      if (embRes.status === 404) {
        lastNotFound = true;
        continue;
      }
      if (isGoogleAccessBlocked(embRes)) {
        lastAuthBlocked = true;
        continue;
      }
      if (embRes.ok && embRes.text) {
        const parsed = parseEmbeddedFolderHtml(embRes.text, target);
        if (parsed.items.length > 0) {
          return {
            isFolder: true,
            normalizedUrl: info.normalizedUrl,
            folderName: parsed.folderName || 'Folder Google Drive',
            skippedCount: parsed.skippedCount,
            files: sortItemsNaturally(parsed.items)
          };
        }
        bestEmptyResult = {
          folderName: parsed.folderName || 'Folder Google Drive',
          skippedCount: parsed.skippedCount
        };
      }

      // Secondary fallback: full Drive folder HTML
      const fullRes = await fetchWithGoogleCookies(fullUrl, ck, MAX_HTML_BYTES);
      if (fullRes.status === 404) {
        lastNotFound = true;
        continue;
      }
      if (isGoogleAccessBlocked(fullRes)) {
        lastAuthBlocked = true;
        continue;
      }
      if (fullRes.ok && fullRes.text) {
        const parsedFull = parseFullFolderFallbackHtml(fullRes.text, target);
        if (parsedFull.items.length > 0) {
          return {
            isFolder: true,
            normalizedUrl: info.normalizedUrl,
            folderName: parsedFull.folderName || bestEmptyResult?.folderName || 'Folder Google Drive',
            skippedCount: parsedFull.skippedCount,
            files: sortItemsNaturally(parsedFull.items)
          };
        }
      }
    } catch (err) {
      lastError = err;
    }
  }

  if (lastAuthBlocked && !bestEmptyResult) {
    throw new Error(
      "Folder Google Drive terkunci / butuh login. Ubah izin berbagi folder ke 'Siapa saja yang memiliki link' (Pelihat), atau pilih akun Google yang sudah login di aplikasi."
    );
  }
  if (lastNotFound && !bestEmptyResult) {
    throw new Error('Folder Google Drive tidak ditemukan (HTTP 404). Periksa kembali link folder.');
  }
  if (bestEmptyResult) {
    return {
      isFolder: true,
      normalizedUrl: info.normalizedUrl,
      folderName: bestEmptyResult.folderName,
      skippedCount: bestEmptyResult.skippedCount,
      files: []
    };
  }
  throw new Error(lastError?.message || 'Gagal membaca isi folder Google Drive.');
}

function extractDriveConfirmUrl(html, baseUrl) {
  try {
    const $ = cheerio.load(html);
    const form = $('#download-form, form[action*="download"]').first();
    if (!form.length) return null;
    const action = form.attr('action');
    if (!action) return null;
    const target = new URL(action, baseUrl);
    form.find('input[type="hidden"][name]').each((_i, el) => {
      const name = $(el).attr('name');
      const val = $(el).attr('value') || '';
      if (name) target.searchParams.set(name, val);
    });
    return target.toString();
  } catch {
    return null;
  }
}

async function downloadAccountItem(item, cookieHeader = '', authMode = 'auto') {
  return downloadCsvItem(item, cookieHeader, authMode, 'account');
}

async function downloadCsvItem(item, cookieHeader = '', authMode = 'auto', target = 'csv') {
  const rk = item.resourceKey ? `&resourcekey=${encodeURIComponent(item.resourceKey)}` : '';
  let candidateUrls = [];
  if (item.kind === 'drive_file') {
    const id = encodeURIComponent(item.id);
    candidateUrls = [
      `https://drive.usercontent.google.com/download?id=${id}&export=download&confirm=t${rk}`,
      `https://drive.google.com/uc?export=download&confirm=t&id=${id}${rk}`
    ];
  } else if (item.kind === 'sheet') {
    const id = encodeURIComponent(item.id);
    const gid = item.gid ? `&gid=${encodeURIComponent(item.gid)}` : '';
    candidateUrls = [
      `https://docs.google.com/spreadsheets/d/${id}/export?format=csv${gid}`
    ];
  } else {
    candidateUrls = [item.url];
  }

  const attempts = buildCookieAttempts(cookieHeader, authMode);
  let lastAuthBlocked = false;
  let lastStatus = 0;
  let lastError = null;
  let sawUnexpectedHtml = false;

  for (const ck of attempts) {
    for (const url of candidateUrls) {
      try {
        let res = await fetchWithGoogleCookies(url, ck, MAX_CSV_BYTES);
        lastStatus = res.status;

        // Handle Google Drive virus-scan interstitial form if shown
        if (res.ok && item.kind === 'drive_file' && looksLikeHtml(res.contentType, res.text)) {
          const confirmUrl = extractDriveConfirmUrl(res.text, res.finalUrl);
          if (confirmUrl) {
            res = await fetchWithGoogleCookies(confirmUrl, ck, MAX_CSV_BYTES);
            lastStatus = res.status;
          }
        }

        if (isGoogleAccessBlocked(res)) {
          lastAuthBlocked = true;
          continue;
        }
        if (!res.ok) continue;
        if (looksLikeHtml(res.contentType, res.text)) {
          sawUnexpectedHtml = true;
          continue;
        }
        if (!res.text || !res.text.trim()) {
          throw new Error('File kosong.');
        }

        let resolvedName = item.displayName || item.name || (target === 'account' ? 'akun.json' : 'import.csv');
        if (item.nameFromUrlFallback) {
          const cdName = parseContentDispositionFilename(res.contentDisposition);
          const urlName = extractUrlBasename(res.finalUrl);
          if (cdName) resolvedName = cdName;
          else if (urlName) resolvedName = urlName;
        }
        resolvedName = target === 'account'
          ? ensureAccountExtension(resolvedName)
          : ensureCsvExtension(resolvedName, item.kind === 'sheet');
        return {
          fileName: resolvedName,
          text: res.text.replace(/^\uFEFF/, '')
        };
      } catch (err) {
        lastError = err;
      }
    }
  }

  if (lastAuthBlocked) {
    throw new Error(
      "Butuh akses login Google. Ubah izin berbagi ke 'Siapa saja yang memiliki link' atau pilih akun Google yang sudah login."
    );
  }
  if (lastStatus === 404) {
    throw new Error('File tidak ditemukan (HTTP 404).');
  }
  if (sawUnexpectedHtml) {
    throw new Error(
      target === 'account'
        ? 'Link mengembalikan halaman web (HTML), bukan file JSON backup akun.'
        : 'Link mengembalikan halaman web (HTML), bukan file CSV mentah.'
    );
  }
  throw new Error(lastError?.message || `Gagal mengunduh file (HTTP ${lastStatus || 'ERR'}).`);
}

module.exports = {
  classifyUrl,
  inspectCsvSource,
  downloadCsvItem,
  inspectAccountSource,
  downloadAccountItem,
  normalizeInputUrl
};
