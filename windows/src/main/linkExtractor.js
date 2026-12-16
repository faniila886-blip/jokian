'use strict';

const GENERIC_URL_PATTERN = /(https?:\/\/[\w\-._~:/?#[\]@!$&'()*+,;=%]+)/gi;
const FORMS_GLE_PATTERN = /(?:https?:\/\/)?(forms\.gle\/[A-Za-z0-9_-]+|docs\.google\.com\/forms\/[^\s<>"'()]+)/gi;

function isTruncatedByEllipsis(text, matchEnd) {
  if (matchEnd >= text.length) return false;
  const tail = text.slice(matchEnd);
  return tail.startsWith('…') || tail.startsWith('...');
}

function trimTrailingPunct(str) {
  return String(str || '').replace(/[.,)\];"']+$/g, '');
}

function extractUrls(text) {
  if (!text || typeof text !== 'string' || !text.trim()) return [];
  GENERIC_URL_PATTERN.lastIndex = 0;
  const results = new Set();
  let m;
  while ((m = GENERIC_URL_PATTERN.exec(text)) !== null) {
    if (isTruncatedByEllipsis(text, GENERIC_URL_PATTERN.lastIndex)) continue;
    const raw = trimTrailingPunct(m[1]);
    if (!raw || raw.endsWith('…')) continue;
    if (/^https?:\/\//i.test(raw)) {
      results.add(raw);
    }
  }
  return Array.from(results);
}

function extractGoogleFormLinks(text) {
  if (!text || typeof text !== 'string' || !text.trim()) return [];
  FORMS_GLE_PATTERN.lastIndex = 0;
  const results = new Set();
  let m;
  while ((m = FORMS_GLE_PATTERN.exec(text)) !== null) {
    if (isTruncatedByEllipsis(text, FORMS_GLE_PATTERN.lastIndex)) continue;
    const matched = trimTrailingPunct(m[0]);
    if (!matched || matched.endsWith('…')) continue;
    const normalized = /^https?:\/\//i.test(matched) ? matched : `https://${matched}`;
    const low = normalized.toLowerCase();
    if (low.includes('forms.gle/')) {
      const idx = low.indexOf('forms.gle/') + 'forms.gle/'.length;
      const slug = normalized.slice(idx).split(/[?#]/)[0];
      if (slug.length < 6) continue;
    }
    results.add(normalized);
  }
  return Array.from(results);
}

function isGoogleFormLink(url) {
  const low = String(url || '').toLowerCase();
  return low.includes('forms.gle/') || low.includes('docs.google.com/forms/');
}

module.exports = {
  extractUrls,
  extractGoogleFormLinks,
  isGoogleFormLink
};
