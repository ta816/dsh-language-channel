# Language Channel（语言渠道）

给 DeepSeek Harness（DSH）加一套语音交互闭环的 Android 伴侣 App + DSH 插件：

- 按音量键说话（本地离线语音识别，sherpa-onnx）；文本投递到 DSH 当前打开的会话；
- 回答显示在小米超级岛（Android 16 Live Updates），也可以朗读（可选：DeepSeek 官方 TTS API，按字符计费）；
- 长回答分页；开启字幕后，胶囊里 7 个字的窗口随朗读滚动（当前朗读字固定在左端），卡片按朗读进度自动翻页；可停止朗读、熄屏单击音量键停读；
- 低优先级「工作状态」胶囊显示正在工作的会话数，完成时闪「已完成」，并可按设置短震手机 / 发通知让手环震动；
- 卡片式设置界面，深蓝/近黑配色，支持跟随系统、浅色、深色三种主题；切换主题时以点击处为中心做圆洞扩散——洞里是新界面、洞外是旧界面，文字全程可读；
- App 内可调音色、语速（0.7×–1.5×）、朗读长度、字幕跟随、震动强度、完成通知，带试听/测试按钮；支持控制中心快捷按键。

> 插件依赖 DeepSeek Harness 的 Host API 和客户端插槽；DSH 升级时可能需要小改。

> **适配说明：** 本方案仅在 **小米澎湃OS 4**（Android 16）上开发并实测。超级岛（Live Updates）、控制中心快捷按键、以及经小米运动健康镜像到手环震动的「会话完成通知」等功能依赖澎湃OS 4 的特性；其他机型、系统或版本需要另行适配。

## 目录
- `android/` — Android App 源码（纯 Java，无 Gradle）：主界面、前台服务、无障碍按键过滤、控制中心快捷按键、资源、构建脚本在 `tools/`。`res/values/colors.xml` 与 `styles.xml` 提供深浅主题配色。
- `dsh-plugins/` — 四个 DSH 插件：`dsh-voice-target`（38472，投递语音）、`dsh-voice-reply`（38473，回传回答）、`dsh-voice-tts2`（38476，DeepSeek TTS 代理）、`dsh-work-status2`（38478，工作会话数）。
- `docs/ARCHITECTURE.md` — 架构与数据流。
- `CHANGELOG.md` — 近期版本变化。

## 模型（不随仓库分发）
在 `android/assets/` 下放入：
- `sensevoice/` ← `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17`（model.int8.onnx、tokens.txt）
- `streaming/` ← `sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20`（encoder-epoch-99-avg-1.int8.onnx、decoder-epoch-99-avg-1.onnx、joiner-epoch-99-avg-1.int8.onnx、tokens.txt）

下载：<https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models>。各模型遵循各自的许可证，MIT 只覆盖本仓库代码。还要自备 arm64-v8a 的 `libsherpa-onnx-jni.so`、`libonnxruntime.so`，以及 sherpa-onnx Java classes、Kotlin stdlib、`android.jar`、`r8.jar`、`apksig.jar`；这些都不在仓库内。

## 构建（无 Gradle）
英文 `README.md` 有完整步骤。要点是从 `android/` 目录执行：

1. `aapt2 compile --dir res -o build/res-compiled`
2. `aapt2 link ... --min-sdk-version 28 --target-sdk-version 34 --version-code <N> --version-name <V> --java build/gen -o build/base.apk ...`，同时生成 `build/gen/com/dsharnessmobile/voicekey/R.java`
3. `javac` 四个 Java 源文件**和生成的 R.java**，classpath 含 `android.jar`、sherpa-onnx classes、Kotlin stdlib
4. `d8` 生成 `build/dex/classes.dex`
5. `python3 tools/pack.py build/base.apk build/dex/classes.dex build/unsigned.apk <native-lib-dir> assets`
6. 用自备 keystore 经 `tools/Sign` 签名、`tools/Verify` 校验

仓库不含 keystore 和模型，打出的 APK 因包含模型会比较大。

## 配置与隐私
- App 配置存在 SharedPreferences `voicekey`（完整表格见 `README.md`，新增 `auto_scroll_pages`：字幕跟随朗读）；插件端口在各 `cordis.patch.yml` / `index.js`。
- **本地通道令牌不写进仓库**：DSH 插件运行时读 `~/.dsh/voice/channel-token`（或环境变量 `LANGUAGE_CHANNEL_TOKEN`；`cordis.patch.yml` 里显式的 `token` 优先），Android 端读 APK 里打入的 `channel-token` 资产。
- 用 `tools/rotate-local-token.sh` 一次生成两边匹配的新令牌，然后重新构建/安装 APK 并重启 DSH。所有本地接口只监听 `127.0.0.1`，但同机任何有网络权限的 App 仍能访问 loopback，令牌请勿外传；若曾被公开必须轮换。从当前树里删掉令牌不会抹去 git 历史。侧栏 UI 不接触令牌，走带 DSH 认证的同源 `/api/voice-target/*` 路由。
- 默认全部离线：语音识别、通知、朗读逻辑都在本机；DeepSeek TTS 开启时只把回答文字发给 DeepSeek 官方 API。主题切换只把 App 自己的设置页截图暂存在内存里做圆洞动画，不落盘、不外发。无遥测。

## 许可证
MIT © 2027 ta816。
