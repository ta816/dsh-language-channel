package com.dsharnessmobile.voicekey;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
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

/** 伴侣 App 入口：卡片式分区展示总开关、运行状态、今日花费、朗读设置、提醒与外观。 */
public class MainActivity extends Activity {
  private static final String PREFS = "voicekey";
  private static final String KEY_ENABLED = "enabled";
  private static final String KEY_VOICE = "tts_voice";
  private static final String KEY_MAX_CHARS = "tts_max_chars";
  private static final String KEY_BILL_DATE = "tts_bill_date";
  private static final String KEY_BILL_CHARS = "tts_bill_chars";
  private static final double PRICE_PER_10K = 1.5; // 限时五折价：元 / 万计费字符
  private static final String EXTRA_REVEAL = "theme_reveal";
  private static final long REVEAL_MS = 480L;

  private TextView status;
  private TextView runtimeStatus;
  private TextView billStatus;
  private TextView a11yStatus;
  private Switch master;
  private boolean suppress;

  private FrameLayout frameRoot;
  private LinearLayout contentRoot;
  private boolean darkTheme;
  private boolean themeAnimating;
  private int bgColor;
  private int cardColor;
  private int strokeColor;
  private int textColor;
  private int dimColor;
  private int accentColor;
  private ScrollView scrollView;

  // 主题切换时跨 recreate 传递：旧界面截图、扩散起点、旧滚动位置
  private static Bitmap pendingRevealBitmap;
  private static float pendingRevealCx;
  private static float pendingRevealCy;
  private static int pendingRevealWidth;
  private static int pendingRevealHeight;
  private static int pendingScrollY;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable ticker = new Runnable() {
    @Override public void run() {
      refreshDynamic();
      ui.postDelayed(this, 1000);
    }
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    String savedTheme = getSharedPreferences(PREFS, MODE_PRIVATE).getString("ui_theme", "system");
    darkTheme = resolveDark(savedTheme);
    setTheme(darkTheme ? R.style.AppTheme_Dark : R.style.AppTheme_Light);
    super.onCreate(savedInstanceState);
    loadPalette();
    boolean fromReveal = getIntent().getBooleanExtra(EXTRA_REVEAL, false);
    if (fromReveal) getIntent().removeExtra(EXTRA_REVEAL);
    getWindow().setBackgroundDrawable(new ColorDrawable(bgColor));

    frameRoot = new FrameLayout(this);
    frameRoot.setBackgroundColor(bgColor);
    ScrollView scroll = new ScrollView(this);
    scrollView = scroll;
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    contentRoot = new LinearLayout(this);
    contentRoot.setOrientation(LinearLayout.VERTICAL);
    contentRoot.setPadding(dp(20), dp(28), dp(20), dp(32));
    scroll.addView(contentRoot);
    frameRoot.addView(scroll, new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

    // —— 页头 ——
    TextView title = text("Language Channel", 27, textColor, true);
    title.setLetterSpacing(-0.01f);
    contentRoot.addView(title);
    TextView sub = text("双击音量键说话，再按一次结束 · 单击停止朗读", 13, dimColor, false);
    sub.setPadding(0, dp(6), 0, dp(18));
    contentRoot.addView(sub);

    // —— 总开关 ——
    LinearLayout masterCard = card();
    LinearLayout masterRow = new LinearLayout(this);
    masterRow.setOrientation(LinearLayout.HORIZONTAL);
    masterRow.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout masterTexts = new LinearLayout(this);
    masterTexts.setOrientation(LinearLayout.VERTICAL);
    masterTexts.addView(text("总开关", 17, textColor, true));
    status = text("", 13, dimColor, false);
    status.setPadding(0, dp(3), 0, 0);
    masterTexts.addView(status);
    masterRow.addView(masterTexts, new LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    master = new Switch(this);
    master.setText("");
    master.setPadding(0, 0, 0, 0);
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
    masterRow.addView(master);
    masterCard.addView(masterRow);
    addCard(contentRoot, masterCard);

    // —— 运行状态 ——
    LinearLayout statusCard = section(contentRoot, "运行状态");
    runtimeStatus = body("", 14);
    statusCard.addView(runtimeStatus);
    billStatus = body("", 14);
    billStatus.setPadding(0, dp(8), 0, 0);
    statusCard.addView(billStatus);
    a11yStatus = body("", 14);
    a11yStatus.setPadding(0, dp(10), 0, 0);
    statusCard.addView(a11yStatus);
    Button a11yButton = button("去开启「Language Channel」无障碍", true);
    a11yButton.setOnClickListener(v -> {
      try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
      catch (Throwable t) { status.setText("打开无障碍设置失败：" + t); }
    });
    statusCard.addView(a11yButton, blockParams(12));

    // —— 朗读 ——
    LinearLayout readCard = section(contentRoot, "朗读");
    readCard.addView(label("音色"));
    RadioGroup voiceGroup = new RadioGroup(this);
    voiceGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(voiceGroup, "stella", "女声 · 海星");
    addChoice(voiceGroup, "tide", "男声 · 暗潮");
    readCard.addView(voiceGroup);
    checkTag(voiceGroup, prefs().getString(KEY_VOICE, "stella"));
    voiceGroup.setOnCheckedChangeListener((group, checkedId) -> {
      View v = group.findViewById(checkedId);
      if (v != null && v.getTag() instanceof String) {
        prefs().edit().putString(KEY_VOICE, (String) v.getTag()).apply();
      }
    });

    readCard.addView(label("朗读长度上限"));
    RadioGroup lengthGroup = new RadioGroup(this);
    lengthGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(lengthGroup, "200", "200 字");
    addChoice(lengthGroup, "400", "400 字");
    addChoice(lengthGroup, "600", "600 字");
    readCard.addView(lengthGroup);
    checkTag(lengthGroup, String.valueOf(prefs().getInt(KEY_MAX_CHARS, 600)));
    lengthGroup.setOnCheckedChangeListener((group, checkedId) -> {
      View v = group.findViewById(checkedId);
      if (v != null && v.getTag() instanceof String) {
        try {
          prefs().edit().putInt(KEY_MAX_CHARS, Integer.parseInt((String) v.getTag())).apply();
        } catch (Throwable ignored) {}
      }
    });

    readCard.addView(label("语速（0.7× – 1.5×，步进 0.1）"));
    final TextView speedValue = text("", 13, textColor, true);
    final SeekBar speedBar = new SeekBar(this);
    speedBar.setMax(8);
    int speedIdx = Math.round((prefs().getFloat("tts_speed", 1.1f) - 0.7f) / 0.1f);
    speedBar.setProgress(Math.max(0, Math.min(8, speedIdx)));
    speedValue.setText(String.format(Locale.US, "当前：%.1f×", 0.7f + speedBar.getProgress() * 0.1f));
    tintSeek(speedBar);
    speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onStartTrackingTouch(SeekBar seekBar) {}
      @Override public void onStopTrackingTouch(SeekBar seekBar) {}
      @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
        float value = Math.round((0.7f + progress * 0.1f) * 10f) / 10f;
        speedValue.setText(String.format(Locale.US, "当前：%.1f×", value));
        prefs().edit().putFloat("tts_speed", value).apply();
      }
    });
    readCard.addView(speedValue);
    readCard.addView(speedBar);

