'use strict';

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function normalizeConfig(settings = {}) {
  const owner = String(settings.githubOwner || '').trim();
  const repo = String(settings.githubRepo || '').trim();
  const branch = String(settings.githubBranch || 'main').trim() || 'main';
  const workflowFile = String(settings.githubWorkflowFile || 'gform-beta-runner.yml').trim() || 'gform-beta-runner.yml';
  const token = String(settings.githubToken || '').trim();
  const relayUrl = String(settings.githubRelayUrl || '').trim().replace(/\/+$/, '');
  const relaySecret = String(settings.githubRelaySecret || '').trim();
  const hasRelay = Boolean(relayUrl && relaySecret);
  const rawMax = Number(settings.githubMaxMinutes);
  const maxMinutes = Number.isFinite(rawMax) ? Math.min(350, Math.max(5, Math.round(rawMax))) : 120;

  if (!owner || !repo || !token) {
    return {
      ok: false,
      owner,
      repo,
      branch,
      workflowFile,
      token,
      relayUrl,
      relaySecret,
      hasRelay,
      maxMinutes,
      error: 'Lengkapi Owner, Nama Repo, dan Token (PAT) GitHub terlebih dahulu.'
    };
  }
  if (!/^[a-zA-Z0-9._-]+$/.test(owner) || !/^[a-zA-Z0-9._-]+$/.test(repo)) {
    return {
      ok: false,
      owner,
      repo,
      branch,
      workflowFile,
      token,
      relayUrl,
      relaySecret,
      hasRelay,
      maxMinutes,
      error: 'Format Owner atau Nama Repo GitHub tidak valid.'
    };
  }
  return { ok: true, owner, repo, branch, workflowFile, token, relayUrl, relaySecret, hasRelay, maxMinutes, error: '' };
}

function ghHeaders(token, extra = {}) {
  return {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
    'User-Agent': 'gform-joki-desktop',
    ...extra
  };
}

function contentUrl(cfg, filePath) {
  const clean = filePath.split('/').map(encodeURIComponent).join('/');
  return `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/contents/${clean}`;
}

class GithubRunnerClient {
  async fetchRepoInfo(cfg) {
    const res = await fetch(`https://api.github.com/repos/${cfg.owner}/${cfg.repo}`, {
      headers: ghHeaders(cfg.token)
    });
    if (res.status === 401) {
      throw new Error('Token GitHub (PAT) tidak valid atau kedaluwarsa (HTTP 401).');
    }
    if (res.status === 403) {
      throw new Error('Akses ditolak oleh GitHub (HTTP 403). Periksa izin Token PAT.');
    }
    if (res.status === 404) {
      throw new Error(`Repo ${cfg.owner}/${cfg.repo} tidak ditemukan (HTTP 404).`);
    }
    if (!res.ok) {
      throw new Error(`Gagal membaca info repo GitHub (HTTP ${res.status}).`);
    }
    return res.json();
  }

  async ensureRepoAccess(cfg) {
    const info = await this.fetchRepoInfo(cfg);
    const isPrivate = Boolean(info && info.private === true);
    this.lastRepoIsPublic = !isPrivate;
    if (!isPrivate && !cfg.hasRelay) {
      throw new Error('DITOLAK: Repo PUBLIC wajib mengaktifkan Real-Time Relay (Relay URL & Relay Secret) agar cookie Google & data CSV tidak pernah masuk ke GitHub.');
    }
    return { info, isPrivate };
  }

  async getJsonFile(cfg, filePath, etag = '') {
    const headers = ghHeaders(cfg.token, etag ? { 'If-None-Match': etag } : {});
    const res = await fetch(`${contentUrl(cfg, filePath)}?ref=${encodeURIComponent(cfg.branch)}`, { headers });
    if (res.status === 304) return { notModified: true, notFound: false, etag, data: null };
    if (res.status === 404) return { notModified: false, notFound: true, etag: '', data: null };
    if (!res.ok) {
      throw new Error(`GitHub GET ${filePath} gagal (HTTP ${res.status}).`);
    }
    const nextEtag = res.headers.get('etag') || '';
    const meta = await res.json();
    const raw = meta.content ? Buffer.from(String(meta.content).replace(/\n/g, ''), 'base64').toString('utf8') : '';
    let data = null;
    try { data = raw ? JSON.parse(raw) : null; } catch { data = null; }
    return { notModified: false, notFound: false, sha: meta.sha || '', etag: nextEtag, data };
  }

