'use strict';

const fs = require('fs');
const path = require('path');
const { dialog, shell } = require('electron');

function pad(n, width = 2) {
  return String(n).padStart(width, '0');
}

function fmtDateTime(ms) {
  const d = new Date(ms || Date.now());
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

function fmtTimeMs(ms) {
  const d = new Date(ms || Date.now());
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

function fmtStamp() {
  const d = new Date();
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}-${pad(d.getMinutes())}-${pad(d.getSeconds())}`;
}

function getPlatformTag(appVersion = '') {
  const osTag = process.platform === 'linux' ? 'LINUX' : process.platform === 'darwin' ? 'MACOS' : 'WINDOWS';
  const ver = String(appVersion || '').trim();
  return ver ? `${osTag} v${ver}` : osTag;
}

function buildReportContent(reports, appVersion = '') {
  const okCount = reports.filter((r) => r.outcome === 'SUKSES').length;
  const lines = [
    '================================================================================',
    `LAPORAN SEMUA RESPON SERVER (SUKSES & GAGAL) - GFORM JOKI BY RICH (${getPlatformTag(appVersion)})`,
    `Waktu Generate : ${fmtDateTime(Date.now())}`,
    `Total Respon   : ${reports.length} (SUKSES: ${okCount} | GAGAL/NON-SUKSES: ${reports.length - okCount})`,
    '================================================================================',
    ''
  ];

  reports.forEach((e, idx) => {
    const dur = e.durationMs !== null && e.durationMs !== undefined ? ` | Durasi: ${e.durationMs} ms` : '';
    lines.push('--------------------------------------------------------------------------------');
    lines.push(`#${idx + 1} [${e.outcome}] | Profile: ${e.profileName} | Baris CSV: ${e.rowNumber}/${e.totalRows} | Waktu: ${fmtDateTime(e.timestamp)}${dur}`);
    lines.push(`Data CSV     : EMAIL=${e.email || ''} | NAMA=${e.nama || ''} | NOMOR=${e.nomor || ''}`);
    lines.push(`Tahap        : ${e.phase} (Percobaan ${e.attempt}/${e.maxAttempts})`);
    lines.push(`Request URL  : ${e.requestUrl || ''}`);
    lines.push(`Final URL    : ${e.finalUrl || ''}`);
    lines.push(`Respon Status: HTTP ${e.statusCode} ${e.statusText || ''}`.trim());
    lines.push(`Klasifikasi  : ${e.kind || ''}`);
    lines.push(`Detail       : ${e.detail || '-'}`);
    if (e.sentKeys) {
      lines.push(`Payload Keys : tok=${e.hasTok} tag=${e.hasTag} [${e.sentKeys}]`);
    }
    lines.push('--- RESPONSE HEADERS ---');
    lines.push(e.responseHeaders || '(kosong)');
    lines.push(`--- RESPONSE BODY LENGKAP (${(e.responseBody || '').length} chars) ---`);
    lines.push(e.responseBody || '(response body kosong)');
    lines.push(`--- AKHIR #${idx + 1} ---`);
    lines.push('');
  });
  return lines.join('\r\n');
}

function buildActivityLogContent(logs, settings, totalRows, appVersion = '') {
  const lines = [
    '================================================================================',
    `LOG KEGIATAN DETAIL BOT - GFORM JOKI BY RICH [${getPlatformTag(appVersion)}]`,
    `Waktu Generate : ${fmtDateTime(Date.now())}`,
    `Mode Spam      : ${settings.spamMode ? 'MODE NGENGKEL AKTIF' : 'MODE NGENGKEL NONAKTIF'}`,
    `Progress CSV   : ${Math.min(settings.currentCsvIndex || 0, totalRows)}/${totalRows} baris`,
    `Total Entri Log: ${logs.length} baris aktivitas`,
    '================================================================================',
    ''
  ];
  for (const entry of logs) {
    lines.push(`[${fmtTimeMs(entry.timestamp)}] [${entry.tag}] ${entry.message}`);
  }
  return lines.join('\r\n');
}

function buildStatusEntries(csvDatasets = [], csvRows = []) {
  const datasetNameMap = new Map();
  const datasetOrderMap = new Map();
  (csvDatasets || []).forEach((ds, idx) => {
    datasetNameMap.set(ds.id, ds.name);
    datasetOrderMap.set(ds.id, idx);
  });

  return (csvRows || [])
    .filter((row) => {
      const st = String(row.status || '').trim().toUpperCase();
      return st === 'SUCCESS' || st === 'FAILED';
    })
    .sort((a, b) => {
      const aOk = String(a.status || '').trim().toUpperCase() === 'SUCCESS' ? 0 : 1;
      const bOk = String(b.status || '').trim().toUpperCase() === 'SUCCESS' ? 0 : 1;
      if (aOk !== bOk) return aOk - bOk;
      const aOrder = datasetOrderMap.has(a.datasetId) ? datasetOrderMap.get(a.datasetId) : Number.MAX_SAFE_INTEGER;
      const bOrder = datasetOrderMap.has(b.datasetId) ? datasetOrderMap.get(b.datasetId) : Number.MAX_SAFE_INTEGER;
      if (aOrder !== bOrder) return aOrder - bOrder;
      return (a.rowIndex || 0) - (b.rowIndex || 0);
    })
    .map((row) => {
      const mappedName = datasetNameMap.get(row.datasetId);
      const csvName = mappedName && String(mappedName).trim()
        ? String(mappedName).trim()
        : (Number(row.datasetId) > 0 ? `CSV #${row.datasetId}` : '-');
      const isSuccess = String(row.status || '').trim().toUpperCase() === 'SUCCESS';
      const nama = String(row.nama || '').trim() || '-';
      const nomor = String(row.nomor || '').trim() || '-';
      return {
        rowId: row.id,
        csvName,
        nama,
        nomor,
        isSuccess,
        statusLabel: isSuccess ? 'SUKSES' : 'GAGAL'
      };
    });
}

