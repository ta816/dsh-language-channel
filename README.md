# Language Channel

An Android companion app plus a set of [DeepSeek Harness](https://deepseek.com) (DSH) plugins that add a voice-first loop to DSH:

- press the volume keys to dictate (offline speech recognition with sherpa-onnx);
- the dictated text is delivered to the DSH session currently open in the Web UI;
- the answer appears on the Xiaomi HyperOS **Super Island** (Live Updates) and is read aloud — optionally through DeepSeek's official TTS API;
- long answers are paginated on the island; optionally the 7-character capsule subtitle follows the spoken text (the current character stays pinned to the left) and the answer card turns pages while it is read;
- a low-priority *work status* layer shows how many sessions are running, flashes “done”, and can vibrate the phone / post a notification that Mi Fitness mirrors to a band;
- a card-based settings UI with a deep-blue / near-black palette and three theme modes (system / light / dark); switching themes expands a circular reveal from the tapped option — the new UI inside the circle, the old UI outside;
- in-app controls for voice, speaking speed (0.7–1.5×), answer length, subtitle follow, vibration strength, completion notification, test buttons, and a Quick Settings tile.

> The plugins depend on DeepSeek Harness host APIs (`@deepseek-ai/*` packages) and client plugin slots. A DSH upgrade may require small adaptations.

> **Compatibility:** Developed and tested only on **Xiaomi HyperOS 4 (澎湃OS 4)** (Android 16). The Super Island / Live Updates integration, the Quick Settings tile and the “session finished” notification mirrored to a band via Mi Fitness rely on HyperOS 4 behaviour. Other devices, ROMs or OS versions require their own adaptation.

## Repository layout

- `android/` — the Android app (plain Java, no Gradle): `MainActivity` (card settings UI + theme reveal), `VoiceKeyService` (recognition, TTS, island notifications, reminders), `KeyFilterService` (accessibility key filter), `ChannelTileService` (Quick Settings tile), resources in `res/` (including `values/colors.xml` and `values/styles.xml`), and build helpers in `tools/` (`pack.py`, `Sign.java`, `Verify.java`).
- `dsh-plugins/`
  - `dsh-voice-target` — HTTP 38472: `/state`, `/arm`, `/voice` (POST text), `/session`; delivers dictated text through `sessionController.prompt`. The client plugin adds the sidebar toggle and reports the viewed session through authenticated same-origin `/api/voice-target/*` routes.
  - `dsh-voice-reply` — HTTP 38473: `GET /reply?token=…&after=…`; forwards answers of voice-originated turns (`requestId` starts with `voice-`).
  - `dsh-voice-tts2` — HTTP 38476: `POST/GET /tts?token=…&voice=stella|tide`; proxies DeepSeek's official TTS endpoint (`POST https://api.deepseek.com/v1/tools/tts`, voices `stella`/`tide`) and returns WAV.
  - `dsh-work-status2` — HTTP 38478: `GET /work?token=…`; number of running top-level sessions and the latest completion time.
- `docs/` — architecture, configuration and privacy notes.
- `CHANGELOG.md` — recent app/plugin changes.

## Requirements

- Android phone with API 28+ (Android 9+); tested only on Xiaomi HyperOS 4 (Android 16). Super Island / Live Updates, the Quick Settings tile and band notification mirroring need HyperOS 4 and may require adaptation elsewhere.
- DeepSeek Harness with a profile where local bundles can be installed.
- Offline ASR models — **not included**, see below.
- Optional: a DeepSeek API key for spoken answers through DeepSeek TTS. Without it, answers still show on the island and fall back to the system TTS engine.

## Speech models (not included)

Create `android/assets/` and unpack these **sherpa-onnx** model releases into it:

- `android/assets/sensevoice/` ← `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` (`model.int8.onnx`, `tokens.txt`)
- `android/assets/streaming/` ← `sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20` (`encoder-epoch-99-avg-1.int8.onnx`, `decoder-epoch-99-avg-1.onnx`, `joiner-epoch-99-avg-1.int8.onnx`, `tokens.txt`)

Download links:
- <https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2>
- <https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20.tar.bz2>

**Each model has its own license**; the MIT license of this repository covers only the code here.

To build you additionally need: the arm64-v8a `libsherpa-onnx-jni.so` and `libonnxruntime.so`, the sherpa-onnx Java classes jar, the Kotlin stdlib jar, Android SDK `android.jar`, `r8.jar` (d8) and `apksig.jar`. These are fetched from their own projects and are not committed either.

## Build (no Gradle)

The app is built from the command line with aapt2 + javac + d8 + apksig. Outline (run from `android/`):

1. `aapt2 compile --dir res -o build/res-compiled`
2. `aapt2 link --manifest AndroidManifest.xml -I "$ANDROID_JAR" --min-sdk-version 28 --target-sdk-version 34 --version-code <N> --version-name <V> --java build/gen -o build/base.apk build/res-compiled/*.flat` — this also generates `build/gen/com/dsharnessmobile/voicekey/R.java`
3. `javac` the four Java sources **and the generated `R.java`** against `android.jar`, the sherpa-onnx classes jar and the Kotlin stdlib jar
4. `d8` the classes together with the jars into `classes.dex`
5. `python3 tools/pack.py build/base.apk build/dex/classes.dex build/unsigned.apk <native-lib-dir> assets` — the assets directory must contain `channel-token`, `sensevoice/` and `streaming/` at its root
6. sign with your own keystore using `tools/Sign` (compile `tools/Sign.java` first), verify with `tools/Verify`

No keystore is included; create your own. The build embeds the speech models, so the resulting APK is large.

## Plugin setup (DeepSeek Harness)

1. Install the four folders under `dsh-plugins/` as local bundles in your DSH profile (the original setup linked them into the profile as `link:` packages and added them to `dsh.profile.bundles`).
2. Provide the local channel token (see **Local channel token / security** below): DSH reads `~/.dsh/voice/channel-token` (or `LANGUAGE_CHANNEL_TOKEN`); the Android build embeds `assets/channel-token`. Use `tools/rotate-local-token.sh` to generate a matching pair.
3. Provide the DeepSeek API key through `DEEPSEEK_API_KEY` or `~/.dsh/.credentials.yaml` (only needed for DeepSeek TTS).
4. Install the APK, enable the accessibility service “Language Channel”, grant microphone and notification permissions, turn on the app's master switch, then turn on the sidebar “音量键” toggle in the DSH Web UI.
5. Optional: add the **Language Channel** tile in Control Center to toggle the master switch. For band reminders, enable notifications for Language Channel in Mi Fitness (device → notifications/app notifications) and keep Bluetooth/band connected; phone Do Not Disturb or a disconnected band will suppress the reminder.

## Android app configuration

SharedPreferences file `voicekey`:

| key | meaning |
|---|---|
| `enabled` | master switch (default `false`) |
| `tts_voice` | `stella` (female) or `tide` (male), default `stella` |
| `tts_speed` | 0.7–1.5 (0.1 steps, default 1.1) |
| `tts_max_chars` | 200 / 400 / 600 answer length limit for reading (default 600) |
| `tts_bill_date` / `tts_bill_chars` | per-day character meter for the DeepSeek TTS cost estimate |
| `vib_strength` | 0–100 vibration amplitude (default 60) |
| `auto_scroll_pages` | default `true`: capsule subtitle follows speech and the answer card turns pages |
| `work_done_notify` | default `true`: post the “session finished” notification (used by band apps such as Mi Fitness) |
| `ui_theme` | `system` (default) / `light` / `dark` |

## Local channel token (security)

The local API token is a secret shared between the VoiceKey app and the four DSH plugins. It is **not** stored in this repository:

- DSH plugins read it at runtime from `~/.dsh/voice/channel-token` (or `LANGUAGE_CHANNEL_TOKEN`; a non-empty `token` in `cordis.patch.yml` still takes precedence).
- The Android app reads the `channel-token` asset baked into its APK.
- The sidebar UI never sees the token: it calls authenticated same-origin routes under `/api/voice-target/`.

Generate a matching pair (DSH token file + `android/assets/channel-token`) with:

    tools/rotate-local-token.sh

Then rebuild and install the APK and restart the DSH engine. Every local HTTP endpoint binds `127.0.0.1`, but any app on the same device with network permission can still reach loopback ports, so keep this token private and rotate it if it was ever published. Removing a token from the current tree does not remove it from git history.

## Privacy

- Speech recognition (sherpa-onnx SenseVoice + streaming zipformer) and all notification/reading logic run on-device.
- Dictated text goes only to the local DSH plugin on `127.0.0.1`.
- When spoken answers are enabled, the answer text is sent to DeepSeek's TTS API (paid by character). Without a key the app falls back to the system TTS engine.
- The theme switch captures a screenshot of the app's own settings screen in memory for the circular reveal animation; it is never written to disk or sent anywhere.
- No analytics or telemetry.

## License

MIT © 2027 ta816 — see [LICENSE](LICENSE). Third-party components (sherpa-onnx, Kotlin stdlib, speech models, DeepSeek TTS API) keep their own licenses/terms.
