'use strict';

const { BrowserWindow, Menu, session, dialog } = require('electron');
const { resolveUserAgent } = require('./store');
const { extractAuthUserFromUrl } = require('./googleAuth');

const DEFAULT_FORMS_URL = 'https://docs.google.com/forms/u/0/';
const GOOGLE_LOGIN_URL = 'https://accounts.google.com/';
const CHROME_SEC_CH_UA = '"Google Chrome";v="131", "Chromium";v="131", "Not_A Brand";v="24"';

const openWindows = new Map();

function configureStealthHeaders(ses, userAgent) {
  if (ses.__gformHeadersConfigured) return;
  ses.__gformHeadersConfigured = true;
  ses.setUserAgent(userAgent);
  ses.webRequest.onBeforeSendHeaders((details, callback) => {
    const reqHeaders = { ...details.requestHeaders };
    reqHeaders['User-Agent'] = userAgent;
    if (!reqHeaders['Accept-Language']) {
      reqHeaders['Accept-Language'] = 'id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7';
    }
    if (reqHeaders['sec-ch-ua'] || details.url.includes('google.com')) {
      reqHeaders['sec-ch-ua'] = CHROME_SEC_CH_UA;
      reqHeaders['sec-ch-ua-mobile'] = '?0';
      reqHeaders['sec-ch-ua-platform'] = '"Windows"';
    }
    delete reqHeaders['X-Requested-With'];
    callback({ requestHeaders: reqHeaders });
  });
}

async function readGoogleCookies(ses) {
  const all = await ses.cookies.get({});
  const map = new Map();
  for (const c of all) {
    const dom = String(c.domain || '').toLowerCase();
    if (
      dom === 'google.com' || dom.endsWith('.google.com') ||
      dom.endsWith('.googleusercontent.com') || dom.endsWith('.gstatic.com')
    ) {
      map.set(c.name, c.value);
    }
  }
  const sapisid = map.get('SAPISID') || '';
  const sapisid1p = map.get('__Secure-1PAPISID') || '';
  const sapisid3p = map.get('__Secure-3PAPISID') || '';
  const fullCookieHeader = Array.from(map.entries()).map(([k, v]) => `${k}=${v}`).join('; ');
  return {
    fullCookieHeader,
    sapisid,
    sapisid1p,
    sapisid3p,
    hasAuth: Boolean(sapisid || sapisid1p || sapisid3p)
  };
}

async function inspectDomMetadata(webContents) {
  try {
    const res = await webContents.executeJavaScript(`
      (function(){
        var email = '';
        var el = document.querySelector('[data-email]');
        if (el) email = el.getAttribute('data-email') || '';
        if (!email) {
          var aria = document.querySelector('a[aria-label*="@gmail.com"], div[aria-label*="@gmail.com"]');
          if (aria) {
            var m = (aria.getAttribute('aria-label') || '').match(/[a-zA-Z0-9._%+-]+@gmail\\.com/i);
            if (m) email = m[0];
          }
        }
        if (!email) {
          var html = document.documentElement ? document.documentElement.innerHTML : '';
          var gm = html.match(/[a-zA-Z0-9._%+-]+@gmail\\.com/i);
          if (gm) email = gm[0];
        }
        var ouid = '';
        try {
          if (window.WIZ_global_data && window.WIZ_global_data['docs-pid']) {
            ouid = String(window.WIZ_global_data['docs-pid']);
          }
        } catch(e){}
        if (!ouid) {
          var html2 = document.documentElement ? document.documentElement.innerHTML : '';
          var om = html2.match(/"(?:ouid|docs-pid|S06Grb)"\\s*:\\s*"(\\d+)"/);
          if (om) ouid = om[1];
        }
        return { email: email, ouid: ouid };
      })();
    `, true);
    return {
      email: String(res?.email || '').trim(),
      ouid: String(res?.ouid || '').trim()
    };
  } catch {
    return { email: '', ouid: '' };
  }
}

