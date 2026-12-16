'use strict';

(function () {
  const api = window.gformApi;
  let state = null;
  let activeTab = 'hud';
  let selectedCsvDatasetId = 0;
  let lastConsoleId = -1;
  let waWebMounted = false;
  let toastTimer = null;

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

  function showToast(msg) {
    const t = $('toast');
    t.textContent = msg;
    t.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 2600);
  }

  function setInputIfIdle(el, val) {
    if (!el || document.activeElement === el) return;
    const str = String(val ?? '');
    if (el.value !== str) el.value = str;
  }

  function formatTime(ms) {
    const d = new Date(ms || Date.now());
    const p = (n) => String(n).padStart(2, '0');
    return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  }

  function switchTab(tab) {
    activeTab = tab;
    document.querySelectorAll('.nav-btn').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tab === tab);
    });
    document.querySelectorAll('.tab-pane').forEach((pane) => {
      pane.classList.toggle('active', pane.id === `tab-${tab}`);
    });
    $('tab-waweb').classList.toggle('active', tab === 'waweb');
    if (tab === 'waweb' && !waWebMounted) {
      mountWaWebView();
    }
  }

  async function mountWaWebView() {
    if (waWebMounted) return;
    waWebMounted = true;
    try {
      const preloadUrl = await api.getWaWebPreloadUrl();
      const host = $('waWebviewHost');
      host.textContent = '';
      const wv = document.createElement('webview');
      wv.id = 'waWebView';
      wv.setAttribute('partition', 'persist:wa_web_session');
      wv.setAttribute('preload', preloadUrl);
      wv.setAttribute('webpreferences', 'backgroundThrottling=false, contextIsolation=true');
      wv.setAttribute('allowpopups', '');
      wv.setAttribute(
        'useragent',
        'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
      );
      wv.setAttribute('src', 'https://web.whatsapp.com/');
      host.appendChild(wv);
    } catch {
      waWebMounted = false;
    }
  }

  // Modal helpers
  function openModal({ title, bodyNodes, footerNodes, wide = false }) {
    const box = $('modalBox');
    box.classList.toggle('wide', Boolean(wide));
    $('modalTitle').textContent = title;
    const body = $('modalBody');
    body.textContent = '';
    for (const n of bodyNodes) body.appendChild(n);
    const footer = $('modalFooter');
    footer.textContent = '';
    for (const n of footerNodes) footer.appendChild(n);
    $('modalBackdrop').classList.add('open');
  }

  function closeModal() {
    $('modalBackdrop').classList.remove('open');
  }

  function openAddProfileModal() {
    const nameInput = h('input', { class: 'input', placeholder: `Akun Google ${(state?.profiles?.length || 0) + 1}` });
    const uaSelect = h('select', { class: 'select' },
      h('option', { value: 'CHROME_DESKTOP', text: 'Chrome Desktop (Direkomendasikan)' }),
      h('option', { value: 'CHROME_ANDROID', text: 'Chrome Android' }),
      h('option', { value: 'CUSTOM', text: 'Custom UA' })
    );
    const customUaInput = h('input', { class: 'input hidden', placeholder: 'Mozilla/5.0 ...' });
    const colorInput = h('input', { class: 'input', type: 'color', value: '#00E5FF', style: 'height: 36px; padding: 2px;' });

    uaSelect.addEventListener('change', () => {
      customUaInput.classList.toggle('hidden', uaSelect.value !== 'CUSTOM');
    });

    openModal({
      title: 'Tambah Profile Google',
      bodyNodes: [
        h('div', null, h('label', { class: 'field-label', text: 'Nama Profile' }), nameInput),
        h('div', null, h('label', { class: 'field-label', text: 'User-Agent' }), uaSelect),
        customUaInput,
        h('div', null, h('label', { class: 'field-label', text: 'Warna Indikator' }), colorInput)
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-emerald',
          text: 'Buat Profile',
          onClick: async () => {
            await api.createProfile({
              name: nameInput.value.trim() || `Akun Google ${(state?.profiles?.length || 0) + 1}`,
              userAgentMode: uaSelect.value,
              customUserAgent: customUaInput.value.trim(),
              colorHex: colorInput.value
            });
            closeModal();
            showToast('Profile baru ditambahkan');
          }
        })
      ]
    });
    nameInput.focus();
  }

  function openPasteCookieModal(profile) {
    const emailInput = h('input', { class: 'input', value: profile.googleEmail || '', placeholder: 'nama@gmail.com (opsional)' });
    const cookieArea = h('textarea', {
      class: 'textarea',
      placeholder: 'Tempel header Cookie (SAPISID=...; __Secure-1PAPISID=...) atau JSON cookie dari ekstensi browser Chrome'
    });

    openModal({
      title: `Tempel Cookies — ${profile.name}`,
      wide: true,
      bodyNodes: [
        h('div', {
          class: 'card-sub',
          text: 'Gunakan ini jika Google menolak login di browser embedded. Buka docs.google.com/forms di Chrome, buka DevTools → Network → salin header "cookie".'
        }),
        h('div', null, h('label', { class: 'field-label', text: 'Email Akun (opsional)' }), emailInput),
        h('div', null, h('label', { class: 'field-label', text: 'Cookie Header / JSON' }), cookieArea)
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-cyan',
          text: 'Simpan Cookies',
          onClick: async () => {
            const res = await api.pasteProfileCookies(profile.id, cookieArea.value, emailInput.value);
            closeModal();
            showToast(res.hasAuth ? 'Cookies SAPISID tersimpan!' : 'Disimpan, namun SAPISID belum terdeteksi.');
          }
        })
      ]
    });
  }

  function openPasteCsvModal() {
    const nameInput = h('input', { class: 'input', value: `data_${(state?.csvDatasets?.length || 0) + 1}.csv` });
    const area = h('textarea', {
      class: 'textarea',
      style: 'min-height: 220px;',
      value: 'EMAIL,NAMA,NOMOR,FOTO KENDARAAN\ncontoh@gmail.com,Budi,B 1234 ABC,\n'
    });

    openModal({
      title: 'Buat / Tempel CSV Baru',
      wide: true,
      bodyNodes: [
        h('div', null, h('label', { class: 'field-label', text: 'Nama File CSV' }), nameInput),
        h('div', null, h('label', { class: 'field-label', text: 'Isi CSV (pisahkan koma / titik koma / tab)' }), area)
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-emerald',
          text: 'Simpan CSV',
          onClick: async () => {
            const res = await api.importCsvText(nameInput.value.trim() || 'data.csv', area.value);
            if (res.ok) {
              selectedCsvDatasetId = res.datasetId;
              closeModal();
              showToast(`CSV disimpan (${res.count} baris)`);
            } else {
              showToast('Format CSV tidak valid atau kosong');
            }
          }
        })
      ]
    });
  }

  async function openEditCsvRawModal(dataset) {
    const raw = await api.getCsvRawText(dataset.id);
    const nameInput = h('input', { class: 'input', value: dataset.name });
    const area = h('textarea', { class: 'textarea', style: 'min-height: 260px;', value: raw });

    openModal({
      title: `Edit Teks CSV — ${dataset.name}`,
      wide: true,
      bodyNodes: [
        h('div', null, h('label', { class: 'field-label', text: 'Nama CSV' }), nameInput),
        h('div', null, h('label', { class: 'field-label', text: 'Isi CSV (link assignment profile tetap aman)' }), area)
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-cyan',
          text: 'Simpan Perubahan',
          onClick: async () => {
            const res = await api.updateCsvDatasetRaw(dataset.id, nameInput.value, area.value);
            if (res.ok) {
              closeModal();
              showToast(`CSV diperbarui (${res.count} baris)`);
            } else {
              showToast('Format CSV tidak valid');
            }
          }
        })
      ]
    });
  }

  function openRowModal(datasetId, existingRow) {
    const isEdit = Boolean(existingRow);
    const emailIn = h('input', { class: 'input', value: existingRow?.email || '' });
    const namaIn = h('input', { class: 'input', value: existingRow?.nama || '' });
    const nomorIn = h('input', { class: 'input', value: existingRow?.nomor || '' });
    const fotoIn = h('input', { class: 'input grow', value: existingRow?.fotoKendaraan || '', placeholder: 'Link Google Drive / URL / path lokal PC' });
    const statusSel = h('select', { class: 'select' },
      h('option', { value: 'PENDING', text: 'PENDING' }),
      h('option', { value: 'SUCCESS', text: 'SUCCESS' }),
      h('option', { value: 'FAILED', text: 'FAILED' })
    );
    statusSel.value = existingRow?.status || 'PENDING';

    const pickBtn = h('button', {
      class: 'btn btn-ghost btn-sm',
      text: 'Pilih File',
      onClick: async () => {
        const filePath = await api.pickPhotoFile();
        if (filePath) fotoIn.value = filePath;
      }
    });

    openModal({
      title: isEdit ? `Edit Baris #${existingRow.rowIndex + 1}` : 'Tambah Baris CSV',
      bodyNodes: [
        h('div', null, h('label', { class: 'field-label', text: 'EMAIL' }), emailIn),
        h('div', null, h('label', { class: 'field-label', text: 'NAMA' }), namaIn),
        h('div', null, h('label', { class: 'field-label', text: 'NOMOR (NO KENDARAAN / PLAT)' }), nomorIn),
        h('div', null, h('label', { class: 'field-label', text: 'FOTO KENDARAAN' }), h('div', { class: 'row' }, fotoIn, pickBtn)),
        h('div', null, h('label', { class: 'field-label', text: 'STATUS' }), statusSel)
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-emerald',
          text: isEdit ? 'Simpan' : 'Tambah',
          onClick: async () => {
            const payload = {
              email: emailIn.value,
              nama: namaIn.value,
              nomor: nomorIn.value,
              fotoKendaraan: fotoIn.value,
              status: statusSel.value
            };
            if (isEdit) {
              await api.updateCsvRow(existingRow.id, payload);
              showToast('Baris diperbarui');
            } else {
              await api.addCsvRow(datasetId, payload);
              showToast('Baris ditambahkan');
            }
            closeModal();
          }
        })
      ]
    });
  }

  async function openReportDetailModal(reportId) {
    const detail = await api.getReportDetail(reportId);
    if (!detail) return;
    const bodyText = `URL: ${detail.finalUrl || detail.requestUrl}\nHTTP: ${detail.statusCode} ${detail.statusText || ''}\nKind: ${detail.kind}\nDetail: ${detail.detail}\nKeys: ${detail.sentKeys || '-'}\n\n--- HEADERS ---\n${detail.responseHeaders || '(kosong)'}\n\n--- BODY (${(detail.responseBody || '').length} chars) ---\n${detail.responseBody || '(kosong)'}`;
    openModal({
      title: `Respon #${detail.id} — ${detail.profileName} [${detail.outcome}]`,
      wide: true,
      bodyNodes: [
        h('textarea', { class: 'textarea', style: 'min-height: 360px;', readonly: true, value: bodyText })
      ],
      footerNodes: [
        h('button', {
          class: 'btn btn-cyan',
          text: 'Salin',
          onClick: async () => {
            await api.copyText(bodyText);
            showToast('Detail respon disalin');
          }
        }),
        h('button', { class: 'btn btn-ghost', text: 'Tutup', onClick: closeModal })
      ]
    });
  }

  function render() {
    if (!state) return;
    const { settings, profiles, csvDatasets, csvRows, reports, profileStates, consoleLines } = state;

    document.body.classList.toggle('light', !settings.isDarkTheme);
    $('themeToggleBtn').textContent = settings.isDarkTheme ? '☀' : '☾';

    // Auto-mount WA Web immediately if WA Web source is active or user logged in before
    if (!waWebMounted && (settings.waLinkSourceMode !== 'CLIPBOARD' || settings.waWebWasLoggedIn)) {
      mountWaWebView();
    }

    const enabledProfiles = profiles.filter((p) => p.isEnabledForBurst);
    const globalDs = csvDatasets.find((d) => d.id === settings.activeCsvDatasetId) || csvDatasets[0] || null;
    const globalRows = globalDs ? csvRows.filter((r) => r.datasetId === globalDs.id).sort((a, b) => a.rowIndex - b.rowIndex) : [];
    const activeRow = globalRows[settings.currentCsvIndex] || globalRows[0] || null;

    // Sidebar badges
    const waBadge = $('navWaBadge');
    waBadge.textContent = state.isWaWebConnected ? 'ON' : 'OFF';
    waBadge.style.color = state.isWaWebConnected ? 'var(--emerald)' : 'var(--amber)';
    $('navProfileBadge').textContent = String(enabledProfiles.length);
    $('navCsvBadge').textContent = String(csvDatasets.length);

    // Overlay buttons
    const overlayLabel = state.isOverlayRunning ? 'Tutup Popup ImGui' : 'Popup ImGui';
    $('toggleOverlayTopBtn').textContent = overlayLabel;
    $('toggleOverlayHudBtn').textContent = overlayLabel;

    // Watcher controls
    const watcherActive = settings.isWatcherArmed || state.isBurstRunning;
    const startBtn = $('startWatcherBtn');
    startBtn.disabled = watcherActive;
    startBtn.textContent = state.isBurstRunning ? '⚡ Menembak...' : settings.isWatcherArmed ? '● Memantau...' : '▶ Mulai Watcher';

    const waToggle = $('waWatcherToggleBtn');
    waToggle.textContent = watcherActive ? '■ Stop' : '▶ Mulai';
    waToggle.className = `btn btn-sm ${watcherActive ? 'btn-danger-solid' : 'btn-emerald'}`;

    const modeLabel = settings.waLinkSourceMode === 'WA_WEB' ? 'WA Web'
      : settings.waLinkSourceMode === 'CLIPBOARD' ? 'Clipboard PC' : 'Keduanya';
    $('hudSubSummary').textContent = `Sumber: ${modeLabel} • ${settings.spamMode ? `NGENGKEL ${settings.spamMaxShots}x (${settings.spamIntervalMinMs}-${settings.spamIntervalMaxMs}ms)` : `NORMAL ${settings.apiMaxAttempts}x`}`;

    // Mission banner
    const banner = $('missionBanner');
    const mood = state.isBurstRunning ? 'RUNNING' : settings.isWatcherArmed ? 'WATCHING' : state.botMoodState;
    if (mood === 'IDLE') {
      banner.className = 'mission-banner hidden';
    } else {
      banner.className = `mission-banner ${mood.toLowerCase()}`;
      $('missionEmoji').textContent = mood === 'HAPPY' ? '😄' : mood === 'SAD' ? '😢' : mood === 'RUNNING' ? '🚀' : '👁';
      $('missionTitle').textContent = mood === 'HAPPY' ? 'MISI SUKSES • BOT BERHENTI OTOMATIS'
        : mood === 'SAD' ? 'MISI GAGAL • BOT BERHENTI OTOMATIS'
          : mood === 'RUNNING' ? 'EKSEKUSI MULTI-PROFILE BERJALAN...'
            : 'WATCHER AKTIF • MENUNGGU LINK BARU...';
      $('missionDesc').textContent = state.lastMissionSummary || 'Single-Run aktif, akan berhenti otomatis setelah misi selesai.';
    }

    // Status chips
    const waChip = $('hudWaChip');
    waChip.className = `badge ${state.isWaWebConnected ? 'green' : 'amber'}`;
    waChip.textContent = state.isWaWebConnected ? `WA Web: ONLINE` : `WA Web: ${state.waWebStatusDetail}`;

    const pChip = $('hudProfileChip');
    const authCount = enabledProfiles.filter((p) => p.hasAuth).length;
    pChip.className = `badge ${authCount > 0 ? 'green' : 'red'}`;
    pChip.textContent = `${authCount}/${enabledProfiles.length} Profile Siap (SAPISID)`;

    const cChip = $('hudCsvChip');
    cChip.className = `badge ${activeRow ? 'cyan' : 'muted'}`;
    cChip.textContent = activeRow ? `CSV: ${globalDs.name} #${activeRow.rowIndex + 1}/${globalRows.length} (${activeRow.nama || activeRow.email})` : 'CSV: Kosong';

    const lastUrl = state.lastCaughtLink?.url || settings.lastFormUrl || '';
    const linkChip = $('hudLastLinkChip');
    if (lastUrl) {
      linkChip.classList.remove('hidden');
      linkChip.textContent = `LAST: ${lastUrl}`;
      linkChip.title = lastUrl;
    } else {
      linkChip.classList.add('hidden');
    }

    // Source selector
    document.querySelectorAll('.seg-btn[data-source]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.source === settings.waLinkSourceMode);
    });
    $('onlyFormsCheck').checked = Boolean(settings.onlyFormsGleLinks);
    $('minimizeTrayCheck').checked = Boolean(settings.minimizeToTray);
    $('spamModeCheck').checked = Boolean(settings.spamMode);
    $('compressPhotoCheck').checked = Boolean(settings.compressPhotoEnabled);
    $('spamModeDesc').textContent = settings.spamMode
      ? `AKTIF: ${settings.spamMaxShots}x tembakan (${settings.spamIntervalMinMs}-${settings.spamIntervalMaxMs}ms) → ${settings.spamNormalRetryMax}x retry`
      : `Main Alus (${settings.apiMaxAttempts}x retry normal)`;

    setInputIfIdle($('apiMaxAttemptsInput'), settings.apiMaxAttempts);
    setInputIfIdle($('spamMaxShotsInput'), settings.spamMaxShots);
    setInputIfIdle($('spamMinMsInput'), settings.spamIntervalMinMs);
    setInputIfIdle($('spamMaxMsInput'), settings.spamIntervalMaxMs);
    setInputIfIdle($('rowModeSelect'), settings.multiProfileRowMode);

    // WA Web toolbar
    $('waStatusDot').className = `dot ${state.isBurstRunning ? 'amber' : state.isWaWebConnected ? 'green' : 'amber'}`;
    $('waStatusTitle').textContent = state.isWaWebConnected ? 'WA Web • Terhubung' : 'WA Web • Login';
    $('waStatusTitle').style.color = state.isWaWebConnected ? 'var(--emerald)' : 'var(--text)';
    $('waStatusSub').textContent = `${state.waWebStatusDetail} • Sumber: ${modeLabel}`;
    $('waSourceWarnBanner').classList.toggle('hidden', settings.waLinkSourceMode !== 'CLIPBOARD');
    $('waHintBanner').classList.toggle('hidden', state.isWaWebConnected);
    const prog = state.waWebLoadProgress || 0;
    $('waProgressBar').style.width = (prog > 0 && prog < 100) ? `${prog}%` : '0%';

    // Profile run status list on HUD
    const statusList = $('hudProfileStatusList');
    statusList.textContent = '';
    if (enabledProfiles.length === 0) {
      statusList.appendChild(h('div', { class: 'empty-state', text: 'Belum ada profile Google aktif. Tambah & centang di tab Akun.' }));
    } else {
      for (const p of enabledProfiles) {
        const st = profileStates[p.id];
        const phase = st?.phase || 'IDLE';
        const rowCls = phase === 'SUCCESS' ? 'success' : phase === 'ERROR' ? 'error' : phase === 'RUNNING' ? 'running' : '';
        const badgeCls = phase === 'SUCCESS' ? 'green' : phase === 'ERROR' ? 'red' : phase === 'RUNNING' ? 'amber' : (p.hasAuth ? 'cyan' : 'muted');
        const durText = st?.lastDurationMs != null ? ` • ${st.lastDurationMs}ms` : '';
        statusList.appendChild(
          h('div', { class: `status-row ${rowCls}` },
            h('div', { class: 'row grow' },
              h('span', { class: 'dot', style: `background: ${p.colorHex || '#00E5FF'};` }),
              h('div', { class: 'grow' },
                h('div', { style: 'font-weight: 700;', text: p.name }),
                h('div', {
                  class: 'card-sub mono',
                  text: st?.lastMessage || (p.googleEmail ? `${p.googleEmail} • ${p.hasAuth ? 'SAPISID OK' : 'Belum Login'}` : (p.hasAuth ? 'SAPISID OK' : 'Belum Login Google'))
                })
              )
            ),
            h('span', { class: `badge ${badgeCls}`, text: `${st?.stepLabel || (p.hasAuth ? 'READY' : 'NO COOKIE')}${durText}` })
          )
        );
      }
    }

    // Console lines
    $('consoleTitle').textContent = `Live Console (${consoleLines.length})`;
    const newestId = consoleLines.length > 0 ? consoleLines[consoleLines.length - 1].id : 0;
    if (newestId !== lastConsoleId) {
      lastConsoleId = newestId;
      const box = $('hudConsoleBox');
      box.textContent = '';
      for (const line of [...consoleLines].reverse()) {
        box.appendChild(
          h('div', {
            class: `log-line log-${line.level}`,
            text: `[${line.timeLabel}] ${line.message}`
          })
        );
      }
    }

    renderProfilesTab(profiles, csvDatasets, csvRows);
    renderCsvTab(csvDatasets, csvRows, settings);
    renderReportsTab(reports);
  }

  function renderProfilesTab(profiles, csvDatasets, csvRows) {
    const grid = $('profilesGrid');
    if (document.activeElement && document.activeElement.tagName === 'SELECT' && grid.contains(document.activeElement)) {
      return;
    }
    grid.textContent = '';
    if (profiles.length === 0) {
      grid.appendChild(h('div', { class: 'empty-state', style: 'grid-column: 1 / -1;', text: 'Belum ada profile Google. Klik "+ Tambah Profile" untuk mulai.' }));
      return;
    }

    for (const p of profiles) {
      const dsSelect = h('select', { class: 'select grow' },
        h('option', { value: '0', text: 'Default CSV Global' }),
        ...csvDatasets.map((d) => h('option', { value: String(d.id), text: `${d.name} (${d.rowCount} baris)` }))
      );
      dsSelect.value = String(p.selectedCsvDatasetId || 0);
      dsSelect.addEventListener('change', () => {
        api.updateProfile(p.id, { selectedCsvDatasetId: Number(dsSelect.value), selectedCsvRowIndex: 0 });
      });

      const targetRows = p.selectedCsvDatasetId
        ? csvRows.filter((r) => r.datasetId === p.selectedCsvDatasetId).sort((a, b) => a.rowIndex - b.rowIndex)
        : [];
      const rowSelect = h('select', { class: 'select', style: 'width: 150px;', disabled: targetRows.length === 0 },
        ...(targetRows.length === 0
          ? [h('option', { value: '0', text: 'Ikut Global' })]
          : targetRows.map((r) => h('option', { value: String(r.rowIndex), text: `#${r.rowIndex + 1} ${r.nama || r.email}` })))
      );
      if (targetRows.length > 0) rowSelect.value = String(Math.min(p.selectedCsvRowIndex || 0, targetRows.length - 1));
      rowSelect.addEventListener('change', () => {
        api.updateProfile(p.id, { selectedCsvRowIndex: Number(rowSelect.value) });
      });

      const enableCheck = h('input', {
        type: 'checkbox',
        checked: p.isEnabledForBurst,
        style: 'width: 17px; height: 17px; accent-color: var(--emerald); cursor: pointer;',
        onChange: () => api.updateProfile(p.id, { isEnabledForBurst: enableCheck.checked })
      });

      grid.appendChild(
        h('div', { class: `profile-card ${p.isEnabledForBurst ? '' : 'disabled'}` },
          h('div', { class: 'space-between' },
            h('div', { class: 'row grow' },
              enableCheck,
              h('span', { class: 'dot', style: `background: ${p.colorHex || '#00E5FF'};` }),
              h('div', { class: 'grow' },
                h('div', { style: 'font-weight: 700;', text: p.name }),
                h('div', { class: 'card-sub mono', text: p.googleEmail || 'Belum ada email terdeteksi' })
              )
            ),
            h('span', { class: `badge ${p.hasAuth ? 'green' : 'red'}`, text: p.hasAuth ? 'SAPISID OK' : 'BELUM LOGIN' })
          ),
          h('div', { class: 'row' }, dsSelect, rowSelect),
          h('div', { class: 'row-wrap' },
            h('button', {
              class: 'btn btn-cyan btn-sm',
              text: 'Login Google',
              onClick: () => api.openProfileBrowser(p.id, 'https://docs.google.com/forms/u/0/')
            }),
            h('button', {
              class: 'btn btn-ghost btn-sm',
              text: 'Tempel Cookies',
              onClick: () => openPasteCookieModal(p)
            }),
            h('button', {
              class: 'btn btn-amber btn-sm',
              text: 'Reset Sesi',
              onClick: async () => {
                if (confirm(`Reset sesi & cookies '${p.name}'?`)) {
                  await api.clearProfileSession(p.id);
                  showToast('Sesi profile direset');
                }
              }
            }),
            h('button', {
              class: 'btn btn-danger btn-sm',
              text: 'Hapus',
              onClick: async () => {
                if (confirm(`Hapus profile '${p.name}'?`)) {
                  await api.deleteProfile(p.id);
                  showToast('Profile dihapus');
                }
              }
            })
          )
        )
      );
    }
  }

  function renderCsvTab(csvDatasets, csvRows, settings) {
    const chips = $('csvDatasetChips');
    chips.textContent = '';

    if (csvDatasets.length === 0) {
      $('csvActiveCard').classList.add('hidden');
      $('csvEmptyCard').classList.remove('hidden');
      selectedCsvDatasetId = 0;
      return;
    }

    if (!csvDatasets.some((d) => d.id === selectedCsvDatasetId)) {
      selectedCsvDatasetId = settings.activeCsvDatasetId && csvDatasets.some((d) => d.id === settings.activeCsvDatasetId)
        ? settings.activeCsvDatasetId
        : csvDatasets[0].id;
    }

    for (const d of csvDatasets) {
      const isGlobal = d.id === settings.activeCsvDatasetId;
      chips.appendChild(
        h('button', {
          class: `chip ${d.id === selectedCsvDatasetId ? 'active' : ''}`,
          text: `${isGlobal ? '★ ' : ''}${d.name} (${d.rowCount})`,
          onClick: () => {
            selectedCsvDatasetId = d.id;
            render();
          }
        })
      );
    }

    const activeDs = csvDatasets.find((d) => d.id === selectedCsvDatasetId) || csvDatasets[0];
    const rows = csvRows.filter((r) => r.datasetId === activeDs.id).sort((a, b) => a.rowIndex - b.rowIndex);
    const isGlobalDs = activeDs.id === settings.activeCsvDatasetId;

    $('csvActiveCard').classList.remove('hidden');
    $('csvEmptyCard').classList.add('hidden');
    $('csvActiveTitle').textContent = activeDs.name;
    $('csvActiveSub').textContent = `${rows.length} baris • ${isGlobalDs ? `CSV Default Global (baris aktif #${Math.min(settings.currentCsvIndex + 1, Math.max(1, rows.length))})` : 'Klik "Pakai" pada baris untuk jadikan target default global'}`;

    const tbody = $('csvRowsBody');
    tbody.textContent = '';
    if (rows.length === 0) {
      tbody.appendChild(h('tr', null, h('td', { colspan: '7', class: 'empty-state', text: 'CSV ini belum memiliki baris.' })));
      return;
    }

    for (const r of rows) {
      const isActive = isGlobalDs && r.rowIndex === settings.currentCsvIndex;
      const stCls = r.status === 'SUCCESS' ? 'green' : r.status === 'FAILED' ? 'red' : 'muted';
      tbody.appendChild(
        h('tr', { class: isActive ? 'active-row' : '' },
          h('td', { class: 'mono', text: String(r.rowIndex + 1) }),
          h('td', { class: 'mono', text: r.email || '-' }),
          h('td', { text: r.nama || '-' }),
          h('td', { class: 'mono', text: r.nomor || '-' }),
          h('td', {
            class: 'mono',
            style: 'max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;',
            title: r.fotoKendaraan || '',
            text: r.fotoKendaraan || '-'
          }),
          h('td', null, h('span', { class: `badge ${stCls}`, text: r.status || 'PENDING' })),
          h('td', null,
            h('div', { class: 'row' },
              h('button', {
                class: `btn btn-sm ${isActive ? 'btn-emerald' : 'btn-ghost'}`,
                text: isActive ? 'Aktif' : 'Pakai',
                onClick: () => api.updateSettings({ activeCsvDatasetId: activeDs.id, currentCsvIndex: r.rowIndex })
              }),
              h('button', {
                class: 'btn btn-ghost btn-sm',
                text: 'Edit',
                onClick: () => openRowModal(activeDs.id, r)
              }),
              h('button', {
                class: 'btn btn-danger btn-sm',
                text: '✕',
                onClick: () => api.deleteCsvRow(r.id)
              })
            )
          )
        )
      );
    }
  }

  function renderReportsTab(reports) {
    const okCount = reports.filter((r) => r.outcome === 'SUKSES').length;
    $('reportsSummarySub').textContent = `${reports.length} respon terakhir (SUKSES: ${okCount} | GAGAL: ${reports.length - okCount})`;
    const tbody = $('reportsBody');
    tbody.textContent = '';
    if (reports.length === 0) {
      tbody.appendChild(h('tr', null, h('td', { colspan: '8', class: 'empty-state', text: 'Belum ada laporan respon server.' })));
      return;
    }

    for (const r of reports) {
      tbody.appendChild(
        h('tr', null,
          h('td', { class: 'mono', text: formatTime(r.timestamp) }),
          h('td', { text: r.profileName }),
          h('td', null, h('span', { class: `badge ${r.outcome === 'SUKSES' ? 'green' : 'red'}`, text: r.outcome })),
          h('td', { class: 'mono', text: `${r.phase} (${r.attempt}/${r.maxAttempts})` }),
          h('td', { class: 'mono', text: String(r.statusCode ?? '-') }),
          h('td', { class: 'mono', text: r.durationMs != null ? `${r.durationMs}ms` : '-' }),
          h('td', {
            class: 'mono',
            style: 'max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;',
            title: r.detail || '',
            text: r.detail || '-'
          }),
          h('td', null,
            h('button', {
              class: 'btn btn-ghost btn-sm',
              text: 'Lihat',
              onClick: () => openReportDetailModal(r.id)
            })
          )
        )
      );
    }
  }

  // Event bindings
  document.querySelectorAll('.nav-btn').forEach((btn) => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  $('copyWaBtn').addEventListener('click', async () => {
    await api.copyText('085155369470');
    showToast('Nomor WA 085155369470 disalin');
  });

  $('toggleOverlayTopBtn').addEventListener('click', () => api.toggleOverlay());
  $('toggleOverlayHudBtn').addEventListener('click', () => api.toggleOverlay());
  $('minimizeTopBtn').addEventListener('click', () => api.minimizeMainWindow());
  $('themeToggleBtn').addEventListener('click', () => {
    if (state) api.updateSettings({ isDarkTheme: !state.settings.isDarkTheme });
  });
  $('exitTopBtn').addEventListener('click', () => {
    if (confirm('Keluar dari GForm Joki? Watcher, WA Web, dan Popup ImGui akan dihentikan sepenuhnya.')) {
      api.exitApp();
    }
  });

  $('startWatcherBtn').addEventListener('click', () => api.startWatcher());
  $('stopWatcherBtn').addEventListener('click', () => api.stopWatcher());
  $('gotoWaWebBtn').addEventListener('click', () => switchTab('waweb'));
  $('gotoProfilesBtn').addEventListener('click', () => switchTab('profiles'));

  document.querySelectorAll('.seg-btn[data-source]').forEach((btn) => {
    btn.addEventListener('click', () => {
      api.updateSettings({ waLinkSourceMode: btn.dataset.source });
      if (btn.dataset.source !== 'CLIPBOARD') mountWaWebView();
    });
  });

  $('onlyFormsCheck').addEventListener('change', (e) => api.updateSettings({ onlyFormsGleLinks: e.target.checked }));
  $('minimizeTrayCheck').addEventListener('change', (e) => api.updateSettings({ minimizeToTray: e.target.checked }));
  $('spamModeCheck').addEventListener('change', (e) => api.updateSettings({ spamMode: e.target.checked }));
  $('compressPhotoCheck').addEventListener('change', (e) => api.updateSettings({ compressPhotoEnabled: e.target.checked }));
  $('rowModeSelect').addEventListener('change', (e) => api.updateSettings({ multiProfileRowMode: e.target.value }));

  $('saveApiConfigBtn').addEventListener('click', async () => {
    await api.updateSettings({
      apiMaxAttempts: Math.max(1, parseInt($('apiMaxAttemptsInput').value, 10) || 20),
      spamMaxShots: Math.max(1, parseInt($('spamMaxShotsInput').value, 10) || 20),
      spamIntervalMinMs: Math.max(0, parseInt($('spamMinMsInput').value, 10) || 0),
      spamIntervalMaxMs: Math.max(0, parseInt($('spamMaxMsInput').value, 10) || 0)
    });
    showToast('Konfigurasi API disimpan');
  });

  $('fireManualBtn').addEventListener('click', () => api.fireManual($('manualUrlInput').value, 'MANUAL'));
  $('simWaBtn').addEventListener('click', () => api.simulateWa($('simWaInput').value, 'WA Test'));
  $('clearConsoleBtn').addEventListener('click', () => api.clearConsole());

  // WA Web tab actions
  $('waWatcherToggleBtn').addEventListener('click', () => {
    if (!state) return;
    const active = state.settings.isWatcherArmed || state.isBurstRunning;
    if (active) api.stopWatcher();
    else api.startWatcher();
  });
  $('waScanNowBtn').addEventListener('click', () => {
    api.triggerWaWebScan();
    showToast('Memindai chat WA Web...');
  });
  $('waReloadBtn').addEventListener('click', () => {
    api.reloadWaWeb();
    showToast('Memuat ulang WA Web...');
  });
  $('waResetBtn').addEventListener('click', async () => {
    if (confirm('Reset sesi login WA Web? Anda perlu scan QR ulang.')) {
      await api.resetWaWebSession();
      showToast('Sesi WA Web direset');
    }
  });
  $('waSourceWarnBanner').addEventListener('click', () => {
    api.updateSettings({ waLinkSourceMode: 'WA_WEB' });
    showToast('Sumber link diubah ke WA Web');
  });

  // Profiles
  $('addProfileBtn').addEventListener('click', openAddProfileModal);

  // CSV
  $('importCsvFileBtn').addEventListener('click', async () => {
    const res = await api.pickAndImportCsv();
    if (res?.ok) {
      selectedCsvDatasetId = res.datasetId;
      showToast(`CSV diimpor (${res.count} baris)`);
    } else if (!res?.canceled) {
      showToast('Gagal impor CSV / format tidak valid');
    }
  });
  $('pasteCsvBtn').addEventListener('click', openPasteCsvModal);
  $('clearAllCsvBtn').addEventListener('click', async () => {
    if (confirm('Hapus semua daftar CSV?')) {
      await api.clearAllCsvDatasets();
      showToast('Semua CSV dihapus');
    }
  });
  $('addCsvRowBtn').addEventListener('click', () => {
    if (selectedCsvDatasetId) openRowModal(selectedCsvDatasetId, null);
  });
  $('editCsvRawBtn').addEventListener('click', () => {
    const ds = state?.csvDatasets?.find((d) => d.id === selectedCsvDatasetId);
    if (ds) openEditCsvRawModal(ds);
  });
  $('deleteCsvDatasetBtn').addEventListener('click', async () => {
    const ds = state?.csvDatasets?.find((d) => d.id === selectedCsvDatasetId);
    if (ds && confirm(`Hapus CSV '${ds.name}'?`)) {
      await api.deleteCsvDataset(ds.id);
      showToast('CSV dihapus');
    }
  });

  // Reports
  $('exportReportsBtn').addEventListener('click', async () => {
    const res = await api.exportReports();
    if (res?.ok) showToast(`2 file laporan disimpan ke ${res.dir}`);
    else if (res?.reason === 'empty') showToast('Belum ada laporan atau log tercatat');
  });
  $('clearAllReportsBtn').addEventListener('click', async () => {
    if (confirm('Hapus semua laporan & log kegiatan?')) {
      await api.clearAllReports();
      showToast('Laporan dibersihkan');
    }
  });

  // Modal close
  $('modalCloseBtn').addEventListener('click', closeModal);
  $('modalBackdrop').addEventListener('click', (e) => {
    if (e.target === $('modalBackdrop')) closeModal();
  });

  // Init
  api.onState((snapshot) => {
    state = snapshot;
    render();
  });
  api.getState().then((snapshot) => {
    state = snapshot;
    render();
  });
})();
