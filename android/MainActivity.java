package com.dsharnessmobile.voicekey;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.service.quicksettings.TileService;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 伴侣 App 入口：一屏展示总开关、运行状态、今日花费、朗读设置、权限入口。 */
public class MainActivity extends Activity {
  private static final String PREFS = "voicekey";
  private static final String KEY_ENABLED = "enabled";
  private static final String KEY_VOICE = "tts_voice";
  private static final String KEY_MAX_CHARS = "tts_max_chars";
  private static final String KEY_BILL_DATE = "tts_bill_date";
  private static final String KEY_BILL_CHARS = "tts_bill_chars";
  private static final double PRICE_PER_10K = 1.5; // 限时五折价：元 / 万计费字符

  private TextView status;
  private TextView runtimeStatus;
  private TextView billStatus;
  private TextView a11yStatus;
  private Switch master;
  private boolean suppress;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable ticker = new Runnable() {
    @Override public void run() {
      refreshDynamic();
      ui.postDelayed(this, 1000);
    }
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    String themePref = getSharedPreferences("voicekey", MODE_PRIVATE).getString("ui_theme", "system");
    boolean dark;
    if ("dark".equals(themePref)) dark = true;
    else if ("light".equals(themePref)) dark = false;
    else dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
    super.onCreate(savedInstanceState);
    ScrollView scroll = new ScrollView(this);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(dp(20), dp(36), dp(20), dp(28));
    scroll.addView(root);

    TextView title = new TextView(this);
    title.setText("Language Channel");
    title.setTextSize(26);
    root.addView(title);
    TextView sub = body("双击音量键说话，再按一次结束 · 单击停止朗读", 13);
    sub.setPadding(0, dp(4), 0, dp(8));
    root.addView(sub);

    // —— 总开关（最上层） ——
    section(root, "总开关");
    master = new Switch(this);
    master.setText("总开关");
    master.setTextSize(17);
    master.setPadding(dp(8), dp(8), dp(8), dp(8));
    master.setOnCheckedChangeListener((buttonView, checked) -> {
      if (suppress) return;
      if (checked) {
        requestOrStart();
      } else {
        setEnabledPref(false);
        try { stopService(new Intent(this, VoiceKeyService.class)); } catch (Throwable ignored) {}
        status.setText("总开关：已关闭（音量键不再触发）");
        toast("已关闭");
      }
    });
    root.addView(master);
    status = body("", 14);
    root.addView(status);

    // —— 运行状态 ——
    section(root, "运行状态");
    runtimeStatus = body("", 14);
    root.addView(runtimeStatus);
    billStatus = body("", 14);
    root.addView(billStatus);
    a11yStatus = body("", 14);
    root.addView(a11yStatus);
    Button a11yButton = new Button(this);
    a11yButton.setText("去开启「Language Channel」无障碍");
    a11yButton.setOnClickListener(v -> {
      try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
      catch (Throwable t) { status.setText("打开无障碍设置失败：" + t); }
    });
    root.addView(a11yButton);

    // —— 朗读 ——
    section(root, "朗读");
    root.addView(label("音色"));
    RadioGroup voiceGroup = new RadioGroup(this);
    voiceGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(voiceGroup, "stella", "女声 · 海星");
    addChoice(voiceGroup, "tide", "男声 · 暗潮");
    root.addView(voiceGroup);
    checkTag(voiceGroup, prefs().getString(KEY_VOICE, "stella"));
    voiceGroup.setOnCheckedChangeListener((group, checkedId) -> {
      View v = findViewById(checkedId);
      if (v != null && v.getTag() instanceof String) {
        prefs().edit().putString(KEY_VOICE, (String) v.getTag()).apply();
      }
    });

    root.addView(label("朗读长度上限"));
    RadioGroup lengthGroup = new RadioGroup(this);
    lengthGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(lengthGroup, "200", "200 字");
    addChoice(lengthGroup, "400", "400 字");
    addChoice(lengthGroup, "600", "600 字");
    root.addView(lengthGroup);
    checkTag(lengthGroup, String.valueOf(prefs().getInt(KEY_MAX_CHARS, 600)));
    lengthGroup.setOnCheckedChangeListener((group, checkedId) -> {
      View v = findViewById(checkedId);
      if (v != null && v.getTag() instanceof String) {
        try {
          prefs().edit().putInt(KEY_MAX_CHARS, Integer.parseInt((String) v.getTag())).apply();
        } catch (Throwable ignored) {}
      }
    });

    root.addView(label("语速（0.7× – 1.5×，步进 0.1）"));
    final TextView speedValue = body("", 13);
    final SeekBar speedBar = new SeekBar(this);
    speedBar.setMax(8);
    int speedIdx = Math.round((prefs().getFloat("tts_speed", 1.1f) - 0.7f) / 0.1f);
    speedBar.setProgress(Math.max(0, Math.min(8, speedIdx)));
    speedValue.setText(String.format(Locale.US, "当前：%.1f×", 0.7f + speedBar.getProgress() * 0.1f));
    speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onStartTrackingTouch(SeekBar seekBar) {}
      @Override public void onStopTrackingTouch(SeekBar seekBar) {}
      @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
        float value = Math.round((0.7f + progress * 0.1f) * 10f) / 10f;
        speedValue.setText(String.format(Locale.US, "当前：%.1f×", value));
        prefs().edit().putFloat("tts_speed", value).apply();
      }
    });
    root.addView(speedValue);
    root.addView(speedBar);

    Button replayButton = new Button(this);
    replayButton.setText("重读上一条");
    replayButton.setOnClickListener(v -> {
      try {
        startService(new Intent(this, VoiceKeyService.class)
            .setAction("com.dsharnessmobile.voicekey.action.REPLAY"));
        toast("重读中…");
      } catch (Throwable t) {
        toast("重读失败：" + t);
      }
    });
    root.addView(replayButton);

    Button testSpeakButton = new Button(this);
    testSpeakButton.setText("试听");
    testSpeakButton.setOnClickListener(v -> {
      if (!isEnabledPref()) {
        toast("请先打开总开关再试听");
        return;
      }
      try {
        startService(new Intent(this, VoiceKeyService.class)
            .setAction("com.dsharnessmobile.voicekey.action.TEST_SPEAK"));
        toast("试听中…");
      } catch (Throwable t) {
        toast("试听失败：" + t);
      }
    });
    root.addView(testSpeakButton);

    // —— 提醒 ——
    section(root, "提醒");
    Switch notifySwitch = new Switch(this);
    notifySwitch.setText("会话完成时发通知（手环震动靠它）");
    notifySwitch.setTextSize(15);
    notifySwitch.setPadding(dp(4), dp(6), dp(4), dp(6));
    notifySwitch.setChecked(prefs().getBoolean("work_done_notify", true));
    notifySwitch.setOnCheckedChangeListener((buttonView, checked) ->
        prefs().edit().putBoolean("work_done_notify", checked).apply());
    root.addView(notifySwitch);

    root.addView(label("震动强度（0–100%）"));
    final TextView vibValue = body("", 13);
    final SeekBar vibBar = new SeekBar(this);
    vibBar.setMax(100);
    vibBar.setProgress(Math.max(0, Math.min(100, prefs().getInt("vib_strength", 60))));
    vibValue.setText("当前：" + vibBar.getProgress() + "%");
    vibBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onStartTrackingTouch(SeekBar seekBar) {}
      @Override public void onStopTrackingTouch(SeekBar seekBar) {
        previewBuzz(seekBar.getProgress());
      }
      @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
        vibValue.setText("当前：" + progress + "%");
        prefs().edit().putInt("vib_strength", progress).apply();
      }
    });
    root.addView(vibValue);
    root.addView(vibBar);

    Button testVibButton = new Button(this);
    testVibButton.setText("测试震动");
    testVibButton.setOnClickListener(v -> previewBuzz(prefs().getInt("vib_strength", 60)));
    root.addView(testVibButton);

    Button testNotifyButton = new Button(this);
    testNotifyButton.setText("测试通知（手环震动）");
    testNotifyButton.setOnClickListener(v -> {
      if (!prefs().getBoolean("work_done_notify", true)) {
        toast("会话完成通知已关闭，请先打开开关");
        return;
      }
      VoiceKeyService.postTestDoneNotification(this);
      toast("已发送测试通知");
    });
    root.addView(testNotifyButton);

    // —— 外观 ——
    section(root, "外观");
    RadioGroup themeGroup = new RadioGroup(this);
    themeGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(themeGroup, "system", "跟随系统");
    addChoice(themeGroup, "light", "浅色");
    addChoice(themeGroup, "dark", "深色");
    root.addView(themeGroup);
    checkTag(themeGroup, prefs().getString("ui_theme", "system"));
    themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
      View v = findViewById(checkedId);
      if (v != null && v.getTag() instanceof String) {
        String value = (String) v.getTag();
        if (!value.equals(prefs().getString("ui_theme", "system"))) {
          prefs().edit().putString("ui_theme", value).apply();
          recreate();
        }
      }
    });

    // —— 说明 ——
    section(root, "说明");
    root.addView(body(
        "· 总开关控制本应用是否监听音量键\n"
        + "· 还需在 DSH 侧栏点一下「音量键」开关（armed）才会触发\n"
        + "· 朗读走 DeepSeek 在线 TTS（按字符计费），失败自动回退本地引擎\n"
        + "· 无障碍服务负责拿原始音量键事件，第一次要手动开一次", 12));

    setContentView(scroll);

    suppress = true;
    master.setChecked(isEnabledPref());
    suppress = false;
    if (isEnabledPref()
        && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      startVoiceService();
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    refreshDynamic();
    ui.removeCallbacks(ticker);
    ui.post(ticker);
  }

  @Override
  protected void onPause() {
    super.onPause();
    ui.removeCallbacks(ticker);
  }

  private void refreshDynamic() {
    boolean enabled = isEnabledPref();
    if (suppress) return;
    if (master.isChecked() != enabled) {
      suppress = true;
      master.setChecked(enabled);
      suppress = false;
    }
    status.setText(enabled ? "总开关：已开启" : "总开关：已关闭（音量键不再触发）");
    refreshA11yStatus();

    SharedPreferences sp = prefs();
    String voice = sp.getString(KEY_VOICE, "stella");
    VoiceKeyService svc = VoiceKeyService.instance;
    StringBuilder sb = new StringBuilder();
    if (!enabled || svc == null) {
      sb.append("服务：未运行");
    } else {
      sb.append("语音模型：").append(svc.isModelReady() ? "就绪" : "加载中…");
      sb.append("　·　DSH 开关（armed）：").append(svc.isArmed() ? "开" : "关");
      sb.append('\n');
      String err = svc.getLastCloudError();
      if (svc.isReadingAloud()) {
        sb.append("正在朗读（").append(voice).append("）");
      } else {
        sb.append("在线朗读：DeepSeek · ").append(voice);
      }
      if (err != null && !err.isEmpty()) {
        sb.append('\n').append("上次在线朗读失败：").append(err);
      }
    }
    runtimeStatus.setText(sb.toString());

    int chars = todayChars(sp);
    double cost = chars * PRICE_PER_10K / 10000.0;
    billStatus.setText("今日朗读：" + chars + " 计费字符 ≈ ¥"
        + String.format(Locale.US, "%.3f", cost) + "（限时五折价）");
  }

  private int todayChars(SharedPreferences sp) {
    String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    if (!today.equals(sp.getString(KEY_BILL_DATE, ""))) return 0;
    return sp.getInt(KEY_BILL_CHARS, 0);
  }

  private void section(LinearLayout root, String title) {
    TextView tv = new TextView(this);
    tv.setText(title);
    tv.setTextSize(16);
    tv.setTypeface(null, android.graphics.Typeface.BOLD);
    tv.setPadding(0, dp(18), 0, dp(4));
    root.addView(tv);
  }

  private TextView body(String text, float size) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(size);
    tv.setLineSpacing(dp(2), 1f);
    return tv;
  }

  private TextView label(String text) {
    TextView tv = body(text, 13);
    tv.setPadding(0, dp(8), 0, dp(2));
    return tv;
  }

  private void addChoice(RadioGroup group, String tag, String text) {
    RadioButton rb = new RadioButton(this);
    rb.setId(View.generateViewId());
    rb.setTag(tag);
    rb.setText(text);
    group.addView(rb);
  }

  private void checkTag(RadioGroup group, String tag) {
    for (int i = 0; i < group.getChildCount(); i++) {
      View c = group.getChildAt(i);
      if (c instanceof RadioButton && tag.equals(String.valueOf(c.getTag()))) {
        ((RadioButton) c).setChecked(true);
      }
    }
  }

  private int dp(int v) {
    return (int) (v * getResources().getDisplayMetrics().density);
  }

  private SharedPreferences prefs() {
    return getSharedPreferences(PREFS, MODE_PRIVATE);
  }

  private boolean isEnabledPref() {
    return prefs().getBoolean(KEY_ENABLED, false);
  }

  private void setEnabledPref(boolean enabled) {
    prefs().edit().putBoolean(KEY_ENABLED, enabled).apply();
    try {
      TileService.requestListeningState(this, new ComponentName(this, ChannelTileService.class));
    } catch (Throwable ignored) {}
  }

  private void requestOrStart() {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1001);
      status.setText("请允许麦克风权限");
      return;
    }
    setEnabledPref(true);
    startVoiceService();
    toast("已开启");
  }

  private void startVoiceService() {
    try {
      startForegroundService(new Intent(this, VoiceKeyService.class));
      status.setText("总开关：已开启");
    } catch (Throwable t) {
      status.setText("启动失败：" + t);
      toast("启动失败：" + t);
    }
  }

  private void previewBuzz(int percent) {
    try {
      if (percent <= 0) return;
      int amp = Math.max(1, Math.min(255, percent * 255 / 100));
      Vibrator v;
      if (Build.VERSION.SDK_INT >= 31) {
        VibratorManager vm = (VibratorManager) getSystemService(VIBRATOR_MANAGER_SERVICE);
        v = vm == null ? null : vm.getDefaultVibrator();
      } else {
        v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
      }
      if (v == null || !v.hasVibrator()) return;
      v.vibrate(VibrationEffect.createOneShot(60, amp));
    } catch (Throwable ignored) {}
  }

  private void toast(String text) {
    Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
  }

  private void refreshA11yStatus() {
    boolean enabled = false;
    try {
      String services = Settings.Secure.getString(getContentResolver(),
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      if (!TextUtils.isEmpty(services)) {
        String component = getPackageName() + "/" + KeyFilterService.class.getName();
        String shortComponent = getPackageName() + "/." + KeyFilterService.class.getSimpleName();
        enabled = services.contains(component) || services.contains(shortComponent);
      }
    } catch (Throwable ignored) {}
    if (a11yStatus != null) {
      a11yStatus.setText(enabled
          ? "无障碍按键过滤：已开启 ✅"
          : "无障碍按键过滤：未开启（点下方按钮去 无障碍 → Language Channel 打开）");
    }
  }

  @Override
  public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (requestCode == 1001) {
      if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
        setEnabledPref(true);
        startVoiceService();
        toast("已开启");
      } else {
        suppress = true;
        master.setChecked(false);
        suppress = false;
        setEnabledPref(false);
        status.setText("未授权麦克风，无法使用");
      }
    }
  }
}