  async putJsonFile(cfg, filePath, obj, message) {
    const serialized = JSON.stringify(obj);
    const contentB64 = Buffer.from(serialized, 'utf8').toString('base64');

    for (let attempt = 1; attempt <= 4; attempt++) {
      let sha = '';
      try {
        const g = await fetch(`${contentUrl(cfg, filePath)}?ref=${encodeURIComponent(cfg.branch)}`, {
          headers: ghHeaders(cfg.token)
        });
        if (g.ok) {
          const meta = await g.json();
          sha = meta.sha || '';
        }
      } catch {
        // ignore and proceed
      }

      const body = {
        message: message || `chore: update ${filePath}`,
        content: contentB64,
        branch: cfg.branch
      };
      if (sha) body.sha = sha;

      const res = await fetch(contentUrl(cfg, filePath), {
        method: 'PUT',
        headers: ghHeaders(cfg.token, { 'Content-Type': 'application/json' }),
        body: JSON.stringify(body)
      });
      if (res.ok) return true;
      if ((res.status === 409 || res.status === 422) && attempt < 4) {
        await sleep(250 * attempt);
        continue;
      }
      if (res.status === 403 || res.status === 404) {
        throw new Error(`Gagal menulis ${filePath} (HTTP ${res.status}). Pastikan PAT punya izin Contents: Read & Write.`);
      }
      throw new Error(`GitHub PUT ${filePath} gagal (HTTP ${res.status}).`);
    }
    return false;
  }

