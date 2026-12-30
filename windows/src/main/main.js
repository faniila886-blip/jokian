'use strict';

const fs = require('fs');
const path = require('path');
const { pathToFileURL } = require('url');
const {
  app,
  BrowserWindow,
  Tray,
  Menu,
  ipcMain,
  dialog,
  clipboard,
  nativeImage,
  screen,
  session,
  shell
} = require('electron');

const { resolveRuntimeEnvironment, applyPortableEnvironment } = require('./portableEnv');
const { loadAppIcon, buildTrayIcon } = require('./appIcon');

const { LocalStore, DEFAULT_DESKTOP_UA, hasSapisidAuth } = require('./store');
const { AutomationCoordinator } = require('./coordinator');
const { extractCookiesFromProfile, formatCookieWithEmail } = require('./googleAuth');
const {
  buildExportFileName,
  serializeAccountsExport,
  parseAccountsImport
} = require('./accountBackup');
const { exportTwoReportFiles } = require('./reportExporter');
const {
  openProfileBrowser,
  readGoogleCookies,
  clearProfileSessionStorage,
  closeAllProfileBrowsers,
  configureStealthHeaders
} = require('./profileBrowser');

// Keep WhatsApp Web timers, WebSockets, and MutationObserver alive even when minimized to tray
app.commandLine.appendSwitch('disable-renderer-backgrounding');
app.commandLine.appendSwitch('disable-background-timer-throttling');
app.commandLine.appendSwitch('disable-backgrounding-occluded-windows');
app.commandLine.appendSwitch('disable-blink-features', 'AutomationControlled');
if (process.platform === 'linux') {
  app.commandLine.appendSwitch('enable-features', 'WaylandWindowDecorations');
  if (typeof app.setDesktopName === 'function') {
    try {
      app.setDesktopName('gform-joki.desktop');
    } catch {
      // ignore
    }
  }
}

// Resolve & isolate per-clone portable directories BEFORE single-instance lock and app ready
const runtimeEnv = resolveRuntimeEnvironment({ app });
applyPortableEnvironment(app, runtimeEnv);

function getInstanceTag() {
  return runtimeEnv.isPortable && runtimeEnv.instanceLabel
    ? ` [${runtimeEnv.instanceLabel}]`
    : '';
}

const WA_WEB_PARTITION = 'persist:wa_web_session';
const WA_WEB_URL = 'https://web.whatsapp.com/';

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
}

let store = null;
let coordinator = null;
let mainWindow = null;
let overlayWindow = null;
let tray = null;
let waWebContents = null;
let appIcon = null;
let appIconDataUrl = '';
let appIconMeta = null;
let isQuitting = false;

function broadcastState(snapshot) {
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('app:state', snapshot);
  }
  if (overlayWindow && !overlayWindow.isDestroyed()) {
    overlayWindow.webContents.send('app:state', snapshot);
  }
  updateTrayTooltip(snapshot);
}

function updateTrayTooltip(snapshot) {
  if (!tray || !snapshot) return;
  const status = snapshot.isBurstRunning
    ? 'MENEMBAK...'
    : snapshot.settings.isWatcherArmed
      ? 'PANTAU WA AKTIF'
      : 'STANDBY';
  const wa = snapshot.isWaWebConnected ? 'WA Web ON' : 'WA Web OFF';
  tray.setToolTip(`GForm Joki${getInstanceTag()} by Rich • ${status} • ${wa}`);
}

const pendingWaReportRequests = new Map();
let waReportSeq = 0;

function sendWaWebReport(payload) {
  return new Promise((resolve) => {
    if (!waWebContents || waWebContents.isDestroyed()) {
      resolve({ ok: false, sentText: false, sentFile: false, message: 'WA Web belum aktif. Buka tab WA Web terlebih dahulu.' });
      return;
    }
    const requestId = `warpt_${Date.now()}_${++waReportSeq}`;
    const timer = setTimeout(() => {
      pendingWaReportRequests.delete(requestId);
      resolve({ ok: false, sentText: false, sentFile: false, message: 'Timeout menunggu WA Web mengirim laporan (40 detik).' });
    }, 40000);
    pendingWaReportRequests.set(requestId, (res) => {
      clearTimeout(timer);
      resolve(res);
    });
    try {
      waWebContents.setBackgroundThrottling(false);
      waWebContents.send('wa-web:send-report', { ...payload, requestId });
    } catch (err) {
      clearTimeout(timer);
      pendingWaReportRequests.delete(requestId);
      resolve({ ok: false, sentText: false, sentFile: false, message: String(err?.message || 'Gagal mengirim perintah ke WA Web.') });
    }
  });
}

function triggerWaWebScan() {
  if (waWebContents && !waWebContents.isDestroyed()) {
    try {
      waWebContents.setBackgroundThrottling(false);
      waWebContents.send('wa-web:clear-and-scan');
    } catch {
      // ignore
    }
  }
}

