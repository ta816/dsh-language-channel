# Architecture

> Compatibility: tested only on Xiaomi HyperOS 4 (Android 16). Super Island / Live Updates, the Quick Settings tile and band notification mirroring are platform-specific and need adaptation elsewhere.

```
 Android app (Language Channel / package com.dsharnessmobile.voicekey)
   Volume keys ──▶ KeyFilterService (accessibility) ──▶ VoiceKeyService
                                                        │  sherpa-onnx ASR (offline)
                                                        │
                                                        ├─ POST 127.0.0.1:38472/voice ──▶ DSH plugin dsh-voice-target
                                                        │                                    └─ sessionController.prompt()
                                                        │                                          └─ current DSH session
                                                        │
                                                        ├─ GET 127.0.0.1:38473/reply ──▶ dsh-voice-reply
                                                        │                                    (assistant/message + turn/end of voice turns)
                                                        │◀── answer text (live + final)
                                                        │
                                                        ├─ POST 127.0.0.1:38476/tts?voice=… ──▶ dsh-voice-tts2 ──▶ DeepSeek TTS API
                                                        │◀── WAV (one per sentence, prefetched)
                                                        │
                                                        └─ GET 127.0.0.1:38478/work ──▶ dsh-work-status2
                                                             (running session count + last completion)
```

## Components

### Android app (`android/`)

- **MainActivity** — card-based scrolling settings page: master switch, runtime status, reading settings (voice, answer length, speed 0.7–1.5× in 0.1 steps, subtitle follow), reminders (completion notification, vibration strength), theme (`system`/`light`/`dark`), notes; test buttons (replay, listen, test vibration, test notification) and the accessibility entry. Theme changes rebuild the activity with the other palette, while a snapshot of the old screen stays on top and a circular hole expands from the tapped option to reveal the real new-theme UI; the scroll position is restored. Test/notification buttons call the same paths as real events.
- **VoiceKeyService** — foreground service (`microphone` type):
  - accessibility key events from `KeyFilterService`: double click starts/stops dictation; a single click stops playback; single click while idle starts the double-click timer;
  - offline recognition (SenseVoice int8 for final segments, streaming Zipformer for live captions);
  - uploads the final text to `dsh-voice-target`;
  - polls `dsh-voice-reply` every second; shows the answer in the ongoing notification (Super Island via `android.requestPromotedOngoing`, `setShortCriticalText`), keeps a *waiting* state with the DSH whale-tail icon until the answer arrives;
  - speech: splits the answer into sentences, prefetches WAVs from `dsh-voice-tts2` in a background thread and plays them in order with `MediaPlayer` (playback speed from `tts_speed`, pitch fixed); falls back to `TextToSpeech` (sherpa/xiaomi/default engines) when the cloud call fails;
  - subtitle follow (`auto_scroll_pages`, default on): the capsule shows a 7-character window aligned to the current sentence position, refreshed every ~200 ms, while the current character stays on the left; the expanded card advances pages by the fraction of the answer already read;
  - low-priority work-status layer: when no voice layer is active, shows `工作中 N` (running sessions) or flashes `已完成` for 3.5 s; hidden when no session is running; completion triggers a short vibration at `vib_strength` and, when `work_done_notify` is on, a normal “session finished” notification that Mi Fitness can mirror to a band;
  - answer layer stays for 10 s after reading has completely finished (including sentence prefetch gaps), then yields to the work-status layer; a replay lifts it again;
  - local diagnostic HTTP endpoint on `127.0.0.1:38475` (`/status?token=…`).
- **KeyFilterService** — accessibility service that receives raw volume-key events without consuming them.
- **ChannelTileService** — Quick Settings tile that toggles the master switch; if recording permission is missing it opens the app.

### DSH plugins (`dsh-plugins/`)

| plugin | port | role |
|---|---|---|
| `dsh-voice-target` | 38472 | `/state` (armed + viewed session), `/arm`, `/session`, `/voice`; delivers dictated text to the viewed session; client plugin: sidebar toggle (`sidebar.footer.action`) + invisible session reporter (`conversation.composer.dock`) |
| `dsh-voice-reply` | 38473 | listens to `session/event`; marks turns whose `user/message.source.rpcId` starts with `voice-`; publishes `assistant/message` text (final=false) and `turn/end` (final=true) |
| `dsh-voice-tts2` | 38476 | DeepSeek TTS proxy; fixes streamed WAV headers, splits >1800-character inputs, supports `voice=stella|tide` |
| `dsh-work-status2` | 38478 | counts `running === true` sessions from `sessionController.list()` (subagent sessions excluded); reports the last completion timestamp |

All local endpoints require the shared token, read at runtime from `~/.dsh/voice/channel-token` or `LANGUAGE_CHANNEL_TOKEN` (never committed; a non-empty `token` in the plugin config still wins). The sidebar UI does not use the token: it calls authenticated same-origin `/api/voice-target/*` routes.

## Data flow of one voice turn

1. Volume key double-click → recording starts.
2. ASR segments are accumulated; the notification shows live text on the Super Island.
3. Volume key single click (or 12 s timeout) → final text posted to `dsh-voice-target` → prompt sent to the viewed session.
4. Notification switches to “thinking” (whale-tail icon, `思考中`) while waiting.
5. Assistant text arrives on the reply poll → shown on the island (paginated every ~100 characters when longer than one page), sentence-by-sentence TTS is fetched and played.
6. During playback with `auto_scroll_pages` on, the capsule subtitle and the answer page follow the speech; after playback ends + 10 s, the answer layer yields to the work-status layer.
7. When the session stops being `running`, the work layer flashes `已完成`, vibrates the phone and, if `work_done_notify` is enabled, posts the completion notification.

## Configuration surfaces

- Android SharedPreferences `voicekey` (see README table); includes `auto_scroll_pages` (subtitle follow + auto page turn), `vib_strength`, `work_done_notify`, `ui_theme`.
- Plugin config in each `cordis.patch.yml`: `httpPort` and an optional `token` (prefer the local token file); `dsh-voice-target` also `inboxDir` (defaults to `~/.dsh/voice/inbox`), `mode` (`queue`), optional `sessionId`.
- `dsh-voice-tts2` reads `DEEPSEEK_API_KEY` from the environment or `~/.dsh/.credentials.yaml`, sends `POST /v1/tools/tts {text, voice_id, format:"wav"}` and bills per character.