function buildStatusDataContent(entries) {
  const suksesList = entries.filter((e) => e.isSuccess);
  const gagalList = entries.filter((e) => !e.isSuccess);
  const lines = [
    '================================================================================',
    'LAPORAN STATUS DATA (SUKSES & GAGAL) - GFORM JOKI BY RICH',
    `Waktu Generate : ${fmtDateTime(Date.now())}`,
    `Total Data     : ${entries.length} (SUKSES: ${suksesList.length} | GAGAL: ${gagalList.length})`,
    '================================================================================',
    ''
  ];

  lines.push(`--- SUKSES (${suksesList.length}) ---`);
  if (suksesList.length === 0) {
    lines.push('(tidak ada data)');
    lines.push('');
  } else {
    suksesList.forEach((item, idx) => {
      lines.push(`${idx + 1}. NAMA CSV     : ${item.csvName}`);
      lines.push(`   NAMA         : ${item.nama}`);
      lines.push(`   NO KENDARAAN : ${item.nomor}`);
      lines.push(`   STATUS       : ${item.statusLabel}`);
      lines.push('');
    });
  }

  lines.push(`--- GAGAL (${gagalList.length}) ---`);
  if (gagalList.length === 0) {
    lines.push('(tidak ada data)');
    lines.push('');
  } else {
    gagalList.forEach((item, idx) => {
      lines.push(`${idx + 1}. NAMA CSV     : ${item.csvName}`);
      lines.push(`   NAMA         : ${item.nama}`);
      lines.push(`   NO KENDARAAN : ${item.nomor}`);
      lines.push(`   STATUS       : ${item.statusLabel}`);
      lines.push('');
    });
  }

  return lines.join('\r\n');
}

async function exportTwoReportFiles({
  parentWindow,
  reports,
  activityLogs,
  settings,
  totalRows,
  csvDatasets = [],
  csvRows = [],
  mode = 'ALL',
  appVersion = ''
}) {
  const normalizedMode = (mode === 'STATUS_ONLY' || mode === 'LOGS_AND_REPORTS') ? mode : 'ALL';
  const includeStatus = normalizedMode === 'STATUS_ONLY' || normalizedMode === 'ALL';
  const includeReports = normalizedMode === 'LOGS_AND_REPORTS' || normalizedMode === 'ALL';
  const includeLogs = normalizedMode === 'LOGS_AND_REPORTS' || normalizedMode === 'ALL';

  const statusEntries = includeStatus ? buildStatusEntries(csvDatasets, csvRows) : [];
  const hasReports = includeReports && reports && reports.length > 0;
  const hasLogs = includeLogs && activityLogs && activityLogs.length > 0;

  if (!hasReports && !hasLogs && statusEntries.length === 0) {
    return { ok: false, reason: 'empty', mode: normalizedMode };
  }

  const dialogTitle = normalizedMode === 'STATUS_ONLY'
    ? 'Pilih Folder Tujuan Simpan Status Data (1 File)'
    : normalizedMode === 'LOGS_AND_REPORTS'
      ? 'Pilih Folder Tujuan Simpan Log & Respon (2 File)'
      : 'Pilih Folder Tujuan Simpan Laporan (3 File)';

  const pick = await dialog.showOpenDialog(parentWindow || undefined, {
    title: dialogTitle,
    properties: ['openDirectory', 'createDirectory']
  });
  if (pick.canceled || !pick.filePaths || pick.filePaths.length === 0) {
    return { ok: false, reason: 'canceled' };
  }

  const outDir = pick.filePaths[0];
  const stamp = fmtStamp();
  const saved = [];

  if (statusEntries.length > 0) {
    const file = path.join(outDir, `laporan_status_data_${stamp}.txt`);
    fs.writeFileSync(file, buildStatusDataContent(statusEntries), 'utf8');
    saved.push(file);
  }
  if (hasReports) {
    const file = path.join(outDir, `laporan_respon_server_${stamp}.txt`);
    fs.writeFileSync(file, buildReportContent(reports, appVersion), 'utf8');
    saved.push(file);
  }
  if (hasLogs) {
    const file = path.join(outDir, `log_kegiatan_bot_${stamp}.txt`);
    fs.writeFileSync(file, buildActivityLogContent(activityLogs, settings, totalRows, appVersion), 'utf8');
    saved.push(file);
  }

  if (saved.length > 0) {
    shell.openPath(outDir);
    return { ok: true, dir: outDir, files: saved, mode: normalizedMode };
  }
  return { ok: false, reason: 'empty', mode: normalizedMode };
}

module.exports = {
  fmtStamp,
  buildStatusEntries,
  buildStatusDataContent,
  exportTwoReportFiles
};
