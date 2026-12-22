import { DurableObject } from "cloudflare:workers";

function timingSafeEqual(a, b) {
  const sa = String(a || "");
  const sb = String(b || "");
  if (sa.length === 0 || sb.length === 0) return false;
  const maxLen = Math.max(sa.length, sb.length);
  let diff = sa.length ^ sb.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (sa.charCodeAt(i) || 0) ^ (sb.charCodeAt(i) || 0);
  }
  return diff === 0;
}

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store"
    }
  });
}

function extractBearer(request) {
  const auth = request.headers.get("Authorization") || "";
  if (auth.startsWith("Bearer ")) return auth.slice(7).trim();
  return "";
}

export class RelayRoom extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.resultWaiters = new Set();
    this.statusWaiters = new Set();
    this.commandWaiters = new Set();
    this.latestCommand = null;
    this.latestStatus = null;
    this.latestResult = null;
  }

  async ensureLoaded() {
    if (this.latestCommand === null) {
      this.latestCommand = (await this.ctx.storage.get("latestCommand")) || null;
    }
    if (this.latestStatus === null) {
      this.latestStatus = (await this.ctx.storage.get("latestStatus")) || null;
    }
    if (this.latestResult === null) {
      this.latestResult = (await this.ctx.storage.get("latestResult")) || null;
    }
  }

  notifyResultWaiters(resultObj) {
    for (const resolve of Array.from(this.resultWaiters)) {
      try { resolve(resultObj); } catch { /* ignore */ }
    }
    this.resultWaiters.clear();
  }

  notifyStatusWaiters(statusObj) {
    for (const resolve of Array.from(this.statusWaiters)) {
      try { resolve(statusObj); } catch { /* ignore */ }
    }
    this.statusWaiters.clear();
  }

  notifyCommandWaiters(cmdObj) {
    for (const resolve of Array.from(this.commandWaiters)) {
      try { resolve(cmdObj); } catch { /* ignore */ }
    }
    this.commandWaiters.clear();
  }

  pushToRunners(payloadObj) {
    const sockets = this.ctx.getWebSockets("runner");
    const serialized = JSON.stringify(payloadObj);
    let delivered = 0;
    for (const ws of sockets) {
      try {
        ws.send(serialized);
        delivered++;
      } catch {
        // ignore stale sockets
      }
    }
    return delivered;
  }

  async fetch(request) {
    const url = new URL(request.url);
    await this.ensureLoaded();

    // Runner WebSocket connection
    if (url.pathname === "/ws" && (request.headers.get("Upgrade") || "").toLowerCase() === "websocket") {
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      this.ctx.acceptWebSocket(server, ["runner"]);

      // If a FIRE/STOP command already arrived before runner finished booting, send immediately!
      if (this.latestCommand && (this.latestCommand.action === "FIRE" || this.latestCommand.action === "STOP")) {
        try {
          server.send(JSON.stringify({ type: "COMMAND", ...this.latestCommand }));
        } catch {
          // ignore
        }
      }

      return new Response(null, { status: 101, webSocket: client });
    }

    // App sends instant FIRE / STOP command
    if (url.pathname === "/signal" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.sessionId || !body.action) {
        return jsonResponse({ ok: false, error: "Payload signal tidak valid" }, 400);
      }
      const cmd = {
        sessionId: String(body.sessionId),
        action: String(body.action).toUpperCase(),
        url: String(body.url || ""),
        source: String(body.source || "WA"),
        reason: String(body.reason || ""),
        firedAt: Number(body.firedAt || Date.now())
      };
      this.latestCommand = cmd;
      await this.ctx.storage.put("latestCommand", cmd);
      const delivered = this.pushToRunners({ type: "COMMAND", ...cmd });
      this.notifyCommandWaiters(cmd);
      return jsonResponse({ ok: true, delivered, action: cmd.action });
    }

    // Runner long-poll command fallback (instant wake-up on FIRE/STOP if WS is blocked)
    if (url.pathname === "/command" && request.method === "GET") {
      const sessionId = url.searchParams.get("sessionId") || "";
      if (
        this.latestCommand &&
        (this.latestCommand.action === "FIRE" || this.latestCommand.action === "STOP") &&
        (!sessionId || this.latestCommand.sessionId === sessionId)
      ) {
        return jsonResponse({ ok: true, ready: true, data: this.latestCommand });
      }
      const rawWait = Number(url.searchParams.get("waitMs") || 0);
      const waitMs = Number.isFinite(rawWait) ? Math.min(25000, Math.max(0, rawWait)) : 0;
      if (waitMs <= 0) {
        return jsonResponse({ ok: true, ready: false });
      }
      const data = await new Promise((resolve) => {
        const timer = setTimeout(() => {
          this.commandWaiters.delete(onCmd);
          resolve(null);
        }, waitMs);
        const onCmd = (cmdObj) => {
          if (
            cmdObj &&
            (cmdObj.action === "FIRE" || cmdObj.action === "STOP") &&
            (!sessionId || cmdObj.sessionId === sessionId)
          ) {
            clearTimeout(timer);
            this.commandWaiters.delete(onCmd);
            resolve(cmdObj);
          }
        };
        this.commandWaiters.add(onCmd);
      });
      if (data) return jsonResponse({ ok: true, ready: true, data });
      return jsonResponse({ ok: true, ready: false });
    }

    // Runner pushes status update via HTTP (fallback)
    if (url.pathname === "/status" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.sessionId) {
        return jsonResponse({ ok: false, error: "Payload status tidak valid" }, 400);
      }
      this.latestStatus = body;
      await this.ctx.storage.put("latestStatus", body);
      this.notifyStatusWaiters(body);
      return jsonResponse({ ok: true });
    }

    // App reads latest status
    if (url.pathname === "/status" && request.method === "GET") {
      const sessionId = url.searchParams.get("sessionId") || "";
      const match = this.latestStatus && (!sessionId || this.latestStatus.sessionId === sessionId)
        ? this.latestStatus
        : null;
      return jsonResponse({
        ok: true,
        runnerConnected: this.ctx.getWebSockets("runner").length,
        status: match
      });
    }

    // Runner pushes final result via HTTP (or WS)
    if (url.pathname === "/result" && request.method === "POST") {
      const body = await request.json().catch(() => null);
      if (!body || !body.sessionId) {
        return jsonResponse({ ok: false, error: "Payload result tidak valid" }, 400);
      }
      this.latestResult = body;
      await this.ctx.storage.put("latestResult", body);
      this.notifyResultWaiters(body);
      return jsonResponse({ ok: true });
    }

    // App fetches / long-polls final result (instant wake-up when runner pushes)
    if (url.pathname === "/result" && request.method === "GET") {
      const sessionId = url.searchParams.get("sessionId") || "";
      if (this.latestResult && (!sessionId || this.latestResult.sessionId === sessionId)) {
        return jsonResponse({ ok: true, ready: true, data: this.latestResult });
      }
      const rawWait = Number(url.searchParams.get("waitMs") || 0);
      const waitMs = Number.isFinite(rawWait) ? Math.min(25000, Math.max(0, rawWait)) : 0;
      if (waitMs <= 0) {
        return jsonResponse({ ok: true, ready: false, runnerConnected: this.ctx.getWebSockets("runner").length });
      }

      const data = await new Promise((resolve) => {
        const timer = setTimeout(() => {
          this.resultWaiters.delete(onDone);
          resolve(null);
        }, waitMs);
        const onDone = (resObj) => {
          if (!sessionId || resObj?.sessionId === sessionId) {
            clearTimeout(timer);
            this.resultWaiters.delete(onDone);
            resolve(resObj);
          }
        };
        this.resultWaiters.add(onDone);
      });

      if (data) {
        return jsonResponse({ ok: true, ready: true, data });
      }
      return jsonResponse({ ok: true, ready: false, runnerConnected: this.ctx.getWebSockets("runner").length });
    }

    // Cleanup session storage immediately after completion/stop
    if (url.pathname === "/session" && request.method === "DELETE") {
      this.latestCommand = null;
      this.latestStatus = null;
      this.latestResult = null;
      this.notifyResultWaiters(null);
      this.notifyCommandWaiters(null);
      await this.ctx.storage.deleteAll();
      for (const ws of this.ctx.getWebSockets("runner")) {
        try { ws.close(1000, "session cleared"); } catch { /* ignore */ }
      }
      return jsonResponse({ ok: true, cleared: true });
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  }

  async webSocketMessage(ws, message) {
    try {
      const text = typeof message === "string" ? message : new TextDecoder().decode(message);
      const data = JSON.parse(text);
      if (!data || typeof data !== "object") return;

      if (data.type === "PING") {
        ws.send(JSON.stringify({ type: "PONG", ts: Date.now() }));
        return;
      }
      if (data.type === "STATUS" && data.sessionId) {
        this.latestStatus = data;
        await this.ctx.storage.put("latestStatus", data);
        this.notifyStatusWaiters(data);
        return;
      }
      if (data.type === "RESULT" && data.sessionId) {
        this.latestResult = data;
        await this.ctx.storage.put("latestResult", data);
        this.notifyResultWaiters(data);
      }
    } catch {
      // ignore malformed messages
    }
  }

  async webSocketClose() {
    // WebSocket hibernation handles cleanup cleanly
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const configuredSecret = String(env.RELAY_SECRET || "").trim();
    if (!configuredSecret) {
      return jsonResponse({ ok: false, error: "RELAY_SECRET belum dikonfigurasi di Cloudflare Worker." }, 500);
    }

    const token = extractBearer(request);
    if (!timingSafeEqual(token, configuredSecret)) {
      return jsonResponse({ ok: false, error: "Unauthorized (RELAY_SECRET tidak cocok)." }, 401);
    }

    if (url.pathname === "/health" && request.method === "GET") {
      return jsonResponse({ ok: true, service: "gform-beta-relay", ts: Date.now() });
    }

    let sessionId = String(url.searchParams.get("sessionId") || "").trim();
    if (!sessionId && request.method === "POST") {
      const cloned = await request.clone().json().catch(() => null);
      sessionId = String(cloned?.sessionId || "").trim();
    }
    if (!sessionId || !/^[a-zA-Z0-9._-]{4,80}$/.test(sessionId)) {
      return jsonResponse({ ok: false, error: `Parameter sessionId tidak valid (len=${sessionId.length}).` }, 400);
    }

    const stub = env.RELAY_ROOM.get(env.RELAY_ROOM.idFromName(sessionId));
    return stub.fetch(request);
  }
};
