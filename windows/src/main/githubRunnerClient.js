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
      maxMinutes,
      error: 'Lengkapi Owner, Nama Repo Private, dan Token (PAT) GitHub terlebih dahulu.'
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
      maxMinutes,
      error: 'Format Owner atau Nama Repo GitHub tidak valid.'
    };
  }
  return { ok: true, owner, repo, branch, workflowFile, token, maxMinutes, error: '' };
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

  async ensurePrivateRepo(cfg) {
    const info = await this.fetchRepoInfo(cfg);
    if (!info || info.private !== true) {
      throw new Error('DITOLAK: Repo GitHub wajib PRIVATE agar cookie Google & data CSV aman.');
    }
    return info;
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
      const repoInfo = await this.ensurePrivateRepo(cfg);
      const wfPath = `.github/workflows/${cfg.workflowFile}`;
      const wfRes = await fetch(`${contentUrl(cfg, wfPath)}?ref=${encodeURIComponent(cfg.branch)}`, {
        headers: ghHeaders(cfg.token)
      });
      if (!wfRes.ok) {
        return {
          ok: false,
          isPrivate: true,
          message: `Repo PRIVATE terhubung, tetapi workflow "${wfPath}" tidak ditemukan di branch "${cfg.branch}".`
        };
      }
      const scriptRes = await fetch(`${contentUrl(cfg, 'runner/cloudRunner.js')}?ref=${encodeURIComponent(cfg.branch)}`, {
        headers: ghHeaders(cfg.token)
      });
      if (!scriptRes.ok) {
        return {
          ok: false,
          isPrivate: true,
          message: `Workflow ditemukan, tetapi file "runner/cloudRunner.js" belum diupload ke branch "${cfg.branch}".`
        };
      }
      return {
        ok: true,
        isPrivate: true,
        message: `Terhubung! Repo ${repoInfo.full_name} (PRIVATE) & workflow siap digunakan.`
      };
    } catch (err) {
      return { ok: false, isPrivate: false, message: err?.message || 'Gagal terhubung ke GitHub.' };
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

    await this.ensurePrivateRepo(cfg);

    const sessionPayload = {
      sessionId,
      cleared: false,
      createdAt: Date.now(),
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

    await this.putJsonFile(cfg, 'runner/command.json', {
      sessionId,
      action: 'WAIT',
      url: '',
      updatedAt: Date.now()
    }, 'chore: arm runner command');

    await this.putJsonFile(cfg, 'runner/session.json', sessionPayload, 'chore: upload runner session');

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
      await this.wipeSessionSafe(cfg, sessionId, 'dispatch_failed');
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
    await this.putJsonFile(cfg, 'runner/command.json', {
      sessionId,
      action: 'FIRE',
      url: String(url || '').trim(),
      source: String(source || 'WA'),
      firedAt: Date.now()
    }, 'chore: fire runner command');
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
