'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('gformApi', {
  platform: process.platform,
  getAppVersion: () => ipcRenderer.invoke('app:get-version'),
  getAppIconDataUrl: () => ipcRenderer.invoke('app:get-icon-data-url'),
  getState: () => ipcRenderer.invoke('app:get-state'),
  getWaWebPreloadUrl: () => ipcRenderer.invoke('app:get-wa-web-preload-url'),
  onState: (cb) => {
    const handler = (_event, snapshot) => cb(snapshot);
    ipcRenderer.on('app:state', handler);
    return () => ipcRenderer.removeListener('app:state', handler);
  },

  // Watcher & Runner
  startWatcher: () => ipcRenderer.invoke('bot:start-watcher'),
  stopWatcher: () => ipcRenderer.invoke('bot:stop-watcher'),
  fireManual: (url, source) => ipcRenderer.invoke('bot:fire-manual', url, source),
  simulateWa: (message, sender) => ipcRenderer.invoke('bot:simulate-wa', message, sender),
  updateSettings: (patch) => ipcRenderer.invoke('settings:update', patch),

  // Profiles
  createProfile: (payload) => ipcRenderer.invoke('profile:create', payload),
  updateProfile: (id, patch) => ipcRenderer.invoke('profile:update', id, patch),
  deleteProfile: (id) => ipcRenderer.invoke('profile:delete', id),
  openProfileBrowser: (id, url) => ipcRenderer.invoke('profile:open-browser', id, url),
  getProfileCookies: (id) => ipcRenderer.invoke('profile:get-cookies', id),
  pasteProfileCookies: (id, rawCookies, email) => ipcRenderer.invoke('profile:paste-cookies', id, rawCookies, email),
  clearProfileSession: (id) => ipcRenderer.invoke('profile:clear-session', id),
  exportProfiles: () => ipcRenderer.invoke('profiles:export'),
  inspectImportProfiles: () => ipcRenderer.invoke('profiles:inspect-import'),
  inspectAccountLink: (url, authOption) => ipcRenderer.invoke('profiles:inspect-link', url, authOption),
  downloadAccountLinkItems: (payload) => ipcRenderer.invoke('profiles:download-link-items', payload),
  discardAccountLinkPreview: (previewToken) => ipcRenderer.invoke('profiles:discard-link-preview', previewToken),
  onAccountLinkProgress: (cb) => {
    const handler = (_event, info) => cb(info);
    ipcRenderer.on('profiles:import-link-progress', handler);
    return () => ipcRenderer.removeListener('profiles:import-link-progress', handler);
  },
  applyImportProfiles: (payload) => ipcRenderer.invoke('profiles:apply-import', payload),

  // CSV
  pickAndImportCsv: () => ipcRenderer.invoke('csv:pick-import'),
  importCsvText: (fileName, text) => ipcRenderer.invoke('csv:import-text', fileName, text),
  inspectCsvLink: (url, authOption) => ipcRenderer.invoke('csv:inspect-link', url, authOption),
  importCsvLinkItems: (payload) => ipcRenderer.invoke('csv:import-link-items', payload),
  onCsvLinkProgress: (cb) => {
    const handler = (_event, info) => cb(info);
    ipcRenderer.on('csv:import-link-progress', handler);
    return () => ipcRenderer.removeListener('csv:import-link-progress', handler);
  },
  getCsvRawText: (datasetId) => ipcRenderer.invoke('csv:get-raw-text', datasetId),
  updateCsvDatasetRaw: (datasetId, newName, rawText) => ipcRenderer.invoke('csv:update-raw', datasetId, newName, rawText),
  deleteCsvDataset: (datasetId) => ipcRenderer.invoke('csv:delete-dataset', datasetId),
  clearAllCsvDatasets: () => ipcRenderer.invoke('csv:clear-all'),
  addCsvRow: (datasetId, row) => ipcRenderer.invoke('csv:add-row', datasetId, row),
  updateCsvRow: (rowId, patch) => ipcRenderer.invoke('csv:update-row', rowId, patch),
  deleteCsvRow: (rowId) => ipcRenderer.invoke('csv:delete-row', rowId),
  pickPhotoFile: () => ipcRenderer.invoke('csv:pick-photo-file'),

  // Reports & Logs
  clearConsole: () => ipcRenderer.invoke('logs:clear-console'),
  clearAllReports: () => ipcRenderer.invoke('logs:clear-all'),
  exportReports: (mode = 'ALL') => ipcRenderer.invoke('reports:export', mode),
  getReportDetail: (reportId) => ipcRenderer.invoke('reports:get-detail', reportId),

  // WA Web controls
  reloadWaWeb: () => ipcRenderer.invoke('wa-web:reload'),
  resetWaWebSession: () => ipcRenderer.invoke('wa-web:reset-session'),
  triggerWaWebScan: () => ipcRenderer.invoke('wa-web:scan'),
  sendStatusReportNow: () => ipcRenderer.invoke('wa-web:send-status-report-now'),

  // GitHub Actions BETA Runner
  testGithubConnection: () => ipcRenderer.invoke('github:test-connection'),

  // Overlay & Window
  toggleOverlay: () => ipcRenderer.invoke('overlay:toggle'),
  closeOverlay: () => ipcRenderer.invoke('overlay:close'),
  resizeOverlay: (width, height) => ipcRenderer.invoke('overlay:resize', width, height),
  moveOverlayBy: (dx, dy) => ipcRenderer.invoke('overlay:move-by', dx, dy),
  openMainWindow: () => ipcRenderer.invoke('app:show-main'),
  minimizeMainWindow: () => ipcRenderer.invoke('app:minimize-main'),
  openDataDir: () => ipcRenderer.invoke('app:open-data-dir'),
  exitApp: () => ipcRenderer.invoke('app:exit'),
  copyText: (text) => ipcRenderer.invoke('app:copy-text', text),
  readClipboard: () => ipcRenderer.invoke('app:read-clipboard')
});