function showMainWindow() {
  if (!mainWindow || mainWindow.isDestroyed()) {
    createMainWindow();
    return;
  }
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function createTray() {
  if (tray) return;
  try {
    const trayImg = appIcon && !appIcon.isEmpty()
      ? buildTrayIcon(appIcon, process.platform)
      : nativeImage.createEmpty();
    tray = new Tray(trayImg);
    tray.setToolTip(`GForm Joki${getInstanceTag()} by Rich (WA: 085155369470)`);
    const ctxMenu = Menu.buildFromTemplate([
      { label: `Buka Dashboard GForm Joki${getInstanceTag()}`, click: () => showMainWindow() },
      { label: 'Buka Folder Data', click: () => shell.openPath(runtimeEnv.userDataDir) },
      { label: 'Toggle Popup ImGui HUD', click: () => toggleOverlayWindow() },
      { type: 'separator' },
      { label: 'Mulai Watcher', click: () => coordinator?.startWatcher() },
      { label: 'Stop Watcher', click: () => coordinator?.stopWatcher() },
      { type: 'separator' },
      { label: 'Keluar Aplikasi', click: () => quitApplication() }
    ]);
    tray.setContextMenu(ctxMenu);
    tray.on('click', () => showMainWindow());
  } catch (err) {
    tray = null;
    coordinator?.appendLog('WARN', `System Tray tidak tersedia di desktop ini: ${err.message || err}`);
  }
}

function createMainWindow() {
  const waSes = session.fromPartition(WA_WEB_PARTITION, { cache: true });
  configureStealthHeaders(waSes, DEFAULT_DESKTOP_UA);

  mainWindow = new BrowserWindow({
    width: 1260,
    height: 820,
    minWidth: 960,
    minHeight: 640,
    title: `GForm Joki${getInstanceTag()} — by Rich (WA: 085155369470)`,
    icon: appIcon,
    backgroundColor: '#0B0E14',
    show: false,
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      webviewTag: true,
      backgroundThrottling: false
    }
  });

  mainWindow.setMenuBarVisibility(false);
  mainWindow.webContents.setBackgroundThrottling(false);

  mainWindow.webContents.on('did-attach-webview', (_event, wc) => {
    waWebContents = wc;
    wc.setBackgroundThrottling(false);
    wc.setUserAgent(DEFAULT_DESKTOP_UA);

    wc.on('dom-ready', () => {
      wc.setBackgroundThrottling(false);
      wc.executeJavaScript(`
        try {
          Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
          Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
        } catch(e) {}
      `, true).catch(() => {});
    });

    wc.on('did-start-loading', () => coordinator?.updateWaWebLoadProgress(25));
    wc.on('dom-ready', () => coordinator?.updateWaWebLoadProgress(75));
    wc.on('did-finish-load', () => coordinator?.updateWaWebLoadProgress(100));

    const interceptFormUrl = (targetUrl) => {
      const low = String(targetUrl || '').toLowerCase();
      if (low.includes('forms.gle/') || low.includes('docs.google.com/forms')) {
        coordinator?.onWaWebRawLink(targetUrl, 'Klik WA Web');
        return true;
      }
      return false;
    };

    wc.on('will-navigate', (ev, url) => {
      if (interceptFormUrl(url)) {
        ev.preventDefault();
        return;
      }
      const low = String(url || '').toLowerCase();
      if (!low.includes('whatsapp.com') && !low.includes('whatsapp.net') && !low.startsWith('about:')) {
        ev.preventDefault();
      }
    });

    wc.setWindowOpenHandler(({ url }) => {
      interceptFormUrl(url);
      return { action: 'deny' };
    });

    wc.on('destroyed', () => {
      if (waWebContents === wc) waWebContents = null;
      coordinator?.updateWaWebStatus(false, 'Ditutup');
    });
  });

  mainWindow.once('ready-to-show', () => {
    mainWindow.setTitle(`GForm Joki${getInstanceTag()} — by Rich (WA: 085155369470)`);
    mainWindow.show();
    if (coordinator) broadcastState(coordinator.getSnapshot());
  });

  mainWindow.on('page-title-updated', (ev) => {
    ev.preventDefault();
    mainWindow.setTitle(`GForm Joki${getInstanceTag()} — by Rich (WA: 085155369470)`);
  });

  mainWindow.on('minimize', (ev) => {
    if (tray && store?.getSettings().minimizeToTray) {
      ev.preventDefault();
      mainWindow.hide();
      coordinator?.appendLog('INFO', 'Dashboard diminimize ke System Tray. WA Web & Popup ImGui tetap aktif memantau.');
    }
  });

  mainWindow.on('close', (ev) => {
    if (!isQuitting && tray && store?.getSettings().minimizeToTray) {
      ev.preventDefault();
      mainWindow.hide();
      coordinator?.appendLog('INFO', 'Dashboard disembunyikan ke System Tray. Klik ikon tray atau KELUAR untuk menutup penuh.');
    } else if (!isQuitting) {
      quitApplication();
    }
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });

  mainWindow.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
}