  async testConnection(settings) {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) return { ok: false, message: cfg.error, isPrivate: false };
    try {
      const { info: repoInfo, isPrivate } = await this.ensureRepoAccess(cfg);
      const repoTag = isPrivate ? 'PRIVATE' : 'PUBLIC • Relay-Only';
      const wfPath = `.github/workflows/${cfg.workflowFile}`;
      const wfRes = await fetch(`${contentUrl(cfg, wfPath)}?ref=${encodeURIComponent(cfg.branch)}`, {
        headers: ghHeaders(cfg.token)
      });
      if (!wfRes.ok) {
        return {
          ok: false,
          isPrivate,
          message: `Repo ${repoTag} terhubung, tetapi workflow "${wfPath}" tidak ditemukan di branch "${cfg.branch}".`
        };
      }
      const scriptRes = await fetch(`${contentUrl(cfg, 'runner/cloudRunner.js')}?ref=${encodeURIComponent(cfg.branch)}`, {
        headers: ghHeaders(cfg.token)
      });
      if (!scriptRes.ok) {
        return {
          ok: false,
          isPrivate,
          message: `Workflow ditemukan, tetapi file "runner/cloudRunner.js" belum diupload ke branch "${cfg.branch}".`
        };
      }
      let relayNote = 'Mode GitHub polling';
      if (cfg.hasRelay) {
        const health = await this.testRelayHealth(cfg);
        if (!health.ok) {
          return {
            ok: false,
            isPrivate,
            message: `Repo ${repoTag} OK, tetapi Real-Time Relay gagal: ${health.message}`
          };
        }
        if (!isPrivate && !health.sessionRelay) {
          return {
            ok: false,
            isPrivate: false,
            message: 'Repo PUBLIC butuh Cloudflare Worker terbaru (deploy ulang cloudflare-relay/worker.js agar sesi tidak ditulis ke GitHub).'
          };
        }
        relayNote = health.sessionRelay ? 'Real-Time Relay OK (Sesi Aman)' : 'Real-Time Relay OK';
      }
      return {
        ok: true,
        isPrivate,
        message: `Terhubung! Repo ${repoInfo.full_name} (${repoTag}) & workflow siap (${relayNote}).`
      };
    } catch (err) {
      return { ok: false, isPrivate: false, message: err?.message || 'Gagal terhubung ke GitHub.' };
    }
  }

  relayHeaders(cfg, extra = {}) {
    return {
      Authorization: `Bearer ${cfg.relaySecret}`,
      'User-Agent': 'gform-joki-desktop',
      ...extra
    };
  }

  async testRelayHealth(cfg) {
    try {
      const res = await fetch(`${cfg.relayUrl}/health`, {
        headers: this.relayHeaders(cfg)
      });
      if (res.status === 401) return { ok: false, sessionRelay: false, message: 'RELAY_SECRET tidak cocok (HTTP 401).' };
      if (!res.ok) return { ok: false, sessionRelay: false, message: `HTTP ${res.status}` };
      const data = await res.json().catch(() => ({}));
      return { ok: true, sessionRelay: Boolean(data && data.sessionRelay === true), message: 'Relay aktif' };
    } catch (err) {
      return { ok: false, sessionRelay: false, message: err?.message || 'Relay tidak terjangkau' };
    }
  }

  async sendRelaySignal({ settings, sessionId, action, url = '', source = 'WA', reason = '' }) {
    const cfg = normalizeConfig(settings);
    if (!cfg.hasRelay) return { ok: false, delivered: 0 };
    try {
      const res = await fetch(`${cfg.relayUrl}/signal?sessionId=${encodeURIComponent(sessionId)}`, {
        method: 'POST',
        headers: this.relayHeaders(cfg, { 'Content-Type': 'application/json' }),
        body: JSON.stringify({
          sessionId,
          action,
          url: String(url || '').trim(),
          source: String(source || 'WA'),
          reason: String(reason || ''),
          firedAt: Date.now()
        })
      });
      if (!res.ok) return { ok: false, delivered: 0 };
      const data = await res.json().catch(() => ({}));
      return { ok: true, delivered: Number(data?.delivered || 0) };
    } catch {
      return { ok: false, delivered: 0 };
    }
  }

  async getRelayStatus(settings, sessionId) {
    const cfg = normalizeConfig(settings);
    if (!cfg.hasRelay || !sessionId) return null;
    try {
      const res = await fetch(`${cfg.relayUrl}/status?sessionId=${encodeURIComponent(sessionId)}`, {
        headers: this.relayHeaders(cfg)
      });
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  }

  async waitRelayResult(settings, sessionId, waitMs = 15000) {
    const cfg = normalizeConfig(settings);
    if (!cfg.hasRelay || !sessionId) return { ready: false, data: null };
    try {
      const res = await fetch(
        `${cfg.relayUrl}/result?sessionId=${encodeURIComponent(sessionId)}&waitMs=${Math.min(25000, Math.max(0, waitMs))}`,
        { headers: this.relayHeaders(cfg) }
      );
      if (!res.ok) return { ready: false, data: null };
      const json = await res.json().catch(() => null);
      if (json && json.ready && json.data && json.data.sessionId === sessionId) {
        return { ready: true, data: json.data };
      }
      return { ready: false, data: null };
    } catch {
      return { ready: false, data: null };
    }
  }

  async uploadRelaySession(cfg, sessionId, sessionPayload) {
    const res = await fetch(`${cfg.relayUrl}/session?sessionId=${encodeURIComponent(sessionId)}`, {
      method: 'POST',
      headers: this.relayHeaders(cfg, { 'Content-Type': 'application/json' }),
      body: JSON.stringify(sessionPayload)
    });
    if (res.ok) return;
    if (res.status === 401) throw new Error('RELAY_SECRET tidak cocok dengan Cloudflare Worker (HTTP 401).');
    if (res.status === 404) throw new Error('Endpoint /session belum ada di Cloudflare Worker. Deploy ulang cloudflare-relay/worker.js terbaru.');
    if (res.status === 413) throw new Error('Ukuran data sesi melebihi batas 2 MB di Relay.');
    throw new Error(`Gagal mengirim data sesi ke Relay (HTTP ${res.status}).`);
  }

  async clearRelaySession(cfg, sessionId) {
    if (!cfg.hasRelay || !sessionId) return;
    try {
      await fetch(`${cfg.relayUrl}/session?sessionId=${encodeURIComponent(sessionId)}`, {
        method: 'DELETE',
        headers: this.relayHeaders(cfg)
      });
    } catch {
      // ignore
    }
  }

  async findLatestDispatchRunId(cfg, sinceMs) {
    const url = `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeURIComponent(cfg.workflowFile)}/runs?event=workflow_dispatch&per_page=10`;
    for (let i = 0; i < 6; i++) {
      try {
        const res = await fetch(url, { headers: ghHeaders(cfg.token) });
        if (res.ok) {
          const data = await res.json();
          const runs = Array.isArray(data.workflow_runs) ? data.workflow_runs : [];
          const match = runs.find((r) => {
            const created = Date.parse(r.created_at || '');
            return Number.isFinite(created) && created >= sinceMs - 10000;
          });
          if (match && match.id) return String(match.id);
        }
      } catch {
        // retry
      }
      await sleep(900);
    }
    return '';
  }

  async uploadSessionAndDispatch({ settings, sessionId, assignments }) {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) throw new Error(cfg.error);

    const { isPrivate } = await this.ensureRepoAccess(cfg);

    const sessionPayload = {
      sessionId,
      cleared: false,
      createdAt: Date.now(),
      relayUrl: cfg.hasRelay ? cfg.relayUrl : '',
      settings: {
        spamMode: Boolean(settings.spamMode),
        apiMaxAttempts: Math.max(1, Number(settings.apiMaxAttempts) || 20),
        spamMaxShots: Math.max(1, Number(settings.spamMaxShots) || 20),
        spamIntervalMinMs: Math.max(0, Number(settings.spamIntervalMinMs) || 100),
        spamIntervalMaxMs: Math.max(0, Number(settings.spamIntervalMaxMs) || 300),
        spamNormalRetryMax: Math.max(1, Number(settings.spamNormalRetryMax) || 50),
        compressPhotoEnabled: settings.compressPhotoEnabled !== false
      },
      assignments: assignments.map((a) => ({
        profile: {
          id: a.profile.id,
          name: a.profile.name,
          googleEmail: a.profile.googleEmail || '',
          userAgentMode: a.profile.userAgentMode || 'CHROME_DESKTOP',
          customUserAgent: a.profile.customUserAgent || '',
          capturedCookies: a.profile.capturedCookies || '',
          sapisid: a.profile.sapisid || '',
          sapisid1p: a.profile.sapisid1p || '',
          sapisid3p: a.profile.sapisid3p || '',
          ouid: a.profile.ouid || '',
          authUser: a.profile.authUser || '0'
        },
        row: {
          id: a.row.id,
          rowIndex: a.row.rowIndex,
          email: a.row.email || '',
          nama: a.row.nama || '',
          nomor: a.row.nomor || '',
          fotoKendaraan: a.row.fotoKendaraan || ''
        },
        totalRows: a.totalRowsInDataset
      }))
    };

    let uploadedToGitHub = false;
    if (cfg.hasRelay) {
      await this.uploadRelaySession(cfg, sessionId, sessionPayload);
    } else {
      await this.putJsonFile(cfg, 'runner/command.json', {
        sessionId,
        action: 'WAIT',
        url: '',
        updatedAt: Date.now()
      }, 'chore: arm runner command');
      await this.putJsonFile(cfg, 'runner/session.json', sessionPayload, 'chore: upload runner session');
      uploadedToGitHub = true;
    }

    const dispatchTime = Date.now();
    const dispatchUrl = `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeURIComponent(cfg.workflowFile)}/dispatches`;
    const res = await fetch(dispatchUrl, {
      method: 'POST',
      headers: ghHeaders(cfg.token, { 'Content-Type': 'application/json' }),
      body: JSON.stringify({
        ref: cfg.branch,
        inputs: {
          session_id: sessionId,
          max_minutes: String(cfg.maxMinutes)
        }
      })
    });
    if (!res.ok) {
      if (cfg.hasRelay) await this.clearRelaySession(cfg, sessionId);
      if (uploadedToGitHub && isPrivate) await this.wipeSessionSafe(cfg, sessionId, 'dispatch_failed');
      if (res.status === 403 || res.status === 404) {
        throw new Error(`Gagal memicu workflow (HTTP ${res.status}). Pastikan PAT punya izin Actions: Read & Write.`);
      }
      throw new Error(`Gagal memicu GitHub Actions (HTTP ${res.status}).`);
    }

    const runId = await this.findLatestDispatchRunId(cfg, dispatchTime);
    return { runId, maxMinutes: cfg.maxMinutes };
  }

  async sendFireCommand({ settings, sessionId, url, source = 'WA' }) {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) throw new Error(cfg.error);
    if (cfg.hasRelay) {
      for (let attempt = 0; attempt < 3; attempt++) {
        const relayRes = await this.sendRelaySignal({ settings, sessionId, action: 'FIRE', url, source });
        if (relayRes.ok) {
          return { via: 'RELAY', delivered: relayRes.delivered };
        }
        if (attempt < 2) await sleep(180);
      }
      if (this.lastRepoIsPublic) {
        throw new Error('Gagal mengirim sinyal FIRE ke Real-Time Relay pada repo PUBLIC (tidak ditulis ke GitHub demi privasi).');
      }
    }
    await this.putJsonFile(cfg, 'runner/command.json', {
      sessionId,
      action: 'FIRE',
      url: String(url || '').trim(),
      source: String(source || 'WA'),
      firedAt: Date.now()
    }, 'chore: fire runner command');
    return { via: 'GITHUB', delivered: 0 };
  }

  async pollStatus(settings, etag = '') {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) return { notModified: true, etag, data: null };
    return this.getJsonFile(cfg, 'runner/status.json', etag);
  }

  async pollResult(settings, sessionId, etag = '') {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) return { notModified: true, ready: false, etag, data: null };
    const res = await this.getJsonFile(cfg, 'runner/result.json', etag);
    if (res.notModified || res.notFound || !res.data) {
      return { notModified: res.notModified, ready: false, etag: res.etag, data: null };
    }
    if (res.data.sessionId === sessionId) {
      return { notModified: false, ready: true, etag: res.etag, data: res.data };
    }
    return { notModified: false, ready: false, etag: res.etag, data: null };
  }

  async getRunStatus(settings, runId) {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok || !runId) return null;
    try {
      const res = await fetch(
        `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/runs/${encodeURIComponent(runId)}`,
        { headers: ghHeaders(cfg.token) }
      );
      if (!res.ok) return null;
      const data = await res.json();
      return {
        status: String(data?.status || ''),
        conclusion: String(data?.conclusion || ''),
        htmlUrl: String(data?.html_url || '')
      };
    } catch {
      return null;
    }
  }

  async wipeSessionSafe(cfg, sessionId, reason = 'stopped') {
    try {
      await this.putJsonFile(cfg, 'runner/session.json', {
        cleared: true,
        sessionId: sessionId || '',
        reason,
        clearedAt: Date.now()
      }, 'chore: wipe runner session');
    } catch {
      // ignore cleanup failures
    }
  }

  async cancelRunById(cfg, runId) {
    if (!runId) return false;
    try {
      const res = await fetch(
        `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/runs/${encodeURIComponent(runId)}/cancel`,
        { method: 'POST', headers: ghHeaders(cfg.token) }
      );
      return res.status === 202 || res.status === 200 || res.status === 409;
    } catch {
      return false;
    }
  }

  async cancelRunAndCleanup({ settings, sessionId, runId = '', reason = 'cleanup' }) {
    const cfg = normalizeConfig(settings);
    if (!cfg.ok) return;

    if (cfg.hasRelay && sessionId) {
      await this.sendRelaySignal({ settings, sessionId, action: 'STOP', reason }).catch(() => {});
      await this.clearRelaySession(cfg, sessionId);
    } else {
      await Promise.allSettled([
        this.putJsonFile(cfg, 'runner/command.json', {
          sessionId: sessionId || '',
          action: 'STOP',
          url: '',
          reason,
          updatedAt: Date.now()
        }, 'chore: stop runner command'),
        this.wipeSessionSafe(cfg, sessionId, reason)
      ]);
    }

    if (runId) {
      await this.cancelRunById(cfg, runId);
    }

    // Safety sweep: cancel any active/queued workflow_dispatch runs for this workflow
    try {
      const url = `https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeURIComponent(cfg.workflowFile)}/runs?event=workflow_dispatch&per_page=10`;
      const res = await fetch(url, { headers: ghHeaders(cfg.token) });
      if (res.ok) {
        const data = await res.json();
        const runs = Array.isArray(data.workflow_runs) ? data.workflow_runs : [];
        const activeRuns = runs.filter((r) => r.status === 'queued' || r.status === 'in_progress' || r.status === 'waiting');
        await Promise.allSettled(activeRuns.map((r) => this.cancelRunById(cfg, String(r.id))));
      }
    } catch {
      // ignore sweep error
    }
  }
}

module.exports = {
  GithubRunnerClient,
  normalizeConfig
};
