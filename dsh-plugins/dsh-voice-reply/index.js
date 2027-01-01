// 回答回传 Hub：把「语音发起的提问」得到的回答文本交给手机伴侣 App。
//  - 监听 Host 的 session/event（global）；user/message 的 source.rpcId 以 voice- 开头
//    视为语音提问，该轮内的 assistant/message 文本累积成回答，turn/end 定稿。
//  - HTTP（默认 127.0.0.1:38473）：
//    GET /reply?token=...&after=<seq>
//      -> { ok, epoch, seq, items: [{ seq, text, final, time }] }
//    after=0 返回最近 20 条历史；after>0 只返回 seq 更大的。
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import os from 'node:os';

export const name = 'dsh-voice-reply';

export function apply(ctx, config = {}) {
  const httpPort = Number.isFinite(config.httpPort) ? config.httpPort : 38473;
  const token = resolveChannelToken(config);
  if (httpPort > 0 && token === '') console.error('dsh-voice-reply: no channel token configured; HTTP API disabled');
  const voicePrefix = typeof config.voicePrefix === 'string' && config.voicePrefix !== ''
    ? config.voicePrefix
    : 'voice-';
  const logFile = typeof config.logFile === 'string' && config.logFile !== ''
    ? config.logFile
    : path.join(os.homedir(), '.dsh', 'voice', 'voice-reply.log');
  const historyLimit = 20;
  const epoch = Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 8);

  let seq = 0;
  const items = [];
  // sessionId -> { pending: boolean, text: string }
  const turns = new Map();

  const log = (level, message) => {
    const line = new Date().toISOString() + ' [' + level + '] ' + message + '\n';
    try { fs.appendFileSync(logFile, line); } catch { /* 日志失败不影响功能 */ }
    try {
      const logger = ctx.logger;
      if (logger && typeof logger[level] === 'function') logger[level]('dsh-voice-reply: ' + message);
    } catch { /* logger 不可用 */ }
  };

  function publish(text, final) {
    if (typeof text !== 'string' || text.trim() === '') return;
    seq += 1;
    items.push({ seq, text, final: !!final, time: Date.now() });
    while (items.length > historyLimit) items.shift();
    log('info', 'reply seq=' + seq + ' chars=' + text.length + ' final=' + !!final);
  }

  function textOfContent(content) {
    if (!Array.isArray(content)) return '';
    const parts = [];
    for (const block of content) {
      if (!block || typeof block !== 'object') continue;
      if (block.type === 'text' && typeof block.text === 'string') {
        const t = block.text.trim();
        if (t !== '') parts.push(t);
      }
    }
    return parts.join('\n');
  }

  function onSessionEvent(session, event) {
    try {
      if (!session || !event) return;
      const sid = session.id;
      const type = event.type;
      const data = event.data || {};
      if (type === 'user/message') {
        const src = data.source || {};
        if (src.kind !== 'user') return;
        const rpc = typeof src.rpcId === 'string' ? src.rpcId : '';
        if (rpc.startsWith(voicePrefix)) {
          turns.set(sid, { pending: true, text: '' });
          log('info', 'voice turn start session=' + sid + ' rpc=' + rpc);
        } else {
          turns.set(sid, { pending: false, text: '' });
        }
        return;
      }
      if (type === 'assistant/message') {
        const st = turns.get(sid);
        if (!st || !st.pending) return;
        const t = textOfContent(data.message && data.message.content);
        if (t === '') return;
        st.text = st.text === '' ? t : st.text + '\n' + t;
        publish(st.text, false);
        return;
      }
      if (type === 'turn/end') {
        const st = turns.get(sid);
        if (!st || !st.pending) return;
        st.pending = false;
        const t = st.text;
        st.text = '';
        publish(t, true);
        log('info', 'voice turn end session=' + sid);
        return;
      }
    } catch (error) {
      log('warn', 'event handler error: ' + (error && error.stack ? error.stack : error));
    }
  }

  ctx.on('session/event', onSessionEvent, { global: true });
  log('info', 'voice reply hub ready epoch=' + epoch);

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
        if (req.method === 'GET' && url.pathname === '/reply') {
          let after = Number(url.searchParams.get('after') || '0');
          if (!Number.isFinite(after) || after < 0) after = 0;
          const list = items.filter((it) => it.seq > after);
          send(200, { ok: true, epoch, seq, items: list });
          return;
        }
        send(404, { ok: false, error: 'not-found' });
      } catch (error) {
        try { send(500, { ok: false, error: 'internal' }); } catch { /* 连接已断 */ }
        log('warn', 'http handler error: ' + (error && error.message ? error.message : error));
      }
    });
    server.on('error', (error) => log('warn', 'http server error: ' + (error && error.message ? error.message : error)));
    server.listen(httpPort, '127.0.0.1', () => log('info', 'http listening on 127.0.0.1:' + httpPort));
    ctx.effect(() => () => { try { server.close(); } catch { /* 已关 */ } }, 'dsh-voice-reply: http');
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
