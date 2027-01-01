// 会话工作状态：给手机 VoiceKey 提供「有多少个对话正在工作 / 最近一次完成时间」。
//  - GET /work?token=... -> { ok, running, completedAt, epoch, time }
//  - 统计口径：sessionController.list() 里顶层可见会话中 running === true 的数量（不含子代理）。
//  - 完成检测：相邻两次采样之间，从 running 集合里消失的会话即视为完成（记录 completedAt）。
//  - 只在有需要时（App 每 1.5s 轮询）采样，带 500ms 缓存。
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import os from 'node:os';

export const name = 'dsh-work-status2';
export const inject = ['sessionController'];

export function apply(ctx, config = {}) {
  const httpPort = Number.isFinite(config.httpPort) ? config.httpPort : 38478;
  const token = resolveChannelToken(config);
  if (httpPort > 0 && token === '') console.error('dsh-work-status2: no channel token configured; HTTP API disabled');
  const logFile = typeof config.logFile === 'string' && config.logFile !== ''
    ? config.logFile
    : path.join(os.homedir(), '.dsh', 'voice', 'voice-work.log');
  const epoch = Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 8);
  const cacheTtlMs = 500;

  let lastRunningIds = new Set();
  let completedAt = 0;
  let cache = null;
  let cacheAt = 0;
  let inflight = null;

  const log = (level, message) => {
    const line = new Date().toISOString() + ' [' + level + '] ' + message + '\n';
    try { fs.appendFileSync(logFile, line); } catch { /* 日志失败不影响功能 */ }
    try {
      const logger = ctx.logger;
      if (logger && typeof logger[level] === 'function') logger[level]('dsh-work-status: ' + message);
    } catch { /* logger 不可用 */ }
  };

  function snapshot() {
    const now = Date.now();
    if (cache && now - cacheAt < cacheTtlMs) return Promise.resolve(cache);
    if (inflight) return inflight;
    inflight = (async () => {
      try {
        const value = await ctx.sessionController.list({}, AbortSignal.timeout(5000));
        const items = Array.isArray(value?.items) ? value.items : [];
        const runningIds = new Set();
        for (const it of items) {
          if (it && it.running === true && typeof it.sessionId === 'string' && it.origin !== 'subagent') {
            runningIds.add(it.sessionId);
          }
        }
        let finished = 0;
        for (const id of lastRunningIds) {
          if (!runningIds.has(id)) finished += 1;
        }
        if (finished > 0) {
          completedAt = Date.now();
          log('info', 'completed=' + finished + ' running=' + runningIds.size);
        }
        lastRunningIds = runningIds;
        cache = { ok: true, running: runningIds.size, completedAt, epoch, time: Date.now() };
      } catch (error) {
        log('warn', 'list failed: ' + (error && error.message ? error.message : error));
        cache = { ok: false, running: lastRunningIds.size, completedAt, epoch, time: Date.now() };
      } finally {
        inflight = null;
        cacheAt = Date.now();
      }
      return cache;
    })();
    return inflight;
  }

  if (httpPort > 0 && token !== '') {
    const server = http.createServer((req, res) => {
      const cors = {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, OPTIONS',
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
        const provided = req.headers['x-voice-token'] || url.searchParams.get('token') || '';
        if (provided !== token) {
          send(403, { ok: false, error: 'forbidden' });
          return;
        }
        if (req.method === 'GET' && url.pathname === '/work') {
          snapshot()
            .then((value) => { try { send(200, value); } catch { /* 连接已断 */ } })
            .catch((error) => {
              try { send(500, { ok: false, error: String(error && error.message ? error.message : error) }); } catch { /* 连接已断 */ }
            });
          return;
        }
        send(404, { ok: false, error: 'not-found' });
      } catch (error) {
        try { send(500, { ok: false, error: 'internal' }); } catch { /* 连接已断 */ }
        log('warn', 'http handler error: ' + (error && error.message ? error.message : error));
      }
    });
    server.on('error', (error) => log('warn', 'http server error: ' + (error && error.message ? error.message : error)));
    server.listen(httpPort, '127.0.0.1', () => log('info', 'http listening on 127.0.0.1:' + httpPort + ' epoch=' + epoch));
    ctx.effect(() => () => { try { server.close(); } catch { /* 已关 */ } }, 'dsh-work-status: http');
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
