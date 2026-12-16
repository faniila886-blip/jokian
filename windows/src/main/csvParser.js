'use strict';

function detectDelimiter(text) {
  const firstLine = String(text || '')
    .split(/\r?\n/)
    .find((line) => line.trim().length > 0) || '';
  let commaCount = 0;
  let semiCount = 0;
  let tabCount = 0;
  let inQuotes = false;
  for (let i = 0; i < firstLine.length; i++) {
    const ch = firstLine[i];
    if (ch === '"') inQuotes = !inQuotes;
    else if (!inQuotes && ch === ',') commaCount++;
    else if (!inQuotes && ch === ';') semiCount++;
    else if (!inQuotes && ch === '\t') tabCount++;
  }
  if (semiCount > commaCount && semiCount >= tabCount) return ';';
  if (tabCount > commaCount && tabCount > semiCount) return '\t';
  return ',';
}

function parse(text) {
  const cleanText = String(text || '').replace(/^\uFEFF/, '');
  const delimiter = detectDelimiter(cleanText);
  const rawRows = [];
  let row = [];
  let field = '';
  let inQuotes = false;

  for (let i = 0; i < cleanText.length; i++) {
    const ch = cleanText[i];
    const next = i + 1 < cleanText.length ? cleanText[i + 1] : '';
    if (inQuotes) {
      if (ch === '"' && next === '"') {
        field += '"';
        i++;
      } else if (ch === '"') {
        inQuotes = false;
      } else {
        field += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === delimiter) {
      row.push(field.trim());
      field = '';
    } else if (ch === '\r' && next === '\n') {
      row.push(field.trim());
      if (row.some((v) => v.length > 0)) rawRows.push(row);
      row = [];
      field = '';
      i++;
    } else if (ch === '\n' || ch === '\r') {
      row.push(field.trim());
      if (row.some((v) => v.length > 0)) rawRows.push(row);
      row = [];
      field = '';
    } else {
      field += ch;
    }
  }
  if (field.length > 0 || row.length > 0) {
    row.push(field.trim());
    if (row.some((v) => v.length > 0)) rawRows.push(row);
  }

  if (rawRows.length < 2) return [];
  const headers = rawRows[0].map((h) => h.trim().toUpperCase());

  function findCol(values, candidates) {
    for (const cand of candidates) {
      const idx = headers.findIndex((h) => h === cand.toUpperCase());
      if (idx >= 0 && idx < values.length) return values[idx].trim();
    }
    for (const cand of candidates) {
      const idx = headers.findIndex((h) => h.includes(cand.toUpperCase()));
      if (idx >= 0 && idx < values.length) return values[idx].trim();
    }
    return '';
  }

  return rawRows.slice(1).map((values, idx) => ({
    rowIndex: idx,
    email: findCol(values, ['EMAIL']),
    nama: findCol(values, ['NAMA']),
    nomor: findCol(values, ['NOMOR', 'NO KENDARAAN', 'PLAT']),
    fotoKendaraan: findCol(values, ['FOTO KENDARAAN', 'FOTO', 'IMAGE']),
    status: 'PENDING'
  }));
}

function escapeCsvField(value) {
  const trimmed = String(value || '').trim();
  if (trimmed.includes(',') || trimmed.includes('"') || trimmed.includes('\n') || trimmed.includes('\r')) {
    return `"${trimmed.replace(/"/g, '""')}"`;
  }
  return trimmed;
}

function toCsvText(rows) {
  const lines = ['EMAIL,NAMA,NOMOR,FOTO KENDARAAN'];
  const sorted = [...(rows || [])].sort((a, b) => a.rowIndex - b.rowIndex);
  for (const r of sorted) {
    lines.push([
      escapeCsvField(r.email),
      escapeCsvField(r.nama),
      escapeCsvField(r.nomor),
      escapeCsvField(r.fotoKendaraan)
    ].join(','));
  }
  return lines.join('\n') + '\n';
}

module.exports = {
  parse,
  toCsvText
};