function createOverlayWindow() {
  if (overlayWindow && !overlayWindow.isDestroyed()) {
    overlayWindow.show();
    overlayWindow.setAlwaysOnTop(true, 'screen-saver');
    coordinator?.setOverlayRunning(true);
    return overlayWindow;
  }

  const display = screen.getPrimaryDisplay();
  const wa = display.workArea;
  const width = 356;
  const height = 500;
  const x = Math.max(wa.x + 16, wa.x + wa.width - width - 24);
  const y = wa.y + 40;

  overlayWindow = new BrowserWindow({
    width,
    height,
    x,
    y,
    title: `GForm Joki${getInstanceTag()} ImGui HUD`,
    icon: appIcon && !appIcon.isEmpty() ? appIcon : undefined,
    frame: false,
    transparent: true,
    resizable: false,
    maximizable: false,
    minimizable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    hasShadow: false,
    backgroundColor: '#00000000',
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false
    }
  });

  if (appIcon && !appIcon.isEmpty() && typeof overlayWindow.setIcon === 'function') {
    try {
      overlayWindow.setIcon(appIcon);
    } catch {
      // ignore
    }
  }

  try {
    overlayWindow.setAlwaysOnTop(true, 'screen-saver');
    overlayWindow.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  } catch {
    // Some Linux Wayland compositors restrict workspace/layer pinning
  }
  overlayWindow.webContents.setBackgroundThrottling(false);

  let revealed = false;
  const revealOverlay = () => {
    if (revealed || !overlayWindow || overlayWindow.isDestroyed()) return;
    revealed = true;
    overlayWindow.showInactive();
    if (coordinator) {
      coordinator.setOverlayRunning(true);
      overlayWindow.webContents.send('app:state', coordinator.getSnapshot());
    }
  };
  overlayWindow.once('ready-to-show', revealOverlay);
  overlayWindow.webContents.once('did-finish-load', () => {
    setTimeout(revealOverlay, 80);
  });

  overlayWindow.on('closed', () => {
    overlayWindow = null;
    coordinator?.setOverlayRunning(false);
  });

  overlayWindow.loadFile(path.join(__dirname, '..', 'renderer', 'overlay.html'));
  return overlayWindow;
}

function closeOverlayWindow() {
  if (overlayWindow && !overlayWindow.isDestroyed()) {
    overlayWindow.close();
  }
  overlayWindow = null;
  coordinator?.setOverlayRunning(false);
}

function toggleOverlayWindow() {
  if (overlayWindow && !overlayWindow.isDestroyed()) {
    closeOverlayWindow();
  } else {
    createOverlayWindow();
  }
}

function quitApplication() {
  isQuitting = true;
  closeAllProfileBrowsers();
  closeOverlayWindow();
  coordinator?.dispose();
  if (tray) {
    tray.destroy();
    tray = null;
  }
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.destroy();
    mainWindow = null;
  }
  app.quit();
}

