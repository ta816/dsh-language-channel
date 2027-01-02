package com.dsharnessmobile.voicekey;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.HomophoneReplacerConfig;
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig;
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig;
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.EndpointRule;
import com.k2fsa.sherpa.onnx.OnlineCtcFstDecoderConfig;
import com.k2fsa.sherpa.onnx.OnlineLMConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineNeMoCtcModelConfig;
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 音量键语音输入服务（v5，本地 SenseVoice 离线识别）：
 *  - 是否启用由 DSH 侧栏的「音量键」开关决定（轮询 127.0.0.1:38472/state）。
 *  - 未启用时按音量键无效；启用后双击开始录，再按一次结束并整段发送。
 *  - AudioRecord 16k 单声道 PCM16 持续录音，能量 VAD 自动断句，
 *    sherpa-onnx + SenseVoice int8 模型逐段识别，停顿累积、任意长段落不丢。
 *  - 结束后整段文本 POST 到 127.0.0.1:38472/voice。
 */
public class VoiceKeyService extends Service {
  private static final String TAG = "dsh-voicekey";
  private static final String CHANNEL_ID = "voice-key";
  private static final int NOTIFICATION_ID = 7101;
  private static final int NOTIFY_DONE_ID = 7102;
  private static final String CHANNEL_DONE = "work-done";
  private static final String ACTION_STOP_SPEAK = "com.dsharnessmobile.voicekey.action.STOP_SPEAK";
  private static final String ACTION_REPLAY = "com.dsharnessmobile.voicekey.action.REPLAY";
  private static final String ACTION_TEST_SPEAK = "com.dsharnessmobile.voicekey.action.TEST_SPEAK";
  private static final String ACTION_PREV_PAGE = "com.dsharnessmobile.voicekey.action.PREV_PAGE";
  private static final String ACTION_NEXT_PAGE = "com.dsharnessmobile.voicekey.action.NEXT_PAGE";
  private static final String ACTION_DELETE_LAST = "com.dsharnessmobile.voicekey.action.DELETE_LAST";
  private static final int REPLY_PAGE_CHARS = 100;
  private static final long REPLY_HOLD_MS = 10000L;
  private static final long WORK_FLASH_MS = 3500L;
  private static final String PREFS = "voicekey";
  private static final String PREF_VOICE = "tts_voice";
  private static final String PREF_MAX_CHARS = "tts_max_chars";
  private static final String PREF_BILL_DATE = "tts_bill_date";
  private static final String PREF_BILL_CHARS = "tts_bill_chars";
  private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";
  private static final String BASE = "http://127.0.0.1:38472";
  // 本地通道令牌不写进仓库：本地构建时放进 assets/channel-token（.gitignore 已排除）。
  private static String TOKEN = "";
  private static String STATE_URL = BASE + "/state";
  private static String VOICE_URL = BASE + "/voice";
  private static String REPLY_URL = "http://127.0.0.1:38473/reply";
  private static String CLOUD_TTS_URL = "http://127.0.0.1:38476/tts";
  private static String WORK_URL = "http://127.0.0.1:38478/work";
  private static final int TTS_MAX_CHARS = 600;
  private static final long DOUBLE_CLICK_MS = 500L;
  private static final int SAMPLE_RATE = 16000;

  static volatile VoiceKeyService instance;
  private final Handler main = new Handler(Looper.getMainLooper());
  private BroadcastReceiver receiver;
  private ContentObserver volumeObserver;

  private volatile boolean armed = false;
  private volatile boolean polling = true;
  private volatile boolean modelReady = false;
  private OfflineRecognizer recognizer;
  private OnlineRecognizer onlineRecognizer;
  private volatile boolean resetOnlineStream = false;
  private final Object engineLock = new Object();
  private boolean dictating = false;
  private boolean finishing = false;
  private int session = 0;
  private long lastVolumeAt = 0L;
  private long lastVolumeSignalAt = 0L;
  private long lastKeyAt = 0L;
  private final StringBuilder transcript = new StringBuilder();
  private final java.util.ArrayList<String> segments = new java.util.ArrayList<>();
  private volatile String livePartial = "";
  // 回答回传（DSH -> 超级岛 / TTS）
  private volatile String replyText = "";
  private volatile boolean waitingReply = false;
  private volatile long waitingSince = 0L;
  private volatile long waitGen = 0L;
  private volatile int replyPage = 0;
  private volatile boolean replyVisible = false;
  private volatile long replyHoldAt = 0L;
  private volatile long replyHoldGen = 0L;
  // 会话工作状态层（DSH 38478）
  private volatile int workRunning = 0;
  private volatile int workFailCount = 0;
  private volatile long workLastCompletedAt = 0L;
  private volatile long workFlashUntil = 0L;
  private volatile int lastReplySeq = 0;
  private volatile String replyEpoch = "";
  private TextToSpeech tts;
  private volatile boolean ttsReady = false;
  private volatile String ttsEngineUsed = "";
  private final ArrayDeque<String> ttsPending = new ArrayDeque<>();
  private PowerManager.WakeLock ttsWake;
  private volatile ServerSocket statusServer;
  // 停止朗读
  private volatile MediaPlayer currentPlayer;
  private volatile java.util.concurrent.CountDownLatch currentLatch;
  private volatile long stopEpoch = 0;
  private volatile boolean cloudBusy = false;
  // 胶囊滚动字幕（朗读时窗口跟随语音进度）
  private volatile String capsuleTicker = "";
  private volatile long capsuleTickerGen = 0L;
  private volatile long currentDurationMs = 0L;
  private static final int CAPSULE_WINDOW = 7;
  // DeepSeek 在线 TTS（DSH 代理 38476 -> WAV）
  private final ArrayDeque<String> cloudQueue = new ArrayDeque<>();
  private final Object cloudLock = new Object();
  private volatile String lastCloudError = "";

