'use strict';

(function () {
  const api = window.gformApi;
  let state = null;
  let activeTab = 'hud';
  let activeLogSubTab = 'status';
  let statusDataFilter = 'ALL';
  let selectedCsvDatasetId = 0;
  let lastConsoleId = -1;
  let waWebMounted = false;
  let toastTimer = null;

  const $ = (id) => document.getElementById(id);

  let cachedAppVersion = '';
  function resolvePlatformLabel(raw) {
    const p = String(raw || api?.platform || '').toLowerCase();
    if (p === 'linux') return 'LINUX';
    if (p === 'darwin') return 'MACOS';
    return 'WINDOWS';
  }
  function updateBrandBadge(rawPlatform, rawLabel, rawVersion, portableInfo) {
    const pill = $('brandPlatformPill');
    if (!pill) return;
    const osLabel = rawLabel || resolvePlatformLabel(rawPlatform);
    const ver = String(rawVersion || cachedAppVersion || '').trim();
    if (ver) cachedAppVersion = ver;
    if (portableInfo && portableInfo.isPortable && portableInfo.instanceLabel) {
      const shortName = portableInfo.instanceLabel.length > 18
        ? `${portableInfo.instanceLabel.slice(0, 17)}…`
        : portableInfo.instanceLabel;
      pill.textContent = `PORTABLE • ${shortName}`;
      pill.title = `Clone Portable: ${portableInfo.instanceLabel}\nData: ${portableInfo.dataDir || '-'}\nKlik untuk buka folder data`;
    } else {
      pill.textContent = ver ? `${osLabel} v${ver}` : osLabel;
      pill.title = portableInfo?.dataDir
        ? `Folder Data: ${portableInfo.dataDir}\nKlik untuk buka folder data`
        : 'Klik untuk buka folder data';
    }
    pill.style.cursor = 'pointer';
  }
  updateBrandBadge(api?.platform, '', '', null);
  if (api && typeof api.getAppVersion === 'function') {
    api.getAppVersion().then((ver) => updateBrandBadge(api?.platform, '', ver, state?.portableInfo)).catch(() => {});
  }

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
  let activeModalCleanup = null;
  let modalLocked = false;

  function openModal({ title, bodyNodes, footerNodes, wide = false, onClose = null }) {
    if (activeModalCleanup) {
      try { activeModalCleanup(); } catch { /* ignore */ }
      activeModalCleanup = null;
    }
    activeModalCleanup = onClose;
    modalLocked = false;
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

  function closeModal(force = false) {
    if (modalLocked && force !== true) return;
    modalLocked = false;
    $('modalBackdrop').classList.remove('open');
    if (activeModalCleanup) {
      try { activeModalCleanup(); } catch { /* ignore */ }
      activeModalCleanup = null;
    }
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
      class: 'textarea mono',
      style: 'min-height: 150px;',
      placeholder: 'Tempel header Cookie (SAPISID=...; __Secure-1PAPISID=...), format "Cookie: ...", atau JSON array dari ekstensi browser / salinan Android.'
    });
    const statusText = h('div', {
      class: 'card-sub mono',
      text: 'Tempel cookies dari Chrome, Android, atau komputer lain. Cookies lama profile ini akan diganti.'
    });

    const updatePreview = () => {
      const raw = String(cookieArea.value || '').trim();
      if (!raw) {
        statusText.textContent = 'Tempel cookies dari Chrome, Android, atau komputer lain. Cookies lama profile ini akan diganti.';
        return;
      }

      // Extract optional GMAIL:/EMAIL:/Akun: header line
      let detectedEmail = '';
      const remainingLines = [];
      for (const line of raw.split(/\r?\n/)) {
        const metaMatch = line.trim().match(/^(?:gmail|email|akun)\s*:\s*(.+)$/i);
        if (metaMatch && remainingLines.length === 0) {
          if (!detectedEmail) detectedEmail = metaMatch[1].trim();
          continue;
        }
        remainingLines.push(line);
      }
      if (detectedEmail) {
        emailInput.value = detectedEmail;
      }

      const body = remainingLines.join('\n').replace(/^cookie\s*:\s*/i, '').trim();
      let count = 0;
      let hasSapisid = false;
      if (body.startsWith('[')) {
        try {
          const arr = JSON.parse(body);
          if (Array.isArray(arr)) {
            count = arr.filter((i) => i && i.name && i.value !== undefined && String(i.value).trim()).length;
            hasSapisid = arr.some((i) => i && ['SAPISID', '__Secure-1PAPISID', '__Secure-3PAPISID'].includes(String(i.name || '').trim()) && String(i.value || '').trim());
          }
        } catch {
          count = 0;
        }
      }
      if (count === 0 && body) {
        const cleaned = body.replace(/\r?\n/g, ';');
        const seen = new Set();
        for (const seg of cleaned.split(';')) {
          const idx = seg.indexOf('=');
          if (idx > 0) {
            const k = seg.slice(0, idx).trim();
            const v = seg.slice(idx + 1).trim();
            if (k && v) {
              seen.add(k);
              if (k === 'SAPISID' || k === '__Secure-1PAPISID' || k === '__Secure-3PAPISID') hasSapisid = true;
            }
          }
        }
        count = seen.size;
      }
      const emailInfo = (detectedEmail || emailInput.value.trim()) ? ` • ${detectedEmail || emailInput.value.trim()}` : '';
      statusText.textContent = count === 0
        ? 'Format belum dikenali. Gunakan "name=value; ...", "GMAIL: ...\\nCOOKIE: ...", atau JSON array.'
        : `Terdeteksi ${count} cookie • ${hasSapisid ? 'SAPISID OK' : 'SAPISID belum ditemukan'}${emailInfo}`;
    };

    cookieArea.addEventListener('input', updatePreview);

    openModal({
      title: `Tempel Cookies — ${profile.name}`,
      wide: true,
      bodyNodes: [
        h('div', {
          class: 'card-sub',
          text: 'Kompatibel dengan salinan dari Android, Windows, Linux (format GMAIL + COOKIE), header DevTools Chrome, atau JSON cookie extension. Jika teks memuat baris GMAIL, kolom email terisi otomatis.'
        }),
        h('div', null, h('label', { class: 'field-label', text: 'Email Akun (opsional)' }), emailInput),
        h('div', null,
          h('div', { class: 'space-between', style: 'margin-bottom: 6px;' },
            h('label', { class: 'field-label', style: 'margin-bottom: 0;', text: 'Cookie Header / JSON' }),
            h('div', { class: 'row', style: 'gap: 6px;' },
              h('button', {
                class: 'btn btn-ghost btn-sm',
                text: 'Tempel dari Clipboard',
                onClick: async () => {
                  const clip = await api.readClipboard();
                  if (clip && String(clip).trim()) {
                    cookieArea.value = String(clip).trim();
                    updatePreview();
                    showToast('Isi clipboard ditempel.');
                  } else {
                    showToast('Clipboard kosong.');
                  }
                }
              }),
              h('button', {
                class: 'btn btn-ghost btn-sm',
                text: 'Bersihkan',
                onClick: () => {
                  cookieArea.value = '';
                  updatePreview();
                }
              })
            )
          ),
          cookieArea
        ),
        statusText
      ],
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: closeModal }),
        h('button', {
          class: 'btn btn-cyan',
          text: 'Simpan Cookies',
          onClick: async () => {
            const res = await api.pasteProfileCookies(profile.id, cookieArea.value, emailInput.value);
            if (!res || !res.ok) {
              showToast(res?.error || 'Format cookies kosong atau tidak valid.');
              return;
            }
            closeModal();
            const em = res.email ? ` • ${res.email}` : '';
            showToast(res.hasAuth
              ? `Cookies tersimpan (${res.cookieCount} item • SAPISID OK${em})!`
              : `Cookies disimpan (${res.cookieCount} item${em}), namun SAPISID belum terdeteksi.`);
          }
        })
      ]
    });
  }

  function openImportProfilesModal(info) {
    let applied = false;
    const listNodes = (info.accounts || []).map((acc, idx) =>
      h('div', {
        class: 'space-between',
        style: 'padding: 8px 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--card-elev);'
      },
        h('div', { class: 'grow' },
          h('div', { style: 'font-weight: 700; font-size: 13px;', text: `${idx + 1}. ${acc.name}` }),
          h('div', { class: 'card-sub mono', text: acc.googleEmail || 'Tanpa email' })
        ),
        h('div', { class: 'row', style: 'gap: 6px;' },
          h('span', { class: 'badge cyan', text: `${acc.cookieCount} cookie` }),
          h('span', { class: `badge ${acc.hasAuth ? 'green' : 'amber'}`, text: acc.hasAuth ? 'SAPISID OK' : 'KOSONG' })
        )
      )
    );

    const failList = Array.isArray(info.failed) ? info.failed : [];
    const warningNode = failList.length > 0
      ? h('div', {
          class: 'link-import-banner error',
          text: `Sebagian file dilewati:\n${failList.map((x) => `• ${x.fileName}: ${x.error}`).join('\n')}`
        })
      : null;

    const runImport = async (mode) => {
      if (mode === 'REPLACE' && !confirm(`Semua akun yang ada saat ini akan diganti dengan ${info.totalCount} akun dari file ini. Lanjutkan?`)) {
        return;
      }
      const payload = info.previewToken
        ? { previewToken: info.previewToken, mode }
        : { filePath: info.filePath, mode };
      const res = await api.applyImportProfiles(payload);
      if (!res || !res.ok) {
        showToast(res?.error || 'Gagal mengimpor akun.');
        return;
      }
      applied = true;
      closeModal(true);
      showToast(mode === 'REPLACE'
        ? `Import selesai: ${res.createdCount} akun dimuat.`
        : `Import selesai: ${res.createdCount} baru, ${res.updatedCount} diperbarui.`);
    };

    const bodyNodes = [
      h('div', {
        class: 'card-sub',
        text: `Ditemukan ${info.totalCount} akun${info.platform ? ` (sumber: ${info.platform})` : ''}. Pilih "Gabung & Perbarui" agar akun lain tetap aman, atau "Ganti Semua" untuk menyamakan persis dengan file.`
      })
    ];
    if (warningNode) bodyNodes.push(warningNode);
    bodyNodes.push(
      h('div', {
        style: 'display: flex; flex-direction: column; gap: 6px; max-height: 280px; overflow-y: auto;'
      }, ...listNodes)
    );

    openModal({
      title: `Import Akun — ${info.fileName}`,
      wide: true,
      onClose: () => {
        if (!applied && info.previewToken) {
          api.discardAccountLinkPreview(info.previewToken);
        }
      },
      bodyNodes,
      footerNodes: [
        h('button', { class: 'btn btn-ghost', text: 'Batal', onClick: () => closeModal() }),
        h('button', { class: 'btn btn-amber', text: 'Ganti Semua', onClick: () => runImport('REPLACE') }),
        h('button', { class: 'btn btn-emerald', text: 'Gabung & Perbarui', onClick: () => runImport('MERGE') })
      ]
    });
  }

  function openImportProfilesLinkModal() {
    const savedUrl = state?.settings?.lastAccountImportUrl || '';
    const profiles = (state?.profiles || []).filter((p) => p.hasAuth || (p.cookieLength || 0) > 0);

    let inspected = null;
    let selectedIds = new Set();
    let isBusy = false;

    const urlInput = h('input', {
      class: 'input grow',
      value: savedUrl,
      placeholder: 'https://drive.google.com/file/d/... atau folder Google Drive'
    });
    const pasteBtn = h('button', {
      class: 'btn btn-ghost btn-sm',
      text: 'Tempel',
      onClick: async () => {
        if (isBusy) return;
        const clip = await api.readClipboard();
        if (clip && clip.trim()) {
          urlInput.value = clip.trim();
          resetInspected();
          syncButtons();
        } else {
          showToast('Clipboard kosong');
        }
      }
    });

    const authSelect = h('select', { class: 'select' },
      h('option', { value: 'auto', text: 'Otomatis (Publik → Akun Login)' }),
      h('option', { value: 'public', text: 'Publik saja (tanpa login)' }),
      ...profiles.map((p) =>
        h('option', {
          value: String(p.id),
          text: `Akun: ${p.name}${p.googleEmail ? ` (${p.googleEmail})` : ''}`
        })
      )
    );

    const statusBox = h('div', { class: 'link-import-banner hidden' });
    const folderContainer = h('div', { class: 'hidden' });

    const cancelBtn = h('button', { class: 'btn btn-ghost', text: 'Tutup', onClick: () => closeModal() });
    const primaryBtn = h('button', { class: 'btn btn-cyan', text: 'Muat Akun' });

    function setStatus(kind, message) {
      if (!message) {
        statusBox.className = 'link-import-banner hidden';
        statusBox.textContent = '';
        return;
      }
      statusBox.className = `link-import-banner ${kind}`;
      statusBox.textContent = message;
    }

    function setBusy(nextBusy) {
      isBusy = nextBusy;
      modalLocked = nextBusy;
      urlInput.disabled = nextBusy;
      pasteBtn.disabled = nextBusy;
      authSelect.disabled = nextBusy;
      cancelBtn.disabled = nextBusy;
      syncButtons();
    }

    function resetInspected() {
      inspected = null;
      selectedIds = new Set();
      folderContainer.classList.add('hidden');
      folderContainer.textContent = '';
    }

    function syncButtons() {
      if (isBusy) {
        primaryBtn.disabled = true;
        return;
      }
      if (inspected) {
        const count = selectedIds.size;
        primaryBtn.className = 'btn btn-emerald';
        primaryBtn.textContent = count > 0 ? `Muat ${count} File Terpilih` : 'Pilih File Dulu';
        primaryBtn.disabled = count === 0;
      } else {
        const hasUrl = Boolean(urlInput.value.trim());
        primaryBtn.className = 'btn btn-cyan';
        primaryBtn.textContent = looksLikeDriveFolderUrl(urlInput.value) ? 'Cek Isi Folder' : 'Muat Akun';
        primaryBtn.disabled = !hasUrl;
      }
    }

    function renderFolderList() {
      folderContainer.textContent = '';
      if (!inspected) {
        folderContainer.classList.add('hidden');
        return;
      }
      folderContainer.classList.remove('hidden');

      const files = inspected.files || [];
      const header = h('div', { class: 'drive-list-header' },
        h('div', null,
          h('div', { style: 'font-weight: 700; font-size: 12px;', text: `📁 ${inspected.folderName}` }),
          h('div', {
            class: 'card-sub mono',
            text: `${files.length} file backup akun${inspected.skippedCount > 0 ? ` • ${inspected.skippedCount} non-JSON dilewati` : ''}`
          })
        ),
        h('div', { class: 'row' },
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: 'Pilih Semua',
            disabled: files.length === 0,
            onClick: () => {
              selectedIds = new Set(files.map((f) => f.id));
              renderFolderList();
              syncButtons();
            }
          }),
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: 'Kosongkan',
            disabled: files.length === 0,
            onClick: () => {
              selectedIds = new Set();
              renderFolderList();
              syncButtons();
            }
          }),
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: '↻ Muat Ulang',
            onClick: () => runInspect(true)
          })
        )
      );

      const scroll = h('div', { class: 'drive-list-scroll' });
      if (files.length === 0) {
        scroll.appendChild(
          h('div', {
            class: 'empty-state',
            style: 'border: none; border-radius: 0;',
            text: inspected.skippedCount > 0
              ? 'Tidak ada file .json / .txt backup akun di folder ini (hanya file lain yang dilewati).'
              : 'Folder kosong atau tidak ada file backup akun yang dapat dibaca.'
          })
        );
      } else {
        for (const f of files) {
          const isChecked = selectedIds.has(f.id);
          const cb = h('input', {
            type: 'checkbox',
            checked: isChecked,
            onChange: () => {
              if (cb.checked) selectedIds.add(f.id);
              else selectedIds.delete(f.id);
              syncButtons();
            }
          });
          const extBadge = h('span', {
            class: 'badge green',
            text: String(f.name || '').toLowerCase().endsWith('.txt') ? 'TXT' : 'JSON'
          });
          scroll.appendChild(
            h('label', { class: 'drive-file-row' },
              cb,
              h('div', { class: 'grow' },
                h('div', {
                  class: 'mono',
                  style: 'font-size: 12px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;',
                  title: f.displayName || f.name,
                  text: f.name
                }),
                f.modifiedText ? h('div', { class: 'card-sub mono', text: `Diubah: ${f.modifiedText}` }) : null
              ),
              extBadge
            )
          );
        }
      }

      folderContainer.appendChild(h('div', { class: 'drive-list-box' }, header, scroll));
      if (files.length >= 50) {
        folderContainer.appendChild(
          h('div', {
            class: 'card-sub',
            style: 'margin-top: 6px;',
            text: 'Catatan: tampilan folder Google Drive publik menampilkan sekitar 50 file pertama. Jika ada lebih banyak, bagi ke beberapa folder atau impor langsung via link file.'
          })
        );
      }
    }

    async function runDownload(items, sourceUrl) {
      setBusy(true);
      setStatus('info', items.length === 1
        ? `Mengunduh ${items[0].name || 'backup akun'}...`
        : `Menyiapkan unduhan ${items.length} file backup akun...`
      );
      primaryBtn.textContent = 'Mengunduh...';
      try {
        const res = await api.downloadAccountLinkItems({
          items,
          sourceUrl,
          authOption: authSelect.value
        });
        if (!res || !res.ok) {
          setStatus('error', res?.error || 'Gagal mengunduh file backup akun.');
          return;
        }
        setBusy(false);
        closeModal(true);
        openImportProfilesModal(res);
      } catch (err) {
        setStatus('error', err?.message || 'Terjadi kesalahan saat mengunduh backup akun.');
      } finally {
        setBusy(false);
      }
    }

    async function runInspect(keepFolderBox = false) {
      const rawUrl = urlInput.value.trim();
      if (!rawUrl) {
        setStatus('error', 'Masukkan link folder/file Google Drive atau URL JSON backup akun terlebih dahulu.');
        return;
      }
      if (!keepFolderBox) resetInspected();
      setBusy(true);
      setStatus('info', looksLikeDriveFolderUrl(rawUrl)
        ? 'Memindai isi folder Google Drive...'
        : 'Memeriksa link & mengunduh backup akun...'
      );
      primaryBtn.textContent = 'Memuat...';
      try {
        const res = await api.inspectAccountLink(rawUrl, authSelect.value);
        if (!res || !res.ok) {
          resetInspected();
          setStatus('error', res?.error || 'Gagal membaca link backup akun.');
          return;
        }
        if (res.normalizedUrl) urlInput.value = res.normalizedUrl;
        if (res.isFolder) {
          inspected = res;
          selectedIds = new Set((res.files || []).map((f) => f.id));
          setStatus('', '');
          renderFolderList();
          if ((res.files || []).length === 0) {
            setStatus('info', res.skippedCount > 0
              ? `Folder terbuka, tetapi tidak ada file .json / .txt backup akun (${res.skippedCount} file non-JSON dilewati).`
              : 'Folder terbuka, tetapi belum ada file backup akun di dalamnya.'
            );
          }
        } else {
          await runDownload(res.files || [], res.normalizedUrl || rawUrl);
          return;
        }
      } catch (err) {
        resetInspected();
        setStatus('error', err?.message || 'Gagal memeriksa link.');
      } finally {
        setBusy(false);
      }
    }

    urlInput.addEventListener('input', () => {
      if (inspected) resetInspected();
      setStatus('', '');
      syncButtons();
    });
    urlInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && !isBusy && !inspected && urlInput.value.trim()) {
        runInspect(false);
      }
    });
    primaryBtn.addEventListener('click', () => {
      if (isBusy) return;
      if (inspected) {
        const chosen = (inspected.files || []).filter((f) => selectedIds.has(f.id));
        runDownload(chosen, inspected.normalizedUrl || urlInput.value.trim());
      } else {
        runInspect(false);
      }
    });

    const unsubProgress = api.onAccountLinkProgress((info) => {
      if (!info || !isBusy) return;
      setStatus('info', `Mengunduh (${info.index}/${info.total}): ${info.fileName}...`);
    });

    syncButtons();

    openModal({
      title: 'Impor Akun via Link / Google Drive',
      wide: true,
      onClose: () => {
        if (typeof unsubProgress === 'function') unsubProgress();
      },
      bodyNodes: [
        h('div', {
          class: 'card-sub',
          text: "Mendukung folder Google Drive, file Google Drive, dan URL .json / .txt backup akun langsung (termasuk Dropbox/GitHub). Pastikan izin berbagi Google Drive disetel ke 'Siapa saja yang memiliki link' (Pelihat), atau pilih akun Google yang sudah login."
        }),
        h('div', {
          class: 'link-import-banner info',
          style: 'border-color: rgba(255,179,0,0.45); background: rgba(255,179,0,0.12); color: var(--amber);',
          text: 'Keamanan: file backup akun berisi cookies login Google. Setelah selesai diimpor, sebaiknya matikan akses link publik atau hapus file dari Drive.'
        }),
        h('div', null,
          h('label', { class: 'field-label', text: 'Link Folder Google Drive / File JSON Akun' }),
          h('div', { class: 'row' }, urlInput, pasteBtn)
        ),
        h('div', null,
          h('label', { class: 'field-label', text: 'Akses Akun Google (opsional)' }),
          authSelect
        ),
        statusBox,
        folderContainer
      ],
      footerNodes: [cancelBtn, primaryBtn]
    });
    urlInput.focus();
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

  function looksLikeDriveFolderUrl(raw) {
    const low = String(raw || '').trim().toLowerCase();
    return low.includes('drive.google.com') &&
      (low.includes('/folders/') || low.includes('embeddedfolderview') || low.includes('folderview'));
  }

  function openImportCsvLinkModal() {
    const savedUrl = state?.settings?.lastCsvImportUrl || '';
    const profiles = (state?.profiles || []).filter((p) => p.hasAuth || (p.cookieLength || 0) > 0);

    let inspected = null; // { folderName, normalizedUrl, skippedCount, files }
    let selectedIds = new Set();
    let isBusy = false;

    const urlInput = h('input', {
      class: 'input grow',
      value: savedUrl,
      placeholder: 'https://drive.google.com/drive/folders/... atau link file CSV / Google Sheets'
    });
    const pasteBtn = h('button', {
      class: 'btn btn-ghost btn-sm',
      text: 'Tempel',
      onClick: async () => {
        if (isBusy) return;
        const clip = await api.readClipboard();
        if (clip && clip.trim()) {
          urlInput.value = clip.trim();
          resetInspected();
          syncButtons();
        } else {
          showToast('Clipboard kosong');
        }
      }
    });

    const authSelect = h('select', { class: 'select' },
      h('option', { value: 'auto', text: 'Otomatis (Publik → Akun Login)' }),
      h('option', { value: 'public', text: 'Publik saja (tanpa login)' }),
      ...profiles.map((p) =>
        h('option', {
          value: String(p.id),
          text: `Akun: ${p.name}${p.googleEmail ? ` (${p.googleEmail})` : ''}`
        })
      )
    );

    const overwriteCheck = h('input', { type: 'checkbox', checked: true });

    const statusBox = h('div', { class: 'link-import-banner hidden' });
    const folderContainer = h('div', { class: 'hidden' });

    const cancelBtn = h('button', { class: 'btn btn-ghost', text: 'Tutup', onClick: () => closeModal() });
    const primaryBtn = h('button', { class: 'btn btn-cyan', text: 'Muat Link' });

    function setStatus(kind, message) {
      if (!message) {
        statusBox.className = 'link-import-banner hidden';
        statusBox.textContent = '';
        return;
      }
      statusBox.className = `link-import-banner ${kind}`;
      statusBox.textContent = message;
    }

    function setBusy(nextBusy) {
      isBusy = nextBusy;
      modalLocked = nextBusy;
      urlInput.disabled = nextBusy;
      pasteBtn.disabled = nextBusy;
      authSelect.disabled = nextBusy;
      overwriteCheck.disabled = nextBusy;
      cancelBtn.disabled = nextBusy;
      syncButtons();
    }

    function resetInspected() {
      inspected = null;
      selectedIds = new Set();
      folderContainer.classList.add('hidden');
      folderContainer.textContent = '';
    }

    function syncButtons() {
      if (isBusy) {
        primaryBtn.disabled = true;
        return;
      }
      if (inspected) {
        const count = selectedIds.size;
        primaryBtn.className = 'btn btn-emerald';
        primaryBtn.textContent = count > 0 ? `Impor ${count} File Terpilih` : 'Pilih File Dulu';
        primaryBtn.disabled = count === 0;
      } else {
        const hasUrl = Boolean(urlInput.value.trim());
        primaryBtn.className = 'btn btn-cyan';
        primaryBtn.textContent = looksLikeDriveFolderUrl(urlInput.value) ? 'Cek Isi Folder' : 'Muat & Impor CSV';
        primaryBtn.disabled = !hasUrl;
      }
    }

    function renderFolderList() {
      folderContainer.textContent = '';
      if (!inspected) {
        folderContainer.classList.add('hidden');
        return;
      }
      folderContainer.classList.remove('hidden');

      const files = inspected.files || [];
      const currentNames = new Set(
        (state?.csvDatasets || []).map((d) => String(d.name || '').trim().toLowerCase())
      );

      const header = h('div', { class: 'drive-list-header' },
        h('div', null,
          h('div', { style: 'font-weight: 700; font-size: 12px;', text: `📁 ${inspected.folderName}` }),
          h('div', {
            class: 'card-sub mono',
            text: `${files.length} file CSV/Sheet ditemukan${inspected.skippedCount > 0 ? ` • ${inspected.skippedCount} file non-CSV dilewati` : ''}`
          })
        ),
        h('div', { class: 'row' },
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: 'Pilih Semua',
            disabled: files.length === 0,
            onClick: () => {
              selectedIds = new Set(files.map((f) => f.id));
              renderFolderList();
              syncButtons();
            }
          }),
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: 'Kosongkan',
            disabled: files.length === 0,
            onClick: () => {
              selectedIds = new Set();
              renderFolderList();
              syncButtons();
            }
          }),
          h('button', {
            class: 'btn btn-ghost btn-sm',
            text: '↻ Muat Ulang',
            onClick: () => runInspect(true)
          })
        )
      );

      const scroll = h('div', { class: 'drive-list-scroll' });
      if (files.length === 0) {
        scroll.appendChild(
          h('div', {
            class: 'empty-state',
            style: 'border: none; border-radius: 0;',
            text: inspected.skippedCount > 0
              ? 'Tidak ada file .csv / Google Sheets di folder ini (hanya file lain yang dilewati).'
              : 'Folder kosong atau tidak ada file CSV yang dapat dibaca.'
          })
        );
      } else {
        for (const f of files) {
          const isChecked = selectedIds.has(f.id);
          const exists = currentNames.has(String(f.name || '').trim().toLowerCase());
          const cb = h('input', {
            type: 'checkbox',
            checked: isChecked,
            onChange: () => {
              if (cb.checked) selectedIds.add(f.id);
              else selectedIds.delete(f.id);
              syncButtons();
            }
          });
          const kindBadge = f.kind === 'sheet'
            ? h('span', { class: 'badge green', text: 'SHEET' })
            : h('span', { class: 'badge cyan', text: 'CSV' });
          const existsBadge = exists
            ? h('span', { class: 'badge amber', text: overwriteCheck.checked ? 'UPDATE' : 'ADA' })
            : null;
          scroll.appendChild(
            h('label', { class: 'drive-file-row' },
              cb,
              h('div', { class: 'grow' },
                h('div', {
                  class: 'mono',
                  style: 'font-size: 12px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;',
                  title: f.displayName || f.name,
                  text: f.name
                }),
                f.modifiedText ? h('div', { class: 'card-sub mono', text: `Diubah: ${f.modifiedText}` }) : null
              ),
              existsBadge,
              kindBadge
            )
          );
        }
      }

      folderContainer.appendChild(h('div', { class: 'drive-list-box' }, header, scroll));
      if (files.length >= 50) {
        folderContainer.appendChild(
          h('div', {
            class: 'card-sub',
            style: 'margin-top: 6px;',
            text: 'Catatan: tampilan folder Google Drive publik menampilkan sekitar 50 file pertama. Jika ada lebih banyak, bagi ke beberapa folder atau impor langsung via link file.'
          })
        );
      }
    }

    async function runImport(items, sourceUrl) {
      setBusy(true);
      setStatus('info', items.length === 1
        ? `Mengunduh ${items[0].name || 'file CSV'}...`
        : `Menyiapkan unduhan ${items.length} file CSV...`
      );
      primaryBtn.textContent = 'Mengimpor...';
      try {
        const res = await api.importCsvLinkItems({
          items,
          sourceUrl,
          authOption: authSelect.value,
          overwriteExisting: overwriteCheck.checked
        });
        if (res.firstDatasetId) {
          selectedCsvDatasetId = res.firstDatasetId;
        }
        const okCount = (res.imported || []).length;
        const failList = res.failed || [];
        if (okCount > 0 && failList.length === 0) {
          const summary = okCount === 1
            ? `${res.imported[0].fileName} (${res.imported[0].count} baris, ${res.imported[0].action === 'updated' ? 'diperbarui' : 'baru'})`
            : `${okCount} CSV diimpor (${res.createdCount} baru, ${res.updatedCount} diperbarui)`;
          closeModal(true);
          showToast(summary);
          return;
        }
        if (okCount > 0 && failList.length > 0) {
          const failLines = failList.map((x) => `• ${x.fileName}: ${x.error}`).join('\n');
          setStatus('error', `${okCount} berhasil (${res.createdCount} baru, ${res.updatedCount} diperbarui), ${failList.length} gagal:\n${failLines}`);
          if (inspected) renderFolderList();
        } else {
          const failLines = failList.length > 1
            ? failList.map((x) => `• ${x.fileName}: ${x.error}`).join('\n')
            : (res.error || 'Gagal mengimpor file CSV.');
          setStatus('error', failLines);
        }
      } catch (err) {
        setStatus('error', err?.message || 'Terjadi kesalahan saat mengimpor CSV.');
      } finally {
        setBusy(false);
      }
    }

    async function runInspect(keepFolderBox = false) {
      const rawUrl = urlInput.value.trim();
      if (!rawUrl) {
        setStatus('error', 'Masukkan link folder/file Google Drive atau URL CSV terlebih dahulu.');
        return;
      }
      if (!keepFolderBox) resetInspected();
      setBusy(true);
      setStatus('info', looksLikeDriveFolderUrl(rawUrl)
        ? 'Memindai isi folder Google Drive...'
        : 'Memeriksa link & mengunduh CSV...'
      );
      primaryBtn.textContent = 'Memuat...';
      try {
        const res = await api.inspectCsvLink(rawUrl, authSelect.value);
        if (!res || !res.ok) {
          resetInspected();
          setStatus('error', res?.error || 'Gagal membaca link CSV.');
          return;
        }
        if (res.normalizedUrl) urlInput.value = res.normalizedUrl;
        if (res.isFolder) {
          inspected = res;
          selectedIds = new Set((res.files || []).map((f) => f.id));
          setStatus('', '');
          renderFolderList();
          if ((res.files || []).length === 0) {
            setStatus('info', res.skippedCount > 0
              ? `Folder terbuka, tetapi tidak ada file .csv / Google Sheets (${res.skippedCount} file non-CSV dilewati).`
              : 'Folder terbuka, tetapi belum ada file CSV di dalamnya.'
            );
          }
        } else {
          // Single file: immediately download & import
          await runImport(res.files || [], res.normalizedUrl || rawUrl);
          return;
        }
      } catch (err) {
        resetInspected();
        setStatus('error', err?.message || 'Gagal memeriksa link.');
      } finally {
        setBusy(false);
      }
    }

    urlInput.addEventListener('input', () => {
      if (inspected) resetInspected();
      setStatus('', '');
      syncButtons();
    });
    urlInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && !isBusy && !inspected && urlInput.value.trim()) {
        runInspect(false);
      }
    });
    overwriteCheck.addEventListener('change', () => {
      if (inspected) renderFolderList();
    });
    primaryBtn.addEventListener('click', () => {
      if (isBusy) return;
      if (inspected) {
        const chosen = (inspected.files || []).filter((f) => selectedIds.has(f.id));
        runImport(chosen, inspected.normalizedUrl || urlInput.value.trim());
      } else {
        runInspect(false);
      }
    });

    const unsubProgress = api.onCsvLinkProgress((info) => {
      if (!info || !isBusy) return;
      setStatus('info', `Mengunduh (${info.index}/${info.total}): ${info.fileName}...`);
    });

    syncButtons();

    openModal({
      title: 'Impor CSV via Link / Google Drive',
      wide: true,
      onClose: () => {
        if (typeof unsubProgress === 'function') unsubProgress();
      },
      bodyNodes: [
        h('div', {
          class: 'card-sub',
          text: "Mendukung link folder Google Drive, file Google Drive, Google Sheets, dan URL .csv langsung (termasuk Dropbox/GitHub). Pastikan izin berbagi Google Drive disetel ke 'Siapa saja yang memiliki link' (Pelihat), atau pilih akun Google yang sudah login."
        }),
        h('div', null,
          h('label', { class: 'field-label', text: 'Link Folder Google Drive / File CSV / Google Sheets' }),
          h('div', { class: 'row' }, urlInput, pasteBtn)
        ),
        h('div', { class: 'grid-2' },
          h('div', null,
            h('label', { class: 'field-label', text: 'Akses Akun Google (opsional)' }),
            authSelect
          ),
          h('label', { class: 'toggle-line', style: 'margin-top: 18px;' },
            h('div', null,
              h('div', { style: 'font-size: 11px; font-weight: 600;', text: 'Timpa CSV jika nama sama' }),
              h('div', { class: 'card-sub', text: 'Cocok untuk sync ulang folder Drive' })
            ),
            overwriteCheck
          )
        ),
        statusBox,
        folderContainer
      ],
      footerNodes: [cancelBtn, primaryBtn]
    });
    urlInput.focus();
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
    updateBrandBadge(state.platform, state.platformLabel, state.appVersion, state.portableInfo);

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

    // Auto-send WA Web report settings
    const autoSendOn = Boolean(settings.autoSendWaReport);
    const autoSendCheck = $('autoSendWaReportCheck');
    if (autoSendCheck) autoSendCheck.checked = autoSendOn;
    const autoSendLabel = $('autoSendWaToggleLabel');
    if (autoSendLabel) {
      autoSendLabel.textContent = autoSendOn ? 'ON' : 'OFF';
      autoSendLabel.style.color = autoSendOn ? 'var(--emerald)' : 'var(--muted)';
    }
    setInputIfIdle($('autoSendWaGroupInput'), settings.autoSendWaGroupName || 'simulasi');
    setInputIfIdle($('autoSendWaFormatSelect'), settings.autoSendWaFormat || 'TEXT');

    // BETA GitHub Actions Cloud Runner settings & live badge
    const ghOn = Boolean(settings.githubBetaEnabled);
    const ghCheck = $('githubBetaCheck');
    if (ghCheck) ghCheck.checked = ghOn;
    const ghLabel = $('githubBetaToggleLabel');
    if (ghLabel) {
      ghLabel.textContent = ghOn ? 'ON' : 'OFF';
      ghLabel.style.color = ghOn ? 'var(--amber)' : 'var(--muted)';
    }
    setInputIfIdle($('githubOwnerInput'), settings.githubOwner || '');
    setInputIfIdle($('githubRepoInput'), settings.githubRepo || '');
    setInputIfIdle($('githubBranchInput'), settings.githubBranch || 'main');
    setInputIfIdle($('githubWorkflowInput'), settings.githubWorkflowFile || 'gform-beta-runner.yml');
    setInputIfIdle($('githubTokenInput'), settings.githubToken || '');
    setInputIfIdle($('githubMaxMinutesInput'), settings.githubMaxMinutes || 120);
    setInputIfIdle($('githubRelayUrlInput'), settings.githubRelayUrl || '');
    setInputIfIdle($('githubRelaySecretInput'), settings.githubRelaySecret || '');

    const ghBadge = $('githubRunnerStatusBadge');
    const ghSub = $('githubRunnerStatusSub');
    if (ghBadge && ghSub) {
      const ghState = state.githubRunnerState || 'IDLE';
      if (!ghOn) {
        ghBadge.className = 'badge muted';
        ghBadge.textContent = 'STABIL LOKAL';
        ghSub.textContent = 'OFF = Mode Stabil (Lokal). ON = Pantau WA tetap di aplikasi, tembak API dari server GitHub private repo.';
      } else {
        const cls = ghState === 'STANDBY' ? 'green'
          : ghState === 'DISPATCHING' || ghState === 'FIRING' ? 'amber'
            : ghState === 'DONE' ? 'cyan'
              : ghState === 'ERROR' ? 'red' : 'muted';
        const labelMap = {
          IDLE: 'BETA SIAP',
          DISPATCHING: 'MEMICU RUNNER',
          STANDBY: 'STANDBY CLOUD',
          FIRING: 'MENEMBAK CLOUD',
          DONE: 'SELESAI (MATI)',
          ERROR: 'ERROR'
        };
        ghBadge.className = `badge ${cls}`;
        ghBadge.textContent = labelMap[ghState] || ghState;
        ghSub.textContent = state.githubStatusDetail || 'Runner otomatis berhenti & dibatalkan setelah misi selesai (hemat kuota).';
      }
    }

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
    renderReportsTab(reports, csvDatasets, csvRows);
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
              text: 'Salin Cookies',
              onClick: async () => {
                const res = await api.getProfileCookies(p.id);
                if (!res || !res.ok || !res.cookies) {
                  showToast('Cookies kosong. Login Google atau tempel cookies dulu.');
                  return;
                }
                const payload = res.formattedText || res.cookies;
                await api.copyText(payload);
                const em = res.email ? `${res.email} • ` : '';
                showToast(res.hasAuth
                  ? `Cookies disalin (${em}${res.cookieCount} item • SAPISID OK)`
                  : `Cookies disalin (${em}${res.cookieCount} item)`);
              }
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

  function buildStatusEntries(csvDatasets = [], csvRows = []) {
    const datasetNameMap = new Map();
    const datasetOrderMap = new Map();
    csvDatasets.forEach((ds, idx) => {
      datasetNameMap.set(ds.id, ds.name);
      datasetOrderMap.set(ds.id, idx);
    });

    return csvRows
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
        return {
          rowId: row.id,
          csvName,
          nama: String(row.nama || '').trim() || '-',
          nomor: String(row.nomor || '').trim() || '-',
          isSuccess,
          statusLabel: isSuccess ? 'SUKSES' : 'GAGAL'
        };
      });
  }

  function renderReportsTab(reports = [], csvDatasets = [], csvRows = []) {
    const statusEntries = buildStatusEntries(csvDatasets, csvRows);
    const suksesDataCount = statusEntries.filter((e) => e.isSuccess).length;
    const gagalDataCount = statusEntries.length - suksesDataCount;
    const filteredStatus = statusDataFilter === 'SUKSES'
      ? statusEntries.filter((e) => e.isSuccess)
      : statusDataFilter === 'GAGAL'
        ? statusEntries.filter((e) => !e.isSuccess)
        : statusEntries;

    const okCount = reports.filter((r) => r.outcome === 'SUKSES').length;

    const tabStatusBtn = $('logTabStatusBtn');
    const tabReportsBtn = $('logTabReportsBtn');
    tabStatusBtn.textContent = `Status Data (${statusEntries.length})`;
    tabReportsBtn.textContent = `Respon Server (${reports.length})`;
    tabStatusBtn.classList.toggle('active-cyan', activeLogSubTab === 'status');
    tabReportsBtn.classList.toggle('active-cyan', activeLogSubTab === 'reports');

    const filterAllBtn = $('statusFilterAllBtn');
    const filterSuksesBtn = $('statusFilterSuksesBtn');
    const filterGagalBtn = $('statusFilterGagalBtn');
    filterAllBtn.textContent = `Semua (${statusEntries.length})`;
    filterSuksesBtn.textContent = `SUKSES (${suksesDataCount})`;
    filterGagalBtn.textContent = `GAGAL (${gagalDataCount})`;
    filterAllBtn.classList.toggle('active-cyan', statusDataFilter === 'ALL');
    filterSuksesBtn.classList.toggle('active', statusDataFilter === 'SUKSES');
    filterGagalBtn.classList.toggle('active-red', statusDataFilter === 'GAGAL');

    $('logStatusPane').classList.toggle('hidden', activeLogSubTab !== 'status');
    $('logReportsPane').classList.toggle('hidden', activeLogSubTab !== 'reports');

    if (activeLogSubTab === 'status') {
      $('reportsSummarySub').textContent = `${statusEntries.length} data tercatat (SUKSES: ${suksesDataCount} | GAGAL: ${gagalDataCount})`;
    } else {
      $('reportsSummarySub').textContent = `${reports.length} respon terakhir (SUKSES: ${okCount} | GAGAL: ${reports.length - okCount})`;
    }

    const statusBody = $('dataStatusBody');
    statusBody.textContent = '';
    if (filteredStatus.length === 0) {
      const emptyMsg = statusDataFilter === 'SUKSES'
        ? 'Belum ada data berstatus SUKSES.'
        : statusDataFilter === 'GAGAL'
          ? 'Belum ada data berstatus GAGAL.'
          : 'Belum ada data SUKSES / GAGAL. Hasil tiap baris CSV muncul otomatis di sini dan ikut diekspor ke laporan_status_data.';
      statusBody.appendChild(h('tr', null, h('td', { colspan: '5', class: 'empty-state', text: emptyMsg })));
    } else {
      filteredStatus.forEach((entry, idx) => {
        statusBody.appendChild(
          h('tr', null,
            h('td', { class: 'mono', text: String(idx + 1) }),
            h('td', { class: 'mono', style: 'color: var(--cyan);', text: entry.csvName }),
            h('td', { style: 'font-weight: 600;', text: entry.nama }),
            h('td', { class: 'mono', text: entry.nomor }),
            h('td', null, h('span', { class: `badge ${entry.isSuccess ? 'green' : 'red'}`, text: entry.statusLabel }))
          )
        );
      });
    }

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
  $('brandPlatformPill').addEventListener('click', async () => {
    if (!api || typeof api.openDataDir !== 'function') return;
    const res = await api.openDataDir();
    if (!res || !res.ok) {
      showToast(res?.error || 'Gagal membuka folder data.');
    }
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
  $('exportProfilesBtn').addEventListener('click', async () => {
    const res = await api.exportProfiles();
    if (res && res.canceled) return;
    if (!res || !res.ok) {
      showToast(res?.error || 'Gagal export akun.');
      return;
    }
    showToast(`Berhasil export ${res.count} akun ke ${res.fileName}`);
  });
  $('importProfilesBtn').addEventListener('click', async () => {
    const res = await api.inspectImportProfiles();
    if (res && res.canceled) return;
    if (!res || !res.ok) {
      showToast(res?.error || 'File export akun tidak valid.');
      return;
    }
    openImportProfilesModal(res);
  });
  $('importProfilesLinkBtn').addEventListener('click', openImportProfilesLinkModal);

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
  $('importCsvLinkBtn').addEventListener('click', openImportCsvLinkModal);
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
  document.querySelectorAll('[data-log-tab]').forEach((btn) => {
    btn.addEventListener('click', () => {
      activeLogSubTab = btn.dataset.logTab === 'reports' ? 'reports' : 'status';
      if (state) render();
    });
  });
  document.querySelectorAll('[data-status-filter]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const f = btn.dataset.statusFilter;
      statusDataFilter = (f === 'SUKSES' || f === 'GAGAL') ? f : 'ALL';
      if (state) render();
    });
  });
  async function handleExportReports(mode) {
    const res = await api.exportReports(mode);
    if (res?.ok) {
      showToast(`${res.files?.length || 0} file laporan disimpan ke ${res.dir}`);
    } else if (res?.reason === 'empty') {
      const msg = mode === 'STATUS_ONLY'
        ? 'Belum ada data berstatus SUKSES atau GAGAL'
        : mode === 'LOGS_AND_REPORTS'
          ? 'Belum ada laporan respon server maupun log kegiatan'
          : 'Belum ada status data, laporan, atau log tercatat';
      showToast(msg);
    }
  }
  $('exportStatusOnlyBtn').addEventListener('click', () => handleExportReports('STATUS_ONLY'));
  $('exportLogsReportsBtn').addEventListener('click', () => handleExportReports('LOGS_AND_REPORTS'));
  $('exportReportsBtn').addEventListener('click', () => handleExportReports('ALL'));
  $('clearAllReportsBtn').addEventListener('click', async () => {
    if (confirm('Hapus semua status data (SUKSES/GAGAL), laporan respon server & log kegiatan? (Isi data CSV tetap aman, statusnya direset ke PENDING)')) {
      await api.clearAllReports();
      showToast('Status data, log & laporan respon dibersihkan');
    }
  });

  // Auto-send WA Web report controls
  $('autoSendWaReportCheck').addEventListener('change', async (e) => {
    const enabled = Boolean(e.target.checked);
    await api.updateSettings({ autoSendWaReport: enabled });
    showToast(enabled ? 'Auto-kirim laporan WA Web: AKTIF' : 'Auto-kirim laporan WA Web: NONAKTIF');
  });
  $('autoSendWaFormatSelect').addEventListener('change', async (e) => {
    await api.updateSettings({ autoSendWaFormat: e.target.value });
  });
  $('saveAutoSendWaBtn').addEventListener('click', async () => {
    const groupName = String($('autoSendWaGroupInput').value || '').trim() || 'simulasi';
    const format = $('autoSendWaFormatSelect').value || 'TEXT';
    $('autoSendWaGroupInput').value = groupName;
    await api.updateSettings({ autoSendWaGroupName: groupName, autoSendWaFormat: format });
    showToast(`Pengaturan WA Web disimpan (grup: "${groupName}")`);
  });
  $('testSendWaReportBtn').addEventListener('click', async () => {
    const groupName = String($('autoSendWaGroupInput').value || '').trim() || 'simulasi';
    const format = $('autoSendWaFormatSelect').value || 'TEXT';
    await api.updateSettings({ autoSendWaGroupName: groupName, autoSendWaFormat: format });
    const btn = $('testSendWaReportBtn');
    btn.disabled = true;
    const prevText = btn.textContent;
    btn.textContent = 'Mengirim...';
    try {
      const res = await api.sendStatusReportNow();
      showToast(res?.message || (res?.ok ? 'Laporan terkirim!' : 'Gagal mengirim laporan ke WA Web.'));
    } catch {
      showToast('Gagal mengirim laporan ke WA Web.');
    } finally {
      btn.disabled = false;
      btn.textContent = prevText;
    }
  });

  // BETA GitHub Actions Cloud Runner controls
  function readGithubFormPatch() {
    const rawMin = parseInt($('githubMaxMinutesInput').value, 10);
    return {
      githubOwner: String($('githubOwnerInput').value || '').trim(),
      githubRepo: String($('githubRepoInput').value || '').trim(),
      githubBranch: String($('githubBranchInput').value || 'main').trim() || 'main',
      githubWorkflowFile: String($('githubWorkflowInput').value || 'gform-beta-runner.yml').trim() || 'gform-beta-runner.yml',
      githubToken: String($('githubTokenInput').value || '').trim(),
      githubMaxMinutes: Number.isFinite(rawMin) ? Math.min(350, Math.max(5, rawMin)) : 120,
      githubRelayUrl: String($('githubRelayUrlInput').value || '').trim(),
      githubRelaySecret: String($('githubRelaySecretInput').value || '').trim()
    };
  }
  $('githubBetaCheck').addEventListener('change', async (e) => {
    const enabled = Boolean(e.target.checked);
    await api.updateSettings({ ...readGithubFormPatch(), githubBetaEnabled: enabled });
    showToast(enabled ? 'Mode BETA GitHub Runner: AKTIF' : 'Kembali ke Mode Stabil (Lokal)');
  });
  $('saveGithubConfigBtn').addEventListener('click', async () => {
    const patch = readGithubFormPatch();
    $('githubMaxMinutesInput').value = String(patch.githubMaxMinutes);
    await api.updateSettings(patch);
    showToast('Pengaturan GitHub Runner disimpan');
  });
  $('testGithubConnBtn').addEventListener('click', async () => {
    await api.updateSettings(readGithubFormPatch());
    const btn = $('testGithubConnBtn');
    btn.disabled = true;
    const prevText = btn.textContent;
    btn.textContent = 'Mengecek...';
    try {
      const res = await api.testGithubConnection();
      showToast(res?.message || (res?.ok ? 'Terhubung ke repo private!' : 'Gagal terhubung ke GitHub.'));
    } catch {
      showToast('Gagal menguji koneksi GitHub.');
    } finally {
      btn.disabled = false;
      btn.textContent = prevText;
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