function registerIpcHandlers() {
  // Direct IPC from WA Web preload
  ipcMain.on('wa-web:status', (_ev, payload) => {
    coordinator?.updateWaWebStatus(payload?.loggedIn, payload?.detail);
  });
  ipcMain.on('wa-web:link', (_ev, payload) => {
    if (payload?.url) {
      coordinator?.onWaWebRawLink(payload.url, payload.sender || 'WA Web');
    }
  });
  ipcMain.on('wa-web:send-report-result', (_ev, payload) => {
    const reqId = payload?.requestId;
    if (reqId && pendingWaReportRequests.has(reqId)) {
      const done = pendingWaReportRequests.get(reqId);
      pendingWaReportRequests.delete(reqId);
      done({
        ok: Boolean(payload?.ok),
        sentText: Boolean(payload?.sentText),
        sentFile: Boolean(payload?.sentFile),
        message: String(payload?.message || '')
      });
    }
  });

  ipcMain.handle('app:get-state', () => coordinator.getSnapshot());
  ipcMain.handle('app:get-icon-data-url', () => appIconDataUrl);
  ipcMain.handle('app:get-wa-web-preload-url', () => {
    return pathToFileURL(path.join(__dirname, 'waWebPreload.js')).toString();
  });

  ipcMain.handle('bot:start-watcher', () => coordinator.startWatcher());
  ipcMain.handle('bot:stop-watcher', () => { coordinator.stopWatcher(); return { ok: true }; });
  ipcMain.handle('bot:fire-manual', (_ev, url, source) => { coordinator.fireManualLink(url, source || 'MANUAL'); return { ok: true }; });
  ipcMain.handle('bot:simulate-wa', (_ev, msg, sender) => { coordinator.simulateWhatsAppMessage(msg, sender); return { ok: true }; });

  ipcMain.handle('settings:update', (_ev, patch) => {
    const prev = store.getSettings();
    const next = store.updateSettings(patch || {});
    if (patch?.spamMode !== undefined && patch.spamMode !== prev.spamMode) {
      coordinator.appendLog(
        next.spamMode ? 'WA' : 'INFO',
        next.spamMode ? '🔥 Mode Ngengkel: AKTIF Siap Ratakan Lawan' : 'Mode Ngengkel: NONAKTIF Main Alus'
      );
    }
    if (patch?.waLinkSourceMode !== undefined && patch.waLinkSourceMode !== prev.waLinkSourceMode) {
      const label = next.waLinkSourceMode === 'WA_WEB' ? 'WA Web' : next.waLinkSourceMode === 'CLIPBOARD' ? 'Clipboard PC' : 'Keduanya';
      coordinator.appendLog('INFO', `Sumber tangkap link diubah ke: ${label}.`);
      if (next.waLinkSourceMode !== 'CLIPBOARD') triggerWaWebScan();
    }
    if (patch?.activeCsvDatasetId !== undefined || patch?.currentCsvIndex !== undefined) {
      const rows = store.getCsvRowsForDataset(next.activeCsvDatasetId);
      const prof = store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
      if (rows[next.currentCsvIndex]) coordinator.prewarmPhotoForRow(rows[next.currentCsvIndex], prof);
    }
    coordinator.scheduleBroadcast(true);
    return next;
  });

  // Profiles
  ipcMain.handle('profile:create', (_ev, payload) => {
    const prof = store.createProfile(payload || {});
    coordinator.appendLog('INFO', `Profile '${prof.name}' dibuat.`);
    coordinator.scheduleBroadcast(true);
    return prof;
  });

  ipcMain.handle('profile:update', (_ev, id, patch) => {
    const updated = store.updateProfile(id, patch || {});
    if (updated && (patch?.selectedCsvDatasetId !== undefined || patch?.selectedCsvRowIndex !== undefined)) {
      const dsId = updated.selectedCsvDatasetId || store.getSettings().activeCsvDatasetId || store.getCsvDatasets()[0]?.id || 0;
      const rows = dsId ? store.getCsvRowsForDataset(dsId) : [];
      const row = rows[updated.selectedCsvRowIndex];
      if (row && hasSapisidAuth(updated)) coordinator.prewarmPhotoForRow(row, updated);
    }
    coordinator.scheduleBroadcast(true);
    return updated;
  });

  ipcMain.handle('profile:delete', async (_ev, id) => {
    const removed = store.deleteProfile(id);
    if (removed) {
      await clearProfileSessionStorage(removed.partitionKey);
      coordinator.appendLog('WARN', `Profile '${removed.name}' dihapus.`);
      coordinator.scheduleBroadcast(true);
    }
    return { ok: Boolean(removed) };
  });

  ipcMain.handle('profile:open-browser', (_ev, id, url) => {
    const prof = store.getProfileById(id);
    if (!prof) return { ok: false };
    openProfileBrowser({
      profile: prof,
      initialUrl: url,
      icon: appIcon,
      onSessionSaved: (profileId, sessionPatch) => {
        const saved = store.updateProfile(profileId, sessionPatch);
        if (saved) {
          coordinator.appendLog(
            'OK',
            `Cookies Google tersimpan untuk '${saved.name}' (SAPISID=${Boolean(saved.sapisid)}, 1P=${Boolean(saved.sapisid1p)}, 3P=${Boolean(saved.sapisid3p)})`
          );
          coordinator.scheduleBroadcast(true);
        }
      },
      onLog: (lvl, msg) => coordinator.appendLog(lvl, msg)
    });
    return { ok: true };
  });

  ipcMain.handle('profile:get-cookies', async (_ev, id) => {
    const prof = store.getProfileById(id);
    if (!prof) return { ok: false, cookies: '', hasAuth: false, cookieCount: 0 };
    let raw = String(prof.capturedCookies || '').trim();
    let hasAuth = hasSapisidAuth(prof);

    if (!raw) {
      try {
        const ses = session.fromPartition(prof.partitionKey, { cache: true });
        const live = await readGoogleCookies(ses);
        if (live.fullCookieHeader) {
          raw = live.fullCookieHeader;
          hasAuth = live.hasAuth;
          store.updateProfile(id, {
            capturedCookies: live.fullCookieHeader,
            sapisid: live.sapisid,
            sapisid1p: live.sapisid1p,
            sapisid3p: live.sapisid3p,
            isLoggedIn: live.hasAuth || prof.isLoggedIn
          });
          coordinator.scheduleBroadcast(true);
        }
      } catch {
        // ignore fallback read error
      }
    }

    const extracted = extractCookiesFromProfile({ capturedCookies: raw }, '');
    const email = String(prof.googleEmail || '').trim();
    return {
      ok: true,
      cookies: raw,
      formattedText: formatCookieWithEmail(email, raw),
      email,
      hasAuth: extracted.hasAuthCookies || hasAuth,
      cookieCount: extracted.cookieCount
    };
  });

  ipcMain.handle('profile:paste-cookies', (_ev, id, rawCookies, email) => {
    const prof = store.getProfileById(id);
    if (!prof) return { ok: false, error: 'Profile tidak ditemukan.' };
    const extracted = extractCookiesFromProfile({ capturedCookies: '' }, rawCookies || '');
    if (extracted.cookieCount === 0) {
      coordinator.appendLog('WARN', `Tempel cookies '${prof.name}' gagal: format kosong atau tidak valid.`);
      return { ok: false, hasAuth: false, cookieCount: 0, error: 'Format cookies kosong atau tidak valid.' };
    }
    const cleanEmail = (email && String(email).trim())
      ? String(email).trim()
      : (extracted.detectedEmail || prof.googleEmail);
    const accountChanged =
      Boolean(prof.sapisid && extracted.sapisid && prof.sapisid !== extracted.sapisid) ||
      Boolean(prof.googleEmail && cleanEmail && prof.googleEmail.toLowerCase() !== cleanEmail.toLowerCase());
    const saved = store.updateProfile(id, {
      capturedCookies: extracted.fullCookieHeader,
      googleEmail: cleanEmail,
      isLoggedIn: extracted.hasAuthCookies || Boolean(cleanEmail),
      sapisid: extracted.sapisid,
      sapisid1p: extracted.sapisid1p,
      sapisid3p: extracted.sapisid3p,
      ouid: accountChanged ? '' : prof.ouid,
      lastLoginAt: Date.now()
    });
    const emailNote = cleanEmail ? ` • ${cleanEmail}` : '';
    coordinator.appendLog(
      extracted.hasAuthCookies ? 'OK' : 'WARN',
      extracted.hasAuthCookies
        ? `Cookies manual tersimpan untuk '${saved.name}'${emailNote} (${extracted.cookieCount} item • SAPISID=${Boolean(saved.sapisid)}, 1P=${Boolean(saved.sapisid1p)}, 3P=${Boolean(saved.sapisid3p)}).`
        : `Cookies manual disimpan untuk '${saved.name}'${emailNote} (${extracted.cookieCount} item), tetapi SAPISID belum terdeteksi.`
    );
    coordinator.scheduleBroadcast(true);
    return {
      ok: true,
      email: cleanEmail,
      hasAuth: extracted.hasAuthCookies,
      cookieCount: extracted.cookieCount
    };
  });

  ipcMain.handle('profile:clear-session', async (_ev, id) => {
    const prof = store.getProfileById(id);
    if (!prof) return { ok: false };
    await clearProfileSessionStorage(prof.partitionKey);
    store.updateProfile(id, {
      capturedCookies: '',
      sapisid: '',
      sapisid1p: '',
      sapisid3p: '',
      ouid: '',
      isLoggedIn: false
    });
    coordinator.appendLog('WARN', `Sesi & cookies '${prof.name}' direset.`);
    coordinator.scheduleBroadcast(true);
    return { ok: true };
  });

  ipcMain.handle('profiles:export', async () => {
    const profiles = store.getProfiles();
    if (!profiles || profiles.length === 0) {
      return { ok: false, error: 'Belum ada akun untuk di-export.' };
    }

    // Backfill any blank capturedCookies from live Electron session before exporting
    const exportList = [];
    for (const p of profiles) {
      let current = p;
      if (!String(p.capturedCookies || '').trim() && p.partitionKey) {
        try {
          const ses = session.fromPartition(p.partitionKey, { cache: true });
          const live = await readGoogleCookies(ses);
          if (live.fullCookieHeader) {
            current = store.updateProfile(p.id, {
              capturedCookies: live.fullCookieHeader,
              sapisid: live.sapisid,
              sapisid1p: live.sapisid1p,
              sapisid3p: live.sapisid3p,
              isLoggedIn: live.hasAuth || p.isLoggedIn
            }) || p;
          }
        } catch {
          // ignore fallback read error
        }
      }
      exportList.push(current);
    }

    const parent = (mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible()) ? mainWindow : undefined;
    const defaultName = buildExportFileName(new Date());
    const save = await dialog.showSaveDialog(parent, {
      title: 'Export Semua Akun Google (JSON)',
      defaultPath: path.join(app.getPath('downloads'), defaultName),
      filters: [{ name: 'JSON Backup Akun', extensions: ['json'] }]
    });
    if (save.canceled || !save.filePath) {
      return { ok: false, canceled: true };
    }

    try {
      const jsonText = serializeAccountsExport(exportList, process.platform);
      fs.writeFileSync(save.filePath, jsonText, 'utf8');
      coordinator.appendLog('OK', `Export ${exportList.length} akun ke '${path.basename(save.filePath)}'.`);
      coordinator.scheduleBroadcast(true);
      return { ok: true, filePath: save.filePath, fileName: path.basename(save.filePath), count: exportList.length };
    } catch (err) {
      return { ok: false, error: `Gagal menyimpan file: ${err.message}` };
    }
  });

  ipcMain.handle('profiles:inspect-import', async () => {
    const parent = (mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible()) ? mainWindow : undefined;
    const pick = await dialog.showOpenDialog(parent, {
      title: 'Pilih File Export Akun (JSON)',
      properties: ['openFile'],
      filters: [
        { name: 'JSON Backup Akun', extensions: ['json'] },
        { name: 'All Files', extensions: ['*'] }
      ]
    });
    if (pick.canceled || !pick.filePaths || pick.filePaths.length === 0) {
      return { ok: false, canceled: true };
    }
    const filePath = pick.filePaths[0];
    try {
      const rawText = fs.readFileSync(filePath, 'utf8');
      const parsed = parseAccountsImport(rawText);
      if (!parsed.ok) return { ok: false, error: parsed.error };
      return {
        ok: true,
        filePath,
        fileName: path.basename(filePath),
        platform: parsed.platform,
        totalCount: parsed.accounts.length,
        accounts: parsed.accounts.map((a) => ({
          name: a.name,
          googleEmail: a.googleEmail,
          hasAuth: a.hasAuth,
          cookieCount: a.cookieCount
        }))
      };
    } catch (err) {
      return { ok: false, error: `Gagal membaca file: ${err.message}` };
    }
  });

  ipcMain.handle('profiles:inspect-link', (_ev, url, authOption) => {
    return coordinator.inspectAccountLink(url, authOption);
  });

  ipcMain.handle('profiles:download-link-items', (ev, payload) => {
    const sender = ev.sender;
    return coordinator.downloadAccountItemsFromLink(payload || {}, (progress) => {
      if (sender && !sender.isDestroyed()) {
        sender.send('profiles:import-link-progress', progress);
      }
    });
  });

  ipcMain.handle('profiles:discard-link-preview', (_ev, previewToken) => {
    return coordinator.discardAccountImportPreview(previewToken);
  });

  ipcMain.handle('profiles:apply-import', async (_ev, payload) => {
    const filePath = payload && payload.filePath ? String(payload.filePath) : '';
    const previewToken = payload && payload.previewToken ? String(payload.previewToken) : '';
    const mode = payload && payload.mode === 'REPLACE' ? 'REPLACE' : 'MERGE';

    let parsed = null;
    let sourceLabel = '';

    if (previewToken) {
      const cached = coordinator.consumeAccountImportPreview(previewToken);
      if (!cached || !cached.ok || !Array.isArray(cached.accounts) || cached.accounts.length === 0) {
        return { ok: false, error: 'Pratinjau backup akun sudah kedaluwarsa. Silakan muat ulang link.' };
      }
      parsed = cached;
      sourceLabel = cached.sourceLabel || 'link backup';
    } else if (filePath) {
      try {
        const rawText = fs.readFileSync(filePath, 'utf8');
        parsed = parseAccountsImport(rawText);
        sourceLabel = path.basename(filePath);
      } catch (err) {
        return { ok: false, error: `Gagal membaca file: ${err.message}` };
      }
      if (!parsed.ok) return { ok: false, error: parsed.error };
    } else {
      return { ok: false, error: 'Sumber import akun tidak valid.' };
    }

    let createdCount = 0;
    let updatedCount = 0;
    let replacedCount = 0;

    if (mode === 'REPLACE') {
      const oldProfiles = [...store.getProfiles()];
      replacedCount = oldProfiles.length;
      for (const old of oldProfiles) {
        await clearProfileSessionStorage(old.partitionKey);
        store.deleteProfile(old.id);
      }
    }

    for (const acc of parsed.accounts) {
      const existing = mode === 'MERGE'
        ? store.getProfiles().find((p) => {
            if (acc.googleEmail && p.googleEmail) {
              return p.googleEmail.trim().toLowerCase() === acc.googleEmail.toLowerCase();
            }
            if (!acc.googleEmail && !p.googleEmail) {
              return p.name.trim().toLowerCase() === acc.name.toLowerCase();
            }
            return false;
          })
        : null;

      if (existing) {
        store.updateProfile(existing.id, {
          name: acc.name || existing.name,
          googleEmail: acc.googleEmail || existing.googleEmail,
          isEnabledForBurst: acc.isEnabledForBurst,
          userAgentMode: acc.userAgentMode,
          customUserAgent: acc.customUserAgent,
          capturedCookies: acc.capturedCookies || existing.capturedCookies,
          sapisid: acc.capturedCookies ? acc.sapisid : existing.sapisid,
          sapisid1p: acc.capturedCookies ? acc.sapisid1p : existing.sapisid1p,
          sapisid3p: acc.capturedCookies ? acc.sapisid3p : existing.sapisid3p,
          ouid: acc.ouid || (acc.capturedCookies && acc.sapisid !== existing.sapisid ? '' : existing.ouid),
          authUser: acc.authUser || existing.authUser,
          colorHex: acc.colorHex || existing.colorHex,
          isLoggedIn: acc.isLoggedIn || existing.isLoggedIn,
          lastLoginAt: acc.lastLoginAt || Date.now()
        });
        updatedCount++;
      } else {
        const created = store.createProfile({
          name: acc.name,
          userAgentMode: acc.userAgentMode,
          customUserAgent: acc.customUserAgent,
          colorHex: acc.colorHex
        });
        store.updateProfile(created.id, {
          googleEmail: acc.googleEmail,
          isEnabledForBurst: acc.isEnabledForBurst,
          capturedCookies: acc.capturedCookies,
          sapisid: acc.sapisid,
          sapisid1p: acc.sapisid1p,
          sapisid3p: acc.sapisid3p,
          ouid: acc.ouid,
          authUser: acc.authUser,
          isLoggedIn: acc.isLoggedIn,
          lastLoginAt: acc.lastLoginAt
        });
        createdCount++;
      }
    }

    const msg = mode === 'REPLACE'
      ? `Import selesai (ganti semua): ${createdCount} akun dimuat dari '${sourceLabel}'.`
      : `Import selesai (gabung): ${createdCount} baru, ${updatedCount} diperbarui dari '${sourceLabel}'.`;
    coordinator.appendLog('OK', msg);
    coordinator.scheduleBroadcast(true);
    return {
      ok: true,
      mode,
      createdCount,
      updatedCount,
      replacedCount,
      totalCount: parsed.accounts.length
    };
  });

  // CSV
  ipcMain.handle('csv:pick-import', async () => {
    const pick = await dialog.showOpenDialog(mainWindow || undefined, {
      title: 'Pilih File CSV (EMAIL, NAMA, NOMOR, FOTO KENDARAAN)',
      properties: ['openFile'],
      filters: [
        { name: 'CSV / Text Files', extensions: ['csv', 'txt', 'tsv'] },
        { name: 'All Files', extensions: ['*'] }
      ]
    });
    if (pick.canceled || !pick.filePaths || pick.filePaths.length === 0) return { ok: false, canceled: true };
    const filePath = pick.filePaths[0];
    const text = fs.readFileSync(filePath, 'utf8');
    return coordinator.importCsvText(path.basename(filePath), text);
  });

  ipcMain.handle('csv:import-text', (_ev, fileName, text) => coordinator.importCsvText(fileName, text));
  ipcMain.handle('csv:inspect-link', (_ev, url, authOption) => coordinator.inspectCsvLink(url, authOption));
  ipcMain.handle('csv:import-link-items', (ev, payload) => {
    const sender = ev.sender;
    return coordinator.importCsvItemsFromLink(payload || {}, (progress) => {
      if (sender && !sender.isDestroyed()) {
        sender.send('csv:import-link-progress', progress);
      }
    });
  });
  ipcMain.handle('csv:get-raw-text', (_ev, datasetId) => coordinator.getCsvDatasetRawText(datasetId));
  ipcMain.handle('csv:update-raw', (_ev, datasetId, newName, rawText) => coordinator.updateCsvDatasetFromText(datasetId, newName, rawText));

  ipcMain.handle('csv:delete-dataset', (_ev, datasetId) => {
    const removed = store.deleteCsvDataset(datasetId);
    if (removed) {
      coordinator.appendLog('WARN', `CSV '${removed.name}' dihapus.`);
      coordinator.scheduleBroadcast(true);
    }
    return { ok: Boolean(removed) };
  });

  ipcMain.handle('csv:clear-all', () => {
    store.clearAllCsvDatasets();
    coordinator.appendLog('WARN', 'Semua daftar CSV dihapus.');
    coordinator.scheduleBroadcast(true);
    return { ok: true };
  });

  ipcMain.handle('csv:add-row', (_ev, datasetId, row) => {
    const created = store.addCsvRow(datasetId, row || {});
    if (created) {
      const prof = store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
      if (created.fotoKendaraan) coordinator.prewarmPhotoForRow(created, prof);
      coordinator.appendLog('OK', `Baris baru '${created.nama || created.email}' ditambahkan ke CSV.`);
      coordinator.scheduleBroadcast(true);
    }
    return created;
  });

  ipcMain.handle('csv:update-row', (_ev, rowId, patch) => {
    const updated = store.updateCsvRow(rowId, patch || {});
    if (updated) {
      const prof = store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
      if (updated.fotoKendaraan) coordinator.prewarmPhotoForRow(updated, prof);
      coordinator.appendLog('OK', `Baris CSV #${updated.rowIndex + 1} (${updated.nama || updated.email}) diperbarui.`);
      coordinator.scheduleBroadcast(true);
    }
    return updated;
  });

  ipcMain.handle('csv:delete-row', (_ev, rowId) => {
    const removed = store.deleteCsvRow(rowId);
    if (removed) {
      coordinator.appendLog('WARN', `Baris CSV '${removed.nama || `#${removed.rowIndex + 1}`}' dihapus.`);
      coordinator.scheduleBroadcast(true);
    }
    return { ok: Boolean(removed) };
  });

  ipcMain.handle('csv:pick-photo-file', async () => {
    const pick = await dialog.showOpenDialog(mainWindow || undefined, {
      title: 'Pilih File Foto Kendaraan (Opsional)',
      properties: ['openFile'],
      filters: [{ name: 'Images', extensions: ['jpg', 'jpeg', 'png', 'webp'] }]
    });
    if (pick.canceled || !pick.filePaths || pick.filePaths.length === 0) return null;
    return pick.filePaths[0];
  });

  // Reports & Logs
  ipcMain.handle('logs:clear-console', () => { coordinator.clearConsoleDisplayOnly(); return { ok: true }; });
  ipcMain.handle('logs:clear-all', () => { coordinator.clearAllReportsAndLogs(); return { ok: true }; });
  ipcMain.handle('reports:export', async (_ev, mode) => {
    const parent = (mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible()) ? mainWindow : undefined;
    const csvRows = store.getCsvRows();
    return exportTwoReportFiles({
      parentWindow: parent,
      reports: store.getReports(),
      activityLogs: store.getActivityLogs(),
      settings: store.getSettings(),
      totalRows: csvRows.length,
      csvDatasets: store.getCsvDatasets(),
      csvRows,
      mode: mode || 'ALL',
      appVersion: app.getVersion()
    });
  });
  ipcMain.handle('app:get-version', () => app.getVersion());
  ipcMain.handle('reports:get-detail', (_ev, reportId) => {
    return store.getReports().find((r) => r.id === Number(reportId)) || null;
  });

  // WA Web
  ipcMain.handle('wa-web:reload', () => {
    if (waWebContents && !waWebContents.isDestroyed()) {
      waWebContents.send('wa-web:reset-baseline');
      waWebContents.reload();
      coordinator.appendLog('INFO', 'Memuat ulang WA Web...');
    }
    return { ok: true };
  });

  ipcMain.handle('wa-web:reset-session', async () => {
    try {
      const waSes = session.fromPartition(WA_WEB_PARTITION, { cache: true });
      await waSes.clearStorageData();
      await waSes.clearCache();
    } catch {
      // ignore
    }
    store.updateSettings({ waWebWasLoggedIn: false });
    coordinator.updateWaWebStatus(false, 'Sesi direset');
    if (waWebContents && !waWebContents.isDestroyed()) {
      waWebContents.send('wa-web:reset-baseline');
      waWebContents.loadURL(WA_WEB_URL);
    }
    coordinator.scheduleBroadcast(true);
    return { ok: true };
  });

  ipcMain.handle('wa-web:scan', () => { triggerWaWebScan(); return { ok: true }; });
  ipcMain.handle('wa-web:send-status-report-now', () => coordinator.sendStatusReportViaWaWeb(true));
  ipcMain.handle('github:test-connection', () => coordinator.testGithubConnection());

  // Overlay & Window controls
  ipcMain.handle('overlay:toggle', () => { toggleOverlayWindow(); return { ok: true }; });
  ipcMain.handle('overlay:close', () => { closeOverlayWindow(); return { ok: true }; });
  ipcMain.handle('overlay:resize', (_ev, width, height) => {
    if (!overlayWindow || overlayWindow.isDestroyed()) return;
    const bounds = overlayWindow.getBounds();
    const disp = screen.getDisplayMatching(bounds).workArea;
    const w = Math.max(56, Math.round(Number(width) || 356));
    const h = Math.max(56, Math.round(Number(height) || 500));
    const x = Math.max(disp.x, Math.min(bounds.x, disp.x + disp.width - w));
    const y = Math.max(disp.y, Math.min(bounds.y, disp.y + disp.height - h));
    overlayWindow.setBounds({ x, y, width: w, height: h });
  });
  ipcMain.handle('overlay:move-by', (_ev, dx, dy) => {
    if (!overlayWindow || overlayWindow.isDestroyed()) return;
    const [cx, cy] = overlayWindow.getPosition();
    overlayWindow.setPosition(Math.round(cx + Number(dx || 0)), Math.round(cy + Number(dy || 0)));
  });

  ipcMain.handle('app:show-main', () => { showMainWindow(); return { ok: true }; });
  ipcMain.handle('app:minimize-main', () => { if (mainWindow && !mainWindow.isDestroyed()) mainWindow.minimize(); return { ok: true }; });
  ipcMain.handle('app:open-data-dir', async () => {
    try {
      const errMsg = await shell.openPath(runtimeEnv.userDataDir);
      return { ok: !errMsg, path: runtimeEnv.userDataDir, error: errMsg || '' };
    } catch (err) {
      return { ok: false, path: runtimeEnv.userDataDir, error: String(err?.message || err) };
    }
  });
  ipcMain.handle('app:exit', () => { quitApplication(); return { ok: true }; });
  ipcMain.handle('app:copy-text', (_ev, text) => { clipboard.writeText(String(text || '')); return { ok: true }; });
  ipcMain.handle('app:read-clipboard', () => {
    try { return clipboard.readText() || ''; } catch { return ''; }
  });
}

if (gotLock) {
  app.on('second-instance', () => showMainWindow());

  app.whenReady().then(() => {
    appIconMeta = loadAppIcon({
      nativeImage,
      mainDir: __dirname,
      resourcesPath: process.resourcesPath || ''
    });
    appIcon = appIconMeta.image;
    appIconDataUrl = appIconMeta.dataUrl;
    store = new LocalStore(runtimeEnv.userDataDir);
    coordinator = new AutomationCoordinator(store, broadcastState, triggerWaWebScan, app.getVersion(), runtimeEnv);
    coordinator.setWaReportSender(sendWaWebReport);
    if (appIconMeta.usedFallback) {
      coordinator.appendLog('WARN', 'Icon utama tidak ditemukan di paket aplikasi, menggunakan icon cadangan bawaan.');
    }
    if (runtimeEnv.isPortable) {
      coordinator.appendLog(
        runtimeEnv.fallbackWarning ? 'WARN' : 'OK',
        runtimeEnv.fallbackWarning
          ? runtimeEnv.fallbackWarning
          : `Mode PORTABLE AKTIF [${runtimeEnv.instanceLabel}] • Data terisolasi: ${runtimeEnv.userDataDir}`
      );
    }
    registerIpcHandlers();
    createTray();
    createMainWindow();
  });
}

app.on('before-quit', () => {
  isQuitting = true;
  coordinator?.cleanupCloudRunnerOnExit();
  store?.saveNow();
});

app.on('window-all-closed', () => {
  if (isQuitting) app.quit();
});
