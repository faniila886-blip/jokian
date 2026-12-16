'use strict';

const cheerio = require('cheerio');
const { resolveUserAgent } = require('./store');
const {
  extractCookiesFromProfile,
  buildSapisidAuthHeader,
  extractOuidFromHtml,
  extractAuthUserFromUrl
} = require('./googleAuth');

const CLOSED_OR_FULL_REGEX =
  /no\s+longer\s+accepting\s+responses|tidak\s+lagi\s+menerima\s+(tanggapan|respons|jawaban)|try\s+contacting\s+the\s+owner|coba\s+hubungi\s+pemilik\s+formulir|(pendaftaran|formulir|form)\s+(sudah|telah)?\s*(ditutup|penuh)|(kuota|kapasitas)\s+(sudah|telah)?\s*penuh|registration\s+is\s+(closed|full)|form\s+is\s+(closed|full)/i;

const SUCCESS_REGEX =
  /(respons|jawaban)\s+anda\s+telah\s+(dicatat|direkam)|your\s+response\s+has\s+been\s+recorded/i;

const DRIVE_UPLOAD_URL =
  'https://clients6.google.com/upload/drive/v2internal/files?openDrive=false&reason=907&syncType=0&errorRecovery=false&OriginatorHint=MISC_FIRST_PARTY_APP&uploadType=multipart&supportsTeamDrives=true&fields=id,title,mimeType&pinned=false&key=AIzaSyAw-cTyp9Xotzvu3vNDWhDU3E9NConkKxQ';

const FAKE_NAME_BASE = 'trukjagoanku';

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function randomInt(min, max) {
  return Math.floor(Math.random() * (max - min + 1)) + min;
}

function isGoogleHost(urlStr) {
  try {
    const h = new URL(urlStr).hostname.toLowerCase();
    return h === 'google.com' || h.endsWith('.google.com') || h.endsWith('.googleusercontent.com');
  } catch {
    return false;
  }
}

function formatHeaders(headers) {
  const lines = [];
  if (!headers) return '';
  for (const [k, v] of headers.entries()) {
    lines.push(`${k}: ${v}`);
  }
  return lines.join('\n');
}

