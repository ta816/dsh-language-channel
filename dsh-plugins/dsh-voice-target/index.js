// 语音按键 Hub：
//   - HTTP 服务（默认 127.0.0.1:38472）：给伴侣 App 提供 armed 状态与文本投递；
//     给 DSH 侧栏 UI 提供 /state /arm 开关。
//   - 把送来的识别文本作为用户消息发进当前最近活跃的会话。
// 端点（token 可走 query 或 X-Voice-Token 头）：
//   GET  /state?token=...          -> { armed }
//   POST /arm?token=...&value=0|1  -> { armed }
//   POST /voice?token=...  body=文本 -> { ok: true }
// 另兼容文件通道：inboxDir 下 v-*.txt 也会被投递。
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';

export const name = 'dsh-voice-target';
export const inject = ['sessionController'];

export function apply(ctx, config = {}) {
  const inboxDir = config.inboxDir
    || path.join(os.homedir(), '.dsh', 'voice', 'inbox');
  const mode = config.mode === 'steer' ? 'steer' : 'queue';
  const sessionIdOverride = typeof config.sessionId === 'string' && config.sessionId !== ''
    ? config.sessionId
    : '';
  const httpPort = Number.isFinite(config.httpPort) ? config.httpPort : 38472;
  const token = resolveChannelToken(config);
  if (httpPort > 0 && token === '') console.error('dsh-voice-target: no channel token configured; HTTP API disabled');
  const voiceDir = path.dirname(inboxDir);
  const armedFile = path.join(voiceDir, 'armed');
  const logFile = path.join(voiceDir, 'voice-key.log');

  const log = (level, message) => {
    const line = new Date().toISOString() + ' [' + level + '] ' + message + '\n';
    try {
      fs.mkdirSync(voiceDir, { recursive: true });
      fs.appendFileSync(logFile, line);
    } catch { /* 文件日志失败不影响投递 */ }
    try {
      const logger = ctx.logger;
      if (logger && typeof logger[level] === 'function') logger[level]('dsh-voice-hub: ' + message);
    } catch { /* logger 不可用 */ }
  };

  let armed = false;
  try { armed = fs.readFileSync(armedFile, 'utf8').trim() === '1'; } catch { armed = false; }
  // 当前在 DSH 页面里打开的会话（由 Client 侧 SessionReporter 上报）
  let viewingSessionId = '';
  try { viewingSessionId = fs.readFileSync(path.join(voiceDir, 'view-session'), 'utf8').trim(); } catch { viewingSessionId = ''; }

  try { fs.mkdirSync(inboxDir, { recursive: true }); } catch { /* 由壳侧创建 */ }

  function setArmed(value) {
    armed = !!value;
    try { fs.writeFileSync(armedFile, armed ? '1' : '0'); } catch { /* 状态持久化失败不阻断 */ }
    log('info', 'armed=' + armed);
  }

  let busy = false;

  async function pickSessionId(signal) {
    if (sessionIdOverride !== '') return sessionIdOverride;
    let items = [];
    try {
      const value = await ctx.sessionController.list({}, signal);
      items = Array.isArray(value?.items) ? [...value.items] : [];
    } catch { items = []; }
    // 优先：用户在 DSH 页面里当前打开的那个会话
    if (viewingSessionId !== '' && (items.length === 0 || items.some((it) => it?.sessionId === viewingSessionId))) {
      return viewingSessionId;
    }
    items.sort((a, b) => (b?.updatedAt ?? 0) - (a?.updatedAt ?? 0));
    const pick = items.find((it) => it && it.blank !== true) ?? items[0];
    return typeof pick?.sessionId === 'string' ? pick.sessionId : '';
  }

  async function deliver(text) {
    const signal = AbortSignal.timeout(15000);
    const sessionId = await pickSessionId(signal);
    if (sessionId === '') throw new Error('没有可用会话');
    await ctx.sessionController.prompt({
      requestId: 'voice-' + Date.now() + '-' + Math.random().toString(36).slice(2, 8),
      sessionId,
      mode,
      content: [{ type: 'text', text }],
      clientTimeZone: 'Asia/Shanghai',
    }, signal);
    log('info', 'delivered ' + text.length + ' chars -> ' + sessionId);
  }

  async function scan() {
    if (busy) return;
    busy = true;
    try {
      let names;
      try { names = fs.readdirSync(inboxDir).filter((n) => n.endsWith('.txt')).sort(); }
      catch { return; }
      for (const n of names) {
        const file = path.join(inboxDir, n);
        let text;
        try { text = fs.readFileSync(file, 'utf8').trim(); }
        catch { continue; }
        try { fs.unlinkSync(file); } catch { /* 已删 */ }
        if (text === '') continue;
        try { await deliver(text); }
        catch (error) { log('warn', 'file deliver failed: ' + (error?.stack ?? error)); }
      }
    } finally {
      busy = false;
    }
  }

  const timer = setInterval(() => { void scan(); }, 1000);
  ctx.effect(() => () => clearInterval(timer), 'dsh-voice-hub: inbox poll');
  void scan();

  if (httpPort > 0 && token !== '') {
    const server = http.createServer((req, res) => {
      const cors = {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type, X-Voice-Token',
      };
      const send = (code, payload) => {
        res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', ...cors });
        res.end(JSON.stringify(payload));
      };
      try {
        if (req.method === 'OPTIONS') {
          res.writeHead(204, cors);
          res.end();
          return;
        }
        const url = new URL(req.url || '/', 'http://127.0.0.1');
        const providedToken = req.headers['x-voice-token'] || url.searchParams.get('token') || '';
        if (providedToken !== token) {
          send(403, { ok: false, error: 'forbidden' });
          return;
        }
        if (req.method === 'GET' && url.pathname === '/state') {
          send(200, { ok: true, armed, session: viewingSessionId });
          return;
        }
        if (req.method === 'POST' && url.pathname === '/session') {
          const id = (url.searchParams.get('id') || '').trim();
          if (id !== '' && id !== viewingSessionId) {
            viewingSessionId = id;
            try { fs.mkdirSync(voiceDir, { recursive: true }); fs.writeFileSync(path.join(voiceDir, 'view-session'), id); } catch { /* 忽略 */ }
            log('info', 'viewing session set to ' + id);
          }
          send(200, { ok: true, viewingSessionId });
          return;
        }
        if (req.method === 'POST' && url.pathname === '/arm') {
          const raw = url.searchParams.get('value');
          const value = raw === '1' || raw === 'true' || raw === 'on';
          setArmed(value);
          send(200, { ok: true, armed });
          return;
        }
        if (req.method === 'POST' && url.pathname === '/voice') {
          let body = '';
          req.setEncoding('utf8');
          req.on('data', (chunk) => {
            body += chunk;
            if (body.length > 50000) req.destroy();
          });
          req.on('end', () => {
            const text = body.trim();
            if (text === '') {
              send(400, { ok: false, error: 'empty' });
              return;
            }
            deliver(text)
              .then(() => send(200, { ok: true }))
              .catch((error) => {
                log('warn', 'http deliver failed: ' + (error?.stack ?? error));
                send(500, { ok: false, error: 'deliver-failed' });
              });
          });
          return;
        }
        send(404, { ok: false, error: 'not-found' });
      } catch (error) {
        try { send(500, { ok: false, error: 'internal' }); } catch { /* 连接已断 */ }
        log('warn', 'http handler error: ' + (error?.message ?? error));
      }
    });
    server.on('error', (error) => log('warn', 'http server error: ' + (error?.message ?? error)));
    server.listen(httpPort, '127.0.0.1', () => log('info', 'http listening on 127.0.0.1:' + httpPort));
    ctx.effect(() => () => { try { server.close(); } catch { /* 已关 */ } }, 'dsh-voice-hub: http');
  }

    // Sidebar UI runs on the DSH Web origin (4145) and always has the DSH
    // connection's own authentication. It must not need the local channel
    // token, so these three same-origin routes proxy the harmless UI actions
    // directly. The token-protected 127.0.0.1:38472 endpoints remain for the
    // VoiceKey app (and /voice text delivery still requires the token).
    const authorizeUi = (req, res, peer) => {
      let rejection = 401;
      try {
        if (peer !== undefined) {
          if (peer?.principal?.kind === 'owner' && peer.signal?.aborted === false) return true;
          rejection = 403;
        } else {
          const connection = ctx.get('connection');
          if (typeof connection?.requestRejection === 'function') rejection = connection.requestRejection(req);
        }
      } catch { /* treat an unreadable connection as unauthenticated */ }
      if (rejection === undefined) return true;
      try {
        if (rejection === 403) {
          res.writeHead(403, { 'cache-control': 'no-store' });
          res.end();
        } else {
          res.writeHead(401, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' });
          res.end('{"ok":false,"error":"unauthorized"}');
        }
      } catch { /* already closed */ }
      return false;
    };
    const sendUi = (res, code, payload) => {
      res.writeHead(code, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' });
      res.end(JSON.stringify(payload));
    };
    const setViewingSession = (id) => {
      const next = String(id || '').trim();
      if (next !== '' && next !== viewingSessionId) {
        viewingSessionId = next;
        try { fs.mkdirSync(voiceDir, { recursive: true }); fs.writeFileSync(path.join(voiceDir, 'view-session'), next); } catch { /* 忽略 */ }
        log('info', 'viewing session set to ' + next);
      }
    };
    if (typeof ctx.webServer?.register === 'function') {
      ctx.effect(() => ctx.webServer.register({
        kind: 'exact',
        name: 'voice-target-state',
        path: '/api/voice-target/state',
        handler: async (req, res, peer) => {
          if (!authorizeUi(req, res, peer)) return;
          if (req.method !== 'GET') { sendUi(res, 405, { ok: false, error: 'method-not-allowed' }); return; }
          sendUi(res, 200, { ok: true, armed, session: viewingSessionId });
        },
      }));
      ctx.effect(() => ctx.webServer.register({
        kind: 'exact',
        name: 'voice-target-arm',
        path: '/api/voice-target/arm',
        handler: async (req, res, peer) => {
          if (!authorizeUi(req, res, peer)) return;
          if (req.method !== 'POST') { sendUi(res, 405, { ok: false, error: 'method-not-allowed' }); return; }
          const url = new URL(req.url || '/', 'http://127.0.0.1');
          const raw = url.searchParams.get('value');
          setArmed(raw === '1' || raw === 'true' || raw === 'on');
          sendUi(res, 200, { ok: true, armed });
        },
      }));
      ctx.effect(() => ctx.webServer.register({
        kind: 'exact',
        name: 'voice-target-session',
        path: '/api/voice-target/session',
        handler: async (req, res, peer) => {
          if (!authorizeUi(req, res, peer)) return;
          if (req.method !== 'POST') { sendUi(res, 405, { ok: false, error: 'method-not-allowed' }); return; }
          const url = new URL(req.url || '/', 'http://127.0.0.1');
          setViewingSession(url.searchParams.get('id') || '');
          sendUi(res, 200, { ok: true, viewingSessionId });
        },
      }));
    }
}

// The channel token is a local secret shared with the VoiceKey app. It must not
// be committed: read it from config, env, or ~/.dsh/voice/channel-token (mode 600).
function resolveChannelToken(config) {
  const configured = typeof config?.token === 'string' ? config.token.trim() : '';
  if (configured !== '' && configured !== 'CHANGE_ME_LANGUAGE_CHANNEL_TOKEN') return configured;
  const fromEnv = typeof process.env.LANGUAGE_CHANNEL_TOKEN === 'string'
    ? process.env.LANGUAGE_CHANNEL_TOKEN.trim() : '';
  if (fromEnv !== '') return fromEnv;
  try {
    const value = fs.readFileSync(path.join(os.homedir(), '.dsh', 'voice', 'channel-token'), 'utf8').trim();
    if (value !== '') return value;
  } catch { /* no local token file */ }
  return '';
}
