package com.efd.eyefatiguedetection;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.core.content.ContextCompat;

public class EfdBootReceiver extends BroadcastReceiver {
    private static final String TAG = "EFD_BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) ||
            Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {

            if (EfdPostTestManager.isCompletionUploadPending(context)) {
                EfdPostTestManager.uploadCompletion(context);
            }
            // 已填寫後測問卷：研究結束，不再恢復偵測
            if (EfdPostTestManager.isStudyCompleted(context)) {
                Log.i(TAG, "研究已完成，開機後不恢復偵測");
                return;
            }

            // 鬧鐘在重新開機後會被清除：先註冊 21:00 同步 (兼後測問卷提醒) 與看門狗，
            // 使用者沒點通知開始偵測時，第 14 天以後仍會提醒填寫問卷
            EfdPostTestManager.scheduleBackgroundAlarms(context);

            // 開機時檢查是否有未上傳的資料 (統一經由 EfdSyncManager，避免重複上傳)
            EfdSyncManager.checkAndPerformDailySync(context, "EfdBootReceiver");
            EfdPostTestManager.remindIfDue(context, EfdPostTestManager.REMIND_INTERVAL_SEC, true);

            // 使用者從通知主動停止偵測：開機後不自動恢復，等使用者自行開啟 App
            if (EfdForegroundService.isStoppedByUser(context)) {
                Log.i(TAG, "使用者已停止偵測，開機後不自動恢復");
                return;
            }

            Log.i(TAG, "手機開機/App 更新，恢復 EFD 背景監控與資料同步...");
            boolean hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED;

            // Android 11 起從背景 (開機廣播) 啟動的前景服務不能使用相機 (A71 / Android 13 實測：服務啟動但
            // "can not have location/camera/microphone access"，鏡頭不會開)；Android 14 起連服務都不能啟動。
            // 改發通知請使用者點一下開始偵測
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || !hasCamera) {
                new EfdNotificationHudManager(context).showStartMonitoringReminder();
            } else {
                try {
                    Intent serviceIntent = new Intent(context, EfdForegroundService.class);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(serviceIntent);
                    } else {
                        context.startService(serviceIntent);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "開機自動啟動服務失敗: " + t.getMessage(), t);
                    new EfdNotificationHudManager(context).showStartMonitoringReminder();
                }
            }
        }
    }
}
