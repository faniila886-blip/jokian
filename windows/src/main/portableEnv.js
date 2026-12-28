'use strict';

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

/**
 * Sanitize an instance label derived from an executable/AppImage filename or CLI arg.
 * Strips path separators, traversal sequences, control characters, and Windows reserved chars.
 */
function sanitizeInstanceName(raw, fallback = 'GForm-Joki') {
  let clean = String(raw || '')
    .replace(/[\r\n\t\x00-\x1f]/g, ' ')
    .replace(/[\\/:*?"<>|]/g, '_')
    .replace(/\.{2,}/g, '_')
    .trim()
    .replace(/[. ]+$/g, '');
  if (!clean || clean === '.' || clean === '..') clean = fallback;
  if (clean.length > 64) clean = clean.slice(0, 64).trim().replace(/[. ]+$/g, '');
  return clean || fallback;
}

/**
 * Compute a stable short hash from a normalized file/directory path so clones
 * at different locations always receive distinct fallback data dirs and Windows AUMIDs.
 */
function computePathHash(inputPath) {
  const normalized = path.resolve(String(inputPath || '')).toLowerCase();
  return crypto.createHash('sha256').update(normalized).digest('hex').slice(0, 10);
}

/**
 * Parse a CLI flag like `--data-dir=C:\path` or `--data-dir C:\path`.
 */
function readCliFlagValue(argv, flagName) {
  const list = Array.isArray(argv) ? argv : [];
  const prefix = `${flagName}=`;
  for (let i = 0; i < list.length; i++) {
    const arg = String(list[i] || '');
    if (arg.startsWith(prefix)) {
      return arg.slice(prefix.length).trim();
    }
    if (arg === flagName && i + 1 < list.length) {
      return String(list[i + 1] || '').trim();
    }
  }
  return '';
}

/**
 * Verify that `dirPath` can be created and written to (handles read-only USB drives or Program Files).
 */
function ensureWritableDir(dirPath) {
  try {
    fs.mkdirSync(dirPath, { recursive: true });
    const probe = path.join(dirPath, `.rw-probe-${process.pid}-${Date.now()}`);
    fs.writeFileSync(probe, 'ok', 'utf8');
    fs.unlinkSync(probe);
    return { ok: true, error: null };
  } catch (err) {
    return { ok: false, error: err };
  }
}

/**
 * Resolve isolated userData / sessionData / crashDumps directories for true portable cloning.
 *
 * Detection priority:
 *  1. Explicit `--data-dir=<path>` or `GFORM_DATA_DIR` env var
 *  2. Windows portable `.exe` (`PORTABLE_EXECUTABLE_FILE` / `PORTABLE_EXECUTABLE_DIR`)
 *  3. Linux `.AppImage` (`APPIMAGE`)
 *  4. Packaged app with `--portable` flag or sibling `portable.flag` file
 *  5. Standard installed mode (keeps OS default userData untouched)
 */
function resolveRuntimeEnvironment({ app, env = process.env, argv = process.argv, execPath = process.execPath } = {}) {
  const defaultUserDataDir = app.getPath('userData');
  const appDataDir = app.getPath('appData');
  const isPackaged = Boolean(app.isPackaged);

  const customDataDirRaw = readCliFlagValue(argv, '--data-dir') || String(env.GFORM_DATA_DIR || '').trim();
  const customInstanceArg = readCliFlagValue(argv, '--instance') || String(env.GFORM_INSTANCE || '').trim();

  let mode = 'installed';
  let isPortable = false;
  let sourceExecutable = '';
  let preferredDataDir = defaultUserDataDir;
  let rawInstanceLabel = '';

  if (customDataDirRaw) {
    mode = 'custom';
    isPortable = true;
    preferredDataDir = path.resolve(customDataDirRaw);
    sourceExecutable = preferredDataDir;
    rawInstanceLabel = customInstanceArg || path.basename(preferredDataDir) || 'Custom';
  } else if (env.PORTABLE_EXECUTABLE_FILE || env.PORTABLE_EXECUTABLE_DIR) {
    mode = 'portable-exe';
    isPortable = true;
    const exeDir = String(env.PORTABLE_EXECUTABLE_DIR || '').trim() || path.dirname(String(env.PORTABLE_EXECUTABLE_FILE));
    const exeFile = String(env.PORTABLE_EXECUTABLE_FILE || '').trim() ||
      path.join(exeDir, String(env.PORTABLE_EXECUTABLE_NAME || path.basename(execPath)).trim());
    sourceExecutable = path.resolve(exeFile);
    rawInstanceLabel = customInstanceArg || path.basename(exeFile, path.extname(exeFile));
    const safeName = sanitizeInstanceName(rawInstanceLabel, 'GForm-Joki');
    preferredDataDir = path.join(path.resolve(exeDir), `${safeName}-data`);
  } else if (env.APPIMAGE) {
    mode = 'portable-appimage';
    isPortable = true;
    const imgFile = path.resolve(String(env.APPIMAGE).trim());
    const imgDir = path.dirname(imgFile);
    sourceExecutable = imgFile;
    rawInstanceLabel = customInstanceArg || path.basename(imgFile, path.extname(imgFile));
    const safeName = sanitizeInstanceName(rawInstanceLabel, 'GForm-Joki');
    preferredDataDir = path.join(imgDir, `${safeName}-data`);
  } else if (
    argv.includes('--portable') ||
    (isPackaged && execPath && fs.existsSync(path.join(path.dirname(execPath), 'portable.flag')))
  ) {
    mode = 'portable-flag';
    isPortable = true;
    const exeFile = path.resolve(execPath);
    const exeDir = path.dirname(exeFile);
    sourceExecutable = exeFile;
    rawInstanceLabel = customInstanceArg || path.basename(exeFile, path.extname(exeFile));
    const safeName = sanitizeInstanceName(rawInstanceLabel, 'GForm-Joki');
    preferredDataDir = path.join(exeDir, `${safeName}-data`);
  }

  if (!isPortable) {
    const instanceHash = computePathHash(defaultUserDataDir);
    return {
      isPortable: false,
      mode: 'installed',
      instanceLabel: customInstanceArg ? sanitizeInstanceName(customInstanceArg, '') : '',
      instanceHash,
      userDataDir: defaultUserDataDir,
      sessionDataDir: defaultUserDataDir,
      crashDumpsDir: path.join(defaultUserDataDir, 'Crashpad'),
      sourceExecutable: '',
      usedFallback: false,
      fallbackWarning: ''
    };
  }

  const instanceLabel = sanitizeInstanceName(rawInstanceLabel, 'GForm-Joki');
  const instanceHash = computePathHash(sourceExecutable || preferredDataDir);

  let userDataDir = preferredDataDir;
  let usedFallback = false;
  let fallbackWarning = '';

  const probe = ensureWritableDir(preferredDataDir);
  if (!probe.ok) {
    usedFallback = true;
    const fallbackRoot = path.join(appDataDir, 'gform-joki-portable', `${instanceLabel}-${instanceHash}`);
    const fbProbe = ensureWritableDir(fallbackRoot);
    if (fbProbe.ok) {
      userDataDir = fallbackRoot;
      fallbackWarning = `Folder portable '${preferredDataDir}' tidak bisa ditulis (${probe.error?.code || 'akses ditolak'}). Data sementara dialihkan ke '${fallbackRoot}' (tetap terisolasi per clone).`;
    } else {
      userDataDir = defaultUserDataDir;
      fallbackWarning = `Folder portable '${preferredDataDir}' tidak bisa ditulis (${probe.error?.code || 'akses ditolak'}). Menggunakan folder default OS.`;
    }
  }

  const sessionDataDir = path.join(userDataDir, 'session');
  const crashDumpsDir = path.join(userDataDir, 'crashDumps');
  try { fs.mkdirSync(sessionDataDir, { recursive: true }); } catch { /* ignore */ }
  try { fs.mkdirSync(crashDumpsDir, { recursive: true }); } catch { /* ignore */ }

  return {
    isPortable: true,
    mode,
    instanceLabel,
    instanceHash,
    userDataDir,
    sessionDataDir,
    crashDumpsDir,
    sourceExecutable,
    usedFallback,
    fallbackWarning
  };
}

/**
 * Apply the resolved portable environment to Electron BEFORE calling `app.requestSingleInstanceLock()`
 * or waiting for `app.whenReady()`.
 */
function applyPortableEnvironment(app, runtimeEnv) {
  if (!runtimeEnv || !runtimeEnv.isPortable) return;
  try {
    app.setPath('userData', runtimeEnv.userDataDir);
    app.setPath('sessionData', runtimeEnv.sessionDataDir);
    app.setPath('crashDumps', runtimeEnv.crashDumpsDir);
  } catch {
    // Electron may throw only if called after ready; guarded by running at top of main.js
  }
  // Ensure Chromium's own main/utility processes strictly use the isolated directory
  app.commandLine.appendSwitch('user-data-dir', runtimeEnv.userDataDir);
  if (process.platform === 'win32' && typeof app.setAppUserModelId === 'function') {
    try {
      app.setAppUserModelId(`com.rich.gformjoki.portable.${runtimeEnv.instanceHash}`);
    } catch {
      // ignore
    }
  }
}

module.exports = {
  sanitizeInstanceName,
  computePathHash,
  readCliFlagValue,
  ensureWritableDir,
  resolveRuntimeEnvironment,
  applyPortableEnvironment
};
