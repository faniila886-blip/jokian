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

  // --- Auto-send Status Data report to a WA Web group ---
  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function clickElement(el) {
    if (!el) return false;
    try {
      const target = el.closest('button, [role="button"], [role="listitem"], [role="row"]') || el;
      const rect = target.getBoundingClientRect();
      const opts = {
        bubbles: true,
        cancelable: true,
        view: window,
        clientX: rect.left + Math.max(1, rect.width / 2),
        clientY: rect.top + Math.max(1, rect.height / 2)
      };
      target.dispatchEvent(new MouseEvent('mousedown', opts));
      target.dispatchEvent(new MouseEvent('mouseup', opts));
      target.click();
      return true;
    } catch {
      try {
        el.click();
        return true;
      } catch {
        return false;
      }
    }
  }

  function normalizeText(s) {
    return String(s || '').replace(/\s+/g, ' ').trim().toLowerCase();
  }

  function getOpenChatTitle() {
    const header = document.querySelector('#main header');
    if (!header) return '';
    const titleEl = header.querySelector('span[title], [data-testid="conversation-info-header-chat-title"]');
    return titleEl ? (titleEl.getAttribute('title') || titleEl.textContent || '').trim() : '';
  }

  function findChatRowByName(groupName) {
    const target = normalizeText(groupName);
    if (!target) return null;
    const pane = document.querySelector('#pane-side');
    if (!pane) return null;
    const titleNodes = pane.querySelectorAll('span[title]');
    let partialMatch = null;
    for (let i = 0; i < titleNodes.length; i++) {
      const node = titleNodes[i];
      const title = normalizeText(node.getAttribute('title'));
      if (!title) continue;
      const row = node.closest('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]') || node;
      if (title === target) return row;
      if (!partialMatch && title.includes(target)) partialMatch = row;
    }
    return partialMatch;
  }

  function clearAndInsertText(el, text) {
    if (!el) return;
    el.focus();
    try {
      const sel = window.getSelection();
      const range = document.createRange();
      range.selectNodeContents(el);
      sel.removeAllRanges();
      sel.addRange(range);
      document.execCommand('delete', false, null);
    } catch {
      // ignore
    }
    try {
      document.execCommand('insertText', false, text);
    } catch {
      // ignore
    }
    el.dispatchEvent(new InputEvent('input', { bubbles: true, data: text, inputType: 'insertText' }));
  }

  async function openGroupChat(groupName) {
    const target = normalizeText(groupName);
    if (!target) return { ok: false, message: 'Nama grup WA kosong.' };

    // Already open?
    const currentTitle = normalizeText(getOpenChatTitle());
    if (currentTitle && (currentTitle === target || currentTitle.includes(target))) {
      return { ok: true };
    }

    // Try visible chat list first
    let row = findChatRowByName(groupName);
    if (row) {
      clickElement(row);
      await sleep(750);
      if (document.querySelector('#main footer')) return { ok: true };
    }

    // Use search input in sidebar
    const searchSelectors = [
      '#side [contenteditable="true"][data-tab="3"]',
      '[data-testid="chat-list-search"]',
      '#side div[contenteditable="true"][role="textbox"]',
      '#side div[contenteditable="true"]'
    ];
    let searchEl = null;
    for (const sel of searchSelectors) {
      const candidate = document.querySelector(sel);
      if (candidate) {
        searchEl = candidate;
        break;
      }
    }
    if (!searchEl) {
      return { ok: false, message: `Grup "${groupName}" tidak terlihat & kolom pencarian WA tidak ditemukan.` };
    }

    clearAndInsertText(searchEl, groupName);

    const deadline = Date.now() + 2800;
    while (Date.now() < deadline) {
      await sleep(250);
      row = findChatRowByName(groupName);
      if (row) break;
    }

    if (!row) {
      clearAndInsertText(searchEl, '');
      return { ok: false, message: `Grup "${groupName}" tidak ditemukan di daftar chat WA Web.` };
    }

    clickElement(row);

    const openDeadline = Date.now() + 3000;
    while (Date.now() < openDeadline) {
      await sleep(200);
      const t = normalizeText(getOpenChatTitle());
      const hasComposer = Boolean(document.querySelector('#main footer div[contenteditable="true"]'));
      if (hasComposer && (t === target || t.includes(target) || Date.now() > openDeadline - 800)) {
        break;
      }
    }

    // Clear search box quietly if still filled
    try {
      const cancelSearch = document.querySelector('#side button[aria-label*="Cancel" i], #side button[aria-label*="Batal" i], #side span[data-icon="x-alt"]');
      if (cancelSearch) clickElement(cancelSearch);
    } catch {
      // ignore
    }

    await sleep(300);
    return document.querySelector('#main')
      ? { ok: true }
      : { ok: false, message: `Gagal membuka chat grup "${groupName}".` };
  }

  function findFooterComposer() {
    const selectors = [
      '#main footer div[contenteditable="true"][role="textbox"]',
      '#main footer [data-testid="conversation-compose-box-input"]',
      '#main footer div[contenteditable="true"]'
    ];
    for (const sel of selectors) {
      const el = document.querySelector(sel);
      if (el) return el;
    }
    return null;
  }

  function findSendButton(preferOutsideFooter) {
    const selectors = [
      '[data-testid="send"]',
      'button[data-testid="compose-btn-send"]',
      'button[aria-label*="Send" i]',
      'button[aria-label*="Kirim" i]',
      '[role="button"][aria-label*="Send" i]',
      '[role="button"][aria-label*="Kirim" i]',
      'span[data-icon="send"]',
      'span[data-icon="wds-ic-send-filled"]'
    ];
    if (preferOutsideFooter) {
      const footer = document.querySelector('#main footer');
      for (const sel of selectors) {
        const nodes = document.querySelectorAll(sel);
        for (let i = 0; i < nodes.length; i++) {
          const n = nodes[i];
          if (footer && footer.contains(n)) continue;
          const rect = n.getBoundingClientRect();
          if (rect.width > 0 && rect.height > 0) return n;
        }
      }
    }
    const footerRoot = document.querySelector('#main footer') || document;
    for (const sel of selectors) {
      const n = footerRoot.querySelector(sel);
      if (n) {
        const rect = n.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) return n;
      }
    }
    return null;
  }

  async function sendTextMessage(textContent) {
    const composer = findFooterComposer();
    if (!composer) return { ok: false, message: 'Kolom pesan WA Web tidak ditemukan.' };

    composer.focus();
    await sleep(120);

    // Prefer synthetic paste so multiline text stays in one message bubble
    let inserted = false;
    try {
      const dt = new DataTransfer();
      dt.setData('text/plain', textContent);
      const pasteEvent = new ClipboardEvent('paste', {
        clipboardData: dt,
        bubbles: true,
        cancelable: true
      });
      composer.dispatchEvent(pasteEvent);
      await sleep(220);
      if ((composer.textContent || '').trim().length > 0) inserted = true;
    } catch {
      inserted = false;
    }

    if (!inserted) {
      const lines = String(textContent || '').split(/\r?\n/);
      for (let i = 0; i < lines.length; i++) {
        if (lines[i]) {
          try {
            document.execCommand('insertText', false, lines[i]);
          } catch {
            // ignore
          }
        }
        if (i < lines.length - 1) {
          composer.dispatchEvent(new KeyboardEvent('keydown', {
            key: 'Enter',
            code: 'Enter',
            keyCode: 13,
            which: 13,
            shiftKey: true,
            bubbles: true,
            cancelable: true
          }));
        }
      }
      composer.dispatchEvent(new InputEvent('input', { bubbles: true }));
    }

    await sleep(320);
    const sendBtn = findSendButton(false);
    if (sendBtn) {
      clickElement(sendBtn);
    } else {
      composer.dispatchEvent(new KeyboardEvent('keydown', {
        key: 'Enter',
        code: 'Enter',
        keyCode: 13,
        which: 13,
        bubbles: true,
        cancelable: true
      }));
    }

    await sleep(600);
    return { ok: true };
  }

  function pickDocumentFileInput() {
    const inputs = Array.from(document.querySelectorAll('input[type="file"]'));
    if (inputs.length === 0) return null;
    // Prefer input accepting documents / wildcard over image-only input
    const wildcard = inputs.find((inp) => {
      const acc = String(inp.getAttribute('accept') || '').trim().toLowerCase();
      return !acc || acc === '*/*' || acc === '*' || acc.includes('text/') || acc.includes('.txt');
    });
    if (wildcard) return wildcard;
    const nonMediaOnly = inputs.find((inp) => {
      const acc = String(inp.getAttribute('accept') || '').trim().toLowerCase();
      return !(acc.includes('image/') && !acc.includes('*'));
    });
    return nonMediaOnly || inputs[0];
  }

  function base64ToUint8Array(b64) {
    const bin = atob(b64 || '');
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  async function waitForPreviewAndSend(timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      await sleep(250);
      const sendBtn = findSendButton(true);
      if (sendBtn) {
        await sleep(350);
        clickElement(sendBtn);
        await sleep(600);
        return true;
      }
    }
    return false;
  }

  async function sendFileMessage(fileName, fileBase64) {
    const bytes = base64ToUint8Array(fileBase64);
    const file = new File([bytes], fileName || 'laporan_status_data.txt', {
      type: 'text/plain;charset=utf-8'
    });
    const dt = new DataTransfer();
    dt.items.add(file);

    // Strategy 1: open attach menu and inject into document input[type="file"]
    const attachSelectors = [
      '#main footer button[aria-label*="Attach" i]',
      '#main footer button[aria-label*="Lampirkan" i]',
      '#main footer button[title*="Attach" i]',
      '#main footer button[title*="Lampirkan" i]',
      '#main footer span[data-icon="plus"]',
      '#main footer span[data-icon="plus-rounded"]',
      '#main footer span[data-icon="clip"]',
      '#main footer span[data-icon="attach-menu-plus"]'
    ];
    let fileInput = pickDocumentFileInput();
    if (!fileInput) {
      for (const sel of attachSelectors) {
        const btn = document.querySelector(sel);
        if (btn) {
          clickElement(btn);
          await sleep(450);
          break;
        }
      }
      fileInput = pickDocumentFileInput();
    } else {
      // Ensure attach menu opens if needed for fresh document input
      for (const sel of attachSelectors) {
        const btn = document.querySelector(sel);
        if (btn) {
          clickElement(btn);
          await sleep(450);
          break;
        }
      }
      fileInput = pickDocumentFileInput() || fileInput;
    }

    if (fileInput) {
      try {
        fileInput.files = dt.files;
        fileInput.dispatchEvent(new Event('input', { bubbles: true }));
        fileInput.dispatchEvent(new Event('change', { bubbles: true }));
        if (await waitForPreviewAndSend(4000)) {
          return { ok: true };
        }
      } catch {
        // fall through to drag-drop strategy
      }
    }

    // Strategy 2: synthetic drag & drop onto #main chat pane
    const mainEl = document.querySelector('#main');
    if (mainEl) {
      try {
        mainEl.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: dt }));
        mainEl.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt }));
        mainEl.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
        if (await waitForPreviewAndSend(3500)) {
          return { ok: true };
        }
      } catch {
        // ignore
      }
    }

    return { ok: false, message: 'Gagal melampirkan file .txt di WA Web (tombol lampiran/kirim tidak merespons).' };
  }

  let reportSendBusy = false;
  ipcRenderer.on('wa-web:send-report', async (_ev, payload) => {
    const requestId = payload?.requestId || '';
    const reply = (res) => {
      try {
        ipcRenderer.send('wa-web:send-report-result', { requestId, ...res });
      } catch {
        // ignore
      }
    };

    if (!detectLoginState()) {
      reply({ ok: false, sentText: false, sentFile: false, message: 'WA Web belum login.' });
      return;
    }
    if (reportSendBusy) {
      reply({ ok: false, sentText: false, sentFile: false, message: 'Pengiriman laporan WA sebelumnya masih berlangsung.' });
      return;
    }

    reportSendBusy = true;
    try {
      const groupName = String(payload?.groupName || 'simulasi').trim();
      const format = String(payload?.format || 'TEXT').toUpperCase();
      const wantText = format === 'TEXT' || format === 'BOTH';
      const wantFile = format === 'FILE' || format === 'BOTH';

      const openRes = await openGroupChat(groupName);
      if (!openRes.ok) {
        reply({ ok: false, sentText: false, sentFile: false, message: openRes.message });
        return;
      }

      let sentText = false;
      let sentFile = false;
      const errors = [];

      if (wantText) {
        const tr = await sendTextMessage(payload?.textContent || '');
        if (tr.ok) sentText = true;
        else errors.push(tr.message);
      }

      if (wantFile) {
        if (sentText) await sleep(500);
        const fr = await sendFileMessage(payload?.fileName || 'laporan_status_data.txt', payload?.fileBase64 || '');
        if (fr.ok) sentFile = true;
        else errors.push(fr.message);
      }

      const ok = (wantText ? sentText : true) && (wantFile ? sentFile : true) && (sentText || sentFile);
      const parts = [];
      if (sentText) parts.push('teks');
      if (sentFile) parts.push('file .txt');
      const msg = ok
        ? `Terkirim (${parts.join(' + ')}) ke grup "${groupName}".`
        : (errors.join(' | ') || `Gagal mengirim laporan ke grup "${groupName}".`);

      reply({ ok, sentText, sentFile, message: msg });
    } catch (err) {
      reply({ ok: false, sentText: false, sentFile: false, message: String(err?.message || 'Error mengirim ke WA Web') });
    } finally {
      reportSendBusy = false;
    }
  });

  if (document.readyState === 'loading') {
    window.addEventListener('DOMContentLoaded', attachObserver, { once: true });
  } else {
    attachObserver();
  }
})();