// Follows redirects manually so Google Cookie headers survive cross-origin forms.gle -> docs.google.com hops
async function httpRequest(initialUrl, { method = 'GET', headers = {}, body = undefined, cookieHeader = '', timeoutMs = 20000, externalController = null } = {}) {
  let currentUrl = initialUrl;
  let currentMethod = method;
  let currentBody = body;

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
      const reqHeaders = { ...headers };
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
              delete headers['Content-Type'];
              delete headers['content-type'];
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
        headers: formatHeaders(res.headers),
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
        // ignore parse failure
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
      if (eid && ![6, 8, 11].includes(qType)) {
        items.push({ title, qType, eid });
      }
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
    const $ = cheerio.load(rawHtml || '');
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
      if (k === pName) {
        pr.push([null, eid, null, 0, [fileArr]]);
      } else {
        pr.push([null, eid, [v], 0]);
      }
    }
    if (fbzx && pr.length > 0) {
      const partial = [pr, null, fbzx, null, null, null, emailAddr, 1];
      params.set('partialResponse', JSON.stringify(partial));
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

class GoogleFormApiEngine {
  constructor(store, photoCompressor) {
    this.store = store;
    this.photoCompressor = photoCompressor;
  }

  recordReport(data) {
    this.store.insertReport({
      profileId: data.profile.id,
      profileName: data.profile.name,
      rowNumber: data.row.rowIndex + 1,
      totalRows: data.totalRows,
      email: data.row.email,
      nama: data.row.nama,
      nomor: data.row.nomor,
      phase: data.phase,
      attempt: data.attempt,
      maxAttempts: data.maxAttempts,
      durationMs: data.durationMs,
      requestUrl: data.requestUrl,
      finalUrl: data.finalUrl,
      statusCode: data.statusCode,
      statusText: data.statusText,
      outcome: data.isSuccess ? 'SUKSES' : 'GAGAL',
      kind: data.kind,
      detail: data.detail,
      hasTok: Boolean(data.hasTok),
      hasTag: Boolean(data.hasTag),
      sentKeys: (data.sentKeys || []).join(', '),
      responseHeaders: data.responseHeaders || '',
      responseBody: data.responseBody || ''
    });
  }

  async executeForProfile({ formUrl, profile, row, totalRows, settings, shouldContinue, onStatusUpdate, onLog }) {
    const overallStart = Date.now();
    const cookies = extractCookiesFromProfile(profile);
    const cookieHeader = cookies.fullCookieHeader;

    if (!cookies.hasAuthCookies) {
      const msg = 'Cookie SAPISID kosong (belum login Google di profile ini).';
      this.recordReport({
        profile, row, totalRows, phase: 'auth_check', attempt: 1, maxAttempts: 1, durationMs: 0,
        requestUrl: formUrl, finalUrl: formUrl, statusCode: 0, statusText: '',
        isSuccess: false, kind: 'missing_cookie', detail: msg
      });
      return { profile, row, outcome: 'failed', detail: msg, durationMs: Date.now() - overallStart };
    }

    try {
      onStatusUpdate('GET FORM', 'Mengambil struktur form...');
      onLog('INFO', `[${profile.name}] 🌐 Mengambil struktur form baris ${row.rowIndex + 1}/${totalRows}...`);

      const parsed = await this.fetchAndParseFormHeadless({
        initialUrl: formUrl, profile, cookieHeader, row, totalRows, maxAttempts: 5, shouldContinue, onLog
      });

      if (!shouldContinue()) {
        return { profile, row, outcome: 'stopped', detail: 'Dihentikan oleh user.', durationMs: Date.now() - overallStart };
      }
      if (parsed.state === 'closed') {
        return { profile, row, outcome: 'closed', detail: 'Formulir ditutup/penuh.', durationMs: Date.now() - overallStart };
      }
      if (parsed.state === 'already_success') {
        return { profile, row, outcome: 'success', detail: 'Halaman sudah tercatat sukses.', durationMs: Date.now() - overallStart };
      }

      const { headlessCtx, fillState, finalUrl: resolvedFormUrl, photoEntryId } = parsed;
      let uploadedItems = [];

      if (row.fotoKendaraan && row.fotoKendaraan.trim()) {
        if (!photoEntryId) {
          throw new Error('Entry ID foto tidak ditemukan di form.');
        }
        onStatusUpdate('UPLOAD FOTO', 'Download & upload Drive API...');
        const photoData = await this.photoCompressor.getOrDownload(
          row.fotoKendaraan,
          cookieHeader,
          settings.compressPhotoEnabled,
          (m) => onLog('INFO', `[${profile.name}] ${m}`)
        );
        if (!photoData) {
          throw new Error(`Gagal download foto: ${row.fotoKendaraan}`);
        }

        const safeName = `${FAKE_NAME_BASE}_${Date.now()}_${randomInt(1000, 9999)}_1.jpg`;
        onLog(
          'INFO',
          `[${profile.name}] ⚡ Upload foto API (${(photoData.bytes.length / 1024).toFixed(2)} KB${photoData.fromCache ? ' [Cache]' : ''})...`
        );
        const up = await this.uploadSinglePhotoViaApi({
          photo: photoData, safeName, targetFormUrl: resolvedFormUrl,
          profile, cookieHeader, row, totalRows, maxAttempts: 3
        });
        uploadedItems = [up];
        onLog('OK', `[${profile.name}] ✅ Foto terupload API! ID: ${up.driveId.slice(0, 12)}...`);
      }

      if (!shouldContinue()) {
        return { profile, row, outcome: 'stopped', detail: 'Dihentikan oleh user.', durationMs: Date.now() - overallStart };
      }

      let result;
      if (settings.spamMode) {
        const spamRes = await this.shootSpamBurstPhase({
          uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
          spamMax: settings.spamMaxShots,
          intervalMinMs: settings.spamIntervalMinMs,
          intervalMaxMs: settings.spamIntervalMaxMs,
          shouldContinue, onStatusUpdate, onLog
        });
        if (spamRes.handled) {
          result = spamRes;
        } else if (!shouldContinue()) {
          result = { handled: true, outcome: 'stopped', detail: 'Dihentikan oleh user.' };
        } else {
          onLog(
            'WARN',
            `[${profile.name}] ⚠️ [SPAM] ${settings.spamMaxShots}x tembakan penuh masih ${spamRes.detail}, lanjut retry normal hingga ${settings.spamNormalRetryMax}x...`
          );
          result = await this.shootNormalRetryLoop({
            uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
            phaseName: 'full_api_submit_spam_retry',
            maxTry: settings.spamNormalRetryMax,
            breakOnCaptcha: false,
            shouldContinue, onStatusUpdate, onLog
          });
        }
      } else {
        result = await this.shootNormalRetryLoop({
          uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
          phaseName: 'full_api_submit',
          maxTry: settings.apiMaxAttempts,
          breakOnCaptcha: true,
          shouldContinue, onStatusUpdate, onLog
        });
      }

      return {
        profile,
        row,
        outcome: result.outcome,
        detail: result.detail,
        durationMs: Date.now() - overallStart
      };
    } catch (err) {
      const msg = err?.message || 'Error tidak diketahui';
      onLog('ERR', `[${profile.name}] ❌ ${msg}`);
      return { profile, row, outcome: 'failed', detail: msg, durationMs: Date.now() - overallStart };
    }
  }

  async gmGetTextFollowUrl({ url, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog }) {
    let lastErr = 'GET Form gagal';
    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      if (!shouldContinue()) throw new Error('Dihentikan oleh user.');
      const t0 = Date.now();
      try {
        const res = await httpRequest(url, {
          method: 'GET',
          headers: {
            'User-Agent': resolveUserAgent(profile),
            Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
          },
          cookieHeader,
          timeoutMs: 20000
        });
        const dur = Date.now() - t0;
        if (res.status >= 200 && res.status <= 399 && res.body) {
          return { ...res, html: res.body, durationMs: dur };
        }
        lastErr = `GET Form HTTP ${res.status}`;
        this.recordReport({
          profile, row, totalRows, phase: 'headless_get_form', attempt, maxAttempts, durationMs: dur,
          requestUrl: url, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
          isSuccess: false, kind: 'http_error', detail: lastErr,
          responseHeaders: res.headers, responseBody: res.body
        });
        if (res.status !== 0 && res.status !== 408 && res.status !== 429 && res.status < 500) {
          const fatal = new Error(lastErr);
          fatal.isFatal = true;
          throw fatal;
        }
      } catch (err) {
        if (err.isFatal || err.message === 'Dihentikan oleh user.') throw err;
        const dur = Date.now() - t0;
        lastErr = err?.message || 'GET Form network error';
        this.recordReport({
          profile, row, totalRows, phase: 'headless_get_form', attempt, maxAttempts, durationMs: dur,
          requestUrl: url, finalUrl: url, statusCode: 0, statusText: 'network',
          isSuccess: false, kind: 'network', detail: lastErr
        });
      }
      if (attempt < maxAttempts) {
        onLog('WARN', `[${profile.name}] ⚠️ GET Form gagal (${lastErr}), coba lagi (${attempt + 1}/${maxAttempts})...`);
        await sleep(250);
      }
    }
    throw new Error(lastErr);
  }

  async fetchAndParseFormHeadless({ initialUrl, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog }) {
    let res = await this.gmGetTextFollowUrl({
      url: initialUrl, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog
    });

    if (!res.finalUrl.includes('/forms/') && /docs\.google\.com\/forms\//i.test(res.html)) {
      const m = res.html.match(/https:\/\/docs\.google\.com\/forms\/[^\s"'<>\\]+/i);
      if (m && m[0]) {
        const followUrl = m[0].replace(/&amp;/g, '&');
        res = await this.gmGetTextFollowUrl({
          url: followUrl, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog
        });
      }
    }

    const finalUrl = res.finalUrl;
    const $ = cheerio.load(res.html);

    if (hasFormClosedElement($)) {
      this.recordReport({
        profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
        requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: false, kind: 'closed', detail: 'Formulir ditutup/penuh',
        responseHeaders: res.headers, responseBody: res.html
      });
      return { state: 'closed', finalUrl };
    }

    if (hasSuccessConfirmationElement($)) {
      this.recordReport({
        profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
        requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: true, kind: 'already_success', detail: 'Halaman sudah sukses',
        responseHeaders: res.headers, responseBody: res.html
      });
      return { state: 'already_success', finalUrl };
    }

    const formEl = $('form#mG61Hd, form[action*=formResponse], form').first();
    if (formEl.length === 0) {
      this.recordReport({
        profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
        requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: false, kind: 'no_form', detail: 'Form HTML tidak ditemukan (mungkin butuh login/captcha)',
        responseHeaders: res.headers, responseBody: res.html
      });
      throw new Error('Form HTML tidak ditemukan (butuh login/link tidak valid).');
    }

    const baseFields = [];
    formEl.find('input, textarea, select').each((_, elem) => {
      const el = $(elem);
      const tag = String(elem.tagName || elem.name || '').toLowerCase();
      const type = String(el.attr('type') || '').toLowerCase();
      const name = String(el.attr('name') || '');
      if (['button', 'submit', 'file', 'image', 'reset'].includes(type) || !name.trim()) return;
      if (type === 'radio' || type === 'checkbox') {
        if (el.is('[checked]') || elem.attribs?.checked !== undefined) {
          baseFields.push([name, String(el.attr('value') || '')]);
        }
      } else {
        const v = tag === 'textarea' ? el.text() : String(el.attr('value') || '');
        baseFields.push([name, v]);
      }
    });

    if (!baseFields.some(([k]) => k === 'fbzx')) {
      this.recordReport({
        profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
        requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: false, kind: 'missing_fbzx', detail: 'Token fbzx tidak ada di HTML',
        responseHeaders: res.headers, responseBody: res.html
      });
      throw new Error('Token fbzx tidak ditemukan di HTML form.');
    }

    const rawAction = String(formEl.attr('action') || '').trim();
    let postUrl;
    if (rawAction) {
      try {
        postUrl = new URL(rawAction, finalUrl).toString();
      } catch {
        postUrl = finalUrl.replace(/\/viewform(\?.*)?$/, '/formResponse');
      }
    } else {
      postUrl = finalUrl.replace(/\/viewform(\?.*)?$/, '/formResponse');
    }

    const ids = extractEntryIds($, res.html);
    if (!ids.namaEntryId || !ids.nomorEntryId) {
      this.recordReport({
        profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
        requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: false, kind: 'missing_entry_ids', detail: 'Entry ID NAMA/NO KENDARAAN tidak ditemukan',
        responseHeaders: res.headers, responseBody: res.html
      });
      throw new Error('Entry ID NAMA / NO KENDARAAN tidak ditemukan di form.');
    }

    const ouid = extractOuidFromHtml(res.html, profile.ouid);
    const hasTok = baseFields.some(([k]) => k === 'token');
    const hasTag = baseFields.some(([k]) => k === 'tag');

    this.recordReport({
      profile, row, totalRows, phase: 'headless_get_form', attempt: 1, maxAttempts: 1, durationMs: res.durationMs,
      requestUrl: initialUrl, finalUrl, statusCode: res.status, statusText: res.statusText,
      isSuccess: true, kind: 'success',
      detail: `Form parsed OK | emailEid=${ids.emailEntryId || 'emailAddress'} namaEid=${ids.namaEntryId} nomorEid=${ids.nomorEntryId} photoEid=${ids.photoEntryId || '-'}`,
      hasTok, hasTag, responseHeaders: res.headers, responseBody: res.html
    });
    onLog(
      'INFO',
      `[${profile.name}] Form ter-parse (${res.durationMs}ms): nama=${ids.namaEntryId}, nomor=${ids.nomorEntryId}, foto=${ids.photoEntryId || '-'}`
    );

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

  async uploadSinglePhotoViaApi({ photo, safeName, targetFormUrl, profile, cookieHeader, row, totalRows, maxAttempts }) {
    const authHeader = buildSapisidAuthHeader(profile);
    if (!authHeader) {
      throw new Error('SAPISIDHASH kosong (belum login Google).');
    }

    const boundary = `gf${Date.now().toString(36)}${randomInt(1000, 9999)}`;
    const metaJson = JSON.stringify({
      title: safeName,
      mimeType: photo.mime,
      modifiedDate: new Date().toISOString()
    });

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
            this.recordReport({
              profile, row, totalRows, phase: 'drive_upload_api', attempt, maxAttempts, durationMs: dur,
              requestUrl: DRIVE_UPLOAD_URL, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
              isSuccess: true, kind: 'success',
              detail: `Drive ID: ${driveId} | Nama: ${title} | Size: ${(photo.bytes.length / 1024).toFixed(2)} KB`,
              responseHeaders: res.headers, responseBody: res.body
            });
            return { driveId, safeName: title, mime };
          }
        }
        lastErr = `API Upload HTTP ${res.status}`;
        this.recordReport({
          profile, row, totalRows, phase: 'drive_upload_api', attempt, maxAttempts, durationMs: dur,
          requestUrl: DRIVE_UPLOAD_URL, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
          isSuccess: false, kind: 'drive_upload_error', detail: `Drive ${lastErr}`,
          responseHeaders: res.headers, responseBody: res.body
        });
        if (res.status !== 0 && res.status !== 408 && res.status !== 429 && res.status < 500) {
          const fatal = new Error(lastErr);
          fatal.isFatal = true;
          throw fatal;
        }
      } catch (err) {
        if (err.isFatal) throw err;
        const dur = Date.now() - t0;
        lastErr = err?.message || 'API Upload network error';
        this.recordReport({
          profile, row, totalRows, phase: 'drive_upload_api', attempt, maxAttempts, durationMs: dur,
          requestUrl: DRIVE_UPLOAD_URL, finalUrl: DRIVE_UPLOAD_URL, statusCode: 0, statusText: 'network',
          isSuccess: false, kind: 'network', detail: lastErr
        });
      }
      if (attempt < maxAttempts) await sleep(200);
    }
    throw new Error(lastErr);
  }

  async syncStaleDraftForHeadless({ ctx, postUrl, token, fbzx, uploadedItems, photoEntryId, fillState, profile, cookieHeader, row, totalRows, onLog }) {
    const freshTok = (ctx.baseFields.find(([k]) => k === 'token')?.[1]) || token;
    const freshFbzx = (ctx.baseFields.find(([k]) => k === 'fbzx')?.[1]) || fbzx;
    if (!freshTok || !freshFbzx) return;

    onLog('INFO', `[${profile.name}] ⚡ Draf basi terdeteksi, sinkronisasi draftresponse API...`);
    const entries = [];
    for (const [eid, valStr] of Object.entries(fillState.textEntryMap)) {
      const numId = parseInt(eid, 10);
      if (!Number.isFinite(numId)) continue;
      entries.push([null, null, [valStr], 0, null, null, numId]);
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
    const t0 = Date.now();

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
      const dur = Date.now() - t0;
      const ok = res.status >= 200 && res.status <= 299;
      let serverDlut = null;
      if (ok) {
        const m = res.body.match(/\b(1[6-9]\d{11})\b/);
        serverDlut = (m && m[1]) ? m[1] : String(reqTs);
      }
      this.recordReport({
        profile, row, totalRows, phase: 'draft_autosave_api', attempt: 1, maxAttempts: 1, durationMs: dur,
        requestUrl: draftUrl, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
        isSuccess: ok, kind: ok ? 'success' : 'draft_error',
        detail: ok ? `Draft autosave synced (dlut=${serverDlut})` : `Draft HTTP ${res.status}`,
        hasTok: true, responseHeaders: res.headers, responseBody: res.body
      });
      if (serverDlut) {
        setHeadlessField(ctx, 'dlut', serverDlut);
        setHeadlessField(ctx, 'hud', 'true');
      }
    } catch {
      // Ignore draft sync errors
    }
  }

  async shootNormalRetryLoop({
    uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
    phaseName, maxTry, breakOnCaptcha, shouldContinue, onStatusUpdate, onLog
  }) {
    let lastFailDetail = 'unknown';
    let staleSynced = false;

    for (let attempt = 1; attempt <= maxTry; attempt++) {
      if (!shouldContinue()) return { handled: true, outcome: 'stopped', detail: 'Dihentikan oleh user.' };
      const payload = buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx);
      onStatusUpdate(`SHOOT ${attempt}/${maxTry}`, 'Menembak formResponse...');
      onLog('INFO', `[${profile.name}] ⚡ Menembak Ke: (${attempt}/${maxTry})...`);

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

        this.recordReport({
          profile, row, totalRows, phase: phaseName, attempt, maxAttempts: maxTry, durationMs: dur,
          requestUrl: payload.postUrl, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
          isSuccess: chk.kind === 'success', kind: chk.kind,
          detail: chk.kind === 'success' ? (chk.matchedText || 'Submit API sukses') : chk.detail,
          hasTok: payload.hasTok, hasTag: payload.hasTag, sentKeys: payload.sentKeys,
          responseHeaders: res.headers, responseBody: res.body
        });

        if (chk.kind === 'success') {
          onLog('OK', `[${profile.name}] ✅ BOOM! Pembantaian Sukses (${dur}ms: "${chk.matchedText}")`);
          return { handled: true, outcome: 'success', detail: chk.matchedText || 'Berhasil dicatat!' };
        }
        lastFailDetail = `${chk.kind}: ${chk.detail || `HTTP ${res.status}`}`;
        if (chk.kind === 'closed') {
          return { handled: true, outcome: 'closed', detail: chk.detail };
        }
        if (breakOnCaptcha && chk.kind === 'captcha') {
          onLog('WARN', `[${profile.name}] ⚠️ Captcha terdeteksi, menghentikan tembakan.`);
          return { handled: false, outcome: 'failed', detail: lastFailDetail };
        }

        refreshHeadlessTokensFromHtml(headlessCtx, res.body);
        if (chk.staleDraft && !staleSynced) {
          staleSynced = true;
          await this.syncStaleDraftForHeadless({
            ctx: headlessCtx, postUrl: payload.postUrl, token: payload.token, fbzx: payload.fbzx,
            uploadedItems, photoEntryId, fillState, profile, cookieHeader, row, totalRows, onLog
          });
        }
        if (attempt < maxTry) {
          onLog('WARN', `[${profile.name}] ⚠️ API #${attempt} belum sukses (${lastFailDetail}, ${dur}ms), coba #${attempt + 1}/${maxTry}...`);
        }
      } catch (err) {
        const dur = Date.now() - t0;
        lastFailDetail = err?.message || 'Network error';
        this.recordReport({
          profile, row, totalRows, phase: phaseName, attempt, maxAttempts: maxTry, durationMs: dur,
          requestUrl: payload.postUrl, finalUrl: payload.postUrl, statusCode: 0, statusText: 'network',
          isSuccess: false, kind: 'network', detail: lastFailDetail,
          hasTok: payload.hasTok, hasTag: payload.hasTag, sentKeys: payload.sentKeys
        });
        if (attempt < maxTry) {
          onLog('WARN', `[${profile.name}] ⚠️ API #${attempt} error (${dur}ms), coba #${attempt + 1}/${maxTry}...`);
        }
      }
    }
    onLog('ERR', `[${profile.name}] ❌ Full API gagal setelah ${maxTry}x (${lastFailDetail})`);
    return { handled: false, outcome: 'failed', detail: lastFailDetail };
  }

  async shootSpamBurstPhase({
    uploadedItems, photoEntryId, fillState, headlessCtx, profile, cookieHeader, row, totalRows,
    spamMax, intervalMinMs, intervalMaxMs, shouldContinue, onStatusUpdate, onLog
  }) {
    const activeControllers = new Set();
    let terminal = null;
    let staleSynced = false;
    let lastFailDetail = 'unknown';

    const safeMinMs = Math.min(Math.max(0, Number(intervalMinMs) || 0), Math.max(0, Number(intervalMaxMs) || 0));
    const safeMaxMs = Math.max(Math.max(0, Number(intervalMinMs) || 0), Math.max(0, Number(intervalMaxMs) || 0));
    const intervalSummary = safeMinMs === safeMaxMs ? `${safeMinMs}ms` : `${safeMinMs}-${safeMaxMs}ms`;

    const abortAllActive = () => {
      for (const ac of Array.from(activeControllers)) {
        try { ac.abort(); } catch { /* ignore */ }
      }
      activeControllers.clear();
    };

    const triggerTerminal = (res) => {
      if (!terminal) {
        terminal = res;
        abortAllActive();
      }
    };

    const pending = new Set();

    for (let attempt = 1; attempt <= spamMax; attempt++) {
      if (terminal) break;
      if (!shouldContinue()) {
        triggerTerminal({ handled: true, outcome: 'stopped', detail: 'Dihentikan oleh user.' });
        break;
      }

      const nextDelayMs = attempt < spamMax
        ? (safeMaxMs > safeMinMs ? randomInt(safeMinMs, safeMaxMs) : safeMinMs)
        : 0;

      const payload = buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx);
      onStatusUpdate(`SPAM #${attempt}/${spamMax}`, `Ngengkel (${intervalSummary})`);
      onLog(
        'WA',
        `[${profile.name}] 🔥 [ULTI] Tembakan Ke: #${attempt}/${spamMax} (jeda ${attempt < spamMax ? `${nextDelayMs}ms` : 'akhir'} | set ${intervalSummary})...`
      );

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

          this.recordReport({
            profile, row, totalRows, phase: 'full_api_submit_spam', attempt, maxAttempts: spamMax, durationMs: dur,
            requestUrl: payload.postUrl, finalUrl: res.finalUrl, statusCode: res.status, statusText: res.statusText,
            isSuccess: chk.kind === 'success', kind: chk.kind,
            detail: chk.kind === 'success' ? (chk.matchedText || 'Spam Submit API sukses') : chk.detail,
            hasTok: payload.hasTok, hasTag: payload.hasTag, sentKeys: payload.sentKeys,
            responseHeaders: res.headers, responseBody: res.body
          });

          if (chk.kind === 'success') {
            onLog('OK', `[${profile.name}] ✅ BOOM! Pembantaian Sukses pada tembakan #${attempt} (${dur}ms: "${chk.matchedText}")`);
            triggerTerminal({ handled: true, outcome: 'success', detail: chk.matchedText || 'Berhasil dicatat!' });
            return;
          }
          if (chk.kind === 'closed') {
            onLog('ERR', `[${profile.name}] 🛑 [SPAM] Pendaftaran ditutup/penuh pada tembakan #${attempt} (${chk.detail}).`);
            triggerTerminal({ handled: true, outcome: 'closed', detail: chk.detail });
            return;
          }

          lastFailDetail = `${chk.kind}: ${chk.detail || `HTTP ${res.status}`}`;
          refreshHeadlessTokensFromHtml(headlessCtx, res.body);
          if (chk.staleDraft && !staleSynced) {
            staleSynced = true;
            await this.syncStaleDraftForHeadless({
              ctx: headlessCtx, postUrl: payload.postUrl, token: payload.token, fbzx: payload.fbzx,
              uploadedItems, photoEntryId, fillState, profile, cookieHeader, row, totalRows, onLog
            });
          }
        } catch (err) {
          if (terminal) return;
          const dur = Date.now() - t0;
          const detail = err?.message || 'Network error';
          lastFailDetail = detail;
          this.recordReport({
            profile, row, totalRows, phase: 'full_api_submit_spam', attempt, maxAttempts: spamMax, durationMs: dur,
            requestUrl: payload.postUrl, finalUrl: payload.postUrl, statusCode: 0, statusText: 'network',
            isSuccess: false, kind: 'network', detail,
            hasTok: payload.hasTok, hasTag: payload.hasTag, sentKeys: payload.sentKeys
          });
        } finally {
          activeControllers.delete(ac);
        }
      })();

      pending.add(p);
      p.finally(() => pending.delete(p));

      if (attempt < spamMax && nextDelayMs > 0 && !terminal) {
        let remaining = nextDelayMs;
        while (remaining > 0 && !terminal && shouldContinue()) {
          const step = Math.min(25, remaining);
          await sleep(step);
          remaining -= step;
        }
      }
    }

    if (!terminal && pending.size > 0) {
      onLog('INFO', `[${profile.name}] ⏳ [SPAM] ${spamMax}x tembakan dilepas, menunggu sisa respon...`);
      while (pending.size > 0 && !terminal) {
        if (!shouldContinue()) {
          triggerTerminal({ handled: true, outcome: 'stopped', detail: 'Dihentikan oleh user.' });
          break;
        }
        await sleep(50);
      }
    }

    return terminal || { handled: false, outcome: 'failed', detail: lastFailDetail };
  }
}

module.exports = {
  GoogleFormApiEngine
};