function openProfileBrowser({ profile, initialUrl, icon, onSessionSaved, onLog }) {
  const existing = openWindows.get(profile.id);
  if (existing && !existing.isDestroyed()) {
    if (existing.isMinimized()) existing.restore();
    existing.focus();
    if (initialUrl) existing.loadURL(initialUrl);
    return existing;
  }

  const ses = session.fromPartition(profile.partitionKey, { cache: true });
  const ua = resolveUserAgent(profile);
  configureStealthHeaders(ses, ua);

  const win = new BrowserWindow({
    width: 1020,
    height: 760,
    title: `Login Google — ${profile.name} (Menunggu SAPISID...)`,
    icon,
    backgroundColor: '#0B0E14',
    autoHideMenuBar: false,
    webPreferences: {
      partition: profile.partitionKey,
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true
    }
  });

  openWindows.set(profile.id, win);
  let lastSig = '';
  let detectedEmail = profile.googleEmail || '';
  let detectedOuid = profile.ouid || '';

  const captureSession = async (manual) => {
    if (win.isDestroyed()) return;
    const currentUrl = win.webContents.getURL() || DEFAULT_FORMS_URL;
    const extracted = await readGoogleCookies(ses);
    const meta = await inspectDomMetadata(win.webContents);
    if (meta.email) detectedEmail = meta.email;
    if (meta.ouid) detectedOuid = meta.ouid;
    const authUser = extractAuthUserFromUrl(currentUrl, profile.authUser);

    if (extracted.hasAuth) {
      win.setTitle(`Login Google — ${profile.name} [OK: ${detectedEmail || 'SAPISID Tersimpan'}]`);
    } else {
      win.setTitle(`Login Google — ${profile.name} [Belum Login / Menunggu SAPISID]`);
    }

    const sig = `${extracted.sapisid}|${extracted.sapisid1p}|${extracted.sapisid3p}|${detectedOuid}|${detectedEmail}|${extracted.fullCookieHeader.length}`;
    if (!manual && (!extracted.hasAuth || sig === lastSig)) return;
    lastSig = sig;

    onSessionSaved(profile.id, {
      capturedCookies: extracted.fullCookieHeader,
      googleEmail: detectedEmail,
      isLoggedIn: extracted.hasAuth || Boolean(detectedEmail),
      sapisid: extracted.sapisid,
      sapisid1p: extracted.sapisid1p,
      sapisid3p: extracted.sapisid3p,
      ouid: detectedOuid,
      authUser,
      lastLoginAt: Date.now()
    });

    if (manual) {
      dialog.showMessageBox(win, {
        type: extracted.hasAuth ? 'info' : 'warning',
        title: `Cookies ${profile.name}`,
        message: extracted.hasAuth
          ? `Cookies SAPISID berhasil disimpan untuk ${profile.name}${detectedEmail ? ` (${detectedEmail})` : ''}!`
          : 'Cookie SAPISID belum ditemukan. Selesaikan login Google lalu buka Google Forms terlebih dahulu.'
      }).catch(() => {});
    }
  };

  const menu = Menu.buildFromTemplate([
    {
      label: '◀ Back',
      click: () => { if (!win.isDestroyed() && win.webContents.canGoBack()) win.webContents.goBack(); }
    },
    {
      label: '↻ Reload',
      click: () => { if (!win.isDestroyed()) win.webContents.reload(); }
    },
    {
      label: 'Google Login',
      click: () => { if (!win.isDestroyed()) win.loadURL(GOOGLE_LOGIN_URL); }
    },
    {
      label: 'Google Forms',
      click: () => { if (!win.isDestroyed()) win.loadURL(DEFAULT_FORMS_URL); }
    },
    {
      label: '💾 Simpan Cookies',
      click: () => { captureSession(true); }
    },
    {
      label: 'Tutup',
      click: () => { if (!win.isDestroyed()) win.close(); }
    }
  ]);
  win.setMenu(menu);

  win.webContents.on('did-finish-load', () => {
    win.webContents.executeJavaScript(
      `try { Object.defineProperty(navigator, 'webdriver', { get: () => undefined }); } catch(e) {}`,
      true
    ).catch(() => {});
    captureSession(false);
  });
  win.webContents.on('did-navigate', () => captureSession(false));
  win.webContents.on('did-navigate-in-page', () => captureSession(false));

  win.webContents.setWindowOpenHandler(({ url }) => {
    if (url && /^https?:\/\//i.test(url)) {
      win.loadURL(url);
    }
    return { action: 'deny' };
  });

  const pollTimer = setInterval(() => {
    captureSession(false).catch(() => {});
  }, 1500);

  win.on('closed', () => {
    clearInterval(pollTimer);
    openWindows.delete(profile.id);
    if (onLog) onLog('INFO', `Browser login '${profile.name}' ditutup.`);
  });

  win.loadURL(initialUrl || DEFAULT_FORMS_URL);
  return win;
}

async function clearProfileSessionStorage(partitionKey) {
  if (!partitionKey) return;
  try {
    const ses = session.fromPartition(partitionKey, { cache: true });
    await ses.clearStorageData();
    await ses.clearCache();
  } catch {
    // ignore
  }
}

function closeAllProfileBrowsers() {
  for (const win of Array.from(openWindows.values())) {
    try {
      if (!win.isDestroyed()) win.close();
    } catch {
      // ignore
    }
  }
  openWindows.clear();
}

module.exports = {
  openProfileBrowser,
  readGoogleCookies,
  clearProfileSessionStorage,
  closeAllProfileBrowsers,
  configureStealthHeaders
};
