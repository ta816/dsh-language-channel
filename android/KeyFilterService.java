package com.dsharnessmobile.voicekey;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 无障碍按键过滤器：直接拿原始音量键按下事件（不依赖音量有没有真的变化、
 * 不依赖音量流、不依赖音量面板是否弹出）。用户需在 设置→无障碍 开启「语音按键」一次。
 */
public class KeyFilterService extends AccessibilityService {
  private static final String TAG = "dsh-voicekey";
  static volatile boolean connected = false;

  @Override
  public void onServiceConnected() {
    super.onServiceConnected();
    connected = true;
    Log.i(TAG, "key filter connected");
    ensureVoiceService();
  }

  @Override
  public void onDestroy() {
    connected = false;
    super.onDestroy();
  }

  @Override
  public boolean onUnbind(Intent intent) {
    connected = false;
    return super.onUnbind(intent);
  }

  private boolean isAppEnabled() {
    return getSharedPreferences("voicekey", MODE_PRIVATE).getBoolean("enabled", false);
  }

  private void ensureVoiceService() {
    if (!isAppEnabled()) return;
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
    if (VoiceKeyService.instance != null) return;
    try {
      startForegroundService(new Intent(this, VoiceKeyService.class));
    } catch (Throwable t) {
      Log.w(TAG, "start voice service from key filter failed", t);
    }
  }

  @Override
  public boolean onKeyEvent(KeyEvent event) {
    if (event == null || !isAppEnabled()) return false;
    int code = event.getKeyCode();
    if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
      connected = true;
      ensureVoiceService();
      VoiceKeyService s = VoiceKeyService.instance;
      if (s != null) s.onHardwareKey(code);
    }
    return false; // 不拦截：音量仍照常调节
  }

  @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
  @Override public void onInterrupt() {}
}
