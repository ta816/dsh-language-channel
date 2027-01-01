package com.dsharnessmobile.voicekey;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 控制中心「Language Channel」快捷按键：点一下切换总开关。 */
public class ChannelTileService extends TileService {
  @Override
  public void onStartListening() {
    super.onStartListening();
    updateTile();
  }

  @Override
  public void onClick() {
    super.onClick();
    SharedPreferences sp = getSharedPreferences("voicekey", MODE_PRIVATE);
    boolean enabled = sp.getBoolean("enabled", false);
    if (enabled) {
      sp.edit().putBoolean("enabled", false).apply();
      try { stopService(new Intent(this, VoiceKeyService.class)); } catch (Throwable ignored) {}
      updateTile();
      return;
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      // 缺麦克风权限：打开 App 去授权
      Intent i = new Intent(this, MainActivity.class);
      i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      try {
        if (Build.VERSION.SDK_INT >= 34) {
          startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE));
        } else {
          startActivityAndCollapse(i);
        }
      } catch (Throwable ignored) {}
      return;
    }
    sp.edit().putBoolean("enabled", true).apply();
    try { startForegroundService(new Intent(this, VoiceKeyService.class)); } catch (Throwable ignored) {}
    updateTile();
  }

  private void updateTile() {
    try {
      Tile tile = getQsTile();
      if (tile == null) return;
      boolean enabled = getSharedPreferences("voicekey", MODE_PRIVATE).getBoolean("enabled", false);
      tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
      tile.setLabel("Language Channel");
      if (Build.VERSION.SDK_INT >= 29) {
        tile.setSubtitle(enabled ? "已开启" : "已关闭");
      }
      tile.updateTile();
    } catch (Throwable ignored) {}
  }
}
