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

function buildReportContent(reports) {
  const okCount = reports.filter((r) => r.outcome === 'SUKSES').length;
  const lines = [
    '================================================================================',
    'LAPORAN SEMUA RESPON SERVER (SUKSES & GAGAL) - GFORM JOKI BY RICH (WINDOWS)',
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

function buildActivityLogContent(logs, settings, totalRows) {
  const lines = [
    '================================================================================',
    'LOG KEGIATAN DETAIL BOT - GFORM JOKI BY RICH (WA: 085155369470) [WINDOWS]',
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

async function exportTwoReportFiles({ parentWindow, reports, activityLogs, settings, totalRows }) {
  if ((!reports || reports.length === 0) && (!activityLogs || activityLogs.length === 0)) {
    return { ok: false, reason: 'empty' };
  }

  const pick = await dialog.showOpenDialog(parentWindow || undefined, {
    title: 'Pilih Folder Tujuan Simpan Laporan (2 File)',
    properties: ['openDirectory', 'createDirectory']
  });
  if (pick.canceled || !pick.filePaths || pick.filePaths.length === 0) {
    return { ok: false, reason: 'canceled' };
  }

  const outDir = pick.filePaths[0];
  const stamp = fmtStamp();
  const saved = [];

  if (reports && reports.length > 0) {
    const file = path.join(outDir, `laporan_respon_server_${stamp}.txt`);
    fs.writeFileSync(file, buildReportContent(reports), 'utf8');
    saved.push(file);
  }
  if (activityLogs && activityLogs.length > 0) {
    const file = path.join(outDir, `log_kegiatan_bot_${stamp}.txt`);
    fs.writeFileSync(file, buildActivityLogContent(activityLogs, settings, totalRows), 'utf8');
    saved.push(file);
  }

  if (saved.length > 0) {
    shell.openPath(outDir);
    return { ok: true, dir: outDir, files: saved };
  }
  return { ok: false, reason: 'empty' };
}

module.exports = {
  exportTwoReportFiles
};