    Switch autoPageSwitch = new Switch(this);
    autoPageSwitch.setText("字幕跟随朗读（胶囊滚动 + 卡片自动翻页）");
    autoPageSwitch.setTextSize(15);
    autoPageSwitch.setPadding(dp(4), dp(8), dp(4), dp(8));
    autoPageSwitch.setChecked(prefs().getBoolean("auto_scroll_pages", true));
    autoPageSwitch.setOnCheckedChangeListener((buttonView, checked) ->
        prefs().edit().putBoolean("auto_scroll_pages", checked).apply());
    readCard.addView(autoPageSwitch);

    Button replayButton = button("重读上一条", false);
    replayButton.setOnClickListener(v -> {
      try {
        startService(new Intent(this, VoiceKeyService.class)
            .setAction("com.dsharnessmobile.voicekey.action.REPLAY"));
        toast("重读中…");
      } catch (Throwable t) {
        toast("重读失败：" + t);
      }
    });
    Button testSpeakButton = button("试听", true);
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
    addButtonRow(readCard, replayButton, testSpeakButton);

    // —— 提醒 ——
    LinearLayout remindCard = section(contentRoot, "提醒");
    Switch notifySwitch = new Switch(this);
    notifySwitch.setText("会话完成时发通知（手环震动靠它）");
    notifySwitch.setTextSize(15);
    notifySwitch.setPadding(dp(4), dp(8), dp(4), dp(8));
    notifySwitch.setChecked(prefs().getBoolean("work_done_notify", true));
    notifySwitch.setOnCheckedChangeListener((buttonView, checked) ->
        prefs().edit().putBoolean("work_done_notify", checked).apply());
    remindCard.addView(notifySwitch);

