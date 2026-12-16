'use strict';

// Self-contained preload script for the persistent WhatsApp Web <webview>.
// Runs in isolated world and communicates directly with Electron main process via ipcRenderer
// so link detection stays alive even when the main dashboard window is minimized to tray.
const { ipcRenderer } = require('electron');

(function initWaWebObserver() {
  if (globalThis.__gformWaPreloadInstalled) return;
  globalThis.__gformWaPreloadInstalled = true;

  let seenMainUrls = Object.create(null);
  let paneFirstSeenAt = 0;
  let baselinePaneUrls = Object.create(null);
  let seenPaneUrls = Object.create(null);
  let scanTimer = null;
  let lastLoggedIn = null;
  let lastDetail = '';

  function detectLoginState() {
    const loggedIn = Boolean(
      document.querySelector('#pane-side') ||
      document.querySelector('[data-testid="chat-list"]') ||
      document.querySelector('[data-icon="new-chat-outline"]') ||
      document.querySelector('[data-icon="chats-filled"]')
    );
    const detail = loggedIn
      ? 'Terhubung & memantau chat'
      : (document.querySelector('canvas[aria-label], [data-testid="qrcode"]')
          ? 'Siap scan QR / kode tautan'
          : 'Memuat WhatsApp Web...');

    if (loggedIn !== lastLoggedIn || detail !== lastDetail) {
      lastLoggedIn = loggedIn;
      lastDetail = detail;
      try {
        ipcRenderer.send('wa-web:status', { loggedIn, detail });
      } catch {
        // ignore IPC failure during teardown
      }
    }
    return loggedIn;
  }

  function extractRowSender(el) {
    try {
      const main = el.closest('#main');
      if (main) {
        const hdr = main.querySelector('header span[title], header [dir="auto"]');
        if (hdr && hdr.textContent) return hdr.textContent.trim().slice(0, 40);
        return 'Chat WA Web';
      }
      const row = el.closest('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]');
      if (row) {
        const titleEl = row.querySelector('span[title]');
        if (titleEl && titleEl.getAttribute('title')) {
          return titleEl.getAttribute('title').trim().slice(0, 40);
        }
      }
    } catch {
      // ignore
    }
    return 'WA Web';
  }

  function isValidFullUrl(rawUrl, fullText, matchEnd) {
    if (!rawUrl || typeof rawUrl !== 'string') return false;
    const url = rawUrl.trim();
    if (url.includes('…') || url.includes('...')) return false;
    if (fullText && typeof matchEnd === 'number' && matchEnd < fullText.length) {
      const tail = fullText.slice(matchEnd);
      if (tail.startsWith('…') || tail.startsWith('...')) return false;
    }
    return /^https?:\/\//i.test(url);
  }

  function collectUrlsFromRoot(root, isPaneSide) {
    if (!root) return [];
    const collected = [];
    const seenInPass = Object.create(null);
    const urlRegex = /https?:\/\/[^\s<>"')]+/gi;

    function pushUnique(url, sender) {
      if (seenInPass[url]) return;
      seenInPass[url] = true;
      collected.push({ url, sender });
    }

    const anchors = root.querySelectorAll('a[href]');
    for (let i = 0; i < anchors.length; i++) {
      const href = (anchors[i].getAttribute('href') || anchors[i].href || '').trim();
      const clean = href.replace(/[),.;]+$/, '');
      if (isValidFullUrl(clean)) {
        pushUnique(clean, extractRowSender(anchors[i]));
      }
    }

    const selector = isPaneSide
      ? '[data-testid="cell-frame-secondary"] span[title], [data-testid="cell-frame-secondary"] span, [role="gridcell"] span[title], [role="gridcell"] span[dir="ltr"], [role="gridcell"] span[dir="auto"], [role="listitem"] span[title], [role="listitem"] span[dir="ltr"], [role="listitem"] span[dir="auto"], [role="row"] span[title], [role="row"] span[dir="ltr"], [role="row"] span[dir="auto"]'
      : '.selectable-text, [data-testid="msg-container"] span[dir="ltr"], [data-testid="msg-container"] span[dir="auto"]';

    const textNodes = root.querySelectorAll(selector);
    for (let j = 0; j < textNodes.length; j++) {
      const node = textNodes[j];
      const titleVal = isPaneSide ? (node.getAttribute('title') || '') : '';
      const txt = titleVal || node.textContent || node.innerText || '';
      if (!txt || !txt.includes('http')) continue;

      urlRegex.lastIndex = 0;
      let m;
      while ((m = urlRegex.exec(txt)) !== null) {
        const raw = m[0].replace(/[),.;]+$/, '');
        if (isValidFullUrl(raw, txt, urlRegex.lastIndex)) {
          pushUnique(raw, extractRowSender(node));
        }
      }
    }
    return collected;
  }

  function isFormCandidate(url) {
    const low = url.toLowerCase();
    if (low.includes('forms.gle/')) {
      const idx = low.indexOf('forms.gle/') + 'forms.gle/'.length;
      const slug = low.slice(idx).split(/[?#]/)[0];
      return slug.length >= 6;
    }
    return low.includes('docs.google.com/forms/');
  }

  function reportCandidate(item, mapRef) {
    const now = Date.now();
    const prev = mapRef[item.url] || 0;
    if (now - prev < 30000) return false;
    mapRef[item.url] = now;
    try {
      ipcRenderer.send('wa-web:link', { url: item.url, sender: item.sender || 'WA Web' });
    } catch {
      // ignore
    }
    return true;
  }

  function scanWaDom(allowExistingMain) {
    if (!detectLoginState()) return;

    const mainEl = document.querySelector('#main');
    if (mainEl) {
      const mainItems = collectUrlsFromRoot(mainEl, false);
      const formMain = mainItems.filter((it) => isFormCandidate(it.url));
      const listToUse = formMain.length > 0 ? formMain : mainItems;
      if (listToUse.length > 0) {
        const newest = listToUse[listToUse.length - 1];
        if (allowExistingMain || !seenMainUrls[newest.url]) {
          reportCandidate(newest, seenMainUrls);
        }
      }
    }

    const paneEl = document.querySelector('#pane-side');
    if (paneEl) {
      const chatRows = paneEl.querySelectorAll('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]');
      if (chatRows.length > 0 && paneFirstSeenAt === 0) {
        paneFirstSeenAt = Date.now();
      }
      const paneItems = collectUrlsFromRoot(paneEl, true);
      if (paneFirstSeenAt === 0 || (Date.now() - paneFirstSeenAt) < 2500) {
        for (let i = 0; i < paneItems.length; i++) {
          baselinePaneUrls[paneItems[i].url] = true;
        }
      } else {
        for (let j = paneItems.length - 1; j >= 0; j--) {
          const item = paneItems[j];
          if (baselinePaneUrls[item.url]) continue;
          baselinePaneUrls[item.url] = true;
          if (isFormCandidate(item.url)) {
            reportCandidate(item, seenPaneUrls);
            break;
          }
        }
      }
    }
  }

  function scheduleScan() {
    if (scanTimer) return;
    scanTimer = setTimeout(() => {
      scanTimer = null;
      scanWaDom(false);
    }, 60);
  }

  function attachObserver() {
    try {
      if (document.body) {
        const obs = new MutationObserver(() => scheduleScan());
        obs.observe(document.body, { childList: true, subtree: true, characterData: true });
      }
    } catch {
      // ignore
    }
    setInterval(() => scanWaDom(false), 1000);
    scanWaDom(false);
  }

  ipcRenderer.on('wa-web:clear-and-scan', () => {
    seenMainUrls = Object.create(null);
    scanWaDom(true);
  });

  ipcRenderer.on('wa-web:reset-baseline', () => {
    seenMainUrls = Object.create(null);
    seenPaneUrls = Object.create(null);
    baselinePaneUrls = Object.create(null);
    paneFirstSeenAt = 0;
  });

  if (document.readyState === 'loading') {
    window.addEventListener('DOMContentLoaded', attachObserver, { once: true });
  } else {
    attachObserver();
  }
})();
