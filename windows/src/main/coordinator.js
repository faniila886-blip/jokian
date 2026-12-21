'use strict';

const { clipboard } = require('electron');
const { hasSapisidAuth } = require('./store');
const { extractCookiesFromProfile } = require('./googleAuth');
const { extractGoogleFormLinks, extractUrls } = require('./linkExtractor');
const { PhotoCompressor } = require('./photoCompressor');
const { GoogleFormApiEngine } = require('./formEngine');
const csvParser = require('./csvParser');
const { inspectCsvSource, downloadCsvItem } = require('./csvLinkImporter');
const { fmtStamp, buildStatusEntries, buildStatusDataContent } = require('./reportExporter');

function pad(n, w = 2) {
  return String(n).padStart(w, '0');
}

function formatTimeMs() {
  const d = new Date();
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

class AutomationCoordinator {
  constructor(store, onBroadcast, onTriggerWaWebScan, appVersion = '') {
    this.store = store;
    this.onBroadcast = onBroadcast;
    this.onTriggerWaWebScan = onTriggerWaWebScan;
    this.appVersion = String(appVersion || '').trim();
    if (!this.appVersion) {
      try {
        this.appVersion = String(require('../../package.json').version || '').trim();
      } catch {
        this.appVersion = '';
      }
    }
    this.photoCompressor = new PhotoCompressor();
    this.formEngine = new GoogleFormApiEngine(store, this.photoCompressor);

    this.isOverlayRunning = false;
    this.isWaWebConnected = false;
    this.waWebStatusDetail = 'Memuat WA Web...';
    this.waWebLoadProgress = 0;
    this.isBurstRunning = false;
    this.isWatcherArmedFast = false;
    this.stoppedByUser = false;
    this.botMoodState = 'IDLE'; // IDLE | WATCHING | RUNNING | HAPPY | SAD
    this.lastMissionSummary = '';
    this.profileStates = {};
    this.consoleLines = [];
    this.lastCaughtLink = null;
    this.recentLinkTimestamps = new Map();
    this.logSequence = 0;
    this.lastClipboardText = '';
    this.clipboardTimer = null;
    this.broadcastTimer = null;
    this.waReportSender = null;

    const osName = process.platform === 'linux' ? 'Linux' : process.platform === 'darwin' ? 'macOS' : 'Windows';
    const verTag = this.appVersion ? ` v${this.appVersion}` : '';
    this.appendLog(
      'INFO',
      `GForm Joki by Rich (WA: 085155369470) ${osName}${verTag} siap (Single-Run • Multi-Profile API).`
    );
    this.startClipboardPoller();
  }

  scheduleBroadcast(immediate = false) {
    if (immediate) {
      if (this.broadcastTimer) {
        clearTimeout(this.broadcastTimer);
        this.broadcastTimer = null;
      }
      this.onBroadcast(this.getSnapshot());
      return;
    }
    if (this.broadcastTimer) return;
    this.broadcastTimer = setTimeout(() => {
      this.broadcastTimer = null;
      this.onBroadcast(this.getSnapshot());
    }, 60);
  }

  getSnapshot() {
    const settings = this.store.getSettings();
    const profiles = this.store.getProfiles().map((p) => ({
      ...p,
      hasAuth: hasSapisidAuth(p),
      cookieLength: (p.capturedCookies || '').length
    }));
    const reports = this.store.getReports().slice(-200).reverse().map((r) => ({
      id: r.id,
      timestamp: r.timestamp,
      profileId: r.profileId,
      profileName: r.profileName,
      rowNumber: r.rowNumber,
      totalRows: r.totalRows,
      email: r.email,
      nama: r.nama,
      nomor: r.nomor,
      phase: r.phase,
      attempt: r.attempt,
      maxAttempts: r.maxAttempts,
      durationMs: r.durationMs,
      statusCode: r.statusCode,
      outcome: r.outcome,
      kind: r.kind,
      detail: r.detail,
      finalUrl: r.finalUrl
    }));

    return {
      settings,
      profiles,
      csvDatasets: this.store.getCsvDatasets(),
      csvRows: this.store.getCsvRows(),
      reports,
      isOverlayRunning: this.isOverlayRunning,
      isWaWebConnected: this.isWaWebConnected,
      waWebStatusDetail: this.waWebStatusDetail,
      waWebLoadProgress: this.waWebLoadProgress,
      isBurstRunning: this.isBurstRunning,
      botMoodState: this.botMoodState,
      lastMissionSummary: this.lastMissionSummary,
      profileStates: this.profileStates,
      consoleLines: this.consoleLines,
      lastCaughtLink: this.lastCaughtLink,
      platform: process.platform,
      platformLabel: process.platform === 'linux' ? 'LINUX' : process.platform === 'darwin' ? 'MACOS' : 'WINDOWS',
      appVersion: this.appVersion
    };
  }

  startClipboardPoller() {
    if (this.clipboardTimer) return;
    try { this.lastClipboardText = clipboard.readText() || ''; } catch { this.lastClipboardText = ''; }
    this.clipboardTimer = setInterval(() => {
      if (!this.isWatcherArmedFast || this.isBurstRunning) return;
      const mode = this.store.getSettings().waLinkSourceMode || 'WA_WEB';
      if (mode !== 'CLIPBOARD' && mode !== 'BOTH') return;
      let text = '';
      try { text = clipboard.readText() || ''; } catch { return; }
      if (!text || text === this.lastClipboardText) return;
      this.lastClipboardText = text;
      const onlyForms = this.store.getSettings().onlyFormsGleLinks;
      const urls = onlyForms ? extractGoogleFormLinks(text) : extractUrls(text);
      for (const u of urls) {
        this.onLinkCaptured(u, 'Clipboard PC', 'CLIPBOARD');
      }
    }, 250);
  }

  dispose() {
    if (this.clipboardTimer) {
      clearInterval(this.clipboardTimer);
      this.clipboardTimer = null;
    }
    this.stopWatcher();
    this.store.saveNow();
  }

  setOverlayRunning(running) {
    this.isOverlayRunning = Boolean(running);
    this.scheduleBroadcast(true);
  }

  updateWaWebStatus(connected, detail) {
    const nextConn = Boolean(connected);
    const nextDetail = String(detail || '');
    const changed = this.isWaWebConnected !== nextConn;
    const detailChanged = this.waWebStatusDetail !== nextDetail;
    this.isWaWebConnected = nextConn;
    this.waWebStatusDetail = nextDetail;
    if (changed) {
      this.appendLog(
        nextConn ? 'OK' : 'INFO',
        nextConn ? 'WA Web terhubung & memantau link chat.' : `WA Web menunggu login (${nextDetail}).`
      );
      if (nextConn) {
        this.store.updateSettings({ waWebWasLoggedIn: true });
      }
    }
    if (changed || detailChanged) {
      this.scheduleBroadcast();
    }
  }

  updateWaWebLoadProgress(progress) {
    const val = Math.max(0, Math.min(100, Number(progress) || 0));
    if (this.waWebLoadProgress !== val) {
      this.waWebLoadProgress = val;
      this.scheduleBroadcast();
    }
  }

  appendLog(level, message) {
    const line = {
      id: ++this.logSequence,
      timeLabel: formatTimeMs(),
      level,
      message: String(message)
    };
    this.consoleLines = [...this.consoleLines, line].slice(-250);
    this.store.insertActivityLog(level, String(message));
    this.scheduleBroadcast();
  }

  clearConsoleDisplayOnly() {
    this.consoleLines = [];
    this.scheduleBroadcast(true);
  }

  clearAllReportsAndLogs() {
    this.store.clearReportsAndLogs();
    this.consoleLines = [];
    this.appendLog('INFO', 'Semua status data, laporan & log aktivitas dibersihkan (isi CSV tetap aman).');
    this.scheduleBroadcast(true);
  }

  resolveAssignments() {
    const datasets = this.store.getCsvDatasets();
    if (datasets.length === 0) return [];
    const enabledProfiles = this.store.getEnabledProfiles();
    if (enabledProfiles.length === 0) return [];
    const settings = this.store.getSettings();
    const globalDataset = datasets.find((d) => d.id === settings.activeCsvDatasetId) || datasets[0];

    const groupIdxMap = new Map();
    const result = [];

    for (const profile of enabledProfiles) {
      const usesGlobal = !profile.selectedCsvDatasetId ||
        !datasets.some((d) => d.id === profile.selectedCsvDatasetId);
      const targetDataset = usesGlobal
        ? globalDataset
        : datasets.find((d) => d.id === profile.selectedCsvDatasetId);
      const dsRows = this.store.getCsvRowsForDataset(targetDataset.id);
      if (dsRows.length === 0) continue;

      const groupIdx = groupIdxMap.get(targetDataset.id) || 0;
      groupIdxMap.set(targetDataset.id, groupIdx + 1);

      const baseRowIdx = usesGlobal
        ? Math.max(0, Math.min(settings.currentCsvIndex || 0, dsRows.length - 1))
        : Math.max(0, Math.min(profile.selectedCsvRowIndex || 0, dsRows.length - 1));

      const finalRowIdx = (settings.multiProfileRowMode === 'ROUND_ROBIN_PER_PROFILE' && groupIdx > 0)
        ? (baseRowIdx + groupIdx) % dsRows.length
        : baseRowIdx;

      result.push({
        profile,
        dataset: targetDataset,
        row: dsRows[finalRowIdx],
        totalRowsInDataset: dsRows.length,
        usesGlobalDefault: usesGlobal
      });
    }
    return result;
  }

  startWatcher() {
    if (this.isBurstRunning) {
      this.appendLog('WARN', 'Tembakan sedang berjalan. Tunggu selesai atau tekan STOP.');
      return { ok: false };
    }
    const datasets = this.store.getCsvDatasets();
    const allRows = this.store.getCsvRows();
    if (datasets.length === 0 || allRows.length === 0) {
      this.appendLog('ERR', 'Upload minimal 1 file CSV (EMAIL, NAMA, NOMOR, FOTO KENDARAAN) dulu!');
      return { ok: false };
    }
    const profiles = this.store.getEnabledProfiles();
    if (profiles.length === 0) {
      this.appendLog('ERR', 'Belum ada profile Google aktif! Buat & centang minimal 1 profile.');
      return { ok: false };
    }
    const missingAuth = profiles.filter((p) => !hasSapisidAuth(p));
    if (missingAuth.length === profiles.length) {
      this.appendLog('ERR', 'Semua profile aktif belum punya cookies Google (SAPISID). Login Google dulu di tab Akun!');
      return { ok: false };
    }
    const assignments = this.resolveAssignments();
    if (assignments.length === 0) {
      this.appendLog('ERR', 'Tidak ada baris CSV yang valid untuk profile aktif.');
      return { ok: false };
    }

    this.recentLinkTimestamps.clear();
    try { this.lastClipboardText = clipboard.readText() || ''; } catch { /* ignore */ }
    this.store.updateSettings({ lastHrefMatched: '', isWatcherArmed: true });
    this.stoppedByUser = false;
    this.isWatcherArmedFast = true;
    this.botMoodState = 'WATCHING';
    this.lastMissionSummary = '';

    const settings = this.store.getSettings();
    const mode = settings.waLinkSourceMode || 'WA_WEB';
    const sourceDesc = mode === 'WA_WEB'
      ? `Sumber=WA Web (${this.isWaWebConnected ? 'ONLINE' : 'BELUM LOGIN'})`
      : mode === 'CLIPBOARD'
        ? 'Sumber=Clipboard PC (ON)'
        : `Sumber=Keduanya (Web=${this.isWaWebConnected ? 'ON' : 'OFF'}, Clip=ON)`;
    const summary = assignments.map((a) => `${a.profile.name}→${a.dataset.name}#${a.row.rowIndex + 1}`).join(', ');
    this.appendLog(
      'OK',
      `Watcher AKTIF Single-Run (${assignments.length} profile serentak | ${settings.spamMode ? 'MODE NGENGKEL' : `NORMAL ${settings.apiMaxAttempts}x`} | ${sourceDesc}): ${summary}. Menunggu link forms.gle/...`
    );
    if ((mode === 'WA_WEB' || mode === 'BOTH') && !this.isWaWebConnected) {
      this.appendLog('WARN', 'WA Web belum login/terhubung. Buka tab WA Web untuk scan QR atau tautkan nomor telepon.');
    }

    for (const item of assignments) {
      if (hasSapisidAuth(item.profile)) {
        this.prewarmPhotoForRow(item.row, item.profile);
      }
    }

    if (mode === 'WA_WEB' || mode === 'BOTH') {
      this.onTriggerWaWebScan();
    }

    this.scheduleBroadcast(true);
    return { ok: true };
  }

  stopWatcher() {
    this.stoppedByUser = true;
    this.isWatcherArmedFast = false;
    this.isBurstRunning = false;
    this.botMoodState = 'IDLE';
    this.lastMissionSummary = 'Dihentikan oleh user';
    this.store.updateSettings({ isWatcherArmed: false });
    this.appendLog('WARN', 'Watcher & tembakan dihentikan oleh user.');
    this.scheduleBroadcast(true);
  }

  prewarmPhotoForRow(row, profile) {
    if (!row || !row.fotoKendaraan || !row.fotoKendaraan.trim()) return;
    const settings = this.store.getSettings();
    const cookieHeader = profile ? extractCookiesFromProfile(profile).fullCookieHeader : '';
    this.photoCompressor.prewarmForSource(
      row.fotoKendaraan,
      cookieHeader,
      settings.compressPhotoEnabled,
      (msg) => this.appendLog('INFO', msg)
    ).catch(() => {});
  }

  onWaWebRawLink(rawUrl, sender) {
    const settings = this.store.getSettings();
    const urls = settings.onlyFormsGleLinks ? extractGoogleFormLinks(rawUrl) : extractUrls(rawUrl);
    for (const u of urls) {
      this.onLinkCaptured(u, (sender && sender.trim()) ? sender.trim() : 'WA Web', 'WA_WEB');
    }
  }

  onLinkCaptured(url, sender, source) {
    const settings = this.store.getSettings();
    const mode = settings.waLinkSourceMode || 'WA_WEB';
    if (source === 'WA_WEB' && mode !== 'WA_WEB' && mode !== 'BOTH') return;
    if (source === 'CLIPBOARD' && mode !== 'CLIPBOARD' && mode !== 'BOTH') return;

    const now = Date.now();
    const cooldownMs = (settings.linkCooldownSeconds || 3) * 1000;
    const lastSeen = this.recentLinkTimestamps.get(url);
    if (lastSeen && now - lastSeen < cooldownMs) return;
    this.recentLinkTimestamps.set(url, now);

    this.lastCaughtLink = { url, sender: sender || source, source, timestamp: now };
    this.appendLog('WA', `[${source}${sender ? ` • ${sender}` : ''}] Link terdeteksi: ${url}`);

    const armedNow = this.isWatcherArmedFast || settings.isWatcherArmed;
    if (!armedNow || this.isBurstRunning) {
      if (!this.isBurstRunning) {
        this.appendLog('WARN', 'Watcher masih STANDBY. Link dicatat tanpa menembak.');
      }
      this.scheduleBroadcast();
      return;
    }

    this.isWatcherArmedFast = false;
    this.store.updateSettings({ isWatcherArmed: false, lastFormUrl: url, lastHrefMatched: url });
    this.launchParallelFormBurst(url);
  }

  fireManualLink(url, source = 'MANUAL') {
    const clean = String(url || '').trim();
    if (!clean) {
      this.appendLog('ERR', 'URL form kosong.');
      return;
    }
    this.lastCaughtLink = { url: clean, sender: source, source, timestamp: Date.now() };
    this.store.updateSettings({ lastFormUrl: clean, lastHrefMatched: clean });
    this.launchParallelFormBurst(clean);
  }

  simulateWhatsAppMessage(rawMessage, sender) {
    let urls = extractGoogleFormLinks(rawMessage);
    if (urls.length === 0) urls = extractUrls(rawMessage);
    if (urls.length === 0) {
      this.appendLog('WARN', 'Pesan WA simulasi tidak mengandung link forms.gle/ atau URL valid.');
      return;
    }
    for (const u of urls) {
      this.onLinkCaptured(u, (sender && sender.trim()) ? sender.trim() : 'WA Test', 'TEST_WA');
    }
  }

  async launchParallelFormBurst(formUrl) {
    if (this.isBurstRunning) {
      this.appendLog('WARN', 'Tembakan sedang berjalan, tunggu selesai atau tekan Stop.');
      return;
    }

    this.isBurstRunning = true;
    this.stoppedByUser = false;
    this.isWatcherArmedFast = false;
    this.botMoodState = 'RUNNING';
    this.lastMissionSummary = '';
    this.store.updateSettings({ isWatcherArmed: false });

    try {
      const assignments = this.resolveAssignments();
      if (assignments.length === 0) {
        this.botMoodState = 'SAD';
        this.lastMissionSummary = 'GAGAL • CSV / Profile aktif kosong';
        this.appendLog('ERR', 'Data CSV atau profile Google aktif kosong! Periksa tab Akun & CSV.');
        return;
      }
      const settings = this.store.getSettings();
      this.appendLog(
        'INFO',
        `🚀 MULTI-API SERENTAK (${assignments.length} profile) menembak ${formUrl} | ${settings.spamMode ? 'SPAM NGENGKEL' : `NORMAL ${settings.apiMaxAttempts}x`}`
      );
      for (const a of assignments) {
        this.appendLog(
          'INFO',
          `  ↳ [${a.profile.name}] CSV '${a.dataset.name}' #${a.row.rowIndex + 1} (${a.row.nama} | ${a.row.nomor})`
        );
      }

      const states = {};
      for (const a of assignments) {
        states[a.profile.id] = {
          profileId: a.profile.id,
          profileName: a.profile.name,
          profileEmail: a.profile.googleEmail,
          phase: 'RUNNING',
          stepLabel: `${a.dataset.name.slice(0, 10)} #${a.row.rowIndex + 1}`,
          lastDurationMs: null,
          lastMessage: `${a.row.nama} (${a.row.nomor})`
        };
      }
      this.profileStates = states;
      this.scheduleBroadcast(true);

      const results = await Promise.all(
        assignments.map(async (a) => {
          const outcome = await this.formEngine.executeForProfile({
            formUrl,
            profile: a.profile,
            row: a.row,
            totalRows: a.totalRowsInDataset,
            settings,
            shouldContinue: () => this.isBurstRunning && !this.stoppedByUser,
            onStatusUpdate: (step, detail) => {
              this.profileStates = {
                ...this.profileStates,
                [a.profile.id]: {
                  ...(this.profileStates[a.profile.id] || {
                    profileId: a.profile.id,
                    profileName: a.profile.name,
                    profileEmail: a.profile.googleEmail
                  }),
                  phase: 'RUNNING',
                  stepLabel: step,
                  lastMessage: detail
                }
              };
              this.scheduleBroadcast();
            },
            onLog: (lvl, msg) => this.appendLog(lvl, msg)
          });
          return { assignment: a, res: outcome };
        })
      );

      let successCount = 0;
      let globalMaxCompleted = -1;
      let globalTotalRows = 0;
      const succeededRowIds = new Set(
        results
          .filter((x) => x.res && x.res.outcome === 'success' && x.res.row)
          .map((x) => x.res.row.id)
      );

      for (const { assignment, res } of results) {
        const ok = res.outcome === 'success';
        if (ok) {
          successCount++;
          this.store.updateCsvRow(res.row.id, { status: 'SUCCESS' });
          const nextRow = (res.row.rowIndex + 1 < assignment.totalRowsInDataset) ? res.row.rowIndex + 1 : 0;
          if (assignment.usesGlobalDefault) {
            if (res.row.rowIndex > globalMaxCompleted) {
              globalMaxCompleted = res.row.rowIndex;
              globalTotalRows = assignment.totalRowsInDataset;
            }
          } else {
            this.store.updateProfile(assignment.profile.id, { selectedCsvRowIndex: nextRow });
          }
        } else if ((res.outcome === 'failed' || res.outcome === 'closed') && !succeededRowIds.has(res.row.id)) {
          this.store.updateCsvRow(res.row.id, { status: 'FAILED' });
        }

        const stepLabel = res.outcome === 'success' ? 'SUKSES'
          : res.outcome === 'closed' ? 'DITUTUP'
            : res.outcome === 'stopped' ? 'STOPPED' : 'GAGAL';

        this.profileStates = {
          ...this.profileStates,
          [res.profile.id]: {
            profileId: res.profile.id,
            profileName: res.profile.name,
            profileEmail: res.profile.googleEmail,
            phase: ok ? 'SUCCESS' : 'ERROR',
            stepLabel,
            lastDurationMs: res.durationMs,
            lastMessage: String(res.detail || '').slice(0, 90)
          }
        };
      }

      if (this.stoppedByUser && successCount === 0) {
        this.botMoodState = 'IDLE';
        this.lastMissionSummary = 'Dihentikan oleh user';
      } else if (successCount > 0) {
        if (globalMaxCompleted >= 0 && globalTotalRows > 0) {
          const nextGlobal = (globalMaxCompleted + 1 < globalTotalRows) ? globalMaxCompleted + 1 : 0;
          this.store.updateSettings({ currentCsvIndex: nextGlobal });
        }
        this.botMoodState = 'HAPPY';
        this.lastMissionSummary = `SUKSES (${successCount}/${results.length} profile) • Bot berhenti`;
        this.appendLog(
          'OK',
          `😄 MISI SUKSES (${successCount}/${results.length} profile)! Single-Run selesai, bot berhenti otomatis.`
        );
        for (const nextA of this.resolveAssignments()) {
          if (hasSapisidAuth(nextA.profile)) {
            this.prewarmPhotoForRow(nextA.row, nextA.profile);
          }
        }
      } else {
        this.botMoodState = 'SAD';
        this.lastMissionSummary = `GAGAL (0/${results.length} sukses) • Bot berhenti`;
        this.appendLog(
          'ERR',
          '😢 MISI GAGAL (semua profile gagal/form tutup)! Single-Run selesai, bot berhenti otomatis.'
        );
      }

      const shouldAutoSendReport =
        Boolean(this.store.getSettings().autoSendWaReport) &&
        results.length > 0 &&
        !(this.stoppedByUser && successCount === 0);

      if (shouldAutoSendReport) {
        setTimeout(() => {
          this.sendStatusReportViaWaWeb(false).catch(() => {});
        }, 450);
      }
    } catch (err) {
      this.botMoodState = 'SAD';
      this.lastMissionSummary = `ERROR • ${String(err?.message || 'Gagal').slice(0, 40)}`;
      this.appendLog('ERR', `😢 Error eksekusi misi: ${err?.message || 'Unknown error'}`);
    } finally {
      this.isWatcherArmedFast = false;
      this.isBurstRunning = false;
      this.store.updateSettings({ isWatcherArmed: false });
      this.scheduleBroadcast(true);
    }
  }

  setWaReportSender(fn) {
    this.waReportSender = typeof fn === 'function' ? fn : null;
  }

  async sendStatusReportViaWaWeb(isManualTest = false) {
    const settings = this.store.getSettings();
    const groupName = String(settings.autoSendWaGroupName || 'simulasi').trim() || 'simulasi';
    const rawFmt = String(settings.autoSendWaFormat || 'TEXT').toUpperCase();
    const format = (rawFmt === 'FILE' || rawFmt === 'BOTH') ? rawFmt : 'TEXT';

    if (!this.waReportSender) {
      const msg = 'Pengirim laporan WA Web belum siap.';
      this.appendLog('WARN', `[Auto-WA] ${msg}`);
      return { ok: false, message: msg };
    }
    if (!this.isWaWebConnected) {
      const msg = `WA Web belum login/terhubung. Laporan tidak terkirim ke grup "${groupName}".`;
      this.appendLog('WARN', `[Auto-WA] ${msg}`);
      return { ok: false, message: msg };
    }

    const entries = buildStatusEntries(this.store.getCsvDatasets(), this.store.getCsvRows());
    if (entries.length === 0) {
      const msg = 'Belum ada data berstatus SUKSES/GAGAL untuk dikirim ke WA Web.';
      if (isManualTest) this.appendLog('WARN', `[Auto-WA] ${msg}`);
      return { ok: false, message: msg };
    }

    const textContent = buildStatusDataContent(entries);
    const fileName = `laporan_status_data_${fmtStamp()}.txt`;
    const fileBase64 = Buffer.from(textContent, 'utf8').toString('base64');

    const fmtLabel = format === 'BOTH' ? 'Teks + File .txt' : format === 'FILE' ? 'File .txt' : 'Teks';
    this.appendLog('INFO', `[Auto-WA] ${isManualTest ? 'Tes kirim' : 'Mengirim otomatis'} laporan status (${fmtLabel}, ${entries.length} data) ke grup "${groupName}"...`);

    const res = await this.waReportSender({
      groupName,
      format,
      textContent,
      fileName,
      fileBase64
    });

    if (res?.ok) {
      this.appendLog('OK', `[Auto-WA] ${res.message || `Laporan terkirim ke grup "${groupName}".`}`);
    } else {
      this.appendLog('WARN', `[Auto-WA] ${res?.message || `Gagal mengirim laporan ke grup "${groupName}".`}`);
    }
    this.scheduleBroadcast(true);
    return res;
  }

  // CSV Helpers
  hasRecognizedCsvValues(parsedRows) {
    return parsedRows.some(
      (r) =>
        (r.email && r.email.trim()) ||
        (r.nama && r.nama.trim()) ||
        (r.nomor && r.nomor.trim()) ||
        (r.fotoKendaraan && r.fotoKendaraan.trim())
    );
  }

  importCsvText(fileName, text, options = {}) {
    const overwriteExisting = Boolean(options.overwriteExisting);
    const shouldBroadcast = options.broadcast !== false;
    const prewarm = options.prewarm !== false;
    const cleanName = String(fileName || 'data.csv').trim() || 'data.csv';

    const parsed = csvParser.parse(text);
    if (parsed.length === 0) {
      this.appendLog('ERR', `CSV '${cleanName}' kosong atau format kolom tidak valid.`);
      return { ok: false, count: 0, error: 'CSV kosong atau kurang dari 2 baris (butuh header + minimal 1 baris data).' };
    }
    if (options.strictHeaders && !this.hasRecognizedCsvValues(parsed)) {
      this.appendLog('ERR', `CSV '${cleanName}' ditolak: header kolom tidak dikenali (butuh EMAIL / NAMA / NOMOR / FOTO).`);
      return { ok: false, count: 0, error: 'Header kolom tidak dikenali (butuh minimal salah satu: EMAIL, NAMA, NOMOR / PLAT, FOTO KENDARAAN).' };
    }

    const existingList = this.store.getCsvDatasets();
    const existingMatch = overwriteExisting
      ? existingList.find((d) => String(d.name || '').trim().toLowerCase() === cleanName.toLowerCase())
      : null;

    let ds;
    let action;
    if (existingMatch) {
      ds = this.store.updateCsvDatasetRaw(existingMatch.id, cleanName, parsed);
      action = 'updated';
      this.appendLog('OK', `CSV diperbarui (${ds.name}): ${parsed.length} baris (assignment profile tetap aman).`);
    } else {
      ds = this.store.addCsvDataset(cleanName, parsed);
      action = 'created';
      const all = this.store.getCsvDatasets();
      this.appendLog('OK', `CSV ditambahkan (${ds.name}): ${parsed.length} baris siap (Total CSV: ${all.length}).`);
    }

    const allAfter = this.store.getCsvDatasets();
    const settings = this.store.getSettings();
    if (!settings.activeCsvDatasetId || allAfter.length === 1) {
      this.store.updateSettings({ activeCsvDatasetId: ds.id, currentCsvIndex: 0 });
    }
    this.store.updateSettings({ lastCsvFileName: ds.name });

    if (prewarm) {
      const prof = this.store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
      this.prewarmPhotoForRow(parsed[0], prof);
    }
    if (shouldBroadcast) {
      this.scheduleBroadcast(true);
    }
    return { ok: true, count: parsed.length, datasetId: ds.id, fileName: ds.name, action };
  }

  resolveCsvLinkAuth(authOption) {
    const raw = String(authOption ?? 'auto').trim();
    if (raw === 'public') return { cookieHeader: '', authMode: 'public' };
    if (raw && raw !== 'auto') {
      const prof = this.store.getProfileById(Number(raw));
      const ck = prof ? extractCookiesFromProfile(prof).fullCookieHeader : '';
      return { cookieHeader: ck, authMode: 'profile' };
    }
    // 'auto': pick first enabled profile with auth cookies, else any profile with cookies
    const profiles = this.store.getProfiles();
    const candidate =
      profiles.find((p) => p.isEnabledForBurst && hasSapisidAuth(p)) ||
      profiles.find((p) => hasSapisidAuth(p)) ||
      profiles.find((p) => p.capturedCookies && p.capturedCookies.trim()) ||
      null;
    const ck = candidate ? extractCookiesFromProfile(candidate).fullCookieHeader : '';
    return { cookieHeader: ck, authMode: 'auto' };
  }

  async inspectCsvLink(rawUrl, authOption = 'auto') {
    const { cookieHeader, authMode } = this.resolveCsvLinkAuth(authOption);
    this.appendLog('INFO', `Memeriksa link CSV / Google Drive: ${String(rawUrl || '').trim()}`);
    try {
      const result = await inspectCsvSource(rawUrl, cookieHeader, authMode);
      if (result.normalizedUrl) {
        this.store.updateSettings({ lastCsvImportUrl: result.normalizedUrl });
        this.scheduleBroadcast();
      }
      if (result.isFolder) {
        this.appendLog(
          'OK',
          `Folder '${result.folderName}': ditemukan ${result.files.length} file CSV/Sheet${result.skippedCount > 0 ? ` (${result.skippedCount} file non-CSV dilewati)` : ''}.`
        );
      }
      return { ok: true, ...result };
    } catch (err) {
      const msg = err?.message || 'Gagal memeriksa link CSV.';
      this.appendLog('ERR', `Impor CSV via link gagal: ${msg}`);
      return { ok: false, error: msg };
    }
  }

  async importCsvItemsFromLink({ items, sourceUrl, authOption = 'auto', overwriteExisting = true } = {}, onProgress) {
    const list = Array.isArray(items) ? items : [];
    if (list.length === 0) {
      return { ok: false, error: 'Tidak ada file yang dipilih.', imported: [], failed: [] };
    }
    if (sourceUrl && String(sourceUrl).trim()) {
      this.store.updateSettings({ lastCsvImportUrl: String(sourceUrl).trim() });
    }

    const { cookieHeader, authMode } = this.resolveCsvLinkAuth(authOption);
    const imported = [];
    const failed = [];
    let createdCount = 0;
    let updatedCount = 0;
    let firstDatasetId = 0;

    for (let i = 0; i < list.length; i++) {
      const item = list[i];
      const label = item.displayName || item.name || `File #${i + 1}`;
      if (typeof onProgress === 'function') {
        onProgress({ index: i + 1, total: list.length, fileName: label });
      }
      try {
        const downloaded = await downloadCsvItem(item, cookieHeader, authMode);
        const res = this.importCsvText(downloaded.fileName, downloaded.text, {
          overwriteExisting: Boolean(overwriteExisting),
          strictHeaders: true,
          broadcast: false,
          prewarm: list.length <= 3
        });
        if (res.ok) {
          imported.push({
            fileName: res.fileName,
            datasetId: res.datasetId,
            count: res.count,
            action: res.action
          });
          if (res.action === 'updated') updatedCount++;
          else createdCount++;
          if (!firstDatasetId) firstDatasetId = res.datasetId;
        } else {
          failed.push({ fileName: downloaded.fileName || label, error: res.error || 'Format CSV tidak valid.' });
        }
      } catch (err) {
        const msg = err?.message || 'Gagal mengunduh file.';
        this.appendLog('ERR', `Gagal impor '${label}': ${msg}`);
        failed.push({ fileName: label, error: msg });
      }
    }

    // Prewarm the currently active row once for large batches
    if (list.length > 3 && imported.length > 0) {
      const settings = this.store.getSettings();
      const rows = this.store.getCsvRowsForDataset(settings.activeCsvDatasetId || firstDatasetId);
      const prof = this.store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
      if (rows[settings.currentCsvIndex]) {
        this.prewarmPhotoForRow(rows[settings.currentCsvIndex], prof);
      }
    }

    if (imported.length > 0) {
      this.appendLog(
        'OK',
        `Selesai impor via link: ${imported.length} berhasil (${createdCount} baru, ${updatedCount} diperbarui)${failed.length > 0 ? `, ${failed.length} gagal` : ''}.`
      );
    }
    this.scheduleBroadcast(true);
    return {
      ok: imported.length > 0,
      createdCount,
      updatedCount,
      firstDatasetId,
      imported,
      failed,
      error: imported.length === 0 ? (failed[0]?.error || 'Semua file gagal diimpor.') : ''
    };
  }

  updateCsvDatasetFromText(datasetId, newName, rawText) {
    const parsed = csvParser.parse(rawText);
    if (parsed.length === 0) {
      this.appendLog('ERR', 'Edit CSV gagal: format kosong atau tidak valid.');
      return { ok: false, count: 0 };
    }
    const updated = this.store.updateCsvDatasetRaw(datasetId, newName, parsed);
    if (!updated) return { ok: false, count: 0 };
    const prof = this.store.getEnabledProfiles().find((p) => hasSapisidAuth(p));
    this.prewarmPhotoForRow(parsed[0], prof);
    this.appendLog('OK', `CSV '${updated.name}' diperbarui (${parsed.length} baris).`);
    this.scheduleBroadcast(true);
    return { ok: true, count: parsed.length };
  }

  getCsvDatasetRawText(datasetId) {
    const rows = this.store.getCsvRowsForDataset(datasetId);
    return csvParser.toCsvText(rows);
  }
}

module.exports = {
  AutomationCoordinator
};
