'use strict';

const fs = require('fs');
const path = require('path');

const DEFAULT_DESKTOP_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const DEFAULT_ANDROID_UA =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36';

const DEFAULT_SETTINGS = {
  isWatcherArmed: false,
  spamMode: false,
  activeCsvDatasetId: 0,
  currentCsvIndex: 0,
  multiProfileRowMode: 'SAME_ROW_ALL_PROFILES', // or 'ROUND_ROBIN_PER_PROFILE'
  waLinkSourceMode: 'WA_WEB', // 'WA_WEB' | 'CLIPBOARD' | 'BOTH'
  waWebWasLoggedIn: false,
  onlyFormsGleLinks: true,
  linkCooldownSeconds: 3,
  apiMaxAttempts: 20,
  spamMaxShots: 20,
  spamIntervalMinMs: 100,
  spamIntervalMaxMs: 300,
  spamNormalRetryMax: 50,
  compressPhotoEnabled: true,
  isDarkTheme: true,
  minimizeToTray: true,
  autoSendWaReport: false,
  autoSendWaGroupName: 'simulasi',
  autoSendWaFormat: 'TEXT', // 'TEXT' | 'FILE' | 'BOTH'
  githubBetaEnabled: false,
  githubOwner: '',
  githubRepo: '',
  githubBranch: 'main',
  githubWorkflowFile: 'gform-beta-runner.yml',
  githubToken: '',
  githubMaxMinutes: 120,
  githubRelayUrl: '',
  githubRelaySecret: '',
  lastFormUrl: '',
  lastHrefMatched: '',
  lastCsvFileName: '',
  lastCsvImportUrl: '',
  lastAccountImportUrl: ''
};

function resolveUserAgent(profile) {
  if (!profile) return DEFAULT_DESKTOP_UA;
  if (profile.userAgentMode === 'CHROME_ANDROID') return DEFAULT_ANDROID_UA;
  if (profile.userAgentMode === 'CUSTOM' && profile.customUserAgent && profile.customUserAgent.trim()) {
    return profile.customUserAgent.trim();
  }
  return DEFAULT_DESKTOP_UA;
}

function hasSapisidAuth(profile) {
  if (!profile) return false;
  return Boolean(
    (profile.sapisid && profile.sapisid.trim()) ||
    (profile.sapisid1p && profile.sapisid1p.trim()) ||
    (profile.sapisid3p && profile.sapisid3p.trim())
  );
}

class LocalStore {
  constructor(userDataDir) {
    this.dir = userDataDir;
    this.filePath = path.join(userDataDir, 'gform-joki-store.json');
    this.saveTimer = null;
    this.state = {
      nextIds: { profile: 1, dataset: 1, row: 1, report: 1, log: 1 },
      settings: { ...DEFAULT_SETTINGS },
      profiles: [],
      csvDatasets: [],
      csvRows: [],
      reports: [],
      activityLogs: []
    };
    this.load();
  }

