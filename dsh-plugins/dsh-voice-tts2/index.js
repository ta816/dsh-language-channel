// DeepSeek 官方 TTS 代理：给手机 VoiceKey App 提供 WAV 朗读音频。
//  - POST /tts?token=...  body=朗读文本（UTF-8） -> 200 audio/wav
//  - GET  /tts?token=...&text=...                -> 200 audio/wav
//  - 错误：JSON { ok:false, error }
//  - key：环境变量 DEEPSEEK_API_KEY，否则 ~/.dsh/.credentials.yaml
//  - 上游：POST https://api.deepseek.com/v1/tools/tts { text, voice_id, format:'wav' }
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';

export const name = 'dsh-voice-tts2';

export function apply(ctx, config = {}) {
  const httpPort = Number.isFinite(config.httpPort) ? config.httpPort : 38476;
  const token = resolveChannelToken(config);
  if (httpPort > 0 && token === '') console.error('dsh-voice-tts2: no channel token configured; HTTP API disabled');
  const apiBase = typeof config.apiBase === 'string' && config.apiBase !== ''
    ? config.apiBase
    : 'https://api.deepseek.com';
  const voiceId = typeof config.voiceId === 'string' && config.voiceId !== '' ? config.voiceId : 'stella';
  const maxChars = 1800;
  const logFile = typeof config.logFile === 'string' && config.logFile !== ''
    ? config.logFile
    : path.join(os.homedir(), '.dsh', 'voice', 'voice-tts.log');

  const log = (level, message) => {
    const line = new Date().toISOString() + ' [' + level + '] ' + message + '\n';
    try { fs.appendFileSync(logFile, line); } catch { /* 日志失败不影响功能 */ }
    try {
      const logger = ctx.logger;
      if (logger && typeof logger[level] === 'function') logger[level]('dsh-voice-tts: ' + message);
    } catch { /* logger 不可用 */ }
  };

  function readApiKey() {
    const fromEnv = process.env.DEEPSEEK_API_KEY;
    if (fromEnv && fromEnv.trim()) return fromEnv.trim();
    for (const file of [
      path.join(os.homedir(), '.dsh', '.credentials.yaml'),
      path.join(os.homedir(), '.dsh', 'credentials.yaml'),
    ]) {
      try {
        const match = fs.readFileSync(file, 'utf8').match(/^\s*DEEPSEEK_API_KEY:\s*(\S+)\s*$/m);
        if (match) return match[1].replace(/^["']|["']$/g, '');
      } catch { /* 下一个 */ }
    }
    return '';
  }

  /** DeepSeek 流式 WAV 的 RIFF/data 长度是占位值，需要重写。 */
  function fixWav(buf) {
    if (buf.length < 44 || buf.toString('ascii', 0, 4) !== 'RIFF') return buf;
    buf.writeUInt32LE(buf.length - 8, 4);
    let off = 12;
    while (off + 8 <= buf.length) {
      const id = buf.toString('ascii', off, off + 4);
      const size = buf.readUInt32LE(off + 4);
      if (id === 'data') {
        buf.writeUInt32LE(buf.length - (off + 8), off + 4);
        break;
      }
      const next = off + 8 + size + (size % 2);
      if (!Number.isFinite(next) || next <= off || next > buf.length) break;
      off = next;
    }
    return buf;
  }

  function splitWav(buf) {
    let off = 12;
    while (off + 8 <= buf.length) {
      const id = buf.toString('ascii', off, off + 4);
      const size = buf.readUInt32LE(off + 4);
      if (id === 'data') return { header: buf.slice(0, off + 8), payload: buf.slice(off + 8) };
      const next = off + 8 + size + (size % 2);
      if (!Number.isFinite(next) || next <= off || next > buf.length) break;
      off = next;
    }
    return { header: buf, payload: Buffer.alloc(0) };
  }

  function splitText(text) {
    const clean = String(text || '').trim();
    if (clean.length <= maxChars) return clean ? [clean] : [];
    const sentences = clean.match(/[^。！？!?\n]+[。！？!?]?/g) || [clean];
    const chunks = [];
    let current = '';
    for (const sentence of sentences) {
      if (current && current.length + sentence.length > maxChars) {
        chunks.push(current);
        current = '';
      }
      if (sentence.length > maxChars) {
        for (let i = 0; i < sentence.length; i += maxChars) {
          const piece = sentence.slice(i, i + maxChars);
          if (piece.length === maxChars) chunks.push(piece);
          else current += piece;
        }
        continue;
      }
      current += sentence;
    }
    if (current.trim()) chunks.push(current);
    return chunks;
  }

  async function speakOnce(text, apiKey, voice) {
    const response = await fetch(apiBase + '/v1/tools/tts', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: 'Bearer ' + apiKey,
      },
      body: JSON.stringify({ text, voice_id: voice, format: 'wav' }),
      signal: AbortSignal.timeout(120000),
    });
    if (!response.ok) {
      const detail = await response.text().catch(() => '');
      throw new Error('DeepSeek TTS ' + response.status + (detail ? '：' + detail.slice(0, 160) : ''));
    }
    const buffer = Buffer.from(await response.arrayBuffer());
    if (buffer.length < 2000) throw new Error('DeepSeek TTS 返回的音频太短');
    return fixWav(buffer);
  }

  async function synthesize(text, voice) {
    const useVoice = (voice === 'tide' || voice === 'stella') ? voice : voiceId;
    const apiKey = readApiKey();
    if (!apiKey) throw new Error('没有 DEEPSEEK_API_KEY');
    const chunks = splitText(text);
    if (!chunks.length) throw new Error('没有可朗读的文字');
    const started = Date.now();
    if (chunks.length === 1) {
      const wav = await speakOnce(chunks[0], apiKey, useVoice);
      log('info', 'tts ok voice=' + useVoice + ' chars=' + chunks[0].length + ' bytes=' + wav.length + ' ms=' + (Date.now() - started));
      return wav;
    }
    const parts = [];
    for (const chunk of chunks) {
      parts.push(splitWav(await speakOnce(chunk, apiKey, useVoice)));
    }
    const header = Buffer.from(parts[0].header);
    const payloads = parts.map((part) => part.payload);
    const total = payloads.reduce((sum, payload) => sum + payload.length, 0);
    header.writeUInt32LE(4 + header.length - 8 + total, 4);
    header.writeUInt32LE(total, header.length - 4);
    const out = Buffer.concat([header, ...payloads]);
    log('info', 'tts ok voice=' + useVoice + ' chunks=' + chunks.length + ' chars=' + String(text).length + ' bytes=' + out.length + ' ms=' + (Date.now() - started));
    return out;
  }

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
        const provided = req.headers['x-voice-token'] || url.searchParams.get('token') || '';
        if (provided !== token) {
          send(403, { ok: false, error: 'forbidden' });
          return;
        }
        if (url.pathname !== '/tts') {
          send(404, { ok: false, error: 'not-found' });
          return;
        }
        const answer = (text) => {
          synthesize(text, url.searchParams.get('voice') || '')
            .then((wav) => {
              res.writeHead(200, {
                'Content-Type': 'audio/wav',
                'Content-Length': wav.length,
                ...cors,
              });
              res.end(wav);
            })
            .catch((error) => {
              const msg = error && error.message ? error.message : String(error);
              log('warn', 'tts failed: ' + msg);
              try { send(502, { ok: false, error: msg.slice(0, 200) }); } catch { /* 连接已断 */ }
            });
        };
        if (req.method === 'POST') {
          let body = '';
          req.setEncoding('utf8');
          req.on('data', (chunk) => {
            body += chunk;
            if (body.length > 20000) req.destroy();
          });
          req.on('end', () => { answer(body); });
          return;
        }
        if (req.method === 'GET') {
          answer(url.searchParams.get('text') || '');
          return;
        }
        send(405, { ok: false, error: 'method-not-allowed' });
      } catch (error) {
        try { send(500, { ok: false, error: 'internal' }); } catch { /* 连接已断 */ }
        log('warn', 'http handler error: ' + (error && error.message ? error.message : error));
      }
    });
    server.on('error', (error) => log('warn', 'http server error: ' + (error && error.message ? error.message : error)));
    server.listen(httpPort, '127.0.0.1', () => log('info', 'http listening on 127.0.0.1:' + httpPort));
    ctx.effect(() => () => { try { server.close(); } catch { /* 已关 */ } }, 'dsh-voice-tts: http');
    log('info', 'voice tts hub ready voice=' + voiceId);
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