    remindCard.addView(label("震动强度（0–100%）"));
    final TextView vibValue = text("", 13, textColor, true);
    final SeekBar vibBar = new SeekBar(this);
    vibBar.setMax(100);
    vibBar.setProgress(Math.max(0, Math.min(100, prefs().getInt("vib_strength", 60))));
    vibValue.setText("当前：" + vibBar.getProgress() + "%");
    tintSeek(vibBar);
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
    remindCard.addView(vibValue);
    remindCard.addView(vibBar);

    Button testVibButton = button("测试震动", false);
    testVibButton.setOnClickListener(v -> previewBuzz(prefs().getInt("vib_strength", 60)));
    remindCard.addView(testVibButton, blockParams(12));

    Button testNotifyButton = button("测试通知（手环震动）", false);
    testNotifyButton.setOnClickListener(v -> {
      if (!prefs().getBoolean("work_done_notify", true)) {
        toast("会话完成通知已关闭，请先打开开关");
        return;
      }
      VoiceKeyService.postTestDoneNotification(this);
      toast("已发送测试通知");
    });
    remindCard.addView(testNotifyButton, blockParams(10));

    // —— 外观 ——
    LinearLayout themeCard = section(contentRoot, "外观");
    RadioGroup themeGroup = new RadioGroup(this);
    themeGroup.setOrientation(RadioGroup.HORIZONTAL);
    addChoice(themeGroup, "system", "跟随系统");
    addChoice(themeGroup, "light", "浅色");
    addChoice(themeGroup, "dark", "深色");
    themeCard.addView(themeGroup);
    checkTag(themeGroup, savedTheme);
    themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
      if (themeAnimating) return;
      View v = group.findViewById(checkedId);
      if (v == null || !(v.getTag() instanceof String)) return;
      final String newPref = (String) v.getTag();
      final String oldPref = prefs().getString("ui_theme", "system");
      if (newPref.equals(oldPref)) return;
      final boolean newDark = resolveDark(newPref);
      if (newDark == darkTheme) {
        // 实际明暗没有变化（例如系统当前也是深色），只保存偏好
        prefs().edit().putString("ui_theme", newPref).apply();
        return;
      }
      startThemeReveal(newPref, newDark, v);
    });

    // —— 说明 ——
    LinearLayout notesCard = section(contentRoot, "说明");
    notesCard.addView(text(
        "· 总开关控制本应用是否监听音量键\n"
        + "· 还需在 DSH 侧栏点一下「音量键」开关（armed）才会触发\n"
        + "· 朗读走 DeepSeek 在线 TTS（按字符计费），失败自动回退本地引擎\n"
        + "· 无障碍服务负责拿原始音量键事件，第一次要手动开一次", 13, dimColor, false));

    setContentView(frameRoot);
    applySystemBars(fromReveal ? !darkTheme : darkTheme);
    if (fromReveal) {
      beginSnapshotReveal(scroll);
    } else if (pendingRevealBitmap != null) {
      try { pendingRevealBitmap.recycle(); } catch (Throwable ignored) {}
      pendingRevealBitmap = null;
    }

    suppress = true;
    master.setChecked(isEnabledPref());
    suppress = false;
    if (isEnabledPref()
        && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      startVoiceService();
    }
  }

  /** 切主题：先截下旧界面，重建为新主题后在新界面上从点击处挖出圆洞，洞内是新界面、洞外是旧截图。 */
  private void startThemeReveal(String newPref, boolean newDark, View origin) {
    themeAnimating = true;
    Bitmap snapshot = captureScreen();
    if (snapshot == null) {
      // 截图失败（极少见）：退化为直接切换主题
      prefs().edit().putString("ui_theme", newPref).commit();
      recreate();
      overridePendingTransition(0, 0);
      return;
    }
    pendingRevealBitmap = snapshot;
    int[] originLoc = new int[2];
    origin.getLocationInWindow(originLoc);
    int[] frameLoc = new int[2];
    frameRoot.getLocationInWindow(frameLoc);
    pendingRevealCx = originLoc[0] - frameLoc[0] + origin.getWidth() / 2f;
    pendingRevealCy = originLoc[1] - frameLoc[1] + origin.getHeight() / 2f;
    pendingRevealWidth = frameRoot.getWidth();
    pendingRevealHeight = frameRoot.getHeight();
    pendingScrollY = scrollView.getScrollY();
    prefs().edit().putString("ui_theme", newPref).commit();
    getIntent().putExtra(EXTRA_REVEAL, true);
    recreate();
    overridePendingTransition(0, 0);
  }

  private Bitmap captureScreen() {
    try {
      int w = frameRoot.getWidth();
      int h = frameRoot.getHeight();
      if (w <= 0 || h <= 0) return null;
      Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
      frameRoot.draw(new Canvas(bm));
      return bm;
    } catch (Throwable t) {
      return null;
    }
  }

  /** 新主题界面已建好：盖一层旧界面截图，从原点击位置挖洞扩散。 */
  private void beginSnapshotReveal(ScrollView scroll) {
    final Bitmap snapshot = pendingRevealBitmap;
    pendingRevealBitmap = null;
    final float ox = pendingRevealCx;
    final float oy = pendingRevealCy;
    final int oldW = pendingRevealWidth;
    final int oldH = pendingRevealHeight;
    final int scrollY = pendingScrollY;
    pendingScrollY = 0;
    restoreScrollBeforeDraw(scroll, scrollY);
    if (snapshot == null) {
      applySystemBars(darkTheme);
      return;
    }
    final RevealOverlay overlay = new RevealOverlay(this, snapshot);
    overlay.setClickable(true);
    frameRoot.addView(overlay, new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    overlay.post(() -> {
      if (isFinishing() || isDestroyed()) {
        frameRoot.removeView(overlay);
        try { snapshot.recycle(); } catch (Throwable ignored) {}
        return;
      }
      float scaleX = oldW > 0 ? frameRoot.getWidth() / (float) oldW : 1f;
      float scaleY = oldH > 0 ? frameRoot.getHeight() / (float) oldH : 1f;
      float cx = ox * scaleX;
      float cy = oy * scaleY;
      float maxR = (float) Math.hypot(
          Math.max(cx, frameRoot.getWidth() - cx),
          Math.max(cy, frameRoot.getHeight() - cy)) + dp(4);
      overlay.setCenter(cx, cy);
      ValueAnimator anim = ValueAnimator.ofFloat(0f, maxR);
      anim.setDuration(REVEAL_MS);
      anim.setInterpolator(new DecelerateInterpolator());
      anim.addUpdateListener(a -> overlay.setRadius((float) a.getAnimatedValue()));
      anim.addListener(new AnimatorListenerAdapter() {
        @Override public void onAnimationEnd(Animator animation) {
          if (overlay.getParent() != null) frameRoot.removeView(overlay);
          try { snapshot.recycle(); } catch (Throwable ignored) {}
          applySystemBars(darkTheme);
        }
      });
      anim.start();
    });
  }

  private void restoreScrollBeforeDraw(final ScrollView scroll, final int y) {
    if (y <= 0) return;
    scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
      @Override public boolean onPreDraw() {
        scroll.getViewTreeObserver().removeOnPreDrawListener(this);
        scroll.scrollTo(0, y);
        return true;
      }
    });
  }

  /** 状态栏/导航栏跟随明暗（揭示期间先保留旧主题的颜色，动画结束再换）。 */
  private void applySystemBars(boolean dark) {
    try {
      int barBg = getColor(dark ? R.color.bg_dark : R.color.bg_light);
      getWindow().setStatusBarColor(barBg);
      getWindow().setNavigationBarColor(barBg);
      View decor = getWindow().getDecorView();
      int flags = decor.getSystemUiVisibility();
      if (dark) {
        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      } else {
        flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      }
      decor.setSystemUiVisibility(flags);
    } catch (Throwable ignored) {}
  }

  private boolean resolveDark(String pref) {
    if ("dark".equals(pref)) return true;
    if ("light".equals(pref)) return false;
    return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
        == Configuration.UI_MODE_NIGHT_YES;
  }

  private void loadPalette() {
    if (darkTheme) {
      bgColor = getColor(R.color.bg_dark);
      cardColor = getColor(R.color.card_dark);
      strokeColor = getColor(R.color.stroke_dark);
      textColor = getColor(R.color.text_dark);
      dimColor = getColor(R.color.dim_dark);
      accentColor = getColor(R.color.accent_dark);
    } else {
      bgColor = getColor(R.color.bg_light);
      cardColor = getColor(R.color.card_light);
      strokeColor = getColor(R.color.stroke_light);
      textColor = getColor(R.color.text_light);
      dimColor = getColor(R.color.dim_light);
      accentColor = getColor(R.color.accent_light);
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

  /** 分区小标题 + 卡片容器。 */
  private LinearLayout section(LinearLayout root, String title) {
    TextView tv = text(title, 12.5f, dimColor, true);
    tv.setLetterSpacing(0.08f);
    tv.setPadding(dp(4), dp(18), dp(4), dp(8));
    root.addView(tv);
    LinearLayout card = card();
    addCard(root, card);
    return card;
  }

  private LinearLayout card() {
    LinearLayout c = new LinearLayout(this);
    c.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable g = new GradientDrawable();
    g.setShape(GradientDrawable.RECTANGLE);
    g.setCornerRadius(dp(18));
    g.setColor(cardColor);
    g.setStroke(dp(1), strokeColor);
    c.setBackground(g);
    c.setPadding(dp(16), dp(14), dp(16), dp(14));
    c.setElevation(dp(1));
    return c;
  }

  private void addCard(LinearLayout root, LinearLayout card) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(12);
    root.addView(card, lp);
  }

  private TextView text(String value, float size, int color, boolean bold) {
    TextView tv = new TextView(this);
    tv.setText(value);
    tv.setTextSize(size);
    tv.setTextColor(color);
    if (bold) tv.setTypeface(null, Typeface.BOLD);
    tv.setLineSpacing(dp(2), 1f);
    return tv;
  }

  private TextView body(String value, float size) {
    return text(value, size, textColor, false);
  }

  private TextView label(String value) {
    TextView tv = text(value, 13, dimColor, false);
    tv.setPadding(0, dp(12), 0, dp(4));
    return tv;
  }

  private Button button(String value, boolean primary) {
    Button b = new Button(this);
    b.setText(value);
    b.setTextSize(14);
    b.setAllCaps(false);
    b.setTextColor(primary ? Color.WHITE : textColor);
    if (primary) b.setTypeface(null, Typeface.BOLD);
    GradientDrawable shape = new GradientDrawable();
    shape.setShape(GradientDrawable.RECTANGLE);
    shape.setCornerRadius(dp(12));
    shape.setColor(primary ? accentColor : cardColor);
    if (!primary) shape.setStroke(dp(1), strokeColor);
    int rippleAlpha = primary ? 0x33 : 0x22;
    ColorStateList ripple = ColorStateList.valueOf(
        (accentColor & 0x00FFFFFF) | (rippleAlpha << 24));
    b.setBackground(new RippleDrawable(ripple, shape, null));
    b.setStateListAnimator(null);
    b.setMinHeight(dp(44));
    b.setMinimumHeight(dp(44));
    b.setPadding(dp(16), dp(10), dp(16), dp(10));
    return b;
  }

  private void addButtonRow(LinearLayout card, Button... buttons) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    card.addView(row, blockParams(12));
    for (int i = 0; i < buttons.length; i++) {
      LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
          0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
      if (i > 0) bp.leftMargin = dp(10);
      row.addView(buttons[i], bp);
    }
  }

  private LinearLayout.LayoutParams blockParams(int topDp) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.topMargin = dp(topDp);
    return lp;
  }

  private void tintSeek(SeekBar bar) {
    bar.setProgressTintList(ColorStateList.valueOf(accentColor));
    bar.setThumbTintList(ColorStateList.valueOf(accentColor));
    bar.setProgressBackgroundTintList(ColorStateList.valueOf(darkTheme ? 0xFF2B3648 : strokeColor));
  }

  private void addChoice(RadioGroup group, String tag, String label) {
    RadioButton rb = new RadioButton(this);
    rb.setId(View.generateViewId());
    rb.setTag(tag);
    rb.setText(label);
    rb.setTextSize(14);
    rb.setTextColor(textColor);
    rb.setMinimumWidth(0);
    rb.setPadding(0, dp(6), dp(6), dp(6));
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

  /** 盖在新界面上的旧界面截图：从起点挖出圆洞，洞内露出真实的新主题界面。 */
  private static class RevealOverlay extends View {
    private final Bitmap bitmap;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private float cx;
    private float cy;
    private float radius;

    RevealOverlay(Context context, Bitmap bitmap) {
      super(context);
      this.bitmap = bitmap;
      clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
    }

    void setCenter(float x, float y) {
      cx = x;
      cy = y;
    }

    void setRadius(float r) {
      radius = r;
      invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
      src.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
      dst.set(0, 0, getWidth(), getHeight());
      int save = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
      canvas.drawBitmap(bitmap, src, dst, bitmapPaint);
      if (radius > 0f) {
        canvas.drawCircle(cx, cy, radius, clearPaint);
      }
      canvas.restoreToCount(save);
    }
  }
}