  load() {
    try {
      fs.mkdirSync(this.dir, { recursive: true });
      if (!fs.existsSync(this.filePath)) return;
      const raw = fs.readFileSync(this.filePath, 'utf8');
      if (!raw || !raw.trim()) return;
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        this.state.nextIds = {
          profile: Number(parsed.nextIds?.profile) || 1,
          dataset: Number(parsed.nextIds?.dataset) || 1,
          row: Number(parsed.nextIds?.row) || 1,
          report: Number(parsed.nextIds?.report) || 1,
          log: Number(parsed.nextIds?.log) || 1
        };
        this.state.settings = {
          ...DEFAULT_SETTINGS,
          ...(parsed.settings || {}),
          isWatcherArmed: false
        };
        this.state.profiles = Array.isArray(parsed.profiles) ? parsed.profiles : [];
        this.state.csvDatasets = Array.isArray(parsed.csvDatasets) ? parsed.csvDatasets : [];
        this.state.csvRows = Array.isArray(parsed.csvRows) ? parsed.csvRows : [];
        this.state.reports = Array.isArray(parsed.reports) ? parsed.reports.slice(-400) : [];
        this.state.activityLogs = Array.isArray(parsed.activityLogs) ? parsed.activityLogs.slice(-1000) : [];
      }
    } catch {
      // Keep default state if store file is missing or unreadable
    }
  }

  scheduleSave() {
    if (this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      this.saveNow();
    }, 150);
  }

  saveNow() {
    try {
      if (this.saveTimer) {
        clearTimeout(this.saveTimer);
        this.saveTimer = null;
      }
      fs.mkdirSync(this.dir, { recursive: true });
      const tmp = `${this.filePath}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify(this.state, null, 2), 'utf8');
      fs.renameSync(tmp, this.filePath);
    } catch {
      // Ignore write failures during shutdown
    }
  }

  getSettings() {
    return this.state.settings;
  }

  updateSettings(patch) {
    const next = { ...this.state.settings, ...patch };
    const rawMin = Math.max(0, Number(next.spamIntervalMinMs) || 0);
    const rawMax = Math.max(0, Number(next.spamIntervalMaxMs) || 0);
    next.spamIntervalMinMs = Math.min(rawMin, rawMax);
    next.spamIntervalMaxMs = Math.max(rawMin, rawMax);
    next.apiMaxAttempts = Math.max(1, Number(next.apiMaxAttempts) || 20);
    next.spamMaxShots = Math.max(1, Number(next.spamMaxShots) || 20);
    next.spamNormalRetryMax = Math.max(1, Number(next.spamNormalRetryMax) || 50);
    next.linkCooldownSeconds = Math.max(0, Number(next.linkCooldownSeconds) || 3);
    next.activeCsvDatasetId = Math.max(0, Number(next.activeCsvDatasetId) || 0);
    next.currentCsvIndex = Math.max(0, Number(next.currentCsvIndex) || 0);
    const rawMaxMin = Number(next.githubMaxMinutes);
    next.githubMaxMinutes = Number.isFinite(rawMaxMin) ? Math.min(350, Math.max(5, Math.round(rawMaxMin))) : 120;
    next.githubBranch = String(next.githubBranch || 'main').trim() || 'main';
    next.githubWorkflowFile = String(next.githubWorkflowFile || 'gform-beta-runner.yml').trim() || 'gform-beta-runner.yml';
    next.githubOwner = String(next.githubOwner || '').trim();
    next.githubRepo = String(next.githubRepo || '').trim();
    next.githubToken = String(next.githubToken || '').trim();
    next.githubRelayUrl = String(next.githubRelayUrl || '').trim().replace(/\/+$/, '');
    next.githubRelaySecret = String(next.githubRelaySecret || '').trim();
    this.state.settings = next;
    this.scheduleSave();
    return next;
  }

  // Profiles
  getProfiles() {
    return this.state.profiles;
  }

  getProfileById(id) {
    return this.state.profiles.find((p) => p.id === Number(id)) || null;
  }

  getEnabledProfiles() {
    return this.state.profiles.filter((p) => p.isEnabledForBurst);
  }

  createProfile({ name, userAgentMode, customUserAgent, colorHex }) {
    const id = this.state.nextIds.profile++;
    const profile = {
      id,
      name: (name || `Akun Google ${id}`).trim(),
      partitionKey: `persist:gform_profile_${id}_${Date.now()}`,
      googleEmail: '',
      isLoggedIn: false,
      isEnabledForBurst: true,
      userAgentMode: userAgentMode || 'CHROME_DESKTOP',
      customUserAgent: (customUserAgent || '').trim(),
      capturedCookies: '',
      sapisid: '',
      sapisid1p: '',
      sapisid3p: '',
      ouid: '',
      authUser: '0',
      selectedCsvDatasetId: 0,
      selectedCsvRowIndex: 0,
      colorHex: colorHex || '#00E5FF',
      lastLoginAt: null,
      createdAt: Date.now()
    };
    this.state.profiles.push(profile);
    this.scheduleSave();
    return profile;
  }

  updateProfile(id, patch) {
    const idx = this.state.profiles.findIndex((p) => p.id === Number(id));
    if (idx === -1) return null;
    this.state.profiles[idx] = { ...this.state.profiles[idx], ...patch };
    this.scheduleSave();
    return this.state.profiles[idx];
  }

  deleteProfile(id) {
    const target = this.getProfileById(id);
    if (!target) return null;
    this.state.profiles = this.state.profiles.filter((p) => p.id !== Number(id));
    this.scheduleSave();
    return target;
  }

  // CSV Datasets & Rows
  getCsvDatasets() {
    return this.state.csvDatasets;
  }

  getCsvRows() {
    return this.state.csvRows;
  }

  getCsvRowsForDataset(datasetId) {
    return this.state.csvRows
      .filter((r) => r.datasetId === Number(datasetId))
      .sort((a, b) => a.rowIndex - b.rowIndex);
  }

  addCsvDataset(name, parsedRows) {
    const id = this.state.nextIds.dataset++;
    const ds = {
      id,
      name: (name || `data_${id}.csv`).trim(),
      rowCount: parsedRows.length,
      createdAt: Date.now(),
      updatedAt: Date.now()
    };
    this.state.csvDatasets.push(ds);
    parsedRows.forEach((r, idx) => {
      this.state.csvRows.push({
        id: this.state.nextIds.row++,
        datasetId: id,
        rowIndex: idx,
        email: (r.email || '').trim(),
        nama: (r.nama || '').trim(),
        nomor: (r.nomor || '').trim(),
        fotoKendaraan: (r.fotoKendaraan || '').trim(),
        status: r.status || 'PENDING'
      });
    });
    this.scheduleSave();
    return ds;
  }

  updateCsvDatasetRaw(datasetId, newName, parsedRows) {
    const ds = this.state.csvDatasets.find((d) => d.id === Number(datasetId));
    if (!ds) return null;
    if (newName && newName.trim()) ds.name = newName.trim();
    ds.rowCount = parsedRows.length;
    ds.updatedAt = Date.now();
    this.state.csvRows = this.state.csvRows.filter((r) => r.datasetId !== ds.id);
    parsedRows.forEach((r, idx) => {
      this.state.csvRows.push({
        id: this.state.nextIds.row++,
        datasetId: ds.id,
        rowIndex: idx,
        email: (r.email || '').trim(),
        nama: (r.nama || '').trim(),
        nomor: (r.nomor || '').trim(),
        fotoKendaraan: (r.fotoKendaraan || '').trim(),
        status: r.status || 'PENDING'
      });
    });
    this.clampIndicesForDataset(ds.id, parsedRows.length);
    this.scheduleSave();
    return ds;
  }

  addCsvRow(datasetId, rowData) {
    const ds = this.state.csvDatasets.find((d) => d.id === Number(datasetId));
    if (!ds) return null;
    const existing = this.getCsvRowsForDataset(ds.id);
    const row = {
      id: this.state.nextIds.row++,
      datasetId: ds.id,
      rowIndex: existing.length,
      email: (rowData.email || '').trim(),
      nama: (rowData.nama || '').trim(),
      nomor: (rowData.nomor || '').trim(),
      fotoKendaraan: (rowData.fotoKendaraan || '').trim(),
      status: rowData.status || 'PENDING'
    };
    this.state.csvRows.push(row);
    ds.rowCount = existing.length + 1;
    ds.updatedAt = Date.now();
    this.scheduleSave();
    return row;
  }

  updateCsvRow(rowId, patch) {
    const idx = this.state.csvRows.findIndex((r) => r.id === Number(rowId));
    if (idx === -1) return null;
    const cur = this.state.csvRows[idx];
    this.state.csvRows[idx] = {
      ...cur,
      email: patch.email !== undefined ? String(patch.email).trim() : cur.email,
      nama: patch.nama !== undefined ? String(patch.nama).trim() : cur.nama,
      nomor: patch.nomor !== undefined ? String(patch.nomor).trim() : cur.nomor,
      fotoKendaraan: patch.fotoKendaraan !== undefined ? String(patch.fotoKendaraan).trim() : cur.fotoKendaraan,
      status: patch.status !== undefined ? String(patch.status) : cur.status
    };
    this.scheduleSave();
    return this.state.csvRows[idx];
  }

  deleteCsvRow(rowId) {
    const target = this.state.csvRows.find((r) => r.id === Number(rowId));
    if (!target) return null;
    this.state.csvRows = this.state.csvRows.filter((r) => r.id !== target.id);
    const remaining = this.getCsvRowsForDataset(target.datasetId);
    remaining.forEach((r, idx) => {
      r.rowIndex = idx;
    });
    const ds = this.state.csvDatasets.find((d) => d.id === target.datasetId);
    if (ds) {
      ds.rowCount = remaining.length;
      ds.updatedAt = Date.now();
    }
    this.clampIndicesForDataset(target.datasetId, remaining.length);
    this.scheduleSave();
    return target;
  }

  deleteCsvDataset(datasetId) {
    const ds = this.state.csvDatasets.find((d) => d.id === Number(datasetId));
    if (!ds) return null;
    this.state.csvDatasets = this.state.csvDatasets.filter((d) => d.id !== ds.id);
    this.state.csvRows = this.state.csvRows.filter((r) => r.datasetId !== ds.id);
    this.state.profiles.forEach((p) => {
      if (p.selectedCsvDatasetId === ds.id) {
        p.selectedCsvDatasetId = 0;
        p.selectedCsvRowIndex = 0;
      }
    });
    if (this.state.settings.activeCsvDatasetId === ds.id) {
      this.state.settings.activeCsvDatasetId = this.state.csvDatasets[0]?.id || 0;
      this.state.settings.currentCsvIndex = 0;
    }
    this.scheduleSave();
    return ds;
  }

  clearAllCsvDatasets() {
    this.state.csvDatasets = [];
    this.state.csvRows = [];
    this.state.profiles.forEach((p) => {
      p.selectedCsvDatasetId = 0;
      p.selectedCsvRowIndex = 0;
    });
    this.state.settings.activeCsvDatasetId = 0;
    this.state.settings.currentCsvIndex = 0;
    this.state.settings.lastCsvFileName = '';
    this.scheduleSave();
  }

  clampIndicesForDataset(datasetId, count) {
    const maxIdx = Math.max(0, count - 1);
    this.state.profiles.forEach((p) => {
      if (p.selectedCsvDatasetId === datasetId && p.selectedCsvRowIndex > maxIdx) {
        p.selectedCsvRowIndex = maxIdx;
      }
    });
    if (this.state.settings.activeCsvDatasetId === datasetId && this.state.settings.currentCsvIndex > maxIdx) {
      this.state.settings.currentCsvIndex = maxIdx;
    }
  }

  // Reports & Activity Logs
  insertReport(entry) {
    const item = {
      id: this.state.nextIds.report++,
      timestamp: Date.now(),
      ...entry
    };
    this.state.reports.push(item);
    if (this.state.reports.length > 400) {
      this.state.reports = this.state.reports.slice(-400);
    }
    this.scheduleSave();
    return item;
  }

  getReports() {
    return this.state.reports;
  }

  insertActivityLog(tag, message) {
    const item = {
      id: this.state.nextIds.log++,
      timestamp: Date.now(),
      tag,
      message
    };
    this.state.activityLogs.push(item);
    if (this.state.activityLogs.length > 1000) {
      this.state.activityLogs = this.state.activityLogs.slice(-1000);
    }
    this.scheduleSave();
    return item;
  }

  getActivityLogs() {
    return this.state.activityLogs;
  }

  clearReportsAndLogs() {
    this.state.reports = [];
    this.state.activityLogs = [];
    this.state.csvRows.forEach((r) => {
      if (String(r.status || '').trim().toUpperCase() !== 'PENDING') {
        r.status = 'PENDING';
      }
    });
    this.saveNow();
  }
}

module.exports = {
  LocalStore,
  DEFAULT_DESKTOP_UA,
  DEFAULT_ANDROID_UA,
  DEFAULT_SETTINGS,
  resolveUserAgent,
  hasSapisidAuth
};
