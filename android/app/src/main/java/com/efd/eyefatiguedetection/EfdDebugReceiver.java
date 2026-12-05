package com.efd.eyefatiguedetection;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.Calendar;

/**
 * 僅 debug 版：以 adb 廣播模擬研究天數與 21:00 上傳，在實機上測試後測問卷門禁。
 * 只宣告在 src/debug/AndroidManifest.xml，正式版沒有這個入口 (且 BuildConfig.DEBUG 為 false 時不動作)。
 *
 *   adb shell am broadcast -n com.efd.eyefatiguedetection/.EfdDebugReceiver -a com.efd.eyefatiguedetection.debug.SET_DAY --ei day 14
 *   adb shell am broadcast -n com.efd.eyefatiguedetection/.EfdDebugReceiver -a com.efd.eyefatiguedetection.debug.MARK_SYNCED_TODAY
 *   adb shell am broadcast -n com.efd.eyefatiguedetection/.EfdDebugReceiver -a com.efd.eyefatiguedetection.debug.REMIND_NOW
 *   adb shell am broadcast -n com.efd.eyefatiguedetection/.EfdDebugReceiver -a com.efd.eyefatiguedetection.debug.STATUS
 *   (另有 STOP_SERVICE、RUN_NIGHTLY、RUN_WATCHDOG：模擬服務被系統關閉後的 21:00 鬧鐘與看門狗)
 */
public class EfdDebugReceiver extends BroadcastReceiver {
    private static final String TAG = "EFD_Debug";
    private static final String PREFIX = "com.efd.eyefatiguedetection.debug.";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!BuildConfig.DEBUG || intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        // 模擬背景情境的動作不預先載入引擎 (要測的就是引擎未執行時的行為)
        boolean simulatesBackground = action.endsWith("STOP_SERVICE") || action.endsWith("RUN_NIGHTLY")
                || action.endsWith("RUN_WATCHDOG");
        if (!simulatesBackground && !EfdNativeBridge.isEngineRunning()) {
            EfdNativeBridge.initEngineWithPath(context.getApplicationContext().getFilesDir().getAbsolutePath());
        }
        switch (action) {
            case PREFIX + "SET_DAY":
                // day 可大於 14：15 代表已過第 14 天 (當晚未上傳也會鎖定)
                EfdNativeBridge.debugSetStudyDay(intent.getIntExtra("day", 1));
                break;
            case PREFIX + "MARK_SYNCED_TODAY": {
                // 模擬當晚 21:00 上傳成功 (第 14 天時觸發門禁)
                Calendar c = Calendar.getInstance();
                int today = c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
                EfdNativeBridge.markDailySynced(today);
                EfdPostTestManager.remindIfDue(context, EfdPostTestManager.REMIND_INTERVAL_SEC, false);
                break;
            }
            case PREFIX + "REMIND_NOW":
                // 忽略同一天的間隔限制 (問卷待填寫時立即發通知)
                EfdPostTestManager.remindIfDue(context, 0, true);
                break;
            case PREFIX + "STOP_SERVICE":
                // 模擬廠商系統關閉前景服務 (引擎隨服務停止)
                context.stopService(new Intent(context, EfdForegroundService.class));
                Log.i(TAG, "[STOP_SERVICE] 已停止前景服務");
                return;
            case PREFIX + "RUN_NIGHTLY":
                // 模擬 21:00 鬧鐘 (含每日上傳；debug 版不實際上傳、視同成功)
                new EfdSyncAlarmReceiver().onReceive(context, new Intent(context, EfdSyncAlarmReceiver.class));
                break;
            case PREFIX + "DUMP_UI":
                // 讀出目前畫面上的文字 (不截圖：監控中心有相機預覽)
                MainActivity.debugDumpUiText();
                return;
            case PREFIX + "FAKE_ALERT": {
                // 模擬 App 在背景時的真實疲勞提醒 (含 0~10 自評按鈕與 3 分鐘未作答再提醒)
                long now = System.currentTimeMillis();
                EfdForegroundService.setPendingEyeFatigueAlert(context, now);
                new EfdNotificationHudManager(context).triggerSevereFatigueAlert(
                        "EFD 疲勞提醒", "你的眼睛處於疲勞狀態，請適當休息", now);
                Log.i(TAG, "[FAKE_ALERT] 已發出測試用疲勞提醒 alertTimeMs=" + now);
                return;
            }
            case PREFIX + "RUN_WATCHDOG":
                // 模擬每 15 分鐘的看門狗
                new EfdWatchdogReceiver().onReceive(context, new Intent(context, EfdWatchdogReceiver.class));
                break;
            default:
                break;
        }
        Log.i(TAG, "[" + action.replace(PREFIX, "") + "] day=" + EfdNativeBridge.getCurrentDay()
                + " status=" + EfdNativeBridge.getStudyStatus()
                + " postTestPending=" + EfdNativeBridge.isPostTestPending()
                + " completed=" + EfdPostTestManager.isStudyCompleted(context));
    }
}
