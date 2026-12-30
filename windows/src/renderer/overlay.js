'use strict';

(function () {
  const api = window.gformApi;
  let state = null;
  let isExpanded = true;
  let activeTab = 'bot';
  let manualUrlDraft = 'https://forms.gle/';

  const $ = (id) => document.getElementById(id);

  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    if (attrs) {
      for (const [k, v] of Object.entries(attrs)) {
        if (v === undefined || v === null || v === false) continue;
        if (k === 'class') el.className = v;
        else if (k === 'text') el.textContent = String(v);
        else if (k === 'value') el.value = String(v);
        else if (k === 'checked') el.checked = Boolean(v);
        else if (k === 'disabled') el.disabled = Boolean(v);
        else if (k === 'style' && typeof v === 'string') el.style.cssText = v;
        else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v);
        else el.setAttribute(k, v === true ? '' : String(v));
      }
    }
    for (const child of children.flat()) {
      if (child === undefined || child === null || child === false) continue;
      if (typeof child === 'string' || typeof child === 'number') {
        el.appendChild(document.createTextNode(String(child)));
      } else {
        el.appendChild(child);
      }
    }
    return el;
  }

  function setExpanded(next) {
    isExpanded = next;
    $('bubble').classList.toggle('hidden', next);
    $('hudWin').classList.toggle('hidden', !next);
    api.resizeOverlay(next ? 356 : 66, next ? 500 : 66);
    render();
  }

  // Smooth click-vs-drag handling on collapsed bubble
  (function setupBubbleDrag() {
    const bubble = $('bubble');
    let dragging = false;
    let moved = false;
    let lastX = 0;
    let lastY = 0;

    bubble.addEventListener('pointerdown', (e) => {
      dragging = true;
      moved = false;
      lastX = e.screenX;
      lastY = e.screenY;
      bubble.setPointerCapture(e.pointerId);
    });
    bubble.addEventListener('pointermove', (e) => {
      if (!dragging) return;
      const dx = e.screenX - lastX;
      const dy = e.screenY - lastY;
      if (Math.abs(dx) > 2 || Math.abs(dy) > 2) moved = true;
      lastX = e.screenX;
      lastY = e.screenY;
      if (moved) api.moveOverlayBy(dx, dy);
    });
    bubble.addEventListener('pointerup', (e) => {
      if (!dragging) return;
      dragging = false;
      try { bubble.releasePointerCapture(e.pointerId); } catch { /* ignore */ }
      if (!moved) setExpanded(true);
    });
  })();

  function render() {
    if (!state) return;
    const { settings, profiles, csvDatasets, csvRows, profileStates, consoleLines } = state;
    const enabled = profiles.filter((p) => p.isEnabledForBurst);
    const mood = state.isBurstRunning ? 'RUNNING' : settings.isWatcherArmed ? 'WATCHING' : state.botMoodState;

    // Collapsed bubble
    const bubble = $('bubble');
    bubble.className = `bubble ${isExpanded ? 'hidden' : ''} ${mood.toLowerCase()}`;
    const showEmoji = mood === 'HAPPY' || mood === 'SAD';
    const showRing = mood === 'WATCHING' || mood === 'RUNNING';
    const bubbleIcon = $('bubbleIcon');
    if (bubbleIcon) bubbleIcon.classList.toggle('hidden', showEmoji);
    $('bubbleRing').classList.toggle('hidden', !showRing);
    $('bubbleDot').classList.toggle('hidden', showEmoji);
    const emoji = $('bubbleEmoji');
    emoji.classList.toggle('hidden', !showEmoji);
    if (showEmoji) emoji.textContent = mood === 'HAPPY' ? '😄' : '😢';
    if (!isExpanded) return;

    // Expanded window border & title
    const win = $('hudWin');
    win.className = `hud-win ${mood === 'IDLE' && settings.spamMode ? 'spam' : mood.toLowerCase()}`;
    const badge = mood === 'HAPPY' ? ' • SUKSES' : mood === 'SAD' ? ' • GAGAL' : mood === 'RUNNING' ? ' • RUN' : mood === 'WATCHING' ? ' • PANTAU' : '';
    const titleEl = $('tbTitle');
    const pInfo = state.portableInfo;
    const clonePrefix = pInfo && pInfo.isPortable && pInfo.instanceLabel
      ? `[${pInfo.instanceLabel.length > 12 ? `${pInfo.instanceLabel.slice(0, 11)}…` : pInfo.instanceLabel}] `
      : '';
    titleEl.textContent = `${clonePrefix}GForm Joki • ${enabled.length}P • ${csvDatasets.length} CSV${badge}`;
    titleEl.style.color = mood === 'HAPPY' ? 'var(--emerald)' : mood === 'SAD' ? 'var(--red)' : 'var(--text)';
    $('tbDot').style.background = mood === 'RUNNING' ? 'var(--amber)' : mood === 'WATCHING' || mood === 'HAPPY' ? 'var(--emerald)' : 'var(--red)';

    $('otabAkun').textContent = `AKUN (${enabled.length})`;
    $('otabCsv').textContent = `CSV (${csvDatasets.length})`;
    $('otabLog').textContent = `LOG (${consoleLines.length})`;

    document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.dataset.otab === activeTab));

    // Preserve active manual URL input or open dropdown focus while interacting
    const activeEl = document.activeElement;
    if (activeEl && activeEl.id === 'overlayManualInput') {
      manualUrlDraft = activeEl.value;
      return;
    }
    if (activeEl && activeEl.tagName === 'SELECT') {
      return;
    }

    const body = $('overlayBody');
    body.textContent = '';

    if (activeTab === 'bot') {
      renderBotTab(body, state, enabled, mood);
    } else if (activeTab === 'akun') {
      renderAkunTab(body, profiles, csvDatasets);
    } else if (activeTab === 'csv') {
      renderCsvTab(body, csvDatasets, csvRows, settings);
    } else {
      renderLogTab(body, consoleLines);
    }
  }

  function renderBotTab(body, st, enabled, mood) {
    const { settings, csvDatasets, csvRows, profileStates } = st;
    if (mood === 'HAPPY' || mood === 'SAD') {
      const ok = mood === 'HAPPY';
      body.appendChild(
        h('div', { class: `banner ${ok ? 'happy' : 'sad'}` },
          h('span', { style: 'font-size: 18px;', text: ok ? '😄' : '😢' }),
          h('div', { class: 'grow' },
            h('div', { style: 'font-size: 10px; font-weight: 700;', text: ok ? 'MISI SUKSES • BOT BERHENTI' : 'MISI GAGAL • BOT BERHENTI' }),
            h('div', { class: 'ellipsis', style: 'font-size: 9px; color: var(--text);', text: st.lastMissionSummary || '' })
          )
        )
      );
    }

    // Source strip
    const sources = [
      { id: 'WA_WEB', label: 'WA Web' },
      { id: 'CLIPBOARD', label: 'Clipboard' },
      { id: 'BOTH', label: 'Semua' }
    ];
    body.appendChild(
      h('div', { class: 'seg' },
        ...sources.map((s) => h('button', {
          class: settings.waLinkSourceMode === s.id ? 'active' : '',
          text: s.label,
          onClick: () => api.updateSettings({ waLinkSourceMode: s.id })
        }))
      )
    );

    // Spam toggle + WA status
    const waLabel = settings.waLinkSourceMode === 'WA_WEB'
      ? (st.isWaWebConnected ? 'WA Web Online' : 'WA Web Offline')
      : settings.waLinkSourceMode === 'CLIPBOARD'
        ? 'Clipboard ON'
        : `Web:${st.isWaWebConnected ? 'ON' : 'OFF'} Clip:ON`;
    const ready = settings.waLinkSourceMode === 'CLIPBOARD' || st.isWaWebConnected;
    const spamCheck = h('input', {
      type: 'checkbox',
      checked: settings.spamMode,
      style: 'width: 16px; height: 16px; accent-color: var(--amber); cursor: pointer;',
      onChange: () => api.updateSettings({ spamMode: spamCheck.checked })
    });
    body.appendChild(
      h('div', { class: `panel-row ${settings.spamMode ? 'amber' : ''}` },
        h('div', { class: 'grow' },
          h('div', {
            class: 'mono',
            style: `font-size: 10.5px; font-weight: 700; color: ${settings.spamMode ? 'var(--amber)' : 'var(--text)'};`,
            text: settings.spamMode ? 'MODE NGENGKEL: ON' : 'MODE NGENGKEL: OFF'
          }),
          h('div', {
            class: 'mono ellipsis',
            style: `font-size: 9px; color: ${ready ? 'var(--sec)' : 'var(--red)'};`,
            text: `${settings.spamMode ? `${settings.spamMaxShots}x/${settings.spamIntervalMinMs}-${settings.spamIntervalMaxMs}ms` : `Normal ${settings.apiMaxAttempts}x`} • ${waLabel}`
          })
        ),
        spamCheck
      )
    );

    // Action buttons
    const watcherActive = settings.isWatcherArmed || st.isBurstRunning;
    body.appendChild(
      h('div', { class: 'btn-row' },
        h('button', {
          class: `btn grow ${st.isBurstRunning ? 'amber' : settings.isWatcherArmed ? 'emerald' : 'blue'}`,
          disabled: watcherActive,
          text: st.isBurstRunning ? 'TEMBAK...' : settings.isWatcherArmed ? 'PANTAU WA...' : 'MULAI WATCHER',
          onClick: () => api.startWatcher()
        }),
        h('button', { class: 'btn red', text: '■ STOP', onClick: () => api.stopWatcher() }),
        h('button', { class: 'btn exit', text: 'KELUAR', onClick: () => api.exitApp() })
      )
    );

    // Active CSV strip
    const gDs = csvDatasets.find((d) => d.id === settings.activeCsvDatasetId) || csvDatasets[0];
    const gRows = gDs ? csvRows.filter((r) => r.datasetId === gDs.id).sort((a, b) => a.rowIndex - b.rowIndex) : [];
    const activeRow = gRows[settings.currentCsvIndex] || gRows[0];
    body.appendChild(
      h('div', {
        class: 'mono ellipsis',
        style: 'font-size: 9.5px; color: var(--cyan);',
        text: activeRow ? `DEF [${gDs.name} #${activeRow.rowIndex + 1}/${gRows.length}]: ${activeRow.nama || activeRow.email}` : 'CSV kosong — tambah di dashboard'
      })
    );

    // Manual fire
    const manualIn = h('input', {
      id: 'overlayManualInput',
      class: 'input grow',
      value: manualUrlDraft,
      onInput: (e) => { manualUrlDraft = e.target.value; }
    });
    body.appendChild(
      h('div', { class: 'btn-row' },
        manualIn,
        h('button', {
          class: `btn ${st.isBurstRunning ? 'amber' : 'cyan'}`,
          disabled: st.isBurstRunning,
          text: st.isBurstRunning ? 'RUN' : 'TEMBAK',
          onClick: () => api.fireManual(manualUrlDraft, 'IMGUI_HUD')
        })
      )
    );

    const lastUrl = st.lastCaughtLink?.url || settings.lastFormUrl || '';
    if (lastUrl) {
      body.appendChild(h('div', { class: 'mono ellipsis', style: 'font-size: 8.5px; color: var(--sec);', text: `LAST: ${lastUrl}` }));
    }

    // Profile shot matrix
    for (const p of enabled) {
      const ps = profileStates[p.id];
      const phase = ps?.phase || 'IDLE';
      const color = phase === 'SUCCESS' ? 'var(--emerald)' : phase === 'ERROR' ? 'var(--red)' : phase === 'RUNNING' ? 'var(--amber)' : 'var(--sec)';
      const dur = ps?.lastDurationMs != null ? ` ${ps.lastDurationMs}ms` : '';
      body.appendChild(
        h('div', { class: 'panel-row' },
          h('span', { class: 'dot', style: `background: ${p.colorHex || '#00E5FF'};` }),
          h('div', { class: 'grow' },
            h('div', { class: 'ellipsis', style: 'font-size: 10.5px; font-weight: 700;', text: p.name }),
            h('div', { class: 'mono ellipsis', style: 'font-size: 8.5px; color: var(--sec);', text: ps?.lastMessage || (p.hasAuth ? 'READY' : 'Belum Login') })
          ),
          h('span', { class: 'mono', style: `font-size: 9px; font-weight: 700; color: ${color};`, text: `${ps?.stepLabel || 'READY'}${dur}` })
        )
      );
    }
  }

  function renderAkunTab(body, profiles, csvDatasets) {
    if (profiles.length === 0) {
      body.appendChild(h('div', { class: 'mono', style: 'font-size: 10px; color: var(--sec); padding: 12px; text-align: center;', text: 'Belum ada profile.' }));
      return;
    }
    for (const p of profiles) {
      const chk = h('input', {
        type: 'checkbox',
        checked: p.isEnabledForBurst,
        style: 'accent-color: var(--emerald); cursor: pointer;',
        onChange: () => api.updateProfile(p.id, { isEnabledForBurst: chk.checked })
      });
      const sel = h('select', { class: 'select', style: 'font-size: 9px; padding: 2px 4px; max-width: 110px;' },
        h('option', { value: '0', text: 'Default' }),
        ...csvDatasets.map((d) => h('option', { value: String(d.id), text: d.name }))
      );
      sel.value = String(p.selectedCsvDatasetId || 0);
      sel.addEventListener('change', () => api.updateProfile(p.id, { selectedCsvDatasetId: Number(sel.value), selectedCsvRowIndex: 0 }));

      body.appendChild(
        h('div', { class: 'panel-row' },
          chk,
          h('div', { class: 'grow' },
            h('div', { class: 'ellipsis', style: 'font-size: 10.5px; font-weight: 700;', text: p.name }),
            h('div', { class: 'mono', style: `font-size: 8.5px; color: ${p.hasAuth ? 'var(--emerald)' : 'var(--red)'};`, text: p.hasAuth ? 'SAPISID OK' : 'NO COOKIE' })
          ),
          sel,
          h('button', {
            class: 'btn ghost',
            style: 'padding: 3px 6px; font-size: 9px;',
            text: 'Login',
            onClick: () => api.openProfileBrowser(p.id, 'https://docs.google.com/forms/u/0/')
          })
        )
      );
    }
  }

  function renderCsvTab(body, csvDatasets, csvRows, settings) {
    if (csvDatasets.length === 0) {
      body.appendChild(h('div', { class: 'mono', style: 'font-size: 10px; color: var(--sec); padding: 12px; text-align: center;', text: 'Belum ada CSV.' }));
      return;
    }
    const gDs = csvDatasets.find((d) => d.id === settings.activeCsvDatasetId) || csvDatasets[0];
    const sel = h('select', { class: 'select' },
      ...csvDatasets.map((d) => h('option', { value: String(d.id), text: `${d.name} (${d.rowCount} baris)` }))
    );
    sel.value = String(gDs.id);
    sel.addEventListener('change', () => api.updateSettings({ activeCsvDatasetId: Number(sel.value), currentCsvIndex: 0 }));
    body.appendChild(sel);

    const rows = csvRows.filter((r) => r.datasetId === gDs.id).sort((a, b) => a.rowIndex - b.rowIndex);
    for (const r of rows) {
      const isAct = r.rowIndex === settings.currentCsvIndex;
      body.appendChild(
        h('div', { class: 'panel-row', style: isAct ? 'border-color: var(--cyan);' : '' },
          h('div', { class: 'grow' },
            h('div', { class: 'mono ellipsis', style: 'font-size: 10px; font-weight: 700;', text: `#${r.rowIndex + 1} ${r.nama || r.email}` }),
            h('div', { class: 'mono ellipsis', style: 'font-size: 8.5px; color: var(--sec);', text: `${r.nomor || '-'} • ${r.status}` })
          ),
          h('button', {
            class: `btn ${isAct ? 'emerald' : 'ghost'}`,
            style: 'padding: 3px 7px; font-size: 9px;',
            text: isAct ? 'AKTIF' : 'PAKAI',
            onClick: () => api.updateSettings({ activeCsvDatasetId: gDs.id, currentCsvIndex: r.rowIndex })
          })
        )
      );
    }
  }

  function renderLogTab(body, consoleLines) {
    body.appendChild(
      h('div', { class: 'btn-row' },
        h('button', { class: 'btn emerald grow', style: 'padding: 4px;', text: 'Status Data', onClick: () => api.exportReports('STATUS_ONLY') }),
        h('button', { class: 'btn cyan grow', style: 'padding: 4px;', text: 'Log & Respon', onClick: () => api.exportReports('LOGS_AND_REPORTS') })
      )
    );
    body.appendChild(
      h('div', { class: 'btn-row' },
        h('button', { class: 'btn ghost grow', style: 'padding: 4px;', text: 'Semua (3 File)', onClick: () => api.exportReports('ALL') }),
        h('button', { class: 'btn ghost grow', style: 'padding: 4px;', text: 'Bersihkan', onClick: () => api.clearConsole() })
      )
    );
    const box = h('div', { class: 'mini-log' },
      ...[...consoleLines].reverse().map((l) => h('div', { class: `log-${l.level}`, text: `[${l.timeLabel}] ${l.message}` }))
    );
    body.appendChild(box);
  }

  $('tbOpenBtn').addEventListener('click', () => api.openMainWindow());
  $('tbMinBtn').addEventListener('click', () => setExpanded(false));
  $('tbCloseBtn').addEventListener('click', () => api.closeOverlay());

  document.querySelectorAll('.tab').forEach((t) => {
    t.addEventListener('click', () => {
      activeTab = t.dataset.otab;
      render();
    });
  });

  function ensureAppIcons() {
    const iconEls = [$('tbIcon'), $('bubbleIcon')].filter(Boolean);
    if (iconEls.length === 0 || typeof api.getAppIconDataUrl !== 'function') return;
    let fallbackRequested = false;
    const applyFallback = () => {
      if (fallbackRequested) return;
      fallbackRequested = true;
      api.getAppIconDataUrl()
        .then((dataUrl) => {
          if (dataUrl && typeof dataUrl === 'string' && dataUrl.startsWith('data:image/')) {
            iconEls.forEach((el) => {
              el.src = dataUrl;
            });
          }
        })
        .catch(() => { /* ignore */ });
    };
    iconEls.forEach((el) => {
      el.addEventListener('error', applyFallback, { once: true });
      if (el.complete && el.naturalWidth === 0) applyFallback();
    });
    // Proactively verify/swap via main-process icon (guarantees rendering inside portable asar)
    applyFallback();
  }

  ensureAppIcons();

  api.onState((snap) => {
    state = snap;
    render();
  });
  api.getState().then((snap) => {
    state = snap;
    render();
  });
})();