  /** 从本地 assets/channel-token 读取通道令牌；缺失时保持空串（所有本地 API 会被拒绝）。 */
  private void loadChannelToken() {
    String value = "";
    try (InputStream in = getAssets().open("channel-token")) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[256];
      int n;
      while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
      value = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    } catch (Exception e) {
      Log.w(TAG, "channel-token asset missing or unreadable; local APIs will be refused", e);
    }
    TOKEN = value;
    STATE_URL = BASE + "/state?token=" + TOKEN;
    VOICE_URL = BASE + "/voice?token=" + TOKEN;
    REPLY_URL = "http://127.0.0.1:38473/reply?token=" + TOKEN;
    CLOUD_TTS_URL = "http://127.0.0.1:38476/tts?token=" + TOKEN;
    WORK_URL = "http://127.0.0.1:38478/work?token=" + TOKEN;
  }

  @Override
  public IBinder onBind(Intent intent) { return null; }

  @Override

  public void onCreate() {
    super.onCreate();
    loadChannelToken();
    instance = this;
    NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Language Channel", NotificationManager.IMPORTANCE_LOW));
    NotificationChannel doneCh = new NotificationChannel(CHANNEL_DONE, "会话完成", NotificationManager.IMPORTANCE_DEFAULT);
    doneCh.setDescription("会话完成时的提醒（手环震动靠它镜像）");
    doneCh.setSound(null, null);
    doneCh.enableVibration(false);
    doneCh.enableLights(false);
    doneCh.setShowBadge(false);
    nm.createNotificationChannel(doneCh);
    startForegroundCompat("正在准备离线模型…");
    if (!isAppEnabled()) {
      Log.i(TAG, "app master switch is off; stopping");
      stopSelf();
      return;
    }
    registerVolumeReceiver();
    registerVolumeObserver();
    loadModelAsync();
    startStatePoller();
    startReplyPoller();
    initTts();
    startStatusServer();
    startCloudTts();
    startWorkPoller();
    Log.i(TAG, "service created");
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null) {
      String action = intent.getAction();
      if (ACTION_STOP_SPEAK.equals(action)) {
        stopSpeaking();
      } else if (ACTION_REPLAY.equals(action)) {
        replayLast();
      } else if (ACTION_PREV_PAGE.equals(action)) {
        if (replyPage > 0) {
          replyPage--;
          updateNotification("");
        }
      } else if (ACTION_NEXT_PAGE.equals(action)) {
        java.util.List<String> pages = splitPages(replyText == null ? "" : replyText.trim(), REPLY_PAGE_CHARS);
        if (replyPage < pages.size() - 1) {
          replyPage++;
          updateNotification("");
        }
      } else if (ACTION_DELETE_LAST.equals(action)) {
        deleteLastSegment();
      } else if (ACTION_TEST_SPEAK.equals(action)) {
        speakReply("你好，这是 Language Channel 的试听，语速和音色跟着当前设置。");
      }
    }
    return START_NOT_STICKY;
  }

  private boolean isAppEnabled() {
    return getSharedPreferences("voicekey", MODE_PRIVATE).getBoolean("enabled", false);
  }

  @Override
  public void onDestroy() {
    if (instance == this) instance = null;
    polling = false;
    dictating = false;
    session++;
    try { main.removeCallbacksAndMessages(null); } catch (Throwable ignored) {}
    try { if (receiver != null) unregisterReceiver(receiver); } catch (Throwable ignored) {}
    receiver = null;
    try { if (volumeObserver != null) getContentResolver().unregisterContentObserver(volumeObserver); } catch (Throwable ignored) {}
    volumeObserver = null;
    try { if (statusServer != null) statusServer.close(); } catch (Throwable ignored) {}
    statusServer = null;
    try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Throwable ignored) {}
    tts = null;
    ttsReady = false;
    releaseTtsWake();
    super.onDestroy();
  }

  // ---------- 离线模型 ----------
  private void loadModelAsync() {
    new Thread(() -> {
      try {
        File dir = new File(getFilesDir(), "sensevoice");
        File model = new File(dir, "model.int8.onnx");
        File tokens = new File(dir, "tokens.txt");
        if (!model.exists() || model.length() < 1000000 || !tokens.exists()) {
          Log.i(TAG, "extracting sensevoice model to " + dir);
          updateNotification("首次启动：正在解压 SenseVoice 模型…");
          dir.mkdirs();
          copyAsset("sensevoice/model.int8.onnx", model);
          copyAsset("sensevoice/tokens.txt", tokens);
        }
        updateNotification("正在加载 SenseVoice 模型…");
        FeatureConfig feat = new FeatureConfig(SAMPLE_RATE, 80, 0f);
        OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig(model.getAbsolutePath(), "zh", true);
        OfflineModelConfig mc = new OfflineModelConfig(
            new OfflineTransducerModelConfig("", "", ""),
            new OfflineParaformerModelConfig(""),
            new OfflineWhisperModelConfig("", "", "", "", 0),
            new OfflineFireRedAsrModelConfig("", ""),
            new OfflineMoonshineModelConfig("", "", "", ""),
            new OfflineNemoEncDecCtcModelConfig(""),
            sv,
            new OfflineDolphinModelConfig(""),
            "",
            4,
            false,
            "cpu",
            "",
            tokens.getAbsolutePath(),
            "",
            "");
        OfflineRecognizerConfig cfg = new OfflineRecognizerConfig(
            feat, mc, new HomophoneReplacerConfig("", "", ""),
            "greedy_search", 4, "", 1.5f, "", "", 0f);
        recognizer = new OfflineRecognizer(null, cfg);
        Log.i(TAG, "sensevoice ready");
        // 流式识别模型（Zipformer 中英双语）：只用于超级岛/通知上的实时字幕
        File sdir = new File(getFilesDir(), "streaming");
        File enc = new File(sdir, "encoder.int8.onnx");
        File dec = new File(sdir, "decoder.onnx");
        File joi = new File(sdir, "joiner.int8.onnx");
        File stok = new File(sdir, "tokens.txt");
        if (!enc.exists() || !dec.exists() || !joi.exists() || !stok.exists()) {
          Log.i(TAG, "extracting streaming model to " + sdir);
          updateNotification("首次启动：正在解压流式模型…");
          sdir.mkdirs();
          copyAsset("streaming/encoder.int8.onnx", enc);
          copyAsset("streaming/decoder.onnx", dec);
          copyAsset("streaming/joiner.int8.onnx", joi);
          copyAsset("streaming/tokens.txt", stok);
        }
        updateNotification("正在加载流式模型…");
        OnlineTransducerModelConfig tc = new OnlineTransducerModelConfig(
            enc.getAbsolutePath(), dec.getAbsolutePath(), joi.getAbsolutePath());
        OnlineModelConfig omc = new OnlineModelConfig(tc,
            new OnlineParaformerModelConfig("", ""),
            new OnlineZipformer2CtcModelConfig(""),
            new OnlineNeMoCtcModelConfig(""),
            stok.getAbsolutePath(), 2, false, "cpu", "", "", "");
        OnlineRecognizerConfig orc = new OnlineRecognizerConfig(
            feat, omc,
            new OnlineLMConfig("", 0f),
            new OnlineCtcFstDecoderConfig("", 6000),
            new HomophoneReplacerConfig("", "", ""),
            new EndpointConfig(
                new EndpointRule(false, 2.4f, 0f),
                new EndpointRule(false, 1.2f, 0f),
                new EndpointRule(true, 0f, 20f)),
            true, "greedy_search", 4, "", 1.5f, "", "", 0f);
        onlineRecognizer = new OnlineRecognizer(null, orc);
        Log.i(TAG, "streaming ready");
        modelReady = true;
        if (!dictating) {
          updateNotification(armed
              ? "已启用：双击音量键开始说话（再按一次结束）"
              : "未启用：请在 DSH 侧栏点「音量键」开启");
        }
      } catch (Throwable t) {
        Log.w(TAG, "model load failed", t);
        updateNotification("离线模型加载失败：" + t);
      }
    }, "voicekey-model").start();
  }

  private void copyAsset(String assetPath, File dest) throws IOException {
    File parent = dest.getParentFile();
    if (parent != null) parent.mkdirs();
    try (InputStream in = getAssets().open(assetPath); OutputStream out = new FileOutputStream(dest)) {
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
  }

  // ---------- 通知 ----------
  /** 会话完成：发一条普通（非常驻）通知——小米运动健康会把它镜像到手环震动。 */
  private void notifyWorkDone(int running) {
    try {
      NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
      if (nm == null) return;
      PendingIntent pi = PendingIntent.getActivity(this, 1,
          new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
      Notification n = new Notification.Builder(this, CHANNEL_DONE)
          .setSmallIcon(notificationIconRes(false))
          .setContentTitle("Language Channel")
          .setContentText(running > 0 ? ("会话已完成 · 还有 " + running + " 个对话在工作") : "会话已完成")
          .setContentIntent(pi)
          .setAutoCancel(true)
          .setOnlyAlertOnce(true)
          .build();
      nm.notify(NOTIFY_DONE_ID, n);
      main.postDelayed(() -> {
        try { nm.cancel(NOTIFY_DONE_ID); } catch (Throwable ignored) {}
      }, 8000L);
    } catch (Throwable ignored) {}
  }

  /** 测试通知：与「会话完成」同渠道、同通知 id（给小米运动健康镜像到手环震动）。 */
  static void postTestDoneNotification(Context ctx) {
    try {
      NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
      if (nm == null) return;
      NotificationChannel doneCh = new NotificationChannel(CHANNEL_DONE, "会话完成", NotificationManager.IMPORTANCE_DEFAULT);
      doneCh.setDescription("会话完成时的提醒（手环震动靠它镜像）");
      doneCh.setSound(null, null);
      doneCh.enableVibration(false);
      doneCh.enableLights(false);
      doneCh.setShowBadge(false);
      nm.createNotificationChannel(doneCh);
      int icon = android.R.drawable.ic_btn_speak_now;
      try {
        int id = ctx.getResources().getIdentifier("ic_deepseek_whale", "drawable", ctx.getPackageName());
        if (id != 0) icon = id;
      } catch (Throwable ignored) {}
      PendingIntent pi = PendingIntent.getActivity(ctx, 1,
          new Intent(ctx, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
      Notification n = new Notification.Builder(ctx, CHANNEL_DONE)
          .setSmallIcon(icon)
          .setContentTitle("Language Channel")
          .setContentText("会话已完成（测试）")
          .setContentIntent(pi)
          .setAutoCancel(true)
          .setOnlyAlertOnce(true)
          .build();
      nm.notify(NOTIFY_DONE_ID, n);
      new Handler(Looper.getMainLooper()).postDelayed(() -> {
        try { nm.cancel(NOTIFY_DONE_ID); } catch (Throwable ignored) {}
      }, 8000L);
    } catch (Throwable ignored) {}
  }

  private Notification buildNotification(String text) {
    PendingIntent pending = PendingIntent.getActivity(
        this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    boolean live = dictating || finishing;
    String baseText;
    synchronized (transcript) { baseText = transcript.toString(); }
    String liveText = (baseText + (livePartial == null ? "" : livePartial)).trim();
    String rt = replyText == null ? "" : replyText.trim();
    boolean showReply = !live && replyVisible && !rt.isEmpty();
    boolean showWaiting = !live && !showReply && waitingReply;
    long nowMono = SystemClock.elapsedRealtime();
    boolean showCompleted = !live && !showReply && !showWaiting
        && workLastCompletedAt > 0 && nowMono < workFlashUntil;
    boolean showWork = !live && !showReply && !showWaiting && !showCompleted && workRunning > 0;

    java.util.List<String> pages = showReply
        ? splitPages(rt, REPLY_PAGE_CHARS) : java.util.Collections.emptyList();
    int pageCount = pages.size();
    int page = 0;
    if (pageCount > 0) {
      page = Math.max(0, Math.min(replyPage, pageCount - 1));
      replyPage = page;
    }
    String pageText = pageCount > 0 ? pages.get(page) : "";
    String body;
    String title;
    if (live) {
      body = liveText.isEmpty() ? "正在听…" : liveText;
      title = "正在听…";
    } else if (showReply) {
      body = pageText;
      title = pageCount > 1 ? ("回答（" + (page + 1) + "/" + pageCount + "）") : "回答";
    } else if (showWaiting) {
      body = "DeepSeek Harness 正在思考…";
      title = "思考中…";
    } else if (showCompleted) {
      body = "对话工作已完成";
      title = "已完成";
    } else if (showWork) {
      body = "有 " + workRunning + " 个对话正在工作";
      title = "工作中";
    } else {
      body = text;
      title = "Language Channel";
    }
    Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
        .setSmallIcon(notificationIconRes(showWaiting))
        .setColor(0xFF4D6BFE)
        .setContentTitle(title)
        .setContentText(body)
        .setContentIntent(pending)
        .setOngoing(true)
        .setOnlyAlertOnce(true);
    if (live || showReply || showWaiting || showCompleted || showWork) {
      // 听写中 / 回答展示 / 等待回答：都保持在超级岛（Android 16+ Live Updates）。
      try {
        Notification.BigTextStyle big = new Notification.BigTextStyle();
        big.bigText(body);
        b.setStyle(big);
        b.setSubText("Language Channel");
        if (Build.VERSION.SDK_INT >= 36) {
          android.os.Bundle extras = new android.os.Bundle();
          extras.putBoolean("android.requestPromotedOngoing", true);
          b.addExtras(extras);
          String capsule;
          if (dictating) {
            capsule = liveText.isEmpty() ? "正在听" : lastChars(liveText, 7);
          } else if (finishing) {
            capsule = "正在结束";
          } else if (showReply) {
            capsule = (capsuleTicker == null || capsuleTicker.isEmpty()) ? firstChars(rt, 7) : capsuleTicker;
          } else if (showWaiting) {
            capsule = "思考中";
          } else if (showCompleted) {
            capsule = "已完成";
          } else {
            capsule = "工作中" + workRunning;
          }
          b.setShortCriticalText(capsule);
        }
      } catch (Throwable t) {
        Log.w(TAG, "live update style failed", t);
      }
    }
    if (dictating) {
      // 听写中：展开卡片上的「删末段」按钮
      try {
        Intent delIntent = new Intent(this, VoiceKeyService.class).setAction(ACTION_DELETE_LAST);
        PendingIntent delPi = PendingIntent.getService(this, 6, delIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.addAction(new Notification.Action.Builder(
            android.R.drawable.ic_menu_delete, "删末段", delPi).build());
      } catch (Throwable t) {
        Log.w(TAG, "add delete action failed", t);
      }
    }
    if (showReply) {
      try {
        Intent stopIntent = new Intent(this, VoiceKeyService.class).setAction(ACTION_STOP_SPEAK);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.addAction(new Notification.Action.Builder(
            android.R.drawable.ic_media_pause, "停止朗读", stopPi).build());
        if (pageCount > 1) {
          if (page > 0) {
            Intent prev = new Intent(this, VoiceKeyService.class).setAction(ACTION_PREV_PAGE);
            PendingIntent prevPi = PendingIntent.getService(this, 4, prev,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "上一页", prevPi).build());
          }
          if (page < pageCount - 1) {
            Intent next = new Intent(this, VoiceKeyService.class).setAction(ACTION_NEXT_PAGE);
            PendingIntent nextPi = PendingIntent.getService(this, 5, next,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_next, "下一页", nextPi).build());
          }
        } else {
          Intent replayIntent = new Intent(this, VoiceKeyService.class).setAction(ACTION_REPLAY);
          PendingIntent replayPi = PendingIntent.getService(this, 3, replayIntent,
              PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
          b.addAction(new Notification.Action.Builder(
              android.R.drawable.ic_media_play, "重读", replayPi).build());
        }
      } catch (Throwable t) {
        Log.w(TAG, "add actions failed", t);
      }
    }
    return b.build();
  }

  /** 长回答按字符分页（尽量在句末断开），通知上提供上一页/下一页。 */
  private static java.util.List<String> splitPages(String text, int size) {
    java.util.ArrayList<String> out = new java.util.ArrayList<>();
    String t = text == null ? "" : text.trim();
    if (t.isEmpty()) return out;
    int n = size <= 0 ? REPLY_PAGE_CHARS : size;
    int i = 0;
    while (i < t.length()) {
      int end = Math.min(t.length(), i + n);
      if (end < t.length()) {
        int cut = -1;
        for (int k = end; k > i && k > end - 30; k--) {
          char c = t.charAt(k - 1);
          if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n' || c == '；' || c == ';') {
            cut = k;
            break;
          }
        }
        if (cut > i) end = cut;
      }
      String piece = t.substring(i, end).trim();
      if (!piece.isEmpty()) out.add(piece);
      i = end;
    }
    return out;
  }

  /** 通知小图标：优先用内置的 DeepSeek 鲸鱼图标（超级岛胶囊显示它），找不到再退回系统麦克风。 */
  private int notificationIconRes(boolean waiting) {
    try {
      int id = getResources().getIdentifier(
          waiting ? "ic_whale_tail" : "ic_deepseek_whale", "drawable", getPackageName());
      if (id != 0) return id;
    } catch (Throwable ignored) {}
    return android.R.drawable.ic_btn_speak_now;
  }

  private static String lastChars(String s, int n) {
    if (s == null) return "";
    return s.length() <= n ? s : s.substring(s.length() - n);
  }

  private static String firstChars(String s, int n) {
    if (s == null) return "";
    String t = s.replaceAll("\\s+", " ").trim();
    return t.length() <= n ? t : t.substring(0, n);
  }

  private void startForegroundCompat(String text) {
    try {
      Notification n = buildNotification(text);
      if (Build.VERSION.SDK_INT >= 29) {
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
      } else {
        startForeground(NOTIFICATION_ID, n);
      }
    } catch (Throwable t) {
      Log.w(TAG, "startForeground failed", t);
    }
  }

  private void updateNotification(String text) {
    try {
      NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
      nm.notify(NOTIFICATION_ID, buildNotification(text));
    } catch (Throwable ignored) {}
  }

  // ---------- 与 DSH Hub 的状态同步 ----------
  private void startStatePoller() {
    Thread poller = new Thread(() -> {
      while (polling) {
        boolean state = fetchArmed();
        if (state != armed) {
          armed = state;
          Log.i(TAG, "armed=" + armed);
          if (!armed && dictating) main.post(this::finishDictation);
          if (!dictating) {
            updateNotification(!modelReady ? "正在准备离线模型…" : (armed
                ? "已启用：双击音量键开始说话（再按一次结束）"
                : "未启用：请在 DSH 侧栏点「音量键」开启"));
          }
        }
        try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
      }
    }, "voicekey-state");
    poller.start();
  }

  private boolean fetchArmed() {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(STATE_URL).openConnection();
      conn.setConnectTimeout(800);
      conn.setReadTimeout(1000);
      conn.setRequestMethod("GET");
      if (conn.getResponseCode() != 200) return armed;
      InputStream is = conn.getInputStream();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[512];
      int n;
      while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
      is.close();
      String body = out.toString("UTF-8");
      if (body.contains("\"armed\":true")) return true;
      if (body.contains("\"armed\":false")) return false;
      return armed;
    } catch (Throwable t) {
      return armed;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  // ---------- 回答回传（DSH 38473 -> 超级岛 / TTS） ----------
  private void startReplyPoller() {
    Thread poller = new Thread(() -> {
      while (polling) {
        try { pollReplies(); } catch (Throwable t) { Log.w(TAG, "reply poll failed", t); }
        try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
      }
    }, "voicekey-reply");
    poller.setDaemon(true);
    poller.start();
  }

  private void pollReplies() {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(REPLY_URL + "&after=" + lastReplySeq).openConnection();
      conn.setConnectTimeout(800);
      conn.setReadTimeout(1200);
      conn.setRequestMethod("GET");
      if (conn.getResponseCode() != 200) return;
      InputStream is = conn.getInputStream();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[1024];
      int n;
      while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
      is.close();
      JSONObject j = new JSONObject(out.toString("UTF-8"));
      String epoch = j.optString("epoch", "");
      int seq = j.optInt("seq", 0);
      boolean firstSync = replyEpoch.isEmpty() || !replyEpoch.equals(epoch);
      if (firstSync) {
        // 首次连接（或 DSH 插件重启）：只对齐序号，不重放旧回答
        replyEpoch = epoch;
        lastReplySeq = seq;
        return;
      }
      JSONArray items = j.optJSONArray("items");
      if (items == null) {
        if (seq > lastReplySeq) lastReplySeq = seq;
        return;
      }
      for (int i = 0; i < items.length(); i++) {
        JSONObject it = items.optJSONObject(i);
        if (it == null) continue;
        int s = it.optInt("seq", 0);
        if (s <= lastReplySeq) continue;
        lastReplySeq = s;
        String text = it.optString("text", "").trim();
        boolean fin = it.optBoolean("final", false);
        if (text.isEmpty()) continue;
        handleReply(text, fin);
      }
      if (seq > lastReplySeq) lastReplySeq = seq;
    } catch (Throwable t) {
      // DSH 暂时没开 / 插件未装：静默，下一轮再试
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  private void handleReply(String text, boolean fin) {
    replyText = text;
    waitingReply = false;
    replyPage = 0;
    boolean screenOn = isScreenOn();
    Log.i(TAG, "reply seq=" + lastReplySeq + " chars=" + text.length() + " final=" + fin
        + " screen=" + (screenOn ? "on" : "off"));
    if (!dictating && !finishing) {
      showReplyLayerAndHold();
    }
    if (fin) {
      speakReply(text);
    }
  }

  private boolean isScreenOn() {
    try {
      PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
      return pm == null || pm.isInteractive();
    } catch (Throwable t) {
      return true;
    }
  }

  // ---------- TTS 朗读（回答；优先 sherpa 神经语音引擎） ----------
  private static final String ENGINE_SHERPA = "com.k2fsa.sherpa.onnx.tts.engine";
  private static final String ENGINE_XIAOMI = "com.xiaomi.mibrain.speech";
  private int ttsAttempt = 0;

  private void initTts() {
    if (tts != null) return;
    if (ttsAttempt >= 3) ttsAttempt = 0;
    nextTtsEngine();
  }

  private void nextTtsEngine() {
    if (tts != null) return;
    String engine;
    if (ttsAttempt == 0) engine = ENGINE_SHERPA;
    else if (ttsAttempt == 1) engine = ENGINE_XIAOMI;
    else engine = null;
    ttsAttempt++;
    bindTts(engine);
  }

  private void bindTts(final String engine) {
    if (tts != null) return;
    TextToSpeech.OnInitListener listener = status -> onTtsInit(engine, status);
    try {
      tts = engine == null ? new TextToSpeech(this, listener) : new TextToSpeech(this, listener, engine);
    } catch (Throwable t) {
      Log.w(TAG, "tts bind failed engine=" + engine, t);
      tts = null;
      ttsReady = false;
      if (ttsAttempt < 3) nextTtsEngine();
    }
  }

  private void onTtsInit(final String engine, int status) {
    if (status == TextToSpeech.SUCCESS) {
      ttsReady = true;
      ttsEngineUsed = engine != null ? engine : "default";
      try { tts.setLanguage(Locale.SIMPLIFIED_CHINESE); } catch (Throwable ignored) {}
      try {
        AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();
        tts.setAudioAttributes(attrs);
      } catch (Throwable ignored) {}
      String[] pending;
      synchronized (ttsPending) {
        pending = ttsPending.toArray(new String[0]);
        ttsPending.clear();
      }
      for (String s : pending) doSpeak(s);
      Log.i(TAG, "tts ready engine=" + engine);
    } else {
      Log.w(TAG, "tts init failed status=" + status + " engine=" + engine);
      try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
      tts = null;
      ttsReady = false;
      ttsEngineUsed = "";
      if (ttsAttempt < 3) nextTtsEngine();
    }
  }

  /** 朗读回答（亮屏熄屏都念；超级岛照旧显示）：DeepSeek 在线 TTS 优先，失败退回系统引擎。 */
  private void speakReply(String text) {
    final String clean = toSpeechText(text, maxCharsPref());
    if (clean.isEmpty()) return;
    synchronized (cloudLock) { cloudQueue.addLast(clean); }
  }

  private void replayLast() {
    String text = replyText == null ? "" : replyText.trim();
    if (text.isEmpty()) return;
    Log.i(TAG, "replay last reply chars=" + text.length());
    stopSpeaking();
    replyPage = 0;
    showReplyLayerAndHold();
    speakReply(text);
  }

  /** 回答显示层：保持显示；朗读结束（含重读）后 REPLY_HOLD_MS 才让位给工作状态层。 */
  private void showReplyLayerAndHold() {
    final long gen = ++replyHoldGen;
    replyVisible = true;
    replyHoldAt = 0L;
    updateNotification("");
    main.postDelayed(() -> checkReplyHold(gen), 500L);
  }

  private void checkReplyHold(final long gen) {
    if (gen != replyHoldGen || !polling) return;
    if (isReadingAloud()) {
      replyHoldAt = 0L;   // 朗读又开始了：退场计时清零，等真正念完再重新计 10 秒
      main.postDelayed(() -> checkReplyHold(gen), 1000L);
      return;
    }
    long now = SystemClock.elapsedRealtime();
    if (replyHoldAt == 0L) replyHoldAt = now + REPLY_HOLD_MS;
    if (now >= replyHoldAt) {
      replyVisible = false;
      replyHoldAt = 0L;
      replyHoldGen++;
      updateNotification("");
      return;
    }
    main.postDelayed(() -> checkReplyHold(gen), Math.max(200L, replyHoldAt - now));
  }

  // ---------- 会话工作状态（DSH 38478，低优先级常驻层） ----------
  private void startWorkPoller() {
    Thread t = new Thread(() -> {
      while (polling) {
        try { pollWork(); } catch (Throwable ignored) {}
        try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
      }
    }, "voicekey-work");
    t.setDaemon(true);
    t.start();
  }

  private void pollWork() {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(WORK_URL).openConnection();
      conn.setConnectTimeout(800);
      conn.setReadTimeout(1500);
      conn.setRequestMethod("GET");
      if (conn.getResponseCode() != 200) { onWorkFail(); return; }
      InputStream is = conn.getInputStream();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[512];
      int n;
      while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
      is.close();
      JSONObject j = new JSONObject(out.toString("UTF-8"));
      if (!j.optBoolean("ok", false)) { onWorkFail(); return; }
      workFailCount = 0;
      int running = j.optInt("running", 0);
      long completedAt = j.optLong("completedAt", 0L);
      boolean changed = (running != workRunning);
      workRunning = running;
      if (completedAt > workLastCompletedAt) {
        workLastCompletedAt = completedAt;
        long age = System.currentTimeMillis() - completedAt;
        if (age >= 0 && age < 8000) {
          workFlashUntil = SystemClock.elapsedRealtime() + WORK_FLASH_MS;
          changed = true;
          buzz(60);   // 会话完成：短促震动提醒（强度跟设置走）
          if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("work_done_notify", true)) {
            notifyWorkDone(workRunning);
          }
          main.postDelayed(() -> {
            if (SystemClock.elapsedRealtime() >= workFlashUntil) updateNotification("");
          }, WORK_FLASH_MS + 150L);
        }
      }
      if (workFlashUntil != 0L && SystemClock.elapsedRealtime() >= workFlashUntil) {
        workFlashUntil = 0L;
        changed = true;
      }
      if (changed && !dictating && !finishing) updateNotification("");
    } catch (Throwable t) {
      onWorkFail();
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  private void onWorkFail() {
    workFailCount++;
    if (workFailCount >= 3 && workRunning != 0) {
      workRunning = 0;
      if (!dictating && !finishing) updateNotification("");
    }
  }

  private String currentVoice() {
    String v = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_VOICE, "stella");
    return "tide".equals(v) ? "tide" : "stella";
  }

  private int maxCharsPref() {
    int v = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_MAX_CHARS, 600);
    return v >= 100 && v <= 2000 ? v : 600;
  }

  private void speakSystem(final String clean) {
    main.post(() -> {
      if (tts == null) initTts();
      if (ttsReady && tts != null) {
        doSpeak(clean);
      } else {
        synchronized (ttsPending) { ttsPending.add(clean); }
      }
    });
  }

  // ---------- DeepSeek 在线 TTS 播放 ----------
  private void startCloudTts() {
    Thread t = new Thread(() -> {
      while (polling) {
        String text;
        synchronized (cloudLock) {
          text = cloudQueue.isEmpty() ? null : cloudQueue.pollFirst();
        }
        if (text == null) {
          try { Thread.sleep(100); } catch (InterruptedException e) { break; }
          continue;
        }
        final long epoch = stopEpoch;
        final String voice = currentVoice();
        int played = 0;
        cloudBusy = true;
        final int[] idx = { 0 };
        java.util.concurrent.ExecutorService fetcher = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
          java.util.List<String> pieces = splitForTts(text);
          java.util.List<java.util.concurrent.Future<File>> futures = new java.util.ArrayList<>();
          for (String piece : pieces) {
            final String p = piece;
            final int i = idx[0]++;
            futures.add(fetcher.submit(() -> downloadCloud(p, epoch, voice, i)));
          }
          int totalChars = 0;
          for (String pp : pieces) totalChars += pp.length();
          int consumedChars = 0;
          boolean failed = false;
          for (int i = 0; i < pieces.size(); i++) {
            if (!polling || epoch != stopEpoch) { failed = true; break; }
            // 朗读自动翻页：按已播字符比例切换超级岛当前页（可在 App 里关闭）
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_scroll_pages", true)) {
              try {
                String rtNow = replyText == null ? "" : replyText.trim();
                java.util.List<String> pg = rtNow.isEmpty()
                    ? java.util.Collections.emptyList() : splitPages(rtNow, REPLY_PAGE_CHARS);
                if (pg.size() > 1 && totalChars > 0) {
                  int pageNow = (int) Math.min(pg.size() - 1L, (long) consumedChars * pg.size() / totalChars);
                  if (pageNow != replyPage) {
                    replyPage = pageNow;
                    updateNotification("");
                  }
                }
              } catch (Throwable ignored) {}
            }
            File f = null;
            consumedChars += pieces.get(i).length();
            try {
              f = futures.get(i).get();
            } catch (Throwable e) {
              Throwable cause = e.getCause() == null ? e : e.getCause();
              lastCloudError = cause.getMessage() == null ? String.valueOf(cause) : cause.getMessage();
              Log.w(TAG, "cloud tts fetch failed", cause);
              failed = true;
              break;
            }
            if (f == null) { failed = true; break; }
            acquireTtsWake(pieces.get(i).length());
            playWavFile(f, pieces.get(i));
            try { f.delete(); } catch (Throwable ignored) {}
            played++;
            if (epoch != stopEpoch) { failed = true; break; }
          }
          if (!failed) lastCloudError = "";
          // 只有一段都没播出去时才退回系统引擎（避免重复念）
          if (failed && played == 0 && epoch == stopEpoch) speakSystem(text);
        } catch (Throwable e) {
          lastCloudError = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
          Log.w(TAG, "cloud tts failed", e);
          if (played == 0 && epoch == stopEpoch) speakSystem(text);
        } finally {
          fetcher.shutdownNow();
          capsuleTickerGen++;
          capsuleTicker = "";
          for (int k = 0; k < idx[0]; k++) {
            try { new File(getCacheDir(), "reply-tts-" + k + ".wav").delete(); } catch (Throwable ignored) {}
          }
          cloudBusy = false;
          if (replyVisible && !dictating && !finishing) updateNotification("");
        }
      }
    }, "voicekey-cloudtts");
    t.setDaemon(true);
    t.start();
  }

  /** 是否正在朗读（云端 WAV 播放中/有排队，或系统 TTS 在说话）。 */
  boolean isReadingAloud() {
    try {
      // 整段朗读期间（取下一句的间隙也算）都算“在读”，10 秒退场计时只在朗读真正结束后才开始
      if (cloudBusy) return true;
      if (currentPlayer != null) return true;
      synchronized (cloudLock) {
        if (!cloudQueue.isEmpty()) return true;
      }
      if (ttsReady && tts != null && tts.isSpeaking()) return true;
    } catch (Throwable ignored) {}
    return false;
  }

  /** 停止当前朗读（通知上的「停止朗读」按钮 / 熄屏单击音量键调用）。 */
  private void stopSpeaking() {
    Log.i(TAG, "stop speaking requested");
    stopEpoch++;
    synchronized (cloudLock) { cloudQueue.clear(); }
    synchronized (ttsPending) { ttsPending.clear(); }
    try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
    MediaPlayer mp = currentPlayer;
    currentPlayer = null;
    if (mp != null) {
      try { mp.stop(); } catch (Throwable ignored) {}
      try { mp.release(); } catch (Throwable ignored) {}
    }
    java.util.concurrent.CountDownLatch latch = currentLatch;
    currentLatch = null;
    if (latch != null) {
      try { latch.countDown(); } catch (Throwable ignored) {}
    }
    releaseTtsWake();
  }

  boolean isArmed() { return armed; }
  boolean isModelReady() { return modelReady; }
  String getTtsEngineUsed() { return ttsEngineUsed; }
  String getLastCloudError() { return lastCloudError; }

  /** 只下载一段 WAV（供预取线程用）。 */
  private File downloadCloud(String text, long epoch, String voice, int index) throws Exception {
    HttpURLConnection conn = null;
    File f = new File(getCacheDir(), "reply-tts-" + index + ".wav");
    try {
      conn = (HttpURLConnection) new URL(CLOUD_TTS_URL + "&voice=" + voice).openConnection();
      conn.setConnectTimeout(3000);
      conn.setReadTimeout(90000);
      conn.setRequestMethod("POST");
      conn.setDoOutput(true);
      conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
      conn.setRequestProperty("X-Voice-Token", TOKEN);
      byte[] data = text.getBytes(StandardCharsets.UTF_8);
      try (OutputStream os = conn.getOutputStream()) { os.write(data); }
      int code = conn.getResponseCode();
      if (code != 200) {
        StringBuilder err = new StringBuilder();
        try (InputStream es = conn.getErrorStream()) {
          if (es != null) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = es.read(buf)) > 0) err.append(new String(buf, 0, n, StandardCharsets.UTF_8));
          }
        } catch (Throwable ignored) {}
        throw new IOException("tts http=" + code + " " + err);
      }
      try (InputStream is = conn.getInputStream(); OutputStream os = new FileOutputStream(f)) {
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
      }
      if (f.length() < 2000) throw new IOException("tts audio too small: " + f.length());
      addBilledChars(text);
      if (epoch != stopEpoch) {
        try { f.delete(); } catch (Throwable ignored) {}
        return null;
      }
      return f;
    } catch (Exception e) {
      try { f.delete(); } catch (Throwable ignored) {}
      throw e;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  /** 朗读胶囊滚动字幕：按当前句的播放进度取 7 字窗口，从右往左滑。 */
  private void startCapsuleTicker(final String text) {
    final long gen = ++capsuleTickerGen;
    final String t = text == null ? "" : text.replaceAll("\\s+", "");
    if (t.isEmpty()) return;
    final long start = SystemClock.elapsedRealtime();
    Runnable r = new Runnable() {
      @Override public void run() {
        if (gen != capsuleTickerGen || !polling) return;
        MediaPlayer mp = currentPlayer;
        if (mp == null) return;
        long pos;
        try { pos = mp.getCurrentPosition(); } catch (Throwable e) { pos = SystemClock.elapsedRealtime() - start; }
        long dur = currentDurationMs > 0 ? currentDurationMs : Math.max(600L, (long) t.length() * 220L);
        double progress = Math.min(1.0, Math.max(0.0, (double) pos / (double) dur));
        String win;
        if (t.length() <= CAPSULE_WINDOW) {
          win = t;
        } else {
          // 当前朗读字固定在左端（窗口起点 = 当前字下标），后面的字向右依次露出
          int cur = Math.min(t.length() - 1, Math.max(0, (int) Math.floor(progress * t.length())));
          int start = Math.min(cur, t.length() - CAPSULE_WINDOW);
          win = t.substring(start, start + CAPSULE_WINDOW);
        }
        if (!win.equals(capsuleTicker)) {
          capsuleTicker = win;
          updateNotification("");
        }
        if (progress < 1.0 && gen == capsuleTickerGen) main.postDelayed(this, 200L);
      }
    };
    main.postDelayed(r, 150L);
  }

  private void playWavFile(File f, final String captionText) throws Exception {
    final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
    currentLatch = latch;
    main.post(() -> {
      MediaPlayer mp = null;
      try {
        mp = new MediaPlayer();
        final MediaPlayer player = mp;
        currentPlayer = player;
        mp.setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build());
        mp.setDataSource(f.getAbsolutePath());
        mp.setOnCompletionListener(m -> {
          if (currentPlayer == player) currentPlayer = null;
          try { m.release(); } catch (Throwable ignored) {}
          latch.countDown();
        });
        mp.setOnErrorListener((m, what, extra) -> {
          if (currentPlayer == player) currentPlayer = null;
          try { m.release(); } catch (Throwable ignored) {}
          latch.countDown();
          return true;
        });
        mp.prepare();
        try {
          float speed = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat("tts_speed", 1.1f);
          if (speed < 0.7f || speed > 1.5f) speed = 1.1f;
          speed = Math.round(speed * 10f) / 10f;
          mp.setPlaybackParams(new android.media.PlaybackParams().setSpeed(speed).setPitch(1.0f));
        } catch (Throwable ignored) {}
        currentDurationMs = mp.getDuration();
        mp.start();
        if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("auto_scroll_pages", true)) {
          startCapsuleTicker(captionText);
        }
      } catch (Throwable t) {
        if (currentPlayer == mp) currentPlayer = null;
        try { if (mp != null) mp.release(); } catch (Throwable ignored) {}
        latch.countDown();
      }
    });
    latch.await(180, java.util.concurrent.TimeUnit.SECONDS);
  }

  private void doSpeak(String text) {
    if (!ttsReady || tts == null) return;
    try {
      acquireTtsWake(text.length());
      int r = tts.speak(text, TextToSpeech.QUEUE_ADD, null, "reply-" + SystemClock.elapsedRealtime());
      Log.i(TAG, "tts speak chars=" + text.length() + " engine=" + ttsEngineUsed + " result=" + r);
    } catch (Throwable t) {
      Log.w(TAG, "tts speak failed", t);
    }
  }

  private void acquireTtsWake(int chars) {
    try {
      if (ttsWake == null) {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) return;
        ttsWake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voicekey:tts");
        ttsWake.setReferenceCounted(false);
      }
      if (!ttsWake.isHeld()) {
        long ms = Math.min(180000L, Math.max(10000L, chars * 350L + 5000L));
        ttsWake.acquire(ms);
      }
    } catch (Throwable ignored) {}
  }

  private void releaseTtsWake() {
    try {
      if (ttsWake != null && ttsWake.isHeld()) ttsWake.release();
    } catch (Throwable ignored) {}
  }

  /** 把回答文字整理成适合朗读的纯文本：跳过代码块、去 Markdown 符号、超长截断。 */
  /** 按句切分，边生成边播，首句更快出声。 */
  private static java.util.List<String> splitForTts(String text) {
    java.util.ArrayList<String> out = new java.util.ArrayList<>();
    StringBuilder cur = new StringBuilder();
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      cur.append(c);
      boolean end = c == '。' || c == '！' || c == '？' || c == '!' || c == '?'
          || c == '\n' || c == ';' || c == '；';
      if (end && cur.toString().trim().length() > 0) {
        out.add(cur.toString().trim());
        cur.setLength(0);
      } else if (cur.length() >= 80) {
        String piece = cur.toString().trim();
        if (!piece.isEmpty()) out.add(piece);
        cur.setLength(0);
      }
    }
    String tail = cur.toString().trim();
    if (!tail.isEmpty()) out.add(tail);
    return out;
  }

  /** DeepSeek 计费字符：汉字算 2，其余算 1。 */
  private static int billedChars(String s) {
    if (s == null) return 0;
    int n = 0;
    for (int i = 0; i < s.length(); ) {
      int cp = s.codePointAt(i);
      i += Character.charCount(cp);
      boolean han = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
      n += han ? 2 : 1;
    }
    return n;
  }

  private void addBilledChars(String text) {
    try {
      int add = billedChars(text);
      if (add <= 0) return;
      String today = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
      SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
      if (!today.equals(sp.getString(PREF_BILL_DATE, ""))) {
        sp.edit().putString(PREF_BILL_DATE, today).putInt(PREF_BILL_CHARS, add).apply();
      } else {
        sp.edit().putInt(PREF_BILL_CHARS, sp.getInt(PREF_BILL_CHARS, 0) + add).apply();
      }
    } catch (Throwable ignored) {}
  }

  private static String toSpeechText(String s, int maxChars) {
    if (s == null) return "";
    String t = s;
    try {
      t = t.replaceAll("(?s)```[\\s\\S]*?```", " ");
      t = t.replaceAll("!\\[([^\\]]*)\\]\\([^)]*\\)", " ");
      t = t.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
      t = t.replace("`", "");
      t = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
      t = t.replaceAll("(?m)^\\s{0,3}>\\s?", "");
      t = t.replaceAll("(?m)^\\s{0,3}[-*+]\\s+", "");
      t = t.replaceAll("[*_~|]", " ");
      t = t.replaceAll("\\s+", " ").trim();
    } catch (Throwable ignored) {}
    if (maxChars > 0 && t.length() > maxChars) {
      t = t.substring(0, maxChars) + "，后面的内容请看屏幕";
    }
    return t;
  }

  // ---------- 本机诊断口（127.0.0.1:38475/status?token=...） ----------
  private void startStatusServer() {
    Thread t = new Thread(() -> {
      try {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new java.net.InetSocketAddress("127.0.0.1", 38475));
        statusServer = ss;
        while (polling) {
          Socket s = null;
          try {
            s = ss.accept();
            s.setSoTimeout(1500);
            InputStream in = s.getInputStream();
            byte[] buf = new byte[1024];
            int n = in.read(buf);
            String req = n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "";
            String path = "";
            int sp = req.indexOf(' ');
            int sp2 = sp >= 0 ? req.indexOf(' ', sp + 1) : -1;
            if (sp >= 0 && sp2 > sp) path = req.substring(sp + 1, sp2);
            String body;
            if (path.startsWith("/status") && !TOKEN.isEmpty() && path.contains("token=" + TOKEN)) {
              body = "{\"ok\":true"
                  + ",\"armed\":" + armed
                  + ",\"ttsReady\":" + ttsReady
                  + ",\"ttsEngine\":\"" + esc(ttsEngineUsed) + "\""
                  + ",\"ttsMode\":\"deepseek\""
                  + ",\"lastCloudError\":\"" + esc(lastCloudError) + "\""
                  + ",\"cloudQueue\":" + cloudQueueSize()
                  + ",\"replyEpoch\":\"" + esc(replyEpoch) + "\""
                  + ",\"lastReplySeq\":" + lastReplySeq
                  + ",\"screenOn\":" + isScreenOn()
                  + ",\"dictating\":" + dictating
                  + ",\"modelReady\":" + modelReady
                  + ",\"workRunning\":" + workRunning
                  + ",\"replyVisible\":" + replyVisible
                  + "}";
            } else {
              body = "{\"ok\":false,\"error\":\"forbidden\"}";
            }
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "
                + out.length + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(head.getBytes(StandardCharsets.UTF_8));
            os.write(out);
            os.flush();
          } catch (Throwable ignored) {
          } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
          }
        }
      } catch (Throwable e) {
        Log.w(TAG, "status server failed", e);
      }
    }, "voicekey-status");
    t.setDaemon(true);
    t.start();
  }

  private int cloudQueueSize() {
    synchronized (cloudLock) { return cloudQueue.size(); }
  }

  private static String esc(String s) {
    if (s == null) return "";
    return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
  }

  // ---------- 音量键触发 ----------
  private void registerVolumeReceiver() {
    if (receiver != null) return;
    receiver = new BroadcastReceiver() {
      @Override
      public void onReceive(Context context, Intent intent) {
        if (intent == null || !VOLUME_CHANGED_ACTION.equals(intent.getAction())) return;
        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
        if (stream != AudioManager.STREAM_MUSIC) return;
        onVolumeSignal();
      }
    };
    IntentFilter filter = new IntentFilter(VOLUME_CHANGED_ACTION);
    try {
      if (Build.VERSION.SDK_INT >= 33) {
        registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
      } else {
        registerReceiver(receiver, filter);
      }
    } catch (Throwable t) {
      Log.w(TAG, "registerReceiver failed", t);
    }
  }

  /** 备用触发通道：系统媒体音量设置变化（广播被拦时兜底）。 */
  private void registerVolumeObserver() {
    if (volumeObserver != null) return;
    try {
      volumeObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { onVolumeSignal(); }
        @Override public void onChange(boolean selfChange, Uri uri) {
          String p = uri == null ? "" : uri.getPath();
          if (p != null && p.contains("volume_music")) onVolumeSignal();
        }
      };
      getContentResolver().registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver);
    } catch (Throwable t) {
      Log.w(TAG, "register volume observer failed", t);
    }
  }

  /** 无障碍按键过滤器在线时以它为准，避免同一次按键被重复计数。 */
  private void onVolumeSignal() {
    if (KeyFilterService.connected) return;
    long now = SystemClock.elapsedRealtime();
    if (now - lastVolumeSignalAt < 120L) return;
    lastVolumeSignalAt = now;
    onVolumeKey();
  }

  /** 无障碍按键过滤器送来的原始音量键（每按一下一个事件，不管音量变没变）。 */
  void onHardwareKey(int keyCode) {
    long now = SystemClock.elapsedRealtime();
    Log.d(TAG, "hw key " + keyCode + " armed=" + armed + " dictating=" + dictating + " ready=" + modelReady);
    if (!armed) return;
    if (dictating) {
      lastKeyAt = 0L;
      buzz(30);
      finishDictation();
      return;
    }
    if (isReadingAloud()) {
      // 单击音量键：停止当前朗读；同时保留双击计数（双击可接着开新的一轮说话）
      buzz(30);
      stopSpeaking();
      lastKeyAt = now;
      return;
    }
    if (lastKeyAt != 0L && now - lastKeyAt <= DOUBLE_CLICK_MS) {
      lastKeyAt = 0L;
      Log.i(TAG, "double hw key -> start dictation");
      buzz(60);
      startDictation();
    } else {
      lastKeyAt = now;
    }
  }

  private void onVolumeKey() {
    long now = SystemClock.elapsedRealtime();
    Log.d(TAG, "volume key signal armed=" + armed + " dictating=" + dictating);
    if (!armed) return;
    if (dictating) {
      lastVolumeAt = 0L;
      buzz(30);
      finishDictation();
      return;
    }
    if (isReadingAloud()) {
      buzz(30);
      stopSpeaking();
      lastVolumeAt = now;
      return;
    }
    if (lastVolumeAt != 0L && now - lastVolumeAt <= DOUBLE_CLICK_MS) {
      lastVolumeAt = 0L;
      Log.i(TAG, "double volume key -> start dictation");
      buzz(60);
      startDictation();
    } else {
      lastVolumeAt = now;
    }
  }

  private void buzz(long ms) {
    try {
      Vibrator v;
      if (Build.VERSION.SDK_INT >= 31) {
        VibratorManager vm = (VibratorManager) getSystemService(VIBRATOR_MANAGER_SERVICE);
        v = vm == null ? null : vm.getDefaultVibrator();
      } else {
        v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
      }
      if (v == null || !v.hasVibrator()) return;
      int pct = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("vib_strength", 60);
      if (pct <= 0) return;
      int amp = Math.max(1, Math.min(255, pct * 255 / 100));
      v.vibrate(VibrationEffect.createOneShot(ms, amp));
    } catch (Throwable ignored) {}
  }

  // ---------- 本地听写（SenseVoice） ----------
  /** 当前正在说的那一段（还没断句提交）的音频缓冲，供"边听边识别"读快照。 */
  private static final class Seg {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream(64000);
    synchronized void reset() { out.reset(); }
    synchronized void resetWith(java.util.Collection<byte[]> pre) {
      out.reset();
      for (byte[] p : pre) out.write(p, 0, p.length);
    }
    synchronized void append(byte[] d) { out.write(d, 0, d.length); }
    synchronized byte[] snapshot() { return out.toByteArray(); }
    synchronized int size() { return out.size(); }
  }

  private void startDictation() {
    if (dictating) return;
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "RECORD_AUDIO not granted");
      updateNotification("缺少麦克风权限");
      return;
    }
    if (!modelReady || recognizer == null) {
      updateNotification("离线模型还在加载，请稍等…");
      return;
    }
    session++;
    final int mySession = session;
    dictating = true;
    finishing = false;
    livePartial = "";
    replyText = "";
    waitingReply = false;
    replyPage = 0;
    replyVisible = false;
    replyHoldGen++;
    replyHoldAt = 0L;
    synchronized (transcript) { transcript.setLength(0); segments.clear(); }
    Log.i(TAG, "start dictation");
    updateNotification("正在听…（再按一次音量键结束）");
    final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    final Object lock = new Object();
    final boolean[] done = { false };
    final Seg segState = new Seg();
    new Thread(() -> recordLoop(mySession, queue, lock, done, segState), "voicekey-rec").start();
    new Thread(() -> recognizeLoop(mySession, queue, lock, done), "voicekey-recog").start();
    resetOnlineStream = false;
  }

  /** 每 ~600ms 对"正在说的这一段"做一次整段识别，只为实时显示（不提交）。 */
  private void partialLoop(int mySession, Seg segState) {
    try {
      while (dictating && mySession == session) {
        Thread.sleep(600);
        if (!dictating || mySession != session) break;
        byte[] snap = segState.snapshot();
        if (snap.length < 3200 * 3) continue; // 至少 0.3s
        if (snap.length > SAMPLE_RATE * 2 * 6) {
          byte[] cut = new byte[SAMPLE_RATE * 2 * 6];
          System.arraycopy(snap, 0, cut, 0, cut.length);
          snap = cut;
        }
        try {
          String text = recognizeSegment(snap);
          if (text != null && !text.trim().isEmpty()) {
            livePartial = text.trim();
            updateNotification("听到：" + shorten(transcriptSnapshot() + livePartial) + "（再按一次结束）");
          }
        } catch (Throwable t) {
          Log.w(TAG, "partial recognition failed", t);
        }
      }
    } catch (InterruptedException ignored) {
    }
  }

  private static void enqueue(ArrayDeque<byte[]> queue, Object lock, byte[] data) {
    synchronized (lock) {
      queue.addLast(data);
      lock.notifyAll();
    }
  }

  private void recordLoop(int mySession, ArrayDeque<byte[]> queue, Object lock, boolean[] done, Seg segState) {
    AudioRecord rec = null;
    String error = "";
    try {
      int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
      int bufSize = Math.max(minBuf, SAMPLE_RATE / 5);
      rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
      if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("AudioRecord init failed");
      rec.startRecording();
      OnlineStream ostream = null;
      if (onlineRecognizer != null) {
        try { ostream = onlineRecognizer.createStream(""); } catch (Throwable t2) { Log.w(TAG, "create online stream failed", t2); }
      }
      long lastLiveNotify = 0L;
      byte[] buf = new byte[3200]; // 0.1s PCM16
      Seg seg = segState;
      ArrayDeque<byte[]> pre = new ArrayDeque<>(); // 最多 600ms 的前导
      boolean inSpeech = false;
      long lastVoiceAt = 0L;
      double noiseFloor = 30.0;
      while (dictating && mySession == session) {
        int n = rec.read(buf, 0, buf.length);
        if (n <= 0) continue;
        double rms = applyGain(buf, n);
        long now = SystemClock.elapsedRealtime();
        double threshold = Math.max(300.0, noiseFloor * 3.0);
        boolean voiced = rms > threshold;
        if (!voiced) noiseFloor = noiseFloor * 0.98 + Math.min(rms, 2000.0) * 0.02;
        if (voiced) {
          if (!inSpeech) {
            inSpeech = true;
            seg.resetWith(pre);
            pre.clear();
          }
          lastVoiceAt = now;
        }
        byte[] copy = new byte[n];
        System.arraycopy(buf, 0, copy, 0, n);
        // 流式模型：每个 0.1s 音频块实时出中间结果（只用于实时字幕，不用于最终文本）
        if (ostream != null) {
          try {
            if (resetOnlineStream) {
              resetOnlineStream = false;
              onlineRecognizer.reset(ostream);
              livePartial = "";
            }
            float[] fs = new float[n / 2];
            for (int i = 0; i < fs.length; i++) {
              fs[i] = ((short) ((copy[i * 2] & 0xFF) | (copy[i * 2 + 1] << 8))) / 32768.0f;
            }
            ostream.acceptWaveform(fs, SAMPLE_RATE);
            while (onlineRecognizer.isReady(ostream)) onlineRecognizer.decode(ostream);
            String live = joinChinese(onlineRecognizer.getResult(ostream).getText());
            if (!live.isEmpty()) livePartial = live;
            long tn = SystemClock.elapsedRealtime();
            if (tn - lastLiveNotify > 150) {
              lastLiveNotify = tn;
              updateNotification("听到：" + shorten(transcriptSnapshot() + livePartial) + "（再按一次结束）");
            }
            if (onlineRecognizer.isEndpoint(ostream)) {
              onlineRecognizer.reset(ostream);
              livePartial = "";
            }
          } catch (Throwable t2) {
            Log.w(TAG, "online stream failed", t2);
          }
        }
        if (inSpeech) {
          seg.append(copy);
          boolean tooLong = seg.size() >= SAMPLE_RATE * 2 * 18; // 18s
          if (now - lastVoiceAt > 800 || tooLong) {
            enqueue(queue, lock, seg.snapshot());
            seg.reset();
            inSpeech = false;
          }
        } else {
          pre.addLast(copy);
          if (pre.size() > 6) pre.removeFirst();
        }
      }
      if (inSpeech && seg.size() > 0) enqueue(queue, lock, seg.snapshot());
      Log.i(TAG, "record loop ended");
    } catch (Throwable t) {
      Log.w(TAG, "record loop failed", t);
      error = t.getMessage() == null ? t.toString() : t.getMessage();
    } finally {
      try { if (rec != null) rec.stop(); } catch (Throwable ignored) {}
      try { if (rec != null) rec.release(); } catch (Throwable ignored) {}
      synchronized (lock) {
        done[0] = true;
        lock.notifyAll();
      }
    }
    if (!error.isEmpty()) {
      final String err = error;
      Log.w(TAG, "record error: " + err);
    }
  }

  private void recognizeLoop(int mySession, ArrayDeque<byte[]> queue, Object lock, boolean[] done) {
    String error = "";
    try {
      while (true) {
        byte[] seg;
        synchronized (lock) {
          while (queue.isEmpty() && !done[0]) lock.wait(500);
          if (queue.isEmpty() && done[0]) break;
          seg = queue.pollFirst();
        }
        if (seg == null || seg.length < 2) continue;
        try {
          String text = recognizeSegment(seg);
          if (text != null && !text.trim().isEmpty()) {
            appendSegment(text);
            livePartial = "";
            resetOnlineStream = true;
            Log.i(TAG, "segment: " + text);
            updateNotification("听到：" + shorten(transcriptSnapshot()) + "（再按一次结束）");
          }
        } catch (Throwable t) {
          Log.w(TAG, "recognize failed", t);
          error = t.getMessage() == null ? t.toString() : t.getMessage();
        }
      }
    } catch (Throwable t) {
      error = t.getMessage() == null ? t.toString() : t.getMessage();
    }
    final String err = error;
    main.post(() -> onRecordFinished(mySession, err));
  }

  private String recognizeSegment(byte[] pcm) {
    int count = pcm.length / 2;
    float[] samples = new float[count];
    for (int i = 0; i < count; i++) {
      int lo = pcm[i * 2] & 0xFF;
      int hi = pcm[i * 2 + 1];
      samples[i] = ((short) ((hi << 8) | lo)) / 32768.0f;
    }
    synchronized (engineLock) {
      OfflineStream stream = recognizer.createStream();
      try {
        stream.acceptWaveform(samples, SAMPLE_RATE);
        recognizer.decode(stream);
        OfflineRecognizerResult result = recognizer.getResult(stream);
        if (result == null) return "";
        return joinChinese(result.getText());
      } finally {
        try { stream.release(); } catch (Throwable ignored) {}
      }
    }
  }

  private void finishDictation() {
    if (!dictating) return;
    dictating = false;
    finishing = true;
    final int mySession = session;
    updateNotification("正在结束…");
    main.postDelayed(() -> {
      if (finishing && mySession == session) onRecordFinished(mySession, "结束超时");
    }, 12000);
  }

  private void onRecordFinished(int mySession, String error) {
    if (mySession != session) return;
    session++;
    finishing = false;
    dictating = false;
    livePartial = "";
    String text;
    synchronized (transcript) {
      text = transcript.toString().trim();
      transcript.setLength(0);
      segments.clear();
    }
    Log.i(TAG, "finalize dictation chars=" + text.length() + (error.isEmpty() ? "" : " err=" + error));
    if (text.isEmpty()) {
      buzz(120);
      updateNotification(error.isEmpty() ? "没听清，双击音量键重试" : "录音出错：" + error);
    } else {
      buzz(60);
      deliver(text);
      beginWaiting();
    }
  }

  /** 已发送、等待模型输出：保持超级岛并显示思考鲸鱼尾巴（迟一拍重发，避开通知限流）。 */
  private void beginWaiting() {
    final long gen = ++waitGen;
    waitingReply = true;
    waitingSince = SystemClock.elapsedRealtime();
    main.postDelayed(() -> { if (waitingReply && gen == waitGen) updateNotification(""); }, 0L);
    main.postDelayed(() -> { if (waitingReply && gen == waitGen) updateNotification(""); }, 500L);
    main.postDelayed(() -> { if (waitingReply && gen == waitGen) updateNotification(""); }, 1500L);
    main.postDelayed(() -> {
      if (waitingReply && gen == waitGen && SystemClock.elapsedRealtime() - waitingSince >= 180000L) {
        waitingReply = false;
        updateNotification("");
      }
    }, 180000L);
    Runnable heartbeat = new Runnable() {
      @Override public void run() {
        if (!waitingReply || !polling || gen != waitGen) return;
        updateNotification("");
        main.postDelayed(this, 5000L);
      }
    };
    main.postDelayed(heartbeat, 5000L);
  }

  /** Vosk/SenseVoice 中文输出可能是「词 词」空格分隔：去掉汉字之间的空格（保留标点）。 */
  private static String joinChinese(String s) {
    if (s == null || s.isEmpty()) return "";
    StringBuilder sb = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == ' ' || c == '\u3000') {
        char prev = sb.length() > 0 ? sb.charAt(sb.length() - 1) : 0;
        char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
        if (isCjk(prev) && isCjk(next)) continue;
      }
      sb.append(c);
    }
    return sb.toString().trim();
  }

  private static boolean isCjk(char c) {
    return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF);
  }

  /**
   * 自适应增益（AGC）：每 100ms 估一次 RMS，把小声放大到接近正常说话的电平；
   * 纯静音不放大底噪；用 tanh 软限幅避免削波失真。返回放大后的 RMS。
   */
  private static double applyGain(byte[] buf, int n) {
    int count = n / 2;
    if (count == 0) return 0;
    double sum = 0;
    for (int i = 0; i + 1 < n; i += 2) {
      int s = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
      sum += (double) s * s;
    }
    double rms = Math.sqrt(sum / count);
    if (rms < 150) return rms;
    double gain = 2500.0 / rms;
    if (gain <= 1.0) return rms;
    if (gain > 6.0) gain = 6.0;
    double sum2 = 0;
    for (int i = 0; i + 1 < n; i += 2) {
      int s = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
      double amplified = (s * gain) / 32768.0;
      int v = (int) (Math.tanh(amplified) * 32767.0);
      buf[i] = (byte) (v & 0xFF);
      buf[i + 1] = (byte) ((v >> 8) & 0xFF);
      sum2 += (double) v * v;
    }
    return Math.sqrt(sum2 / count);
  }

  private void appendSegment(String text) {
    if (text == null) return;
    String t = text.trim();
    if (t.isEmpty()) return;
    synchronized (transcript) {
      if (transcript.length() > 0) {
        char last = transcript.charAt(transcript.length() - 1);
        boolean cjk = isCjk(last);
        if (!cjk) transcript.append(' ');
      }
      transcript.append(t);
      segments.add(t);
    }
  }

  /** 听写中：删掉最后识别并定稿的一段（录音继续）。 */
  private void deleteLastSegment() {
    boolean changed = false;
    synchronized (transcript) {
      if (!segments.isEmpty()) {
        segments.remove(segments.size() - 1);
        rebuildTranscriptLocked();
        changed = true;
      }
    }
    if (!changed) {
      String lp = livePartial;
      if (lp != null && !lp.isEmpty()) {
        livePartial = "";
        changed = true;
      }
    }
    if (changed) {
      buzz(20);
      if (!finishing) {
        String base = transcriptSnapshot();
        String lp = livePartial == null ? "" : livePartial;
        updateNotification(base + lp);
      }
      Log.i(TAG, "delete last segment, left=" + transcriptSnapshot().length() + " chars");
    }
  }

  private void rebuildTranscriptLocked() {
    transcript.setLength(0);
    for (String s : segments) {
      if (transcript.length() > 0) {
        char last = transcript.charAt(transcript.length() - 1);
        if (!isCjk(last)) transcript.append(' ');
      }
      transcript.append(s);
    }
  }

  private String transcriptSnapshot() {
    synchronized (transcript) { return transcript.toString(); }
  }

  private static String shorten(String text) {
    return text.length() <= 24 ? text : "…" + text.substring(text.length() - 24);
  }

  /** 整段识别文本 POST 给 DSH Hub。 */
  private void deliver(final String text) {
    new Thread(() -> {
      HttpURLConnection conn = null;
      try {
        URL url = new URL(VOICE_URL);
        conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        conn.setRequestProperty("X-Voice-Token", TOKEN);
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) { os.write(data); }
        int code = conn.getResponseCode();
        Log.i(TAG, "deliver http=" + code);
      } catch (Throwable t) {
        Log.w(TAG, "deliver failed", t);
      } finally {
        if (conn != null) conn.disconnect();
      }
    }, "voicekey-deliver").start();
  }
}
