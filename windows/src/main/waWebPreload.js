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

  function clickElement(el, keepExactTarget = false) {
    if (!el) return false;
    try {
      const target = keepExactTarget
        ? el
        : (el.closest('[data-testid="cell-frame-container"], [role="gridcell"], button, [role="button"], [role="listitem"], [role="row"]') || el);
      try {
        if (typeof target.scrollIntoView === 'function') {
          target.scrollIntoView({ block: 'center', inline: 'nearest' });
        }
      } catch {
        // ignore
      }
      // Strictly fire ONE click action (never both dispatchEvent('click') AND target.click()!)
      const rect = target.getBoundingClientRect();
      const cx = rect.left + Math.max(1, rect.width / 2);
      const cy = rect.top + Math.max(1, rect.height / 2);
      const common = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1 };
      try { target.dispatchEvent(new PointerEvent('pointerdown', { ...common, pointerId: 1, pointerType: 'mouse', isPrimary: true })); } catch { /* ignore */ }
      target.dispatchEvent(new MouseEvent('mousedown', common));
      try { target.dispatchEvent(new PointerEvent('pointerup', { ...common, buttons: 0, pointerId: 1, pointerType: 'mouse', isPrimary: true })); } catch { /* ignore */ }
      target.dispatchEvent(new MouseEvent('mouseup', { ...common, buttons: 0 }));
      target.dispatchEvent(new MouseEvent('click', { ...common, buttons: 0 }));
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

  function clickOnce(el) {
    if (!el) return false;
    const target = el.closest('button, [role="button"]') || el;
    try {
      if (typeof target.click === 'function') {
        target.click();
        return true;
      }
    } catch {
      // fall back to single synthetic click
    }
    return clickElement(target, true);
  }

  function normalizeText(s) {
    return String(s || '').replace(/\s+/g, ' ').trim().toLowerCase();
  }

  function isLikelySubtitleText(raw) {
    const t = normalizeText(raw);
    if (!t) return true;
    if (
      t.includes('click here for') ||
      t.includes('klik di sini untuk') ||
      t.includes('tap here for') ||
      t.includes('ketuk di sini untuk') ||
      t.includes('last seen') ||
      t.includes('terakhir dilihat') ||
      t === 'online' ||
      t === 'typing...' ||
      t === 'mengetik...' ||
      t.includes('typing…') ||
      t.includes('mengetik…') ||
      t.includes('recording audio') ||
      t.includes('merekam audio')
    ) {
      return true;
    }
    return false;
  }

  function getOpenChatTitle() {
    const header = document.querySelector('#main header');
    if (!header) return '';

    const exactSelectors = [
      '[data-testid="conversation-info-header-chat-title"]',
      'div[role="button"] span[dir="auto"][title]',
      'div[role="button"] span[dir="auto"]'
    ];
    for (const sel of exactSelectors) {
      const nodes = header.querySelectorAll(sel);
      for (let i = 0; i < nodes.length; i++) {
        const el = nodes[i];
        const raw = (el.getAttribute('title') || el.textContent || '').trim();
        if (raw && !isLikelySubtitleText(raw)) return raw;
      }
    }

    const fallbackNodes = header.querySelectorAll('span[title], h1, h2');
    for (let i = 0; i < fallbackNodes.length; i++) {
      const el = fallbackNodes[i];
      const raw = (el.getAttribute('title') || el.textContent || '').trim();
      if (raw && !isLikelySubtitleText(raw)) return raw;
    }
    return '';
  }

  function isTitleMatch(actualTitle, targetGroupName, strictExact = false) {
    const actual = normalizeText(actualTitle);
    const target = normalizeText(targetGroupName);
    if (!actual || !target) return false;
    if (actual === target) return true;
    if (strictExact) return false;
    return target.length >= 2 && actual.includes(target);
  }

  function isOpenChatMatching(groupName) {
    const curTitle = getOpenChatTitle();
    return isTitleMatch(curTitle, groupName, false);
  }

  function extractRowTitleCandidate(row) {
    if (!row) return null;
    // Prefer dedicated chat-title container so message previews are never matched
    const explicitTitle = row.querySelector(
      '[data-testid="cell-frame-title"] span[title], [data-testid="cell-frame-title"] span[dir="auto"], [data-testid="cell-frame-title"]'
    );
    if (explicitTitle) {
      const text = (explicitTitle.getAttribute('title') || explicitTitle.textContent || '').trim();
      if (text) return { text, el: explicitTitle };
    }

    // Fallback: pick first span[title] inside the row that is NOT inside the secondary preview / meta
    const titleSpans = row.querySelectorAll('span[title]');
    for (let i = 0; i < titleSpans.length; i++) {
      const sp = titleSpans[i];
      if (
        sp.closest('[data-testid="cell-frame-secondary"]') ||
        sp.closest('[data-testid="last-msg-status"]') ||
        sp.closest('[data-testid="msg-meta"]') ||
        sp.closest('.matched-text')
      ) {
        continue;
      }
      const txt = (sp.getAttribute('title') || '').trim();
      if (!txt) continue;
      // Skip pure timestamp/counter labels
      if (/^\d{1,2}[:.]\d{2}(\s?[ap]m)?$/i.test(txt)) continue;
      if (/^\d+$/.test(txt)) continue;
      return { text: txt, el: sp };
    }
    return null;
  }

  function findChatRowByName(groupName) {
    const target = normalizeText(groupName);
    if (!target) return null;
    const pane = document.querySelector('#pane-side');
    if (!pane) return null;

    const rows = pane.querySelectorAll('[role="row"], [role="listitem"], [data-testid="cell-frame-container"]');
    let exactMatch = null;
    let partialMatch = null;
    const seen = new Set();

    for (let i = 0; i < rows.length; i++) {
      const rawRow = rows[i];
      const row = rawRow.closest('[data-testid="cell-frame-container"]') || rawRow;
      if (seen.has(row)) continue;
      seen.add(row);

      const cand = extractRowTitleCandidate(row);
      if (!cand) continue;
      const titleNorm = normalizeText(cand.text);
      if (!titleNorm) continue;

      if (titleNorm === target) {
        exactMatch = { row, titleEl: cand.el, title: cand.text };
        break;
      }
      if (!partialMatch && target.length >= 2 && titleNorm.includes(target)) {
        partialMatch = { row, titleEl: cand.el, title: cand.text };
      }
    }
    return exactMatch || partialMatch;
  }

  function isTextInputElement(el) {
    if (!el) return false;
    const tag = String(el.tagName || '').toLowerCase();
    return tag === 'input' || tag === 'textarea';
  }

  function setSearchBoxValue(el, value) {
    if (!el) return false;
    el.focus();
    const val = String(value ?? '');
    if (isTextInputElement(el)) {
      try {
        const proto = el.tagName.toLowerCase() === 'textarea'
          ? window.HTMLTextAreaElement.prototype
          : window.HTMLInputElement.prototype;
        const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
        if (setter) setter.call(el, val);
        else el.value = val;
      } catch {
        el.value = val;
      }
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      try {
        el.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: val ? 'insertText' : 'deleteContentBackward' }));
      } catch {
        // ignore
      }
      return true;
    }

    // Contenteditable fallback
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
    if (val) {
      try {
        document.execCommand('insertText', false, val);
      } catch {
        // ignore
      }
    }
    try {
      el.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: val ? 'insertText' : 'deleteContentBackward' }));
    } catch {
      // ignore
    }
    return true;
  }

  function findSearchInput() {
    const selectors = [
      '#side input[type="text"]',
      '#side input[type="search"]',
      '#side input[role="textbox"]',
      'input[data-testid="chat-list-search"]',
      'input[aria-label*="Search" i]',
      'input[aria-label*="Cari" i]',
      'input[placeholder*="Search" i]',
      'input[placeholder*="Cari" i]',
      '#side [contenteditable="true"][data-tab="3"]',
      '[data-testid="chat-list-search"]',
      '#side div[contenteditable="true"][role="textbox"]',
      '#side div[contenteditable="true"]'
    ];
    for (const sel of selectors) {
      const el = document.querySelector(sel);
      if (el) {
        const rect = el.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) return el;
      }
    }
    return null;
  }

  async function ensureSearchInput() {
    let searchEl = findSearchInput();
    if (searchEl) return searchEl;

    const searchBtnSelectors = [
      '#side button[aria-label*="Search" i]',
      '#side button[aria-label*="Cari" i]',
      'button[data-testid="chat-list-search"]',
      '#side span[data-icon="search"]'
    ];
    for (const sel of searchBtnSelectors) {
      const btn = document.querySelector(sel);
      if (btn) {
        clickElement(btn);
        await sleep(300);
        searchEl = findSearchInput();
        if (searchEl) return searchEl;
      }
    }
    return null;
  }

  function clearSearchUi(searchEl) {
    try {
      const cancelBtn = document.querySelector(
        '#side button[aria-label*="Cancel" i], #side button[aria-label*="Batal" i], #side button[aria-label*="Clear" i], #side button[aria-label*="Hapus" i], #side span[data-icon="x-alt"], #side span[data-icon="search-back"], #side span[data-icon="back"]'
      );
      if (cancelBtn) {
        clickElement(cancelBtn);
        return;
      }
    } catch {
      // ignore
    }
    if (searchEl) {
      try {
        setSearchBoxValue(searchEl, '');
      } catch {
        // ignore
      }
    }
  }

  async function waitForChatHeaderMatch(groupName, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      await sleep(200);
      if (isOpenChatMatching(groupName) && findFooterComposer()) {
        await sleep(250);
        return true;
      }
    }
    return false;
  }

  async function tryOpenMatchedRow(match, groupName) {
    if (!match) return false;
    // Attempt 1: click row container / gridcell
    clickElement(match.row, false);
    if (await waitForChatHeaderMatch(groupName, 2200)) return true;

    // Attempt 2: click the title element directly
    if (match.titleEl) {
      clickElement(match.titleEl, true);
      if (await waitForChatHeaderMatch(groupName, 1800)) return true;
    }

    return false;
  }

  async function openGroupChat(groupName) {
    const cleanName = String(groupName || '').trim();
    if (!normalizeText(cleanName)) {
      return { ok: false, message: 'Nama grup WA kosong.' };
    }

    // 1. Only skip switching if the open chat HEADER genuinely matches the target group
    if (isOpenChatMatching(cleanName) && findFooterComposer()) {
      return { ok: true };
    }

    // 2. Always prefer searching in the sidebar first if target is not currently visible or clicking visible fails
    let match = findChatRowByName(cleanName);
    if (match) {
      const opened = await tryOpenMatchedRow(match, cleanName);
      if (opened) return { ok: true };
    }

    // 3. Use WA Web search box (supports both <input> and contenteditable)
    const searchEl = await ensureSearchInput();
    if (!searchEl) {
      const cur = getOpenChatTitle();
      return {
        ok: false,
        message: `Kolom pencarian WA Web tidak ditemukan & grup "${cleanName}" belum terbuka (chat aktif: "${cur || '-'}"). Pengiriman dibatalkan.`
      };
    }

    setSearchBoxValue(searchEl, cleanName);

    const searchDeadline = Date.now() + 3600;
    match = null;
    while (Date.now() < searchDeadline) {
      await sleep(250);
      match = findChatRowByName(cleanName);
      if (match) break;
    }

    if (!match) {
      clearSearchUi(searchEl);
      return {
        ok: false,
        message: `Grup "${cleanName}" tidak ditemukan saat dicari di WA Web. Pengiriman dibatalkan agar tidak salah kirim.`
      };
    }

    let openedFromSearch = await tryOpenMatchedRow(match, cleanName);

    // Fallback: press Enter inside search box if row click didn't switch chat
    if (!openedFromSearch) {
      try {
        searchEl.focus();
        searchEl.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
        searchEl.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
        openedFromSearch = await waitForChatHeaderMatch(cleanName, 2000);
      } catch {
        openedFromSearch = false;
      }
    }

    clearSearchUi(searchEl);
    await sleep(250);

    if (!openedFromSearch || !isOpenChatMatching(cleanName)) {
      const cur = getOpenChatTitle();
      return {
        ok: false,
        message: `Gagal membuka grup "${cleanName}" (chat aktif masih "${cur || '-'}"). Pengiriman dibatalkan agar tidak salah kirim.`
      };
    }

    return { ok: true };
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

    // Clear any leftover text before inserting so nothing gets duplicated
    if ((composer.textContent || '').trim().length > 0) {
      try {
        const sel = window.getSelection();
        const range = document.createRange();
        range.selectNodeContents(composer);
        sel.removeAllRanges();
        sel.addRange(range);
        document.execCommand('delete', false, null);
      } catch {
        // ignore
      }
      await sleep(100);
    }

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
      clickOnce(sendBtn);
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

    await sleep(650);
    return { ok: true };
  }

  function findDocumentFileInputs() {
    const inputs = Array.from(document.querySelectorAll('input[type="file"]'));
    const scored = inputs.map((inp) => {
      const acc = String(inp.getAttribute('accept') || '').trim().toLowerCase();
      let score = 0;
      if (acc === '*' || acc === '*/*' || acc === '') score = 100;
      else if (acc.includes('.txt') || acc.includes('text/plain') || acc.includes('text/')) score = 90;
      else if (acc.includes('application/')) score = 70;
      else if (acc.includes('image/') && !acc.includes('*')) score = -10;
      return { inp, acc, score };
    });
    return scored.filter((x) => x.score >= 0).sort((a, b) => b.score - a.score).map((x) => x.inp);
  }

  function setInputFiles(inputEl, fileList) {
    if (!inputEl) return false;
    try {
      const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'files')?.set;
      if (setter) setter.call(inputEl, fileList);
      else inputEl.files = fileList;
      inputEl.dispatchEvent(new Event('input', { bubbles: true }));
      inputEl.dispatchEvent(new Event('change', { bubbles: true }));
      return true;
    } catch {
      try {
        inputEl.files = fileList;
        inputEl.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      } catch {
        return false;
      }
    }
  }

  function base64ToUint8Array(b64) {
    const bin = atob(b64 || '');
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function findPreviewSendButton() {
    const footer = document.querySelector('#main footer');
    const selectors = [
      '[data-testid="send"]',
      'div[role="button"][aria-label*="Send" i]',
      'div[role="button"][aria-label*="Kirim" i]',
      'button[aria-label*="Send" i]',
      'button[aria-label*="Kirim" i]',
      'span[data-icon="wds-ic-send-filled"]',
      'span[data-icon="send"]'
    ];
    for (const sel of selectors) {
      const nodes = document.querySelectorAll(sel);
      for (let i = nodes.length - 1; i >= 0; i--) {
        const n = nodes[i];
        if (footer && footer.contains(n)) continue;
        // Skip sidebar/header elements just in case
        const side = document.querySelector('#side');
        if (side && side.contains(n)) continue;
        const rect = n.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) return n;
      }
    }
    return null;
  }

  function isPreviewOpen() {
    return Boolean(findPreviewSendButton());
  }

  async function waitForPreviewAndSend(timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      await sleep(250);
      const sendBtn = findPreviewSendButton();
      if (sendBtn) {
        await sleep(450);
        clickOnce(sendBtn);
        // Wait briefly for preview overlay to close (up to 2s)
        const closeEnd = Date.now() + 2000;
        while (Date.now() < closeEnd) {
          await sleep(200);
          if (!findPreviewSendButton()) break;
        }
        await sleep(400);
        return true;
      }
    }
    return false;
  }

  function closeAttachMenuIfOpen() {
    try {
      const menu = document.querySelector('[role="application"], ul[role="list"], [data-testid="attach-menu-list"]');
      if (menu) {
        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
      }
    } catch {
      // ignore
    }
  }

  function isAttachMenuVisible() {
    const docHints = [
      'li[data-animate-dropdown-item="true"] [data-icon*="doc" i]',
      '[data-icon="attach-document"]',
      '[data-icon="document-filled-refreshed"]',
      '[aria-label*="Document" i]',
      '[aria-label*="Dokumen" i]'
    ];
    for (const sel of docHints) {
      const el = document.querySelector(sel);
      if (el) {
        const rect = el.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) return true;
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

    // Strategy 1: synthetic paste of File directly into composer (cleanest, never opens OS picker or toggles menu)
    const composer = findFooterComposer();
    if (composer) {
      try {
        composer.focus();
        await sleep(100);
        composer.dispatchEvent(new ClipboardEvent('paste', {
          clipboardData: dt,
          bubbles: true,
          cancelable: true
        }));
        if (await waitForPreviewAndSend(2600)) {
          return { ok: true };
        }
      } catch {
        // continue
      }
    }

    // Strategy 2: inject directly into an already-present document <input type="file"> (without toggling attach menu)
    let docInputs = findDocumentFileInputs();
    for (let i = 0; i < docInputs.length; i++) {
      if (isPreviewOpen()) break;
      if (setInputFiles(docInputs[i], dt.files)) {
        if (await waitForPreviewAndSend(2800)) {
          return { ok: true };
        }
      }
    }

    // Strategy 3: open attach menu ONCE (only if not already visible), then inject into newly mounted document input
    if (!isAttachMenuVisible()) {
      const attachSelectors = [
        '#main footer button[aria-label*="Attach" i]',
        '#main footer button[aria-label*="Lampirkan" i]',
        '#main footer button[title*="Attach" i]',
        '#main footer button[title*="Lampirkan" i]',
        '#main footer span[data-icon="plus-rounded"]',
        '#main footer span[data-icon="plus"]',
        '#main footer span[data-icon="clip"]',
        '#main footer span[data-icon="attach-menu-plus"]'
      ];
      for (const sel of attachSelectors) {
        const btn = document.querySelector(sel);
        if (btn) {
          const rect = btn.getBoundingClientRect();
          if (rect.width > 0 && rect.height > 0) {
            clickOnce(btn);
            await sleep(550);
            break;
          }
        }
      }
    }

    docInputs = findDocumentFileInputs();
    for (let i = 0; i < docInputs.length; i++) {
      if (isPreviewOpen()) break;
      if (setInputFiles(docInputs[i], dt.files)) {
        if (await waitForPreviewAndSend(3500)) {
          closeAttachMenuIfOpen();
          return { ok: true };
        }
      }
    }
    closeAttachMenuIfOpen();

    // Strategy 4: synthetic drag & drop onto #main (then #main footer)
    const dropTargets = [document.querySelector('#main'), document.querySelector('#main footer')].filter(Boolean);
    for (const target of dropTargets) {
      try {
        target.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: dt }));
        target.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt }));
        target.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
        if (await waitForPreviewAndSend(3000)) {
          return { ok: true };
        }
      } catch {
        // ignore
      }
    }

    return { ok: false, message: 'Gagal melampirkan file .txt di WA Web (preview dokumen tidak muncul).' };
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
        if (!isOpenChatMatching(groupName)) {
          const cur = getOpenChatTitle();
          errors.push(`Chat aktif berubah ke "${cur || '-'}", pengiriman teks dibatalkan.`);
        } else {
          const tr = await sendTextMessage(payload?.textContent || '');
          if (tr.ok) sentText = true;
          else errors.push(tr.message);
        }
      }

      if (wantFile) {
        if (sentText) await sleep(500);
        if (!isOpenChatMatching(groupName)) {
          const cur = getOpenChatTitle();
          errors.push(`Chat aktif berubah ke "${cur || '-'}", pengiriman file dibatalkan.`);
        } else {
          const fr = await sendFileMessage(payload?.fileName || 'laporan_status_data.txt', payload?.fileBase64 || '');
          if (fr.ok) sentFile = true;
          else errors.push(fr.message);
        }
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
